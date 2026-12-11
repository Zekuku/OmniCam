package local.jiege.hook.mastermode;

import android.hardware.camera2.CaptureRequest;
import android.util.Range;
import android.util.Size;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import local.jiege.hook.common.Log;

/**
 * 实验：让片门全开（4096×3072）也拿到 60fps 的 AE 目标帧率区间。
 *
 * <p>实测背景（{@code artifacts/opengate/README.md}）：
 * <ul>
 *   <li>1080p+60 → 文件 59.67fps；4K(3840×2160)+60 → 文件 60.25fps，说明这台机器的
 *       60fps 通路本身是通的；</li>
 *   <li>片门全开（4096×3072）+60 → 文件 30.01fps，会话里的
 *       {@code android.control.aeTargetFpsRange} 是 {@code [24 30]}。</li>
 * </ul>
 * 也就是说 App 压根没向底层要 60。SDK 里的帧率区间来自
 * {@code CameraCharacteristicsHelper.getStreamFpsRangesMap(cameraType)} 返回的
 * 「操作模式_宽_高 → Range」表（{@code BaseMode.checkSetStreamFpsRange} 查这张表，
 * 查到才 {@code set(CONTROL_AE_TARGET_FPS_RANGE, r)}；查不到就什么都不设，底层退回默认）。
 * 片门全开不是原厂尺寸，表里大概率没有对应条目。
 *
 * <p>本类做两件事，都只在 {@link #TARGET_W}×{@link #TARGET_H} 上生效：
 * <ol>
 *   <li>把表里每个「操作模式」前缀都补一条 {@code <opMode>_4096_3072 = [60,60]}；</li>
 *   <li>兜底：如果查表仍然失败且流尺寸就是 4096×3072，直接在请求参数上写 [60,60]。</li>
 * </ol>
 *
 * <p>不改尺寸、不改传感器模式、不碰 EIS。开关：marker
 * {@code files/jiege/video_open_gate_60}，删掉后重启相机即恢复原厂行为。
 */
public final class VideoOpenGate60 {
    private static final String TAG = "OpenGate60";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/video_open_gate_60");
    private static final int TARGET_W = 4096;
    private static final int TARGET_H = 3072;
    private static final Range<Integer> SIXTY = new Range<>(60, 60);

    /** 表是静态缓存的，拷贝一次就够；记住源对象身份，避免每帧重复拷贝。 */
    private static Object cachedSource;
    private static Map<String, Range<Integer>> cachedResult;
    /** KEY_CONFIGURE_STREAM_SIZE，懒加载，绝不在安装阶段碰相机自己的类初始化。 */
    private static Object streamSizeKey;
    private static boolean streamSizeKeyLooked;
    private static final java.util.Set<String> SAID = new java.util.HashSet<>();

    private VideoOpenGate60() {}

    public static void installCamera(ClassLoader loader) {
        if (!MARKER.exists()) return;

        // 1. 在 fps 区间表里给片门全开补一条 60。
        Log.guard(TAG, "fps map entry", () -> XposedHelpers.findAndHookMethod(
            "com.oplus.ocs.camera.producer.info.CameraCharacteristicsHelper",
            loader, "getStreamFpsRangesMap", String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object source = param.getResult();
                    if (!(source instanceof Map)) return;
                    Map<String, Range<Integer>> injected = inject((Map<?, ?>) source);
                    if (injected != null) param.setResult(injected);
                }
            }));

        // 2. 兜底：查表失败时直接写请求参数。
        Log.guard(TAG, "fps range fallback", () -> XposedHelpers.findAndHookMethod(
            "com.oplus.ocs.camera.producer.mode.BaseMode", loader,
            "checkSetStreamFpsRange",
            XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder", loader),
            String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.getResult())) return;
                    try {
                        Size size = streamSize(param.args[0], loader);
                        if (size == null
                            || size.getWidth() != TARGET_W
                            || size.getHeight() != TARGET_H) return;
                        XposedHelpers.callMethod(param.args[0], "set",
                            CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, SIXTY);
                        once("fallback: set AE target fps range to 60 on " + size);
                    } catch (Throwable error) {
                        once("fallback failed: " + error);
                    }
                }
            }));

        Log.i(TAG, "installed, target " + TARGET_W + "x" + TARGET_H + " @60");
    }

    /**
     * 复制一份表并给每个操作模式前缀补上片门全开的 60fps 条目。
     * 返回 null 表示没东西可补（表为空或拿不到），调用方就保持原值。
     */
    private static synchronized Map<String, Range<Integer>> inject(Map<?, ?> source) {
        if (source == cachedSource) return cachedResult;
        Map<String, Range<Integer>> result = new HashMap<>();
        int added = 0;
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            Object key = entry.getKey();
            Object value = entry.getValue();
            if (!(key instanceof String) || !(value instanceof Range)) continue;
            result.put((String) key, cast(value));
            int cut = ((String) key).indexOf('_');
            if (cut <= 0) continue;
            String wanted = ((String) key).substring(0, cut)
                + "_" + TARGET_W + "_" + TARGET_H;
            if (result.containsKey(wanted)) continue;
            result.put(wanted, SIXTY);
            added++;
        }
        if (result.isEmpty()) {
            cachedSource = source;
            cachedResult = null;
            once("fps map is empty, nothing to extend");
            return null;
        }
        cachedSource = source;
        cachedResult = result;
        once("fps map " + source.size() + " -> " + result.size()
            + " (+" + added + " for " + TARGET_W + "x" + TARGET_H + "): " + result);
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Range<Integer> cast(Object value) {
        return (Range<Integer>) value;
    }

    private static Size streamSize(Object builder, ClassLoader loader) {
        Object key = streamSizeKey(loader);
        if (key == null) return null;
        Object size = XposedHelpers.callMethod(builder, "get", key);
        return size instanceof Size ? (Size) size : null;
    }

    private static synchronized Object streamSizeKey(ClassLoader loader) {
        if (streamSizeKeyLooked) return streamSizeKey;
        streamSizeKeyLooked = true;
        try {
            streamSizeKey = XposedHelpers.getStaticObjectField(
                XposedHelpers.findClass(
                    "com.oplus.ocs.camera.metadata.UConfigureKeys", loader),
                "KEY_CONFIGURE_STREAM_SIZE");
        } catch (Throwable error) {
            once("KEY_CONFIGURE_STREAM_SIZE unavailable: " + error);
        }
        return streamSizeKey;
    }

    /** 同一条只打一次，避免每帧刷屏。 */
    private static synchronized void once(String message) {
        if (!SAID.add(message)) return;
        Log.i(TAG, message);
    }
}
