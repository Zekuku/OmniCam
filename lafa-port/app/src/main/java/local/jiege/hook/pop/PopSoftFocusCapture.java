package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * POP 去锐化在最终成片上的滤镜节点入口。
 *
 * <p>去锐化滑块非 0 时，相机把 `RETRO_FILTER_SOFT_ENABLE` / `RETRO_FILTER_INTENSITY`
 * preview key 写进拍摄请求；但 POP 基础档的主滤镜名是 `default`，拍照请求的
 * `FILTER_OPEN` 仍为 false。ApsProcessor.getUnInitAlgos 只在 mbFilterOpen 为 true 时
 * 加 `aps_algo_filter`，成片因此没有滤镜节点，libAlgoInterface 也就拿不到
 * `retro_filter_intensity`（预览正常，成片没有软焦）。
 *
 * <p>这里只在去锐化开启时把基础档的拍摄滤镜名换成预览用的同款中性 LUT，并打开
 * 滤镜节点；去锐化归 0 时完全不改请求。真实滤镜保持自己的滤镜名，只确保节点打开。
 */
public final class PopSoftFocusCapture {
    private static final String TAG = "PopSoftFocusCapture";
    private static final String PHOTO_MODE = "com.oplus.ocs.camera.producer.mode.PhotoMode";
    private static final String PREVIEW_BUILDER =
            "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder";
    private static final String CAMERA_TAG =
            "com.oplus.ocs.camera.common.util.CameraRequestTag";
    private static final String BASE_NEUTRAL = "jiege_base_neutral.bin";

    private static volatile boolean loggedBase;
    private static volatile boolean loggedOpen;

    private PopSoftFocusCapture() {}

    public static void installCamera(ClassLoader classLoader) {
        if (!PopGate.enabled()) {
            Log.i(TAG, "POP off: soft focus capture hook not installed");
            return;
        }
        try {
            Class<?> photoMode = XposedHelpers.findClass(PHOTO_MODE, classLoader);
            Class<?> builder = XposedHelpers.findClass(PREVIEW_BUILDER, classLoader);
            Class<?> tagClass = XposedHelpers.findClass(CAMERA_TAG, classLoader);
            XposedHelpers.findAndHookMethod(photoMode, "updateCameraRequestTag", builder, tagClass,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args.length < 2 || param.args[1] == null) return;
                            Object tag = param.args[1];
                            try {
                                boolean soft = XposedHelpers.getBooleanField(
                                        tag, "mRetroFilterSoftEnable");
                                int intensity = XposedHelpers.getIntField(
                                        tag, "mRetroFilterIntensity");
                                if (!soft || intensity == 0) return;
                                String filter = String.valueOf(
                                        XposedHelpers.getObjectField(tag, "mFilterType"));
                                if ("default".equals(filter)) {
                                    XposedHelpers.setObjectField(tag, "mFilterType", BASE_NEUTRAL);
                                    if (!loggedBase) {
                                        loggedBase = true;
                                        Log.i(TAG, "capture base filter -> " + BASE_NEUTRAL);
                                    }
                                }
                                if (!XposedHelpers.getBooleanField(tag, "mbFilterOpen")) {
                                    XposedHelpers.setBooleanField(tag, "mbFilterOpen", true);
                                    if (!loggedOpen) {
                                        loggedOpen = true;
                                        Log.i(TAG, "capture filter node opened for soft focus");
                                    }
                                }
                            } catch (Throwable error) {
                                Log.e(TAG, "capture tag update", error);
                            }
                        }
                    });
            Log.i(TAG, "installed");
        } catch (Throwable error) {
            Log.e(TAG, "install", error);
        }
    }
}
