package local.jiege.hook.xpan;

import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * XPAN entrance for lafa (setting {@code xpan_mode}, default off).
 *
 * <p>The ROM already ships the whole XPAN chain: the mode class {@code um.j3} (a BaseMode), the
 * view manager {@code tl.j} ("XPanViewManager"), {@code com.oplus.camera.feature.xpan}'s widgets,
 * the HAL mode enum {@code CameraUnitClient$CameraMode.XPAN_MODE}, the APS {@code "mode":"xpan"}
 * algorithm table and preview pipeline, and every {@code com.oplus.xpan.*} vendor tag (including
 * {@code main/wide/tele.picturesize = 7872x2912} and the four crop regions). Only
 * {@code com.oplus.feature.xpan.mode.support} is 0, and two places read it:
 *
 * <ul>
 *   <li>{@code dq.e} builds the mode list and only appends the {@code "xpan"} row
 *       (position_mode_panel, id 28, rank = next) when the tag is true;</li>
 *   <li>{@code sm.g4.a("xpan")} only creates {@code um.j3("xpan", ...)} when the tag is true.</li>
 * </ul>
 *
 * <p>Answering the tag true opens both. The native side needs
 * {@code camera_unit_config.mode_type_list} to list {@code xpan_mode} (and, for a real capture,
 * {@code mode_operation_mode}/{@code usecase_info}); without it entering the mode freezes the
 * viewfinder, the same signature POP had when its configs were not mounted.
 *
 * <p>Only open the gate when the camera process can see the native XPAN configuration.
 */
public final class XpanPort {
    private static final String TAG = "XpanPort";
    private static final String CAMERA_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String SUPPORT = "com.oplus.feature.xpan.mode.support";
    private static final String VERSION_KEY = "com.oplus.xpan.mode.version";
    private static final Path UNIT_CONFIG = new File("/odm/etc/camera/config/camera_unit_config").toPath();
    private static final String NATIVE_MODE = "xpan_mode";
    private static final String RAW_CASE_MARKER = "/data/user/0/com.oplus.camera/files/jiege/xpan_raw_case";
    /**
     * 「放宽真 50MP」的四个用户阈值，同时是 native 真 50MP 路径唯一开关：native 读不到模块设置，
     * 所以由这里写成纯文本 marker（四行 {@code key=value}：iso / lux / night / drc）。文件存在 =
     * XPAN 按这四个阈值进 HQRAW（真 50MP）；不存在 = 删掉 XPAN 分支（默认 63）。只有 XPAN 模式
     * 与「放宽」开关都开时才写。
     */
    private static final File LIMITS_MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/xpan_limits");
    /** 旧版「真 50MP 采集（实验）」的 marker，升级后只用于清理残留。 */
    private static final File LEGACY_TRUE_50MP_MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/xpan_keep_hqraw");
    private static final String MODE_DATA_DB = "/data/user/0/com.oplus.camera/databases/mode_data.db";
    private static final String CONFIG_HELPER = "com.oplus.ocs.camera.producer.info.CameraConfigHelper";

    private XpanPort() {}

    public static void installCamera(ClassLoader classLoader) {
        boolean requested = Settings.get(ModuleSettings.XPAN_MODE);
        boolean enabled = requested && hasNativeConfig(UNIT_CONFIG);
        // 必须在相机解密 APS 决策表之前把 marker 摆好（installCamera 在相机进程启动早期跑）。
        syncLimits(enabled && Settings.get(ModuleSettings.XPAN_LIMITS_RELAX));
        removeLegacyTrue50Marker();
        if (requested && !enabled) {
            Log.i(TAG, "XPAN requested, but native XPAN config is missing or incomplete");
        }
        // 第268轮：xpan_raw_case 不再在相机启动时创建 —— 它让 XPAN 的 9 处 HDR 指令补丁在
        // 整个进程生效，普通照片 0.9× 连拍会全暗（docs/xpan-hdr-patch-scope-handoff.md）。
        // 现在由 XpanHdrGate 在真正进入 XPAN 时创建、离开时删除并还原指令字节。
        XpanHdrGate.reset();
        if (!enabled) {
            removeStaleXpanModeRow();
            try {
                XposedHelpers.findAndHookMethod(CAMERA_CONFIG, classLoader, "getConfigBooleanValue",
                    String.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            if (SUPPORT.equals(param.args[0])) param.setResult(Boolean.FALSE);
                        }
                    });
            } catch (Throwable error) {
                Log.e(TAG, "disable gate", error);
            }
            Log.i(TAG, "XPAN gate closed");
            return;
        }
        // 第128轮兜底：入口那一行存在相机私有的 mode_data.db（mode_info 表）里，而这个库只在
        // 「文件不存在/初始化」时重建（dq.e.h()），健康库不会补插被删的行 —— 所以「关一次再
        // 打开」后相机里没有 XPAN。正常路径是模块 bin/xpan.sh 在开关切换时删库；这里兜住
        // 「只装 APK / 模块守护没跑」的情况：库里缺 xpan 行就删库，让相机启动时重建 24 项。
        rebuildModeDbIfRowMissing();
        try {
            XposedHelpers.findAndHookMethod(CAMERA_CONFIG, classLoader, "getConfigBooleanValue",
                String.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (SUPPORT.equals(param.args[0])) param.setResult(Boolean.TRUE);
                    }
                });
            XposedHelpers.findAndHookMethod(CAMERA_CONFIG, classLoader, "m",
                int.class, String.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (VERSION_KEY.equals(param.args[1])) {
                            param.setResult(Integer.valueOf(3));
                        }
                    }
                });
            // XpanMode.getSurfaceUseCase falls back to simple_photo_case unless
            // isSupportMasterModeV1() or isUseXpanMultiFrame() is true; route it to xpan_case.
            Class<?> helper = XposedHelpers.findClassIfExists(CONFIG_HELPER, classLoader);
            if (helper != null) {
                XposedHelpers.findAndHookMethod(helper, "isUseXpanMultiFrame", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        param.setResult(Boolean.TRUE);
                    }
                });
            }
            XpanRawPipeline.installCamera(classLoader);
            XpanAssets.install(classLoader);
            Log.guard(TAG, "session probe", () -> XpanSessionProbe.install(classLoader));
            Log.guard(TAG, "ext texture fix", () -> installExtTextureFix(classLoader));
            Log.guard(TAG, "ext texture pre-repair", () -> installExtTexturePreRepair(classLoader));
            Log.guard(TAG, "hdr transform resume fix", () -> installHdrTransformResumeFix(classLoader));
            Log.i(TAG, "XPAN v3 gate open: " + SUPPORT + " -> true, " + VERSION_KEY + " -> 3");
        } catch (Throwable error) {
            Log.e(TAG, "install", error);
        }
    }

    /** 模块设置 → files/jiege/xpan_limits（native 在解密决策表时读，文件存在即真 50MP）。 */
    private static void syncLimits(boolean on) {
        try {
            if (!on) {
                if (LIMITS_MARKER.isFile() && LIMITS_MARKER.delete()) {
                    Log.i(TAG, "xpan limits marker removed (default 63)");
                }
                return;
            }
            File parent = LIMITS_MARKER.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("cannot create " + parent);
            }
            int iso = clamp(Settings.getInt(ModuleSettings.XPAN_LIMIT_ISO), 400, 12800);
            int lux = clamp(Settings.getInt(ModuleSettings.XPAN_LIMIT_LUX), 100, 1200);
            int night = clamp(Settings.getInt(ModuleSettings.XPAN_LIMIT_NIGHT), 100, 1200);
            int drc = clamp(Settings.getInt(ModuleSettings.XPAN_LIMIT_DRC), 5, 80);
            String text = "iso=" + iso + "\nlux=" + lux + "\nnight=" + night
                + "\ndrc=" + (drc / 10) + "." + (drc % 10) + "\n";
            Files.write(LIMITS_MARKER.toPath(), text.getBytes(StandardCharsets.UTF_8));
            Log.i(TAG, "xpan limits marker written (true 50MP): iso=" + iso + " lux=" + lux
                + " night=" + night + " drc=" + (drc / 10) + "." + (drc % 10));
        } catch (Throwable error) {
            Log.e(TAG, "xpan limits marker", error);
        }
    }

    /** 旧开关已删除；清掉升级前留下的 marker，避免 native 读到过期状态。 */
    private static void removeLegacyTrue50Marker() {
        try {
            if (LEGACY_TRUE_50MP_MARKER.isFile() && LEGACY_TRUE_50MP_MARKER.delete()) {
                Log.i(TAG, "legacy true 50MP marker removed");
            }
        } catch (Throwable error) {
            Log.e(TAG, "legacy true 50MP marker", error);
        }
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static boolean hasNativeConfig(Path path) {
        try {
            JSONObject config = new JSONObject(
                new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
            JSONObject modes = config.getJSONObject("mode_type_list");
            return containsMode(modes.getJSONArray("rear_main"))
                && containsMode(modes.getJSONArray("rear_wide"))
                && "80AC".equalsIgnoreCase(
                    config.getJSONObject("mode_operation_mode").optString(NATIVE_MODE))
                && hasRawUseCase(config.getJSONObject("usecase_info").getJSONArray("xpan_case"));
        } catch (IOException | JSONException | SecurityException error) {
            return false;
        }
    }

    private static boolean containsMode(JSONArray modes) {
        for (int i = 0; i < modes.length(); i++) {
            if (NATIVE_MODE.equals(modes.optString(i))) return true;
        }
        return false;
    }

    private static boolean hasRawUseCase(JSONArray streams) {
        boolean preview = false;
        boolean capture = false;
        boolean output = false;
        for (int i = 0; i < streams.length(); i++) {
            JSONObject stream = streams.optJSONObject(i);
            if (stream == null) continue;
            preview |= "var_camera".equals(stream.optString("preview"));
            capture |= "var_camera".equals(stream.optString("capture_raw10_fullsize"));
            output |= "var_camera".equals(stream.optString("raw_output"));
        }
        return preview && capture && output;
    }

    /**
     * When a preview session is rebuilt (returning from Recents or from the settings page, or
     * switching mode), {@code ExtTexture} ({@code gl.i}) can be created off the GL thread where
     * {@code glGenTextures} returns {@code 0}, leaving {@code mId == 0} while {@code mState} is
     * later marked loaded. {@code PreviewShow.process} then writes frames to texture {@code 0}
     * and the draw reads the still empty texture; on 10-bit P010 input that empty buffer turns
     * into a solid green picture. Regenerate the GL texture on the GL thread in
     * {@code ExtTexture.k(GLCanvas)} whenever {@code mId == 0}. This runs when the texture is
     * bound for drawing, i.e. after that frame's upload was already lost, so
     * {@link #installExtTexturePreRepair} also repairs it before the upload (round 211).
     */
    private static void installExtTextureFix(ClassLoader classLoader) {
        Class<?> ext = XposedHelpers.findClass("com.oplus.camera.common.gl.i", classLoader);
        Class<?> canvas = XposedHelpers.findClass("com.oplus.camera.common.gl.j", classLoader);
        XposedHelpers.findAndHookMethod(ext, "k", canvas, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Object tex = param.thisObject;
                if (tex == null || XposedHelpers.getIntField(tex, "c") != 0) return;
                int[] ids = new int[1];
                android.opengl.GLES20.glGenTextures(1, ids, 0);
                if (ids[0] != 0) {
                    XposedHelpers.setIntField(tex, "c", ids[0]);
                    XposedHelpers.setIntField(tex, "d", 0);
                    Log.i(TAG, "repaired ExtTexture mId=0 -> " + ids[0]);
                }
            }
        });
        Log.i(TAG, "ExtTexture mId=0 repair hook armed");
    }

    /**
     * Repair an {@code ExtTexture} whose GL name is {@code 0} <em>before</em> the camera frame is
     * uploaded into it (round 211).
     *
     * <p>After the settings page returns, the camera rebuilds the capture session and the preview
     * surface nail ({@code co.r1}, {@code co.h} extends it) gets a fresh {@code ExtTexture}
     * list. Those textures are constructed on the camera thread where {@code glGenTextures}
     * answers {@code 0}. The GL frame then calls {@code PreviewShow.process(buffer, target, id,
     * timestamp)} with that {@code 0} — the upload goes nowhere — and only afterwards binds the
     * input for {@code effectProcess}, where the {@link #installExtTextureFix} hook repairs the
     * name. The still empty P010 texture is converted by the HDR transform and shown as a solid
     * green picture for a few frames. Repairing here keeps the first frame: the upload lands in
     * the new texture and the draw has real content.
     *
     * <p>The XPAN 65:24 viewfinder uploads in {@code co.r1.s} ("drawNormalPreview"); other
     * previews use {@code co.r1.R} ("prepareNextTexture"). Both are hooked, and the repair runs
     * on the GL thread inside the same frame that uploads.
     *
     * <p>7.006.424: the nail moved from {@code bo.h1} to {@code co.r1} (the concrete view is
     * {@code co.h}); the texture list moved from field {@code h} to {@code i}; ExtTexture moved
     * from {@code gl.b} to {@code gl.c} (same fields); and the canvas bind changed from
     * {@code M(gl.b)} to {@code O(gl.c)}. {@code M} now takes a {@code gl.u0} instead.
     * Field names follow this camera build: {@code c} texture name, {@code d} state
     * ({@code 1} = initialized, see {@code gl.c.i()}), {@code g} the canvas. The canvas' {@code O}
     * binds the texture and sets its filter/wrap parameters; marking it initialized keeps the
     * later {@code k()} from touching it again.
     */
    private static void installExtTexturePreRepair(ClassLoader classLoader) {
        Class<?> nail = XposedHelpers.findClassIfExists("co.r1", classLoader);
        if (nail == null) {
            Log.i(TAG, "pre-repair: preview screen nail not found, keeping bind-time repair");
            return;
        }
        Class<?> canvas = XposedHelpers.findClass("com.oplus.camera.common.gl.j", classLoader);
        Class<?> texture = XposedHelpers.findClass("com.oplus.camera.common.gl.c", classLoader);
        XC_MethodHook repair = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                repairTextures(param.thisObject, param.args[0], texture);
            }
        };
        // XPAN's 65:24 viewfinder is drawn by drawNormalPreview (s); R prepares other previews.
        for (String name : new String[]{"s", "R"}) {
            try {
                XposedHelpers.findAndHookMethod(nail, name, canvas, int.class, int.class,
                    int.class, int.class, repair);
            } catch (Throwable error) {
                Log.e(TAG, "pre-repair hook " + name + " failed", error);
            }
        }
        Log.i(TAG, "ExtTexture pre-repair hook armed");
    }

    /**
     * Give every preview texture that lost its GL name a real one, on the GL thread and before
     * this frame's upload. Called from the screen nail's draw/prepare entry points.
     */
    private static void repairTextures(Object nail, Object glCanvas, Class<?> texture) {
        Object list;
        try {
            list = XposedHelpers.getObjectField(nail, "i");
        } catch (Throwable error) {
            return;
        }
        if (!(list instanceof java.util.List<?>)) return;
        for (Object tex : (java.util.List<?>) list) {
            if (!texture.isInstance(tex)) continue;
            try {
                if (XposedHelpers.getIntField(tex, "c") != 0) continue;
                int[] ids = new int[1];
                android.opengl.GLES20.glGenTextures(1, ids, 0);
                if (ids[0] == 0) continue;
                XposedHelpers.setIntField(tex, "c", ids[0]);
                XposedHelpers.callMethod(glCanvas, "O", tex);
                XposedHelpers.setObjectField(tex, "g", glCanvas);
                XposedHelpers.setIntField(tex, "d", 1);
                Log.i(TAG, "pre-repaired ExtTexture mId=0 -> " + ids[0]);
            } catch (Throwable error) {
                Log.e(TAG, "pre-repair failed", error);
            }
        }
    }

    /**
     * {@code HdrTransformTexturePreview} ({@code wg.g}) clears its textures in
     * {@code recycleTextures()} on pause. On resume in the same mode (e.g. XPAN),
     * {@code newTextures()} is not re-invoked, leaving {@code getOutputTexture() == null} so
     * {@code effectProcess} skips {@code q()} and falls back to {@code B()} which renders black
     * on 10-bit P010 input. Recreate {@code wg.g} textures in {@code effectProcess} whenever
     * {@code 0x4000} is active and {@code getOutputTexture() == null}.
     */
    private static void installHdrTransformResumeFix(ClassLoader classLoader) {
        // 7.006.424: zf.u -> cg.p (method effectProcess keeps its name; flags field I -> J,
        // texture-preview map x -> y). Without this the whole resume fix silently stays out.
        Class<?> zfu = XposedHelpers.findClassIfExists("cg.p", classLoader);
        if (zfu == null) return;
        de.robv.android.xposed.XposedBridge.hookAllMethods(zfu, "effectProcess", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if ((XposedHelpers.getIntField(param.thisObject, "J") & 0x4000) == 0) return;
                Object mapObj = XposedHelpers.getObjectField(param.thisObject, "y");
                if (!(mapObj instanceof java.util.Map<?, ?>)) return;
                Object wgg = ((java.util.Map<?, ?>) mapObj).get(16384);
                if (wgg == null || XposedHelpers.callMethod(wgg, "getOutputTexture") != null) return;
                int g = XposedHelpers.getIntField(wgg, "g");
                int h = XposedHelpers.getIntField(wgg, "h");
                if ((g == 0 || h == 0) && param.args[1] != null) {
                    int w = XposedHelpers.getIntField(param.args[1], "a");
                    int ht = XposedHelpers.getIntField(param.args[1], "b");
                    if (w > 0 && ht > 0) XposedHelpers.callMethod(wgg, "setSize", w, ht);
                }
                if (XposedHelpers.getIntField(wgg, "g") > 0 && XposedHelpers.getIntField(wgg, "h") > 0) {
                    XposedHelpers.callMethod(wgg, "newTextures");
                    Log.i(TAG, "recreated HdrTransformTexturePreview textures on resume");
                }
            }
        });
        Log.i(TAG, "HdrTransformTexturePreview effectProcess resume hook armed");
    }

    /**
     * Delete the camera's mode database when it exists but has no {@code xpan} row, so the app
     * rebuilds the list (24 rows, xpan included) on this start. Same operation as the module's
     * {@code bin/xpan.sh}, kept as a fallback when the module did not reset the database.
     * The database is left alone when the row is already present.
     */
    private static void rebuildModeDbIfRowMissing() {
        File dbFile = new File(MODE_DATA_DB);
        if (!dbFile.exists()) return;
        boolean present;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbFile.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
            try (android.database.Cursor cursor = db.rawQuery(
                    "select 1 from mode_info where mode_name = ? limit 1", new String[]{"xpan"})) {
                present = cursor.moveToFirst();
            }
        } catch (Throwable error) {
            Log.e(TAG, "rebuildModeDbIfRowMissing: read", error);
            return;
        }
        if (present) return;
        for (String suffix : new String[]{"", "-journal", "-wal", "-shm"}) {
            File file = new File(MODE_DATA_DB + suffix);
            if (file.exists() && file.delete()) {
                Log.i(TAG, "removed " + file.getName() + " (no xpan row) so the mode list rebuilds");
            }
        }
    }

    private static void removeStaleXpanModeRow() {
        File dbFile = new File(MODE_DATA_DB);
        if (!dbFile.exists()) return;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                dbFile.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            int rows = db.delete("mode_info", "mode_name = ?", new String[]{"xpan"});
            if (rows > 0) {
                Log.i(TAG, "removed stale xpan row(s) from mode_data.db: " + rows);
            }
        } catch (Throwable error) {
            Log.e(TAG, "removeStaleXpanModeRow", error);
        }
    }

    private static void syncMarker(String path, boolean create) {
        try {
            File file = new File(path);
            if (create) {
                File parent = file.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                if (!file.exists()) file.createNewFile();
            } else if (file.exists()) {
                file.delete();
            }
        } catch (Throwable error) {
            Log.e(TAG, "syncMarker " + path, error);
        }
    }
}