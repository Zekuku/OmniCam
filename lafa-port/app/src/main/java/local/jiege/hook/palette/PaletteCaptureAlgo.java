package local.jiege.hook.palette;

import android.os.Bundle;
import android.util.Log;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.Arrays;

/**
 * Adds aps_algo_color_palette to the capture algorithm list the app sends to APS.
 *
 * The stock app never adds it; the palette panel only writes master_mode_saturation/contrast into
 * the request, so without this the photo pipeline receives the values but no palette node.
 * BaseMode.pi(Bundle) hands the capture Bundle (with mApsAlgoFlag) to the camera manager.
 *
 * Disabled by default: the X10 palette backend produced raw buffers on lafa (36 MB, not JPEG),
 * so the marker files/jiege/palette_capture_on must exist before the hook installs.
 */
public final class PaletteCaptureAlgo {
    private static final String TAG = "PaletteCapture";
    private static final String BUNDLE_KEY = "mApsAlgoFlag";
    private static final String PALETTE = "aps_algo_color_palette";
    private static final File ON =
        new File("/data/user/0/com.oplus.camera/files/jiege/palette_capture_on");

    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/palette_capture_off");

    private PaletteCaptureAlgo() {}

    static boolean isCaptureEnabled() {
        return ON.isFile() && !OFF.exists();
    }

    public static void installCamera(ClassLoader classLoader) {
        if (!isCaptureEnabled()) {
            Log.e(TAG, "capture palette off (no " + ON + ")");
            return;
        }
        try {
            XposedHelpers.findAndHookMethod("com.oplus.camera.module.BaseMode", classLoader,
                "pi", Bundle.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!isCaptureEnabled()) return;
                        Bundle bundle = (Bundle) param.args[0];
                        if (bundle == null) return;
                        String[] list = bundle.getStringArray(BUNDLE_KEY);
                        if (list == null) return;
                        // Palette must run before the HDR transform: the transform is what turns the
                        // working buffer into the JPEG/Ultra-HDR layout the hardware encoder accepts.
                        // Appending palette after it leaves a raw 10-bit buffer that the QTI HW JPEG
                        // encoder rejects (quick JPEG becomes a 36 MB P010 dump, final waits ~13 s).
                        int insert = list.length;
                        for (int i = 0; i < list.length; i++) {
                            String algo = list[i];
                            if (PALETTE.equals(algo)) return;
                            if (insert == list.length && ("aps_algo_hdr_transform".equals(algo)
                                    || "aps_algo_face_info".equals(algo)
                                    || "aps_algo_post_proc".equals(algo))) {
                                insert = i;
                            }
                        }
                        String[] out = new String[list.length + 1];
                        System.arraycopy(list, 0, out, 0, insert);
                        out[insert] = PALETTE;
                        System.arraycopy(list, insert, out, insert + 1, list.length - insert);
                        bundle.putStringArray(BUNDLE_KEY, out);
                        Log.e(TAG, "insert palette at " + insert + ": " + Arrays.toString(out));
                    }
                });
            Log.e(TAG, "hook installed");
        } catch (Throwable t) {
            Log.e(TAG, "hook failed", t);
        }
    }
}