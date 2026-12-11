package local.jiege.hook.softlight;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.hook.common.ZoomFocal;
import local.jiege.hook.filters.FilterScope;
import local.jiege.settings.ModuleSettings;

/**
 * Soft light replacement: weak (柔美) renders as a Ricoh GR HDF, medium (朦胧) as a 1/4 black
 * mist, strong (梦幻) as a white mist, all scattered with physically simulated point spreads in the native half
 * (soft_light.cpp). The halo is an angle in front of the lens, so its size in the image follows
 * the focal length; this half reports the 35mm-equivalent focal length of the current zoom, and
 * which levels are replaced (experimental settings, read when the camera opens). On Muse this acts
 * in 大师模式 only: the filter presenter reports its mode whenever it applies a filter or builds a
 * capture request, and every other mode keeps the stock soft light and HDRTransform.
 *
 * lafa (realme GT8 Pro) has no 大师模式: its soft light is a filter type of the normal photo
 * pipeline (portrait.softlight.roumei / menglong / menghuan), so the level follows the filter type
 * the camera sets and the native half replaces that level in photo mode.
 */
public final class SoftLight {
    private static final String TAG = "MuseSoftLight";
    private static final String ZOOM_BAR = "com.oplus.camera.feature.zoom.view.ZoomSeekBar";
    private static final String PREVIEW_REQUEST = "com.oplus.camera.filter.texturepreview.TexturePreviewRequest";
    private static int lastType = Integer.MIN_VALUE;

    private SoftLight() {}

    private static native void nativeSetFocal(float millimetres);
    private static native void nativeSetLevels(boolean weak, boolean medium, boolean strong);
    private static native void nativeSetSoftLightLevel(int level);
    private static native void nativeSetNoLocalContrast(boolean on);
    private static native void nativeSetMasterMode(boolean master);

    /** The lafa port target. */
    private static boolean isLafa() {
        return "RMX5200".equals(android.os.Build.MODEL) || "RE6030L1".equals(android.os.Build.DEVICE);
    }

    public static void installCamera(ClassLoader classLoader) {
        final Symbols symbols = Symbols.get();
        // A new zoom bar starts at 1x; later zoom changes report through setZoom.
        Log.guard(TAG, "soft light focal length at 1x", () -> XposedBridge.hookAllConstructors(
            XposedHelpers.findClass(ZOOM_BAR, classLoader), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    pushLevels();
                    nativeSetFocal(ZoomFocal.millimetres(symbols, 1.0f));
                }
            }));
        for (String stage : new String[] {"FilterPresenter.apply", "FilterPresenter.captureRequest"}) {
            Log.guard(TAG, "soft light mode at " + stage, () -> XposedBridge.hookMethod(symbols.method(stage), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (isLafa()) {
                        pushLevels();
                        return;
                    }
                    nativeSetMasterMode(FilterScope.MASTER_MODE.equals(symbols.get("FeaturePresenter.modeName", param.thisObject)));
                }
            }));
        }
        Log.guard(TAG, "soft light focal length", () -> XposedBridge.hookMethod(symbols.method("Zoom.setZoom"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                float zoom = (Float) param.args[0];
                try {
                    nativeSetFocal(ZoomFocal.millimetres(symbols, zoom));
                } catch (Throwable error) {
                    // 符号表变了（STOPS 为空/条目没有 '('）不能让每次变焦都抛；按 24mm 主摄折算。
                    nativeSetFocal(24f * zoom);
                }
            }
        }));
        // lafa: the stock soft light is a filter type; follow the type the camera applies.
        Log.guard(TAG, "soft light type", () -> XposedHelpers.findAndHookMethod(
            XposedHelpers.findClass(PREVIEW_REQUEST, classLoader), "setCurrSoftLightType", String.class,
            new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    pushLevels();
                    String type = (String) param.args[0];
                    nativeSetSoftLightLevel(levelOf(type));
                    if (levelOf(type) != lastType) {
                        lastType = levelOf(type);
                        Log.i(TAG, "camera soft light type " + type + " -> level " + lastType);
                    }
                }
            }));
        Log.i(TAG, "soft light replacement installed" + (isLafa() ? " (lafa photo pipeline)" : " (master mode)"));
    }

    private static void pushLevels() {
        nativeSetLevels(Settings.get(ModuleSettings.SOFT_LIGHT_WEAK_HDF),
            Settings.get(ModuleSettings.SOFT_LIGHT_MEDIUM_BLACK_MIST),
            Settings.get(ModuleSettings.SOFT_LIGHT_STRONG_WHITE_MIST));
        nativeSetNoLocalContrast(Settings.get(ModuleSettings.SOFT_LIGHT_NO_LOCAL_CONTRAST));
    }

    /** Stock soft light type to replacement level: 柔美 1 (HDF), 朦胧 0 (black mist), 梦幻 2 (white mist). */
    static int levelOf(String type) {
        if (type == null) return -1;
        if (type.contains("roumei")) return 1;
        if (type.contains("menglong")) return 0;
        if (type.contains("menghuan")) return 2;
        return -1;
    }
}
