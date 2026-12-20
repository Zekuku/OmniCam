package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * POP M5 item 3, second half of option B (off unless 「POP 高像素」 is on).
 *
 * <p>Measured 2026-12-19: a non-4:3 POP still keeps picking APS's own upscale plan (featureType 77)
 * even when this module stops asking for the upscale and forces the stock output size, and that
 * plan crops the field to 0.75 of what the preview shows. The binned plan (featureType 63) keeps
 * the preview's field. Which plan APS may choose is decided when the session is built, from the
 * camera's 「超清优先」 ({@code pref_capture_resolution_list}, "high" = the 50MP session).
 *
 * <p>So for a non-4:3 POP ratio this hook answers that preference with "standard" (the binned
 * session) and leaves 4:3 alone, so 4:3 keeps the 25MP path. It only rewrites the answered value,
 * never the stored setting, and the stored value is restored the moment the ratio goes back to 4:3.
 */
final class PopHighResGate {
    private static final String TAG = "PopHighResGate";
    private static final String RESOLUTION_PREF = "pref_capture_resolution_list";
    private static final String RATIO_PREF = "pref_camera_photo_ratio_key";
    private static final String STANDARD = "standard";
    private static final String HIGH = "high";
    private static final String RETRO = "retroCamera";
    private static final File MODE =
        new File("/data/user/0/com.oplus.camera/files/jiege/live_mode");
    /** Guards the ratio read so our own lookup is answered by the camera, not by this hook. */
    private static final ThreadLocal<Boolean> READING = new ThreadLocal<>();
    private static volatile boolean loggedFailure;

    private PopHighResGate() {}

    static void install(ClassLoader classLoader) {
        if (!Settings.get(ModuleSettings.POP_HIGH_PIXEL)) {
            Log.i(TAG, "off (POP high pixel not set)");
            return;
        }
        Log.guard(TAG, "resolution gate", () -> {
            Symbols symbols = Symbols.get();
            if (!symbols.has("PopRatio.readForMode", "DataKeys.prefs")) {
                Log.i(TAG, "off (POP ratio preferences unavailable)");
                return;
            }
            Class<?> manager = XposedHelpers.findClass("com.oplus.camera.data.DataManager", classLoader);
            Class<?> keyType = null;
            for (Method method : manager.getDeclaredMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length != 2 || parameters[1] != Object.class) continue;
                if (!keyType(parameters[0])) continue;
                if (keyType == null) keyType = parameters[0];
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        answer(param, symbols);
                    }
                });
            }
            if (keyType == null) throw new IllegalStateException("DataManager getOr(DataKey, Object) not found");
            Log.i(TAG, "installed");
        });
    }

    /** The parameter type is the camera's DataKey class (name-based: the class is obfuscated). */
    private static boolean keyType(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            String name = current.getName();
            if (name.startsWith("com.oplus.camera.data") && name.contains("$")) return true;
        }
        return type.getName().startsWith("com.oplus.camera.data");
    }

    private static void answer(XC_MethodHook.MethodHookParam param, Symbols symbols) {
        try {
            if (READING.get() != null) return;
            if (!HIGH.equals(param.getResult()) || !isResolutionKey(param.args[0]) || !retroMode()) return;
            String ratio = ratio(symbols);
            if (!"square".equals(ratio) && !"16_9".equals(ratio)) return;
            param.setResult(STANDARD);
        } catch (Throwable error) {
            if (!loggedFailure) {
                loggedFailure = true;
                Log.e(TAG, "read POP capture preferences", error);
            }
        }
    }

    /** The preference name a DataKey carries (a String field, same rule as Reflection.findDataKey). */
    private static boolean isResolutionKey(Object key) {
        if (key == null) return false;
        for (Class<?> type = key.getClass(); type != null; type = type.getSuperclass()) {
            for (java.lang.reflect.Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType() != String.class) continue;
                try {
                    field.setAccessible(true);
                    if (RESOLUTION_PREF.equals(field.get(key))) return true;
                } catch (Throwable ignored) {
                    // try the next field
                }
            }
        }
        return false;
    }

    /** The ratio selected in the camera UI, read straight from the camera's store. */
    private static String ratio(Symbols symbols) throws Throwable {
        READING.set(Boolean.TRUE);
        try {
            // Defer settings reads until the camera has completed its own preference lookup.
            Object ratioKey = symbols.call("DataKeys.prefs", null, String.class, RATIO_PREF);
            Object value = symbols.call("PopRatio.readForMode", null, ratioKey, RETRO, STANDARD);
            return value instanceof String ? (String) value : null;
        } finally {
            READING.remove();
        }
    }

    /** True while the camera runs the retro (POP) mode; the camera publishes it to this file. */
    private static boolean retroMode() {
        try (FileInputStream in = new FileInputStream(MODE)) {
            byte[] buf = new byte[16];
            int read = in.read(buf);
            if (read <= 0) return false;
            return new String(buf, 0, read, StandardCharsets.UTF_8).trim().startsWith(RETRO);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
