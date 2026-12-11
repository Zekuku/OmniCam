package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import local.jiege.hook.common.Log;

/**
 * 实验（marker {@code master_capmode_alias}）：把 {@code AlgoSwitchConfig} 里所有「按模式名」
 * 的查询对 {@code "master"} 回退到 {@code "professional"}。
 *
 * <p>为什么需要：把大师的 APS 捕获模式改成 master(33) 之后（{@link MasterCapModeForce}），
 * 相机报 {@code ApsAdapter, AlgoSwitchConfig: getPreviewConfig, preview config is null}——
 * 因为 lafa 的 {@code oplus_camera_algo_switch_config} **没有 "master" 这一节**（X10 有）。
 * 预览配置取不到，快门就不出片。
 *
 * <p>本类只改「查表用的名字」，不改文件、不改原生决策；配合 marker {@code master_capmode_master}
 * 用来判断：原生走 master(33) 时，lafa 到底能不能出片、出什么。
 */
public final class MasterCapModeAlias {
    private static final String TAG = "MasterCapAlias";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String MASTER = "master";
    private static final String FALLBACK = "professional";
    private static int hits;

    private MasterCapModeAlias() {}

    public static void installCamera(ClassLoader classLoader) {
        if (!new File(ROOT, "master_capmode_alias").exists()) return;
        Log.guard(TAG, "mode alias", () -> {
            Class<?> algo = XposedHelpers.findClass(
                "com.oplus.ocs.camera.consumer.apsAdapter.config.AlgoSwitchConfig", classLoader);
            Class<?> size = Class.forName("android.util.Size", false, classLoader);

            hookMode(algo, "getPreviewConfig", String.class, int.class);
            hookMode(algo, "getPreviewConfig", String.class, int.class,
                size, size, size, boolean.class, boolean.class, boolean.class);
            hookMode(algo, "getPreviewConfig", String.class, int.class,
                size, size, size, boolean.class, boolean.class);
            hookMode(algo, "getCaptureConfig", String.class, int.class);
            hookMode(algo, "getSupportCapturMode", String.class, int.class);
            hookMode(algo, "getSupportPreviewMode", String.class, int.class);
            hookMode(algo, "getSupportPreviewAlgo", String.class, int.class, String.class, String.class);
            hookMode(algo, "getSupportCaptureAlgo", String.class, int.class, String.class);

            Log.i(TAG, "installed, master -> professional");
        });
    }

    private static void hookMode(Class<?> owner, String name, Class<?>... args) throws Throwable {
        Object[] params = new Object[args.length + 1];
        System.arraycopy(args, 0, params, 0, args.length);
        params[args.length] = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length > 0 && MASTER.equals(param.args[0])) {
                    param.args[0] = FALLBACK;
                }
            }
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (hits++ < 40) {
                    Log.i(TAG, name + "(" + (param.args.length > 1 ? param.args[0] + "," + param.args[1] : "")
                        + ") -> " + (param.getResult() == null ? "null" : "ok")
                        + (param.hasThrowable() ? " thrown=" + param.getThrowable() : ""));
                }
            }
        };
        XposedHelpers.findAndHookMethod(owner, name, params);
    }
}
