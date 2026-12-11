package local.jiege.hook.pop;

import android.os.SystemClock;

import java.io.File;
import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Feeds the POP adjust values to the native pass that draws them on the viewfinder (round 66).
 *
 * <p>Rounds 60-65 established that the vendor chain cannot do this on lafa: the app-side combined
 * table only carries luminance, the engine's BasicTone keeps its colour axes at zero, and Muse's
 * native NOPs crash this build. So {@code cpp/pop_adjust.cpp} draws 光感 / 色温 / 色调 / 自然饱和度
 * itself on the Meishe preview texture - the same frame the viewfinder shows and the live-photo
 * encoder samples.
 *
 * <p>This class only moves numbers: after {@code BaseMode.y6/N4/Y3/i4} (the four setters the panel
 * calls) and on mode entry it reads {@code Lut3dDataManager}'s four fields and pushes them plus an
 * "is POP" flag to native. Nothing is written to the camera's own state, so the vendor behaviour is
 * unchanged when the native pass is switched off.
 *
 * <p>Marker {@code files/jiege/pop_adjust_gl_off} disables the drawing (A/B and rollback).
 * Log tag {@code PopAdjustNative}.
 */
public final class PopAdjustNative {
    private static final String TAG = "PopAdjustNative";
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_gl_off");
    private static final long CHECK_MS = 500;

    private static ClassLoader appLoader;
    private static Class<?> lutClass;
    private static long checkedAt;
    private static boolean switchedOff;
    private static String last;
    private static volatile boolean active;
    private static volatile int gSat, gLight, gTone, gTemp;

    /** Round 69: the panel's own value source (per-filter DataKeys) and its refresh trigger. */
    private static Class<?> helperClass;
    private static Object keySat, keyLight, keyTone, keyTemp;
    private static String keySuffix = "retro_0";
    private static long lastSyncAt;

    private PopAdjustNative() {}

    public static void installCamera(ClassLoader classLoader) {
        appLoader = classLoader;
        Log.guard(TAG, "values bridge", () -> {
            lutClass = XposedHelpers.findClass(
                "com.oplus.camera.common.utils.Lut3dDataManager", classLoader);
            Class<?> mode = XposedHelpers.findClass("com.oplus.camera.module.BaseMode", classLoader);
            for (String name : new String[] {"y6", "N4", "Y3", "i4"}) {
                XposedBridge.hookAllMethods(mode, name, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        push("setter");
                    }
                });
            }
            // The renderer publishes the mode name through Lut3dDataManager.f(type, camera, mode).
            // The manager's "P" field can read null between entries, which used to switch the pass
            // off while the panel kept working (measured 11-09: mode=null active=false right after a
            // filter/capsule change), so the POP flag comes from here instead.
            XposedBridge.hookAllMethods(lutClass, "f", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length < 3 || !(param.args[2] instanceof String)) return;
                    boolean pop = "retroCamera".equals(param.args[2]);
                    if (pop != active) {
                        active = pop;
                        Log.i(TAG, "POP render mode " + (pop ? "on" : "off") + " (" + param.args[2] + ")");
                    }
                    push("f");
                }
            });
            // A filter switch or a mode entry rebuilds the renderer; re-push so the pass keeps the
            // values the panel restored.
            Class<?> renderer = XposedHelpers.findClass("co.l", classLoader);
            XposedBridge.hookAllMethods(renderer, "A0", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    push("mode");
                }
            });
            installValueSync(classLoader);
        });
        Log.i(TAG, "installed");
    }

    /**
     * The panel's 重置 button writes the per-filter DataKeys back to 0 and refreshes the menu, but it
     * never calls the four setters (measured 11-09: 色温 100 -> 重置 -> UI 0 while the picture stayed
     * warm and no PopAdjustNative line was logged at all). The menu's own refresh ({@code nf.o2.K})
     * and a 500 ms poll of the same DataKeys the menu reads keep the native pass in step with the UI,
     * whichever path changed the value.
     *
     * <p>Everything here runs on a helper thread a few seconds after the app started: loading the
     * camera's key registry ({@code q9.f}) during handleLoadPackage blocks its main thread in
     * DataMigrateHelper and ANRs the camera (measured 15:03, stack in /data/anr). By the time the
     * POP panel exists those classes are already initialised by the app itself, so the lookups are
     * safe here.
     */
    private static void installValueSync(ClassLoader classLoader) {
        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(3000);
                helperClass = XposedHelpers.findClass("com.coui.appcompat.searchview.e", classLoader);
                Class<?> panel = XposedHelpers.findClass("nf.o2", classLoader);
                XposedBridge.hookAllMethods(panel, "K", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (param.args.length > 0 && param.args[0] instanceof Integer) {
                            int index = (Integer) param.args[0];
                            String suffix = index == 0 ? "retro_0" : String.valueOf(index);
                            if (!suffix.equals(keySuffix)) Log.i(TAG, "menu filter index=" + index + " suffix=" + suffix);
                            keySuffix = suffix;
                        }
                        capturePanel(param.thisObject);
                        syncFromKeys("menu refresh");
                    }
                });
                // POP 基础 is NOT supported (measured 11-10): painting the texture gl.o.p0 samples
                // solid magenta changed nothing on screen, so the 基础 viewfinder is the camera
                // HAL's direct preview stream, not the app's GL output. The p0 hook was removed;
                // see artifacts/pop/adjust4/README.md §14 for the evidence.
                // The preview adapter draws every filtered frame; a reset may not touch the menu.
                Class<?> adapter = XposedHelpers.findClass(
                    "com.oplus.camera.filter.ipuadapter.FilterIpuAdapter", classLoader);
                XposedBridge.hookAllMethods(adapter, "drawFrame", new XC_MethodHook() {
                    private String lastFilter;
                    private int changes;

                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        // Diagnostics: does the filter adapter run at all when no filter is chosen
                        // (the POP 基础 look never reaches MsRenderHDRTexture)? Args from the
                        // signature: 0 width, 1 height, 2 inTexture, 3 outTexture, 6 filter name.
                        if (param.args.length > 6) {
                            String filter = String.valueOf(param.args[6]);
                            if (!filter.equals(lastFilter) && changes < 20) {
                                changes++;
                                lastFilter = filter;
                                Log.i(TAG, "drawFrame filter=" + filter + " " + param.args[0] + "x"
                                    + param.args[1] + " in=" + param.args[2] + " out=" + param.args[3]);
                            }
                        }
                        pollValues();
                    }

                    /**
                     * Round 71 continuation: POP 基础 now reaches this adapter through the neutral
                     * table (PopBaseFilter), and its output texture is what the viewfinder shows.
                     * The native pass was written to be called here (see nativeApplyTexture), so
                     * draw the four sliders on that texture whenever 基础 is the active look.
                     * Real filters keep using the Meishe hook; PopBaseFilter.isInjected() is only
                     * true for the injected 基础 case, which avoids a double application.
                     */
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!PopBaseFilter.isInjected() || param.args.length < 4) return;
                        Object width = param.args[0];
                        Object height = param.args[1];
                        Object out = param.args[3];
                        if (!(width instanceof Integer) || !(height instanceof Integer)
                            || !(out instanceof Integer)) return;
                        int texture = (Integer) out;
                        int w = (Integer) width;
                        int h = (Integer) height;
                        if (texture <= 0 || w <= 0 || h <= 0) return;
                        try {
                            nativeApplyTexture(texture, w, h);
                        } catch (Throwable ignored) {
                            // GL context not ready on this frame
                        }
                    }
                });
                Log.i(TAG, "value sync installed");
            } catch (Throwable error) {
                Log.i(TAG, "value sync unavailable: " + error);
            }
        }, "jiege-pop-values");
        thread.setDaemon(true);
        thread.start();
    }

    /** Remembers the four DataKey objects from the menu items (matched by the key's name). */
    private static void capturePanel(Object panel) {
        Object list = field(panel, "p");
        if (!(list instanceof java.util.List)) return;
        for (Object item : (java.util.List<?>) list) {
            Object key = field(item, "g");
            if (key == null) continue;
            String name = String.valueOf(field(key, "f"));
            if (name.contains("color_temperature")) keyTemp = key;
            else if (name.contains("color_tone")) keyTone = key;
            else if (name.contains("light_sense")) keyLight = key;
            else if (name.contains("saturation")) keySat = key;
        }
    }

    /** Reads the four DataKeys the panel itself reads and pushes them when they moved. */
    private static synchronized void syncFromKeys(String why) {
        if (helperClass == null || keySat == null) return;
        int sat = keyInt(keySat), light = keyInt(keyLight), tone = keyInt(keyTone), temp = keyInt(keyTemp);
        if (sat == Integer.MIN_VALUE || light == Integer.MIN_VALUE || tone == Integer.MIN_VALUE
                || temp == Integer.MIN_VALUE) return;
        if (sat == gSat && light == gLight && tone == gTone && temp == gTemp) return;
        nativeSetValues(sat, light, tone, temp, active);
        gSat = sat; gLight = light; gTone = tone; gTemp = temp;
        String what = "sat/light/tone/temp=" + sat + "/" + light + "/" + tone + "/" + temp
            + " mode=panel active=" + active;
        if (!what.equals(last)) {
            last = what;
            Log.i(TAG, what + " (" + why + ")");
        }
    }

    private static int keyInt(Object key) {
        try {
            Object value = XposedHelpers.callStaticMethod(helperClass, "d", key, keySuffix, Integer.class, 0);
            return value instanceof Integer ? (Integer) value : Integer.MIN_VALUE;
        } catch (Throwable error) {
            return Integer.MIN_VALUE;
        }
    }

    /** True while the POP render mode is on; used by the round-70 基础 GL probe. */
    static boolean isPopActive() {
        return active;
    }

    /** Runs on the preview thread; cheap, throttled. */
    private static void pollValues() {
        if (!active) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastSyncAt < 200) return;
        lastSyncAt = now;
        syncFromKeys("poll");
    }

    /** Runs on the Meishe GL thread; cheap when nothing is set. */
    private static void apply(int texture, int width, int height) {
        if (!active || switchedOff) return;
        if (gSat == 0 && gLight == 0 && gTone == 0 && gTemp == 0) return;
        nativeApplyTexture(texture, width, height);
    }

    /**
     * The setter hooks only refresh the marker state and nudge a value sync. They used to push the
     * four {@code Lut3dDataManager} fields directly, but those are a single cache while the panel
     * stores the values per filter: in every filter except 流光 the cache was stale/zero and fought
     * the per-filter DataKeys (measured 15:57: one line pushed 0, the next pushed 67, 20 times a
     * second). The DataKeys are the only source of truth now.
     */
    private static synchronized void push(String why) {
        long now = SystemClock.uptimeMillis();
        if (now - checkedAt < 50 && !"mode".equals(why)) return;   // the setters arrive in bursts
        checkedAt = now;
        boolean off = OFF.exists();
        if (off != switchedOff) {
            switchedOff = off;
            Log.i(TAG, off ? "drawing off (marker)" : "drawing on");
        }
        nativeSetPreviewOn(!off);
        syncFromKeys(why);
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

    private static native void nativeSetValues(int sat, int light, int tone, int temp, boolean active);

    private static native void nativeApplyTexture(int texture, int width, int height);

    /** Round 71 continuation: apply the four sliders to a texture from Java (POP 基础 path). */
    public static void applyToTexture(int texture, int width, int height) {
        if (texture <= 0 || width <= 0 || height <= 0) return;
        try {
            nativeApplyTexture(texture, width, height);
        } catch (Throwable ignored) {
            // no GL context on this thread
        }
    }

    /** POP 基础: the final preview texture the camera's own composite (gl.o.p0) samples. */
    private static native void nativeApplyBaseTexture(int texture, int width, int height, int internalFormat);

    private static native void nativeSetPreviewOn(boolean on);
}
