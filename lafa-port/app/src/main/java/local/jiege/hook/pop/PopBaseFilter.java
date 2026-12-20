package local.jiege.hook.pop;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * POP「基础」look: one request-layer decision and one drawing path (M2.3).
 *
 * <p>Round 71 gave 基础 an identity filter table by writing the old preview implementation's
 * fields. That class is gone on 7.006.424, so the preview block could not install at all. M2.3
 * reads and writes nothing but the request: {@code TexturePreviewRequest} already carries the mode
 * ({@code getCapModeName()}) and the requested filter type
 * ({@code setCurrFilterTypeInternal(String)}), so no field letters and no second state are needed.
 * The decision itself is
 * {@link PopBaseFilterPlan}, which has no Android dependency and is driven on the host.
 *
 * <p>POP 基础 is handled by default (M4.2: the base sliders were dead without the filter chain).
 * While POP 基础 is requested, it:
 * <ul>
 *   <li>replaces the request's {@code "default"} filter type with the neutral table
 *       {@code jiege_base_neutral.bin} once, in {@code setCurrFilterTypeInternal}; the retro
 *       filter type stays {@code "default"}, because the camera only updates the filter type on
 *       POP filter changes and a stale neutral retro type would be appended to a real look;</li>
 *   <li>answers the effect flags ({@code isOpenEffect}, {@code getRetroEffect}) and adds bit 2 to
 *       {@code getSupportEffectFlags()}, which is what the effect processor masks against each
 *       preview's own flag before it runs it (evidence: proposal/rea/13 and 14);</li>
 *   <li>records the injected state in {@link #isInjected()}. With the neutral table 基础 reaches
 *       the same Meishe preview chain as a real look, whose hook writes the four sliders once;
 *       drawing again from {@code drawFrame} would apply the same values twice.</li>
 * </ul>
 *
 * <p>Anything unobserved stays {@link PopBaseFilterPlan#UNKNOWN} and is left alone: a real film
 * look keeps its type, its flags and its own drawing path. The neutral table is
 * {@code /odm/etc/camera/meishe_lut/jiege_base_neutral.bin} (identity 17³, shipped in
 * {@code module/lafa_look/payload/pop_lut/} and staged by {@code bin/pop.sh}). Marker
 * {@code files/jiege/pop_adjust_gl_off} is the single A/B and rollback kill switch: while it
 * exists this class injects nothing (and {@link PopAdjustNative} draws nothing). Leaving POP or
 * creating that marker stops injection and drawing within one poll, but a request already carrying
 * the neutral table may keep it until the camera rebuilds it - a known limitation recorded as
 * UNKNOWN, not fixed with a second state.
 */
public final class PopBaseFilter {
    private static final String TAG = "PopBaseFilter";
    /** Named request class: the cap mode and the filter type live here on 7.006.424. */
    private static final String REQUEST = "com.oplus.camera.filter.texturepreview.TexturePreviewRequest";
    /** Shared kill switch with {@link PopAdjustNative}: present = base injection and drawing off. */
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_gl_off");
    private static final long CHECK_MS = 500;

    private static final Map<Object, PopBaseFilterPlan.Request> STATES =
        Collections.synchronizedMap(new WeakHashMap<Object, PopBaseFilterPlan.Request>());
    /** The request the neutral table was last written into; the flags hook reads its state. */
    private static volatile WeakReference<Object> injectedRef;

    private static volatile boolean ready;
    /** Kill-switch cache, read from the request thread and from the preview GL thread. */
    private static volatile long checkedAt;
    private static volatile boolean on = true;
    private static String last = "";

    private PopBaseFilter() {}

    public static void installCamera(ClassLoader classLoader) {
        try {
            install(classLoader);
        } catch (Throwable error) {
            ready = false;
            Log.e(TAG, "install", error);
        }
    }

    /**
     * Resolves everything first and installs nothing unless all of it is there: a half-installed
     * base look would rewrite the request without the flags (or the other way round).
     */
    private static void install(ClassLoader classLoader) throws Throwable {
        Symbols symbols;
        try {
            symbols = Symbols.get();
        } catch (IllegalStateException absent) {
            Log.i(TAG, "skipped: symbols not installed");
            return;
        }
        if (!symbols.has("EffectProcessor", "EffectProcessor.supportFlags")) {
            Log.i(TAG, "skipped: EffectProcessor symbols missing (class="
                + symbols.has("EffectProcessor") + " flags="
                + symbols.has("EffectProcessor.supportFlags") + ")");
            return;
        }
        Class<?> request = XposedHelpers.findClassIfExists(REQUEST, classLoader);
        if (request == null) {
            Log.i(TAG, "skipped: request class absent");
            return;
        }
        Method getCap = XposedHelpers.findMethodExactIfExists(request, "getCapModeName");
        Method setCap = XposedHelpers.findMethodExactIfExists(request, "setCapModeName", String.class);
        Method setType = XposedHelpers.findMethodExactIfExists(request, "setCurrFilterTypeInternal", String.class);
        Method isOpen = XposedHelpers.findMethodExactIfExists(request, "isOpenEffect");
        Method getRetro = XposedHelpers.findMethodExactIfExists(request, "getRetroEffect");
        if (getCap == null || setCap == null || setType == null || isOpen == null || getRetro == null) {
            Log.i(TAG, "skipped: request methods missing getCap=" + (getCap != null)
                + " setCap=" + (setCap != null) + " setType=" + (setType != null)
                + " isOpen=" + (isOpen != null) + " getRetro=" + (getRetro != null));
            return;
        }
        Constructor<?> constructor;
        try {
            constructor = request.getDeclaredConstructor();
        } catch (NoSuchMethodException absent) {
            Log.i(TAG, "skipped: request constructor absent");
            return;
        }
        Method flags = symbols.method("EffectProcessor.supportFlags");

        try {
            hookConstructor(constructor, getCap);
            hookCapMode(setCap);
            hookFilterType(setType);
            hookEffectFlag(isOpen);
            hookEffectFlag(getRetro);
            hookSupportFlags(flags);
        } catch (Throwable error) {
            ready = false;
            Log.e(TAG, "skipped: hook attach failed", error);
            return;
        }
        ready = true;
        Log.i(TAG, "installed" + (enabled() ? " (base on)" : " (off: pop_adjust_gl_off)"));
    }

    /** A fresh request is unobserved: UNKNOWN until the camera states its retro type. */
    private static void hookConstructor(Constructor<?> constructor, final Method getCap) {
        XposedBridge.hookMethod(constructor, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!ready) return;
                try {
                    PopBaseFilterPlan.onConstruct(stateOf(param.thisObject),
                        capMode(param.thisObject, getCap));
                    dropInjected(param.thisObject);
                } catch (Throwable error) {
                    Log.e(TAG, "request init", error);
                }
            }
        });
    }

    /** The cap mode is the only mode signal; leaving POP drops what was observed. */
    private static void hookCapMode(Method setCap) {
        XposedBridge.hookMethod(setCap, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!ready) return;
                try {
                    Object requested = param.args.length > 0 ? param.args[0] : null;
                    boolean left = PopBaseFilterPlan.onCapMode(stateOf(param.thisObject),
                        requested instanceof String ? (String) requested : null);
                    if (left) dropInjected(param.thisObject);
                } catch (Throwable error) {
                    Log.e(TAG, "cap mode", error);
                }
            }
        });
    }

    /**
     * The one write: {@code "default"} becomes the neutral table while POP 基础 is requested.
     * Only the filter type is touched; the retro filter type must stay {@code "default"} so a
     * real look is not joined with {@code ,jiege_base_neutral.bin} at the preview adapter.
     */
    private static void hookFilterType(Method setType) {
        XposedBridge.hookMethod(setType, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!ready) return;
                try {
                    PopBaseFilterPlan.Request state = stateOf(param.thisObject);
                    Object requested = param.args.length > 0 ? param.args[0] : null;
                    int action = PopBaseFilterPlan.onRetroType(state,
                        requested instanceof String ? (String) requested : null, enabled());
                    if (action != PopBaseFilterPlan.WRITE_NEUTRAL) {
                        dropInjected(param.thisObject);
                        return;
                    }
                    param.args[0] = PopBaseFilterPlan.NEUTRAL;
                    injectedRef = new WeakReference<Object>(param.thisObject);
                    note("request filter type -> neutral");
                } catch (Throwable error) {
                    Log.e(TAG, "filter type", error);
                }
            }
        });
    }

    /** Answers "the effect is open" for 基础 only; a real look keeps the camera's own answer. */
    private static void hookEffectFlag(Method getter) {
        XposedBridge.hookMethod(getter, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!ready) return;
                try {
                    PopBaseFilterPlan.Request state = stateOf(param.thisObject);
                    if (!PopBaseFilterPlan.forceOpen(state.state, state.pop, enabled())) return;
                    if (!Boolean.TRUE.equals(param.getResult())) param.setResult(Boolean.TRUE);
                } catch (Throwable error) {
                    Log.e(TAG, "effect flag", error);
                }
            }
        });
    }

    /**
     * Adds bit 2 ("pref_filter_process_key") while 基础 is the injected look. Without it the
     * renderer keeps skipping the filter preview, so the four-slider pass has no texture to draw.
     */
    private static void hookSupportFlags(Method flags) {
        XposedBridge.hookMethod(flags, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!ready) return;
                try {
                    PopBaseFilterPlan.Request state = injectedState();
                    if (state == null) return;
                    if (!PopBaseFilterPlan.forceOpen(state.state, state.pop, enabled())) return;
                    Object result = param.getResult();
                    if (result instanceof Integer) param.setResult(((Integer) result) | 2);
                } catch (Throwable error) {
                    Log.e(TAG, "support flags", error);
                }
            }
        });
    }

    /**
     * True while 基础's neutral table is what the preview draws, for the current request only.
     * {@link PopAdjustNative}'s {@code drawFrame} post-pass uses it as its gate, so a real look and
     * a request that left POP never reach the four-slider pass.
     */
    public static boolean isInjected() {
        PopBaseFilterPlan.Request state = injectedState();
        return state != null && PopBaseFilterPlan.injected(state.state, state.pop, enabled());
    }

    private static PopBaseFilterPlan.Request injectedState() {
        WeakReference<Object> ref = injectedRef;
        Object request = ref == null ? null : ref.get();
        return request == null ? null : STATES.get(request);
    }

    private static PopBaseFilterPlan.Request stateOf(Object request) {
        PopBaseFilterPlan.Request state = STATES.get(request);
        if (state == null) {
            state = new PopBaseFilterPlan.Request();
            STATES.put(request, state);
        }
        return state;
    }

    private static void dropInjected(Object request) {
        WeakReference<Object> ref = injectedRef;
        if (ref != null && ref.get() == request) injectedRef = null;
    }

    private static String capMode(Object request, Method getCap) {
        try {
            Object value = getCap.invoke(request);
            return value instanceof String ? (String) value : null;
        } catch (Throwable error) {
            return null;
        }
    }

    private static boolean enabled() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < CHECK_MS) return on;
        boolean wanted = !OFF.exists();
        if (wanted != on) Log.i(TAG, wanted ? "base on" : "base off (pop_adjust_gl_off)");
        // Publish the value before the timestamp: a reader that sees the new checkedAt must also
        // see the matching on, otherwise it can act on "fresh timestamp, stale switch".
        on = wanted;
        checkedAt = now;
        return on;
    }

    private static void note(String message) {
        if (message.equals(last)) return;
        last = message;
        Log.i(TAG, message);
    }
}
