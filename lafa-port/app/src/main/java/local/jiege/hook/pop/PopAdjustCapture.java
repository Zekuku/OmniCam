package local.jiege.hook.pop;

import android.hardware.camera2.CaptureRequest;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Puts the four POP adjust values into the capture request (M2.1).
 *
 * <p>Round 60 measured the chain: the panel calls {@code BaseMode} setters and each of them writes
 * only the *preview* key {@code CameraParameter.KEY_MASTER_MODE_*}. The matching
 * {@code com.oplus.manualTone.*} capture keys are written only when
 * {@code getSupportFunction("func_support_video_basic_tone")} answers true - on lafa it answers
 * false, so the request never carried the values and the still never changed. This hook writes the
 * same four keys the vendor would, for {@code retroCamera} only, and nothing else.
 *
 * <p>M2.1 rewrite: 7.006.424 dropped {@code eb.s}, the four setter names and the store's
 * {@code v(Key,Object,boolean)} signature, so every landing now comes from {@code Symbols}
 * (structural fingerprints in {@code assets/symbols.json}, replay in
 * {@code artifacts/pop-port/round5-m2x/proposal/m21-replay.py}), never from a hard-coded name:
 *
 * <ul>
 *   <li>keys: the class whose &lt;clinit&gt; builds the four {@code com.oplus.manualTone.*}
 *       {@link CaptureRequest.Key}s; the four objects are picked by {@code key.getName()}, and the
 *       obfuscated field names are not touched;</li>
 *   <li>setters: the unique {@code (int)void} BaseMode members that write the stable preview key
 *       and are called only by the canonical POP listener;</li>
 *   <li>store: the unique {@code (Key,Object,boolean)void} writer, plus the one BaseMode field of
 *       that store's type;</li>
 *   <li>mode: the {@code Lut3d.mode} instance String field ({@code "retroCamera"}); the singleton
 *       is the one static field of the manager's own type in the manager or its inner classes.</li>
 * </ul>
 *
 * <p>Values come from M2.2's live set ({@link PopAdjustLive#snapshot()}) and every event writes all
 * four keys, so a reset followed by one drag cannot leave the other three axes at their old values.
 * {@code null} (the panel has not produced a complete set) writes nothing; all-zero (the panel is
 * neutral) leaves the vendor path alone - Muse gate 4: the BasicTone precheck would otherwise hand
 * HybridRaw's 10-bit P010 to the encoder unchanged.
 *
 * <p>A missing, ambiguous or oddly-shaped symbol means the whole hook stays out: one log line, no
 * partial install. Marker {@code files/jiege/pop_adjust_capture_off} turns it off.
 */
public final class PopAdjustCapture {
    private static final String TAG = "PopAdjustCapture";
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_capture_off");

    /** The capture-key registry and the store writer this stage owns. */
    private static final String KEYS = "POP.adjust.keys";
    private static final String STORE_WRITE = "POP.adjust.storeWrite";
    /** The four BaseMode setters; the index is also the value-slot order below. */
    private static final String[] SETTERS = {
        "POP.adjust.setter.sat",
        "POP.adjust.setter.light",
        "POP.adjust.setter.tone",
        "POP.adjust.setter.temp",
    };
    /** The canonical POP listener, defined once by M2.2; this stage only requires it to resolve. */
    private static final String PANEL = PopAdjustSymbols.PANEL;
    /** The mode instance String field that says whether POP is the active mode. */
    private static final String MODE = "Lut3d.mode";

    /**
     * The vendor's own capture-key names in {@link #SETTERS} order: sat, light (contrast), tone
     * (cyan/magenta), temp (cold/warm). HAL contract strings, not obfuscated field names.
     */
    private static final String[] KEY_NAMES = {
        "com.oplus.manualTone.saturation",
        "com.oplus.manualTone.contrast",
        "com.oplus.manualTone.cyan.magenta",
        "com.oplus.manualTone.cold.warm",
    };

    private static CaptureRequest.Key<?>[] keys;
    private static Method storeWrite;
    private static Field storeField;
    private static Field modeField;
    private static Field lutField;
    private static volatile String last;
    private static final Set<String> ONCE = new HashSet<>();

    private PopAdjustCapture() {}

    /** The loader is not used any more: every landing comes from Symbols, which already has it. */
    public static void installCamera(ClassLoader classLoader) {
        boolean installed = false;
        try {
            installed = install();
        } catch (Throwable error) {
            Log.e(TAG, "capture keys", error);
        }
        if (installed) Log.i(TAG, "installed" + (OFF.exists() ? " (marker off)" : ""));
    }

    /** Every lookup and shape check first, the hooks last: an unusable symbol installs nothing. */
    private static boolean install() throws Exception {
        Symbols symbols;
        try {
            symbols = Symbols.get();
        } catch (Throwable error) {
            Log.i(TAG, "capture keys unavailable: symbols not installed");
            return false;
        }
        List<String> missing = missing(symbols);
        if (!missing.isEmpty()) {
            Log.i(TAG, "capture keys unavailable: missing " + join(missing));
            return false;
        }
        CaptureRequest.Key<?>[] resolved = keysByName(symbols.cls(KEYS));
        if (resolved == null) {
            Log.i(TAG, "capture keys unavailable: key registry is not one-to-one");
            return false;
        }
        Method write = symbols.method(STORE_WRITE);
        Field store = storeField(symbols.method(SETTERS[0]).getDeclaringClass(),
            write.getDeclaringClass());
        if (store == null) {
            Log.i(TAG, "capture keys unavailable: store field is not unique");
            return false;
        }
        Field mode = symbols.field(MODE);
        // 7.006.424: Lut3d.mode is Lut3dDataManager's own String field (ifields; Lut3d.load writes
        // it with iput-object, Lut3d.update reads it with iget-object). A static one would mean the
        // symbol moved to a different shape, so refuse rather than read the wrong thing.
        if (!String.class.equals(mode.getType()) || Modifier.isStatic(mode.getModifiers())) {
            Log.i(TAG, "capture keys unavailable: mode field is not an instance String");
            return false;
        }
        Field lut = lutField(mode.getDeclaringClass());
        if (lut == null) {
            Log.i(TAG, "capture keys unavailable: lut singleton is not unique");
            return false;
        }
        Method[] setters = new Method[SETTERS.length];
        for (int i = 0; i < SETTERS.length; i++) {
            Method setter = symbols.method(SETTERS[i]);
            if (!isSetter(setter)) {
                Log.i(TAG, "capture keys unavailable: setter " + i + " is not (int)void");
                return false;
            }
            setters[i] = setter;
        }
        keys = resolved;
        storeWrite = write;
        storeField = store;
        modeField = mode;
        lutField = lut;
        for (int i = 0; i < setters.length; i++) {
            try {
                hook(setters[i], i);
            } catch (Throwable error) {
                // A hook that failed to attach leaves a half-installed set; there is no undo, so
                // say exactly which axis is missing instead of pretending the group is complete.
                Log.e(TAG, "partial install at setter " + i, error);
                once("partial-" + i, "partial install: setter " + i + " not hooked");
                return false;
            }
        }
        return true;
    }

    /** The ids this stage cannot work without and that did not resolve, in a stable order. */
    private static List<String> missing(Symbols symbols) {
        List<String> ids = new ArrayList<>();
        ids.add(KEYS);
        ids.add(STORE_WRITE);
        for (String setter : SETTERS) ids.add(setter);
        ids.add(PANEL);
        ids.add(MODE);
        List<String> missing = new ArrayList<>();
        for (String id : ids) {
            if (!symbols.has(id)) missing.add(id);
        }
        return missing;
    }

    private static String join(List<String> values) {
        StringBuilder out = new StringBuilder();
        for (String value : values) {
            if (out.length() > 0) out.append(',');
            out.append(value);
        }
        return out.toString();
    }

    /** The four keys in setter order; null unless every HAL name matches exactly one static key. */
    private static CaptureRequest.Key<?>[] keysByName(Class<?> registry) throws Exception {
        List<Field> fields = new ArrayList<>();
        for (Field field : registry.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) continue;
            if (!CaptureRequest.Key.class.isAssignableFrom(field.getType())) continue;
            fields.add(field);
        }
        List<CaptureRequest.Key<?>> found = new ArrayList<>();
        for (String want : KEY_NAMES) {
            CaptureRequest.Key<?> hit = null;
            for (Field field : fields) {
                field.setAccessible(true);
                Object value = field.get(null);
                if (!(value instanceof CaptureRequest.Key)) continue;
                CaptureRequest.Key<?> key = (CaptureRequest.Key<?>) value;
                if (!want.equals(key.getName())) continue;
                if (hit != null) return null;    // the same HAL name twice: ambiguous, do not guess
                hit = key;
            }
            if (hit == null) return null;
            found.add(hit);
        }
        return found.toArray(new CaptureRequest.Key<?>[0]);
    }

    /** The one field in {@code mode}'s hierarchy whose type is the store class; null if not one. */
    private static Field storeField(Class<?> mode, Class<?> store) {
        Field found = null;
        for (Class<?> type = mode; type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType() != store) continue;
                if (found != null) return null;    // two stores: ambiguous
                found = field;
            }
        }
        if (found == null) return null;
        found.setAccessible(true);
        return found;
    }

    /**
     * The single static field, in the manager or one of its inner classes, whose type is the manager
     * itself - the runtime's own way to say "this is the singleton". The holder class and the field
     * name are never spelled out. The instance is read per event (see {@link #mode()}), so installing
     * the hook does not force the manager to initialise on the package-load thread.
     */
    private static Field lutField(Class<?> lutClass) {
        List<Class<?>> holders = new ArrayList<>();
        holders.add(lutClass);
        for (Class<?> inner : lutClass.getDeclaredClasses()) holders.add(inner);
        Field found = null;
        for (Class<?> holder : holders) {
            for (Field field : holder.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType() != lutClass) continue;
                if (found != null) return null;    // two candidates: ambiguous
                found = field;
            }
        }
        if (found == null) return null;
        found.setAccessible(true);
        return found;
    }

    private static boolean isSetter(Method setter) {
        Class<?>[] params = setter.getParameterTypes();
        return params.length == 1 && params[0] == int.class && setter.getReturnType() == void.class;
    }

    private static void hook(Method setter, int index) {
        XposedBridge.hookMethod(setter, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (OFF.exists()) return;
                if (param.args.length != 1 || !(param.args[0] instanceof Integer)) return;
                try {
                    write(param.thisObject, captureValues(PopAdjustLive.snapshot(), index,
                        (Integer) param.args[0]));
                } catch (Throwable error) {
                    Log.e(TAG, "capture key " + index, error);
                }
            }
        });
    }

    /** The live set with the dragged axis replaced; null when the panel produced no complete set. */
    static int[] captureValues(int[] live, int index, int value) {
        if (live == null || live.length != 4) return null;
        int[] values = live.clone();
        values[index] = value;
        return values;
    }

    /** Muse gate 4: all four zero means the vendor path must stay untouched. */
    static boolean shouldWrite(int[] values) {
        if (values == null) return false;
        for (int value : values) {
            if (value != 0) return true;
        }
        return false;
    }

    /** One setter ran: write all four keys, never only the dragged axis. */
    private static void write(Object target, int[] values) throws Exception {
        if (values == null) return;                      // no complete live set: never guess
        String mode = mode();
        if (!"retroCamera".equals(mode)) {               // POP only
            if (mode == null) once("mode", "mode unavailable, capture keys left alone");
            return;
        }
        if (!shouldWrite(values)) {
            if (!"idle".equals(last)) {
                last = "idle";
                Log.i(TAG, "all four zero, capture keys left to the vendor");
            }
            return;
        }
        Object store = storeField.get(target);
        if (store == null) {
            once("store", "store instance unavailable, capture keys left alone");
            return;
        }
        writeAll(store, values);
        String line = "capture sat/light/tone/temp="
            + values[0] + "/" + values[1] + "/" + values[2] + "/" + values[3];
        if (!line.equals(last)) {
            last = line;
            Log.i(TAG, line);
        }
    }

    /** All four keys, one store call each; a failure names the slot instead of hiding the gap. */
    private static void writeAll(Object store, int[] values) {
        for (int i = 0; i < keys.length; i++) {
            try {
                storeWrite.invoke(store, keys[i], Integer.valueOf(values[i]), Boolean.TRUE);
            } catch (Throwable error) {
                Log.e(TAG, "capture key " + i + " write failed", error);
                once("write-" + i, "group write incomplete at index " + i);
            }
        }
    }

    /** {@code Lut3d.mode} of the singleton, read per event; null when either lookup failed. */
    private static String mode() {
        try {
            if (lutField == null || modeField == null) return null;
            Object manager = lutField.get(null);
            if (manager == null) return null;
            Object value = modeField.get(manager);
            return value instanceof String ? (String) value : String.valueOf(value);
        } catch (Throwable error) {
            Log.e(TAG, "mode lookup failed", error);
            once("mode-error", "mode lookup failed, capture keys left alone");
            return null;
        }
    }

    /** One log line per key, the first time it happens; the value-change log stays in {@link #last}. */
    private static void once(String key, String message) {
        synchronized (ONCE) {
            if (!ONCE.add(key)) return;
        }
        Log.i(TAG, message);
    }
}
