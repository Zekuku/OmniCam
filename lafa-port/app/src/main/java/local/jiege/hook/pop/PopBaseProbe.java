package local.jiege.hook.pop;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Read-only probe for the POP 基础 look (round 70).
 *
 * <p>Rounds 69 established that 基础 never reaches the Meishe filter chain
 * ({@code MsRenderHDRTexture} and {@code FilterIpuAdapter.drawFrame} are both silent there), so the
 * self-drawn adjust pass has no canvas. The camera's own preview renderer
 * ({@code com.oplus.camera.common.gl.o}) draws it instead, through the Java {@code GLES20} calls.
 *
 * <p>This probe answers the only question that decides the next step: does that draw land in a
 * texture we can sample and write back, or straight on the window surface? It hooks the GLES20
 * calls that create/use framebuffers and textures and logs a short trace (framebuffer binds,
 * framebuffer-to-texture attachments, texture binds, draws), plus the {@code gl.o} frame entry
 * points. Nothing is written; the probe stops after a fixed number of lines.
 *
 * <p>Marker {@code files/jiege/pop_base_probe} enables it. Log tag {@code PopBaseProbe}.
 */
public final class PopBaseProbe {
    private static final String TAG = "PopBaseProbe";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_base_probe");
    /** The whole trace is one preview frame or two; 300 lines is plenty and keeps logcat small. */
    private static final int LIMIT = 600;
    private static final AtomicInteger lines = new AtomicInteger();

    private PopBaseProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        if (!MARKER.exists()) {
            Log.i(TAG, "marker off");
            return;
        }
        Log.i(TAG, "installing GL trace");
        Log.guard(TAG, "gles20", () -> hookGl());
        Log.guard(TAG, "egl", () -> hookEgl());
        Log.guard(TAG, "gl.o", () -> hookRenderer(classLoader));
        Log.i(TAG, "installed");
    }

    private static boolean room() {
        // Only trace while POP is the active mode: the camera draws the normal preview from the
        // first frame and would otherwise use up the whole budget before POP is entered.
        if (!PopAdjustNative.isPopActive()) return false;
        int n = lines.incrementAndGet();
        if (n == LIMIT) Log.i(TAG, "trace full, stopping");
        return n <= LIMIT;
    }

    private static void emit(String text) {
        if (!room()) return;
        Log.i(TAG, text);
    }

    /** Presentation: how the frame reaches the screen (Java EGL14 in this app). */
    private static void hookEgl() {
        Class<?> egl = XposedHelpers.findClass("android.opengl.EGL14", null);
        XposedBridge.hookAllMethods(egl, "eglSwapBuffers", new XC_MethodHook() {
            private int swaps;

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!PopAdjustNative.isPopActive()) return;
                if (swaps++ >= 10) return;
                emit("eglSwapBuffers(surface=" + param.args[1] + ") -> " + param.getResult());
            }
        });
        XposedBridge.hookAllMethods(egl, "eglMakeCurrent", new XC_MethodHook() {
            private int makes;

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!PopAdjustNative.isPopActive()) return;
                if (makes++ >= 6) return;
                emit("eglMakeCurrent(draw=" + param.args[1] + ", read=" + param.args[2] + ")");
            }
        });
    }

    private static void hookGl() {
        Class<?> gl = XposedHelpers.findClass("android.opengl.GLES20", null);

        XposedBridge.hookAllMethods(gl, "glBindFramebuffer", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                emit("bindFbo(" + param.args[0] + ", " + param.args[1] + ")");
            }
        });
        XposedBridge.hookAllMethods(gl, "glFramebufferTexture2D", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                emit("fboTex(fbo=" + param.args[0] + ", att=" + param.args[1] + ", target=" + param.args[2]
                    + ", tex=" + param.args[3] + ", level=" + param.args[4] + ")");
            }
        });
        XposedBridge.hookAllMethods(gl, "glBindTexture", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                emit("bindTex(" + param.args[0] + ", " + param.args[1] + ")");
            }
        });
        XposedBridge.hookAllMethods(gl, "glDrawArrays", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                emit("drawArrays(mode=" + param.args[0] + ", first=" + param.args[1] + ", count=" + param.args[2] + ")");
            }
        });
        XposedBridge.hookAllMethods(gl, "glTexImage2D", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                // (target, level, internalformat, width, height, border, format, type, pixels)
                emit("texImage2D(target=" + param.args[0] + ", ifmt=" + param.args[2] + ", " + param.args[3] + "x"
                    + param.args[4] + ", fmt=" + param.args[6] + ", type=" + param.args[7] + ")");
            }
        });
    }

    private static void hookRenderer(ClassLoader classLoader) throws Throwable {
        Class<?> renderer = XposedHelpers.findClass("com.oplus.camera.common.gl.o", classLoader);
        // The per-frame draw helpers and the frame entry points: their names interleave with the
        // GLES20 trace, which is how the pass order (input -> FBO 1 -> FBO 2 -> screen) is mapped
        // onto Java methods. Texture args are printed with their int fields (id/size/format).
        // The screen draw: read the texture it samples and that texture's size/internal format.
        // GL_TEXTURE_BINDING_2D 0x8069, GL_TEXTURE_WIDTH 0x1000, HEIGHT 0x1001, INTERNAL_FORMAT 0x1003.
        try {
            XposedBridge.hookAllMethods(renderer, "p0", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!PopAdjustNative.isPopActive()) return;
                    try {
                        int[] tex = new int[1];
                        android.opengl.GLES20.glGetIntegerv(0x8069, tex, 0);
                        int[] w = new int[1], h = new int[1], f = new int[1];
                        android.opengl.GLES31.glGetTexLevelParameteriv(3553, 0, 0x1000, w, 0);
                        android.opengl.GLES31.glGetTexLevelParameteriv(3553, 0, 0x1001, h, 0);
                        android.opengl.GLES31.glGetTexLevelParameteriv(3553, 0, 0x1003, f, 0);
                        int[] fbo = new int[1];
                        android.opengl.GLES20.glGetIntegerv(0x8CA6, fbo, 0);
                        emit("p0 screen draw: fbo=" + fbo[0] + " tex=" + tex[0] + " " + w[0] + "x" + h[0]
                            + " ifmt=" + f[0] + " A=" + describe(field(param.thisObject, "A"))
                            + " C=" + describe(field(param.thisObject, "C")));
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
        for (String name : new String[] {"a", "b0", "c0", "l", "m", "u0", "o0", "y0", "z"}) {
            try {
                XposedBridge.hookAllMethods(renderer, name, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!PopAdjustNative.isPopActive()) return;
                        StringBuilder out = new StringBuilder("gl.o.").append(name).append('(');
                        for (Object arg : param.args) out.append(describe(arg)).append(", ");
                        out.append(')');
                        emit(out.toString());
                    }
                });
            } catch (Throwable ignored) {
            }
        }
    }

    private static Object field(Object target, String name) {
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Prints the int fields that identify a frame/texture wrapper. */
    private static String describe(Object value) {
        if (value == null) return "null";
        String name = value.getClass().getName();
        String simple = name.substring(name.lastIndexOf('.') + 1);
        if (!simple.equals("t0") && !simple.equals("m0") && !simple.equals("b") && !simple.equals("w0")) {
            return simple;
        }
        StringBuilder out = new StringBuilder(simple).append('{');
        for (String field : new String[] {"a", "b", "c", "d", "e", "f", "x", "y", "z", "A", "D"}) {
            try {
                Object v = XposedHelpers.getObjectField(value, field);
                if (v instanceof Integer) out.append(field).append('=').append(v).append(' ');
            } catch (Throwable ignored) {
            }
        }
        return out.append('}').toString();
    }
}
