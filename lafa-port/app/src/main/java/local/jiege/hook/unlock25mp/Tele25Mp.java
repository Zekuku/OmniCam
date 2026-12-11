package local.jiege.hook.unlock25mp;

import android.util.Size;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import local.jiege.hook.common.HighResolution;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * Tele: keep the real 50MP remosaic capture, deliver a 25MP file (Zeku's call).
 *
 * <p>At 3x the plan is featureType 60 (real remosaic) and the file would be 8192x6144. The saved
 * size is decided in {@code ApsProcessor.setCropSize}: it takes the delivered size from the
 * config table {@code KEY_DOWN_SCALE_CUSTOM_SIZE} (this ROM does not set
 * {@code KEY_SAT_STREAM_USE_TARGET_CAMERA}), and when that table is missing it falls back to
 * {@code highPixelSize / 2} — measured 2026-12-01: 8192x6144 became 4096x3072, and a 5888x4416
 * high-pixel size became 2944x2208. So the table, not the request size, is the right knob: the
 * capture stays 50MP and only the delivered file is resized.
 *
 * <p>Gated by the 25MP switch, the camera's own 「超清优先」 (off = stock sizes), the marker
 * files/jiege/unlock25mp/tele25 and the normal photo mode (live_mode = common), so 哈苏超清 and
 * other modes keep their sizes. The marker is a mirror of the switch: Unlock25mp creates and
 * deletes it (and puts it back if it disappears), so A/B is done with the module switch rather
 * than by deleting the file.
 */
final class Tele25Mp {
    private static final String TAG = "Tele25Mp";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/unlock25mp/tele25");
    private static final File LIVE_MODE =
        new File("/data/user/0/com.oplus.camera/files/jiege/live_mode");
    /** APS feature type of the real remosaic (50MP) plan on this device. */
    private static final int FEATURE_REMOSAIC = 60;
    private static final long CHECK_MS = 500;
    private static final AtomicBoolean logged = new AtomicBoolean();
    private static final AtomicBoolean seenCustom = new AtomicBoolean();
    private static final java.util.Set<String> seenKeys = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private static long checkedAt;
    private static boolean photoMode;

    private Tele25Mp() {}

    static boolean enabled() {
        return Settings.get(ModuleSettings.UNLOCK_25MP) && HighResolution.on() && MARKER.exists()
            && inPhotoMode();
    }

    /** True when the camera is in the normal photo mode (live_mode = common), not 哈苏超清 etc. */
    private static boolean inPhotoMode() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < CHECK_MS) return photoMode;
        checkedAt = now;
        photoMode = false;
        try (FileInputStream in = new FileInputStream(LIVE_MODE)) {
            byte[] buf = new byte[16];
            int n = in.read(buf);
            if (n > 0) {
                photoMode = new String(buf, 0, n, StandardCharsets.UTF_8).trim().equals("common");
            }
        } catch (Throwable ignored) {
            // No signal yet: stay conservative and leave the stock behaviour.
        }
        return photoMode;
    }

    static void install(ClassLoader classLoader) {
        Log.guard(TAG, "high pixel size", () -> {
            Class<?> util = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.Util", classLoader);
            XposedBridge.hookAllMethods(util, "getHighPixelPictureSize", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!enabled()) return;
                    Object cameraType = param.args.length > 0 ? param.args[0] : null;
                    int pipeline = param.args.length > 1 && param.args[1] instanceof Integer
                        ? (Integer) param.args[1] : -1;
                    // masterPipeline 2 is the tele unit; the type itself is rear_sat on this ROM.
                    if (pipeline != 2) return;
                    // Why 2x: ApsProcessor.setCropSize() delivers highPixelSize/2 when the ROM has no
                    // down-scale size table (lafa has none — measured 2026-12-01: 8192x6144 landed as
                    // 4096x3072 and 5888x4416 as 2944x2208). Asking for 11776x8832 makes that fixed
                    // halving land on 5888x4416; 11776x8832 is still inside the tele's 16384x12288
                    // readout, so nothing is upscaled.
                    Log.i(TAG, cameraType + "/" + pipeline + " " + param.getResult() + " -> 11776x8832");
                    param.setResult(new Size(11776, 8832));
                }
            });
        });
    }

    /** Called from the capture hook with the request tag; enables the SDK's downscale step. */
    static void markDownscale(Object tag, Field downscale, Field featureType) {
        if (!enabled() || tag == null || downscale == null) return;
        try {
            if (featureType != null && featureType.getInt(tag) != FEATURE_REMOSAIC) return;
            if ((Boolean) downscale.get(tag)) return;
            downscale.setBoolean(tag, true);
            Log.i(TAG, "mbOutputSizeDownScaleEnable on for the remosaic plan");
        } catch (Throwable error) {
            Log.e(TAG, "mark downscale", error);
        }
    }
}