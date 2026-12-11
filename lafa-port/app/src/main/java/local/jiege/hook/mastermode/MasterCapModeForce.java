package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import local.jiege.hook.common.Log;

/**
 * 实验（marker {@code master_capmode_master}）：把「大师」的 APS 捕获模式从 professional(7)
 * 改成 master(33)，看 lafa 的原生会不会走 X10 那条 {@code ALGO_HR_MASTER_*} 混合 RAW 链。
 *
 * <p>只读探针（{@link MasterCapModeProbe}）实测到的分叉在这里（{@code ApsDataConvert.getApsModeName}，
 * Dalvik 分支语义：{@code if-nez} = 非零才跳）：
 * <pre>
 *   if (getSupportCameraFeature("professionalFull", id)) return "professionalFull"; // 7
 *   if (isSupportMasterModeV1())                        return "master";            // 33
 *   if (KEY_SUPPORT_MASTER_MODE_APS_PARALLEL)           return "master";            // 33
 *   return "professional";                                                          // 7
 * </pre>
 * lafa 实测：`professionalFull=false`、`isSupportMasterModeV1=false`、
 * `com.oplus.master.mode.aps.parallel.support=false` → 落到 "professional"。
 * 本类只把 {@code isSupportMasterModeV1()} 答成 true，让它走第二行。
 *
 * <p>不改系统文件、不改配置；删 marker 后重启相机即完全恢复。
 */
public final class MasterCapModeForce {
    private static final String TAG = "MasterCapForce";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static int calls;
    private static int calls10;

    private MasterCapModeForce() {}

    public static void installCamera(ClassLoader classLoader) {
        // 三个开关各自独立：master_capmode_master 只负责「强开大师 V1」，master_name 只改名字，
        // master_10bit 只管 10bit 位。以前这里有个提前 return，把后两个也一起关掉了。
        if (!new File(ROOT, "master_capmode_master").exists()
            && !new File(ROOT, "master_name").exists()
            && !new File(ROOT, "master_10bit").exists()) {
            return;
        }
        // 请求里 `10bits_enable` 来自 CameraRequestTag.mbPhoto10BitsEnable；大师模式下它是 0，
        // 而算法链已经在产出 P010，编码器按 8bit 收就会 `hdrTransformData is NULL`。
        // marker master_10bit 时把这一位也置真。
        // marker master_name: 不碰 isSupportMasterModeV1（那会改 App 的大师 V1 分支，快门会被
        // HSProfessionalCapMode 直接拦下），只在 ApsDataConvert 把 professional 报成 master。
        if (new File(ROOT, "master_name").exists()) {
            Log.guard(TAG, "master name", () -> {
                Class<?> conv = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.consumer.ApsDataConvert", classLoader);
                XposedHelpers.findAndHookMethod(conv, "getApsModeName", String.class, int.class,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            Object result = param.getResult();
                            if ("professional".equals(result)) {
                                param.setResult("master");
                                if (calls10++ < 3) Log.i(TAG, "getApsModeName -> master (name only)");
                            }
                        }
                    });
            });
        }
        {
            Log.guard(TAG, "master 10bit", () -> {
                Class<?> mode = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.producer.mode.ProfessionalMode", classLoader);
                // createRequestTag(..., ConsumerInterface) 返回 CameraRequestTag —— 标记在**返回值**上，
                // 不在参数里（第一版钩错了对象，所以 10bits_enable 一直是 0）。
                XposedHelpers.findAndHookMethod(mode, "createRequestTag", String.class, Object.class,
                    android.os.Handler.class, String.class,
                    "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder",
                    "com.oplus.ocs.camera.ProducerConsumerInterfaceContract$ConsumerInterface",
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            // 每次拍照都重新读 marker，方便不重启相机做 A/B。
                            if (!new File(ROOT, "master_10bit").exists()) return;
                            Object tag = param.getResult();
                            if (tag == null) return;
                            try {
                                XposedHelpers.setBooleanField(tag, "mbPhoto10BitsEnable", true);
                                if (calls10++ < 3) Log.i(TAG, "mbPhoto10BitsEnable -> true");
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            });
        }
        Log.guard(TAG, "isSupportMasterModeV1 -> true", () -> {
            Class<?> helper = XposedHelpers.findClass(
                "com.oplus.ocs.camera.producer.info.CameraConfigHelper", classLoader);
            XposedHelpers.findAndHookMethod(helper, "isSupportMasterModeV1", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    param.setResult(Boolean.TRUE);
                    if (calls++ < 8) Log.i(TAG, "isSupportMasterModeV1 -> true (#" + calls + ")");
                }
            });
        });
    }
}
