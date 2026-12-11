package local.jiege.hook.xpan;

import de.robv.android.xposed.XC_MethodHook;
import java.io.File;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * Enables {@code com.oplus.xpan.mode.aps.parallel.support}, adds {@code "xpan"} to the camera
 * config HDR mode lists so {@code ULTRA_HDR_ENABLE} / {@code mbUltraHdrEnable} stay on, and
 * aliases {@code AlgoSwitchConfig} {@code xpan@*} entries into {@code xpan_parallel@*} with
 * HybridRaw + BasicTone + HDRTransform algo flags.
 */
public final class XpanRawPipeline {
    private static final String TAG = "XpanRawPipeline";
    private static final String APS_PARALLEL_KEY = "com.oplus.xpan.mode.aps.parallel.support";
    private static final String CAMERA_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String CAPTURE_HDR_MODES = "com.oplus.camera.capture.hdr.cap.mode.value";
    private static final String PREVIEW_HDR_MODES = "com.oplus.camera.preview.hdr.cap.mode.value";
    private static final String CONFIG_HELPER =
        "com.oplus.ocs.camera.producer.info.CameraConfigHelper";
    private static final String ALGO_CONFIG =
        "com.oplus.ocs.camera.consumer.apsAdapter.config.AlgoSwitchConfig";
    private static final String BASE_MODE = "com.oplus.ocs.camera.producer.mode.BaseMode";
    private static final String UCONFIG_KEYS = "com.oplus.ocs.camera.metadata.UConfigureKeys";
    private static final String XPAN_MODE_CLASS = "com.oplus.ocs.camera.producer.mode.XpanMode";
    /**
     * TEMP (XPAN 偏紫排查): the capture colour of XPAN at featureType 60 is magenta while the same
     * scene in photo mode is neutral. Two marker-gated switches let the capture chain be compared
     * without rebuilding each time:
     *   files/jiege/xpan_chain_fb  -> add aps_algo_fb_hdr_convert (87, the HDR->SDR convert)
     *   files/jiege/xpan_chain_cfr -> add aps_algo_cfr (45, present in the photo chain)
     * Both default off = today's behaviour.
     */
    private static final File CHAIN_FB =
        new File("/data/user/0/com.oplus.camera/files/jiege/xpan_chain_fb");
    private static final File CHAIN_CFR =
        new File("/data/user/0/com.oplus.camera/files/jiege/xpan_chain_cfr");
    private static final File RAW16_PROBE =
        new File("/data/user/0/com.oplus.camera/files/jiege/xpan_raw16_probe");

    private static final String[] XPAN_PARALLEL_ALGOS = {
        "aps_algo_hybridraw",
        "aps_algo_oplus_segment",
        "aps_algo_mask_refine",
        "aps_algo_basic_tone",
        "aps_algo_hdr_transform",
        "aps_algo_mfnr",
        "aps_algo_cfr",
        "aps_algo_upscale",
        "aps_algo_rotate_mirror",
        "aps_algo_filter",
        "aps_algo_watermark"
    };

    /** Mode name last configured by the session, used to scope the operation-mode fix. */
    static volatile String currentModeName = "";

    private static boolean parallelKeyLogged;
    private static boolean hdrModesLogged;
    private static boolean ultraHdrConfigLogged;
    private static boolean decisionSegmentLogged;
    private static volatile boolean algoInjected;

    private XpanRawPipeline() {}

    public static void installCamera(ClassLoader classLoader) {
        XpanSensorRequestProbe.install(classLoader);
        XpanApsRawProbe.install(classLoader);
        XpanHalOperationMode.install(classLoader);
        Log.guard(TAG, "aps parallel key", () -> {
            Class<?> helper = XposedHelpers.findClass(CONFIG_HELPER, classLoader);
            XposedBridge.hookAllMethods(helper, "getConfigValue", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length < 1 || param.args[0] == null) return;
                    try {
                        Object keyName = XposedHelpers.getObjectField(param.args[0], "mKeyName");
                        if (APS_PARALLEL_KEY.equals(keyName)) {
                            param.setResult(Boolean.TRUE);
                            if (!parallelKeyLogged) {
                                parallelKeyLogged = true;
                                Log.i(TAG, "CameraConfigHelper " + APS_PARALLEL_KEY + " -> true");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            Log.i(TAG, "CameraConfigHelper hook armed");
        });

        Log.guard(TAG, "hdr cap mode list", () -> {
            XposedHelpers.findAndHookMethod(CAMERA_CONFIG, classLoader, "u",
                String.class, new XC_MethodHook() {
                    @SuppressWarnings("unchecked")
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        Object key = param.args[0];
                        if (!CAPTURE_HDR_MODES.equals(key) && !PREVIEW_HDR_MODES.equals(key)) {
                            return;
                        }
                        Object raw = param.getResult();
                        if (!(raw instanceof List)) return;
                        List<String> list = (List<String>) raw;
                        if (list.contains("xpan")) return;
                        List<String> updated = new ArrayList<>(list);
                        updated.add("xpan");
                        param.setResult(updated);
                        if (!hdrModesLogged) {
                            hdrModesLogged = true;
                            Log.i(TAG, "CameraConfig " + key + " += xpan");
                        }
                    }
                });
            Log.i(TAG, "CameraConfig HDR mode hook armed");
        });

        Log.guard(TAG, "xpan ultra hdr configure", () -> {
            Class<?> base = XposedHelpers.findClassIfExists(BASE_MODE, classLoader);
            Class<?> keys = XposedHelpers.findClassIfExists(UCONFIG_KEYS, classLoader);
            if (base == null || keys == null) {
                Log.i(TAG, "BaseMode or UConfigureKeys not found");
                return;
            }
            final Object ultraHdrKey = XposedHelpers.getStaticObjectField(keys, "ULTRA_HDR_ENABLE");
            XposedBridge.hookAllMethods(base, "configure", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length == 0 || param.args[0] == null) return;
                    try {
                        Object modeName = XposedHelpers.callMethod(param.thisObject, "getModeName");
                        currentModeName = String.valueOf(modeName);
                        if (!"xpan_mode".equals(modeName)) return;
                        Object parameter = XposedHelpers.callMethod(param.args[0], "getConfigureParameter");
                        Object old = XposedHelpers.callMethod(parameter, "get", ultraHdrKey);
                        XposedHelpers.callMethod(parameter, "set", ultraHdrKey, "on");
                        if (!ultraHdrConfigLogged) {
                            ultraHdrConfigLogged = true;
                            Log.i(TAG, "XpanMode configure ULTRA_HDR_ENABLE " + old + " -> on");
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "configure ULTRA_HDR_ENABLE", error);
                    }
                }
            });
            Class<?> xpanMode = XposedHelpers.findClassIfExists(XPAN_MODE_CLASS, classLoader);
            if (xpanMode != null) {
                XposedBridge.hookAllMethods(xpanMode, "createRequestTag", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        Object tag = param.getResult();
                        if (tag == null) return;
                        try {
                            boolean uhdr = XposedHelpers.getBooleanField(tag, "mbUltraHdrEnable");
                            if (!uhdr) {
                                XposedHelpers.setBooleanField(tag, "mbUltraHdrEnable", true);
                            }
                            Log.i(TAG, "XpanMode.createRequestTag mbUltraHdrEnable=" + uhdr
                                + " -> " + XposedHelpers.getBooleanField(tag, "mbUltraHdrEnable"));
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
            Log.i(TAG, "XpanMode ULTRA_HDR_ENABLE hook armed");
        });

        Log.guard(TAG, "algo switch xpan_parallel", () -> {
            Class<?> algo = XposedHelpers.findClass(ALGO_CONFIG, classLoader);
            XposedHelpers.findAndHookMethod(algo, "parseConfigData", String.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        algoInjected = false;
                        injectXpanParallel(algo);
                    }
                });
            XposedBridge.hookAllMethods(algo, "getPreviewConfig", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!algoInjected) injectXpanParallel(algo);
                }
            });
            XposedBridge.hookAllMethods(algo, "getCaptureConfig", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!algoInjected) injectXpanParallel(algo);
                }
            });
            Log.i(TAG, "AlgoSwitchConfig hook armed");
        });

        Log.guard(TAG, "xpan_parallel decision oplus_segment", () -> {
            Class<?> client = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.consumer.apsAdapter.APSClient", classLoader);
            Class<?> resultType = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsAdapterDecision$DecisionResult",
                classLoader);
            if (client == null || resultType == null) return;
            XposedBridge.hookAllMethods(client, "fillDecisionResult", new XC_MethodHook() {
                private String lastSensorDecision;
                private boolean sensorDecisionUnavailable;

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length < 2) return;
                    Object result = param.args[1];
                    if (result == null || !resultType.isInstance(result)) return;
                    try {
                        Object mode = XposedHelpers.getObjectField(result, "mCaptureMode");
                        if (!"xpan_parallel".equals(mode)) return;
                        if (RAW16_PROBE.isFile()) logSensorDecision(result);
                        String[] flags = (String[]) XposedHelpers.getObjectField(result, "mApsAlgoFlag");
                        if (flags == null || flags.length == 0) return;
                        boolean hasHybrid = false;
                        boolean hasSeg = false;
                        for (String f : flags) {
                            if ("aps_algo_hybridraw".equals(f)) hasHybrid = true;
                            if ("aps_algo_oplus_segment".equals(f)) hasSeg = true;
                        }
                        boolean addFb = CHAIN_FB.exists();
                        boolean addCfr = CHAIN_CFR.exists();
                        boolean hasFb = false;
                        boolean hasCfr = false;
                        for (String f : flags) {
                            if ("aps_algo_fb_hdr_convert".equals(f)) hasFb = true;
                            if ("aps_algo_cfr".equals(f)) hasCfr = true;
                        }
                        boolean needSeg = hasHybrid && !hasSeg;
                        boolean needFb = addFb && !hasFb;
                        boolean needCfr = addCfr && !hasCfr;
                        if (!needSeg && !needFb && !needCfr) return;
                        List<String> updated = new ArrayList<>(flags.length + 3);
                        for (String f : flags) {
                            if (needSeg && "aps_algo_hybridraw".equals(f)) {
                                updated.add("aps_algo_oplus_segment");
                            }
                            if (needFb && "aps_algo_hdr_transform".equals(f)) {
                                updated.add("aps_algo_fb_hdr_convert");
                            }
                            if (needCfr && "aps_algo_basic_tone".equals(f)) {
                                updated.add("aps_algo_cfr");
                            }
                            updated.add(f);
                        }
                        String[] next = updated.toArray(new String[0]);
                        XposedHelpers.setObjectField(result, "mApsAlgoFlag", next);
                        if (!decisionSegmentLogged) {
                            decisionSegmentLogged = true;
                            Log.i(TAG, "xpan_parallel decision -> " + Arrays.toString(next));
                        }
                    } catch (Throwable ignored) {
                    }
                }

                private void logSensorDecision(Object result) {
                    if (sensorDecisionUnavailable) return;
                    try {
                        String decision = "camera=" + XposedHelpers.getIntField(result, "mCameraId")
                            + " feature=" + XposedHelpers.getIntField(result, "mApsDecisionFeatureType")
                            + " bracket=" + XposedHelpers.getIntField(result, "mApsBracketMode")
                            + " previewSensor=" + XposedHelpers.getIntField(result, "mPreviewSensorMode")
                            + " requestSensors=" + Arrays.toString(
                                (int[]) XposedHelpers.getObjectField(result, "mRequestSensorModeList"))
                            + " EVs=" + Arrays.toString(
                                (int[]) XposedHelpers.getObjectField(result, "mCaptureEVList"));
                        if (!decision.equals(lastSensorDecision)) {
                            lastSensorDecision = decision;
                            Log.i(TAG, "xpan APS sensor decision " + decision);
                        }
                    } catch (Throwable error) {
                        sensorDecisionUnavailable = true;
                        Log.e(TAG, "xpan APS sensor decision unavailable", error);
                    }
                }
            });
            Log.i(TAG, "xpan_parallel decision hook armed");
        });
    }

    @SuppressWarnings("unchecked")
    private static synchronized void injectXpanParallel(Class<?> algo) {
        if (algoInjected) return;
        try {
            Map<String, Object> preview =
                (Map<String, Object>) XposedHelpers.getStaticObjectField(algo, "sPreviewConfigMap");
            Map<String, Object> capture =
                (Map<String, Object>) XposedHelpers.getStaticObjectField(algo, "sCaptureConfigMap");
            if (preview == null || capture == null || (preview.isEmpty() && capture.isEmpty())) {
                return;
            }
            ClassLoader loader = algo.getClassLoader();
            Class<?> captureClass = XposedHelpers.findClass(ALGO_CONFIG + "$CaptureConfig", loader);
            Class<?> previewClass = XposedHelpers.findClass(ALGO_CONFIG + "$PreviewConfig", loader);
            Constructor<?> captureCopy = captureClass.getDeclaredConstructor(captureClass);
            Constructor<?> previewCopy = previewClass.getDeclaredConstructor(previewClass);
            captureCopy.setAccessible(true);
            previewCopy.setAccessible(true);

            int added = 0;
            Object xpanCaptureTemplate = null;
            for (String key : new HashSet<>(capture.keySet())) {
                if (key == null || !key.startsWith("xpan@")) continue;
                String alias = key.replace("xpan@", "xpan_parallel@");
                Object entry = captureCopy.newInstance(capture.get(key));
                Object rawAlgos = XposedHelpers.getObjectField(entry, "mAlgos");
                Set<String> algos = rawAlgos instanceof Set
                    ? new HashSet<>((Set<String>) rawAlgos)
                    : new HashSet<String>();
                for (String extra : XPAN_PARALLEL_ALGOS) algos.add(extra);
                if (CHAIN_FB.exists()) algos.add("aps_algo_fb_hdr_convert");
                if (CHAIN_CFR.exists()) algos.add("aps_algo_cfr");
                XposedHelpers.setObjectField(entry, "mAlgos", algos);
                capture.put(alias, entry);
                if (xpanCaptureTemplate == null) xpanCaptureTemplate = entry;
                added++;
                Log.i(TAG, "capture " + key + " -> " + alias + " algos=" + algos);
            }
            if (xpanCaptureTemplate != null) {
                for (String key : new HashSet<>(capture.keySet())) {
                    if (key == null || !key.startsWith("common@")) continue;
                    String alias = key.replace("common@", "xpan_parallel@");
                    if (capture.containsKey(alias)) continue;
                    capture.put(alias, captureCopy.newInstance(xpanCaptureTemplate));
                    added++;
                    Log.i(TAG, "capture alias " + alias + " (from xpan@0)");
                }
            }
            Object xpanPreviewTemplate = null;
            for (String key : new HashSet<>(preview.keySet())) {
                if (key == null || !key.startsWith("xpan@")) continue;
                String alias = key.replace("xpan@", "xpan_parallel@");
                Object entry = previewCopy.newInstance(preview.get(key));
                preview.put(alias, entry);
                if (xpanPreviewTemplate == null) xpanPreviewTemplate = entry;
                added++;
                Log.i(TAG, "preview " + key + " -> " + alias);
            }
            if (xpanPreviewTemplate != null) {
                for (String key : new HashSet<>(preview.keySet())) {
                    if (key == null || !key.startsWith("common@")) continue;
                    String alias = key.replace("common@", "xpan_parallel@");
                    if (preview.containsKey(alias)) continue;
                    preview.put(alias, previewCopy.newInstance(xpanPreviewTemplate));
                    added++;
                    Log.i(TAG, "preview alias " + alias + " (from xpan@0)");
                }
            }
            algoInjected = true;
            Log.i(TAG, "injected " + added + " xpan_parallel entries");
        } catch (Throwable error) {
            Log.e(TAG, "injectXpanParallel failed", error);
        }
    }
}
