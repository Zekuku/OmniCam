package local.jiege.hook.palette;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * Adds aps_algo_color_palette to the capture algorithm list the app hands to APS.
 *
 * The entry is {@code com.oplus.ocs.camera.consumer.ApsProcessor.createMetaItemInfo(CameraRequestTag)}:
 * it is the single app-side capture meta builder ({@code ApsProcessor.startCapture} calls it and passes its
 * result straight to the adapter), so it is also the entry 哈苏超清 uses. The older photo-only path
 * ({@code BaseMode.pi(Bundle)}) cannot help there — {@code pi} only calls
 * {@code CameraUnitClient.setPreCaptureParams(Bundle)} and the high pixel mode never sends pre-capture
 * parameters, so APS builds its list with {@code getAlgoFromApp()} and the palette node never appears.
 *
 * Two app-side flags gate the insertion, exactly like the stock app gates its own nodes:
 * - the palette panel is in use ({@code tag.mbPaletteEnable});
 * - the app's capture config lists the node for this APS mode
 *   ({@code AlgoSwitchConfig.getSupportCaptureAlgo(mode, cameraId, "aps_algo_color_palette")}, which reads
 *   aps_capture_configs of oplus_camera_algo_switch_config).
 *
 * The node is inserted before aps_algo_face_info / aps_algo_post_proc, i.e. always before
 * aps_algo_hdr_transform: after the transform the buffer is already the JPEG/Ultra-HDR layout and the
 * hardware encoder rejects a 10-bit buffer (36 MB raw dump, ~13 s final).
 *
 * Default usable, one click off: the marker files/jiege/no_palette_capture skips it without a rebuild.
 * Debug: files/jiege/hp_entry_probe logs one read-only line per capture request while it exists.
 */
public final class PaletteCaptureMeta {
    private static final String TAG = "PaletteCapture";
    static final String PALETTE = "aps_algo_color_palette";

    private static final File OFF = new File("/data/user/0/com.oplus.camera/files/jiege/no_palette_capture");
    private static final File PROBE = new File("/data/user/0/com.oplus.camera/files/jiege/hp_entry_probe");
    private static final Set<Integer> seen = Collections.synchronizedSet(new HashSet<Integer>());

    private PaletteCaptureMeta() {}

    public static void installCamera(ClassLoader classLoader) {
        try {
            Class<?> processor = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
            Class<?> tagClass = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.CameraRequestTag", classLoader);
            Class<?> keys = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.ParameterKeys", classLoader);
            final Class<?> converter = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsDataConvert", classLoader);
            final Class<?> switches = XposedHelpers.findClass(
                "com.oplus.ocs.camera.consumer.apsAdapter.config.AlgoSwitchConfig", classLoader);
            final Object algorithmKey = XposedHelpers.getStaticObjectField(keys, "KEY_CAPTURE_ALGO_LIST");
            XposedHelpers.findAndHookMethod(processor, "createMetaItemInfo", tagClass, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || OFF.exists() || !PaletteCaptureAlgo.isCaptureEnabled()) return;
                    try {
                        Object tag = param.args[0];
                        Object meta = param.getResult();
                        if (meta == null) return;
                        Object apsTag = XposedHelpers.getObjectField(tag, "mApsRequestTag");
                        int cameraId = XposedHelpers.getIntField(tag, "mRearFrontCameraId");
                        String mode = (String) XposedHelpers.callStaticMethod(converter, "getApsModeName",
                            XposedHelpers.getObjectField(apsTag, "mModeName"), cameraId);
                        boolean paletteOn = XposedHelpers.getBooleanField(tag, "mbPaletteEnable");
                        boolean configured = ((Boolean) XposedHelpers.callStaticMethod(switches,
                            "getSupportCaptureAlgo", mode, cameraId, PALETTE)).booleanValue();
                        String[] original = (String[]) XposedHelpers.callMethod(meta, "get", algorithmKey);
                        if (PROBE.exists() && seen.add(XposedHelpers.getIntField(tag, "mRequestId"))) {
                            Log.i(TAG, "capture meta mode=" + mode + " camera=" + cameraId
                                + " palette=" + paletteOn + " configSupportsPalette=" + configured
                                + " algos=" + Arrays.toString(original));
                        }
                        if (!paletteOn || !configured || original == null) return;
                        String[] updated = include(original);
                        if (updated == original) return;
                        XposedHelpers.callMethod(meta, "setParameter", algorithmKey, (Object) updated);
                        Log.i(TAG, "palette capture algorithm added, request="
                            + XposedHelpers.getIntField(tag, "mRequestId") + ", mode=" + mode + ", camera=" + cameraId);
                    } catch (Throwable error) {
                        Log.e(TAG, "capture meta update failed", error);
                    }
                }
            });
            Log.i(TAG, "capture meta hook installed");
        } catch (Throwable error) {
            Log.e(TAG, "capture meta hook install failed", error);
        }
    }

    /**
     * Returns the list with the palette node in front of the first of hdr-transform / face-info / post-process,
     * or the input when the node is already there. Appending after the transform leaves a 10-bit buffer the
     * hardware JPEG encoder rejects (36 MB raw dump, final ~13 s), so the transform counts as a boundary too.
     */
    public static String[] include(String[] algorithms) {
        int insertion = algorithms.length;
        for (int i = 0; i < algorithms.length; i++) {
            if (PALETTE.equals(algorithms[i])) return algorithms;
            if (insertion == algorithms.length && ("aps_algo_hdr_transform".equals(algorithms[i])
                    || "aps_algo_face_info".equals(algorithms[i])
                    || "aps_algo_post_proc".equals(algorithms[i]))) {
                insertion = i;
            }
        }
        String[] result = new String[algorithms.length + 1];
        System.arraycopy(algorithms, 0, result, 0, insertion);
        result[insertion] = PALETTE;
        System.arraycopy(algorithms, insertion, result, insertion + 1, algorithms.length - insertion);
        return result;
    }
}
