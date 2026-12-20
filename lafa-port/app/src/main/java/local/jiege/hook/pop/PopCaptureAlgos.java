package local.jiege.hook.pop;

/**
 * Pure algorithm-list transformation for the POP still capture (M4.6 SDR fix).
 *
 * <p>Ultra HDR POP captures already get {@code aps_algo_basic_tone} from the preview decision; the
 * SDR capture path drops it together with the HDR nodes, so the four panel master-mode values have
 * no consumer and the still ignores them. Adding the node before {@code aps_algo_rectify} keeps the
 * same order as the Ultra HDR list ({@code hybridraw, segment, basic_tone, rectify, ...}) and lets
 * the vendor BasicTone process the capture meta values for SDR too.
 *
 * <p>No Android dependency, so the host test can compile it alone.
 */
final class PopCaptureAlgos {
    static final String BASIC_TONE = "aps_algo_basic_tone";
    static final String RECTIFY = "aps_algo_rectify";
    static final String FILTER = "aps_algo_filter";

    private PopCaptureAlgos() {}

    /** Returns the list with BasicTone once, before rectify (or filter / at the end). */
    static String[] withBasicTone(String[] algos) {
        if (algos == null) return null;
        for (String algo : algos) {
            if (BASIC_TONE.equals(algo)) return algos;
        }
        int at = indexOf(algos, RECTIFY);
        if (at < 0) at = indexOf(algos, FILTER);
        if (at < 0) at = algos.length;
        String[] out = new String[algos.length + 1];
        System.arraycopy(algos, 0, out, 0, at);
        out[at] = BASIC_TONE;
        System.arraycopy(algos, at, out, at + 1, algos.length - at);
        return out;
    }

    static boolean containsBasicTone(String[] algos) {
        if (algos == null) return false;
        for (String algo : algos) {
            if (BASIC_TONE.equals(algo)) return true;
        }
        return false;
    }

    private static int indexOf(String[] algos, String value) {
        for (int i = 0; i < algos.length; i++) {
            if (value.equals(algos[i])) return i;
        }
        return -1;
    }
}
