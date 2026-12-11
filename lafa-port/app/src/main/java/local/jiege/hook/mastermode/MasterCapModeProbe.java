package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * 只读探针：大师模式最后报给 APS 的「捕获模式名」到底是谁、为什么。
 *
 * <p>背景（见 {@code artifacts/master-mode-reverse/master-mode.md} §3.9.14）：X10 Pro Max 的大师走
 * {@code APS_CAPMODE_MASTER}(33) 的混合 RAW 链，lafa 的大师是 {@code APS_CAPMODE_PROFESSIONAL}(7)。
 * 两边 App 字节码相同，分叉在 {@code ApsDataConvert.getApsModeName(modeName, cameraId)}：
 * <pre>
 *   professionalFull 特性支持        → "professionalFull"  (枚举 7)
 *   !isSupportMasterModeV1()        → "master"            (枚举 33)
 *   KEY_SUPPORT_MASTER_MODE_APS_PARALLEL → "master"       (枚举 33)
 *   否则                             → "professional"      (枚举 7)
 * </pre>
 *
 * <p>本类不做任何改写，只把上面四个判断的实际取值打到 LSPosed 日志里。
 * 开关：marker {@code files/jiege/master_capmode_probe}，删掉即完全恢复。
 */
public final class MasterCapModeProbe {
    private static final String TAG = "MasterCapMode";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final int MAX_LINES = 80;

    private static final Set<String> SEEN = new HashSet<>();
    private static int lines;

    private MasterCapModeProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        if (!new File(ROOT, "master_capmode_probe").exists()) return;

        // 1. 模式名 -> capMode 字符串（最终答案）
        Log.guard(TAG, "getApsModeName", () -> {
            Class<?> conv = XposedHelpers.findClass("com.oplus.ocs.camera.consumer.ApsDataConvert", classLoader);
            XposedHelpers.findAndHookMethod(conv, "getApsModeName", String.class, int.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        say("getApsModeName", param.args[0] + " id=" + param.args[1]
                            + " -> " + param.getResult());
                    }
                });
        });

        // 2. 四个版本探针，看这台机器到底支持到哪一档
        for (String name : new String[] {"isSupportMasterModeV0", "isSupportMasterModeV1",
                                         "isSupportMasterModeV20", "isSupportMasterModeV21"}) {
            Log.guard(TAG, name, () -> {
                Class<?> helper = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.producer.info.CameraConfigHelper", classLoader);
                XposedHelpers.findAndHookMethod(helper, name, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        say(name, String.valueOf(param.getResult()));
                    }
                });
            });
        }

        // 3. professionalFull / master 这类特性查询（只记这两个词，避免刷屏）
        Log.guard(TAG, "getSupportCameraFeature", () -> {
            Class<?> algo = XposedHelpers.findClass(
                "com.oplus.ocs.camera.consumer.apsAdapter.config.AlgoSwitchConfig", classLoader);
            XposedHelpers.findAndHookMethod(algo, "getSupportCameraFeature", String.class, int.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        String feature = String.valueOf(param.args[0]);
                        String lower = feature.toLowerCase();
                        if (lower.contains("professional") || lower.contains("master")) {
                            say("getSupportCameraFeature", feature + " id=" + param.args[1]
                                + " -> " + param.getResult());
                        }
                    }
                });
        });

        // 4. 配置读取里名字带 master 的键
        Log.guard(TAG, "getConfigValue(Key)", () -> {
            Class<?> helper = XposedHelpers.findClass(
                "com.oplus.ocs.camera.producer.info.CameraConfigHelper", classLoader);
            XposedHelpers.findAndHookMethod(helper, "getConfigValue",
                "com.oplus.ocs.camera.common.util.CameraConfigBase$Key", Object.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        String key = String.valueOf(param.args[0]);
                        if (key.toLowerCase().contains("master")) {
                            say("getConfigValue", key + " -> " + param.getResult());
                        }
                    }
                });
        });

        Log.i(TAG, "installed (read only)");
    }

    private static void say(String what, String line) {
        synchronized (SEEN) {
            if (lines >= MAX_LINES) return;
            if (!SEEN.add(what + "|" + line)) return;
            lines++;
            Log.i(TAG, what + ": " + line);
        }
    }
}
