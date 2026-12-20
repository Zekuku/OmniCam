package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * POP fish-eye capture handoff.
 *
 * <p>Preview carries fish-eye through the app's filter SDK ({@code retro_ccd_fisheye_open}); the
 * still APS metadata uses {@code retro_fish_eye_enable}. The SDK already fills that boolean on
 * 7.006.424, so the live-preview fallback here is only a safety net for paths that omit it.
 *
 * <p>The actual still break is the APS V1 filter route: with POP 基础 its filter type is empty
 * and {@code OCamFilterMeishe::doFilterProcess} returns before Meishe asks for fish-eye. Opening
 * the same neutral table that the base look already uses makes the filter node run, while real
 * film types are left untouched. The patched Meishe renderer then receives Fish Eye Enable from
 * the APS V1 native hook.
 */
final class PopFishEyeCapture {
    private static final String TAG = "PopFishEye";
    private static final String PREVIEW_REQUEST =
            "com.oplus.camera.filter.texturepreview.TexturePreviewRequest";
    private static final String FILTER_SDK = "com.oplus.camera.filter.ipu.IpuFilterSdk";
    private static final String PHOTO_MODE = "com.oplus.ocs.camera.producer.mode.PhotoMode";
    private static final String PREVIEW_BUILDER =
            "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder";
    private static final String SDK = "com.oplus.ocs.camera.";

    private static volatile boolean previewOpen;
    private static volatile boolean metaErrorLogged;
    private static volatile boolean filterErrorLogged;

    private PopFishEyeCapture() {}

    static void install(ClassLoader classLoader) {
        boolean previewHook = hookPreview(PREVIEW_REQUEST, classLoader);
        if (!previewHook) previewHook = hookPreview(FILTER_SDK, classLoader);
        if (!previewHook) {
            Log.i(TAG, "capture fish unavailable: no preview setter hook");
        }
        boolean filterHook = hookBaseFilter(classLoader);
        try {
            Class<?> processor = XposedHelpers.findClass(SDK + "consumer.ApsProcessor", classLoader);
            Class<?> tagClass = XposedHelpers.findClass(SDK + "common.util.CameraRequestTag", classLoader);
            Class<?> keys = XposedHelpers.findClass(SDK + "common.util.ParameterKeys", classLoader);
            final Object key = XposedHelpers.getStaticObjectField(keys, "KEY_RETRO_FISH_EYE_ENABLE");
            XposedBridge.hookAllMethods(processor, "createMetaItemInfo", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) return;
                    Object meta = param.getResult();
                    if (meta == null) return;
                    Object tag = null;
                    for (Object arg : param.args) {
                        if (tagClass.isInstance(arg)) {
                            tag = arg;
                            break;
                        }
                    }
                    String mode = tagMode(tag);
                    boolean currentRetro = PopFishEye.inRetroMode();
                    boolean retro = currentRetro
                            || (mode != null && mode.toLowerCase().contains("retro"));
                    if (!retro) return;
                    try {
                        Object before = null;
                        try {
                            before = XposedHelpers.callMethod(meta, "get", key);
                        } catch (Throwable ignored) {
                        }
                        if (!previewOpen) return;
                        if (Boolean.TRUE.equals(before)) return;
                        XposedHelpers.callMethod(meta, "setParameter", key, Boolean.TRUE);
                    } catch (Throwable error) {
                        if (!metaErrorLogged) {
                            metaErrorLogged = true;
                            Log.e(TAG, "capture fish meta write failed", error);
                        }
                    }
                }
            });
            Log.i(TAG, "capture fish hook installed (preview hook=" + previewHook
                    + ", filter hook=" + filterHook + ")");
        } catch (Throwable error) {
            Log.e(TAG, "capture fish hook unavailable", error);
        }
    }

    /** Opens the POP 基础 filter node so the V1 filter path can receive fish-eye. */
    private static boolean hookBaseFilter(ClassLoader classLoader) {
        try {
            Class<?> photoMode = XposedHelpers.findClass(PHOTO_MODE, classLoader);
            Class<?> builder = XposedHelpers.findClass(PREVIEW_BUILDER, classLoader);
            Class<?> tagClass = XposedHelpers.findClass(SDK + "common.util.CameraRequestTag", classLoader);
            XposedHelpers.findAndHookMethod(photoMode, "updateCameraRequestTag", builder, tagClass,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args.length < 2 || param.args[1] == null) return;
                            Object tag = param.args[1];
                            try {
                                boolean fish = XposedHelpers.getBooleanField(
                                        tag, "mRetroFilterFishEyeEnable");
                                if (!fish) return;
                                if (!PopGate.enabled() || !PopFishEye.inRetroMode()) return;
                                Object raw = XposedHelpers.getObjectField(tag, "mFilterType");
                                String filter = raw == null ? "" : String.valueOf(raw);
                                boolean base = filter.isEmpty()
                                        || PopBaseFilterPlan.TYPE_NONE.equals(filter)
                                        || PopBaseFilterPlan.NEUTRAL.equals(filter);
                                if (!base) return;
                                if (!PopBaseFilterPlan.NEUTRAL.equals(filter)) {
                                    XposedHelpers.setObjectField(tag, "mFilterType",
                                            PopBaseFilterPlan.NEUTRAL);
                                }
                                if (!XposedHelpers.getBooleanField(tag, "mbFilterOpen")) {
                                    XposedHelpers.setBooleanField(tag, "mbFilterOpen", true);
                                }
                            } catch (Throwable error) {
                                if (!filterErrorLogged) {
                                    filterErrorLogged = true;
                                    Log.e(TAG, "capture fish base filter", error);
                                }
                            }
                        }
                    });
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "capture fish base filter hook unavailable", error);
            return false;
        }
    }

    private static boolean hookPreview(String className, ClassLoader classLoader) {
        try {
            XposedHelpers.findAndHookMethod(className, classLoader, "setRetroFishEyeOpen",
                    boolean.class, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable() || param.args.length != 1
                                    || !(param.args[0] instanceof Boolean)) return;
                            boolean on = (Boolean) param.args[0];
                            previewOpen = on;
                        }
                    });
            return true;
        } catch (Throwable error) {
            Log.i(TAG, "preview fish state hook unavailable: " + className);
            return false;
        }
    }

    private static String tagMode(Object tag) {
        if (tag == null) return null;
        try {
            Object value = XposedHelpers.getObjectField(tag, "mCaptureMode");
            return value instanceof String ? (String) value : null;
        } catch (Throwable error) {
            return null;
        }
    }
}
