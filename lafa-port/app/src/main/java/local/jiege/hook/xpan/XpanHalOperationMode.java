package local.jiege.hook.xpan;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import local.jiege.hook.common.Log;

/**
 * XPAN 真 50MP 偏紫修复（第 30 轮定位）：把交给 HAL 的会话操作模式从 0x80AC 换成主摄拍照的 0x8001。
 *
 * <p>第 30 轮实测：同一场景、同一四帧真 60 采集（Case 68）下，只改
 * {@code SessionConfiguration} 的 sessionType（HAL 侧即 {@code camera3_stream_configuration.operation_mode}）
 * 就足以让 RAW 暗部 R/G、B/G 相对哈苏 60 的差从 +0.038/+0.041 收到 +0.003/+0.002，成片暗部差从
 * +0.36/−0.28 收到 +0.002/−0.014；只改应用层配置参数（{@code com.oplus.configure.operation.mode}）
 * 无效，帧标签仍是 32940。lafa 的 HAL 没有 Muse 那套 XPAN 标定，用 0x80AC 会走到与拍照不同的
 * 采集标定，所以移植期满幅 RAW 采集沿用本机拍照档的操作模式。
 *
 * <p>只在 XPAN 真 50MP 路径（marker {@code xpan_limits} 且当前模式为 xpan_mode）自动生效；
 * marker {@code xpan_opmode_sess} 可单独强制，用于对照实验。默认 63 路线不受影响。
 */
final class XpanHalOperationMode {
    private static final String TAG = "XpanOpMode";
    private static final File SESS = new File(
        "/data/user/0/com.oplus.camera/files/jiege/xpan_opmode_sess");
    /** The switch's threshold file: only the XPAN true-50MP path needs the photo usecase. */
    private static final File LIMITS = new File(
        "/data/user/0/com.oplus.camera/files/jiege/xpan_limits");
    private static final int XPAN_SESSION_TYPE = 0x80AC;
    private static final int PHOTO_SESSION_TYPE = 0x8001;

    private XpanHalOperationMode() {}

    static void install(ClassLoader loader) {
        Log.i(TAG, "session type probe armed marker=" + SESS.isFile()
            + " xpan60=" + LIMITS.isFile());
        Log.guard(TAG, "session type", () -> XposedHelpers.findAndHookConstructor(
            "android.hardware.camera2.params.SessionConfiguration", loader,
            int.class, java.util.List.class, java.util.concurrent.Executor.class,
            "android.hardware.camera2.CameraCaptureSession$StateCallback",
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length < 1) return;
                    boolean xpan60 = LIMITS.isFile()
                        && "xpan_mode".equals(XpanRawPipeline.currentModeName);
                    if (!SESS.isFile() && !xpan60) return;
                    Object type = param.args[0];
                    if (!(type instanceof Integer) || (Integer) type != XPAN_SESSION_TYPE) return;
                    param.args[0] = PHOTO_SESSION_TYPE;
                    Log.i(TAG, "sessionType 0x80AC -> 0x8001 (marker=" + SESS.isFile()
                        + " xpan60=" + xpan60 + ")");
                }
            }));
    }
}