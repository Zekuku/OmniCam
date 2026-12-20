package local.jiege.hook.main25;

import android.util.Size;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import local.jiege.hook.common.HighResolution;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * Main camera: deliver the true 50MP remosaic capture as a 5888x4416 (25MP) file.
 *
 * <p>Measured 2026-12-01 (round 260): at 1x in normal photo the APS decision is already the remosaic
 * plan (featureType 60, MakerNote fType 60 / bkMode 35, algo chain without 45). The file was only
 * 3072x4096 because {@code ApsProcessor.updateUpscaleSize} sizes featureType 60 from
 * {@code Util.getHighPixelPictureSize}; for the main camera that falls back to
 * {@code com.oplus.high.picturesize = 8192x6144} and the SDK's fixed halving lands on 4096x3072.
 * Asking for 11776x8832 makes the same halving land on 5888x4416 while the capture stays 50MP —
 * exactly the mechanism used for the tele in Tele25Mp.
 *
 * <p>Gated by the 25MP switch, the camera's own 「超清优先」 (the camera only renders 25MP with its
 * high-resolution session on), the marker files/jiege/unlock25mp/main25 and the normal photo mode.
 * The marker is a mirror of the switch: Unlock25mp creates and deletes it (and puts it back if it
 * disappears), so A/B is done with the module switch rather than by deleting the file.
 */
public final class Main25Mp {
    private static final String TAG = "Main25Mp";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/unlock25mp/main25");
    private static final File LIVE_MODE =
        new File("/data/user/0/com.oplus.camera/files/jiege/live_mode");
    private static final long CHECK_MS = 500;
    private static final AtomicBoolean logged = new AtomicBoolean();
    private static long checkedAt;
    private static long sizeLoggedAt;
    private static String lastSize;
    private static boolean photoMode;
    private static boolean retroMode;
    private static long retroCheckedAt;

    private static java.lang.reflect.Field fieldOrNull(Class<?> type, String name) {
        try {
            return XposedHelpers.findField(type, name);
        } catch (Throwable missing) {
            return null;
        }
    }

    private Main25Mp() {}

    static boolean enabled() {
        return Settings.get(ModuleSettings.UNLOCK_25MP) && HighResolution.on() && MARKER.exists()
            && inPhotoMode();
    }

    /**
     * POP: the same 50MP -> 25MP delivery, switched by「POP 高像素」. The thresholds for when the
     * remosaic capture is allowed stay with「放宽 25MP 成片限制」(Unlock25mp), exactly like photo
     * mode — this class only turns the capture the vendor already took into a 25MP file.
     */
    static boolean popEnabled() {
        return Settings.get(ModuleSettings.POP_HIGH_PIXEL) && inRetroMode();
    }

    private static boolean inRetroMode() {
        long now = System.currentTimeMillis();
        if (now - retroCheckedAt < CHECK_MS) return retroMode;
        retroCheckedAt = now;
        retroMode = false;
        try (FileInputStream in = new FileInputStream(LIVE_MODE)) {
            byte[] buf = new byte[16];
            int n = in.read(buf);
            if (n > 0) {
                retroMode = new String(buf, 0, n, StandardCharsets.UTF_8).trim()
                    .startsWith("retroCamera");
            }
        } catch (Throwable ignored) {
            // No signal yet: stay conservative.
        }
        return retroMode;
    }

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
            // No signal yet: stay conservative.
        }
        return photoMode;
    }

    /** Called from the capture hook with the request tag; enables the SDK's halving step. */
    static void markDownscale(Object tag, java.lang.reflect.Field downscale,
        java.lang.reflect.Field featureType, java.lang.reflect.Field pipeline) {
        if ((!enabled() && !popEnabled()) || tag == null || downscale == null) return;
        try {
            if (featureType != null && featureType.getInt(tag) != 60) return;
            if (pipeline != null && pipeline.getInt(tag) != 1) return;
            if ((Boolean) downscale.get(tag)) return;
            downscale.setBoolean(tag, true);
            Log.i(TAG, "mbOutputSizeDownScaleEnable on for the main remosaic plan");
        } catch (Throwable error) {
            Log.e(TAG, "mark downscale", error);
        }
    }

    public static void install(ClassLoader classLoader) {
        Log.guard(TAG, "capture downscale", () -> {
            Class<?> processor = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
            Class<?> tagType = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.CameraRequestTag", classLoader);
            java.lang.reflect.Field downscale = fieldOrNull(tagType, "mbOutputSizeDownScaleEnable");
            java.lang.reflect.Field featureType = fieldOrNull(tagType, "mApsDecisionFeatureType");
            java.lang.reflect.Field pipeline = fieldOrNull(tagType, "mMasterPipeline");
            XposedBridge.hookAllMethods(processor, "createMetaItemInfo", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    for (Object arg : param.args) {
                        if (!tagType.isInstance(arg)) continue;
                        markDownscale(arg, downscale, featureType, pipeline);
                        return;
                    }
                }
            });
        });
        Log.guard(TAG, "high pixel size", () -> {
            Class<?> util = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.Util", classLoader);
            XposedBridge.hookAllMethods(util, "getHighPixelPictureSize", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!enabled() && !popEnabled()) return;
                    String cameraType = param.args.length > 0 && param.args[0] instanceof String
                        ? (String) param.args[0] : "?";
                    int pipeline = param.args.length > 1 && param.args[1] instanceof Integer
                        ? (Integer) param.args[1] : -1;
                    // Main camera only. The tele (pipeline 2) has its own owner (Tele25Mp).
                    if (pipeline != 1) {
                        if (logged.compareAndSet(false, true)) {
                            Log.i(TAG, "skip " + cameraType + "/" + pipeline + " " + param.getResult());
                        }
                        return;
                    }
                    // One line per second at most: the hook runs on every request rebuild.
                    String text = cameraType + "/" + pipeline + " " + param.getResult();
                    long now = System.currentTimeMillis();
                    if (!text.equals(lastSize) || now - sizeLoggedAt >= 1000) {
                        lastSize = text;
                        sizeLoggedAt = now;
                        Log.i(TAG, text + " -> 11776x8832");
                    }
                    param.setResult(new Size(11776, 8832));
                }
            });
        });
    }
}
