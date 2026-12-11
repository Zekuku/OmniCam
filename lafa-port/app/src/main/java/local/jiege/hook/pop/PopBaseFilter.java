package local.jiege.hook.pop;

import java.io.File;
import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Makes the POP「基础」look go through the Meishe filter chain (round 71 continuation).
 *
 * <p>Round 71 measured that 基础 is the only POP look whose viewfinder is not fed by the Meishe
 * texture: it has no LUT, so the camera's {@code TexturePreview.process(FrameInfo)} bails out at
 * "both filterType and softLightType are TYPE_NONE." and never draws. That is why the self-drawn
 * four-slider pass (which needs that texture) cannot run for 基础.
 *
 * <p>The gate is only the four type strings held by {@code hg.b} (the TexturePreview
 * implementation); the frame itself is still offered to the preview every time. Injecting a
 * neutral (identity) table name into the retro-filter field makes {@code process} take the normal
 * filter path: it loads the table, draws the frame through Meishe, and the self-drawn pass (and
 * the live-photo encoder) work exactly as they do for Inst/CCD/流光.
 *
 * <p>Only the preview copy of the fields is touched - the capture side keeps its own "default"
 * filter type, so the still keeps its original look and the four values still reach it through
 * {@link PopAdjustCapture} + the P010 pass. The neutral table is
 * {@code /odm/etc/camera/meishe_lut/jiege_base_neutral.bin} (identity 17³, shipped in
 * {@code module/lafa_look/payload/pop_lut/} and staged by {@code bin/pop.sh}).
 *
 * <p>Marker {@code files/jiege/pop_base_filter} enables it (default off for the first A/B). When
 * the marker is removed or the camera leaves POP, the injected name is put back to "default", so
 * other modes never run the filter chain.
 */
public final class PopBaseFilter {
    private static final String TAG = "PopBaseFilter";
    private static final String TYPE_NONE = "default";
    private static final String NEUTRAL = "jiege_base_neutral.bin";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_base_filter");
    private static final long CHECK_MS = 500;

    private static ClassLoader appLoader;
    private static Class<?> lutClass;
    private static long checkedAt;
    private static boolean on;
    private static volatile boolean pop;
    /** True while the injected neutral table is what the preview is drawing (POP 基础). */
    private static volatile boolean injected;
    private static String last = "";

    private PopBaseFilter() {}

    public static void installCamera(ClassLoader classLoader) {
        appLoader = classLoader;
        Log.guard(TAG, "neutral filter injection", () -> {
            lutClass = XposedHelpers.findClass(
                "com.oplus.camera.common.utils.Lut3dDataManager", classLoader);
            // The mode the renderer is in is published through Lut3dDataManager.f(type, camera,
            // mode); the "P" field itself reads null between entries (measured round 69).
            XposedBridge.hookAllMethods(lutClass, "f", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length >= 3 && param.args[2] instanceof String) {
                        pop = "retroCamera".equals(param.args[2]);
                    }
                }
            });
            Class<?> preview = XposedHelpers.findClass("hg.b", classLoader);
            Class<?> frameInfo = XposedHelpers.findClass(
                "com.oplus.camera.filter.texturepreview.FrameInfo", classLoader);
            // Inject at the request layer too: the camera's own decision whether 基础 counts as a
            // filter reads TexturePreviewRequest, not only the TexturePreview fields. Replacing
            // "default" here makes the request itself carry the neutral table from the mode switch
            // on, before any per-frame code runs.
            Class<?> requestClass = XposedHelpers.findClass(
                "com.oplus.camera.filter.texturepreview.TexturePreviewRequest", classLoader);
            XposedBridge.hookAllMethods(requestClass, "setCurrRenoFilterType", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!pop || !enabled() || param.args.length == 0) return;
                    if (TYPE_NONE.equals(param.args[0])) {
                        param.args[0] = NEUTRAL;
                        note("request retro type -> neutral");
                    }
                }
            });
            for (String getter : new String[] {"isOpenEffect", "getRetroEffect"}) {
                XposedBridge.hookAllMethods(requestClass, getter, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!pop || !enabled()) return;
                        if (Boolean.FALSE.equals(param.getResult())) param.setResult(Boolean.TRUE);
                    }
                });
            }
            // The preview renderer only calls TexturePreview.process when its support flags carry
            // bit 2 ("pref_filter_process_key"). In 基础 that key is off, so add the bit while we
            // are injecting; otherwise process runs only during the transition and then stops.
            XposedBridge.hookAllMethods(XposedHelpers.findClass("zf.u", classLoader),
                "getSupportEffectFlags", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!pop || !enabled()) return;
                        Object result = param.getResult();
                        if (result instanceof Integer) param.setResult(((Integer) result) | 2);
                    }
                });
            // 基础 has no filter of its own, so the camera frees the TexturePreview textures when
            // the filter goes away and process() then stops being called (canProcess false). Keep
            // them alive while the marker is on and we are in POP, and mark the filter triggers as
            // open so the renderer keeps routing frames through this preview.
            // Diagnostic (marker gated like everything else): why does the renderer skip
            // TexturePreview in 基础? canProcess() is its gate: result plus the texture state.
            XposedBridge.hookAllMethods(preview, "canProcess", new XC_MethodHook() {
                private Boolean lastResult;

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!pop || !enabled()) return;
                    boolean result = Boolean.TRUE.equals(param.getResult());
                    if (lastResult != null && lastResult == result) return;
                    lastResult = result;
                    String state;
                    try {
                        state = " inited=" + XposedHelpers.getBooleanField(param.thisObject, "m")
                            + " input=" + (XposedHelpers.getObjectField(param.thisObject, "f") != null)
                            + " output=" + (XposedHelpers.getObjectField(param.thisObject, "g") != null);
                    } catch (Throwable error) {
                        state = " state?";
                    }
                    Log.i(TAG, "canProcess=" + result + state);
                }
            });
            XposedBridge.hookAllMethods(preview, "recycleTextures", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!pop || !enabled()) return;
                    param.setResult(null);
                    note("kept TexturePreview textures alive");
                }
            });
            for (String trigger : new String[] {"onRetroTriggerChanged", "onFilterTriggerChanged"}) {
                XposedBridge.hookAllMethods(preview, trigger, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!pop || !enabled() || param.args.length == 0) return;
                        if (Boolean.FALSE.equals(param.args[0])) {
                            param.args[0] = Boolean.TRUE;
                            note("forced " + trigger + " true for 基础");
                        }
                    }
                });
            }
            XposedBridge.hookAllMethods(preview, "process", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length != 1 || !frameInfo.isInstance(param.args[0])) return;
                    inject(param.thisObject);
                }

                /**
                 * The TexturePreview output is what the preview shows. process() is called per
                 * frame, so drawing our pass on it right after it returns covers 基础, where the
                 * IPU drawFrame hook only runs when the filter configuration changes.
                 * t0: field c = texture id, e = width, f = height.
                 */
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!injected || param.args.length != 1) return;
                    Object out = XposedHelpers.getObjectField(param.thisObject, "g");
                    if (out == null) return;
                    int texture = XposedHelpers.getIntField(out, "c");
                    int width = XposedHelpers.getIntField(out, "e");
                    int height = XposedHelpers.getIntField(out, "f");
                    PopAdjustNative.applyToTexture(texture, width, height);
                }
            });
        });
        Log.i(TAG, "installed" + (MARKER.exists() ? " (marker on)" : " (marker off)"));
    }

    /**
     * Runs on the preview GL thread for every frame. Cheap by design: the marker is stat'ed twice
     * a second and the field is only written when its value actually changes.
     */
    private static void inject(Object preview) {
        try {
            String filterType = (String) XposedHelpers.getObjectField(preview, "s");
            String retroType = (String) XposedHelpers.getObjectField(preview, "x");
            boolean neutral = NEUTRAL.equals(filterType) || NEUTRAL.equals(retroType);
            if (!pop || !enabled()) {
                injected = false;
                if (neutral) {
                    if (NEUTRAL.equals(filterType)) XposedHelpers.setObjectField(preview, "s", TYPE_NONE);
                    if (NEUTRAL.equals(retroType)) XposedHelpers.setObjectField(preview, "x", TYPE_NONE);
                    note("reverted to default (" + (pop ? "marker removed" : "left POP") + ")");
                }
                return;
            }
            boolean needFilter = filterType == null || filterType.isEmpty()
                || TYPE_NONE.equals(filterType);
            boolean needRetro = retroType == null || retroType.isEmpty()
                || TYPE_NONE.equals(retroType);
            if (!needFilter && !needRetro) {
                injected = neutral;
                return;
            }
            int filterIntensity = XposedHelpers.getIntField(preview, "t");
            int retroIntensity = XposedHelpers.getIntField(preview, "u");
            if (needFilter) {
                XposedHelpers.setObjectField(preview, "s", NEUTRAL);
                if (filterIntensity <= 0) XposedHelpers.setIntField(preview, "t", 100);
            }
            if (needRetro) {
                XposedHelpers.setObjectField(preview, "x", NEUTRAL);
                if (retroIntensity <= 0) XposedHelpers.setIntField(preview, "u", 100);
            }
            matchRequestFlags(preview);
            injected = true;
            note("neutral filter injected into 基础 preview (filter " + filterType
                + " -> " + (needFilter ? NEUTRAL : filterType) + ", retro " + retroType
                + " -> " + (needRetro ? NEUTRAL : retroType) + ", intensity " + filterIntensity
                + "/" + retroIntensity + ")");
        } catch (Throwable error) {
            Log.e(TAG, "inject", error);
        }
    }

    /** Marks the preview request as "filter open" so the renderer keeps the effect path. */
    private static void matchRequestFlags(Object preview) {
        try {
            Object request = XposedHelpers.getObjectField(preview, "h");
            if (request == null) return;
            for (String field : new String[] {"mbOpenRetroFilter", "mbRetroEffect", "mbOpenEffect"}) {
                if (!XposedHelpers.getBooleanField(request, field)) {
                    XposedHelpers.setBooleanField(request, field, true);
                    note("request " + field + " = true");
                }
            }
        } catch (Throwable error) {
            Log.e(TAG, "request flags", error);
        }
    }

    /** True while 基础's preview is drawing the neutral table; used by the drawFrame post-pass. */
    public static boolean isInjected() {
        return injected;
    }

    private static boolean enabled() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < CHECK_MS) return on;
        checkedAt = now;
        boolean wanted = MARKER.exists();
        if (wanted != on) Log.i(TAG, wanted ? "marker on" : "marker off");
        on = wanted;
        return on;
    }

    private static void note(String message) {
        if (message.equals(last)) return;
        last = message;
        Log.i(TAG, message);
    }
}
