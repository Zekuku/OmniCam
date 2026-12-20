package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * POP feature support that lives in the camera SDK's vendor-tag config.
 *
 * <p>The SDK's {@code CommonUtil.getConfigBooleanValue} reads {@code ApsUtils.getVendorTagConfig},
 * not {@code CameraConfig}. The hook in {@code NaturalMode} only answers app-side CameraConfig
 * checks, so the SDK still saw no {@code com.oplus.feature.retro.camera.support} on lafa and
 * {@code FilterProcessUnitSDK.drawPreview} took the else branch: it did not split
 * {@code <filter>,RETRO_FILTER_SOFT} and did not send the retro LightFlow/Polaroid preview
 * parameters. The same key is set in the Opus/Muse oplus_camera_config.
 *
 * <p>Only this one key is answered true, and only while the module's POP gate is on. Do not answer
 * {@code com.oplus.feature.soft.light.filter.support}: it changes soft-light filters and dual-LUT
 * interpolation in every mode and is not needed for retro soft focus (the SDK gate is an OR).
 */
public final class PopSdkConfig {
    private static final String TAG = "PopSdkConfig";
    private static final String APS_UTILS =
            "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsUtils";
    private static final String KEY_RETRO_CAMERA = "com.oplus.feature.retro.camera.support";

    private static volatile boolean logged;

    private PopSdkConfig() {}

    public static void installCamera(ClassLoader classLoader) {
        if (!PopGate.enabled()) {
            Log.i(TAG, "POP off: SDK config hook not installed");
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(APS_UTILS, classLoader, "getVendorTagConfig",
                    String.class, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args.length == 0 || !(param.args[0] instanceof String)) return;
                            if (!KEY_RETRO_CAMERA.equals(param.args[0])) return;
                            param.setResult("1");
                            if (!logged) {
                                logged = true;
                                Log.i(TAG, "SDK vendor tag " + KEY_RETRO_CAMERA + "=1");
                            }
                        }
                    });
            Log.i(TAG, "installed");
        } catch (Throwable error) {
            Log.e(TAG, "ApsUtils.getVendorTagConfig unavailable", error);
        }
    }
}
