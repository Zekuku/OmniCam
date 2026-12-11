package local.jiege.hook.unlock25mp;

import android.hardware.camera2.CaptureRequest;
import android.util.Size;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import local.jiege.hook.common.HighResolution;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.MarkerSwitch;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Normal-photo 25MP (round 214): asks APS for the upscale and stages the relaxed preview decision
 * config.
 *
 * <p>25MP is not a mode. With "超清优先" on, the app sets KEY_CAPTURE_RESOLUTION_FORMAT=high, which
 * turns paramsHolder->full_bining_qbc_open on; whether the shot is stored at 5888x4416 or falls back
 * to 4096x3072 is then decided by the ALGO_HR_REAR_50M node of
 * /odm/etc/camera/config/oplus_camera_preview_decision_config.json. This class writes a copy of that
 * file with the user's ISO / shutter ceilings and with the feature and scene gates removed, and the
 * native open() hook (unlock25mp.cpp) serves the copy while the marker exists.
 *
 * <p>The ODM file is AES-wrapped on this ROM (header 01 01, body decoded by libOplusSecurity through
 * apsDecryptBuff). palette.sh replaces it with a plain JSON copy while the palette is on, so both
 * shapes are accepted here: a plain file is parsed as is, an encrypted one is decoded with the same
 * key libOplusSecurity carries. A failed decode or a failed self-check deletes the staged copy, which
 * leaves the camera on the stock file (no redirect, stock behaviour).
 *
 * <p>Super text stays out of 25M: this hook only sets mbScaleEnable for photo_mode.
 *
 * <p>Everything here is gated by the camera's own 「超清优先」 ({@link HighResolution#on()}): with it
 * off the camera runs its stock 12.5MP path, and the module must not force the flag or the file size.
 */
public final class Unlock25mp {
    private static final String TAG = "Unlock25mp";
    private static final File ROOT =
        new File("/data/user/0/com.oplus.camera/files/jiege/unlock25mp");
    /** The stock file: either plain JSON (palette on) or the AES-wrapped original. */
    private static final File ODM =
        new File("/odm/etc/camera/config/oplus_camera_preview_decision_config.json");
    private static final String NAME = "oplus_camera_preview_decision_config.json";
    /**
     * 副本尾部补的空格数。native 侧（apsDecryptBuff 钩子）拿到的缓冲区长度就是本文件的字节数，
     * 靠「压掉空白腾地方」才能就地改配置；而 org.json 序列化出来是紧凑 JSON，几乎没有余量
     * （第 217 轮实测只剩 43 B，HQRAW 强制补丁要 73 B 以上，于是整条被拒）。补 4 KB 空白
     * 让所有决策配置补丁都能落地；JSON 解析器接受尾部空白。
     */
    private static final int STAGING_PAD = 4096;
    /** The 25M QBC node: found by name, never by index. */
    private static final String NODE = "ALGO_HR_REAR_50M";
    /**
     * Feature gates that are dropped with the switch: filters, beauty, soft light, macro, flash,
     * motion capture, burst.
     *
     * <p><b>实况（eq111）必须留着（第 266 轮）</b>：把它一起删掉后，实况开着时 1x 仍会命中 25M 节点
     * 走 APS_BRACKET_HR_PSL_QBC（fType 60 真 50MP）采集，而「实况 + 50MP 请求」正是第 43 轮的黑片
     * 组合（第 228 轮给 HQRAW 放行实况也复现过，Zeku 当时实测封面全黑）。2026-12-01 17:33 又踩了一次：
     * 1x 六张最终片 4416x5888 全黑（mean 0.0，fType 60 / hdrStat 2 / lightUp 0 / cvtm -1）。
     * 保留这条门控 = 实况开着时退回原厂分箱+放大（fType 63，非黑），关掉实况才有 25MP。
     */
    private static final String[] BAN = {
        "eq6", "eq7", "eq8", "eq9", "eq10", "eq4", "eq5", "not_eq",
    };
    /**
     * 主摄窗口 0.85–1.05（第 270 轮起含 0.9x）：0.9x 是主摄满画幅 21mm，APS 报 zoomRatio 0.875，
     * 原来 0.9999 的下界把它挡在外面。只改这条**现有**分支的数值（不新增条件键，第 267 轮的 and3
     * 已证无效），0.875 就落进窗口；1x（1.0）行为不变，2x（2.2857）仍在窗外。
     *
     * <p>落进窗口只是"有资格"，最终是否走 50MP 还要过节点里其余门控——运动/HDR 场景检测那两条
     * 归模块设置里的「强制 25MP（运动/大光比）」开关（见 FORCE_BAN），跟 1x 同一套口径。
     */
    private static final double[] ZOOM_MAIN = {0.85, 1.05};
    /**
     * 第 263 轮（Zeku 要求 2.7x 也出真 25MP）：长焦窗口从 2.95–3.05 放宽到 2.69–3.05。
     * 2.7 是 HAL 的 wide→tele 换镜头点、长焦原生倍率（15.38mm / 等效 65mm）；原来 2.7x 落
     * fType 61（分箱），放宽后 2.7x 的采集计划变成 fType 60，再由 Tele25Mp 的 downscale 落
     * 5888x4416。2x（2.2857）仍在窗口外。
     */
    private static final double[] ZOOM_TELE = {2.69, 3.05};
    /**
     * 运动/HDR 场景检测（第 270 轮实测：它们就是 0.9x 命不中 25M 节点的真正原因——0.9x 满画幅比 1x
     * 多进一块高光，被判成"要 HDR"）。按 Zeku 的口径，这两条**只归模块设置里的「去除 25MP 运动
     * 和 HDR 场景检测」开关**：开关开着就解除限制，大光比场景也走单帧 50MP；关着就跟原厂一样，
     * 场景判成要 HDR 时退回分箱 12.5MP。1x / 2.7x / 3x / 0.9x 共用这一套，不另设按倍率的例外。
     */
    private static final String[] FORCE_BAN = {"eq1112", "eq11113"};
    /**
     * 真 25MP 的两个 marker：{@code tele25}（长焦 2.7/3×）与 {@code main25}（1×）。Tele25Mp /
     * Main25Mp 用 {@code exists()} 决定要不要把 50MP 采集缩成 25MP 输出，删掉即退回「放大 25MP」。
     *
     * <p>第 322 轮：这两个 marker 以前没有任何代码/脚本创建——换机、重装、清相机数据后开关明明
     * 开着，1× 与长焦却静默退回放大 25MP，UI 也没有任何提示。现在它们跟着「25MP」开关
     * （{@link ModuleSettings#UNLOCK_25MP}）一起建/删，开关是唯一真相源。
     */
    private static final File[] MARKERS = {
        new File(ROOT, "tele25"),
        new File(ROOT, "main25"),
    };
    /** 与 MarkerSwitch 同一个 500 ms 节流档：两边写的是不同文件，不会互相覆盖。 */
    private static final long MARKER_CHECK_MS = 500;
    private static long markersCheckedAt;
    /** 上一次成功对齐的开关值，只用来决定要不要打那一行状态日志（没变化就不刷）。 */
    private static Boolean markersOn;
    /** 上一次的失败原因，避免每次请求重建都重复同一条错误日志。 */
    private static String markerError;

    /** 第 321 轮实验：实况下把普通拍照的请求尺寸抬到 25MP（marker 关掉即回原状）。 */
    private static final File PROBE =
        new File("/data/user/0/com.oplus.camera/files/jiege/live25m_probe");
    private static long probeLoggedAt;
    private static String probeLast;

    private Unlock25mp() {}

    public static void installCamera(ClassLoader classLoader) {
        // 「超清优先」 gates every 25MP intervention below; its reader needs the camera's loader.
        HighResolution.install(classLoader);
        // Generate the copy first: MarkerSwitch writes the marker during install, and the native
        // open() hook may serve the file as soon as the algorithms read it.
        Log.guard(TAG, "25MP decision config", Unlock25mp::stage);
        MarkerSwitch.install(TAG, ModuleSettings.UNLOCK_25MP, ROOT);
        // 真 25MP 的 marker 也跟着同一个开关走，且在 APS 读 marker 之前先对齐一次。
        Log.guard(TAG, "tele/main markers", Unlock25mp::installMarkerSync);
        Log.guard(TAG, "25MP request flag", () -> installScaleHook(classLoader));
        // Tele: 50MP capture -> 25MP file (marker files/jiege/unlock25mp/tele25).
        Log.guard(TAG, "tele 25MP", () -> Tele25Mp.install(classLoader));
        // Main: same recipe for 1x (marker files/jiege/unlock25mp/main25).
        Log.guard(TAG, "main 25MP", () -> local.jiege.hook.main25.Main25Mp.install(classLoader));
    }

    /**
     * 让 {@code tele25} / {@code main25} 两个 marker 跟随「25MP」开关（第 322 轮）。
     *
     * <p>首次同步在这里同步执行：{@link #installCamera} 是相机进程启动时跑的，早于 APS 第一次
     * 读 marker，也早于第一帧请求，所以重装/换机/清数据后的第一拍就是对的。之后挂到
     * {@code CaptureRequest.Builder.build}（和 {@link MarkerSwitch} 同一个点、同一个 500 ms 档）
     * 上重跑：模块设置页改开关后不用重启相机也能纠正，运行中的下一次请求就生效。
     *
     * <p>为什么每次都要 stat 一下文件、而不是只在开关值变化时写盘：marker 只是开关的镜像，被手动
     * 删掉（或清理脚本顺手带走）时应当自动补回来，否则 1×/长焦又会静默退回放大 25MP。两边不打架：
     * MarkerSwitch 写的是 {@code enabled}，这里写的是 {@code tele25}/{@code main25}。
     */
    private static void installMarkerSync() {
        // 先对齐状态，再挂节流点：万一 hook 装不上，至少进程启动时已经同步过一次。
        syncMarkers();
        XposedBridge.hookAllMethods(CaptureRequest.Builder.class, "build", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                syncMarkers();
            }
        });
    }

    /** 开关开则创建（父目录 mkdirs）、关则删除；最多每 500 ms 走一次，开销只是一两次 stat。 */
    private static synchronized void syncMarkers() {
        long now = System.currentTimeMillis();
        if (now - markersCheckedAt < MARKER_CHECK_MS) return;
        markersCheckedAt = now;
        try {
            boolean wanted = Settings.get(ModuleSettings.UNLOCK_25MP);
            if (wanted && !ROOT.isDirectory() && !ROOT.mkdirs()) {
                throw new IOException("mkdir " + ROOT);
            }
            for (File marker : MARKERS) {
                if (wanted) {
                    if (!marker.exists() && !marker.createNewFile()) {
                        throw new IOException("create " + marker);
                    }
                } else if (marker.exists() && !marker.delete()) {
                    throw new IOException("delete " + marker);
                }
            }
            markerError = null;
            if (markersOn == null || markersOn != wanted) {
                markersOn = wanted;
                Log.i(TAG, wanted ? "tele25/main25 markers on"
                    : "tele25/main25 markers off (upscaled 25MP)");
            }
        } catch (Throwable error) {
            // 和 MarkerSwitch 一样只记日志：marker 缺失只会让功能退回放大 25MP，不能因此抛出去影响相机。
            String line = String.valueOf(error);
            if (!line.equals(markerError)) {
                markerError = line;
                Log.e(TAG, "tele25/main25 markers", error);
            }
        }
    }

    /**
     * Writes files/jiege/unlock25mp/oplus_camera_preview_decision_config.json from the stock file,
     * with the two slider ceilings and the removals of round 214.
     */
    private static void stage() {
        File staged = new File(ROOT, NAME);
        if (!Settings.get(ModuleSettings.UNLOCK_25MP)) {
            if (staged.exists()) staged.delete();
            return;
        }
        // The marker makes the native hook serve our own copy at the ODM path, so reading the ODM
        // file while the marker exists would patch the already-patched copy (round 214: "missing
        // eq111" on the second camera start). Drop it first; MarkerSwitch puts it back below.
        File marker = new File(ROOT, "enabled");
        if (marker.exists() && !marker.delete()) {
            // Without this the read below would be served our own previous copy.
            Log.e(TAG, "cannot drop " + marker + " before reading the stock file", null);
            return;
        }
        int iso = clamp(Settings.getInt(ModuleSettings.UNLOCK_25MP_ISO), 2000, 12800);
        int shutter = clamp(Settings.getInt(ModuleSettings.UNLOCK_25MP_SHUTTER), 67, 1000);
        boolean force = Settings.get(ModuleSettings.UNLOCK_25MP_FORCE);
        try {
            if (!ROOT.isDirectory() && !ROOT.mkdirs()) throw new IOException("mkdir " + ROOT);
            byte[] raw = read(ODM);
            String source;
            String text;
            if (plain(raw)) {
                text = new String(raw, StandardCharsets.UTF_8);
                source = "odm plain";
            } else {
                text = decrypt(raw);
                source = "odm decrypted";
            }
            String patched = patch(text, iso, shutter, force);
            write(staged, patched + padding(STAGING_PAD));
            String summary = verify(staged, iso, shutter, force);
            Log.i(TAG, NAME + " staged (" + source + "): " + summary + ", "
                + patched.length() + " B, md5 " + md5(patched));
        } catch (Throwable error) {
            // Never leave a half-written or stale copy: without it the redirect serves stock.
            if (staged.exists()) staged.delete();
            Log.e(TAG, "stage " + NAME, error);
        }
    }

    /** String.repeat is API 33; the module runs on API 28. */
    private static String padding(int count) {
        StringBuilder builder = new StringBuilder(count);
        for (int i = 0; i < count; i++) builder.append(' ');
        return builder.toString();
    }

    /** Applies the round-214 rules to one parsed decision config and returns its compact JSON. */
    private static String patch(String text, int iso, int shutterMs, boolean force) throws Exception {
        JSONObject tree = new JSONObject(text);
        JSONArray algos = tree.getJSONObject("multiAlgo").getJSONArray("algo");
        JSONObject node = null;
        for (int i = 0; i < algos.length(); i++) {
            JSONObject candidate = algos.optJSONObject(i);
            if (candidate != null && NODE.equals(candidate.optString("mode"))) {
                if (node != null) throw new IOException(NODE + ": more than one node");
                node = candidate;
            }
        }
        if (node == null) throw new IOException(NODE + ": no node (this build has no 25M gate)");
        JSONObject and = node.getJSONObject("condition").getJSONObject("and");

        // The kept gates: if any of them is gone the file is not the one this patch was written for.
        expect(and, "eq", "captureMode", "APS_CAPMODE_REAR_NORMAL");
        expect(and, "eq1", "paramsHolder->full_bining_qbc_open", Boolean.TRUE);
        expect(and, "eq2", "paramsHolder->under_water_status", Boolean.FALSE);
        expect(and, "eq3", "sizeMode", 0);
        expect(and, "not_eq1", "currentPipeline", 0);
        expect(and, "eq111114", "mLimitedQBC", 0);

        int before = and.length();
        relax(and, "lt4", "currentIso", iso);
        relax(and, "lt5", "currentexposuretime", round3(shutterMs / 1000.0));
        relax(and, "lt1", "currentdrcGain", 100);
        relax(and, "lt3", "currentdrcGain", 100);
        relax(and, "lt2", "thermalLevel", 100);
        relax(and, "lt", "paramsHolder->common_50m_cap_num", 999);
        for (String key : BAN) remove(and, key);
        if (force) for (String key : FORCE_BAN) remove(and, key);
        widenZoom(and);

        int expected = before - BAN.length - (force ? FORCE_BAN.length : 0);
        if (and.length() != expected) {
            throw new IOException(NODE + ": " + and.length() + " conditions, expected " + expected);
        }
        Log.i(TAG, NODE + ": " + before + " -> " + and.length() + " conditions"
            + (force ? " (motion/hdr also removed)" : ""));
        return tree.toString();
    }

    /** Narrows the stock zoom window to 1x / 3x with a little slack; 2x must not match. */
    private static void widenZoom(JSONObject and) throws Exception {
        JSONObject window = and.getJSONObject("or");
        int branches = 0;
        for (Iterator<String> keys = window.keys(); keys.hasNext();) {
            String key = keys.next();
            JSONObject branch = window.optJSONObject(key);
            if (branch == null) throw new IOException("zoom branch " + key + " is not an object");
            JSONArray gt = branch.optJSONArray("gt");
            JSONArray lt = branch.optJSONArray("lt");
            if (gt == null || lt == null || !"zoomRatio".equals(gt.optString(0))
                || !"zoomRatio".equals(lt.optString(0))) {
                throw new IOException("zoom branch " + key + " is not a zoomRatio window");
            }
            double[] target = gt.optDouble(1, 0) < 2 ? ZOOM_MAIN : ZOOM_TELE;
            gt.put(1, target[0]);
            lt.put(1, target[1]);
            branches++;
        }
        if (branches != 2) throw new IOException("zoom window has " + branches + " branches, expected 2");
        Log.i(TAG, "zoom windows: main " + ZOOM_MAIN[0] + "-" + ZOOM_MAIN[1] + ", tele "
            + ZOOM_TELE[0] + "-" + ZOOM_TELE[1]);
    }


    /** Reads the staged file back and checks it carries exactly the intended conditions. */
    private static String verify(File staged, int iso, int shutterMs, boolean force)
        throws Exception {
        JSONObject tree = new JSONObject(new String(read(staged), StandardCharsets.UTF_8));
        JSONArray algos = tree.getJSONObject("multiAlgo").getJSONArray("algo");
        JSONObject and = null;
        for (int i = 0; i < algos.length(); i++) {
            JSONObject candidate = algos.optJSONObject(i);
            if (candidate != null && NODE.equals(candidate.optString("mode"))) {
                and = candidate.getJSONObject("condition").getJSONObject("and");
            }
        }
        if (and == null) throw new IOException("self-check: node missing after write");
        expect(and, "lt4", "currentIso", iso);
        expect(and, "lt5", "currentexposuretime", round3(shutterMs / 1000.0));
        expect(and, "lt1", "currentdrcGain", 100);
        expect(and, "lt3", "currentdrcGain", 100);
        expect(and, "lt2", "thermalLevel", 100);
        expect(and, "lt", "paramsHolder->common_50m_cap_num", 999);
        List<String> banned = new ArrayList<>(Arrays.asList(BAN));
        if (force) banned.addAll(Arrays.asList(FORCE_BAN));
        for (String key : banned) {
            if (and.has(key)) throw new IOException("self-check: " + key + " still present");
        }
        expectZoom(and, "and2", ZOOM_MAIN);
        expectZoom(and, "and", ZOOM_TELE);
        return "iso " + iso + ", shutter " + shutterMs + " ms, force " + force + ", "
            + and.length() + " conditions";
    }


    private static void expectZoom(JSONObject and, String branchName, double[] window)
        throws Exception {
        JSONObject branch = and.getJSONObject("or").optJSONObject(branchName);
        if (branch == null) throw new IOException("self-check: zoom branch " + branchName);
        JSONArray gt = branch.optJSONArray("gt");
        JSONArray lt = branch.optJSONArray("lt");
        if (gt == null || lt == null
            || Math.abs(gt.optDouble(1, 0) - window[0]) > 1e-9
            || Math.abs(lt.optDouble(1, 0) - window[1]) > 1e-9) {
            throw new IOException("self-check: zoom branch " + branchName + " not widened");
        }
    }

    /** Requires "key": [field, value] with the expected field and value. */
    private static void expect(JSONObject and, String key, String field, Object value)
        throws IOException {
        JSONArray term = and.optJSONArray(key);
        if (term == null || term.length() < 2) throw new IOException("missing " + key);
        if (!field.equals(term.optString(0))) {
            throw new IOException(key + ": field " + term.optString(0) + ", expected " + field);
        }
        if (!same(term.opt(1), value)) {
            throw new IOException(key + ": value " + term.opt(1) + ", expected " + value);
        }
    }

    /** Replaces the value of "key": [field, value] in place. */
    private static void relax(JSONObject and, String key, String field, Object value)
        throws Exception {
        JSONArray term = and.optJSONArray(key);
        if (term == null || term.length() < 2) throw new IOException("missing " + key);
        if (!field.equals(term.optString(0))) {
            throw new IOException(key + ": field " + term.optString(0) + ", expected " + field);
        }
        term.put(1, value);
    }

    private static void remove(JSONObject and, String key) throws IOException {
        if (!and.has(key)) throw new IOException("missing " + key);
        and.remove(key);
    }

    private static boolean same(Object actual, Object value) {
        if (actual instanceof Number && value instanceof Number) {
            return Math.abs(((Number) actual).doubleValue() - ((Number) value).doubleValue()) < 1e-9;
        }
        return value.equals(actual);
    }

    private static double round3(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** True when the file starts with a JSON object (palette.sh serves a plain copy that way). */
    private static boolean plain(byte[] raw) {
        int at = 0;
        while (at < raw.length && (raw[at] == ' ' || raw[at] == '\n' || raw[at] == '\r' || raw[at] == '\t')) at++;
        return at < raw.length && raw[at] == '{';
    }

    /**
     * Decodes the stock envelope the way libAlgoProcess does: skip the 4-byte header, AES-ECB with
     * the 16-byte key libOplusSecurity carries at 0x7AB (every other byte, XOR 0x3F), strip the
     * 4-byte trailer and the PKCS#7 padding.
     */
    private static String decrypt(byte[] raw) throws Exception {
        if (raw.length < 24 || raw[0] != 1 || raw[1] != 1) {
            throw new IOException("unknown config header "
                + String.format("%02x%02x", raw[0] & 0xFF, raw[1] & 0xFF));
        }
        byte[] library = read(new File("/odm/lib64/libOplusSecurity.so"));
        int at = 0x7AB;
        if (library.length < at + 32) throw new IOException("libOplusSecurity too short");
        byte[] key = new byte[16];
        for (int i = 0; i < key.length; i++) key[i] = (byte) (library[at + i * 2] ^ 0x3F);
        Cipher cipher = Cipher.getInstance("AES/ECB/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
        byte[] plain = cipher.doFinal(raw, 4, raw.length - 8);
        int pad = plain[plain.length - 1] & 0xFF;
        if (pad < 1 || pad > 16 || pad > plain.length) throw new IOException("bad padding " + pad);
        String text = new String(plain, 0, plain.length - pad, StandardCharsets.UTF_8);
        if (!text.trim().startsWith("{")) throw new IOException("not JSON after decrypt");
        return text;
    }

    private static byte[] read(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(1024, file.length()))) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) > 0) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    private static void write(File target, String content) throws IOException {
        File tmp = new File(target.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (!tmp.renameTo(target)) throw new IOException("rename " + tmp + " -> " + target);
    }

    private static String md5(String text) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) hex.append(String.format("%02x", value));
        return hex.toString();
    }

    private static Field fieldOrNull(Class<?> type, String name) {
        try {
            return XposedHelpers.findField(type, name);
        } catch (Throwable missing) {
            return null;
        }
    }

    /**
     * 实验：实况开着的普通拍照，把交给 APS 的 {@code mApsRequestTag.mPictureSize} 换成 25MP。
     * 只改请求尺寸，不碰会话、不碰 surface；最终出图多大、会不会黑由 APS 自己决定。
     */
    private static void probeLive25(Object tag) {
        try {
            Object aps = XposedHelpers.getObjectField(tag, "mApsRequestTag");
            if (aps == null) return;
            Object current = XposedHelpers.getObjectField(aps, "mPictureSize");
            if (!(current instanceof Size)) return;
            XposedHelpers.setObjectField(aps, "mPictureSize", new Size(5888, 4416));
            String text = current + " -> 5888x4416";
            long now = System.currentTimeMillis();
            if (!text.equals(probeLast) || now - probeLoggedAt >= 1000) {
                probeLast = text;
                probeLoggedAt = now;
                Log.i(TAG, "live 25MP probe: " + text);
            }
        } catch (Throwable error) {
            Log.e(TAG, "live 25MP probe", error);
        }
    }

    private static void installScaleHook(ClassLoader classLoader) {
        Class<?> processor = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
        Class<?> tagType = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.CameraRequestTag", classLoader);
        Field captureMode = XposedHelpers.findField(tagType, "mCaptureMode");
        Field scaleEnabled = XposedHelpers.findField(tagType, "mbScaleEnable");
        Field downscale = fieldOrNull(tagType, "mbOutputSizeDownScaleEnable");
        Field featureType = fieldOrNull(tagType, "mApsDecisionFeatureType");
        XposedBridge.hookAllMethods(processor, "createMetaItemInfo", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws IllegalAccessException {
                // The SDK reads mbScaleEnable when it calculates the initial upscale size here.
                for (Object arg : param.args) {
                    if (!tagType.isInstance(arg)) continue;
                    Object mode = captureMode.get(arg);
                    // Super text is deliberately excluded: it must stay at 12.5MP.
                    // 「超清优先」 off = stock: do not ask APS for the upscale at all (the camera
                    // only stores 25MP when its own high-resolution session is on).
                    if ("photo_mode".equals(mode) && Settings.get(ModuleSettings.UNLOCK_25MP)
                        && HighResolution.on()) {
                        scaleEnabled.setBoolean(arg, true);
                    }
                    // 实验（第 321 轮）：实况开着时把普通拍照的请求尺寸抬到 25MP。
                    // 50M 节点被 eq111 挡掉，这一拍应落到 ALGO_HYBRIDRAW_DAYTIME_2DOL 的
                    // 2 曝光 FULL_QBC 计划上；目的是看它能不能出真 25MP、会不会黑。
                    // 只认 marker，删掉即回原状（请求尺寸回到相机给的值）。
                    if (PROBE.exists() && "photo_mode".equals(mode)
                        && XposedHelpers.getBooleanField(arg, "mbIsLivePhotoOn")) {
                        probeLive25(arg);
                    }
                    // Tele: let the SDK resize the 50MP plan down to 25MP (marker gated).
                    Tele25Mp.markDownscale(arg, downscale, featureType);
                    return;
                }
            }
        });
    }
}
