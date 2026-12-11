package local.jiege.hook.wide;

import android.os.SystemClock;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Read-only probe (marker {@code files/jiege/wide21w}, default off): where do the five "shortcut
 * focal length" circles under the preview come from?
 *
 * <p>Round 72 changed three config lists ({@code street.default.zoom.focal.length.config},
 * {@code available.sat.all.zoomvalues}, {@code sat.zoom.marked.zoomvalues}) and the wheel never
 * moved. The decompiled zoom presenter is {@code com.oplus.camera.feature.zoom.ui.e2}; this class
 * prints every place that could be the source, without changing a single value:
 * <ul>
 *   <li>every {@code CameraConfig} reader (list / float / array) whose key mentions zoom, focal or
 *       lens, with the value the camera actually got;</li>
 *   <li>{@code yl.g} = ZoomValues: {@code f} / {@code l} (the "more lens" / "all zoomvalues" raw
 *       lists), {@code m} (per-mode list) and {@code n} (the "ratio(focal)" parser);</li>
 *   <li>{@code wl.i0.c2/d2}: the model's per-mode stop list and the lens-bag list;</li>
 *   <li>{@code e2.i(F)} = addClickPoints, {@code e2.t()} = the ratio-to-focal map the seek bar
 *       draws, {@code e2.x0()} = the sorted stop ratios, plus the {@code e2} lists themselves
 *       ({@code b} click points, {@code c}, {@code d}, {@code e}, {@code f}, {@code g}).</li>
 * </ul>
 * Log tag {@code Wide21Wheel}; every distinct line is printed once.
 */
public final class Wide21Wheel {
    private static final String TAG = "Wide21Wheel";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21w");
    private static final String CONFIG = "com.oplus.camera.configure.CameraConfig";
    /** ZoomValues / ZoomHelpUtil, obfuscated short names of this build. */
    private static final String ZOOM_VALUES = "yl.g";
    private static final String ZOOM_HELP = "yl.i";
    private static final String ZOOM_UI = "com.oplus.camera.feature.zoom.ui.e2";
    private static final String ZOOM_MODEL = "wl.i0";
    /** vl.f : default wide focal length ("默认广角焦段") resolver. */
    private static final String ZOOM_FOCAL = "vl.f";
    private static final long CHECK_MS = 1000;
    private static final int LIMIT = 300;

    private static long checkedAt;
    private static boolean on;
    private static final Set<String> seen = new HashSet<>();
    private static int lines;

    private Wide21Wheel() {}

    private static boolean on() {
        long now = SystemClock.elapsedRealtime();
        if (now - checkedAt < CHECK_MS) return on;
        checkedAt = now;
        on = MARKER.exists();
        return on;
    }

    private static void print(String message) {
        if (!on() || lines >= LIMIT) return;
        if (!seen.add(message)) return;
        lines++;
        Log.i(TAG, message);
    }

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "config readers", () -> installConfigHooks(classLoader));
        Log.guard(TAG, "zoom values", () -> installZoomValuesHooks(classLoader));
        Log.guard(TAG, "zoom model", () -> installModelHooks(classLoader));
        Log.guard(TAG, "zoom ui", () -> installUiHooks(classLoader));
        Log.guard(TAG, "zoom focal", () -> installFocalHooks(classLoader));
        Log.i(TAG, "installed, marker=" + (MARKER.exists() ? "on" : "off"));
    }

    // --- CameraConfig: every reader that can return a zoom list or a zoom point value -----------

    private static void installConfigHooks(ClassLoader classLoader) {
        hookAll(CONFIG, classLoader, "u", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                String key = String.valueOf(param.args[0]);
                if (!interesting(key)) return;
                print("config list " + key + " = " + text(param.getResult()));
            }
        });
        hookAll(CONFIG, classLoader, "h", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                String key = String.valueOf(param.args[0]);
                if (!interesting(key)) return;
                print("config list(h) " + key + " = " + text(param.getResult()));
            }
        });
        hookAll(CONFIG, classLoader, "j", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                String key = String.valueOf(param.args[0]);
                if (!interesting(key)) return;
                print("config float " + key + " = " + param.getResult());
            }
        });
        hookAll(CONFIG, classLoader, "i", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                if (param.args.length < 2) return;
                String key = String.valueOf(param.args[1]);
                if (!interesting(key)) return;
                print("config float " + key + " = " + param.getResult());
            }
        });
        hookAll(CONFIG, classLoader, "f", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                String key = String.valueOf(param.args[0]);
                if (!interesting(key)) return;
                print("config array " + key + " = " + text(param.getResult()));
            }
        });
        hookAll(CONFIG, classLoader, "g", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                String key = String.valueOf(param.args[0]);
                if (!interesting(key)) return;
                print("config array " + key + " = " + text(param.getResult()));
            }
        });
    }

    private static boolean interesting(String key) {
        return key != null && (key.contains("zoom") || key.contains("focal") || key.contains("lens"));
    }

    // --- ZoomValues (yl.g): the raw config lists and the parsed stops ---------------------------

    private static void installZoomValuesHooks(ClassLoader classLoader) {
        hookAll(ZOOM_VALUES, classLoader, "f", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("ZoomValues.f(" + param.args[0] + "," + param.args[1] + "," + param.args[2]
                    + "," + param.args[3] + ") = " + text(param.getResult()));
            }
        });
        hookAll(ZOOM_VALUES, classLoader, "l", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("ZoomValues.l(" + param.args[0] + "," + param.args[1] + "," + param.args[2]
                    + "," + param.args[3] + ") = " + text(param.getResult()));
            }
        });
        hookAll(ZOOM_VALUES, classLoader, "m", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("ZoomValues.m(" + param.args[0] + ") = " + text(param.getResult()));
            }
        });
        hookAll(ZOOM_VALUES, classLoader, "n", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("ZoomValues.n(" + text(param.args[0]) + ") = " + text(param.getResult()));
            }
        });
        hookAll(ZOOM_HELP, classLoader, "g", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("ZoomHelp.setZoomValues(" + text(param.args[0]) + ")");
            }
        });
    }

    // --- model ---------------------------------------------------------------------------------

    private static void installModelHooks(ClassLoader classLoader) {
        hookAll(ZOOM_MODEL, classLoader, "c2", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("i0.c2(" + param.args[0] + ") = " + text(param.getResult()));
            }
        });
        hookAll(ZOOM_MODEL, classLoader, "d2", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("i0.d2() lens bag = " + text(param.getResult()));
            }
        });
    }

    // --- presenter: the lists that reach the seek bar ------------------------------------------

    private static void installUiHooks(ClassLoader classLoader) {
        hookAll(ZOOM_UI, classLoader, "i", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                if (param.args.length != 1) return;
                print("e2.addClickPoint(" + param.args[0] + ")");
                float v = ((Number) param.args[0]).floatValue();
                if (Math.abs(v - 1.16f) <= 5e-3f) print("e2.addClickPoint stack: " + stack());
            }
        });
        hookAll(ZOOM_UI, classLoader, "t", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("e2.t() ratio->focal = " + text(param.getResult()));
            }
        });
        hookAll(ZOOM_UI, classLoader, "x0", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("e2.x0() done | " + dumpUi(param.thisObject));
            }
        });
        hookAll(ZOOM_UI, classLoader, "E", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("e2.E(seekbar params) | " + dumpUi(param.thisObject));
            }
        });
    }

    /** vl.f.e(String mode) -> the "default wide stop" that seeds the base click point. */
    private static void installFocalHooks(ClassLoader classLoader) {
        hookAll(ZOOM_FOCAL, classLoader, "e", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                print("vl.f.e(" + param.args[0] + ") = " + text(param.getResult()));
            }
        });
    }

    private static String stack() {
        StringBuilder out = new StringBuilder();
        for (StackTraceElement frame : new Throwable().getStackTrace()) {
            String cls = frame.getClassName();
            if (cls.startsWith("de.robv.android.xposed") || cls.startsWith("java.lang.Thread")) continue;
            if (cls.equals(Wide21Wheel.class.getName())) continue;
            if (out.length() > 0) out.append(" < ");
            out.append(cls).append('.').append(frame.getMethodName());
            if (out.length() > 160) break;
        }
        return out.toString();
    }

    /** The six ArrayLists of the presenter that the seek bar receives. */
    private static String dumpUi(Object ui) {
        if (ui == null) return "ui=null";
        StringBuilder out = new StringBuilder();
        for (String name : new String[] {"b", "c", "d", "e", "f", "g"}) {
            try {
                Field field = ui.getClass().getDeclaredField(name);
                field.setAccessible(true);
                Object value = field.get(ui);
                if (out.length() > 0) out.append(" | ");
                out.append(name).append('=').append(text(value));
            } catch (Throwable ignored) {
                // field renamed or absent on this build
            }
        }
        return out.toString();
    }

    // --- plumbing ------------------------------------------------------------------------------

    private static void hookAll(String className, ClassLoader classLoader, String methodName,
        XC_MethodHook callback) {
        Class<?> type = XposedHelpers.findClass(className, classLoader);
        int hooked = 0;
        for (Method method : type.getDeclaredMethods()) {
            if (!method.getName().equals(methodName)) continue;
            XposedBridge.hookMethod(method, callback);
            hooked++;
        }
        if (hooked == 0) Log.i(TAG, "missing " + className + "." + methodName);
    }

    /** Reads a list / array / map / ZoomValue into a compact string. */
    private static String text(Object value) {
        if (value == null) return "null";
        if (value instanceof List) {
            List<?> list = (List<?>) value;
            StringBuilder out = new StringBuilder("[");
            for (Object item : list) {
                if (out.length() > 1) out.append(", ");
                out.append(item(item));
            }
            return out.append(']').toString();
        }
        if (value instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) value;
            StringBuilder out = new StringBuilder("{");
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (out.length() > 1) out.append(", ");
                out.append(entry.getKey()).append("->").append(entry.getValue());
            }
            return out.append('}').toString();
        }
        if (value instanceof float[]) {
            float[] array = (float[]) value;
            StringBuilder out = new StringBuilder("[");
            for (float item : array) {
                if (out.length() > 1) out.append(", ");
                out.append(item);
            }
            return out.append(']').toString();
        }
        if (value.getClass().isArray()) return String.valueOf(java.util.Arrays.toString((Object[]) value));
        return item(value);
    }

    /** "ratio(b)" for the ZoomValue class (fields a = ratio, b = 35 mm focal, c = label). */
    private static String item(Object value) {
        if (value == null) return "null";
        if (value instanceof String || value instanceof Number || value instanceof Float) {
            return String.valueOf(value);
        }
        try {
            Class<?> type = value.getClass();
            if (!"vl.g".equals(type.getName())) return String.valueOf(value);
            Field ratio = type.getDeclaredField("a");
            Field focal = type.getDeclaredField("b");
            Field label = type.getDeclaredField("c");
            ratio.setAccessible(true);
            focal.setAccessible(true);
            label.setAccessible(true);
            return label.get(value) + "(" + ratio.get(value) + "/" + focal.get(value) + "mm)";
        } catch (Throwable ignored) {
            return String.valueOf(value);
        }
    }
}
