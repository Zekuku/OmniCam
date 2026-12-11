package local.jiege.hook.pop;

import android.hardware.camera2.CaptureRequest;

import java.io.File;
import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Puts the four POP adjust values into the capture request, which is how Muse's POP sliders reach
 * the still (round 63).
 *
 * <p>Round 60 measured the chain: the panel calls {@code BaseMode.y6/N4/Y3/i4}, and each of them
 * writes only the *preview* key {@code CameraParameter.KEY_MASTER_MODE_*}. The matching capture
 * keys are written only when {@code getSupportFunction("func_support_video_basic_tone")} answers
 * true - on lafa it answers false, so the request never carried the values and the still never
 * changed.
 *
 * <p>Muse's route ("POP 成片的滑杆", docs/MODULE.md) is the engine's BasicTone node, fed by
 * {@code KEY_MASTER_MODE_*} in the capture request, behind four gates. Two of them are already
 * open on lafa: the capture algorithm list already contains {@code aps_algo_basic_tone}
 * (measured: {@code NaturalMode: decision ... algos=[..., aps_algo_basic_tone, ...]} and the
 * probe's {@code capture_algo_list[2]}), and POP already shoots Ultra HDR so the node is in the
 * pipeline. What is missing is only the values in the request - this hook adds them, without
 * touching the engine or the configs.
 *
 * <p>It writes the same {@code com.oplus.manualTone.*} key the vendor's own code would write
 * ({@code BaseMode}'s store {@code W0.v(key, value, true)}), only for {@code retroCamera}, and does
 * nothing else. Marker {@code files/jiege/pop_adjust_capture_off} turns it off.
 *
 * <p>Risk carried over from Muse's gate 4: the BasicTone precheck returns early when all four
 * values are zero, handing HybridRaw's 10-bit P010 straight to the encoder and corrupting the main
 * image. Muse NOPs that check. Here the values are only sent when at least one is non-zero, so a
 * reset (all zero) leaves the stock path untouched.
 */
public final class PopAdjustCapture {
    private static final String TAG = "PopAdjustCapture";
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_capture_off");

    /** capture keys of {@code eb.s}: index 0 sat, 1 contrast(light), 2 cyanMagenta(tone), 3 coldWarm(temp) */
    private static final String[] KEY_FIELDS = {"d0", "e0", "g0", "f0"};
    /** the matching {@code Lut3dDataManager} fields: v sat, w light, x tone, y temp */
    private static final String[] VALUE_FIELDS = {"v", "w", "x", "y"};

    private static ClassLoader appLoader;
    private static Class<?> lutClass;
    private static Class<?> keyClass;
    private static String last;

    private PopAdjustCapture() {}

    public static void installCamera(ClassLoader classLoader) {
        appLoader = classLoader;
        Log.guard(TAG, "capture keys", () -> {
            lutClass = XposedHelpers.findClass(
                "com.oplus.camera.common.utils.Lut3dDataManager", classLoader);
            keyClass = XposedHelpers.findClass("eb.s", classLoader);
            Class<?> mode = XposedHelpers.findClass("com.oplus.camera.module.BaseMode", classLoader);
            hook(mode, "y6", 0);
            hook(mode, "N4", 1);
            hook(mode, "Y3", 2);
            hook(mode, "i4", 3);
        });
        Log.i(TAG, "installed" + (OFF.exists() ? " (marker off)" : ""));
    }

    private static void hook(Class<?> mode, String name, int index) {
        XposedBridge.hookAllMethods(mode, name, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (OFF.exists()) return;
                if (!(param.args[0] instanceof Integer)) return;
                int value = (Integer) param.args[0];
                try {
                    write(param.thisObject, index, value);
                } catch (Throwable error) {
                    Log.e(TAG, "capture key " + name, error);
                }
            }
        });
    }

    /** Same store call the vendor's setters use once the support flag is true. */
    private static void write(Object mode, int index, int value) throws Exception {
        Object lut = lutSingleton();
        if (lut == null) return;
        if (!"retroCamera".equals(String.valueOf(field(lut, "P")))) return;   // POP only
        // Gate 4 of Muse: all four zero -> leave the stock path alone (its precheck would skip and
        // the HybridRaw P010 would go to the encoder unchanged).
        if (!anyNonZero(lut, value, index)) {
            if (!"idle".equals(last)) {
                last = "idle";
                Log.i(TAG, "all four zero, capture keys left to the vendor");
            }
            return;
        }
        Object store = field(mode, "W0");
        if (store == null) return;
        Field keyField = keyClass.getDeclaredField(KEY_FIELDS[index]);
        keyField.setAccessible(true);
        Object key = keyField.get(null);
        if (key == null) return;
        XposedHelpers.callMethod(store, "v",
            new Class<?>[] {CaptureRequest.Key.class, Object.class, boolean.class},
            new Object[] {key, value, true});
        String simple = "capture " + index + "=" + value;
        if (!simple.equals(last)) {
            last = simple;
            Log.i(TAG, "capture " + ((CaptureRequest.Key<?>) key).getName() + "=" + value
                + " sat/light/tone/temp=" + values(lut, index, value));
        }
    }

    private static boolean anyNonZero(Object lut, int value, int index) {
        for (int i = 0; i < VALUE_FIELDS.length; i++) {
            int v = i == index ? value : intField(lut, VALUE_FIELDS[i]);
            if (v != 0) return true;
        }
        return false;
    }

    private static String values(Object lut, int index, int value) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < VALUE_FIELDS.length; i++) {
            if (i > 0) out.append('/');
            out.append(i == index ? value : intField(lut, VALUE_FIELDS[i]));
        }
        return out.toString();
    }

    private static Object lutSingleton() {
        try {
            Class<?> holder = Class.forName(lutClass.getName() + "$b", false, appLoader);
            Field field = holder.getDeclaredField("a");
            field.setAccessible(true);
            return field.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Walks the class hierarchy: the mode object is a subclass, the fields live on BaseMode. */
    private static Object field(Object target, String name) {
        if (target == null) return null;
        try {
            for (Class<?> type = target.getClass(); type != null && type != Object.class;
                    type = type.getSuperclass()) {
                try {
                    Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field.get(target);
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int intField(Object target, String name) {
        Object value = field(target, name);
        return value instanceof Integer ? (Integer) value : 0;
    }
}
