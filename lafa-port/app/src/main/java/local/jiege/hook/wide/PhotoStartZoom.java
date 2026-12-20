package local.jiege.hook.wide;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Supplies the native startup zoom for rear Photo with the full-frame option enabled. */
final class PhotoStartZoom {
    private static final ThreadLocal<Object> START_MODE = new ThreadLocal<>();

    private PhotoStartZoom() {}

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> presenter = XposedHelpers.findClass("zl.g0", loader);
        Class<?> baseMode = XposedHelpers.findClass("com.oplus.camera.module.BaseMode", loader);
        Method initialZoom = presenter.getDeclaredMethod("a2");
        Method entryZoom = baseMode.getDeclaredMethod("i7");
        Method hasEntryZoom = baseMode.getDeclaredMethod("U3");

        // The presenter already handles requested entry zooms before the camera session starts.
        // Supply a default for that call only, and preserve an explicit incoming zoom.
        XposedBridge.hookMethod(initialZoom, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                param.setObjectExtra("photo.startMode", START_MODE.get());
                Object mode = XposedHelpers.getObjectField(param.thisObject, "mFeatureListener");
                if (Wide21Stop.wideOn() && baseMode.isInstance(mode)
                    && "common".equals(XposedHelpers.callMethod(mode, "getCurrentModeName"))
                    && Boolean.FALSE.equals(XposedHelpers.callMethod(mode, "isFrontCamera"))
                    && Float.valueOf(0f).equals(XposedHelpers.callMethod(mode, "i7"))) {
                    START_MODE.set(mode);
                } else {
                    START_MODE.remove();
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object previous = param.getObjectExtra("photo.startMode");
                if (previous == null) START_MODE.remove();
                else START_MODE.set(previous);
            }
        });
        XposedBridge.hookMethod(entryZoom, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject == START_MODE.get()) param.setResult(PhotoFocalLengths.WIDE_FULL);
            }
        });
        XposedBridge.hookMethod(hasEntryZoom, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject == START_MODE.get()) param.setResult(true);
            }
        });
    }
}
