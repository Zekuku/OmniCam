package local.jiege.hook.pop;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The POP adjust panel's symbol ids (M2.2) and the fail-closed gate that reads them.
 *
 * <p>The panel, the list it fills and the callback it calls are found by structural fingerprint
 * (see assets/symbols.json through {@code spec_lafa.py}), never by obfuscated name: 7.006.424
 * dropped {@code nf.o2}, {@code xq.f0$d} and the {@code com.coui.appcompat.searchview.e} reader
 * that round 69 used, so anything hard-coded here would be wrong on the next build.
 *
 * <p>{@link #PANEL} is the canonical id of the panel callback. It is defined once, here: the other
 * M2 stages reference it and never repeat the definition.
 *
 * <p>Pure JDK (no {@code android.*}, no {@code local.jiege.*}) so {@code javac} compiles it alone
 * and the host harness in {@code tools/pop_m22_test.py} can drive it.
 */
public final class PopAdjustSymbols {
    /** Canonical listener: (int value, DataKey key) called by the panel refresh and by a drag. */
    public static final String PANEL = "POP.adjust.panel";
    /** The panel's own refresh: (int filter index, boolean skipCallback) -> void, uses "retro_0". */
    public static final String MENU = "POP.adjust.menu";
    /** The class that owns {@link #MENU}; a one-way relation, {@link #MENU} carries no "in". */
    public static final String HOST = "POP.adjust.host";
    /** The ArrayList of slider entries inside {@link #HOST}, read by {@link #MENU}. */
    public static final String ITEMS = "POP.adjust.items";

    /** Every id this stage owns; the fragment proposal must carry exactly these. */
    public static final String[] IDS = {PANEL, MENU, HOST, ITEMS};

    private PopAdjustSymbols() {}

    /** The ids this stage cannot work without and that did not resolve, in {@link #IDS} order. */
    public static List<String> missing(Set<String> present) {
        List<String> missing = new ArrayList<>();
        for (String id : IDS) {
            if (present == null || !present.contains(id)) missing.add(id);
        }
        return missing;
    }

    /** A stable one-line reason for the log; empty when nothing is missing. */
    public static String reason(List<String> missing) {
        if (missing == null || missing.isEmpty()) return "";
        StringBuilder reason = new StringBuilder("symbols-missing:");
        for (int i = 0; i < missing.size(); i++) {
            if (i > 0) reason.append(',');
            reason.append(missing.get(i));
        }
        return reason.toString();
    }
}
