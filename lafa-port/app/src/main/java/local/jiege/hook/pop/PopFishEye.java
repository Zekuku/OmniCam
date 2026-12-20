package local.jiege.hook.pop;

import java.io.File;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * POP fish-eye config gate (M5 item 5).
 *
 * <p>7.006.424 reads {@code com.oplus.camera.retro.fisheye.enable} through
 * {@code CameraConfig.d(String, boolean, boolean)}. The lafa camera config has no such key, so
 * the stock default false leaves the request off even while POP is open. Answer true for this
 * key only while the camera is actually in {@code retroCamera}, the POP gate is enabled, and the
 * patched Meishe library and base-layer asset are both the expected files. Every other key and
 * mode keeps the stock answer; the stock Creative lenses menu ({@code yq.i0}) already builds
 * None/Fisheye/Soft light, so this hook creates or shows no UI.
 *
 * <p>The same key also drives the first-entry auto-open in {@code wm.q1.tg()}. The user chose
 * manual selection only, so that one read is left false while all of {@code tg()}'s other work
 * runs unchanged. The marker is thread-local because {@code tg()} reads the key synchronously.
 */
public final class PopFishEye {
    private static final String TAG = "PopFishEye";
    private static final String CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String KEY_FISHEYE = "com.oplus.camera.retro.fisheye.enable";
    private static final String MODE = "pa.s0";
    private static final String MODE_IS_RETRO = "F";
    private static final String AUTO_OPEN = "wm.q1";
    private static final String AUTO_OPEN_METHOD = "tg";
    private static final String LAYER = "/odm/etc/camera/meishe_lut/fisheyelayer.rgba.bin";
    private static final long LAYER_SIZE = 2239488L;
    private static final String LAYER_SHA256 =
            "7a7fc1ec7dff0df389ed2869683b37b6d6bc3dc6a53a838102f7dba242aa241b";
    private static final String MSLIB = "/odm/lib64/libmsnativefilter.so";
    private static final long MSLIB_SIZE = 11013552L;
    private static final String MSLIB_SHA256 =
            "9850a76f3d78f4fbd8a0a17ac348d688d7907094eba776f02ed918ddf0ea07ab";

    private static final ThreadLocal<Boolean> AUTO_OPENING = new ThreadLocal<>();
    private static volatile Class<?> modeClass;
    private static volatile boolean logged;
    private static volatile boolean autoOpenLogged;
    private static volatile boolean modeErrorLogged;

    private PopFishEye() {}

    public static void installCamera(ClassLoader classLoader) {
        if (!PopGate.enabled()) {
            Log.i(TAG, "POP off: fish-eye config hook not installed");
            return;
        }
        String missing = assetProblem();
        if (missing != null) {
            Log.i(TAG, "fish-eye not ready: " + missing);
            return;
        }
        try {
            Class<?> configClass = XposedHelpers.findClass(CONFIG, classLoader);
            Method read = XposedHelpers.findMethodExact(configClass, "d",
                    String.class, boolean.class, boolean.class);
            PopFishEye.modeClass = XposedHelpers.findClass(MODE, classLoader);
            XposedHelpers.findMethodExact(PopFishEye.modeClass, MODE_IS_RETRO);
            Class<?> autoClass = XposedHelpers.findClass(AUTO_OPEN, classLoader);
            Method autoOpen = XposedHelpers.findMethodExact(autoClass, AUTO_OPEN_METHOD);

            XposedBridge.hookMethod(autoOpen, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    AUTO_OPENING.set(Boolean.TRUE);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    AUTO_OPENING.remove();
                }
            });
            XposedBridge.hookMethod(read, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length != 3 || !(param.args[0] instanceof String)) return;
                    if (!KEY_FISHEYE.equals(param.args[0])) return;
                    if (Boolean.TRUE.equals(AUTO_OPENING.get())) {
                        // Keep the key false inside the stock auto-open call even if a future config
                        // starts shipping this key as true: the user wants manual selection only.
                        param.setResult(Boolean.FALSE);
                        if (!autoOpenLogged) {
                            autoOpenLogged = true;
                            Log.i(TAG, "first-entry auto-open left off; manual selection only");
                        }
                        return;
                    }
                    if (!PopGate.enabled()) return;
                    if (!inRetroMode()) return;
                    param.setResult(Boolean.TRUE);
                    if (!logged) {
                        logged = true;
                        Log.i(TAG, "CameraConfig.d " + KEY_FISHEYE + "=true (retroCamera)");
                    }
                }
            });
            PopFishEyeCapture.install(classLoader);
            Log.i(TAG, "installed; fish-eye layer and patched library verified");
        } catch (Throwable error) {
            Log.e(TAG, "fish-eye hook unavailable", error);
        }
    }

    private static String assetProblem() {
        if (!matches(LAYER, LAYER_SIZE, LAYER_SHA256)) return "layer missing or wrong";
        if (!matches(MSLIB, MSLIB_SIZE, MSLIB_SHA256)) return "patched library not bound";
        return null;
    }

    /** True only while the camera's current mode is retroCamera. */
    static boolean inRetroMode() {
        Class<?> type = modeClass;
        if (type == null) return false;
        try {
            return Boolean.TRUE.equals(XposedHelpers.callStaticMethod(type, MODE_IS_RETRO));
        } catch (Throwable error) {
            if (!modeErrorLogged) {
                modeErrorLogged = true;
                Log.e(TAG, MODE + "." + MODE_IS_RETRO + " unavailable", error);
            }
            return false;
        }
    }

    private static boolean matches(String path, long size, String expectedSha256) {
        File file = new File(path);
        return file.isFile() && file.length() == size
                && expectedSha256.equalsIgnoreCase(PopReadiness.sha256(file));
    }
}
