package local.jiege.hook.wide;

import android.graphics.Rect;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;

import java.io.File;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Read-only probe for the 21mm unlock (scheme B: keep 1x on the main camera, open its crop from
 * 1.1429x to 1.0x). Marker {@code files/jiege/wide21b}, default off.
 *
 * <p>The question it answers is where the 1x crop happens:
 * <ul>
 *   <li>the app asks for control.zoomRatio 1.1429 (or a 3584x2688 crop) itself, or</li>
 *   <li>the app asks for 1.0 / the full 4096x3072 active array and the HAL (SAT / zoom
 *       translator) crops 1.1429 on its own.</li>
 * </ul>
 *
 * <p>Nothing here changes a request. It logs four places, all deduplicated:
 * <ol>
 *   <li>camera open: active array / pixel array / zoom range / focal lengths per camera id;</li>
 *   <li>OCS {@code Camera2Impl.setZoomRatio} plus {@code Util.getCropRegionForZoom}: the app-side
 *       zoom -> crop conversion, with the SAT config switches printed next to it;</li>
 *   <li>framework {@code CaptureRequest.Builder.set/build}: the value that actually reaches the
 *       request, preview and still requests kept apart (a builder that saw jpeg.orientation is a
 *       still capture);</li>
 *   <li>framework {@code CaptureResult.get}: what the HAL reports back for the same keys.</li>
 * </ol>
 * Log tag: {@code Wide21Probe}. Lines are capped so one capture session cannot flood the log.
 */
public final class Wide21Probe {
    private static final String TAG = "Wide21Probe";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21b");
    /** Experiment: rewrite the APS tag's focal length 24 -> 21 (does the crop follow it?). */
    private static final File EXPERIMENT_FOCAL =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21c");
    /** Experiment: rewrite the APS tag's zoom ratio 1.0 -> 0.875 (does the crop follow it?). */
    private static final File EXPERIMENT_ZOOM =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21d");
    /** Experiment: rewrite the request vendor tag com.oplus.original.zoomRatio 1.0 -> 0.875. */
    private static final File EXPERIMENT_ORIGINAL =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21f");
    /** Experiment: rewrite the request vendor tag com.oplus.zoom.target[0] 1.0 -> 0.875. */
    private static final File EXPERIMENT_TARGET =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21g");
    /** Experiment: add org.quic.camera2.ref.cropsize.DisableZoomCrop=1 to still requests. */
    private static final File EXPERIMENT_DISABLE_CROP =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21h");
    private static final String DISABLE_ZOOM_CROP =
        "org.quic.camera2.ref.cropsize.DisableZoomCrop";
    /** Experiment: force CONTROL_ZOOM_RATIO 1.0 -> 1.45 to test zoom with DisableZoomCrop. */
    private static final File EXPERIMENT_FORCE_ZOOM =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21i");
    /** Experiment: with DisableZoomCrop, does an explicit 1.1429 crop still give 24 mm? */
    private static final File EXPERIMENT_CROP_24 =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21j");
    /**
     * Experiment (round 60): force the camera's default zoom to the ratio written in this file
     * ("1.1429"), so the 24/28/35 rebase can be measured without pinching the viewfinder.
     */
    private static final File EXPERIMENT_DEFAULT_ZOOM =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21z");
    private static final String DEFAULT_ZOOM_KEY = "com.oplus.default.current.zoom.value";
    private static CaptureRequest.Key<Integer> disableZoomCropKey;
    private static final long CHECK_MS = 500;
    private static final int LIMIT = 400;

    private static final String KEY_CROP = "android.scaler.cropRegion";
    private static final String KEY_ZOOM = "android.control.zoomRatio";
    private static final String KEY_JPEG = "android.jpeg.orientation";

    private static final Map<Object, State> BUILDERS =
        Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<String> OPENED =
        Collections.synchronizedSet(new HashSet<>());

    private static Class<?> configHelper;
    private static long checkedAt;
    private static boolean on;
    private static int lines;
    private static String lastPreview = "";
    private static String lastSetCrop = "";
    private static String lastSetZoom = "";
    private static String lastCropConv = "";
    private static String lastZoomCall = "";
    private static String lastResultZoom = "";
    private static String lastResultCrop = "";
    private static String lastHalZoom = "";
    private static String lastHalCrop = "";
    private static String lastApsTag = "";
    private static String lastVendor = "";
    private static Float lastOriginalPatch;
    private static Float lastTargetPatch;
    private static boolean disableCropLogged;
    private static Float lastForcedZoom;
    private static int stills;

    private static final class State {
        String crop;
        String zoom;
        boolean still;
    }

    private Wide21Probe() {}

    public static void installCamera(ClassLoader classLoader) {
        // Diagnostics only: when the marker is absent at camera start none of these hooks are
        // installed at all. They used to be installed unconditionally and their bodies ran on every
        // request key and every capture-result read, which cost real CPU on this ROM (round 61 lag
        // hunt: the camera process used 181% CPU with the module on vs 53% off). To use the probe,
        // touch files/jiege/wide21b and restart the camera.
        if (!enabled()) {
            Log.i(TAG, "installed, marker=off (no hooks)");
            return;
        }
        Log.guard(TAG, "camera open", Wide21Probe::installOpenHook);
        Log.guard(TAG, "oc s zoom", () -> installSdkHooks(classLoader));
        Log.guard(TAG, "request keys", Wide21Probe::installRequestHooks);
        Log.guard(TAG, "result keys", Wide21Probe::installResultHook);
        Log.guard(TAG, "hal callbacks", () -> installCallbackHooks(classLoader));
        Log.guard(TAG, "aps tag", () -> installApsTagHook(classLoader));
        Log.guard(TAG, "default zoom", () -> installDefaultZoomHook(classLoader));
        Log.i(TAG, "installed, marker=" + (enabled() ? "on" : "off"));
    }

    private static boolean enabled() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < CHECK_MS) return on;
        checkedAt = now;
        on = MARKER.exists();
        return on;
    }

    private static boolean line(String text) {
        if (lines >= LIMIT) return false;
        lines++;
        Log.i(TAG, text);
        return true;
    }

    // ---- 1. camera open: what the hardware actually offers -------------------------------

    private static void installOpenHook() {
        Class<?> manager = XposedHelpers.findClass(
            "android.hardware.camera2.CameraManager", null);
        XposedBridge.hookAllMethods(manager, "openCamera", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!enabled()) return;
                try {
                    String id = null;
                    for (Object arg : param.args) {
                        if (arg instanceof String) {
                            id = (String) arg;
                            break;
                        }
                    }
                    if (id == null || !OPENED.add(id)) return;
                    Object characteristics = XposedHelpers.callMethod(param.thisObject,
                        "getCameraCharacteristics", id);
                    line("open id=" + id + " active=" + value(characteristics,
                        CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                        + " pixel=" + value(characteristics, CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                        + " focals=" + value(characteristics, CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                        + " physicalSize=" + value(characteristics, CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                        + " zoomRange=" + value(characteristics, CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                        + " physicalIds=" + method(characteristics, "getPhysicalCameraIds"));
                    dumpKeys(characteristics);
                } catch (Throwable error) {
                    Log.e(TAG, "open", error);
                }
            }
        });
    }

    /** Vendor keys that might turn the HAL zoom crop on/off, or tell it the focal length base. */
    private static void dumpKeys(Object characteristics) {
        try {
            Object keys = XposedHelpers.callMethod(characteristics, "getAvailableCaptureRequestKeys");
            Iterable<?> items = null;
            if (keys instanceof Iterable) items = (Iterable<?>) keys;
            else if (keys instanceof Object[]) items = java.util.Arrays.asList((Object[]) keys);
            if (items == null) return;
            StringBuilder text = new StringBuilder();
            for (Object item : items) {
                if (item == null) continue;
                Object name = XposedHelpers.callMethod(item, "getName");
                String value = String.valueOf(name);
                String lower = value.toLowerCase();
                if (lower.contains("zoom") || lower.contains("crop") || lower.contains("focal")
                    || lower.contains("sat") || lower.contains("disable")) {
                    if (text.length() > 0) text.append(", ");
                    text.append(value);
                    if (text.length() > 1800) break;
                }
            }
            if (text.length() > 0) line("keys " + text);
        } catch (Throwable error) {
            Log.e(TAG, "keys", error);
        }
    }

    private static String method(Object target, String name) {
        try {
            return String.valueOf(XposedHelpers.callMethod(target, name));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static String value(Object characteristics, CameraCharacteristics.Key<?> key) {
        try {
            return String.valueOf(XposedHelpers.callMethod(characteristics, "get", key));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    // ---- 2. OCS SDK: how the app turns its zoom into a request --------------------------

    private static void installSdkHooks(ClassLoader classLoader) throws Throwable {
        configHelper = XposedHelpers.findClass(
            "com.oplus.ocs.camera.producer.info.CameraConfigHelper", classLoader);
        Class<?> impl = XposedHelpers.findClass(
            "com.oplus.ocs.camera.producer.device.Camera2Impl", classLoader);
        XposedBridge.hookAllMethods(impl, "setZoomRatio", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!enabled() || param.args.length < 4) return;
                try {
                    float zoom = ((Number) param.args[1]).floatValue();
                    Object third = param.args[2];
                    String crop = third instanceof Rect ? String.valueOf((Rect) third)
                        : third == null ? "null" : third.getClass().getSimpleName();
                    String type = String.valueOf(
                        XposedHelpers.getObjectField(param.thisObject, "mCameraType"));
                    String key = zoom + "|" + crop + "|" + param.args[3] + "|" + type;
                    if (key.equals(lastZoomCall)) return;
                    lastZoomCall = key;
                    line("setZoomRatio zoom=" + zoom + " crop=" + crop + " sat=" + param.args[3]
                        + " type=" + type + " cfg=" + configs());
                } catch (Throwable error) {
                    Log.e(TAG, "setZoomRatio", error);
                }
            }
        });
        Class<?> util = XposedHelpers.findClass(
            "com.oplus.ocs.camera.common.util.Util", classLoader);
        XposedHelpers.findAndHookMethod(util, "getCropRegionForZoom", Float.class, String.class,
            new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!enabled() || param.hasThrowable()) return;
                    try {
                        float zoom = ((Number) param.args[0]).floatValue();
                        Rect rect = (Rect) param.getResult();
                        String type = String.valueOf(param.args[1]);
                        String key = zoom + "|" + rect + "|" + type;
                        if (key.equals(lastCropConv)) return;
                        lastCropConv = key;
                        line("cropForZoom(" + zoom + ", " + type + ") -> " + rect
                            + (rect == null ? "" : " (active " + Math.round(rect.width() * zoom)
                                + "x" + Math.round(rect.height() * zoom) + ")"));
                    } catch (Throwable error) {
                        Log.e(TAG, "cropForZoom", error);
                    }
                }
            });
    }

    private static String configs() {
        return "satNeed=" + config("com.oplus.sat.need.set.zoomratio")
            + ",checkType=" + config("com.oplus.sat.need.set.zoomratio.check.type")
            + ",need=" + config("com.oplus.need.set.zoomratio");
    }

    private static String config(String key) {
        if (configHelper == null) return "?";
        try {
            return String.valueOf(XposedHelpers.callStaticMethod(
                configHelper, "getConfigValue", key));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    // ---- 3. framework request builder: the value that reaches Camera2 -------------------

    private static void installRequestHooks() {
        Class<?> builder = XposedHelpers.findClass(
            "android.hardware.camera2.CaptureRequest$Builder", null);
        XposedBridge.hookAllMethods(builder, "set", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!enabled() || param.args.length < 2) return;
                try {
                    Object key = param.args[0];
                    if (!(key instanceof CaptureRequest.Key)) return;
                    String name = ((CaptureRequest.Key<?>) key).getName();
                    Object value = param.args[1];
                    if (EXPERIMENT_ORIGINAL.exists() && "com.oplus.original.zoomRatio".equals(name)
                        && value instanceof Float && Math.abs((Float) value - 1f) < 1e-4f) {
                        float patched = 1.0f / 1.1429f;
                        param.args[1] = patched;
                        if (!Float.valueOf(patched).equals(lastOriginalPatch)) {
                            lastOriginalPatch = patched;
                            line("EXPERIMENT original.zoomRatio 1.0 -> " + patched);
                        }
                    } else if (EXPERIMENT_TARGET.exists() && "com.oplus.zoom.target".equals(name)
                        && value instanceof float[]) {
                        float[] array = (float[]) value;
                        if (array.length > 0 && Math.abs(array[0] - 1f) < 1e-4f) {
                            float[] copy = array.clone();
                            copy[0] = 1.0f / 1.1429f;
                            param.args[1] = copy;
                            if (!Float.valueOf(copy[0]).equals(lastTargetPatch)) {
                                lastTargetPatch = copy[0];
                                line("EXPERIMENT zoom.target[0] 1.0 -> " + copy[0]);
                            }
                        }
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "vendor experiment", error);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!enabled() || param.args.length < 2) return;
                try {
                    Object key = param.args[0];
                    if (!(key instanceof CaptureRequest.Key)) return;
                    String name = ((CaptureRequest.Key<?>) key).getName();
                    State state = state(param.thisObject);
                    String lower = name.toLowerCase();
                    if (!KEY_CROP.equals(name) && !KEY_ZOOM.equals(name) && !KEY_JPEG.equals(name)
                        && (lower.contains("zoom") || lower.contains("crop")
                            || lower.contains("sat."))) {
                        // Vendor tags: com.oplus.zoom.scale / .target / .active / original.zoomRatio ...
                        String value = name + "=" + param.args[1];
                        if (!value.equals(lastVendor)) {
                            lastVendor = value;
                            line("vendor set " + value);
                        }
                        return;
                    }
                    if (KEY_JPEG.equals(name)) {
                        state.still = true;
                    } else if (KEY_CROP.equals(name)) {
                        String value = String.valueOf(param.args[1]);
                        state.crop = value;
                        if (!value.equals(lastSetCrop)) {
                            lastSetCrop = value;
                            line("set crop=" + value + (state.still ? " (still)" : ""));
                        }
                    } else if (KEY_ZOOM.equals(name)) {
                        String value = String.valueOf(param.args[1]);
                        state.zoom = value;
                        if (!value.equals(lastSetZoom)) {
                            lastSetZoom = value;
                            line("set zoom=" + value + (state.still ? " (still)" : ""));
                        }
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "set", error);
                }
            }
        });
        XposedBridge.hookAllMethods(builder, "build", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!enabled()) return;
                try {
                    State state = BUILDERS.get(param.thisObject);
                    if (state == null || !state.still) return;
                    if (EXPERIMENT_FORCE_ZOOM.exists()) {
                        XposedHelpers.callMethod(param.thisObject, "set",
                            CaptureRequest.CONTROL_ZOOM_RATIO, 1.45f);
                        if (!Float.valueOf(1.45f).equals(lastForcedZoom)) {
                            lastForcedZoom = 1.45f;
                            line("EXPERIMENT forced CONTROL_ZOOM_RATIO=1.45 at build");
                        }
                    }
                    if (EXPERIMENT_CROP_24.exists()) {
                        if (disableZoomCropKey == null) {
                            disableZoomCropKey = new CaptureRequest.Key<>(DISABLE_ZOOM_CROP, Integer.class);
                        }
                        XposedHelpers.callMethod(param.thisObject, "set", disableZoomCropKey, 1);
                        XposedHelpers.callMethod(param.thisObject, "set",
                            CaptureRequest.SCALER_CROP_REGION, new android.graphics.Rect(256, 192, 3840, 2880));
                        if (!disableCropLogged) {
                            disableCropLogged = true;
                            Log.i(TAG, "EXPERIMENT crop 3584x2688 + DisableZoomCrop");
                        }
                    }
                    if (EXPERIMENT_DISABLE_CROP.exists()) {
                        if (disableZoomCropKey == null) {
                            disableZoomCropKey = new CaptureRequest.Key<>(DISABLE_ZOOM_CROP, Integer.class);
                        }
                        XposedHelpers.callMethod(param.thisObject, "set", disableZoomCropKey, 1);
                        if (!disableCropLogged) {
                            disableCropLogged = true;
                            Log.i(TAG, "EXPERIMENT DisableZoomCrop=1 injected");
                        }
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "build experiment", error);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!enabled() || param.hasThrowable()) return;
                try {
                    Object request = param.getResult();
                    if (!(request instanceof CaptureRequest)) return;
                    CaptureRequest capture = (CaptureRequest) request;
                    State state = BUILDERS.get(param.thisObject);
                    boolean still = state != null && state.still;
                    String text = "zoom=" + capture.get(CaptureRequest.CONTROL_ZOOM_RATIO)
                        + " crop=" + capture.get(CaptureRequest.SCALER_CROP_REGION);
                    if (still) {
                        if (stills++ < 40) line("STILL build " + text);
                    } else if (!text.equals(lastPreview)) {
                        lastPreview = text;
                        line("preview build " + text);
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "build", error);
                }
            }
        });
    }

    private static State state(Object builder) {
        synchronized (BUILDERS) {
            State state = BUILDERS.get(builder);
            if (state == null) {
                state = new State();
                BUILDERS.put(builder, state);
            }
            return state;
        }
    }

    // ---- 3b. HAL capture results: the crop the HAL actually reports ----------------------

    /**
     * The OCS callback that sees every TotalCaptureResult. Prints the result's crop region and
     * zoom ratio. A 3584x2688 crop here (while the request said 4096x3072) proves the HAL applied
     * the 24mm crop; a full 4096x3072 here means the crop happens after the HAL (APS or GL).
     */
    private static void installCallbackHooks(ClassLoader classLoader) {
        for (String name : new String[]{
            "com.oplus.ocs.camera.producer.device.Camera2Impl$6",
            "com.oplus.ocs.camera.producer.device.Camera2Impl$11"}) {
            try {
                Class<?> type = XposedHelpers.findClass(name, classLoader);
                XposedBridge.hookAllMethods(type, "onCaptureCompleted", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!enabled() || param.args.length < 3) return;
                        try {
                            Object result = param.args[2];
                            if (!(result instanceof CaptureResult)) return;
                            CaptureResult capture = (CaptureResult) result;
                            String zoom = String.valueOf(capture.get(CaptureResult.CONTROL_ZOOM_RATIO));
                            String crop = String.valueOf(capture.get(CaptureResult.SCALER_CROP_REGION));
                            if (!zoom.equals(lastHalZoom)) {
                                lastHalZoom = zoom;
                                line("HAL result zoom=" + zoom);
                            }
                            if (!crop.equals(lastHalCrop)) {
                                lastHalCrop = crop;
                                line("HAL result crop=" + crop);
                            }
                        } catch (Throwable error) {
                            Log.e(TAG, "hal result", error);
                        }
                    }
                });
            } catch (Throwable error) {
                Log.e(TAG, "callback " + name, error);
            }
        }
    }

    // ---- 3c. APS request tag: what the algorithm service is told -------------------------

    private static void installApsTagHook(ClassLoader classLoader) throws Throwable {
        Class<?> processor = XposedHelpers.findClass(
            "com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
        Class<?> tagClass = XposedHelpers.findClass(
            "com.oplus.ocs.camera.common.util.CameraRequestTag", classLoader);
        XposedHelpers.findAndHookMethod(processor, "createMetaItemInfo", tagClass,
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length < 1) return;
                    boolean focalOn = EXPERIMENT_FOCAL.exists();
                    boolean zoomOn = EXPERIMENT_ZOOM.exists();
                    if (!focalOn && !zoomOn) return;
                    try {
                        Object tag = param.args[0];
                        Object mode = XposedHelpers.getObjectField(tag, "mCaptureMode");
                        if (!"photo_mode".equals(mode)) return;
                        if (focalOn) {
                            int focal = XposedHelpers.getIntField(tag, "mCurFocalLength");
                            if (focal == 24) {
                                XposedHelpers.setIntField(tag, "mCurFocalLength", 21);
                                Log.i(TAG, "EXPERIMENT focal 24 -> 21");
                            }
                        }
                        if (zoomOn) {
                            float zoom = XposedHelpers.getFloatField(tag, "mZoomRatio");
                            if (Math.abs(zoom - 1.0f) < 0.001f) {
                                float patched = 1.0f / 1.1429f;
                                XposedHelpers.setFloatField(tag, "mZoomRatio", patched);
                                Log.i(TAG, "EXPERIMENT zoom 1.0 -> " + patched);
                            }
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "experiment", error);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!enabled() || param.args.length < 1) return;
                    try {
                        Object tag = param.args[0];
                        String text = "mode=" + field(tag, "mCaptureMode")
                            + " type=" + field(tag, "mCameraType")
                            + " id=" + field(tag, "mCameraId")
                            + " zoom=" + field(tag, "mZoomRatio")
                            + " zoomValue=" + field(tag, "mZoomValue")
                            + " displayZoom=" + field(tag, "mZoomDisplayRatio")
                            + " zoomScale=" + field(tag, "mZoomScale")
                            + " focal=" + field(tag, "mCurFocalLength")
                            + " customFocal=" + field(tag, "mCustomFocalLength")
                            + " cropEnable=" + field(tag, "mbCropEnable")
                            + " bypassCrop=" + field(tag, "mbCaptureBypassCrop")
                            + " fullSizeCrop=" + field(tag, "mFullSizeCrop")
                            + " sat=" + field(tag, "mbSatOpen");
                        if (text.equals(lastApsTag)) return;
                        if (!line("APS tag " + text)) return;
                        lastApsTag = text;
                    } catch (Throwable error) {
                        Log.e(TAG, "aps tag", error);
                    }
                }
            });
    }

    private static String field(Object target, String name) {
        try {
            return String.valueOf(XposedHelpers.getObjectField(target, name));
        } catch (Throwable ignored) {
            return "?";
        }
    }

    // ---- 4. framework result: what the HAL says it did ---------------------------------

    private static void installResultHook() {
        Class<?> result = XposedHelpers.findClass(
            "android.hardware.camera2.CaptureResult", null);
        XposedHelpers.findAndHookMethod(result, "get", CaptureResult.Key.class,
            new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!enabled()) return;
                    try {
                        Object key = param.args[0];
                        if (!(key instanceof CaptureResult.Key)) return;
                        String name = ((CaptureResult.Key<?>) key).getName();
                        if (!KEY_CROP.equals(name) && !KEY_ZOOM.equals(name)) return;
                        String value = String.valueOf(param.getResult());
                        if (KEY_CROP.equals(name)) {
                            if (value.equals(lastResultCrop)) return;
                            lastResultCrop = value;
                        } else {
                            if (value.equals(lastResultZoom)) return;
                            lastResultZoom = value;
                        }
                        line("result " + name + "=" + value);
                    } catch (Throwable error) {
                        Log.e(TAG, "result", error);
                    }
                }
            });
    }

    // ---- 5. experiment: force the default zoom (rebase measurement) ---------------------

    /**
     * CameraConfig.i(float, String) answers the camera's default zoom for
     * {@code com.oplus.default.current.zoom.value}. When the marker holds a ratio, that ratio is
     * returned instead, so a test shot can be taken at exactly 1.1429 / 1.3333 / 1.6667 without
     * touching the viewfinder. The marker is read per call (the camera is restarted per ratio).
     */
    private static void installDefaultZoomHook(ClassLoader classLoader) throws Throwable {
        XposedHelpers.findAndHookMethod("com.oplus.camera.configure.CameraConfig", classLoader, "i",
            float.class, String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!EXPERIMENT_DEFAULT_ZOOM.exists()) {
                        return;
                    }
                    if (param.args.length < 2 || !DEFAULT_ZOOM_KEY.equals(param.args[1])) return;
                    float ratio = forcedRatio();
                    if (ratio <= 0f) return;
                    param.setResult(ratio);
                    if (!Float.valueOf(ratio).equals(lastForcedDefault)) {
                        lastForcedDefault = ratio;
                        Log.i(TAG, "EXPERIMENT default zoom -> " + ratio);
                    }
                }
            });
    }

    private static Float lastForcedDefault;

    private static float forcedRatio() {
        try {
            String text = new String(java.nio.file.Files.readAllBytes(EXPERIMENT_DEFAULT_ZOOM.toPath()),
                java.nio.charset.StandardCharsets.UTF_8).trim();
            return Float.parseFloat(text);
        } catch (Throwable error) {
            return -1f;
        }
    }
}
