package local.jiege.hook.pop;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * POP readiness decision (docs/pop-mode-port-plan.md M1.3).
 *
 * <p>Answers one question for the whole POP feature: "can POP actually run right now?" The answer
 * is a pure function of an already-read snapshot: no file, Android or {@code local.jiege.*} access
 * (see {@link PopReadiness} for the read-only collector). That keeps the contract host-testable
 * with plain {@code javac} and makes every unknown fail closed.
 *
 * <p>The contract, in evaluation order:
 * <ol>
 *   <li>the root-side mirror {@code files/jiege/pop_state} must exist and parse; a missing mirror
 *       when the switch is on is {@code state-mirror-missing}, never "the user wanted it off";</li>
 *   <li>an explicit {@code expected=off} never installs; an applied {@code on} under expected off
 *       is {@code expected-off-stale-on};</li>
 *   <li>expected on needs an applied {@code on}; {@code failed-on/failed-off} keep
 *       {@code pop_detail}, and a failed receipt without a reason is unknown;</li>
 *   <li>the three POP symbols must have resolved;</li>
 *   <li>the manifest must be present, parse, use a supported version and carry required fields;</li>
 *   <li>basictone/filters_lut must be the module's POP staging and meishe_lut must be the module's
 *       LUT merge directory, checked on their <b>last</b> bind (later binds win in mountinfo);</li>
 *   <li>unit/feature are shared config layers: their source may be POP, pop_seed, XPAN,
 *       master_sat or a stock/master_x10 variant, so readiness reads the <b>final target content</b>
 *       and requires the retro records. A stock/factory source without them is reported separately
 *       ({@code unit-superseded-by-stock}) so the F2 overwrite is visible instead of being called a
 *       POP content failure;</li>
 *   <li>every required manifest asset must exist, be non-empty, match its recorded size and
 *       SHA-256 (when one is recorded), and — for {@code lut17} entries — be a 14,855-byte v1
 *       flag-0 MS-LUT, which is what keeps the camera from rendering a black filter.</li>
 * </ol>
 *
 * <p>Reasons are stable strings: tests and diagnostics depend on them, so append new values instead
 * of renaming existing ones.
 */
public final class PopReadinessCore {
    /** {@link #check} succeeded; POP may be installed. */
    public static final String READY = "ready";
    public static final String STATE_MIRROR_MISSING = "state-mirror-missing";
    public static final String STATE_MIRROR_UNREADABLE = "state-mirror-unreadable";
    public static final String EXPECTED_OFF = "expected-off";
    public static final String EXPECTED_OFF_STALE_ON = "expected-off-stale-on";
    public static final String RECEIPT_UNKNOWN = "receipt-unknown";
    public static final String APPLIED_OFF = "applied-off";
    public static final String SYMBOLS_UNAVAILABLE = "symbols-unavailable";
    public static final String MOUNTINFO_UNREADABLE = "mountinfo-unreadable";
    public static final String MANIFEST_MISSING = "manifest-missing";
    public static final String MANIFEST_MALFORMED = "manifest-malformed";
    public static final String MANIFEST_VERSION_UNSUPPORTED = "manifest-version-unsupported";
    public static final String MANIFEST_FIELD_MISSING = "manifest-field-missing";
    public static final String BASICTONE_LAYER_MISSING = "basictone-layer-missing";
    public static final String BASICTONE_SOURCE_UNEXPECTED = "basictone-source-unexpected";
    public static final String FILTERS_LUT_LAYER_MISSING = "filters-lut-layer-missing";
    public static final String FILTERS_LUT_SOURCE_UNEXPECTED = "filters-lut-source-unexpected";
    public static final String MEISHE_LUT_LAYER_MISSING = "meishe-lut-layer-missing";
    public static final String MEISHE_LUT_SOURCE_UNEXPECTED = "meishe-lut-source-unexpected";
    public static final String UNIT_UNREADABLE = "unit-unreadable";
    public static final String FEATURE_UNREADABLE = "feature-unreadable";
    public static final String UNIT_SUPERSEDED_BY_STOCK = "unit-superseded-by-stock";
    public static final String UNIT_CONTENT_MISSING_RETRO = "unit-content-missing-retro";
    public static final String FEATURE_CONTENT_MISSING_RETRO = "feature-content-missing-retro";

    /** One required runtime asset from the manifest (LUT, cube, INI or staged UI file). */
    public static final class Asset {
        public String id = "";
        public String kind = "";
        /** Runtime absolute path (the manifest's {@code target}); diagnostics only. */
        public String target = "";
        public boolean required = true;
        /** -1 when the manifest does not record a size. */
        public long expectedSize = -1;
        /** null when the manifest cannot record one (stock tables rewritten on the device). */
        public String expectedSha256;
        /** True when the file must be a 14,855-byte v1 flag-0 MS-LUT. */
        public boolean lut17;
        public boolean exists;
        public long size = -1;
        public String actualSha256;
        public long lutVersion = -1;
        public long lutFlag = -1;
    }

    /**
     * Everything {@link #check} needs, already read by the Android collector. Public mutable fields
     * keep the host harness short; this type is never shared across threads.
     */
    public static final class Snapshot {
        public boolean stateMirrorPresent;
        public boolean stateMirrorParsed;
        public String expected;
        public String applied;
        public String detail = "";
        public boolean symbolsReady;

        public boolean mountInfoReadable = true;
        /** Last bind source for each layer; null/empty = no bind (factory for unit/feature). */
        public String basictoneSource;
        public String filtersLutSource;
        public String meisheSource;
        public String unitSource;
        public String featureSource;

        public boolean unitReadable;
        public boolean featureReadable;
        public boolean unitHasRetroMode;
        public boolean unitHasRetroCase;
        public boolean featureHasRetroMode;

        public boolean manifestPresent;
        public boolean manifestParsed;
        public boolean manifestVersionSupported;
        public boolean manifestFieldsComplete;
        public String manifestVersion = "";

        public final List<Asset> assets = new ArrayList<Asset>();
    }

    /** The decision plus stable diagnostics for the log line. */
    public static final class Result {
        public final boolean ready;
        public final String reason;
        public final Map<String, String> diagnostics;

        Result(boolean ready, String reason, Map<String, String> diagnostics) {
            this.ready = ready;
            this.reason = reason;
            this.diagnostics = diagnostics;
        }
    }

    private static final int LUT_SIZE = 14855;

    private PopReadinessCore() {}

    /** Pure decision. Never throws for a non-null snapshot. */
    public static Result check(Snapshot snapshot) {
        Map<String, String> diagnostics = new LinkedHashMap<String, String>();
        if (snapshot == null) return fail("snapshot-missing", diagnostics);

        diagnostics.put("expected", text(snapshot.expected));
        diagnostics.put("applied", text(snapshot.applied));
        diagnostics.put("detail", text(snapshot.detail));

        // ---- 1. root-side state mirror ------------------------------------------------------
        if (!snapshot.stateMirrorPresent) return fail(STATE_MIRROR_MISSING, diagnostics);
        if (!snapshot.stateMirrorParsed) return fail(STATE_MIRROR_UNREADABLE, diagnostics);
        if (snapshot.expected == null) return fail(RECEIPT_UNKNOWN, diagnostics);

        boolean expectedOn = "on".equals(snapshot.expected);
        boolean expectedOff = "off".equals(snapshot.expected);
        if (!expectedOn && !expectedOff) return fail(RECEIPT_UNKNOWN, diagnostics);
        diagnostics.put("expected-on", expectedOn ? "yes" : "no");

        if (expectedOff) {
            // The switch is off: stale applied state is not worth a POP install, but it is a
            // different diagnosis from a clean off receipt.
            if ("on".equals(snapshot.applied) || "failed-on".equals(snapshot.applied)) {
                return fail(EXPECTED_OFF_STALE_ON, diagnostics);
            }
            return fail(EXPECTED_OFF, diagnostics);
        }

        // ---- 2. receipt (only required when the user asked for POP) -------------------------
        String applied = text(snapshot.applied);
        if (applied.isEmpty()) return fail(RECEIPT_UNKNOWN, diagnostics);
        if ("off".equals(applied)) return fail(APPLIED_OFF, diagnostics);
        if ("failed-on".equals(applied) || "failed-off".equals(applied)) {
            if (text(snapshot.detail).trim().isEmpty()) return fail(RECEIPT_UNKNOWN, diagnostics);
            return fail(applied, diagnostics);
        }
        if (!"on".equals(applied)) return fail(RECEIPT_UNKNOWN, diagnostics);

        // ---- 3. the three symbols this phase needs ------------------------------------------
        if (!snapshot.symbolsReady) return fail(SYMBOLS_UNAVAILABLE, diagnostics);

        // ---- 4. manifest ---------------------------------------------------------------------
        if (!snapshot.manifestPresent) return fail(MANIFEST_MISSING, diagnostics);
        if (!snapshot.manifestParsed) return fail(MANIFEST_MALFORMED, diagnostics);
        if (!snapshot.manifestVersionSupported) return fail(MANIFEST_VERSION_UNSUPPORTED, diagnostics);
        if (!snapshot.manifestFieldsComplete) return fail(MANIFEST_FIELD_MISSING, diagnostics);
        diagnostics.put("manifest-version", text(snapshot.manifestVersion));

        // ---- 5. bind layers (last bind wins, so a later stock bind is visible) --------------
        if (!snapshot.mountInfoReadable) return fail(MOUNTINFO_UNREADABLE, diagnostics);

        diagnostics.put("basictone-source", text(snapshot.basictoneSource));
        if (isBlank(snapshot.basictoneSource)) return fail(BASICTONE_LAYER_MISSING, diagnostics);
        if (!isExpectedPopStaging(snapshot.basictoneSource, "basictone")) {
            return fail(BASICTONE_SOURCE_UNEXPECTED, diagnostics);
        }

        diagnostics.put("filters-lut-source", text(snapshot.filtersLutSource));
        if (isBlank(snapshot.filtersLutSource)) return fail(FILTERS_LUT_LAYER_MISSING, diagnostics);
        if (!isExpectedPopStaging(snapshot.filtersLutSource, "filters_lut")) {
            return fail(FILTERS_LUT_SOURCE_UNEXPECTED, diagnostics);
        }

        diagnostics.put("meishe-lut-source", text(snapshot.meisheSource));
        if (isBlank(snapshot.meisheSource)) return fail(MEISHE_LUT_LAYER_MISSING, diagnostics);
        if (!isExpectedMeisheSource(snapshot.meisheSource)) {
            return fail(MEISHE_LUT_SOURCE_UNEXPECTED, diagnostics);
        }

        // ---- 6. unit/feature: final content, never just the source -------------------------
        String unitKind = sourceKind(snapshot.unitSource);
        diagnostics.put("unit-source", text(snapshot.unitSource));
        diagnostics.put("unit-source-kind", unitKind);
        if (!snapshot.unitReadable) return fail(UNIT_UNREADABLE, diagnostics);
        if (!snapshot.unitHasRetroMode || !snapshot.unitHasRetroCase) {
            if ("stock".equals(unitKind) || "factory".equals(unitKind)) {
                return fail(UNIT_SUPERSEDED_BY_STOCK, diagnostics);
            }
            return fail(UNIT_CONTENT_MISSING_RETRO, diagnostics);
        }

        String featureKind = sourceKind(snapshot.featureSource);
        diagnostics.put("feature-source", text(snapshot.featureSource));
        diagnostics.put("feature-source-kind", featureKind);
        if (!snapshot.featureReadable) return fail(FEATURE_UNREADABLE, diagnostics);
        if (!snapshot.featureHasRetroMode) return fail(FEATURE_CONTENT_MISSING_RETRO, diagnostics);

        // ---- 7. required assets --------------------------------------------------------------
        int required = 0;
        int verified = 0;
        for (Asset asset : snapshot.assets) {
            if (asset == null) continue;
            String name = nameOf(asset);
            if (asset.required) required++;
            if (!asset.exists) {
                if (asset.required) return fail("asset-missing:" + name, diagnostics);
                diagnostics.put("optional-missing:" + name, "yes");
                continue;
            }
            if (!asset.required) {
                diagnostics.put("optional-present:" + name, Long.toString(asset.size));
                continue;
            }
            if (asset.size <= 0) return fail("asset-empty:" + name, diagnostics);
            if (asset.expectedSize >= 0 && asset.size != asset.expectedSize) {
                return fail("asset-size-mismatch:" + name, diagnostics);
            }
            if (!isBlank(asset.expectedSha256)) {
                if (isBlank(asset.actualSha256)
                        || !asset.expectedSha256.equalsIgnoreCase(asset.actualSha256)) {
                    return fail("asset-hash-mismatch:" + name, diagnostics);
                }
            }
            if (asset.lut17
                    && !(asset.size == LUT_SIZE && asset.lutVersion == 1 && asset.lutFlag == 0)) {
                return fail("lut-header-mismatch:" + name, diagnostics);
            }
            verified++;
            diagnostics.put("asset:" + name, "ok");
        }
        if (required == 0) return fail(MANIFEST_FIELD_MISSING, diagnostics);
        diagnostics.put("assets-required", Integer.toString(required));
        diagnostics.put("assets-verified", Integer.toString(verified));
        return new Result(true, READY, diagnostics);
    }

    // ---- source classification ------------------------------------------------------------------

    /**
     * Which writer supplied a shared config layer. {@code factory} means no bind at all (the
     * target is the stock /odm file); {@code stock} is an explicit master_x10 stock variant.
     */
    public static String sourceKind(String source) {
        if (isBlank(source)) return "factory";
        String path = source.trim();
        if (path.contains("/pop_seed/")) return "pop_seed";
        if (path.contains("master_sat")) return "master_sat";
        if (path.contains("/xpan/") || path.endsWith("/xpan")) return "xpan";
        // master_x10 stock variants are explicit stock writers; classify them before the generic
        // /pop/ staging rule so a relocated variant cannot be mistaken for a POP unit.
        if (path.contains("master_x10")) return "stock";
        if (path.contains("/pop/")) return "pop";
        return "unknown";
    }

    private static boolean isExpectedPopStaging(String source, String leaf) {
        String path = trimTrailingSlash(source.trim());
        return ("/data/adb/pop/" + leaf).equals(path) || ("/adb/pop/" + leaf).equals(path);
    }

    private static boolean isExpectedMeisheSource(String source) {
        String path = trimTrailingSlash(source.trim());
        return "/data/adb/modules/lafa_look/meishe_lut".equals(path)
            || "/adb/modules/lafa_look/meishe_lut".equals(path);
    }

    // ---- helpers -------------------------------------------------------------------------------

    private static Result fail(String reason, Map<String, String> diagnostics) {
        diagnostics.put("reason", reason);
        return new Result(false, reason, diagnostics);
    }

    private static String nameOf(Asset asset) {
        String target = asset.target == null ? "" : trimTrailingSlash(asset.target.trim());
        int slash = target.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < target.length()) return target.substring(slash + 1);
        return isBlank(asset.id) ? "?" : asset.id;
    }

    private static String trimTrailingSlash(String value) {
        String out = value;
        while (out.length() > 1 && out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }
}
