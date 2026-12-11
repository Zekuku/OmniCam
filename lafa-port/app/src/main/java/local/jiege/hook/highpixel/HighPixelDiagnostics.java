package local.jiege.hook.highpixel;

import de.robv.android.xposed.XC_MethodHook;
import java.io.File;
import de.robv.android.xposed.XposedHelpers;
import java.util.Arrays;
import local.jiege.hook.common.Log;

/**
 * One log line per 哈苏超清 capture request: what the app asked the algorithms for (live photo, picture
 * size, HDR / 10-bit, sensor sizes, palette / filter, algorithm list). Read with the LSPosed module log;
 * it is how live 50MP and live 25MP requests are compared.
 */
public final class HighPixelDiagnostics {
    private static final String TAG = "HighPixelRequest";
    private static final String MODE = "high_pixel_mode";
    /** Debug only: one log line per high-pixel capture while this marker exists. */
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/hp_request_log");
    private static final java.util.Map<String, Long> LOG_AT = new java.util.HashMap<>();

    private HighPixelDiagnostics() {}

    public static void install(ClassLoader classLoader) throws Throwable {
        Class<?> processor = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
        Class<?> tagClass = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.CameraRequestTag", classLoader);
        Class<?> keys = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.ParameterKeys", classLoader);
        final Object algorithmKey = XposedHelpers.getStaticObjectField(keys, "KEY_CAPTURE_ALGO_LIST");
        XposedHelpers.findAndHookMethod(processor, "createMetaItemInfo", tagClass, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!MARKER.exists()) return;
                try {
                    Object tag = param.args[0];
                    // TEMP (XPAN 偏紫排查): also log xpan_parallel requests so the two XPAN entry
                    // paths (cold launch vs photo->xpan hot switch) can be compared at request level.
                    Object capMode = XposedHelpers.getObjectField(tag, "mCaptureMode");
                    // TEMP (XPAN 偏紫排查): log every capture mode, throttled per mode, so the
                    // XPAN request can be compared with the photo request one field at a time.
                    String modeKey = String.valueOf(capMode);
                    long nowMs = System.currentTimeMillis();
                    synchronized (LOG_AT) {
                        Long last = LOG_AT.get(modeKey);
                        if (last != null && nowMs - last < 2000L) return;
                        LOG_AT.put(modeKey, nowMs);
                    }
                    Object aps = XposedHelpers.getObjectField(tag, "mApsRequestTag");
                    String algorithms = "?";
                    if (!param.hasThrowable() && param.getResult() != null) {
                        Object list = XposedHelpers.callMethod(param.getResult(), "get", algorithmKey);
                        algorithms = list instanceof String[] ? Arrays.toString((String[]) list) : String.valueOf(list);
                    }
                    Log.i(TAG, "mode=" + capMode
                        + " id=" + XposedHelpers.getIntField(tag, "mRequestId")
                        + " camera=" + XposedHelpers.getIntField(tag, "mRearFrontCameraId")
                        + " live=" + XposedHelpers.getBooleanField(tag, "mbIsLivePhotoOn")
                        + " pictureSize=" + XposedHelpers.getObjectField(aps, "mPictureSize")
                        + " highPictureSize=" + XposedHelpers.getBooleanField(aps, "mbHighPictureSizeEnable")
                        + " aiHighPixel=" + XposedHelpers.getBooleanField(aps, "mbAiHighPixelEnable")
                        + " tenBit=" + XposedHelpers.getBooleanField(tag, "mbPhoto10BitsEnable")
                        + " ultraHdr=" + XposedHelpers.getBooleanField(tag, "mbUltraHdrEnable")
                        + " rawSR=" + XposedHelpers.getBooleanField(tag, "mbRawSREnable")
                        // 2× 真像素专项（第 294 轮）：APS 这一拍判到哪个 featureType（60 = HQRAW QBC /
                        // 63 = 分箱+SR）。加在既有的一行日志里，字段读不到时退成 -1，不影响原来几项。
                        + " featureType=" + intField(tag, "mApsDecisionFeatureType")
                        + " sensorSizes=" + Arrays.toString((Object[]) XposedHelpers.getObjectField(tag, "mSensorSizes"))
                        + " evList=" + Arrays.toString((int[]) XposedHelpers.getObjectField(tag, "mCaptureEvList"))
                        + " palette=" + XposedHelpers.getBooleanField(tag, "mbPaletteEnable")
                        + " filterOpen=" + XposedHelpers.getBooleanField(tag, "mbFilterOpen")
                        + " filter=" + XposedHelpers.getObjectField(tag, "mFilterType")
                        + " softLight=" + XposedHelpers.getBooleanField(tag, "mbSoftLightOpen") + "/" + XposedHelpers.getObjectField(tag, "mSoftLightType")
                        + " algorithms=" + algorithms);
                } catch (Throwable error) {
                    Log.e(TAG, "log", error);
                }
            }
        });
        Log.i(TAG, "installed");
    }

    /** 反射读 int 字段；字段不在这版 SDK 上时退成 -1，别让整行日志失败。 */
    private static int intField(Object target, String name) {
        try {
            return XposedHelpers.getIntField(target, name);
        } catch (Throwable missing) {
            return -1;
        }
    }
}
