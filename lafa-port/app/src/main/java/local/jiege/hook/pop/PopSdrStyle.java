package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.util.ArrayList;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * POP capture style: Ultra HDR by default, SDR when the module's "POP 使用 SDR 风格" switch is on.
 *
 * The camera decides whether a capture sets ULTRA_HDR_ENABLE from the capture HDR list
 * {@code com.oplus.camera.capture.hdr.cap.mode.value} (read through {@code CameraConfig.list}).
 * The stock list does not contain retroCamera, so POP used to capture SDR. This hook keeps
 * retroCamera in that list for the HDR default, and removes it when the SDR switch is on.
 *
 * The list is read when a camera session is created, so a change applies after switching mode or lens.
 */
public final class PopSdrStyle {
    private static final String TAG = "PopPort";
    private static final String CAPTURE_HDR_MODES = "com.oplus.camera.capture.hdr.cap.mode.value";
    private static final String POP_MODE = "retroCamera";
    /** Experiment (round 65): force SDR to test the engine's BasicTone path with Muse's NOPs. */
    private static final java.io.File FORCE_SDR =
        new java.io.File("/data/user/0/com.oplus.camera/files/jiege/pop_sdr_force");
    private static boolean logged;

    private PopSdrStyle() {}

    public static void installCamera(ClassLoader classLoader) throws Throwable {
        XposedBridge.hookMethod(Symbols.get().method("CameraConfig.list"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!CAPTURE_HDR_MODES.equals(param.args[0]) || !(param.getResult() instanceof List)) return;
                List<?> modes = (List<?>) param.getResult();
                // Experiment marker: force the SDR style without touching the settings store.
                boolean sdr = Settings.get(ModuleSettings.POP_SDR_STYLE) || FORCE_SDR.exists();
                boolean contains = modes.contains(POP_MODE);
                List<Object> result = null;
                if (sdr && contains) {
                    result = new ArrayList<>(modes);
                    result.remove(POP_MODE);
                } else if (!sdr && !contains) {
                    result = new ArrayList<>(modes);
                    result.add(POP_MODE);
                }
                if (result != null) {
                    param.setResult(result);
                    Log.i(TAG, "capture hdr modes " + (sdr ? "SDR" : "HDR") + ": " + modes + " -> " + result);
                } else if (!logged) {
                    logged = true;
                    Log.i(TAG, "capture hdr modes already " + (sdr ? "SDR" : "HDR") + ": " + modes);
                }
            }
        });
        Log.i(TAG, "POP capture style hook installed (HDR default)");
    }
}
