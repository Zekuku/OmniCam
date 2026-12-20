package local.jiege.hook.pop;

/**
 * POP「基础」look: the pure decision layer (M2.3).
 *
 * <p>Round 71 fed 基础 through the Meishe chain by writing the {@code TexturePreview} fields, which
 * no longer exist on 7.006.424. M2.3 replaces that with one request-layer decision: the request's
 * own retro-filter type says whether the look is the neutral 基础 table ({@link #BASE}), a real
 * film look ({@link #REAL}), or not yet observed ({@link #UNKNOWN}).
 *
 * <p>Everything here is a pure function of its arguments and of a {@link Request} holder - no
 * Android, Xposed, {@code local.jiege} or IO dependency - so the truth table and the per-request
 * transitions are compiled and driven on the host (tools/pop_m23_test.py).
 *
 * <p>Invariants (Must in the task book, docs/pop-m23-base-filter-prompt.md):
 * <ul>
 *   <li>Only {@code pop && marker && state == BASE} may inject the neutral table, force the
 *       effect flags or report {@link #injected}.</li>
 *   <li>{@link #UNKNOWN} is fail-closed: no injection, no forced flags, no drawing. It is never
 *       read as "not a real filter, so open it".</li>
 *   <li>{@link #REAL} is never rewritten: a real film look keeps its type, its flags and its own
 *       drawing path.</li>
 * </ul>
 */
final class PopBaseFilterPlan {
    /** The camera's own "no filter" type ({@code TexturePreviewRequest.TYPE_NONE}). */
    static final String TYPE_NONE = "default";
    /** Identity 3D table staged by the module; makes the filter chain run for 基础. */
    static final String NEUTRAL = "jiege_base_neutral.bin";
    /** Cap-mode name of the POP mode. */
    static final String POP_MODE = "retroCamera";

    /** No observation yet for this request; fail-closed. */
    static final int UNKNOWN = 0;
    /** The request asks for the neutral / "no filter" type: POP 基础. */
    static final int BASE = 1;
    /** The request asks for a real film look; never touched. */
    static final int REAL = 2;

    /** Leave the request's retro type untouched. */
    static final int KEEP = 0;
    /** Write {@link #NEUTRAL} into the request's retro type. */
    static final int WRITE_NEUTRAL = 1;

    /**
     * What one request asks for. Written from the request's own thread and read from the preview
     * GL thread ({@code isInjected}), so both fields are volatile: a stale {@code BASE} there
     * would draw the four sliders on a real look for a few frames.
     */
    static final class Request {
        volatile boolean pop;
        volatile int state = UNKNOWN;
    }

    private PopBaseFilterPlan() {}

    /**
     * Classifies one {@code setCurrRenoFilterType} argument. Empty and null stay {@link #UNKNOWN}
     * (the camera never told us what it wants, so nothing may be assumed), {@code "default"} and
     * the neutral table are {@link #BASE}, anything else is a real look.
     */
    static int classify(String requested) {
        if (requested == null || requested.isEmpty()) return UNKNOWN;
        if (TYPE_NONE.equals(requested) || NEUTRAL.equals(requested)) return BASE;
        return REAL;
    }

    /** True only while 基础 is the requested look, POP is the mode and the marker is on. */
    static boolean inject(int state, boolean pop, boolean marker) {
        return pop && marker && state == BASE;
    }

    /**
     * True only while 基础 is the requested look. {@link #UNKNOWN} and {@link #REAL} are never
     * forced: opening the effect path for a real look would override the camera's own decision.
     */
    static boolean forceOpen(int state, boolean pop, boolean marker) {
        return pop && marker && state == BASE;
    }

    /** The same condition as {@link #inject}: the four-slider pass may draw. Per request. */
    static boolean injected(int state, boolean pop, boolean marker) {
        return pop && marker && state == BASE;
    }

    /** A fresh request is unobserved: nothing is inferred from its constructor defaults. */
    static void onConstruct(Request request, String capMode) {
        if (request == null) return;
        request.pop = POP_MODE.equals(capMode);
        request.state = UNKNOWN;
    }

    /** The cap mode is the only mode signal; leaving POP drops what was observed. */
    static boolean onCapMode(Request request, String capMode) {
        if (request == null) return false;
        boolean pop = POP_MODE.equals(capMode);
        boolean left = request.pop && !pop;
        if (left) request.state = UNKNOWN;
        request.pop = pop;
        return left;
    }

    /**
     * Applies one {@code setCurrRenoFilterType} argument and says what the caller must write:
     * {@link #WRITE_NEUTRAL} for 基础 while the marker is on, {@link #KEEP} for everything else -
     * a real look, a request that is not POP, or a marker that is off. Nothing is recorded when
     * the request cannot be acted on, so an unobserved request stays unobserved.
     */
    static int onRetroType(Request request, String requested, boolean marker) {
        if (request == null || !request.pop || !marker) return KEEP;
        int kind = classify(requested);
        request.state = kind;
        return inject(kind, request.pop, marker) ? WRITE_NEUTRAL : KEEP;
    }
}
