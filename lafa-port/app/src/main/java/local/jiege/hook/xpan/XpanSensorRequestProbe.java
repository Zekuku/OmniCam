package local.jiege.hook.xpan;

import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import local.jiege.hook.common.Log;

/** Reads still-capture metadata before the original camera SDK wraps it for APS. */
final class XpanSensorRequestProbe {
    private static final String TAG = "XpanSensorRequest";
    private static final File ENABLED = new File(
        "/data/user/0/com.oplus.camera/files/jiege/xpan_raw16_probe");
    private static final File COMPARE_HP = new File(
        "/data/user/0/com.oplus.camera/files/jiege/xpan_raw16_compare_hp");
    private static final File XPAN_SESSION = new File(
        "/data/user/0/com.oplus.camera/files/jiege/xpan_raw_case");
    private static final Set<String> VENDOR_KEYS = Set.of(
        "org.quic.camera2.tuning.mode.TuningMode",
        "com.qti.chi.ChromatixTuningTool.ChromatixMetadata",
        "org.codeaurora.qcamera3.sensor_meta_data.sensor_mode_index",
        "org.quic.camera.blacklevel.BlackLevelOffsetTag",
        "com.oplus.operation.mode",
        "com.oplus.sensor.mode",
        "com.oplus.sensor.mode.list",
        "com.oplus.sensor.mode.list.result",
        "com.oplus.raw16.valid.bpp",
        "com.oplus.quad2binning",
        "com.oplus.capture.mipiraw.online.bpc");

    private XpanSensorRequestProbe() {}

    static void install(ClassLoader loader) {
        if (!ENABLED.isFile()) return;
        boolean compareHp = COMPARE_HP.isFile();
        AtomicInteger logged = new AtomicInteger();
        Log.guard(TAG, "still Camera2 result", () -> XposedHelpers.findAndHookMethod(
            "com.oplus.ocs.camera.producer.device.Camera2Impl$CaptureCallback", loader,
            "onCaptureCompleted", CameraCaptureSession.class, CaptureRequest.class,
            TotalCaptureResult.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    CaptureRequest request = (CaptureRequest) param.args[1];
                    TotalCaptureResult result = (TotalCaptureResult) param.args[2];
                    if (request == null || result == null || logged.get() >= 16) return;
                    Object tag = request.getTag();
                    if (tag == null) return;
                    try {
                        Object mode = XposedHelpers.getObjectField(tag, "mCaptureMode");
                        // The stock SDK uses this still callback in XPAN too. Its request mode
                        // comes from the capture tag and can differ from the active camera mode.
                        boolean xpanSession = XPAN_SESSION.isFile();
                        if (!xpanSession && !(compareHp && "high_pixel_mode".equals(mode))) return;
                        if (logged.getAndIncrement() >= 16) return;
                        StringBuilder line = new StringBuilder("request xpanSession=")
                            .append(xpanSession).append(" mode=").append(mode)
                            .append(" frame=").append(result.getFrameNumber())
                            .append(" feature=").append(XposedHelpers.getIntField(tag, "mApsDecisionFeatureType"))
                            .append(" format=").append(XposedHelpers.getIntField(tag, "mRequestFormat"))
                            .append(" sensor=").append(XposedHelpers.getIntField(tag, "mCaptureSensorMode"))
                            .append(" sensorList=").append(Arrays.toString((int[])
                                XposedHelpers.getObjectField(tag, "mCaptureSensorModeList")));
                        for (CaptureRequest.Key<?> key : request.getKeys()) {
                            if (VENDOR_KEYS.contains(key.getName())) {
                                append(line, key.getName(), request.get(key));
                            }
                        }
                        Log.i(TAG, line.toString());
                        logResult("logical", result);
                        result.getPhysicalCameraResults().forEach(XpanSensorRequestProbe::logResult);
                    } catch (Throwable error) {
                        if (logged.getAndIncrement() < 16) Log.e(TAG, "still capture", error);
                    }
                }
            }));
    }

    private static void logResult(String camera, CaptureResult result) {
        StringBuilder line = new StringBuilder("result camera=").append(camera)
            .append(" frame=").append(result.getFrameNumber())
            .append(" time=").append(result.get(CaptureResult.SENSOR_TIMESTAMP))
            .append(" exposure=").append(result.get(CaptureResult.SENSOR_EXPOSURE_TIME))
            .append(" sensitivity=").append(result.get(CaptureResult.SENSOR_SENSITIVITY))
            .append(" black=").append(Arrays.toString(result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)))
            .append(" gains=").append(result.get(CaptureResult.COLOR_CORRECTION_GAINS));
        for (CaptureResult.Key<?> key : result.getKeys()) {
            if (VENDOR_KEYS.contains(key.getName())) append(line, key.getName(), result.get(key));
        }
        Log.i(TAG, line.toString());
    }

    private static void append(StringBuilder line, String key, Object value) {
        line.append(' ').append(key).append('=');
        if (value instanceof byte[] bytes) {
            line.append("n=").append(bytes.length).append(" hash=").append(Arrays.hashCode(bytes))
                .append(" head=").append(Arrays.toString(Arrays.copyOf(bytes, Math.min(16, bytes.length))));
        } else if (value instanceof int[] words) {
            line.append(Arrays.toString(words));
        } else {
            line.append(value);
        }
    }
}
