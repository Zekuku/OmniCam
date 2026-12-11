package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * 实验（marker {@code master_capmode_config}）：给 {@code AlgoSwitchConfig} 补一份「master」配置。
 *
 * <p>lafa 的 {@code oplus_camera_algo_switch_config} 里没有 {@code "mode":"master"} 这一节（X10 有），
 * 把大师的 APS 捕获模式切成 master(33) 后预览配置取不到、快门被 App 拦。
 *
 * <p>第一版只是把 professional 的条目改名复制（连算法白名单一起抄），实测不够：
 * X10 的 master 白名单里 {@code aps_algo_hybridraw / aps_algo_hdr_transform / aps_algo_dcg_fusion /
 * aps_algo_mfll} 都是 1，而 lafa 的 professional 连这几个键都没有。本版按 X10 的做法新建
 * {@code CaptureConfig}：{@code mAlgos} = professional 的集合 ∪ {hybridraw, hdr_transform,
 * dcg_fusion, mfll}，{@code mbEnable} 沿用；预览配置仍用 professional 的副本（预览管线两边一样）。
 *
 * <p>只改运行期内存，不改文件；删 marker 重启相机即恢复。
 */
public final class MasterCapModeConfig {
    private static final String TAG = "MasterCapConfig";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String ALGO_CONFIG =
        "com.oplus.ocs.camera.consumer.apsAdapter.config.AlgoSwitchConfig";
    /** X10 的 master 捕获配置里为 1、而 lafa 的 professional 没有的算法。 */
    private static final String[] MASTER_EXTRA_ALGOS = {
        "aps_algo_hybridraw", "aps_algo_hdr_transform", "aps_algo_dcg_fusion", "aps_algo_mfll",
        // the photo chain also runs these; fb_hdr_convert in particular is the node that turns the
        // hybridraw result into the Ultra HDR gain-map pair (without it setExtenderFile gets NULL)
        "aps_algo_fb_hdr_convert", "aps_algo_basic_tone", "aps_algo_oplus_segment", "aps_algo_cfr"
    };
    private static boolean done;

    private MasterCapModeConfig() {}

    public static void installCamera(ClassLoader classLoader) {
        if (!new File(ROOT, "master_capmode_config").exists()) return;
        Log.guard(TAG, "master config section", () -> {
            Class<?> algo = XposedHelpers.findClass(ALGO_CONFIG, classLoader);
            XposedHelpers.findAndHookMethod(algo, "parseConfigData", String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    install(algo);
                }
            });
            XposedHelpers.findAndHookMethod(algo, "getPreviewConfig", String.class, int.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!done) install(algo);
                    }
                });
            Log.i(TAG, "installed");
        });
    }

    private static synchronized void install(Class<?> algo) {
        if (done) return;
        try {
            Map<String, Object> preview = map(algo, "sPreviewConfigMap");
            Map<String, Object> capture = map(algo, "sCaptureConfigMap");
            ClassLoader loader = algo.getClassLoader();
            Class<?> captureClass = XposedHelpers.findClass(ALGO_CONFIG + "$CaptureConfig", loader);
            Class<?> previewClass = XposedHelpers.findClass(ALGO_CONFIG + "$PreviewConfig", loader);
            Constructor<?> captureCopy = captureClass.getDeclaredConstructor(captureClass);
            Constructor<?> previewCopy = previewClass.getDeclaredConstructor(previewClass);
            captureCopy.setAccessible(true);
            previewCopy.setAccessible(true);

            int added = 0;
            for (String key : new HashSet<>(capture.keySet())) {
                if (key == null || !key.startsWith("professional@")) continue;
                String alias = key.replace("professional@", "master@");
                Object master = captureCopy.newInstance(capture.get(key));
                Object raw = XposedHelpers.getObjectField(master, "mAlgos");
                Set<String> algos = raw instanceof Set ? new HashSet<>((Set<String>) raw) : new HashSet<String>();
                for (String extra : MASTER_EXTRA_ALGOS) algos.add(extra);
                XposedHelpers.setObjectField(master, "mAlgos", algos);
                capture.put(alias, master);
                added++;
                Log.i(TAG, "capture " + key + " -> " + alias + " algos=" + algos.size());
            }
            for (String key : new HashSet<>(preview.keySet())) {
                if (key == null || !key.startsWith("professional@")) continue;
                String alias = key.replace("professional@", "master@");
                preview.put(alias, previewCopy.newInstance(preview.get(key)));
                added++;
            }
            done = true;
            Log.i(TAG, "added " + added + " entries, preview=" + preview.size() + " capture=" + capture.size());
        } catch (Throwable error) {
            Log.e(TAG, "install failed", error);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Class<?> algo, String name) {
        Object value = XposedHelpers.getStaticObjectField(algo, name);
        return value instanceof Map ? (Map<String, Object>) value : new HashMap<>();
    }
}
