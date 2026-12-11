package local.jiege.hook.natural;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import local.jiege.hook.common.Log;

/**
 * One LUT per POP filter: viewfinder, still and live read the same table.
 *
 * <p>Round 23 (2026-11-03) added {@code PopPreviewSplit} to send the viewfinder to
 * {@code *_preview.bin} copies so the still tables could be calibrated on their own. Round 33
 * (11-05) undid the calibration but the split stayed, so the three paths still opened different
 * files: the preview a comma chain (or a {@code *_normal} name), the still a single name whose
 * contents had been pre-composed by {@code tools/pop_lut_chain.py}. Muse has no split at all —
 * its filters read one table everywhere — and that is what Zeku asked for on 11-06.
 *
 * <p>The still thread opens the filter's LUT path as a single file (a chain string only applies its
 * first name, proven with the green-LUT test in round 23), so the whole recipe is baked into one
 * table by {@code artifacts/pop/color_unify/build_unified.py}:
 * <ul>
 *   <li>{@code polaroid_sdr.mslut}, {@code ccd_promist_neutral.bin}, {@code glow_sdr_gen_0_1.bin}:
 *       the vendor's own pre-composed files (byte-identical to composing the chain);</li>
 *   <li>{@code portra400_sdr_gen_a_1.bin}, {@code positive_sdr_gen_a_1.bin}: the stock
 *       {@code a_1} composed with the stock {@code d_1} (the part the still never applied).</li>
 * </ul>
 * This hook rewrites whatever the preview adapter passes to that one file, so all three paths read
 * the same bytes. It only acts on {@code retroCamera} frames, so normal-photo filters (which use
 * the same {@code portra400_normal.bin} names) are untouched.
 *
 * <p>A marker {@code files/jiege/pop_lut_unify_off} turns it off without a rebuild (A/B and
 * rollback). A rewrite is skipped when the target file is missing: a LUT meicam cannot open makes
 * the filter render black (round 11), so falling back to the stock name is the safe side.
 */
final class PopLutUnify {
    private static final String TAG = "PopLutUnify";

    private static final String DIR = "/odm/etc/camera/meishe_lut/";

    /** first element of the preview path -> single file that holds the whole recipe */
    private static final Map<String, String> PREFIX = new HashMap<>();

    static {
        // Inst: preview gets Polaroid_normal.bin,Polaroid_flash.bin (initRetroParams)
        PREFIX.put("Polaroid_", "polaroid_sdr.mslut");
        PREFIX.put("polaroid_sdr.mslut", "polaroid_sdr.mslut");
        // CCD: preview gets the four-table chain
        PREFIX.put("ccd_normal_", "ccd_promist_neutral.bin");
        PREFIX.put("ccd_flash_", "ccd_promist_neutral.bin");
        PREFIX.put("ccd_base_", "ccd_promist_neutral.bin");
        PREFIX.put("ccd_promist_neutral.bin", "ccd_promist_neutral.bin");
        // 流光: preview gets glow_sdr_gen_0_1_normal.bin
        PREFIX.put("glow_sdr_gen_0_1", "glow_sdr_gen_0_1.bin");
        // Portra / 正片: preview gets a_1,d_1 (or the normal/master name); still only reads a_1
        PREFIX.put("portra400_", "portra400_sdr_gen_a_1.bin");
        PREFIX.put("positive_", "positive_sdr_gen_a_1.bin");
    }

    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_lut_unify_off");

    private PopLutUnify() {}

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
                    if (name.isEmpty()) return;
                    // A/B: keep the stock names; the tables themselves are already unified.
                    String mapped = OFF.exists() ? name : unify(name);
                    if (!mapped.equals(name) && !new File(DIR + mapped).exists()) {
                        if (!(name + " (missing)").equals(last)) {
                            last = name + " (missing)";
                            Log.i(TAG, "preview table " + name + " -> " + mapped
                                + " NOT deployed, keeping " + name);
                        }
                        return;
                    }
                    if (!mapped.equals(name)) param.args[6] = mapped;
                    String what = mapped.equals(name) ? name + " (single)" : name + " -> " + mapped;
                    if (!what.equals(last)) {
                        last = what;
                        Log.i(TAG, "preview table " + what);
                    }
                }
            });
        } catch (Throwable error) {
            Log.e(TAG, "install unavailable", error);
        }
    }

    /** Whole-recipe file for a preview path; the path itself when it is already single. */
    private static String unify(String name) {
        String first = name;
        int comma = name.indexOf(',');
        if (comma >= 0) first = name.substring(0, comma).trim();
        String target = match(first);
        if (target == null) {
            // anything not POP-specific (fuji-nc.bin / fuji_cc.bin / fuji-proNegHi.bin) reads one
            // file already; a chain of such names keeps its first element only if it is a chain
            target = comma >= 0 ? first : name;
        }
        return target;
    }

    private static String match(String first) {
        if (PREFIX.containsKey(first)) return PREFIX.get(first);
        for (Map.Entry<String, String> entry : PREFIX.entrySet()) {
            String key = entry.getKey();
            if (key.endsWith("_") && first.startsWith(key)) return entry.getValue();
        }
        return null;
    }
}
