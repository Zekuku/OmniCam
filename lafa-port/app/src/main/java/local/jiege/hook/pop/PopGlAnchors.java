package local.jiege.hook.pop;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * The GL anchors the POP viewfinder replay needs, resolved once and only through symbols (M2.4).
 *
 * <p>Round 58's replay hardcoded {@code com.oplus.camera.common.gl.o}, {@code "v"}, {@code "y0"}
 * and {@code Lut3dDataManager."P"}. On camera 7.006.424 that class is a two-method decoy, the
 * {@code "P"} field is a boolean, and the real renderer is {@code com.oplus.camera.common.gl.q}
 * (see artifacts/pop-port/round5-m2x/proposal/m24/). This class replaces those literals with three
 * symbols:
 *
 * <ul>
 *   <li>{@code Gl.renderer} - the renderer class, by structure (its strings), never by name;</li>
 *   <li>{@code Gl.upload} - the table upload method. On 7.006.424 the renderer carries <b>two</b>
 *       methods with the {@code (float[], int, boolean)} shape ({@code gl.q.w} and {@code gl.q.e0})
 *       that differ only in which texture pair they write, and neither has a caller inside the
 *       static dex. Until that is settled the symbol cannot be unique, so it is expected to be
 *       absent: the lookup fails closed and the caller must not install.</li>
 *   <li>{@code Lut3d.mode} - the existing mode-name field symbol (424 moved it from {@code P} to
 *       {@code R}); reused as is, never redefined here.</li>
 * </ul>
 *
 * <p>Everything is resolved on the caller's thread during hook installation and cached: the GL
 * thread must never run {@code Class.forName} (round 61 lag hunt). No method here throws; a
 * missing anchor is a logged reason and a null.
 *
 * <p>Log tag {@code PopGlAnchors}: one line per failure with the exact reason, one when all three
 * resolve.
 */
public final class PopGlAnchors {
    private static final String TAG = "PopGlAnchors";
    private static final String RENDERER = "Gl.renderer";
    private static final String UPLOAD = "Gl.upload";
    private static final String MODE = "Lut3d.mode";

    private static boolean tried;
    private static Class<?> renderer;
    private static Method upload;
    private static Field mode;
    private static int uploadCandidates;
    private static String reason;

    private PopGlAnchors() {}

    /**
     * Resolves the three anchors once. Safe to call more than once; never throws.
     *
     * <p>The loader argument keeps the call shape of the other installers; the lookup itself goes
     * through {@link Symbols}, which is already bound to this app's loader by {@code Symbols.install}
     * before any hook is installed, so re-resolving a loader here would be a second source of truth.
     */
    public static synchronized void install(ClassLoader classLoader) {
        if (tried) return;
        tried = true;
        Symbols symbols;
        try {
            symbols = Symbols.get();
        } catch (Throwable error) {
            reason = "renderer unresolved (symbols not installed: " + error + ")";
            Log.i(TAG, reason);
            return;
        }
        renderer = resolveClass(symbols, RENDERER);
        if (renderer == null) {
            reason = "renderer unresolved (symbol " + RENDERER + " missing)";
            Log.i(TAG, reason);
            return;
        }
        uploadCandidates = countUploads(renderer);
        upload = resolveMethod(symbols, UPLOAD);
        mode = resolveField(symbols, MODE);
        if (upload == null) {
            reason = "upload unresolved (symbol " + UPLOAD + " missing; " + uploadCandidates
                + " methods with the (float[], int, boolean) shape in " + renderer.getName()
                + ", no static caller to tell them apart yet)";
            Log.i(TAG, reason);
            return;
        }
        if (mode == null) {
            reason = "mode field unresolved (symbol " + MODE + " missing)";
            Log.i(TAG, reason);
            return;
        }
        reason = "";
        Log.i(TAG, "resolved " + renderer.getName() + " / " + upload.getName() + " / "
            + mode.getName());
    }

    /** True when every anchor resolved; a false answer always comes with a logged reason. */
    public static boolean ready() {
        return renderer != null && upload != null && mode != null;
    }

    /** Why installation must not happen, or "" when {@link #ready()}. */
    public static String reason() {
        return reason == null ? "" : reason;
    }

    /** The renderer class, or null while unresolved. */
    public static Class<?> renderer() {
        return renderer;
    }

    /** The {@code (float[], int, boolean)} upload, or null when it is not unique yet. */
    public static Method uploadMethod() {
        return upload;
    }

    /** The {@code Lut3dDataManager} mode-name field, or null while unresolved. */
    public static Field modeField() {
        return mode;
    }

    /** How many {@code (float[], int, boolean)} methods the renderer has: 2 on 7.006.424. */
    public static int uploadCandidates() {
        return uploadCandidates;
    }

    private static Class<?> resolveClass(Symbols symbols, String id) {
        try {
            return symbols.has(id) ? symbols.cls(id) : null;
        } catch (Throwable error) {
            return null;
        }
    }

    private static Method resolveMethod(Symbols symbols, String id) {
        try {
            return symbols.has(id) ? symbols.method(id) : null;
        } catch (Throwable error) {
            return null;
        }
    }

    private static Field resolveField(Symbols symbols, String id) {
        try {
            return symbols.has(id) ? symbols.field(id) : null;
        } catch (Throwable error) {
            return null;
        }
    }

    /** Counts by shape only; names are never used, so an obfuscated name is not an anchor. */
    private static int countUploads(Class<?> type) {
        int count = 0;
        try {
            for (Method method : type.getDeclaredMethods()) {
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 3 && params[0] == float[].class && params[1] == int.class
                        && params[2] == boolean.class && method.getReturnType() == void.class) {
                    count++;
                }
            }
        } catch (Throwable error) {
            return 0;
        }
        return count;
    }
}
