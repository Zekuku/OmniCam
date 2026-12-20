package local.jiege.hook.livephoto;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import local.jiege.hook.common.Log;

/**
 * Round 51 trigger experiment: under which condition does {@code VideoEffectPipeline.onInit} run?
 *
 * <p>Static analysis of camera 7.006.120 (smali in {@code symbols_work/cam_txt}) narrows it down to
 * exactly one place. {@code sh.j3} (VideoEffectPipeline, {@code oh.n3} in 7.006.120) is a lazy
 * singleton (the old {@code oh.n3$c.a}); its renderer callback {@code onInit} is only ever invoked
 * from {@code com.oplus.camera.common.gl.a0.run} (the "VideoEffectProcessThread", {@code gl.y} in
 * 7.006.120) and that thread is only ever started in {@code qh.y.A8} — the method that queues one
 * image into the live-photo video encoder. The start sits behind
 *
 * <pre>
 *   if (this.P == null || this.P.y) skip;          // presenter / a flag
 *   n3 = this.B0; if (n3 == null) skip;
 *   if (!n3.E) skip;                               // E = thread alive
 *   if (!n3.g0) skip;                              // g0 = render requested (set by n3.H)
 *   ... n3.x(reset; F in 120), n3.H(null,false) → teardown
 *   if (!n3.E) { create EIS proc + gl.y thread; if (f1 != null) { y.g = f1; y.h = g1; } y.start(); }
 *   n3.E = true;
 * </pre>
 *
 * <p>{@code f1} (encoder input surfaces) is only allocated by {@code qh.y.z8}, which is handed the
 * codec formats in a {@code qh.y$c} holder. So the working hypothesis is a <b>race</b>: if the first
 * {@code A8} runs before {@code z8} allocated the surfaces, the GL thread is started with
 * {@code y.g == null}, {@code y.run()} throws at {@code g[0]} and {@code onInit} never happens —
 * that would be the "zero copy direct output" sessions.
 *
 * <p>This probe is read-only: it logs the real values at each decision point and nothing else.
 * Marker {@code files/jiege/live_trigger_probe}; remove it to stop.
 */
public final class LiveVideoTriggerProbe {
    private static final String TAG = "LiveTrigger";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File ENABLE = new File(ROOT, "live_trigger_probe");

    private static final AtomicInteger QUEUE = new AtomicInteger();
    private static Class<?> CONFIG;

    private LiveVideoTriggerProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "trigger probe", () -> {
            CONFIG = XposedHelpers.findClass("rh.a", classLoader);
            // qh.y is the clip encoder class (renamed by R8 in 424). It kept A8/z8 and every field
            // read below (B0, P, f1, g1, Q0, U0, W0, V0, h1); only their types were renamed.
            Class<?> encoder = XposedHelpers.findClass("qh.y", classLoader);
            Class<?> pipeline = XposedHelpers.findClass("sh.j3", classLoader);
            // gl.a0 is gl.y in 7.006.120: sh.j3.t has that type now (33 refs either way).
            Class<?> glThread = XposedHelpers.findClass("com.oplus.camera.common.gl.a0", classLoader);

            // A8 = queue one image into the live video encoder. Only here can the GL thread start.
            XposedBridge.hookAllMethods(encoder, "A8", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    int n = QUEUE.incrementAndGet();
                    if (n > 3 && n % 30 != 0) return;
                    Object self = param.thisObject;
                    Object video = field(self, "B0");
                    Log.i(TAG, "A8 #" + n + " " + describe(self, video));
                }
            });

            // Encoder surfaces are allocated here; the GL thread needs them.
            XposedBridge.hookAllMethods(encoder, "z8", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    Object self = param.thisObject;
                    Log.i(TAG, "z8 codec formats -> f1=" + surfaces(field(self, "f1"))
                        + " g1=" + arrayLength(field(self, "g1"))
                        + " B0=" + (field(self, "B0") == null ? "null" : "ok"));
                }
            });

            // Thread lifecycle: creation happens inside A8, run() calls onInit.
            XposedBridge.hookAllConstructors(glThread, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    Log.i(TAG, "gl thread created: " + param.args[0] + " renderer="
                        + (param.args.length > 1 ? String.valueOf(param.args[1]) : "?"));
                }
            });
            XposedBridge.hookAllMethods(glThread, "run", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    Log.i(TAG, "gl thread run: " + param.thisObject);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    Throwable error = param.getThrowable();
                    Object self = param.thisObject;
                    Log.i(TAG, "gl thread run end" + (error == null ? "" : " THREW " + error)
                        + " g=" + arrayLength(field(self, "g")) + " h=" + arrayLength(field(self, "h")));
                }
            });

            // The encoder input decision: sh.r1.J1 (oh.y1.H1 in 7.006.120) builds the clip's
            // MediaFormat and picks either COLOR_FormatSurface (the GL pipeline can draw into it) or a
            // YUV color-format (the frame is copied in as a ByteBuffer, so the GL pipeline is never
            // involved). J1 grew a trailing boolean against H1; log it as arg3.
            Class<?> presenter = XposedHelpers.findClass("sh.r1", classLoader);
            XposedBridge.hookAllMethods(presenter, "J1", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    Object self = param.thisObject;
                    // n1 is the 424 name of the old watermarked flag l1. The other booleans below
                    // still exist under their 120 names in 424 (Y/z0/X/Q) but the reads no longer
                    // line up one-to-one, so treat those labels as unverified until a run re-checks
                    // them; only n1 is pinned by the field map.
                    Log.i(TAG, "J1 in: sizes=" + arrays(param.args.length > 1 ? param.args[1] : null)
                        + " crop=" + (param.args.length > 0 ? param.args[0] : "?")
                        + " n1=" + field(self, "n1") + " Y=" + field(self, "Y")
                        + " z0=" + field(self, "z0") + " X(hdr)=" + field(self, "X")
                        + " Q(nv12)=" + field(self, "Q") + " f=" + yes("f")
                        + " arg3=" + (param.args.length > 3 ? param.args[3] : "-"));
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    Object result = param.getResult();
                    if (!(result instanceof Object[])) return;
                    StringBuilder out = new StringBuilder("J1 out:");
                    for (Object item : (Object[]) result) {
                        if (!(item instanceof android.media.MediaFormat)) continue;
                        android.media.MediaFormat format = (android.media.MediaFormat) item;
                        out.append(" [").append(format.getString(android.media.MediaFormat.KEY_MIME))
                            .append(' ').append(intOf(format, android.media.MediaFormat.KEY_WIDTH))
                            .append('x').append(intOf(format, android.media.MediaFormat.KEY_HEIGHT))
                            .append(" color-format=0x")
                            .append(Integer.toHexString(intOf(format, "color-format")))
                            .append(" size=").append(item != null).append(']');
                    }
                    Log.i(TAG, out.toString());
                }
            });

            // State transitions the init block depends on (all read-only).
            hookPipeline(pipeline, "H", "n3.H(request render)");
            hookPipeline(pipeline, "x", "n3.x(reset, was F)");
            hookPipeline(pipeline, "b", "n3.b(lut source)");
            hookPipeline(pipeline, "K", "n3.K(encoder surface)");
            hookPipeline(pipeline, "L", "n3.L(onInitError)");
            hookPipeline(pipeline, "a", "n3.a(onDestroy)");

            Log.i(TAG, "installed" + (ENABLE.exists() ? " (armed)" : " (idle)"));
        });
    }

    private static void hookPipeline(Class<?> pipeline, String name, String label) {
        XposedBridge.hookAllMethods(pipeline, name, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!ENABLE.exists()) return;
                Object self = param.thisObject;
                Log.i(TAG, label + " E=" + field(self, "E") + " g0=" + field(self, "g0")
                    + " n0=" + field(self, "n0") + " w=" + (field(self, "w") == null ? "null" : "ok")
                    + " f1=" + surfaces(field(self, "Q0")));
            }
        });
    }

    /** One-line snapshot of everything the init block reads. */
    private static String describe(Object self, Object pipeline) {
        StringBuilder out = new StringBuilder();
        out.append("P=").append(field(self, "P") == null ? "null" : "ok");
        out.append(" f1=").append(surfaces(field(self, "f1")));
        out.append(" Q0=").append(field(self, "Q0"));
        out.append(" U0/W0/V0=").append(field(self, "U0")).append('/')
            .append(field(self, "W0")).append('/').append(field(self, "V0"));
        out.append(" h1=").append(field(self, "h1") == null ? "null" : "ok");
        if (pipeline == null) {
            out.append(" B0=null");
        } else {
            out.append(" B0={E=").append(field(pipeline, "E"))
                .append(",g0=").append(field(pipeline, "g0"))
                .append(",n0=").append(field(pipeline, "n0"))
                .append(",w=").append(field(pipeline, "w") == null ? "null" : "ok")
                .append(",Q0=").append(surfaces(field(pipeline, "Q0")))
                .append('}');
        }
        out.append(" cfg=").append(configs());
        return out.toString();
    }

    /** rh.a (nh.a in 7.006.120) is the live-photo video config bit collector; the init block asks
     *  d() = f() &amp;&amp; h. */
    private static String configs() {
        return "a=0x" + Integer.toHexString(intStatic("a"))
            + " f=" + yes("f") + " d=" + yes("d") + " g=" + yes("g")
            + " m=" + boolStatic("m") + " n=" + boolStatic("n") + " b=" + boolStatic("b");
    }

    private static String yes(String method) {
        try {
            Object value = XposedHelpers.callStaticMethod(CONFIG, method);
            return String.valueOf(value);
        } catch (Throwable error) {
            return "?";
        }
    }

    private static int intStatic(String name) {
        try {
            return XposedHelpers.getStaticIntField(CONFIG, name);
        } catch (Throwable error) {
            return -1;
        }
    }

    private static String boolStatic(String name) {
        try {
            return String.valueOf(XposedHelpers.getStaticBooleanField(CONFIG, name));
        } catch (Throwable error) {
            return "?";
        }
    }

    private static Object field(Object target, String name) {
        if (target == null) return null;
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable error) {
            try {
                return XposedHelpers.getBooleanField(target, name);
            } catch (Throwable ignored) {
                try {
                    return XposedHelpers.getIntField(target, name);
                } catch (Throwable ignoredToo) {
                    return null;
                }
            }
        }
    }

    private static int intOf(android.media.MediaFormat format, String key) {
        try {
            return format.containsKey(key) ? format.getInteger(key) : -1;
        } catch (Throwable error) {
            return -1;
        }
    }

    private static String arrays(Object value) {
        if (value == null) return "null";
        return java.util.Arrays.deepToString(new Object[] {value});
    }

    private static String surfaces(Object value) {
        if (!(value instanceof Object[])) return value == null ? "null" : String.valueOf(value);
        Object[] array = (Object[]) value;
        StringBuilder out = new StringBuilder("[" + array.length);
        for (Object item : array) {
            out.append(',').append(item == null ? "null" : "ok");
        }
        return out.append(']').toString();
    }

    private static String arrayLength(Object value) {
        if (value == null) return "null";
        if (value.getClass().isArray()) return String.valueOf(java.lang.reflect.Array.getLength(value));
        return String.valueOf(value);
    }
}
