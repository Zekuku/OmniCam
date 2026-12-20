package local.jiege.hook.filters;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The filters this module adds to the normal (non-master) filter scope, in display order. Every
 * filter hook reads this catalog (group injection, names, label cards, capture IDs); nothing else
 * lists filters.
 *
 * Identity: an entry is identified by its filter type (FilterEntry.id), which never changes.
 * Source: the built-in defaults (NormalFilterDefaults). Master mode is left stock.
 */
public final class FilterCatalog {
    private static FilterCatalog catalog;

    public final List<FilterEntry> entries;
    private final Map<String, FilterEntry> byId = new LinkedHashMap<>();

    private FilterCatalog(List<FilterEntry> list) {
        this.entries = Collections.unmodifiableList(new ArrayList<>(list));
        for (FilterEntry entry : list) {
            if (byId.put(entry.id, entry) != null) throw new IllegalStateException("Duplicate filter " + entry.id);
        }
    }

    /** The module's filters, built once from the built-in defaults. */
    public static synchronized FilterCatalog get() {
        if (catalog == null) catalog = new FilterCatalog(NormalFilterDefaults.entries());
        return catalog;
    }

    /** All entries in display order. */
    public List<FilterEntry> entries() {
        return entries;
    }

    /** Entries to show, in display order. */
    public List<FilterEntry> enabled() {
        List<FilterEntry> out = new ArrayList<>();
        for (FilterEntry entry : entries) if (entry.enabled) out.add(entry);
        return out;
    }

    /** The entry for a filter type, or null for filters this module does not add. */
    public FilterEntry find(String id) {
        return id == null ? null : byId.get(id);
    }
}
