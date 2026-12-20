package local.jiege.hook.highpixel;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * 哈苏超清 (high pixel mode): the photo mode's filter, palette and soft light.
 *
 * The mode is built without them. The merged feature configs give it the filter and beauty features in the
 * feature graph; the palette capture node is injected by {@link local.jiege.hook.palette.PaletteCaptureMeta}
 * at request time (the old palette config mounts are retired; the ROM's native palette backend is used).
 * What is left are the places in the app that decide by mode name, hooked here so the mode is treated like
 * photo mode, all behind the HIGH_PIXEL_EFFECTS switch except the beauty model (the graph adds its feature
 * unconditionally):
 * - the mode reports the filter menu, filter process and palette as supported;
 * - the hard-coded "modes that use the normal filter" list and the soft light lists include it;
 * - the right-hand enter button (BaseMode.Li) is shown, and its beauty UI manager can look the mode up;
 * - the viewfinder palette LUT: gate (Lut3dDataManager), texture engine flag and LUT texture request;
 * - soft light is opened in the capture request (the presenter only does it for a few mode names).
 */
public final class HighPixelEffects {
    private static final String TAG = "HighPixelEffects";
    private static final String MODE = "highPixel";
    private static final String FILTER_PROCESS = "pref_filter_process_key";
    private static final String FILTER_MENU = "pref_filter_menu";
    private static final String PALETTE = "key_support_palette";

    private static final Set<String> answered = Collections.synchronizedSet(new HashSet<>());
    /** The soft light type the camera last applied to the viewfinder (portrait.softlight.* / default). */
    private static volatile String softLightType = "default";

    private HighPixelEffects() {}

    public static void installCamera(ClassLoader classLoader) {
        final Symbols symbols = Symbols.get();
        Log.guard(TAG, "mode entries", () -> hookEntries(symbols.cls("HighPixelMode"), symbols.method("Lut3dData.paletteMode")));
        Log.guard(TAG, "preview palette", () -> hookPreviewPalette(symbols.method("Lut3dData.paletteMode")));
        Log.guard(TAG, "filter modes", () -> hookFilterModes(symbols.<Method>all("FilterModes.isFilterMode")));
        Log.guard(TAG, "preview palette engine", () -> hookPalettePreview(symbols.cls("PalettePreview"), symbols.field("PalettePreview.flag"),
            symbols.field("PalettePreview.request"), symbols.method("Lut3dData.paletteMode")));
        Log.guard(TAG, "preview lut texture", () -> hookLutTexture(symbols.method("Mode.needBasicToneLut"), symbols.cls("HighPixelMode")));
        Log.guard(TAG, "soft light types", () -> hookSoftLightTypes(symbols.<Method>all("SoftLight.typesForMode")));
        Log.guard(TAG, "soft light type", () -> hookSoftLightType(classLoader));
        Log.guard(TAG, "soft light capture", () -> hookSoftLightCapture(symbols.method("FilterPresenter.captureRequest"),
            symbols.method("FilterPresenter.softLightIndex"), symbols.field("FeaturePresenter.modeName")));
        Log.guard(TAG, "soft light meta", () -> hookSoftLightMeta(classLoader));
        Log.guard(TAG, "beauty model", () -> hookBeautyModel(symbols.cls("BeautyModel")));
        Log.guard(TAG, "entry button", () -> hookEntryButton(symbols.method("Mode.effectEntry"), symbols.cls("HighPixelMode")));
        Log.guard(TAG, "request log", () -> HighPixelDiagnostics.install(classLoader));
    }

    /**
     * HP palette availability. The old global palette switch is gone and the ROM answers this from
     * its own config; HP is the one mode the stock config leaves out. The native palette backend is
     * present on this ROM, so HP can answer true directly instead of borrowing the common-mode answer
     * (which a future OTA could remove without warning).
     */
    private static boolean paletteConfigured(Method paletteMode) {
        return true;
    }

    private static void hookEntries(Class<?> mode, final Method paletteMode) {
        XposedHelpers.findAndHookMethod(mode, "getSupportFunction", String.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                String key = (String) param.args[0];
                if (!FILTER_PROCESS.equals(key) && !FILTER_MENU.equals(key) && !PALETTE.equals(key)) return;
                if (!Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS)) return;
                Boolean answer = PALETTE.equals(key) ? paletteConfigured(paletteMode) : Boolean.TRUE;
                param.setResult(answer);
                if (answered.add(key + "=" + answer)) Log.i(TAG, "mode answers " + key + " = " + answer);
            }
        });
        Log.i(TAG, "mode entries installed");
    }

    /**
     * The viewfinder texture engine that applies the palette LUT only runs for a fixed list of modes (its flag is set in
     * createEngine); the engine already sizes its texture for 哈苏超清. Switch the flag on for the mode.
     */
    private static void hookPalettePreview(Class<?> engine, final java.lang.reflect.Field flag, final java.lang.reflect.Field request,
            final Method paletteMode) throws Throwable {
        flag.setAccessible(true);
        request.setAccessible(true);
        XposedBridge.hookAllMethods(engine, "createEngine", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                Object owner = request.get(param.thisObject);
                if (owner == null || !MODE.equals(XposedHelpers.callMethod(owner, "getCapModeName"))) return;
                if (!Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS) || !paletteConfigured(paletteMode)) return;
                if (!flag.getBoolean(param.thisObject)) {
                    flag.setBoolean(param.thisObject, true);
                    if (answered.add("previewEngine")) Log.i(TAG, "preview palette engine switched on for the mode");
                }
            }
        });
        Log.i(TAG, "preview palette engine installed");
    }

    /**
     * Whether the viewfinder needs the palette LUT texture: photo mode answers from the palette flag, but the 哈苏超清
     * class overrides it with false, so the palette never reached the preview (capture was fine). Where the mode class
     * declares its own override, it answers like the photo mode.
     */
    private static void hookLutTexture(Method base, Class<?> mode) {
        final Method own;
        try {
            own = mode.getDeclaredMethod(base.getName());
        } catch (NoSuchMethodException inherited) {
            Log.i(TAG, "preview lut texture: mode inherits " + base.getName() + ", nothing to do");
            return;
        }
        XposedBridge.hookMethod(own, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(param.getResult()) || !Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS)) return;
                if (Boolean.TRUE.equals(XposedHelpers.callMethod(param.thisObject, "getSupportFunction", PALETTE))) {
                    param.setResult(Boolean.TRUE);
                    if (answered.add("lutTexture")) Log.i(TAG, "preview lut texture enabled for the mode");
                }
            }
        });
        Log.i(TAG, "preview lut texture installed on " + own.getName());
    }

    /**
     * The soft light lists (types and UI names) are empty for every mode but a few; 哈苏超清 gets photo
     * mode's. The mode is not always the second argument on this ROM (the lafa method takes
     * (int, ?, String)), so every string argument that names the mode is rewritten.
     */
    private static void hookSoftLightTypes(java.util.List<Method> lists) {
        for (Method method : lists) {
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS)) return;
                    for (int i = 0; i < param.args.length; i++) {
                        if (MODE.equals(param.args[i])) {
                            param.args[i] = "common";
                            if (answered.add("softLightTypes" + i)) {
                                Log.i(TAG, "soft light list: mode answered as photo mode (arg " + i + ")");
                            }
                        }
                    }
                }
            });
        }
        Log.i(TAG, "soft light lists installed: " + lists.size());
    }

    /**
     * The filter presenter's capture request stage opens soft light only for a fixed list of mode names (portrait,
     * photo, professional, retro, night); 哈苏超清 is not in it, so the chosen soft light never reached capture. After
     * the stage has run, soft light is opened for the mode when a soft light type is selected.
     */
    /**
     * Follows the soft light type the camera applies to the viewfinder. On this ROM the type is a filter
     * type (portrait.softlight.*), and the presenter's own index does not always report it for 哈苏超清,
     * so the capture hook below falls back to this value.
     */
    private static void hookSoftLightType(ClassLoader classLoader) throws Throwable {
        Class<?> request = XposedHelpers.findClass("com.oplus.camera.filter.texturepreview.TexturePreviewRequest", classLoader);
        XposedBridge.hookAllMethods(request, "setCurrSoftLightType", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object value = param.args.length > 0 ? param.args[0] : null;
                if (value instanceof String) softLightType = (String) value;
            }
        });
        Log.i(TAG, "soft light type tracking installed");
    }

    /** True for 哈苏超清 under any of the names this ROM uses (highPixel / high_pixel_mode / aiHighPixel). */
    private static boolean isHighPixelName(Object name) {
        if (name == null) return false;
        String value = name.toString().toLowerCase().replace("_", "");
        return value.contains("highpixel");
    }

    private static void hookSoftLightCapture(Method capture, final Method softLightIndex, final java.lang.reflect.Field modeName) throws Throwable {
        modeName.setAccessible(true);
        final Class<?> util = XposedHelpers.findClass("com.oplus.camera.filter.FilterUtil", capture.getDeclaringClass().getClassLoader());
        final Class<?> parameter = XposedHelpers.findClass("com.oplus.ocs.camera.CameraParameter", capture.getDeclaringClass().getClassLoader());
        final Object openKey = XposedHelpers.getStaticObjectField(parameter, "SOFT_LIGHT_OPEN");
        XposedBridge.hookMethod(capture, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (param.hasThrowable() || !Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS)) return;
                Object presenter = modeName.get(param.thisObject);
                if (!isHighPixelName(presenter)) {
                    if (answered.add("softLightCaptureName:" + presenter)) Log.i(TAG, "soft light capture: presenter mode is " + presenter);
                    return;
                }
                int index = (Integer) softLightIndex.invoke(param.thisObject);
                // The presenter index is not reliable here: on this ROM soft light is a filter type, and the
                // viewfinder type is the authority. Either source counts as "a soft light is selected".
                boolean typeSelected = softLightType != null && !softLightType.isEmpty() && !"default".equals(softLightType);
                if (index == XposedHelpers.getStaticIntField(util, "sSoftLightNoneIndex") && !typeSelected) return;
                Object builder = XposedHelpers.getObjectField(param.args[0], "D");
                for (Method method : builder.getClass().getMethods()) {
                    if (method.getName().equals("e") && method.getParameterTypes().length == 2 && method.getParameterTypes()[0].isInstance(openKey)) {
                        method.invoke(builder, openKey, Boolean.TRUE);
                        if (answered.add("softLightCapture")) Log.i(TAG, "soft light opened for the mode's capture request, index=" + index);
                        return;
                    }
                }
                if (answered.add("noCaptureSetter")) {
                    Log.i(TAG, "capture parameter builder has no e(key, value): " + builder.getClass().getName());
                }
            }
        });
        Log.i(TAG, "soft light capture installed");
    }

    /**
     * The capture entry itself: {@code ApsProcessor.createMetaItemInfo(CameraRequestTag)} turns the tag's soft light
     * flag and type into APS parameters (KEY_SOFT_LIGHT_ENABLE / KEY_SOFT_LIGHT_TYPE). The app fills the type from
     * the viewfinder but never sets the flag for this mode (round 183/184: the request reads "softLight=false/2"),
     * so APS is told to keep the soft light off. Muse opens the same flag in its capture request and leaves the type
     * alone; do the same here, one step earlier, before the tag becomes APS parameters.
     *
     * Only the flag is written. The type string stays the app's own value, because APS parses it as a number
     * (writing a portrait.softlight.* name there aborts the capture with std::stoi, round 183).
     *
     * Default usable, one-click off: files/jiege/no_hp_softlight skips it without a rebuild.
     */
    private static void hookSoftLightMeta(ClassLoader classLoader) throws Throwable {
        final Class<?> processor = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
        final Class<?> tagClass = XposedHelpers.findClass("com.oplus.ocs.camera.common.util.CameraRequestTag", classLoader);
        XposedHelpers.findAndHookMethod(processor, "createMetaItemInfo", tagClass, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS) || SOFT_LIGHT_OFF.exists()) return;
                try {
                    Object tag = param.args[0];
                    if (!"high_pixel_mode".equals(XposedHelpers.getObjectField(tag, "mCaptureMode"))) return;
                    String type = (String) XposedHelpers.getObjectField(tag, "mSoftLightType");
                    if (type == null || Integer.parseInt(type) < 0) return;
                    if (XposedHelpers.getBooleanField(tag, "mbSoftLightOpen")) return;
                    XposedHelpers.setBooleanField(tag, "mbSoftLightOpen", true);
                    Log.i(TAG, "soft light opened in the capture meta, type=" + type);
                } catch (Throwable error) {
                    Log.e(TAG, "soft light meta write failed", error);
                }
            }
        });
    }

    /** Kill switch: while this marker exists the soft light is not written into the capture stage or the capture meta. */
    private static final java.io.File SOFT_LIGHT_OFF =
        new java.io.File("/data/user/0/com.oplus.camera/files/jiege/no_hp_softlight");

    /**
     * The face beauty model (its settings, keys and defaults) looks everything up by mode name and throws for a mode it
     * does not list. The feature graph gives 哈苏超清 the beauty feature (always, whatever the switch says), which uses photo
     * mode's settings, so every lookup with "highPixel" is answered as "common".
     */
    private static void hookBeautyModel(Class<?> model) {
        int hooked = 0;
        for (Method method : model.getDeclaredMethods()) {
            Class<?>[] types = method.getParameterTypes();
            boolean hasString = false;
            for (Class<?> type : types) hasString |= type == String.class;
            if (!hasString || method.isSynthetic()) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    for (int i = 0; i < param.args.length; i++) {
                        if (MODE.equals(param.args[i])) param.args[i] = "common";
                    }
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("beauty model: no methods");
        Log.i(TAG, "beauty model: " + hooked + " methods answer highPixel as common");
    }

    /**
     * BaseMode.Li() is the switch behind the right-hand enter button (the filter / palette entry in photo mode; Mi()
     * returns it). The base implementation needs q1(), which the photo mode answers from the device but 哈苏超清 answers
     * false, so the button was never shown. The button and its panel are the ones photo mode uses.
     */
    private static void hookEntryButton(Method entry, final Class<?> mode) {
        XposedBridge.hookMethod(entry, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!mode.isInstance(param.thisObject) || !Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS)) return;
                if (Boolean.TRUE.equals(param.getResult())) return;
                param.setResult(Boolean.TRUE);
                if (answered.add("entryButton")) Log.i(TAG, "right-hand entry button enabled for the mode");
            }
        });
        Log.i(TAG, "entry button installed");
    }

    /** The hard-coded list of modes that use the normal filter (and its palette): photo mode's, plus 哈苏超清. */
    private static void hookFilterModes(java.util.List<Method> candidates) {
        int hooked = 0;
        for (Method method : candidates) {
            // The statistics helper has the same mode strings; only the filter class's method is meant.
            if (method.getDeclaringClass().getName().startsWith("com.oplus.camera.statistics.")) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (MODE.equals(param.args[0]) && Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS)) param.setResult(Boolean.TRUE);
                }
            });
            hooked++;
        }
        if (hooked != 1) throw new IllegalStateException("filter mode list: " + hooked + " candidates");
        Log.i(TAG, "filter modes installed");
    }

    private static void hookPreviewPalette(final Method paletteMode) {
        XposedBridge.hookMethod(paletteMode, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (!MODE.equals(param.args[0]) || !Settings.get(ModuleSettings.HIGH_PIXEL_EFFECTS)) return;
                Boolean answer = paletteConfigured(paletteMode);
                param.setResult(answer);
                if (answered.add("previewPalette=" + answer)) Log.i(TAG, "preview palette gate for highPixel = " + answer);
            }
        });
        Log.i(TAG, "preview palette installed");
    }
}
