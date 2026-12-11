package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * POP beauty entry experiment. The marker gates installation, so disabled sessions install no
 * preview hooks. Keeps the vendor retro key tables and state values unchanged. In particular,
 * tiny-screen and custom-back-camera tables do not support retro on this firmware and must not
 * be enabled by the entry experiment. No capture algorithm switches are overridden.
 *
 * Pending device acceptance of retro storage and capture output before enabling by default.
 */
public final class PopBeautyProbe {
    private static final String TAG = "PopBeauty";
    private static final Set<Class<?>> HOOKED = Collections.synchronizedSet(new HashSet<>());
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File ENTRY_MARKER = new File(ROOT, "pop_beauty_force_support");
    /** Read-only front POP request probe; disabled unless this marker exists. */
    private static final File FRONT_PROBE = new File(ROOT, "pop_beauty_front_probe");
    private static String lastFrontState;

    private PopBeautyProbe() {}

    public static void installCamera(ClassLoader loader) {
        if (!ENTRY_MARKER.exists()) return;
        Class<?> base = XposedHelpers.findClass("com.oplus.camera.module.BaseMode", loader);
        XposedBridge.hookAllConstructors(base, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                for (Class<?> type = param.thisObject.getClass(); type != null;
                        type = type.getSuperclass()) {
                    if (HOOKED.add(type)) hookSupport(type);
                    if (type == base) break;
                }
            }
        });
        installFrontRequestProbe(loader);
        Log.i(TAG, "retro entry enabled; vendor retro storage retained; capture algorithms unchanged");
    }

    /**
     * Reads the exact request object consumed by preview/APS. It writes no parameter: the marker
     * only reports what the original mode left behind, for the rear and the front camera alike, so
     * the two can be compared on the same build.
     */
    private static void installFrontRequestProbe(ClassLoader loader) {
        Class<?> base = XposedHelpers.findClass("com.oplus.ocs.camera.producer.mode.BaseMode", loader);
        XposedBridge.hookAllMethods(base, "updatePreviewRequestTag", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!FRONT_PROBE.exists() || param.args.length < 2 || param.args[1] == null) return;
                Object tag = param.args[1];
                try {
                    Object mode = XposedHelpers.getObjectField(tag, "mCaptureMode");
                    if (!(mode instanceof String) || !((String) mode).contains("retro")) return;
                    int camera = XposedHelpers.getIntField(tag, "mRearFrontCameraId");
                    boolean open = XposedHelpers.getBooleanField(tag, "mbFaceBeautyOpen");
                    Object params = XposedHelpers.getObjectField(tag, "mFaceBeautyParam");
                    int previewLevel = XposedHelpers.getIntField(tag, "mPreviewFaceBeautyLevel");
                    int count = params instanceof int[] ? ((int[]) params).length : -1;
                    String side = camera == 0 ? "rear" : "front";
                    String state = side + " POP request beauty=" + open + " params=" + count
                        + " level=" + previewLevel;
                    String key = side + "|" + state;
                    if (!key.equals(lastFrontState)) {
                        lastFrontState = key;
                        Log.i(TAG, state);
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "POP request probe unavailable", error);
                }
            }
        });
        Log.i(TAG, "front POP request probe installed (marker=" + FRONT_PROBE.exists() + ")");
    }

    private static void hookSupport(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            if (!method.getName().equals("getSupportFunction")) continue;
            Class<?>[] args = method.getParameterTypes();
            if (args.length != 1 || args[0] != String.class || method.getReturnType() != boolean.class) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    String key = String.valueOf(param.args[0]);
                    Boolean answer;
                    switch (key) {
                        case "func_face_beauty_process":
                        case "func_face_beauty_common":
                        case "func_face_beauty_custom":
                        case "key_support_makeup":
                            answer = Boolean.TRUE;
                            break;
                        case "func_face_beauty_tiny_screen_process":
                        case "func_face_beauty_custom_back_camera":
                            answer = Boolean.FALSE;
                            break;
                        default:
                            return;
                    }
                    if ("retroCamera".equals(XposedHelpers.callMethod(param.thisObject, "getCurrentModeName"))) {
                        param.setResult(answer);
                    }
                }
            });
        }
    }
}
