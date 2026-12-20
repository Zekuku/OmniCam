package local.jiege.hook.pop;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Read-only POP readiness collector (docs/pop-mode-port-plan.md M1.3).
 *
 * <p>Every input it needs is on the camera's side of the SELinux boundary:
 * <ul>
 *   <li>{@code /data/user/0/com.oplus.camera/files/jiege/pop_state} — the mirror that the module's
 *       root-only scripts refresh ({@code bin/pop_state.sh}); the camera process cannot read
 *       {@code /data/adb}, so PopReadiness never tries to;</li>
 *   <li>{@code assets/pop_manifest.json} — read through the module class loader (or the module APK
 *       zip as a fallback), never from {@code /data/adb};</li>
 *   <li>{@code /proc/self/mountinfo} and the final target files for the four layers;</li>
 *   <li>{@link Symbols} for the three members this phase's hooks need.</li>
 * </ul>
 *
 * <p>IO errors are collected as "missing/unknown" and handed to {@link PopReadinessCore}, which is
 * the only place that decides. A read failure never becomes "ready".
 */
final class PopReadiness {
    private static final String TAG = "PopReadiness";

    static final String STATE = "/data/user/0/com.oplus.camera/files/jiege/pop_state";
    private static final String MANIFEST = "assets/pop_manifest.json";
    private static final String MOUNTINFO = "/proc/self/mountinfo";
    static final String UNIT = "/odm/etc/camera/config/camera_unit_config";
    static final String FEATURE = "/odm/etc/camera/config/camera_unit_feature_config.protobuf";
    static final String BASICTONE = "/odm/etc/camera/basictone";
    static final String FILTERS_LUT = "/odm/etc/camera/filters_lut";
    static final String MEISHE_LUT = "/odm/etc/camera/meishe_lut";

    static final int MANIFEST_VERSION = 1;
    static final String MANIFEST_SCHEMA = "omnicam.pop.manifest";
    private static final int MAX_MANIFEST_BYTES = 256 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    /** Byte search encoding: ISO-8859-1 maps one char to one byte for the ASCII needles. */
    private static final Charset LATIN1 = Charset.forName("ISO-8859-1");

    private static final String[] REQUIRED_SYMBOLS = {
        "ApkResources.uri", "PldPath.dir", "StillWriter.e0",
    };

    private PopReadiness() {}

    /** Reads the current snapshot and returns the pure decision. Never throws. */
    static PopReadinessCore.Result check() {
        PopReadinessCore.Snapshot snapshot = new PopReadinessCore.Snapshot();
        try {
            readState(snapshot);
            readSymbols(snapshot);
            readMounts(snapshot);
            readConfigContent(snapshot);
            readManifest(snapshot);
        } catch (Throwable error) {
            // A collector bug must not look like "ready": keep whatever was read and let the core
            // fail on the missing pieces.
            Log.e(TAG, "readiness snapshot incomplete", error);
        }
        PopReadinessCore.Result result = PopReadinessCore.check(snapshot);
        Log.i(TAG, "POP " + (result.ready ? "ready" : "not ready: " + result.reason));
        return result;
    }

    // ---- state mirror --------------------------------------------------------------------------

    private static void readState(PopReadinessCore.Snapshot snapshot) {
        File file = new File(STATE);
        if (!file.isFile()) {
            snapshot.stateMirrorPresent = false;
            snapshot.stateMirrorParsed = false;
            return;
        }
        snapshot.stateMirrorPresent = true;
        try {
            String text = new String(readAll(new FileInputStream(file), MAX_MANIFEST_BYTES), UTF8);
            for (String line : text.split("\n")) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if ("expected".equals(key)) {
                    snapshot.expected = value;
                } else if ("applied".equals(key)) {
                    snapshot.applied = value.isEmpty() ? null : value;
                } else if ("detail".equals(key)) {
                    snapshot.detail = value;
                }
            }
            snapshot.stateMirrorParsed = snapshot.expected != null;
        } catch (Throwable error) {
            Log.e(TAG, "pop_state unreadable", error);
            snapshot.stateMirrorParsed = false;
        }
    }

    // ---- symbols -------------------------------------------------------------------------------

    private static void readSymbols(PopReadinessCore.Snapshot snapshot) {
        try {
            Symbols symbols = Symbols.get();
            snapshot.symbolsReady = symbols.has(REQUIRED_SYMBOLS);
        } catch (Throwable error) {
            // Symbols.install not run yet (or the camera spec failed to load): fail closed.
            snapshot.symbolsReady = false;
        }
    }

    // ---- mounts --------------------------------------------------------------------------------

    /**
     * Last bind source per layer. mountinfo appends, so a later line for the same mount point is
     * the one the camera actually sees (pop.sh then master_sat/master_x10 re-bind unit/feature).
     */
    private static void readMounts(PopReadinessCore.Snapshot snapshot) {
        Map<String, String> sources = new LinkedHashMap<String, String>();
        try {
            String text = new String(readAll(new FileInputStream(MOUNTINFO), 8 * 1024 * 1024), UTF8);
            for (String line : text.split("\n")) {
                String[] fields = line.split(" ");
                if (fields.length < 5) continue;
                String target = fields[4];
                String source = fields[3];
                sources.put(target, source);
            }
            snapshot.mountInfoReadable = true;
        } catch (Throwable error) {
            Log.e(TAG, "mountinfo unreadable", error);
            snapshot.mountInfoReadable = false;
            return;
        }
        snapshot.basictoneSource = sources.get(BASICTONE);
        snapshot.filtersLutSource = sources.get(FILTERS_LUT);
        snapshot.meisheSource = sources.get(MEISHE_LUT);
        snapshot.unitSource = sources.get(UNIT);
        snapshot.featureSource = sources.get(FEATURE);
    }

    // ---- unit/feature content ------------------------------------------------------------------

    private static void readConfigContent(PopReadinessCore.Snapshot snapshot) {
        byte[] unit = readBytes(UNIT);
        if (unit != null) {
            snapshot.unitReadable = true;
            snapshot.unitHasRetroMode = contains(unit, "retro_camera_mode");
            snapshot.unitHasRetroCase = contains(unit, "retro_camera_case");
        }
        byte[] feature = readBytes(FEATURE);
        if (feature != null) {
            snapshot.featureReadable = true;
            snapshot.featureHasRetroMode = contains(feature, "retro_camera_mode");
        }
    }

    // ---- manifest and assets -------------------------------------------------------------------

    private static void readManifest(PopReadinessCore.Snapshot snapshot) {
        String text = readManifestText();
        if (text == null) {
            snapshot.manifestPresent = false;
            return;
        }
        snapshot.manifestPresent = true;
        try {
            JSONObject root = new JSONObject(text);
            String schema = root.optString("schema", "");
            int version = root.optInt("manifest_version", -1);
            snapshot.manifestVersion = Integer.toString(version);
            snapshot.manifestVersionSupported = version == MANIFEST_VERSION;
            JSONArray files = root.optJSONArray("files");
            boolean complete = files != null && files.length() > 0;
            int declaredRequired = root.optInt("required_count", -1);
            snapshot.manifestFieldsComplete = complete;
            snapshot.manifestParsed = true;
            if (files == null) return;
            boolean parsedAll = true;
            int required = 0;
            for (int i = 0; i < files.length(); i++) {
                JSONObject entry = files.optJSONObject(i);
                PopReadinessCore.Asset asset = parseAsset(entry);
                if (asset == null) {
                    parsedAll = false;
                    continue;
                }
                if (asset.required) required++;
                verifyAsset(asset);
                snapshot.assets.add(asset);
            }
            // required_count catches a truncated files array: a valid-but-shorter manifest must
            // not silently drop the assets that gate POP.
            snapshot.manifestFieldsComplete = complete && parsedAll && required > 0
                && declaredRequired == required && MANIFEST_SCHEMA.equals(schema);
        } catch (Throwable error) {
            Log.e(TAG, "pop_manifest.json malformed", error);
            snapshot.manifestParsed = false;
            snapshot.manifestFieldsComplete = false;
        }
    }

    private static PopReadinessCore.Asset parseAsset(JSONObject entry) {
        if (entry == null) return null;
        String target = entry.optString("target", "");
        String kind = entry.optString("kind", "");
        if (target.isEmpty() || !target.startsWith("/") || kind.isEmpty()) return null;
        PopReadinessCore.Asset asset = new PopReadinessCore.Asset();
        asset.id = entry.optString("id", "");
        asset.kind = kind;
        asset.target = target;
        asset.required = entry.optBoolean("required", true);
        asset.expectedSize = entry.has("size") && !entry.isNull("size") ? entry.optLong("size", -1) : -1;
        asset.expectedSha256 = entry.has("sha256") && !entry.isNull("sha256")
            ? entry.optString("sha256", "") : null;
        asset.lut17 = entry.optBoolean("lut17", false);
        return asset;
    }

    private static void verifyAsset(PopReadinessCore.Asset asset) {
        File file = new File(asset.target);
        asset.exists = file.isFile();
        if (!asset.exists) return;
        asset.size = file.length();
        if (asset.expectedSha256 != null && !asset.expectedSha256.isEmpty()) {
            asset.actualSha256 = sha256(file);
        }
        if (asset.lut17 && asset.size == 14855) {
            byte[] header = readBytes(asset.target, 28);
            if (header != null && header.length >= 28) {
                asset.lutVersion = le32(header, 8);
                asset.lutFlag = le32(header, 24);
            }
        }
    }

    /** The manifest is in the module APK; prefer the class loader, then the module path. */
    private static String readManifestText() {
        try {
            InputStream in = PopReadiness.class.getClassLoader().getResourceAsStream(MANIFEST);
            if (in != null) {
                return new String(readAll(in, MAX_MANIFEST_BYTES), UTF8);
            }
        } catch (Throwable error) {
            Log.e(TAG, "manifest resource unreadable", error);
        }
        String modulePath = Symbols.modulePath();
        if (modulePath == null) return null;
        try (ZipFile apk = new ZipFile(modulePath)) {
            ZipEntry entry = apk.getEntry(MANIFEST);
            if (entry == null) return null;
            return new String(readAll(apk.getInputStream(entry), MAX_MANIFEST_BYTES), UTF8);
        } catch (Throwable error) {
            Log.e(TAG, "manifest missing from " + modulePath, error);
            return null;
        }
    }

    // ---- io helpers ----------------------------------------------------------------------------

    private static byte[] readBytes(String path) {
        return readBytes(path, 0);
    }

    /** The whole file, or its first {@code limit} bytes when limit > 0. */
    private static byte[] readBytes(String path, int limit) {
        File file = new File(path);
        if (!file.isFile()) return null;
        try (InputStream in = new FileInputStream(file)) {
            return readAll(in, limit > 0 ? limit : Integer.MAX_VALUE);
        } catch (Throwable error) {
            return null;
        }
    }

    private static byte[] readAll(InputStream stream, int limit) throws Exception {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            for (int n; total < limit && (n = in.read(buffer)) > 0; ) {
                int take = Math.min(n, limit - total);
                out.write(buffer, 0, take);
                total += take;
            }
            return out.toByteArray();
        }
    }

    static String sha256(File file) {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
            return hex(digest.digest());
        } catch (Throwable error) {
            return null;
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) out.append(String.format("%02x", value));
        return out.toString();
    }

    private static boolean contains(byte[] haystack, String needle) {
        byte[] pattern = needle.getBytes(LATIN1);
        outer:
        for (int i = 0; i + pattern.length <= haystack.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (haystack[i + j] != pattern[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    private static long le32(byte[] data, int offset) {
        return (data[offset] & 0xffL)
            | ((data[offset + 1] & 0xffL) << 8)
            | ((data[offset + 2] & 0xffL) << 16)
            | ((data[offset + 3] & 0xffL) << 24);
    }
}
