package local.jiege.hook.mastermode;

import android.hardware.camera2.CaptureRequest;
import android.util.Range;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * 只读探针：录像模式的 AE 目标帧率区间是怎么定下来的。
 *
 * <p>实测（{@code artifacts/opengate/README.md}）：1080p+60 → 59.67fps、4K+60 → 60.25fps、
 * 片门全开（4096×3072）+60 → 30.01fps。给 fps 区间表补 4096×3072 条目**无效**，
 * 说明录像不走 {@code checkSetStreamFpsRange}。
 *
 * <p>字节码里真正的决策点是
 * {@code com.oplus.ocs.camera.producer.mode.VideoMode.updateFpsRangeByVideoType(Parameter,
 * PreviewParameter$Builder, String)}：
 * <pre>
 *   查到表 → 直接用表里的区间
 *   否则   → updateCurrentFps(videoType) 按 VIDEO_FPS 配置定 mCurrentFps
 *          → mConfigFpsRange = [mCurrentFps, mCurrentFps]
 *          → 平台钩子 getFpsRangeByVideoType(...)（qcom 恒返回 null）
 *          → 水印高帧率分支可能把上界压到 30
 *          → builder.set(CONTROL_AE_TARGET_FPS_RANGE, mConfigFpsRange)
 * </pre>
 * 本类只读，把这几个变量在 4K60 与片门全开60 两种情况下都打出来，差别就是答案。
 *
 * <p>开关：marker {@code files/jiege/video_fps_probe}。只 hook SDK 自己的类，
 * 不碰相机 App 的类初始化（上一版探针就是因为碰了才把相机卡黑屏）。
 */
public final class VideoFpsProbe {
    private static final String TAG = "FpsProbe";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/video_fps_probe");
    private static final int MAX_LINES = 120;
    private static final Set<String> SEEN = new HashSet<>();
    private static int lines;
    private static Object streamSizeKey;

    private VideoFpsProbe() {}

    public static void installCamera(ClassLoader loader) {
        if (!MARKER.exists()) return;

        // 1. 决策点本体：进/出各打一次当前状态
        Log.guard(TAG, "updateFpsRangeByVideoType", () -> XposedHelpers.findAndHookMethod(
            "com.oplus.ocs.camera.producer.mode.VideoMode", loader,
            "updateFpsRangeByVideoType",
            XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.parameter.Parameter", loader),
            XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder", loader),
            String.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    say("videoType", String.valueOf(param.args[2])
                        + " currentFps=" + field(param.thisObject, "mCurrentFps")
                        + " rangeBefore=" + field(param.thisObject, "mConfigFpsRange"));
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    say("decided", "videoType=" + param.args[2]
                        + " -> " + param.getResult()
                        + " currentFps=" + field(param.thisObject, "mCurrentFps")
                        + " range=" + field(param.thisObject, "mConfigFpsRange")
                        + " videoFps=" + configure(param.args[0], loader));
                }
            }));

        // 2. 查表那一支（看看视频流尺寸到底是什么、表里有没有）
        Log.guard(TAG, "checkSetStreamFpsRange", () -> XposedHelpers.findAndHookMethod(
            "com.oplus.ocs.camera.producer.mode.BaseMode", loader,
            "checkSetStreamFpsRange",
            XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder", loader),
            String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object size = null;
                    try {
                        Object key = streamSizeKey(loader);
                        if (key != null) size = XposedHelpers.callMethod(param.args[0], "get", key);
                    } catch (Throwable ignored) {
                        // 拿不到尺寸就只报结果
                    }
                    say("checkSetStreamFpsRange", param.args[1] + " size=" + size
                        + " -> " + param.getResult());
                }
            }));

        // 3. 最终写进请求的那个区间
        Log.guard(TAG, "request fps range", () -> XposedHelpers.findAndHookMethod(
            XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder", loader),
            "set", CaptureRequest.Key.class, Object.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args[0] != CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE) return;
                    Object value = param.args[1];
                    String text = value instanceof Range
                        ? ((Range<?>) value).getLower() + "-" + ((Range<?>) value).getUpper()
                        : String.valueOf(value);
                    say("request.fps", text);
                }
            }));

        // 4. mCurrentFps 从哪来
        Log.guard(TAG, "updateCurrentFps", () -> XposedHelpers.findAndHookMethod(
            "com.oplus.ocs.camera.producer.mode.VideoMode", loader, "updateCurrentFps",
            String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    say("updateCurrentFps", param.args[0] + " -> currentFps="
                        + field(param.thisObject, "mCurrentFps"));
                }
            }));

        Log.i(TAG, "installed (read only)");
    }

    private static Object streamSizeKey(ClassLoader loader) {
        if (streamSizeKey == null) {
            streamSizeKey = XposedHelpers.getStaticObjectField(
                XposedHelpers.findClass(
                    "com.oplus.ocs.camera.metadata.UConfigureKeys", loader),
                "KEY_CONFIGURE_STREAM_SIZE");
        }
        return streamSizeKey;
    }

    /** 把配置里的 VIDEO_FPS / VIDEO_SIZE 一起打出来，省得来回猜。 */
    private static String configure(Object parameter, ClassLoader loader) {
        if (parameter == null) return "null";
        StringBuilder text = new StringBuilder();
        for (String name : new String[] {"VIDEO_FPS", "VIDEO_SIZE"}) {
            try {
                Object key = XposedHelpers.getStaticObjectField(
                    XposedHelpers.findClass(
                        "com.oplus.ocs.camera.metadata.UConfigureKeys", loader), name);
                text.append(name).append('=').append(XposedHelpers.callMethod(parameter, "get", key))
                    .append(' ');
            } catch (Throwable error) {
                text.append(name).append("=<").append(error.getClass().getSimpleName()).append("> ");
            }
        }
        return text.toString().trim();
    }

    private static String field(Object target, String name) {
        if (target == null) return "null";
        try {
            return String.valueOf(XposedHelpers.getObjectField(target, name));
        } catch (Throwable error) {
            return "<" + error.getClass().getSimpleName() + ">";
        }
    }

    private static void say(String what, String line) {
        if (lines >= MAX_LINES) return;
        synchronized (SEEN) {
            if (lines >= MAX_LINES) return;
            if (!SEEN.add(what + "|" + line)) return;
            lines++;
            Log.i(TAG, what + ": " + line);
        }
    }
}
