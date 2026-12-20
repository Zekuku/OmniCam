package local.jiege.hook.pop;

/**
 * The POP adjust panel's live values (M2.2), published for the capture stage (M2.1).
 *
 * <p>The panel owns the four sliders: its refresh reads every entry back from the per-filter
 * DataStore and writes it into the entry, and a drag calls the listener with the new number. Both
 * paths land here, so a caller that only sees one of them (M2.1 sees the four setters) can still
 * write the other three axes into the capture request.
 *
 * <p>Contract, also written down in {@code m22-live-api.md}:
 * <ul>
 *   <li>order is {@code {sat, light, tone, temp}}, the same as {@code nativeSetValues};</li>
 *   <li>{@code null} means "the panel has not produced a complete set yet" - the caller must not
 *       write, must not read it as 0, and must not fall back to a cache;</li>
 *   <li>{@code {0,0,0,0}} means the panel really is neutral, including after 重置, so a caller's
 *       all-zero gate can skip the capture write;</li>
 *   <li>every complete refresh or callback overwrites, and a reset publishes zeros instead of the
 *       previous values;</li>
 *   <li>both readers and the writer synchronise on one lock and readers get a copy.</li>
 * </ul>
 *
 * <p>Pure JDK, so {@code javac} compiles it alone and the host harness can drive it.
 */
public final class PopAdjustLive {
    private static final Object LOCK = new Object();
    private static final int[] VALUES = new int[4];
    private static boolean ready;

    private PopAdjustLive() {}

    /** {sat, light, tone, temp}, or null until the panel produced a complete set; always a copy. */
    public static int[] snapshot() {
        synchronized (LOCK) {
            return ready ? VALUES.clone() : null;
        }
    }

    /** Only {@link PopAdjustNative} calls this; a complete set of four, or an explicit reset. */
    static void publish(int sat, int light, int tone, int temp) {
        synchronized (LOCK) {
            VALUES[0] = sat;
            VALUES[1] = light;
            VALUES[2] = tone;
            VALUES[3] = temp;
            ready = true;
        }
    }
}
