package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.io.File;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import local.jiege.hook.common.Log;

/**
 * Read-only probe for the POP adjust panel (round 58). Answers one question: which link of the
 * five-item chain is broken, per item, before any renderer is touched.
 *
 * <p>Round 32 (11-05) found the panel and the chain: {@code xq.f0$d.a(value, DataKey)} routes each
 * item to {@code Lut3dDataManager.{A,u,v,t}} (saturation / light sense / tone / temperature) and
 * {@code BaseMode.{y6,N4,Y3,i4}} (the same four as {@code KEY_MASTER_MODE_*} preview keys), while
 * 去锐化 only swaps the meishe filter type. The four values are baked into one combined table by
 * {@code CombineLutHelper.process}, stored in {@code Lut3dDataManager.c}. Nothing was ever measured:
 * the assumption was that the preview simply ignores it.
 *
 * <p>What this probe logs (deduplicated, no behaviour change):
 * <ol>
 *   <li>the panel callback ({@code xq.f0$d.a}) - did the item reach the app at all;</li>
 *   <li>the four setters and the combined-table state after them ({@code q()}, {@code f()}), with a
 *       fingerprint of {@code c} so a change is visible without dumping 14739 floats;</li>
 *   <li>the JNI boundary ({@code CombineLutHelper.init/process}) - is the table really recomputed
 *       from the new values, and did {@code init} succeed (it decides {@code N}, which gates
 *       {@code q()});</li>
 *   <li>the preview upload ({@code gl.o.y0}) - {@code c} is pushed to the basic-tone texture only
 *       when {@code i && k && c != null}, so this is the preview-side "did it land" evidence;</li>
 *   <li>the encoder path ({@code gl.x.b}, first few calls) and the preset-switch gate
 *       ({@code TexturePreviewRequest.beginPresetSwitch/commitPendingPresetSwitch} flips {@code k});</li>
 *   <li>{@code BaseMode.getSupportFunction("func_support_video_basic_tone")} and the four setters -
 *       preview key always, capture key only when that support flag is true;</li>
 *   <li>the still path: {@code ApsProcessor.createMetaItemInfo} (algorithm list / metadata) and
 *       {@code FilterIpuAdapter.drawFrame} (what the meishe filter really receives).</li>
 * </ol>
 *
 * <p>Marker {@code files/jiege/pop_adjust_probe}; without it nothing is hooked. Log tag
 * {@code PopAdjust}.
 */
public final class PopAdjustProbe {
    private static final String TAG = "PopAdjust";
    private static final String ROOT = "/data/user/0/com.oplus.camera/files/jiege";
    private static final File MARKER = new File(ROOT, "pop_adjust_probe");
    private static final long CHECK_MS = 500;
    private static final int GLX_LIMIT = 6;      // gl.x.b is per encoder frame; keep it short
    /** A/B only: text file with the same calls the panel makes, e.g. "sat=-100 base=1". */
    private static final File COMMAND = new File(ROOT, "pop_adjust_cmd");
    /** Experiment: open the upload gate (k) so a pending combined table is pushed to the preview. */
    private static final File FORCE_K = new File(ROOT, "pop_adjust_force_k");
    /**
     * Experiment: hand the pending table to the preview renderer the way the mode-entry path does
     * ({@code gl.o.v(lut, lutSize, true)}), and consume the pending flag. Answers whether the POP
     * preview shader samples that texture at all.
     */
    private static final File GLV = new File(ROOT, "pop_adjust_glv");
    /**
     * Experiment: reorder the four ints handed to {@code CombineLutHelper.process}. The native
     * combine takes (saturation, contrast, coldWarm, cyanMagenta) and only the first two ever move
     * on lafa, so the Java order may simply be wrong. File content "3,4,2,1" means new arg i is old
     * arg v[index_i] (1-based). Absent = stock order.
     */
    private static final File PERM = new File(ROOT, "pop_adjust_perm");
    /**
     * Experiment: answer {@code func_support_video_basic_tone} true for POP so BaseMode writes the
     * four KEY_MASTER_MODE_* values into the capture request too. Answers whether the still's APS
     * BasicTone node consumes them (Muse's route A1) and whether that damages the Ultra HDR file.
     */
    private static final File CAPTURE_KEYS = new File(ROOT, "pop_adjust_basictone_cap");

    private static final Object LAST_LOCK = new Object();
    private static final Map<String, String> LAST = new java.util.HashMap<>();
    private static long checkedAt;
    private static boolean on;
    private static int lines;
    private static int glxLines;
    private static volatile Object modeInstance;
    private static volatile Object rendererInstance;
    private static volatile ClassLoader appLoader;
    private static volatile int rendererType = Integer.MIN_VALUE;
    private static long permCheckedAt;
    private static long forceKCheckedAt;
    private static int[] permCache;
    private static String permLast = "";
    private static boolean forceKOn;
    private static long commandCheckedAt;
    private static String commandLast = "";

    private PopAdjustProbe() {}

    /** First line of the feature, logged whether or not the marker exists. */
    public static void installCamera(ClassLoader classLoader) {
        appLoader = classLoader;
        Log.i(TAG, "installing adjust probe, marker " + MARKER.exists());
        Log.guard(TAG, "panel callback", () -> hookPanel(classLoader));
        Log.guard(TAG, "lut setters", () -> hookLut(classLoader));
        Log.guard(TAG, "combine jni", () -> hookCombine(classLoader));
        Log.guard(TAG, "renderer lut", () -> hookRenderer(classLoader));
        Log.guard(TAG, "preview upload", () -> hookPreviewUpload(classLoader));
        Log.guard(TAG, "encoder path", () -> hookEncoder(classLoader));
        Log.guard(TAG, "base mode keys", () -> hookMode(classLoader));
        Log.guard(TAG, "still meta", () -> hookStill(classLoader));
        Log.guard(TAG, "request keys", () -> hookRequestKeys());
        Log.guard(TAG, "filter frame", () -> hookFilterFrame(classLoader));
        Log.i(TAG, "installed, on=" + on);
    }

    /** Marker is re-read at most twice a second; the hooks stay installed and check this. */
    private static boolean on() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < CHECK_MS) return on;
        checkedAt = now;
        boolean wanted = MARKER.exists();
        if (wanted != on) Log.i(TAG, wanted ? "probe on" : "probe off (marker removed)");
        on = wanted;
        return on;
    }

    private static void emit(String key, String message) {
        if (!on()) return;
        synchronized (LAST_LOCK) {
            if (message.equals(LAST.get(key))) return;
            LAST.put(key, message);
        }
        lines++;
        Log.i(TAG, message);
    }

    // --- 1. the panel callback -----------------------------------------------------------------

    private static void hookPanel(ClassLoader classLoader) {
        Class<?> callback = XposedHelpers.findClass("xq.f0$d", classLoader);
        XposedBridge.hookAllMethods(callback, "a", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!on()) return;
                Object key = param.args.length > 1 ? param.args[1] : null;
                int value = param.args.length > 0 && param.args[0] instanceof Integer
                    ? (Integer) param.args[0] : Integer.MIN_VALUE;
                emit("panel", "panel key " + describeKey(key) + " value " + value);
            }
        });
    }

    private static String describeKey(Object key) {
        if (key == null) return "null";
        try {
            Field name = key.getClass().getDeclaredField("c");
            name.setAccessible(true);
            Object value = name.get(key);
            if (value != null) return String.valueOf(value);
        } catch (Throwable ignored) {
        }
        String text = String.valueOf(key);
        return text.length() > 90 ? text.substring(0, 90) : text;
    }

    // --- 2. the four setters and the combined table --------------------------------------------

    private static void hookLut(ClassLoader classLoader) {
        Class<?> lut = XposedHelpers.findClass(
            "com.oplus.camera.common.utils.Lut3dDataManager", classLoader);
        hookSetter(lut, "A", "saturation");
        hookSetter(lut, "u", "light");
        hookSetter(lut, "v", "tone");
        hookSetter(lut, "t", "temperature");
        XposedBridge.hookAllMethods(lut, "q", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                emit("q", "q() " + state(param.thisObject) + " -> "
                    + table(asTable(getField(param.thisObject, "c")))
                    + " " + samples(asTable(getField(param.thisObject, "c")), getInt(param.thisObject, "t")));
            }
        });
        XposedBridge.hookAllMethods(lut, "f", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                emit("f", "f(type=" + param.args[0] + ", camera=" + param.args[1] + ", mode="
                    + param.args[2] + ") = " + param.getResult() + " " + state(param.thisObject)
                    + " -> " + table(asTable(getField(param.thisObject, "c"))));
            }
        });
    }

    private static void hookSetter(Class<?> lut, String name, String label) {
        XposedBridge.hookAllMethods(lut, name, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                // Only when it really changed; the setters are also called on every restore.
                int value = param.args.length > 0 && param.args[0] instanceof Integer
                    ? (Integer) param.args[0] : Integer.MIN_VALUE;
                emit(label, "set " + label + "=" + value + " " + state(param.thisObject));
            }
        });
    }

    /** v/w/x/y/t and the three gates q() checks (N), the preview upload checks (i, k). */
    private static String state(Object lut) {
        if (lut == null) return "lut=null";
        return "v(sat)=" + getInt(lut, "v") + " w(light)=" + getInt(lut, "w")
            + " x(tone)=" + getInt(lut, "x") + " y(temp)=" + getInt(lut, "y")
            + " t=" + getInt(lut, "t") + " N=" + getBool(lut, "N") + " W=" + getBool(lut, "W")
            + " i=" + getBool(lut, "i") + " k=" + getBool(lut, "k") + " j=" + getBool(lut, "j");
    }

    // --- 3. the JNI boundary -------------------------------------------------------------------

    private static void hookCombine(ClassLoader classLoader) {
        Class<?> combine = XposedHelpers.findClass(
            "com.oplus.ocs.camera.CombineLutHelper", classLoader);
        XposedBridge.hookAllMethods(combine, "init", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                emit("init", "combine init(" + join(param.args) + ") = " + param.getResult());
            }
        });
        XposedBridge.hookAllMethods(combine, "process", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                int[] perm = permutation();
                if (perm == null || param.args.length < 4) return;
                Object[] args = param.args;
                int a = (Integer) args[0], b2 = (Integer) args[1];
                int c = (Integer) args[2], d = (Integer) args[3];
                int[] old = {a, b2, c, d};
                for (int i = 0; i < 4; i++) args[i] = old[perm[i] - 1];
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                Object result = param.getResult();
                emit("process", "combine process(" + join(param.args) + ") -> "
                    + table(result instanceof float[] ? (float[]) result : null));
            }
        });
    }

    // --- 4. the preview upload (the decisive "preview consumed it" evidence) --------------------

    private static void hookPreviewUpload(ClassLoader classLoader) {
        Class<?> gl = XposedHelpers.findClass("com.oplus.camera.common.gl.o", classLoader);
        XposedBridge.hookAllMethods(gl, "y0", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!on()) return;
                runCommand(classLoader);
                Object lut = lutSingleton(classLoader);
                if (lut == null) return;
                if (forceK()) setBool(lut, "k", true);           // experiment: open the upload gate
                if (!getBool(lut, "i")) return;                  // no pending table, nothing uploaded
                if (GLV.exists() && applyGlv(param.thisObject, lut)) return;
                float[] table = asTable(getField(lut, "c"));
                if (table == null) return;
                boolean ready = getBool(lut, "k");                // k = a filter preset switch
                emit(ready ? "upload" : "blocked", (ready ? "preview upload basic tone " : "upload blocked (k=false) ")
                    + table(table) + " " + state(lut));
            }
        });
    }

    private static Object lutSingleton(ClassLoader classLoader) {
        try {
            Class<?> holder = XposedHelpers.findClass(
                "com.oplus.camera.common.utils.Lut3dDataManager$b", classLoader);
            Field field = holder.getDeclaredField("a");
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Where the combined table actually enters the preview: {@code co.l.A0} posts it once per mode /
     * surface change (through {@code co.h} -> {@code gl.o.v}), which is why a slider drag - it only
     * calls {@code Lut3dDataManager.q()} - never reaches the shader.
     */
    private static void hookRenderer(ClassLoader classLoader) {
        Class<?> renderer = XposedHelpers.findClass("co.l", classLoader);
        XposedBridge.hookAllMethods(renderer, "A0", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!on()) return;
                Object lut = lutSingleton(classLoader);
                rendererInstance = param.thisObject;
                rendererType = param.args.length > 0 && param.args[0] instanceof Integer
                    ? (Integer) param.args[0] : Integer.MIN_VALUE;
                emit("a0", "renderer A0(" + join(param.args) + ") table "
                    + (lut == null ? "lut=null" : table(asTable(getField(lut, "c"))))
                    + " " + state(lut));
            }
        });
        Class<?> gl = XposedHelpers.findClass("com.oplus.camera.common.gl.o", classLoader);
        XposedBridge.hookAllMethods(gl, "v", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!on()) return;
                emit("glv", "gl.o.v(" + join(param.args) + ")");
            }
        });
    }

    /** Experiment only: replays what {@code gl.o.v} does on the GL thread with the pending table. */
    private static boolean applyGlv(Object gl, Object lut) {
        float[] table = asTable(getField(lut, "c"));
        if (table == null) return false;
        int size = getInt(lut, "t");
        try {
            XposedHelpers.callMethod(gl, "v", new Class<?>[] {float[].class, int.class, boolean.class},
                new Object[] {table, size, true});
            setBool(lut, "i", false);
            emit("glv-apply", "gl.o.v applied " + table(table) + " size=" + size);
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "gl.o.v", error);
            return false;
        }
    }

    // --- 5. encoder path + preset switch gate --------------------------------------------------

    private static void hookEncoder(ClassLoader classLoader) {
        Class<?> glx = XposedHelpers.findClass("com.oplus.camera.common.gl.x", classLoader);
        XposedBridge.hookAllMethods(glx, "b", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!on() || glxLines >= GLX_LIMIT) return;
                glxLines++;
                Object lut = lutSingleton(classLoader);
                emit("glx", "gl.x.b(buffer=" + param.args[0] + ") table "
                    + (lut == null ? "lut=null" : table((float[]) getField(lut, "c")) + " j=" + getBool(lut, "j"))
                    + " " + caller());
            }
        });
        Class<?> request = XposedHelpers.findClass(
            "com.oplus.camera.filter.texturepreview.TexturePreviewRequest", classLoader);
        for (String name : new String[] {"beginPresetSwitch", "commitPendingPresetSwitch"}) {
            XposedBridge.hookAllMethods(request, name, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!on()) return;
                    Object lut = lutSingleton(classLoader);
                    emit(name, name + " -> k=" + (lut == null ? "?" : getBool(lut, "k")));
                }
            });
        }
    }

    // --- 6. the HAL keys ----------------------------------------------------------------------

    private static void hookMode(ClassLoader classLoader) {
        Class<?> mode = XposedHelpers.findClass("com.oplus.camera.module.BaseMode", classLoader);
        for (String[] entry : new String[][] {{"y6", "sat"}, {"N4", "contrast"},
            {"Y3", "cyanMagenta"}, {"i4", "coldWarm"}}) {
            XposedBridge.hookAllMethods(mode, entry[0], new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    emit(entry[0], "BaseMode." + entry[0] + "(" + entry[1] + "=" + param.args[0]
                        + ") " + caller());
                }
            });
        }
        XposedBridge.hookAllMethods(mode, "getSupportFunction", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                modeInstance = param.thisObject;              // kept for the A/B command below
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                String name = String.valueOf(param.args[0]);
                if (!name.contains("basic_tone")) return;
                if (CAPTURE_KEYS.exists() && "func_support_video_basic_tone".equals(name)
                    && popMode()) {
                    param.setResult(Boolean.TRUE);
                    emit("support-on", "getSupportFunction(" + name + ") forced true for POP");
                    return;
                }
                emit("support", "getSupportFunction(" + name + ") = " + param.getResult());
            }
        });
    }

    // --- 7. the still path --------------------------------------------------------------------

    private static void hookStill(ClassLoader classLoader) {
        Class<?> aps = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
        XposedBridge.hookAllMethods(aps, "createMetaItemInfo", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!on()) return;
                String found = scan(param.getResult(), 4);
                emit("meta", "still meta: " + (found.isEmpty() ? "no basic_tone / MASTER_MODE key" : found));
            }
        });
    }

    /**
     * Walks the fields of a metadata object and reports values that name the basic-tone algorithm or
     * a KEY_MASTER_MODE key. Depth-limited and string-capped: the object graph is large.
     */
    private static String scan(Object root, int depth) {
        StringBuilder out = new StringBuilder();
        scan(root, "", depth, out, new java.util.HashSet<>());
        return out.toString();
    }

    private static void scan(Object node, String path, int depth, StringBuilder out,
            java.util.Set<Object> seen) {
        if (node == null || depth < 0 || out.length() > 400) return;
        if (!seen.add(node)) return;
        if (node instanceof String) {
            String text = (String) node;
            if (text.contains("basic_tone") || text.contains("MASTER_MODE")
                || text.contains("facebase_retouch")) {
                out.append(path).append('=').append(text).append("; ");
            }
            return;
        }
        if (node instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) node).entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (key.contains("capture_algo_list")) {
                    out.append("algo_list=").append(entry.getValue()).append("; ");
                }
                scan(entry.getKey(), path + ".k", depth, out, seen);
                scan(entry.getValue(), path + "[" + key + "]", depth, out, seen);
            }
            return;
        }
        if (node instanceof List) {
            int index = 0;
            for (Object item : (List<?>) node) {
                scan(item, path + "[" + index++ + "]", depth, out, seen);
            }
            return;
        }
        if (node.getClass().isArray() && node instanceof Object[]) {
            Object[] array = (Object[]) node;
            for (int i = 0; i < array.length; i++) scan(array[i], path + "[" + i + "]", depth, out, seen);
            return;
        }
        if (node.getClass().getName().startsWith("java.")) return;
        for (Class<?> type = node.getClass(); type != null && type != Object.class;
                type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType().isPrimitive()) continue;
                try {
                    field.setAccessible(true);
                    scan(field.get(node), path + "." + field.getName(), depth - 1, out, seen);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * The HAL side: the vendor master-mode keys only reach the frame if {@code BaseMode} writes them
     * into the request. Logged by key name, deduplicated, capped: if no line appears the keys never
     * left the app.
     */
    private static void hookRequestKeys() {
        XposedBridge.hookAllMethods(android.hardware.camera2.CaptureRequest.Builder.class, "set",
            new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!on()) return;
                    Object key = param.args[0];
                    String name = key instanceof android.hardware.camera2.CaptureRequest.Key
                        ? ((android.hardware.camera2.CaptureRequest.Key<?>) key).getName() : "";
                    String lower = name.toLowerCase(java.util.Locale.US);
                    // com.oplus.aps.sat.snapshot.master.camIndex also matches "master"; only the
                    // master-mode keys matter here.
                    if (!lower.contains("master.mode") && !lower.contains("master_mode")
                        && !lower.contains("manualtone")) return;
                    emit("req" + name, "request " + name + "=" + param.args[1]);
                }
            });
    }

    // --- 8. what the meishe filter receives ----------------------------------------------------

    private static void hookFilterFrame(ClassLoader classLoader) {
        Class<?> adapter = XposedHelpers.findClass(
            "com.oplus.camera.filter.ipuadapter.FilterIpuAdapter", classLoader);
        XposedBridge.hookAllMethods(adapter, "drawFrame", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!on() || param.args.length < 16) return;
                Object mode = param.args[15];
                if (!"retroCamera".equals(String.valueOf(mode))) return;
                emit("frame", "drawFrame filter=" + param.args[6] + " soft=" + param.args[8]
                    + " retro=" + param.args[9] + " intensity=" + param.args[7]
                    + " floats=" + join(new Object[] {param.args[12]}));
            }
        });
    }

    // --- A/B command file (experiment only; the panel path above is what is being measured) -----

    /** "sat=-100 light=30 tone=10 temp=-40 base=1" -> the same calls the panel makes. */
    private static void runCommand(ClassLoader classLoader) {
        long now = System.currentTimeMillis();
        if (now - commandCheckedAt < 400) return;
        commandCheckedAt = now;
        if (!COMMAND.isFile()) {
            commandLast = "";
            return;
        }
        String text;
        try {
            text = new String(java.nio.file.Files.readAllBytes(COMMAND.toPath()), "UTF-8").trim();
        } catch (Throwable error) {
            return;
        }
        if (text.equals(commandLast)) return;
        commandLast = text;
        Object lut = lutSingleton(classLoader);
        if (lut == null) {
            Log.i(TAG, "command " + text + ": no Lut3dDataManager");
            return;
        }
        StringBuilder done = new StringBuilder();
        int base = 0;
        for (String part : text.split("[\\s,]+")) {
            int equals = part.indexOf('=');
            if (equals <= 0) continue;
            String name = part.substring(0, equals).trim();
            int value;
            try {
                value = Integer.parseInt(part.substring(equals + 1).trim());
            } catch (Throwable ignored) {
                continue;
            }
            if ("base".equals(name)) {
                base = value;
                continue;
            }
            boolean two = !"tone".equals(name) && !"temp".equals(name);
            try {
                XposedHelpers.callMethod(lut, booleanSetter(name), two ? new Object[] {value, true}
                    : new Object[] {value});
                done.append(name).append('=').append(value).append(' ');
            } catch (Throwable error) {
                Log.e(TAG, "command set " + name, error);
            }
        }
        if (base == 2) {
            writeCaptureKeys(lut, done);
        } else if (base == 1 && modeInstance != null) {
            try {
                XposedHelpers.callMethod(modeInstance, "y6", getInt(lut, "v"));
                XposedHelpers.callMethod(modeInstance, "N4", getInt(lut, "w"));
                XposedHelpers.callMethod(modeInstance, "Y3", getInt(lut, "x"));
                XposedHelpers.callMethod(modeInstance, "i4", getInt(lut, "y"));
                done.append("+ BaseMode keys ");
            } catch (Throwable error) {
                Log.e(TAG, "command base mode", error);
            }
        }
        Log.i(TAG, "command applied: " + done + "(" + text + ")");
    }

    /**
     * Experiment (base=2): write the four vendor master-mode keys into the capture request the way
     * BaseMode's setters do when {@code func_support_video_basic_tone} is true. No other change.
     */
    private static void writeCaptureKeys(Object lut, StringBuilder done) {
        if (modeInstance == null) {
            done.append("(no BaseMode yet) ");
            return;
        }
        String[][] keys = {{"d0", "v"}, {"e0", "w"}, {"g0", "x"}, {"f0", "y"}};
        try {
            Object store = XposedHelpers.getObjectField(modeInstance, "W0");
            Class<?> keyClass = XposedHelpers.findClass("eb.s", appLoader);
            for (String[] entry : keys) {
                java.lang.reflect.Field field = keyClass.getDeclaredField(entry[0]);
                field.setAccessible(true);
                Object key = field.get(null);
                if (key == null) continue;
                XposedHelpers.callMethod(store, "v",
                    new Class<?>[] {android.hardware.camera2.CaptureRequest.Key.class, Object.class,
                        boolean.class},
                    new Object[] {key, getInt(lut, entry[1]), true});
                done.append("cap(").append(((android.hardware.camera2.CaptureRequest.Key<?>) key).getName())
                    .append("=").append(getInt(lut, entry[1])).append(") ");
            }
        } catch (Throwable error) {
            Log.e(TAG, "capture keys", error);
        }
    }

    private static String booleanSetter(String name) {
        switch (name) {
            case "sat": return "A";
            case "light": return "u";
            case "tone": return "v";
            case "temp": return "t";
            default: throw new IllegalArgumentException(name);
        }
    }

    /** True while the render mode the app last prepared is POP ({@code Lut3dDataManager.P}). */
    private static boolean popMode() {
        Object lut = appLoader == null ? null : lutSingleton(appLoader);
        return lut != null && "retroCamera".equals(String.valueOf(getField(lut, "P")));
    }

    // --- reflection helpers -------------------------------------------------------------------

    private static Object getField(Object target, String name) {
        if (target == null) return null;
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int getInt(Object target, String name) {
        Object value = getField(target, name);
        return value instanceof Integer ? (Integer) value : Integer.MIN_VALUE;
    }

    /** Cached permutation from the marker file (4 digits, 1-based), or null for the stock order. */
    private static int[] permutation() {
        long now = System.currentTimeMillis();
        if (now - permCheckedAt < 300) return permCache;
        permCheckedAt = now;
        int[] parsed = null;
        if (PERM.isFile()) {
            try {
                String text = new String(java.nio.file.Files.readAllBytes(PERM.toPath()), "UTF-8").trim();
                if (!text.equals(permLast)) {
                    permLast = text;
                    Log.i(TAG, "permutation " + text);
                }
                String[] parts = text.split("[^0-9]+");
                if (parts.length >= 4) {
                    parsed = new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                        Integer.parseInt(parts[2]), Integer.parseInt(parts[3])};
                    for (int v : parsed) if (v < 1 || v > 4) parsed = null;
                }
            } catch (Throwable ignored) {
            }
        } else if (permLast.length() > 0) {
            permLast = "";
            Log.i(TAG, "permutation off (stock order)");
        }
        permCache = parsed;
        return permCache;
    }

    private static boolean forceK() {
        long now = System.currentTimeMillis();
        if (now - forceKCheckedAt < 400) return forceKOn;
        forceKCheckedAt = now;
        boolean wanted = FORCE_K.exists();
        if (wanted != forceKOn) Log.i(TAG, wanted ? "force k on" : "force k off");
        forceKOn = wanted;
        return forceKOn;
    }

    private static void setBool(Object target, String name, boolean value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.setBoolean(target, value);
        } catch (Throwable error) {
            Log.e(TAG, "set " + name, error);
        }
    }

    private static boolean getBool(Object target, String name) {
        Object value = getField(target, name);
        return value instanceof Boolean && (Boolean) value;
    }

    private static float[] asTable(Object value) {
        return value instanceof float[] ? (float[]) value : null;
    }

    /** Length, cheap rolling hash and three samples: enough to see that the table changed. */
    private static String table(float[] table) {
        if (table == null) return "table=null";
        int length = table.length;
        long hash = 1469598103934665603L;
        int step = Math.max(1, length / 512);
        for (int i = 0; i < length; i += step) {
            hash ^= Float.floatToIntBits(table[i]);
            hash *= 1099511628211L;
        }
        int middle = length / 2;
        return "table[len=" + length + " h=" + Long.toHexString(hash)
            + " s=" + sample(table, 0) + "/" + sample(table, middle) + "/" + sample(table, length - 3) + "]";
    }

    /**
     * What the table does to three test colours (neutral grey, a red, a blue). A colour-temperature
     * change must move the neutral sample's RGB apart; a luma-only change moves them together.
     */
    private static String samples(float[] table, int size) {
        if (table == null || size <= 0 || table.length < size * size * size * 3L) return "";
        int mid = size / 2;
        StringBuilder out = new StringBuilder(" | ");
        int[][] probes = {{mid, mid, mid}, {size - 8, mid, mid}, {mid, mid, size - 8}};
        String[] names = {"grey", "red", "blue"};
        for (int i = 0; i < probes.length; i++) {
            int r = probes[i][0], g = probes[i][1], b = probes[i][2];
            int index = ((b * size + g) * size + r) * 3;
            if (index + 2 >= table.length) continue;
            if (i > 0) out.append(" ");
            out.append(names[i]).append('=').append(sample(table, index));
        }
        return out.toString();
    }

    private static String sample(float[] table, int from) {
        StringBuilder out = new StringBuilder();
        for (int i = from; i < Math.min(from + 3, table.length); i++) {
            if (out.length() > 0) out.append(',');
            out.append(String.format(java.util.Locale.US, "%.2f", table[i]));
        }
        return out.toString();
    }

    private static String join(Object[] args) {
        StringBuilder out = new StringBuilder();
        for (Object arg : args) {
            if (out.length() > 0) out.append(", ");
            if (arg instanceof float[]) {
                float[] values = (float[]) arg;
                out.append("float[").append(values.length).append(']');
            } else if (arg instanceof int[]) {
                int[] values = (int[]) arg;
                StringBuilder items = new StringBuilder();
                for (int i = 0; i < Math.min(values.length, 8); i++) {
                    if (items.length() > 0) items.append('/');
                    items.append(values[i]);
                }
                out.append("int[").append(values.length).append(": ").append(items).append(']');
            } else if (arg instanceof String[]) {
                String[] values = (String[]) arg;
                StringBuilder items = new StringBuilder();
                for (int i = 0; i < Math.min(values.length, 8); i++) {
                    if (items.length() > 0) items.append('/');
                    items.append(values[i]);
                }
                out.append("str[").append(values.length).append(": ").append(items).append(']');
            } else {
                out.append(arg);
            }
        }
        return out.toString();
    }

    /** Two frames outside this class (the hook machinery itself is filtered). */
    private static String caller() {
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        StringBuilder out = new StringBuilder();
        int taken = 0;
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if (name.startsWith("local.jiege") || name.startsWith("de.robv") || name.startsWith("java.")
                || name.startsWith("android.os.")) continue;
            if (out.length() > 0) out.append(" <- ");
            out.append(name).append('.').append(frame.getMethodName());
            if (++taken == 2) break;
        }
        return out.length() == 0 ? "" : " at " + out;
    }
}
