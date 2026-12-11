package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * POP high pixel (lafa): with the module switch on, a POP capture in good light is saved at photo
 * mode's 25M size (4416x5888, ~26MP) instead of POP's stock 12.5M (3072x4096).
 *
 * <p>Two things had to be borrowed from photo mode:
 * <ol>
 *   <li>the request must ask APS for the upscale ({@code CameraRequestTag.mbScaleEnable}); retro
 *       mode leaves it false, so photo mode's 「超清优先」 path never runs for POP. The bit is set
 *       after {@code ApsProcessor.createMetaItemInfo}, the same place the 25MP unlock hooks it;</li>
 *   <li>{@code ApsProcessor.updateUpscaleSize} only applies the 25M output size for
 *       photo/super-text requests, so while that call runs a POP request is presented as
 *       photo_mode (restored right after).</li>
 * </ol>
 *
 * <p>Captures with a face are upscaled too (Muse parity). That needs one extra step: POP's rear
 * face retouch node ({@code aps_algo_facebase_retouch}, libOPAlgoCamAiUnifySkin) is built for the
 * stock 12.5M 8-bit buffer and reads past a 25M image (SIGSEGV in
 * {@code fp16Tofp32_neon_accelerate_convert}). Muse removes that node from every rear POP capture;
 * this port never installed that guard, so the node is dropped here for the captures that are
 * actually upscaled, and only when a face is in frame. Stock 12.5M captures (switch off, dark
 * scenes fall back there on their own) and the front camera keep the stock pipeline.
 */
final class PopHighPixel {
    private static final String TAG = "PopPort";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String PHOTO_MODE = "photo_mode";
    private static final String FACE_RETOUCH = "aps_algo_facebase_retouch";
    private static final String SAVED_MODE = "pop.captureMode";

    /** Diagnostics fields, resolved once: null when this build names them differently. */
    private static Object algoListKey;
    private static Object faceRetouchKey;

    private PopHighPixel() {}

    static void install(ClassLoader classLoader) {
        Class<?> processor = XposedHelpers.findClass(SDK + "consumer.ApsProcessor", classLoader);
        Class<?> tagClass = XposedHelpers.findClass(SDK + "common.util.CameraRequestTag", classLoader);
        try {
            Class<?> keys = XposedHelpers.findClass(SDK + "common.util.ParameterKeys", classLoader);
            algoListKey = XposedHelpers.getStaticObjectField(keys, "KEY_CAPTURE_ALGO_LIST");
            faceRetouchKey = XposedHelpers.getStaticObjectField(keys, "KEY_FACEBASE_RETOUCH_ENABLE");
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: face guard keys unavailable", error);
        }
        int hooked = 0;
        for (Method method : processor.getDeclaredMethods()) {
            if (!"updateUpscaleSize".equals(method.getName())) continue;
            Class<?>[] parameters = method.getParameterTypes();
            int tagIndex = -1;
            for (int i = 0; i < parameters.length; i++) {
                if (parameters[i] == tagClass) tagIndex = i;
            }
            if (tagIndex < 0) continue;
            final int index = tagIndex;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object tag = param.args[index];
                    if (tag == null || !popCapture(tag) || !highPixelWanted(tag)) return;
                    Object mode = XposedHelpers.getObjectField(tag, "mCaptureMode");
                    param.setObjectExtra(SAVED_MODE, mode);
                    XposedHelpers.setObjectField(tag, "mCaptureMode", PHOTO_MODE);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object mode = param.getObjectExtra(SAVED_MODE);
                    if (mode != null) XposedHelpers.setObjectField(param.args[index], "mCaptureMode", mode);
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("ApsProcessor.updateUpscaleSize(..., CameraRequestTag) not found");
        hookRequest(processor, tagClass);
        Log.i(TAG, "POP high pixel hook installed: methods=" + hooked
            + " setting=" + Settings.get(ModuleSettings.POP_HIGH_PIXEL));
    }

    /**
     * Photo mode asks APS for the 25M upscale through this bit; retro mode never does, so the
     * request would keep POP's 12.5M size no matter how the mode is named later. Set the same bit
     * after the metadata is built, exactly like NaturalMode's 25MP unlock does for photo mode.
     *
     * <p>Face captures first drop the rear face-retouch node: it overruns a 25M buffer. The log
     * line has the whole capture algorithm list so a device test can tell whether the node was
     * there at all.
     */
    private static void hookRequest(Class<?> processor, Class<?> tagClass) {
        XposedBridge.hookAllMethods(processor, "createMetaItemInfo", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object tag = null;
                for (Object arg : param.args) if (arg != null && tagClass.isInstance(arg)) tag = arg;
                if (tag == null || !popCapture(tag) || !highPixelWanted(tag)) return;
                boolean face;
                try {
                    face = XposedHelpers.getBooleanField(tag, "mbIsDetectFace");
                } catch (Throwable error) {
                    return;
                }
                if (face && rearCamera(tag)) dropFaceRetouch(param.getResult());
                try {
                    if (XposedHelpers.getBooleanField(tag, "mbScaleEnable")) return;
                    XposedHelpers.setBooleanField(tag, "mbScaleEnable", true);
                } catch (Throwable error) {
                    return;
                }
                Log.i(TAG, "POP high pixel: asking APS for the upscale (face=" + face + ")");
            }
        });
    }

    /** Removes the 12.5M-sized face retouch node (Muse's guard) and turns its switch off. */
    private static void dropFaceRetouch(Object meta) {
        if (meta == null || algoListKey == null) return;
        try {
            Object current = XposedHelpers.callMethod(meta, "get", algoListKey);
            if (!(current instanceof String[])) return;
            String[] algorithms = (String[]) current;
            List<String> kept = new ArrayList<>();
            for (String algorithm : algorithms) if (!FACE_RETOUCH.equals(algorithm)) kept.add(algorithm);
            if (kept.size() == algorithms.length) return;
            XposedHelpers.callMethod(meta, "setParameter", algoListKey,
                (Object) kept.toArray(new String[0]));
            Log.i(TAG, "POP high pixel with face: face retouch node dropped, was "
                + Arrays.toString(algorithms) + " now " + kept);
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: face retouch node not dropped", error);
        }
        if (faceRetouchKey == null) return;
        try {
            XposedHelpers.callMethod(meta, "setParameter", faceRetouchKey, Integer.valueOf(0));
            Log.i(TAG, "POP high pixel with face: face retouch switch off");
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: face retouch switch not cleared", error);
        }
    }

    private static boolean popCapture(Object tag) {
        Object mode = XposedHelpers.getObjectField(tag, "mCaptureMode");
        return mode instanceof String && ((String) mode).toLowerCase().contains("retro");
    }

    private static boolean rearCamera(Object tag) {
        try {
            return XposedHelpers.getIntField(tag, "mRearFrontCameraId") == 0;
        } catch (Throwable error) {
            return false;
        }
    }

    /**
     * Use the vendor's effective state for this request, after it has resolved the DataKey,
     * native/classical selection and default levels. APS consumes this same flag as beauty enable;
     * reading a saved state string here would miss the selected style and camera context.
     * A missing flag conservatively keeps stock resolution instead of enabling an unsafe upscale.
     */
    private static boolean highPixelWanted(Object tag) {
        if (!Settings.get(ModuleSettings.POP_HIGH_PIXEL)) return false;
        try {
            return !XposedHelpers.getBooleanField(tag, "mbFaceBeautyOpen");
        } catch (Throwable error) {
            return false;
        }
    }
}
