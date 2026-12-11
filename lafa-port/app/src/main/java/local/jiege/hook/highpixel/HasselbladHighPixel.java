package local.jiege.hook.highpixel;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * 哈苏超清：向相机的 vendor tag 表注入实况规格和模式支持。
 *
 * <p>SDK 通过 {@code ApsUtils.getConfigData(Context)} 读取供
 * {@code ApsUtils.initConfigData} 填入 vendor tag 表的 JSON。挂在读取完成、解析之前，
 * 避免改写 {@code UpdateHelper} 同时负责读取的其他配置。
 * 核心配置来自 OP Camera PRO 3.3.20（见
 * {@code artifacts/live-quality/opcam-reverse.md} §1.2）；其中
 * {@code com.oplus.high.livephoto.back.previewsize = 4096x3072} 会被高像素模式的
 * {@code um.s.Q2()} 读走，会话预览流因此从 1920×1440 变成 4096×3072（真 12MP）。
 *
 * <p>本类只做「喂 tag」，不碰会话、不碰 ImageReader、不碰 usecase。
 * 开关：模块设置「拍摄 → 哈苏超清 → 哈苏超清」（{@code ModuleSettings.HASSELBLAD_HP}）；
 * 另外 marker {@code hasselblad_hp} 可强制打开（实验用）。关掉后重启相机即回原厂。
 */
public final class HasselbladHighPixel {
    private static final String TAG = "HasselbladHP";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String APS_UTILS =
        "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsUtils";

    /** 哈苏超清与实况配置，picturesize 默认 12MP。 */
    private static final String[][] TAGS = {
        {"com.oplus.camera.hasselblad.super.definition.support", "Byte", "1"},
        {"com.oplus.high_pixel.global.ev.support", "Byte", "1"},
        {"com.oplus.high.livephoto.picturesize", "Int32", "4096x3072"},
        {"com.oplus.down.scale.custom.imagesizes", "Int32",
            "4096x3072x4096x2304x4096x1880x3072x3072"},
        {"com.oplus.front.down.scale.custom.imagesizes", "Int32",
            "3280x2464x3280x1848x3280x1490x2464x2464"},
        {"com.oplus.camera.hasslblad.livephoto.capture.interval", "Int32", "1000"},
        {"com.oplus.support.highpixel.gesture_shutter", "Int32", "1"},
        {"com.oplus.high.livephoto.back.previewsize", "Int32", "4096x3072"},
        {"com.oplus.camera.highpixel.livephoto.video.max.duration", "Int32", "3000"},
        {"com.oplus.camera.livephoto.pts.use.timestamp", "Int32", "1"},
        {"com.oplus.camera.high.pixel.mode.4k.live.support", "Byte", "1"},
        {"com.oplus.camera.4klive.kill.app.list", "String", "com.oplus.games"},
        {"com.oplus.camera.livephoto.support", "Byte", "1"},
        {"com.oplus.camera.livephoto.clear.video", "Byte", "1"},
        {"com.oplus.camera.livephoto.mastermode.support", "Byte", "1"},
        {"com.oplus.camera.livephoto.gyro.threshould.vector", "Float", "2.6, 2.6"},
        {"com.oplus.camera.livephoto.sub.video.height", "Byte", "1440"},
        {"com.oplus.camera.livephoto.audio.sample.rate", "Int32", "16000"},
    };

    private static File marker;
    private static long checkedAt;
    private static boolean on;
    private static boolean logged;

    private HasselbladHighPixel() {}

    public static void installCamera(ClassLoader classLoader) {
        marker = new File(ROOT, "hasselblad_hp");
        refresh();
        // The APS patches run in native code (apsDecryptBuff); they can only see files, so mirror
        // the switch into the two markers before the camera reads its configs:
        //   hp_aps_nonzl  daytime hybridraw plan: ZSL bracket -> non-ZSL
        //   hp_aps_ev     HR_REAR_50M / HQRAW plans: EV -18 -> 0 (black cover in bright scenes)
        //   hp_aps_nohqraw  live photo in 哈苏超清: HQRAW's QBC plan (bracket 35 / feature 60)
        //                 writes a 12MP stage-one while the pipeline expects the requested size
        //                 (50MP live -> all-zero 6144x8192; 12MP live -> all-zero 3072x4096).
        //                 Gate it on live=false so the camera falls back to the binning plan.
        //                 Live off is untouched: 50MP QBC still is the real remosaic.
        for (String flag : new String[] {"hp_aps_nonzl", "hp_aps_ev"}) {
            File nativeFlag = new File(ROOT, flag);
            try {
                if (on) {
                    nativeFlag.createNewFile();
                } else {
                    nativeFlag.delete();
                }
            } catch (Throwable ignored) {
            }
        }
        File hqrawFlag = new File(ROOT, "hp_aps_nohqraw");
        try {
            if (on) {
                hqrawFlag.createNewFile();
            } else {
                hqrawFlag.delete();
            }
        } catch (Throwable ignored) {
        }
        // 放宽真 50MP 成片限制（第 217 轮起）：native 侧放宽 HQRAW 的门槛，覆盖 0.9×/1×/1.7×/2.7×/3×/5.4×。
        // 这个 marker 同时也是「哈苏超清开着」的代理——native 读不到 App 的设置，所以只有在这里
        // （on 为真 = 哈苏超清开着）才建，关掉任一项都删掉，回到原厂判断。
        File forceFlag = new File(ROOT, "hp_force_hqraw");
        boolean force = false;
        try {
            force = on && Settings.get(ModuleSettings.HASSELBLAD_HP_FORCE_HQRAW);
            if (force) {
                forceFlag.createNewFile();
            } else {
                forceFlag.delete();
            }
        } catch (Throwable ignored) {
        }
        // 「放宽真 50MP 成片限制」：五个滑块的值写进 hp_gates，native 在解密决策配置时读它，
        // 取代固定的 999.0 / 99999 / 999999；同时把主摄/长焦的 zoomRatio 窗口抬到 2.05，让
        // 1.7×（APS 倍率 2.0）走主摄那套门槛、5.4×（APS 倍率 1.8）走长焦那套。关掉开关就删文件。
        File gatesFlag = new File(ROOT, "hp_gates");
        try {
            if (force) {
                writeGates(gatesFlag);
            } else {
                gatesFlag.delete();
            }
        } catch (Throwable error) {
            // 写失败必须删掉旧文件：否则 native 会继续吃上一次的阈值，滑块改了也不生效。
            Log.e(TAG, "custom HQRAW gates write failed; deleted stale file", error);
            gatesFlag.delete();
            new File(ROOT, "hp_gates.tmp").delete();
        }
        // 5.4× 长焦档（130mm）：native 的 APS 判决补丁只在长焦请求 1.8 时绕开 HQRAW，
        // 否则那一档会落到 94/35 并出全白片。开关 = 哈苏超清 + 焦段拓展，和轮盘那一档同源。
        File tele54Flag = new File(ROOT, "hp_tele54_binning");
        try {
            if (on && Settings.get(ModuleSettings.HP_ZOOM_EXTEND)) {
                tele54Flag.createNewFile();
            } else {
                tele54Flag.delete();
            }
        } catch (Throwable ignored) {
        }
        // 2×/6× 走 QBC（第 294 轮实验）只留 native 补丁 + 手工 marker（hp_qbc_2x / hp_qbc_6x），
        // 不再映射到模块设置：上机证明 2.2857× 的 QBC 读出是坏图（见 artifacts/hp-2x-qbc/README.md），
        // 不给用户一个「开了就拍坏片」的开关。
        Log.guard(TAG, "APS vendor tag patch", () -> {
            XposedHelpers.findAndHookMethod(APS_UTILS, classLoader, "getConfigData",
                Context.class, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        patch(param);
                    }
                });
            Log.i(TAG, "installed, on=" + on);
        });
    }

    /**
     * 写五个门槛值（每行一个 {@code key=value}），给 native 的 {@code patchApsHqrawForce} 读。
     * 先写临时文件再改名，避免 native 读到半截内容；写不进去就删掉旧文件，让 native 退回固定值。
     */
    private static void writeGates(File file) throws Exception {
        // 滑块最小值 = 原厂门槛；老版本存过更低的值也在这里抬回原厂，避免绕过 UI 的 min。
        int gain = Math.max(Settings.getInt(ModuleSettings.HP_GATE_GAIN),
            ModuleSettings.HP_GATE_GAIN_FACTORY);
        int luxMain = Math.max(Settings.getInt(ModuleSettings.HP_GATE_LUX_MAIN),
            ModuleSettings.HP_GATE_LUX_MAIN_FACTORY);
        int isoMain = Math.max(Settings.getInt(ModuleSettings.HP_GATE_ISO_MAIN),
            ModuleSettings.HP_GATE_ISO_MAIN_FACTORY);
        int luxTele = Math.max(Settings.getInt(ModuleSettings.HP_GATE_LUX_TELE),
            ModuleSettings.HP_GATE_LUX_TELE_FACTORY);
        int isoTele = Math.max(Settings.getInt(ModuleSettings.HP_GATE_ISO_TELE),
            ModuleSettings.HP_GATE_ISO_TELE_FACTORY);
        StringBuilder text = new StringBuilder();
        text.append("gain=")
            .append(gain >= ModuleSettings.HP_GATE_GAIN_UNLIMITED
                ? "999.0" : String.format(Locale.ROOT, "%.1f", gain / 10.0))
            .append('\n');
        text.append("lux_main=")
            .append(luxMain >= ModuleSettings.HP_GATE_LUX_UNLIMITED
                ? "99999" : Integer.toString(Math.max(0, luxMain)))
            .append('\n');
        text.append("iso_main=")
            .append(isoMain >= ModuleSettings.HP_GATE_ISO_UNLIMITED
                ? "999999" : Integer.toString(Math.max(0, isoMain)))
            .append('\n');
        text.append("lux_tele=")
            .append(luxTele >= ModuleSettings.HP_GATE_LUX_UNLIMITED
                ? "99999" : Integer.toString(Math.max(0, luxTele)))
            .append('\n');
        text.append("iso_tele=")
            .append(isoTele >= ModuleSettings.HP_GATE_ISO_UNLIMITED
                ? "999999" : Integer.toString(Math.max(0, isoTele)))
            .append('\n');
        File parent = file.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new IllegalStateException("hp_gates parent missing");
        }
        File tmp = new File(parent, file.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.toString().getBytes(StandardCharsets.UTF_8));
        }
        boolean written = tmp.renameTo(file);
        if (!written) {
            file.delete();
            written = tmp.renameTo(file);
        }
        if (!written) {
            tmp.delete();
            throw new IOException("hp_gates rename failed");
        }
        Log.i(TAG, "custom HQRAW gates " + text.toString().replace('\n', ' '));
    }

    private static void patch(XC_MethodHook.MethodHookParam param) {
        if (!refresh()) return;
        Object result = param.getResult();
        if (!(result instanceof String)) return;
        String json = stripBom((String) result);
        if (json.isEmpty()) return;
        try {
            // oplus_camera_config 解密后就是一个 JSON 数组（VendorTag 列表本身）；
            // 其它配置（如带 file_data 的对象）走另一条分支。
            JSONArray data;
            JSONObject root = null;
            if (json.charAt(0) == '[') {
                data = new JSONArray(json);
            } else if (json.charAt(0) == '{') {
                root = new JSONObject(json);
                data = root.optJSONArray("file_data");
            } else {
                return;
            }
            if (data == null) return;
            // 原厂已有的键（比如 com.oplus.high.picturesize）要覆盖值，不能跳过。
            Map<String, JSONObject> existing = new HashMap<>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item != null) existing.put(item.optString("VendorTag"), item);
            }
            int changed = 0;
            String pictureSize = null;
            // 实验：实况静止图尺寸。默认 12MP（4096×3072，黑封面最少）；hp_live_50mp 打开时给 50MP。
            boolean fiftyMp = new File(ROOT, "hp_live_50mp").exists()
                || Settings.get(ModuleSettings.HASSELBLAD_HP_50M_LIVE);
            for (String[] tag : TAGS) {
                JSONObject item = existing.get(tag[0]);
                if (item == null) {
                    item = new JSONObject();
                    item.put("VendorTag", tag[0]);
                    data.put(item);
                }
                String value = tag[2];
                if (fiftyMp && "com.oplus.high.livephoto.picturesize".equals(tag[0])) {
                    value = "8192x6144";
                }
                item.put("Type", tag[1]);
                item.put("Count", "1");
                item.put("Value", value);
                if ("com.oplus.high.livephoto.picturesize".equals(tag[0])) pictureSize = value;
                changed++;
            }
            if (changed == 0) return;
            param.setResult(root != null ? root.toString() : data.toString());
            if (!logged) {
                logged = true;
                Log.i(TAG, "patched " + changed + " vendor tags (live still " + pictureSize
                    + ", preview 4096x3072)");
            }
        } catch (Throwable error) {
            Log.e(TAG, "patch config", error);
        }
    }

    /** 相机配置 JSON 带 UTF-8 BOM（ApsUtils.getJsonObject 也会先剥掉它）。 */
    private static String stripBom(String text) {
        int start = 0;
        while (start < text.length() && (text.charAt(start) == '\uFEFF'
            || Character.isWhitespace(text.charAt(start)))) {
            start++;
        }
        return start == 0 ? text : text.substring(start);
    }

    private static synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < 500) return on;
        checkedAt = now;
        boolean wasOn = on;
        on = (marker != null && marker.exists())
            || Settings.get(ModuleSettings.HASSELBLAD_HP);
        if (wasOn != on) logged = false;
        return on;
    }
}
