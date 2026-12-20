package local.jiege.hook.guard;

import android.system.Os;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Diagnostics;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * The camera without the module's /odm files: KernelSU 卸载模块 for the camera, enforced for every
 * app when Zygisk Next's denylist is on. The camera then reads its stock configs and never builds
 * the GR / POP mode UI; entering those modes crashes or hangs (RetroCameraUIContainer.showUIInternal).
 * ModuleEntry installs no features then, and this guard keeps the camera out of GR / POP.
 */
public final class UnmountedGuard {
    private static final String TAG = "UnmountedGuard";
    /**
     * Every path here is bind-mounted from /data by the KSU module (module/lafa_look/bin/*.sh), so it
     * sits on another device than its own directory. Any one of them means this process sees the
     * module's /odm files; that is what the guard is about, not which feature is on.
     *
     * Round 85: the single path this used to check (the feature protobuf) is only mounted while
     * POP / HP / SAT is on, so a stock-config camera - or one after 一键还原 - looked "unmounted"
     * and every feature was skipped. Checking the whole set keeps the guard for the real case.
     */
    private static final String[] MOUNTED_FROM_DATA = {
        "/odm/etc/camera/meishe_lut",                                 // bin/mslut.sh, every boot
        "/odm/etc/camera/config/camera_unit_config",                   // bin/master_sat.sh, every boot
        "/odm/etc/camera/config/camera_unit_feature_config.protobuf",  // bin/master_sat.sh
        "/odm/etc/camera/basictone/lmt/LMTLut0",                       // master tables
        "/odm/etc/camera/basictone/lmt/Photo/Sensor0/LMTLut0",         // the selected look
        "/odm/etc/camera/basictone",                                   // POP
    };

    private static volatile Object modeKey;
    private static volatile boolean logged;

    private UnmountedGuard() {}

    public static boolean filesMounted() {
        for (String path : MOUNTED_FROM_DATA) {
            try {
                String dir = path.substring(0, path.lastIndexOf('/'));
                if (Os.stat(path).st_dev != Os.stat(dir).st_dev) return true;
            } catch (Exception ignored) {
                // Missing path or no stat permission: not evidence either way, try the next one.
            }
        }
        return false;
    }

    /**
     * The gallery's module filters read the module's LUT files; with the module files unmounted the
     * filter list would point at missing LUTs, so the gallery filter hook stays off. The palette
     * editor itself is the ROM's native one and is not affected.
     */
    public static void installGallery() {
        Diagnostics.setFilesMounted(false);
        Log.i(TAG, "module files not mounted in the gallery process, features off");
    }

    public static void installCamera(ClassLoader classLoader) {
        Diagnostics.setFilesMounted(false);
        Log.i(TAG, "module files not mounted in the camera process, features off");
        Log.guard(TAG, "photo mode in place of GR / POP", () -> install(classLoader));
    }

    /**
     * Every read of the camera mode (also the early ones before the activity, which reopen the
     * remembered mode) answers the photo mode in place of GR / POP.
     */
    private static void install(ClassLoader classLoader) {
        Symbols symbols = Symbols.get();
        XC_MethodHook photoMode = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object mode = param.getResult();
                if (!"gr".equals(mode) && !"retroCamera".equals(mode)) return;
                try {
                    if (modeKey == null) modeKey = DataStore.key(symbols, "Keys.cameraMode", "pref_camera_mode_key");
                } catch (Throwable error) {
                    Log.e(TAG, "camera mode key unavailable", error);
                    return;
                }
                if (param.args[0] != modeKey) return;
                param.setResult("common");
                if (!logged) Log.i(TAG, "camera mode " + mode + " -> common");
                logged = true;
            }
        };
        XposedBridge.hookMethod(symbols.method("DataManager.get"), photoMode);
        XposedBridge.hookMethod(symbols.method("DataManager.getOr"), photoMode);
    }
}
