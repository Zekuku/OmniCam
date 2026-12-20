package local.jiege.hook.pop;

import android.os.SystemClock;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Feeds the POP adjust values to the native pass that draws them on the viewfinder (round 66).
 *
 * <p>On lafa's stock SC tables the app-side combined table only carried luminance, so
 * {@code cpp/pop_adjust.cpp} used to draw 光感 / 色温 / 色调 / 自然饱和度 itself on the Meishe
 * preview texture. That GL pass remains only as the fallback when the module has not staged the
 * Reno SC32 tables. With those tables staged, the vendor CombineLut preview LUT consumes the same
 * four values and the GL pass is turned off, otherwise light/saturation apply twice (1347 A/B).
 *
 * <p>Round 69 read the values back through {@code com.coui.appcompat.searchview.e.d(key, suffix,
 * Class, default)} and hooked the menu class {@code nf.o2}. 7.006.424 dropped both: that coui class
 * is now a hint-animation runnable and there is no 4-argument DataManager read left. M2.2 therefore
 * takes the numbers from the panel itself - the refresh method writes every entry's current value
 * into the entry before it returns, and a drag calls the listener with the number - and locates the
 * three of them by structural fingerprint only (see {@link PopAdjustSymbols}).
 *
 * <p>Values go two places: {@code nativeSetValues} (unchanged JNI) and {@code PopAdjustLive}, which
 * hands the same set to the capture stage (M2.1). Nothing is written to the camera's own state, so
 * the vendor behaviour is unchanged when the native pass is switched off.
 *
 * <p>Missing or ambiguous symbols mean "not installed" rather than "installed with a guess"; the
 * reason is one stable line in the log.
 *
 * <p>Marker {@code files/jiege/pop_adjust_gl_off} disables the drawing (A/B and rollback).
 * Log tag {@code PopAdjustNative}.
 */
public final class PopAdjustNative {
    private static final String TAG = "PopAdjustNative";
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_gl_off");
    private static final File RENO_SC_TABLE =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_sc32_reno/SC32Lut0");
    private static final long CHECK_MS = 500;
    /** A drag outranks the entry list for this long (see pollValues). */
    private static final long CALLBACK_HOLD_MS = 1000;

    /** The four sliders, in nativeSetValues order; the same names go into the log. */
    private static final String[] NAMES =
        {"saturation", "light_sense", "color_tone", "color_temperature"};
    /** Every effect DataKey name carries this; the tail names the slider. */
    private static final String EFFECT = "retro_mode_effect_";

    private static ClassLoader appLoader;
    private static Class<?> lutClass;
    private static long checkedAt;
    private static boolean switchedOff;
    private static volatile boolean active;
    private static volatile int gSat, gLight, gTone, gTemp;

    /** M2.2: the panel's own value source (symbols by fingerprint, never by obfuscated name). */
    private static Symbols symbols;
    private static Method menuMethod;
    private static Method panelMethod;
    private static Field itemsField;
    private static Object panel;
    private static Class<?> itemClass;
    private static Field itemKey;
    private static Field itemValue;
    private static Class<?> keyClass;
    private static Field[] keyNames;
    private static Class<?> keyType;
    private static final int[] SLOT = new int[4];
    private static final boolean[] SEEN = new boolean[4];
    private static final Map<String, String> DIAGS = new HashMap<>();
    private static boolean panelSeen;
    private static boolean panelBroken;
    private static boolean pollStarted;
    private static boolean bridgeInstalled;
    private static boolean pushed;
    private static boolean lastZero;
    private static String incomplete;
    private static String lastPush;
    private static long lastSyncAt;
    private static volatile long lastCallbackAt;

    private PopAdjustNative() {}

    public static void installCamera(ClassLoader classLoader) {
        appLoader = classLoader;
        Log.guard(TAG, "values bridge", () -> {
            // Fail-closed gate, before the first hook or class lookup: a symbol that did not
            // resolve on this app build leaves the whole values bridge out instead of a partial one.
            Symbols resolved;
            try {
                resolved = Symbols.get();
            } catch (Throwable error) {
                Log.i(TAG, "M2.2 disabled: symbols-not-installed");
                return;
            }
            List<String> missing = PopAdjustSymbols.missing(present(resolved));
            if (!missing.isEmpty()) {
                Log.i(TAG, "M2.2 disabled: " + PopAdjustSymbols.reason(missing));
                return;
            }
            symbols = resolved;
            bridgeInstalled = true;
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
            // A filter switch or a mode entry rebuilds the renderer, so the pass used to re-push
            // from the renderer's own entry point. M2.4 removed that hook: on 7.006.424 the class
            // the literal named is a synthetic lambda (Object/long/int fields and get() only), so
            // the hook installed onto nothing while the log still printed "installed" - a false
            // landing. The real renderer is com.oplus.camera.common.gl.q and its mode-entry entry
            // point is still unresolved (PopGlAnchors), so the per-frame value poll (200 ms floor)
            // and the four BaseMode setters carry the values until M4.2 settles it.
            installValueSync(classLoader);
        });
        Log.i(TAG, bridgeInstalled ? "installed" : "installed, values bridge skipped");
    }

    /** The ids that resolved on this build; the gate above turns them into a go/no-go. */
    private static Set<String> present(Symbols resolved) {
        Set<String> present = new java.util.HashSet<>();
        for (String id : PopAdjustSymbols.IDS) {
            if (resolved.has(id)) present.add(id);
        }
        return present;
    }

    /**
     * Wires the panel. Round 69 needed a helper thread because loading the camera's key registry
     * ({@code q9.f}) during handleLoadPackage blocks its main thread in DataMigrateHelper and ANRs
     * the camera (measured 15:03, stack in /data/anr); by the time the POP panel exists those
     * classes are already initialised by the app itself, so the lookups are safe here.
     */
    private static void installValueSync(ClassLoader classLoader) {
        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(3000);
                itemsField = symbols.field(PopAdjustSymbols.ITEMS);
                menuMethod = symbols.method(PopAdjustSymbols.MENU);
                panelMethod = symbols.method(PopAdjustSymbols.PANEL);
                Class<?>[] parameters = panelMethod.getParameterTypes();
                if (parameters.length != 2 || parameters[0] != int.class || parameters[1] == null) {
                    Log.i(TAG, "M2.2 disabled: panel-signature-unexpected");
                    return;
                }
                keyType = parameters[1];
                XposedBridge.hookMethod(menuMethod, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        panel = param.thisObject;
                        readPanel("menu");
                    }
                });
                XposedBridge.hookMethod(panelMethod, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        onCallback(param.args);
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
                        // Diagnostics: the adapter's filter-switch line. Args from the signature:
                        // 0 width, 1 height, 2 inTexture, 3 outTexture, 6 filter name.
                        // M4.2: POP 基础 reaches this adapter too now (neutral table injection,
                        // PopBaseFilter), and with it the Meishe preview hook in soft_light.cpp.
                        // That hook is the single writer of the four sliders for both 基础 and a
                        // real look. Do NOT call nativeApplyTexture here as well: measured 2x
                        // calls (hdr hook #2700 / called #5400) when both ran for one frame.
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
                });
                Log.i(TAG, "value sync installed");
            } catch (Throwable error) {
                Log.i(TAG, "value sync unavailable: " + error);
            }
        }, "jiege-pop-values");
        thread.setDaemon(true);
        thread.start();
    }

    // --- the panel's own values ---------------------------------------------------------------

    /**
     * One round over the panel's entry list. The menu refresh has just written every entry's
     * current value, so this reads the same numbers the UI shows and never calls DataManager.
     */
    private static synchronized int readPanel(String src) {
        if (panelBroken) return -1;
        int found = absorbPanel(src);
        if (found < 0 || found == 0) return found;
        if (found < 4) {
            incomplete(src, found);
            return found;
        }
        publishToNative(src);
        return found;
    }

    /**
     * Copies the four sliders out of the entry list into {@link #SLOT}; returns how many of the four
     * this round read (-1 means "skip this round", 0 means "the list was there but no slider entry").
     * The count is per round on purpose: a round that reads all four publishes, so a filter switch or
     * the 500 ms poll keeps the pass in step instead of only the first round after the panel appears.
     */
    private static int absorbPanel(String src) {
        Object host = panel;
        if (host == null || itemsField == null) return 0;
        Object list;
        try {
            list = itemsField.get(host);
        } catch (Throwable error) {
            disable("panel-items-unexpected");
            return -1;
        }
        if (!(list instanceof List)) {
            disable("panel-items-unexpected");
            return -1;
        }
        int found = 0;
        boolean[] seenNow = new boolean[4];
        for (Object item : (List<?>) list) {
            if (item == null) continue;
            if (!itemFields(item)) {
                disable("panel-items-unexpected");
                return -1;
            }
            Object key;
            Object value;
            try {
                key = itemKey.get(item);
                value = itemValue.get(item);
            } catch (Throwable error) {
                disable("panel-items-unexpected");
                return -1;
            }
            // The reset card of the panel carries no DataKey; it is not one of the four sliders.
            if (key == null || !(value instanceof Integer)) continue;
            String name = effectName(key);
            if (name == null) continue;
            if (name.isEmpty()) {                          // two different effect names: ambiguous
                once("key-ambiguous", "panel key ambiguous, round skipped");
                return -1;
            }
            int slot = slot(name);
            if (slot < 0) continue;                        // e.g. ..._soft is not a slider
            if (!seenNow[slot]) {
                seenNow[slot] = true;
                found++;
            }
            setSlot(slot, (Integer) value, src);
        }
        if (!panelSeen) {
            panelSeen = true;
            Log.i(TAG, "panel ready: host=" + host.getClass().getName()
                + " items=" + ((List<?>) list).size()
                + " menu=" + menuMethod.getName() + " listener=" + PopAdjustSymbols.PANEL);
            startPolling();
        }
        return found;
    }

    /** Caches the entry's two fields: the one DataKey and the one non-static, non-final int. */
    private static boolean itemFields(Object item) {
        Class<?> type = item.getClass();
        if (type == itemClass) return itemKey != null;
        Field key = null;
        Field value = null;
        for (Class<?> owner = type; owner != null && owner != Object.class;
                owner = owner.getSuperclass()) {
            for (Field candidate : owner.getDeclaredFields()) {
                int flags = candidate.getModifiers();
                if (Modifier.isStatic(flags)) continue;
                if (candidate.getType() == keyType) {
                    if (key != null) return false;
                    key = candidate;
                } else if (candidate.getType() == int.class && !Modifier.isFinal(flags)) {
                    if (value != null) return false;
                    value = candidate;
                }
            }
        }
        if (key == null || value == null) return false;
        key.setAccessible(true);
        value.setAccessible(true);
        itemClass = type;
        itemKey = key;
        itemValue = value;
        return true;
    }

    /**
     * The DataKey's effect name: "saturation" and friends. Null when this key is not an effect key
     * at all, "" when two different String fields disagree, so the caller can tell "not ours" from
     * "ambiguous". No obfuscated field name is assumed: every String field is looked at.
     */
    private static String effectName(Object key) {
        Class<?> type = key.getClass();
        if (type != keyClass) {
            List<Field> names = new ArrayList<>();
            for (Class<?> owner = type; owner != null && owner != Object.class;
                    owner = owner.getSuperclass()) {
                for (Field candidate : owner.getDeclaredFields()) {
                    if (Modifier.isStatic(candidate.getModifiers())) continue;
                    if (candidate.getType() != String.class) continue;
                    candidate.setAccessible(true);
                    names.add(candidate);
                }
            }
            keyNames = names.toArray(new Field[0]);
            keyClass = type;
        }
        if (keyNames == null) return null;
        if (keyNames.length == 0) return "";          // no String field: not a readable key
        String name = null;
        for (Field field : keyNames) {
            Object raw;
            try {
                raw = field.get(key);
            } catch (Throwable error) {
                return "";
            }
            if (!(raw instanceof String)) continue;
            String text = (String) raw;
            int at = text.indexOf(EFFECT);
            if (at < 0) continue;
            String tail = text.substring(at + EFFECT.length());
            if (name != null && !name.equals(tail)) return "";
            name = tail;
        }
        return name;
    }

    private static int slot(String name) {
        for (int i = 0; i < NAMES.length; i++) {
            if (NAMES[i].equals(name)) return i;
        }
        return -1;
    }

    /** One line per change, so the log proves "which key, which value, where it came from". */
    private static void setSlot(int slot, int value, String src) {
        boolean changed = !SEEN[slot] || SLOT[slot] != value;
        SLOT[slot] = value;
        SEEN[slot] = true;
        if (changed) Log.i(TAG, "panel k=" + NAMES[slot] + " v=" + value + " src=" + src);
    }

    /** A drag: the listener already carries the new number and the key it belongs to. */
    private static synchronized void onCallback(Object[] args) {
        if (panelBroken || args == null || args.length < 2) return;
        if (!(args[0] instanceof Integer) || args[1] == null) return;
        String name = effectName(args[1]);
        if (name == null) return;                          // not an effect key
        if (name.isEmpty()) return;                        // ambiguous
        int slot = slot(name);
        if (slot < 0) {
            // The same listener also serves 柔光 (_soft) and the master panel; only log it once.
            once("not-slider", "panel k=" + name + " v=" + args[0] + " src=cb (not a slider)");
            return;
        }
        setSlot(slot, (Integer) args[0], "cb");
        lastCallbackAt = SystemClock.uptimeMillis();
        if (!complete()) return;
        publishToNative("cb");
    }

    private static boolean complete() {
        for (boolean seen : SEEN) {
            if (!seen) return false;
        }
        return true;
    }

    /** The only writer of {@link PopAdjustLive}: a complete set, or an explicit all-zero reset. */
    private static void publishToNative(String src) {
        int sat = SLOT[0];
        int light = SLOT[1];
        int tone = SLOT[2];
        int temp = SLOT[3];
        gSat = sat;
        gLight = light;
        gTone = tone;
        gTemp = temp;
        PopAdjustLive.publish(sat, light, tone, temp);
        nativeSetValues(sat, light, tone, temp, active);
        boolean zero = sat == 0 && light == 0 && tone == 0 && temp == 0;
        boolean reset = zero && pushed && !lastZero;   // 重置 = 从非零掉到全零，首轮全零不算重置
        lastZero = zero;
        pushed = true;
        String what = "panel push sat=" + sat + " light=" + light + " tone=" + tone
            + " temp=" + temp + " active=" + active;
        if (!what.equals(lastPush)) {
            lastPush = what;
            Log.i(TAG, what + (reset ? " (reset)" : ""));
        }
    }

    private static void incomplete(String src, int found) {
        String line = found + "/4 (" + src + ")";
        if (line.equals(incomplete)) return;
        incomplete = line;
        Log.i(TAG, "panel incomplete: " + line);
    }

    private static void disable(String reason) {
        if (panelBroken) return;
        panelBroken = true;
        Log.i(TAG, "M2.2 disabled: " + reason);
    }

    private static void once(String key, String message) {
        if (DIAGS.containsKey(key)) return;    // keyed, not message-keyed: a moving value stays quiet
        DIAGS.put(key, message);
        Log.i(TAG, message);
    }

    /** Starts only once the panel has been seen; the fallback poll below keeps the pass in step. */
    private static void startPolling() {
        if (pollStarted) return;
        pollStarted = true;
        Thread poll = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(CHECK_MS);
                } catch (InterruptedException stop) {
                    return;
                }
                try {
                    pollValues();
                } catch (Throwable ignored) {
                }
            }
        }, "jiege-pop-poll");
        poll.setDaemon(true);
        poll.start();
    }

    /** True while the POP render mode is on; used by the round-70 基础 GL probe. */
    static boolean isPopActive() {
        return active;
    }

    /** Runs on the preview thread and on the poll thread; cheap, throttled. */
    private static void pollValues() {
        if (!active || panel == null) return;
        long now = SystemClock.uptimeMillis();
        // A drag writes the DataStore, and only the menu refresh copies it back into the entries.
        // For one second after a callback the callback value is the fresher one, so do not let the
        // poll overwrite it with the stale entry.
        if (now - lastCallbackAt < CALLBACK_HOLD_MS) return;
        if (now - lastSyncAt < CHECK_MS) return;
        lastSyncAt = now;
        readPanel("poll");
    }

    /** Runs on the Meishe GL thread; cheap when nothing is set. */
    private static void apply(int texture, int width, int height) {
        if (!active || switchedOff) return;
        if (gSat == 0 && gLight == 0 && gTone == 0 && gTemp == 0) return;
        nativeApplyTexture(texture, width, height);
    }

    /**
     * The setter hooks only refresh the marker state and nudge a value sync; the numbers come from
     * the panel now. They used to push the four {@code Lut3dDataManager} fields directly, but those
     * are a single cache while the panel stores the values per filter: in every filter except 流光
     * the cache was stale/zero and fought the per-filter keys (measured 15:57: one line pushed 0,
     * the next pushed 67, 20 times a second).
     */
    private static synchronized void push(String why) {
        long now = SystemClock.uptimeMillis();
        if (now - checkedAt < 50) return;   // the setters arrive in bursts
        checkedAt = now;
        boolean off = OFF.exists();
        if (off != switchedOff) {
            switchedOff = off;
            Log.i(TAG, off ? "drawing off (marker)" : "drawing on");
        }
        // When the module has staged the Reno SC32 tables, POP preview's vendor combined LUT
        // consumes them and applies the four values; our own GL preview pass would apply them a
        // second time (1347 A/B made 光感/自然饱和度 too strong). Keep the GL pass off in that
        // case. Without the tables (old module) the GL pass remains the fallback preview path.
        nativeSetPreviewOn(!off && !RENO_SC_TABLE.isFile());
        int read = panel == null ? 0 : readPanel(why);
        if (read <= 0) resend();   // nothing usable this round: keep native on the last published set
    }

    /** Native loses its copy when the renderer is rebuilt; re-sends the last complete set. */
    private static void resend() {
        if (!complete()) return;
        nativeSetValues(SLOT[0], SLOT[1], SLOT[2], SLOT[3], active);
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
