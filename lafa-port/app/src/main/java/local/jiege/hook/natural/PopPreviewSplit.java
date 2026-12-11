package local.jiege.hook.natural;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.util.HashMap;
import java.util.Map;
import local.jiege.hook.common.Log;

/**
 * NOT INSTALLED since round 54 (2026-11-06): the preview/still split is gone, every POP filter now
 * reads one pre-composed table on all three paths ({@link PopLutUnify}). Kept as the rollback path
 * — restoring the call in {@code NaturalMode} plus the {@code *_preview.bin} copies (saved in
 * {@code artifacts/pop/color_unify/before/}) brings the old behaviour back.
 *
 * <p>POP used to keep the still and the preview on the same LUT files for the Fuji / Portra / Positive
 * filters. Calibrating those files for the still would also change the preview, so the preview was
 * redirected to a byte-identical {@code *_preview.bin} copy; the still kept the original name and
 * could be corrected on its own.
 *
 * <p>The split is done on the preview adapter call
 * {@code com.oplus.camera.filter.ipuadapter.FilterIpuAdapter.drawFrame}, which carries both the
 * filter name (argument 6) and the capture mode (argument 15). Only {@code retroCamera} frames are
 * rewritten, so normal-photo filters keep reading their original files.
 */
final class PopPreviewSplit {
    private static final String TAG = "PopPreviewSplit";

    private static final Map<String, String> PREVIEW = new HashMap<>();

    static {
        PREVIEW.put("fuji-nc.bin", "fuji-nc_preview.bin");
        PREVIEW.put("fuji_cc.bin", "fuji_cc_preview.bin");
        PREVIEW.put("fuji-proNegHi.bin", "fuji-proNegHi_preview.bin");
        PREVIEW.put("portra400_sdr_gen_a_1.bin", "portra400_sdr_gen_a_1_preview.bin");
        PREVIEW.put("portra400_sdr_gen_d_1.bin", "portra400_sdr_gen_d_1_preview.bin");
        PREVIEW.put("positive_sdr_gen_a_1.bin", "positive_sdr_gen_a_1_preview.bin");
        PREVIEW.put("positive_sdr_gen_d_1.bin", "positive_sdr_gen_d_1_preview.bin");
        // The adapter call carries the normal/master filter name, and the camera maps it to the
        // SDR chain later. Rewrite that name straight to the preview copies.
        PREVIEW.put("portra400_normal.bin",
            "portra400_sdr_gen_a_1_preview.bin,portra400_sdr_gen_d_1_preview.bin");
        PREVIEW.put("portra400_master.bin",
            "portra400_sdr_gen_a_1_preview.bin,portra400_sdr_gen_d_1_preview.bin");
        PREVIEW.put("positive_normal.bin",
            "positive_sdr_gen_a_1_preview.bin,positive_sdr_gen_d_1_preview.bin");
        PREVIEW.put("positive_master.bin",
            "positive_sdr_gen_a_1_preview.bin,positive_sdr_gen_d_1_preview.bin");
    }

    private PopPreviewSplit() {}

    static void install(ClassLoader classLoader) {
        try {
            Class<?> adapter = XposedHelpers.findClass(
                "com.oplus.camera.filter.ipuadapter.FilterIpuAdapter", classLoader);
            XposedBridge.hookAllMethods(adapter, "drawFrame", new XC_MethodHook() {
                private String last;

                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    // (IIIIII String filter, I, String soft, String retro, Z, String star,
                    //  [F, I, Z, String captureMode, ...)
                    if (param.args.length < 16) return;
                    Object mode = param.args[15];
                    if (!"retroCamera".equals(String.valueOf(mode))) return;
                    Object value = param.args[6];
                    if (!(value instanceof String)) return;
                    String name = (String) value;
                    String mapped = map(name);
                    if (mapped.equals(name)) return;
                    param.args[6] = mapped;
                    if (!mapped.equals(last)) {
                        last = mapped;
                        Log.i(TAG, "preview lut -> " + mapped);
                    }
                }
            });
        } catch (Throwable error) {
            Log.e(TAG, "install unavailable", error);
        }
    }

    private static String map(String name) {
        if (name == null || name.isEmpty()) return name;
        if (name.indexOf(',') < 0) {
            String mapped = PREVIEW.get(name);
            return mapped != null ? mapped : name;
        }
        StringBuilder out = new StringBuilder();
        for (String part : name.split(",")) {
            String key = part.trim();
            String mapped = PREVIEW.get(key);
            if (out.length() > 0) out.append(',');
            out.append(mapped != null ? mapped : key);
        }
        return out.toString();
    }
}
