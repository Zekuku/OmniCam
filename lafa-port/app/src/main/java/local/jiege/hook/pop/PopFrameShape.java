package local.jiege.hook.pop;

/**
 * The static shape of the still path's filter adapter frame call on camera 7.006.424 (POP M2.4).
 *
 * <p>{@code com.oplus.camera.filter.ipuadapter.FilterIpuAdapter.drawFrame} is not obfuscated and
 * still takes 27 arguments; its descriptor on 7.006.424 is
 * {@code (IIIIIILjava/lang/String;ILjava/lang/String;Ljava/lang/String;ZLjava/lang/String;[FIZ}
 * {@code Ljava/lang/String;[Landroid/graphics/Rect;[BIIIIIFIZF)V}. This class only states that
 * shape in plain Java so a host test can compare it against the consumers without Android.
 *
 * <p><b>What this proves and what it does not.</b> A match proves the argument count, the order and
 * the types are unchanged, i.e. the slots the POP hooks read still exist and still hold the same
 * kind of value. It does <b>not</b> prove what the app passes at runtime: {@code args[15]} being
 * {@code "retroCamera"} is a runtime fact that needs a device log, so the runtime meaning of the
 * slot stays UNKNOWN until then (see docs/pop-m24-gl-capture-prompt.md §2.2).
 *
 * <p>Pure JDK on purpose: no Android import, so {@code javac} compiles it for the host test.
 */
public final class PopFrameShape {
    /** The capture-mode name Lut3dDataManager stores for POP; the only mode this module draws for. */
    public static final String POP_CAPTURE_MODE = "retroCamera";

    /** {@code drawFrame}'s 27 parameter types, in order (0-based index = argument slot). */
    public static final String[] DRAW_FRAME_PARAMS = {
        "int",                       // 0  width
        "int",                       // 1  height
        "int",                       // 2  input texture
        "int",                       // 3  output texture
        "int",                       // 4
        "int",                       // 5
        "java.lang.String",          // 6  filter name
        "int",                       // 7  intensity
        "java.lang.String",          // 8  soft light
        "java.lang.String",          // 9  retro
        "boolean",                   // 10
        "java.lang.String",          // 11 star
        "float[]",                   // 12
        "int",                       // 13
        "boolean",                   // 14
        "java.lang.String",          // 15 capture mode ("retroCamera" for POP)
        "android.graphics.Rect[]",   // 16
        "byte[]",                    // 17
        "int",                       // 18
        "int",                       // 19
        "int",                       // 20
        "int",                       // 21
        "int",                       // 22
        "float",                     // 23
        "int",                       // 24
        "boolean",                   // 25
        "float",                     // 26
    };

    private PopFrameShape() {}

    /**
     * True only for a frame the POP path owns: exactly 27 arguments and a String capture mode that
     * equals {@link #POP_CAPTURE_MODE}. Anything else - a changed argument count, a null, a Boolean,
     * an unrelated string - is false and never throws, so a caller can gate on it directly.
     */
    public static boolean isPopFrame(int argCount, Object captureMode) {
        if (argCount != DRAW_FRAME_PARAMS.length) return false;
        return captureMode instanceof String && POP_CAPTURE_MODE.equals(captureMode);
    }

    /**
     * True when {@code typeNames} is the 27-argument {@code drawFrame} shape, item by item and
     * order-sensitive. No case folding and no prefix matching: {@code "float"} is not
     * {@code "float[]"} and {@code "android.graphics.Rect"} is not {@code "android.graphics.Rect[]"}.
     */
    public static boolean compatible(String[] typeNames) {
        if (typeNames == null || typeNames.length != DRAW_FRAME_PARAMS.length) return false;
        for (int i = 0; i < typeNames.length; i++) {
            if (!DRAW_FRAME_PARAMS[i].equals(typeNames[i])) return false;
        }
        return true;
    }
}
