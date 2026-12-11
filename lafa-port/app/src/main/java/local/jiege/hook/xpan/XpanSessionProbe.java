package local.jiege.hook.xpan;

import android.util.Size;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/** Temporary XPAN preview A/B probe. */
final class XpanSessionProbe {
    private static final String TAG = "XpanSessionProbe";
    private static final String CONFIG = "com.oplus.ocs.camera.CameraDeviceConfig";
    private static final ThreadLocal<List<String>> outputs = new ThreadLocal<>();

    static void install(ClassLoader loader) {
        if (!new File("/data/user/0/com.oplus.camera/files/jiege/xpan_session_probe").isFile()) return;
        boolean version3 = new File("/data/user/0/com.oplus.camera/files/jiege/xpan_version3").isFile();
        Class<?> version = XposedHelpers.findClass("sl.b", loader);
        for (String kind : new String[]{"PreviewConfig", "PictureConfig"}) {
            Class<?> type = XposedHelpers.findClass(CONFIG + "$" + kind, loader);
            XposedHelpers.findAndHookConstructor(type, String.class, Size.class, int.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    List<String> session = outputs.get();
                    if (session != null && !param.hasThrowable()) {
                        session.add(kind + " camera=" + param.args[0] + " size=" + param.args[1]
                            + " format=" + param.args[2]);
                    }
                }
            });
        }
        XposedHelpers.findAndHookMethod("bn.h", loader, "r", boolean.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Object manager = XposedHelpers.getObjectField(param.thisObject, "B");
                Object mode = XposedHelpers.getObjectField(manager, "a");
                if (!"xpan".equals(XposedHelpers.callMethod(mode, "i"))) return;
                param.setObjectExtra(TAG, outputs.get());
                param.setObjectExtra(TAG + "active", Boolean.TRUE);
                outputs.set(new ArrayList<>());
                Log.i(TAG, "XPAN version=" + XposedHelpers.callStaticMethod(version, "b"));
            }
            @SuppressWarnings("unchecked")
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!Boolean.TRUE.equals(param.getObjectExtra(TAG + "active"))) return;
                List<String> session = outputs.get();
                List<String> previous = (List<String>) param.getObjectExtra(TAG);
                if (previous == null) outputs.remove(); else outputs.set(previous);
                Log.i(TAG, "XPAN session outputs=" + session + " exception=" + param.hasThrowable());
            }
        });
        Class<?> xpanMode = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.producer.mode.XpanMode", loader);
        if (xpanMode != null) {
            XposedHelpers.findAndHookMethod(xpanMode, "getSurfaceUseCase",
                String.class, boolean.class, Float.class, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        Log.i(TAG, "XpanMode.getSurfaceUseCase camera=" + param.args[0]
                            + " result=" + param.getResult());
                    }
                });
        }
        if (version3) {
            XposedHelpers.findAndHookMethod(version, "b", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!param.hasThrowable()) param.setResult(3);
                }
            });
        }
        Log.i(TAG, "armed version3=" + version3);
    }
}
