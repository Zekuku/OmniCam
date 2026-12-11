package local.jiege.hook.gallery;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Camera watermark settings page (camera 设置 -> 水印): the HASSELBLAD group, the LUMO group and,
 * in XPAN, the separate XPAN card.
 *
 * That page is the editing session of PhotoEditorType.WATERMARK_CAMERA whose section is
 * WatermarkCameraSection. The camera marks it with "ai_master_watermark_is_capture_mode" in the
 * editor intent; the album editor never carries that extra, so everything here is scoped to the
 * camera sessions and the album editor keeps its stock answers.
 *
 * What the stock page does on this realme build:
 *   - HASSELBLAD group: c1() asks T0() = feature_is_support_hassel_watermark; the answer is false
 *     here, and the false branch only hides camera_hassel_style_layout without calling L0(), so
 *     the group and its styles are never built;
 *   - HASSELBLAD styles: the page asks watermarkmaster.b.a(...), which returns an empty list while
 *     WatermarkMasterVM.n0() ("is_realme_brand") is true;
 *   - LUMO group: shown when the InputArgumentsVM/CameraWatermarkSetting map says
 *     "is_camera_support_lumo"; the camera derives that answer from its own configuration.
 *
 * The two configuration answers are changed in WatermarkSeriesUnlock.hookSeriesGates (that is where
 * every key asked through the gallery configuration is answered); this class marks the session,
 * supplies the LUMO switch in the setting map, and reports the XPAN card as shown in XPAN mode.
 */
public final class CameraWatermark {
    private static final String TAG = "CameraWatermark";
    private static final String EDITOR = "com.oplus.gallery.pictureeditorpage.PhotoEditorActivity";
    /** Set by the camera on every watermark-settings launch; absent for the album editor. */
    private static final String CAPTURE_EXTRA = "ai_master_watermark_is_capture_mode";
    /** The camera watermark settings page is launched with this mode name only in XPAN. */
    private static final String MODE_EXTRA = "ai_master_watermark_mode_name";
    private static final String SETTING_KEY = "InputArgumentsVM/CameraWatermarkSetting";
    private static final String LUMO_KEY = "is_camera_support_lumo";
    /** Editors opened by the camera; the session ends with the last one. */
    private static final Set<Activity> CAMERA = Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));
    private static final Set<Activity> XPAN = Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));
    private static volatile boolean cameraSession;
    private static volatile boolean xpanSession;

    private CameraWatermark() {}

    /** Whether the editor being assembled is the camera watermark settings page. */
    public static boolean inCameraSession() {
        return cameraSession;
    }

    /** Whether that page was opened while the camera was in XPAN mode. */
    public static boolean inXpanSession() {
        return xpanSession;
    }

    public static void install(ClassLoader classLoader, Symbols symbols) {
        Log.guard(TAG, "editor session", () -> hookEditor(classLoader));
        Log.guard(TAG, "xpan style gate", () -> hookXpanGate(symbols));
        Log.guard(TAG, "lumo setting", () -> hookLumoSetting(classLoader));
        Log.guard(TAG, "hasselblad styles", () -> hookHasselStyles(classLoader, symbols));
        Log.guard(TAG, "page groups", () -> hookPageGroups(symbols));
    }

    /** Marks the session on the editor's own intent, before any section of the page is assembled. */
    private static void hookEditor(ClassLoader classLoader) {
        Class<?> editor = XposedHelpers.findClass(EDITOR, classLoader);
        XposedHelpers.findAndHookMethod(editor, "onCreate", Bundle.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Activity activity = (Activity) param.thisObject;
                Intent intent = activity.getIntent();
                boolean camera = intent != null && intent.hasExtra(CAPTURE_EXTRA);
                boolean xpan = camera && "xpan".equals(intent.getStringExtra(MODE_EXTRA));
                if (camera) CAMERA.add(activity);
                if (xpan) XPAN.add(activity);
                cameraSession = !CAMERA.isEmpty();
                xpanSession = !XPAN.isEmpty();
                Log.i(TAG, "session " + (camera ? "camera" : "album") + (xpan ? " xpan" : ""));
            }
        });
        XposedHelpers.findAndHookMethod(editor, "onDestroy", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Activity activity = (Activity) param.thisObject;
                CAMERA.remove(activity);
                XPAN.remove(activity);
                cameraSession = !CAMERA.isEmpty();
                xpanSession = !XPAN.isEmpty();
            }
        });
    }

    /**
     * WatermarkCameraSection.U0() reports whether the camera watermark page shows the separate XPAN
     * block (the layout with the big card and 使用中). In a camera session the gallery publishes
     * that answer from the XPAN mode name after the page is assembled, so it is answered here.
     */
    private static void hookXpanGate(Symbols symbols) throws Exception {
        Method show = symbols.method("Section.showXpanStyle");
        final Constructor<?> pair = show.getReturnType().getConstructor(Object.class, Object.class);
        XposedBridge.hookMethod(show, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!xpanSession) return;
                try {
                    param.setResult(pair.newInstance(Boolean.TRUE, Boolean.TRUE));
                } catch (Throwable error) {
                    Log.e(TAG, "xpan block answer failed", error);
                }
            }
        });
        Log.i(TAG, "xpan style gate hooked");
    }

    /**
     * The camera page reads its switches from the "InputArgumentsVM/CameraWatermarkSetting" map that
     * the gallery builds out of the camera's intent. The camera fills is_camera_support_lumo from a
     * configuration key of its own, and false here means the LUMO group is hidden outright, so the
     * map handed to the page carries the OPPO answer inside a camera session.
     */
    private static void hookLumoSetting(ClassLoader classLoader) {
        Class<?> bus = XposedHelpers.findClass("com.oplus.gallery.photoeditor.editingvvm.VVMBusExtKt", classLoader);
        int hooked = 0;
        for (Method method : bus.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers())) continue;
            Class<?>[] types = method.getParameterTypes();
            if (types.length != 2 || types[1] != String.class) continue;
            if (method.getReturnType() != Object.class) continue;
            method.setAccessible(true);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!cameraSession) return;
                    if (!SETTING_KEY.equals(param.args[1])) return;
                    Object value = param.getResult();
                    if (!(value instanceof Map)) return;
                    Map<Object, Object> settings = new LinkedHashMap<>((Map<?, ?>) value);
                    settings.put(LUMO_KEY, Boolean.TRUE);
                    param.setResult(settings);
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("no two-arg bus getter in " + bus.getName());
        Log.i(TAG, "lumo setting hooked, " + hooked + " getter(s)");
    }

    /**
     * The camera page asks watermarkmaster.b.a(Object[]) for the styles of a series, and the
     * HASSELBLAD request is answered with an empty list whenever WatermarkMasterVM.n0() (the realme
     * brand answer) is true. Answering that brand flag false instead would also switch the whole
     * page to the OPPO layout, which has no 理光GR entry, so the flag is left alone and only this
     * one request is answered here with the list the OPPO branch would have built.
     */
    private static void hookHasselStyles(ClassLoader classLoader, Symbols symbols) throws Exception {
        Class<?> provider = XposedHelpers.findClass(
            "com.oplus.gallery.photoeditor.editingvvm.watermarkmaster.b", classLoader);
        final Class<?> vmClass = symbols.method("MasterVM.realmeBrand").getDeclaringClass();
        final Method videoStyles = symbols.method("MasterVM.videoHasselStyles");
        final Method styles = symbols.method("MasterVM.hasselStyles");
        int hooked = 0;
        for (Method method : provider.getDeclaredMethods()) {
            if (!"a".equals(method.getName())) continue;
            Class<?>[] types = method.getParameterTypes();
            if (types.length != 1 || !types[0].isArray()) continue;
            method.setAccessible(true);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!cameraSession) return;
                    Object result = param.getResult();
                    if (!(result instanceof List) || !((List<?>) result).isEmpty()) return;
                    Object[] args = (Object[]) param.args[0];
                    if (args == null || args.length == 0 || !(args[0] instanceof Integer)) return;
                    Context context = (Context) XposedHelpers.callStaticMethod(
                        XposedHelpers.findClass("android.app.AndroidAppHelper", null), "currentApplication");
                    if (context == null) return;
                    int hasselblad = context.getResources().getIdentifier(
                        "picture_editor_text_watermark_master_hasselblad", "string", context.getPackageName());
                    if (hasselblad == 0 || (Integer) args[0] != hasselblad) return;
                    Object vm = viewModel(param.thisObject, vmClass);
                    if (vm == null) return;
                    try {
                        boolean video = args.length > 1 && Boolean.TRUE.equals(args[1]);
                        Object supplied = video
                            ? videoStyles.invoke(vm)
                            : styles.invoke(vm, args.length > 2 && Boolean.TRUE.equals(args[2]));
                        if (supplied instanceof List && !((List<?>) supplied).isEmpty()) {
                            param.setResult(supplied);
                            Log.i(TAG, "hasselblad styles supplied, " + ((List<?>) supplied).size());
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "hasselblad styles failed", error);
                    }
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("no style provider in " + provider.getName());
        Log.i(TAG, "hasselblad styles hooked");
    }

    /**
     * Switching between 通用 and 理光 GR rebuilds the page. The stock GR page hides the
     * Hasselblad group and leaves the LUMO visibility from 通用. Restore the visibility
     * of those groups after each corresponding page is built.
     */
    private static void hookPageGroups(Symbols symbols) {
        Method general = symbols.method("Section.generalPage");
        Method ricoh = symbols.method("Section.refreshStyles");
        XposedBridge.hookMethod(general, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                boolean shown = setGroupVisibility(param.thisObject, "camera_hassel_style_layout", View.VISIBLE);
                Log.i(TAG, "general page: hasselblad group shown=" + shown + ", session=" + cameraSession);
            }
        });
        XposedBridge.hookMethod(ricoh, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                boolean hidden = setGroupVisibility(param.thisObject, "camera_lumo_style_layout", View.GONE);
                Log.i(TAG, "ricoh page: lumo hidden=" + hidden + ", session=" + cameraSession);
            }
        });
        Log.i(TAG, "page groups hooked");
    }

    /**
     * The section holds several layouts (the title bar's and the page's), and the group lives under
     * the page one, so every view field is searched instead of assuming a single root.
     */
    private static boolean setGroupVisibility(Object section, String idName, int visibility) {
        try {
            View any = null;
            for (Field field : section.getClass().getDeclaredFields()) {
                if (!View.class.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                Object value = field.get(section);
                if (!(value instanceof View)) continue;
                View view = (View) value;
                if (any == null) any = view;
                if (findGroup(view, idName) != null) {
                    findGroup(view, idName).setVisibility(visibility);
                    return true;
                }
            }
            if (any == null) return false;
            int id = any.getContext().getResources().getIdentifier(idName, "id", any.getContext().getPackageName());
            Log.i(TAG, "group not found: " + idName + " id=" + id);
            return false;
        } catch (Throwable error) {
            Log.e(TAG, "group visibility failed", error);
            return false;
        }
    }

    private static View findGroup(View root, String idName) {
        Context context = root.getContext();
        if (context == null) return null;
        int id = context.getResources().getIdentifier(idName, "id", context.getPackageName());
        if (id == 0) return null;
        return root.findViewById(id);
    }

    private static Object viewModel(Object provider, Class<?> vmClass) {
        for (Field field : provider.getClass().getDeclaredFields()) {
            if (field.getType() != vmClass) continue;
            try {
                field.setAccessible(true);
                return field.get(provider);
            } catch (Throwable error) {
                Log.e(TAG, "view model read failed", error);
            }
        }
        return null;
    }
}
