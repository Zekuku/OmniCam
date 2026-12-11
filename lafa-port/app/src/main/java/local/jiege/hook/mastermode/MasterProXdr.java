package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import local.jiege.hook.common.Log;

/**
 * 大师成片的 Ultra HDR（ProXDR 增益图）：把「照片模式」那套拍摄算法补到专业/大师模式。
 *
 * <p>背景（`artifacts/master-mode-reverse/master-mode.md` §3.7）：
 * <ul>
 *   <li>照片模式的拍摄决策带 {@code aps_algo_fb_hdr_convert} + {@code aps_algo_hdr_transform}，
 *       写出的 JPEG 有 Ultra HDR 增益图，相册显示 ProXDR；</li>
 *   <li>专业/大师模式的决策只有 {@code [aps_algo_mfnr, aps_algo_cfr, aps_algo_rotate_mirror,
 *       aps_algo_upscale]}，没有那两个节点 → 纯 SDR，相册没有 ProXDR；</li>
 *   <li>只把 {@code CameraRequestTag.mbUltraHdrEnable} 强答真没用（决策不变），还会让快门
 *       静默失败——所以本轮改从「算法开关表 + 算法清单」两头下手。</li>
 * </ul>
 *
 * <p>两处现场（都在 SDK 里，纯 Java）：
 * <ol>
 *   <li>{@code AlgoSwitchConfig.getSupportCaptureAlgo(mode, cameraId, algo)}：查
 *       {@code sCaptureConfigMap.get(mode + "@" + cameraId).mAlgos.contains(algo)}。
 *       照片模式这里对两个 HDR 节点是 true，专业模式是 false。本类把专业模式的这两个查询答真。</li>
 *   <li>{@code ApsProcessor.getAlgoFromApp(CameraRequestTag, ApsCaptureResult)}：把
 *       request tag 上的标志翻成算法名数组交给 APS。这里补上
 *       {@code aps_algo_fb_hdr_convert}（SDK 自己的清单里没有这个名字，只有决策层会给）
 *       并把 {@code mbUltraHdrEnable} 置真。</li>
 * </ol>
 *
 * <p>全部由 marker {@code files/jiege/master_proxdr_try} 门控（默认关）；不拍照、不开相机时
 * 两个钩子都只是空跑。
 */
public final class MasterProXdr {
    private static final String TAG = "MasterProXdr";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File TRY = new File(ROOT, "master_proxdr_try");
    private static final String ALGO_HDR_TRANSFORM = "aps_algo_hdr_transform";
    private static final String ALGO_HDR_CONVERT = "aps_algo_fb_hdr_convert";

    private MasterProXdr() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "dump professional algo switch", () -> dumpProfessional(classLoader));
        Log.guard(TAG, "algo switch allow", () -> hookAlgoSwitch(classLoader));
        Log.guard(TAG, "decision algo list", () -> hookDecision(classLoader));
        Log.guard(TAG, "meta buffer probe", () -> hookMetaBuffer(classLoader));
        Log.guard(TAG, "meta buffer provider", () -> hookMetaBufferProvider(classLoader));
        Log.guard(TAG, "app algo list", () -> hookAlgoList(classLoader));
        Log.guard(TAG, "request flag probe", () -> hookFlagProbe(classLoader));
        Log.guard(TAG, "configure parameter", () -> hookConfigureParameter(classLoader));
        Log.guard(TAG, "professional request tag", () -> hookProfessionalTag(classLoader));
        Log.guard(TAG, "hdr transform curve switch", () -> hookTransformSupport(classLoader));
        Log.guard(TAG, "manual iso probe", () -> hookManualIso(classLoader));
        Log.guard(TAG, "aps algo node switch", () -> hookAlgoNodeSwitch(classLoader));
    }

    /** marker 内容就是变体名：convert / transform / both（空=both）。 */
    private static String variant() {
        try {
            if (!TRY.isFile()) return "";
            byte[] raw = new byte[(int) Math.min(32, TRY.length())];
            try (java.io.FileInputStream in = new java.io.FileInputStream(TRY)) {
                int n = in.read(raw);
                if (n <= 0) return "both";
                return new String(raw, 0, n).trim().toLowerCase(Locale.US);
            }
        } catch (Throwable error) {
            return "both";
        }
    }

    private static boolean wants(String algo) {
        String v = variant();
        boolean convert = v.isEmpty() || v.startsWith("both") || v.startsWith("convert");
        boolean transform = v.isEmpty() || v.startsWith("both") || v.startsWith("transform");
        if (VARIANT_FLAG.equals(v)) return false;
        if (ALGO_HDR_CONVERT.equals(algo)) return convert;
        if (ALGO_HDR_TRANSFORM.equals(algo)) return transform;
        return false;
    }

    /** 是否每次拍照把 CameraRequestTag.mbUltraHdrEnable 置真（变体名带 nf 就不置）。 */
    private static boolean wantsFlag() {
        String v = variant();
        return !VARIANT_FLAG.equals(v) && !v.contains("nf");
    }

    private static final String VARIANT_FLAG = "flag";
    private static final String VARIANT_CONVERT = "convert";
    private static final String VARIANT_TRANSFORM = "transform";

    private static final String[] HDR_ALGOS = {ALGO_HDR_CONVERT, ALGO_HDR_TRANSFORM};

    /** 照片模式的完整拍摄算法链（logcat 实测），用来做「整体照抄」的对照实验。 */
    private static final String[] PHOTO_LIST = {
        "aps_algo_hybridraw", "aps_algo_oplus_segment", "aps_algo_basic_tone", "aps_algo_cfr",
        "aps_algo_fb_hdr_convert", "aps_algo_rotate_mirror", "aps_algo_upscale",
        "aps_algo_hdr_transform",
    };

    private static String[] withHdr(String[] current) {
        if (variant().startsWith("photolike")) {
            return Arrays.copyOf(PHOTO_LIST, PHOTO_LIST.length);
        }
        List<String> list = new ArrayList<>();
        if (current != null) list.addAll(Arrays.asList(current));
        boolean changed = false;
        for (String algo : HDR_ALGOS) {
            if (!wants(algo) || list.contains(algo)) continue;
            if (ALGO_HDR_CONVERT.equals(algo)) {
                int at = list.size();
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i).contains("rotate_mirror")) { at = i; break; }
                }
                list.add(at, algo);
            } else {
                list.add(algo);
            }
            changed = true;
        }
        if (!changed) return current;
        return list.toArray(new String[0]);
    }

    /**
     * 只读探针：照片模式的 addFrameBuff 会多带一个 {@code metahwbufferobj}（元数据缓冲），
     * 大师模式只带 {@code logicmetaobj}。这个缓冲来自 {@code ApsTotalResult.getMetaBuffer()}，
     * 它是不是 HDR 扩展数据的载体，先量一下尺寸/格式就能判断（几 KB = 元数据，几 MB = 增益图）。
     */
    private static void hookMetaBuffer(ClassLoader classLoader) {
        Class<?> total = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsTotalResult", classLoader);
        if (total == null) {
            Log.i(TAG, "ApsTotalResult not found");
            return;
        }
        XposedBridge.hookAllMethods(total, "getMetaBuffer", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object buffer = param.getResult();
                if (seen.add("meta " + (buffer == null ? "null" : "obj"))) {
                    String info = "?";
                    if (buffer != null) {
                        try {
                            int w = (int) XposedHelpers.callMethod(buffer, "getWidth");
                            int h = (int) XposedHelpers.callMethod(buffer, "getHeight");
                            int f = (int) XposedHelpers.callMethod(buffer, "getFormat");
                            int layers = (int) XposedHelpers.callMethod(buffer, "getLayers");
                            info = w + "x" + h + " fmt=" + f + " layers=" + layers;
                        } catch (Throwable error) {
                            info = "err " + error;
                        }
                    }
                    Log.i(TAG, "METABUF " + info);
                }
            }
        });
    }

    /**
     * 实验：大师模式 {@code ApsTotalResult.getMetaBuffer()} 返回 null（照片模式是 1440×1080 的缓冲），
     * 而 SDK 的 {@code addFrameBuff} 只有在它非空时才会把 {@code metahwbufferobj} 交给 APS。
     * marker {@code master_metabuf} 时自己造一个同规格的 HardwareBuffer 顶上去，看
     * {@code hdrTransformData} 会不会因此变非空。
     */
    private static final File METABUF_MARKER = new File(ROOT, "master_metabuf");
    private static Object metaBufferCache;

    private static Object sharedMetaBuffer() {
        if (metaBufferCache != null) return metaBufferCache;
        try {
            Class<?> hb = Class.forName("android.hardware.HardwareBuffer");
            int usage = 0;
            try {
                usage = XposedHelpers.getStaticIntField(hb, "USAGE_CPU_READ_OFTEN")
                    | XposedHelpers.getStaticIntField(hb, "USAGE_CPU_WRITE_OFTEN")
                    | XposedHelpers.getStaticIntField(hb, "USAGE_GPU_SAMPLED_IMAGE")
                    | XposedHelpers.getStaticIntField(hb, "USAGE_GPU_COLOR_OUTPUT");
            } catch (Throwable ignored) {
                usage = 0x100 | 0x200;
            }
            // 照片模式实测：1440x1080, format 32, 1 layer.
            for (int format : new int[] {32, 1}) {
                try {
                    metaBufferCache = XposedHelpers.callStaticMethod(hb, "create",
                        1440, 1080, format, 1, usage);
                    Log.i(TAG, "METABUF created fmt=" + format + " usage=" + usage);
                    break;
                } catch (Throwable error) {
                    Log.i(TAG, "METABUF create fmt=" + format + " failed: " + error);
                }
            }
        } catch (Throwable error) {
            Log.e(TAG, "METABUF create", error);
        }
        return metaBufferCache;
    }

    private static void hookMetaBufferProvider(ClassLoader classLoader) {
        Class<?> total = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsTotalResult", classLoader);
        if (total == null) return;
        XposedBridge.hookAllMethods(total, "getMetaBuffer", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!METABUF_MARKER.exists()) return;
                if (param.getResult() != null) return;
                Object buffer = sharedMetaBuffer();
                if (buffer == null) return;
                param.setResult(buffer);
                if (seen.add("metabuf provided")) Log.i(TAG, "METABUF provided to APS");
            }
        });
    }

    /** 决策结果（native → SDK）：这里加节点，下游参数/格式都按「决策里有」来算。 */
    private static void hookDecision(ClassLoader classLoader) {
        Class<?> client = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.apsAdapter.APSClient", classLoader);
        Class<?> resultType = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.apsAdapter.adapter.ApsAdapterDecision$DecisionResult",
            classLoader);
        if (client == null || resultType == null) {
            Log.i(TAG, "decision hooks unavailable");
            return;
        }
        XposedBridge.hookAllMethods(client, "fillDecisionResult", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length < 2 || !TRY.exists()) return;
                Object result = param.args[1];
                if (result == null || !resultType.isInstance(result)) return;
                try {
                    Object mode = XposedHelpers.getObjectField(result, "mCaptureMode");
                    if (mode == null || !String.valueOf(mode).contains("professional")) return;
                    String[] before = (String[]) XposedHelpers.getObjectField(result, "mApsAlgoFlag");
                    String[] after = withHdr(before);
                    if (after == before) return;
                    XposedHelpers.setObjectField(result, "mApsAlgoFlag", after);
                    if (seen.add("decision " + Arrays.toString(after))) {
                        Log.i(TAG, "DECISION " + Arrays.toString(before) + " -> " + Arrays.toString(after));
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** 只读：把 professional 在算法开关表里的条目打出来（判断到底缺哪个节点）。 */
    private static void dumpProfessional(ClassLoader classLoader) {
        Class<?> config = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.apsAdapter.config.AlgoSwitchConfig", classLoader);
        if (config == null) {
            Log.i(TAG, "AlgoSwitchConfig not found");
            return;
        }
        Object map;
        try {
            map = XposedHelpers.getStaticObjectField(config, "sCaptureConfigMap");
        } catch (Throwable error) {
            Log.e(TAG, "sCaptureConfigMap", error);
            return;
        }
        if (!(map instanceof java.util.Map)) return;
        java.util.Map<?, ?> m = (java.util.Map<?, ?>) map;
        int shown = 0;
        for (Object key : m.keySet()) {
            String name = String.valueOf(key);
            if (!name.contains("professional")) continue;
            Object value = m.get(key);
            String algos = "?";
            boolean enable = false;
            try {
                Object set = XposedHelpers.getObjectField(value, "mAlgos");
                algos = String.valueOf(set);
                enable = XposedHelpers.getBooleanField(value, "mbEnable");
            } catch (Throwable ignored) {
            }
            Log.i(TAG, "SWITCH " + name + " enable=" + enable + " algos=" + algos);
            if (++shown >= 6) break;
        }
        if (shown == 0) Log.i(TAG, "SWITCH no professional entry, keys=" + m.size());
    }

    /** 让专业模式的「该算法是否支持」对两个 HDR 节点答真（只在 marker 开着时）。 */
    private static void hookAlgoSwitch(ClassLoader classLoader) {
        Class<?> config = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.apsAdapter.config.AlgoSwitchConfig", classLoader);
        if (config == null) return;
        XposedBridge.hookAllMethods(config, "getSupportCaptureAlgo", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!TRY.exists() || param.args.length < 3) return;
                String mode = String.valueOf(param.args[0]);
                String algo = String.valueOf(param.args[2]);
                if (!mode.contains("professional")) return;
                if (!wants(algo)) return;
                if (Boolean.TRUE.equals(param.getResult())) return;
                param.setResult(Boolean.TRUE);
                if (seen.add("switch " + algo)) {
                    Log.i(TAG, "FORCE getSupportCaptureAlgo(" + mode + ", " + param.args[1]
                        + ", " + algo + ") = true");
                }
            }
        });
    }

    /** 在 app→APS 的算法清单里补节点，并打开 ultra hdr 标志。 */
    private static void hookAlgoList(ClassLoader classLoader) {
        Class<?> processor = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
        if (processor == null) {
            Log.i(TAG, "ApsProcessor not found");
            return;
        }
        XposedBridge.hookAllMethods(processor, "getAlgoFromApp", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!TRY.exists()) return;
                Object tag = param.args.length > 0 ? param.args[0] : null;
                if (tag == null) return;
                String mode = mode(tag);
                if (mode == null || !mode.contains("professional")) return;
                Object raw = param.getResult();
                if (!(raw instanceof String[])) return;
                String[] before = (String[]) raw;
                if (wantsFlag()) {
                    try {
                        XposedHelpers.setBooleanField(tag, "mbUltraHdrEnable", true);
                    } catch (Throwable ignored) {
                    }
                }
                String[] after = withHdr(before);
                if (after == before) return;
                param.setResult(after);
                if (seen.add("list " + Arrays.toString(after))) {
                    Log.i(TAG, "APP ALGOS " + Arrays.toString(before) + " -> " + Arrays.toString(after));
                }
            }
        });
    }

    /**
     * 变体 {@code param}：在建会话之前，把 SdkCameraDeviceConfig 里的
     * {@code UConfigureKeys.ULTRA_HDR_ENABLE} 设成 "on"。
     *
     * <p>这样 {@code ProfessionalMode.onConfigure} 会像照片模式一样读到 "on"，
     * 会话参数 {@code KEY_ULTRA_HDR_ENABLE} 也才会真的传给 native —— 用来判断
     * 「native 决策认不认这个参数」，还是它只认模式名。
     */
    private static void hookConfigureParameter(ClassLoader classLoader) {
        Class<?> base = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.producer.mode.BaseMode", classLoader);
        Class<?> keys = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.metadata.UConfigureKeys", classLoader);
        if (base == null || keys == null) {
            Log.i(TAG, "configure parameter hooks unavailable");
            return;
        }
        final Object key;
        try {
            key = XposedHelpers.getStaticObjectField(keys, "ULTRA_HDR_ENABLE");
        } catch (Throwable error) {
            Log.e(TAG, "ULTRA_HDR_ENABLE key", error);
            return;
        }
        XposedBridge.hookAllMethods(base, "configure", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!TRY.exists() || !variant().startsWith("param")) return;
                if (param.args.length == 0 || param.args[0] == null) return;
                try {
                    Object parameter = XposedHelpers.callMethod(param.args[0], "getConfigureParameter");
                    Object old = XposedHelpers.callMethod(parameter, "get", key);
                    XposedHelpers.callMethod(parameter, "set", key, "on");
                    if (seen.add("param " + old)) {
                        Log.i(TAG, "FORCE configure ULTRA_HDR_ENABLE " + old + " -> on");
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "set ULTRA_HDR_ENABLE", error);
                }
            }
        });
    }

    /** 照片模式实拍时 App 传给原生的算法 case（logcat `case_algo_name`，带两个 HDR 节点）。 */
    private static final String PHOTO_CASE = "ALGO_HYBRIDRAW_DAYTIME_2DOL";

    /** 照片模式实抓的 capture_feature_type（= MakerNote fType，照片 61、大师 3）。 */
    private static final int PHOTO_FEATURE_TYPE = 61;

    /**
     * 大师/专业的算法链其实是 **case** 决定的，不是 {@code mApsAlgoFlag}：
     * {@code ProfessionalMode.createRequestTag} 从预览决策里把 {@code mCaseAlgoName} 拷进
     * 请求 tag，原生 {@code APSCaptureManager} 只按这个 case 去查节点表
     * （logcat: {@code case_algo_name: ALGO_OFFLINE_MFNR ... found algo: 74 45 16 19}）。
     *
     * <p>marker {@code master_proxdr_try} 的内容选变体：
     * <ul>
     *   <li>{@code case}：只把 case 换成照片那条；</li>
     *   <li>{@code casehdr}：换 case + {@code mbUltraHdrEnable = true}；</li>
     *   <li>{@code hdr}：只打开 {@code mbUltraHdrEnable}（复现续七的裸数据）。</li>
     * </ul>
     * 全程只写请求 tag，不动文件、不动决策对象。
     */
    private static void hookProfessionalTag(ClassLoader classLoader) {
        Class<?> mode = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.producer.mode.ProfessionalMode", classLoader);
        if (mode == null) {
            Log.i(TAG, "ProfessionalMode not found");
            return;
        }
        XposedBridge.hookAllMethods(mode, "createRequestTag", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!TRY.exists()) return;
                Object tag = param.getResult();
                if (tag == null) return;
                String v = variant();
                boolean wantMeta = v.contains("meta");
                boolean wantCase = v.contains("case");
                boolean wantHdr = v.contains("hdr");
                boolean wantSat = v.contains("sat");
                boolean wantFull = v.contains("full");
                if (!wantCase && !wantHdr && !wantFull && !wantMeta) return;
                try {
                    String before = stringField(tag, "mCaseAlgoName");
                    if (wantCase) XposedHelpers.setObjectField(tag, "mCaseAlgoName", PHOTO_CASE);
                    if (wantHdr) XposedHelpers.setBooleanField(tag, "mbUltraHdrEnable", true);
                    if (wantMeta) {
                        // KEY_CAPTURE_USE_META_DATA_BUFFER <- this flag; it decides whether the app
                        // hands APS a metadata hardware buffer (metahwbufferobj) for the capture.
                        boolean metaBefore = XposedHelpers.getBooleanField(tag, "mbUseCaptureMeta");
                        XposedHelpers.setBooleanField(tag, "mbUseCaptureMeta", true);
                        if (seen.add("meta " + metaBefore)) {
                            Log.i(TAG, "TAG mbUseCaptureMeta " + metaBefore + " -> true");
                        }
                    }
                    if (wantSat) {
                        // 照片模式走 SAT 逻辑相机（id 0）并开 sat_open；大师默认是主摄单相机（id 2）。
                        // hybridraw/HDR 这条链很可能只挂在 SAT 逻辑相机上，先验证这个猜测。
                        setInt(tag, "mCameraId", 0);
                        XposedHelpers.setBooleanField(tag, "mbSatOpen", true);
                    }
                    if (wantFull) {
                        // 照片模式实抓的值：featureType 61、case 同照片、算法链同照片。
                        setInt(tag, "mApsDecisionFeatureType", PHOTO_FEATURE_TYPE);
                        setInt(tag, "mFeatureType", PHOTO_FEATURE_TYPE);
                        setAlgos(tag);
                    }
                    String after = stringField(tag, "mCaseAlgoName");
                    String key = before + "->" + after + "/" + v;
                    if (seen.add("tag " + key)) {
                        Log.i(TAG, "TAG case=" + before + " -> " + after + " variant=" + v
                            + " featureType=" + intField(tag, "mApsDecisionFeatureType")
                            + " fmt=" + intField(tag, "mRequestFormat")
                            + " cam=" + intField(tag, "mCameraId")
                            + " sat=" + boolField(tag, "mbSatOpen")
                            + " algos=" + stringField(tag, "mApsAlgoFlags"));
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "professional tag", error);
                }
            }
        });
    }

    /**
     * 拍照侧的 HDR 变换数据（{@code pHdrTransformData}，原生 {@code setExtenderFile()} 读它）是由
     * App 侧预览 HDR 变换算出来的；它被 {@code wg.g.T} 这个静态开关挡着，开关取自
     * {@code com.oplus.camera.preview.merge.hdr.transform.support}（Muse 的配置里是 1）。
     * 变体名带 {@code curve} 时把这个键答真，看 {@code hdrTransformData is NULL} 是否消失。
     */
    private static void hookTransformSupport(ClassLoader classLoader) {
        Class<?> config = XposedHelpers.findClassIfExists(
            "com.oplus.camera.configure.CameraConfig", classLoader);
        if (config == null) {
            Log.i(TAG, "CameraConfig not found");
            return;
        }
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!TRY.exists() || !variant().contains("curve")) return;
                if (param.args.length == 0 || !(param.args[0] instanceof String)) return;
                String key = (String) param.args[0];
                if (!key.contains("preview.merge.hdr.transform.support")) return;
                param.setResult(Boolean.TRUE);
                if (seen.add("curve")) Log.i(TAG, "CURVE " + key + " -> true");
            }
        };
        for (String name : new String[] {"d", "j", "w", "e", "h"}) {
            try {
                XposedBridge.hookAllMethods(config, name, hook);
            } catch (Throwable ignored) {
                // 这个构建没有同名重载
            }
        }
    }

    /**
     * 变体名带 {@code iso}：把预览参数里的手动 ISO 顶上（=100）。决策表里
     * {@code ALGO_HYBRIDRAW_MASTER_MODE} 的条件正是「captureMode 是 MASTER/GRMODE 且
     * turboRawNightLimiter 或手动 ISO/曝光有值」，所以这一个值就能让大师走进 hybridraw 那条
     * RAW16 链路 —— 用来验证「大师到底能不能跑 HDR 那条路」，不改 UI、不改配置。
     */
    private static void hookManualIso(ClassLoader classLoader) {
        Class<?> processor = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
        Class<?> tagType = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.common.util.CameraRequestTag", classLoader);
        if (processor == null || tagType == null) {
            Log.i(TAG, "manual iso hooks unavailable");
            return;
        }
        XposedBridge.hookAllMethods(processor, "setPreviewMetaCommonParameters", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!TRY.exists() || !variant().contains("iso")) return;
                for (Object arg : param.args) {
                    if (arg == null || !tagType.isInstance(arg)) continue;
                    try {
                        int old = XposedHelpers.getIntField(arg, "mManualIso");
                        if (old >= 0) return;
                        XposedHelpers.setIntField(arg, "mManualIso", 100);
                        String mode = stringField(arg, "mCaptureMode");
                        if (seen.add("iso " + mode)) {
                            Log.i(TAG, "FORCE manualIso 100 (mode=" + mode + ", old=" + old + ")");
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "set manual iso", error);
                    }
                    return;
                }
            }
        });
    }

    /** marker `master_aps_node`：用 SDK 自带的接口按名字打开 APS 算法节点。 */
    private static final File APS_NODE = new File(ROOT, "master_aps_node");

    private static volatile Object apsClient;

    /**
     * 正路：{@code APSClient.setEnableAPSAlgoNode(name, enable)} —— 公开方法，原生
     * {@code APSPreviewManager::setEnableAPSAlgoNode}，把名字对应的算法节点加进 APS 管线。
     * 大师模式的算法清单里没有两个 HDR 节点，这里直接按名字打开它们。
     */
    private static void hookAlgoNodeSwitch(ClassLoader classLoader) {
        Class<?> client = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.apsAdapter.APSClient", classLoader);
        if (client == null) {
            Log.i(TAG, "APSClient not found");
            return;
        }
        XposedBridge.hookAllConstructors(client, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                apsClient = param.thisObject;
                Log.i(TAG, "APSClient instance " + (apsClient != null));
            }
        });
        XposedBridge.hookAllMethods(client, "fillDecisionResult", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.thisObject != null) apsClient = param.thisObject;
                if (apsClient == null || !APS_NODE.exists()) return;
                for (String name : HDR_ALGOS) {
                    try {
                        Object r = XposedHelpers.callMethod(apsClient, "setEnableAPSAlgoNode", name, true);
                        if (seen.add("node " + name)) {
                            Log.i(TAG, "NODE " + name + " enable -> " + r);
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "enable node " + name, error);
                    }
                }
            }
        });
    }

    private static String stringField(Object target, String name) {
        try {
            Object value = XposedHelpers.getObjectField(target, name);
            return String.valueOf(value);
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static int intField(Object target, String name) {
        try {
            return XposedHelpers.getIntField(target, name);
        } catch (Throwable ignored) {
            return -999;
        }
    }

    private static boolean boolField(Object target, String name) {
        try {
            return XposedHelpers.getBooleanField(target, name);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void setInt(Object target, String name, int value) {
        try {
            XposedHelpers.setIntField(target, name, value);
        } catch (Throwable error) {
            Log.e(TAG, "set " + name, error);
        }
    }

    /** 把请求上的算法清单写成照片模式实测的那 8 个节点。 */
    private static void setAlgos(Object tag) {
        String[] photo = Arrays.copyOf(PHOTO_LIST, PHOTO_LIST.length);
        for (String name : new String[] {"mApsAlgoFlags", "mApsAlgoFlag"}) {
            try {
                if (XposedHelpers.getObjectField(tag, name) instanceof String[]) {
                    XposedHelpers.setObjectField(tag, name, photo);
                    return;
                }
            } catch (Throwable ignored) {
                // 字段名在别的构建上可能不同
            }
        }
    }

    /** 只读探针（marker master_proxdr_probe）：把每次拍照请求的关键标志打一行，照片/大师各拍一张对比。 */
    private static void hookFlagProbe(ClassLoader classLoader) {
        final File probe = new File(ROOT, "master_proxdr_probe");
        Class<?> processor = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
        if (processor == null) return;
        XposedBridge.hookAllMethods(processor, "getAlgoFromApp", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!probe.exists() || param.args.length == 0 || param.args[0] == null) return;
                Object tag = param.args[0];
                StringBuilder sb = new StringBuilder("REQ ");
                sb.append("mode=").append(mode(tag));
                for (String field : new String[] {
                    "mRequestFormat", "mbUltraHdrEnable", "mbPhoto10BitsEnable", "mbScaleEnable",
                    "mbBurstShot", "mbVideoCapture", "mbDolbyEnable", "mbVideoLivePhoto",
                    "mbSatOpen", "mbHighPictureSizeEnable", "mCaptureMode", "mCaseAlgoName",
                    "mCaseId", "mManualIso", "mApsDecisionFeatureType", "mCaptureJobType"}) {
                    sb.append(' ').append(field).append('=');
                    try {
                        Object value = XposedHelpers.getObjectField(tag, field);
                        sb.append(value);
                    } catch (Throwable ignored) {
                        sb.append('?');
                    }
                }
                Object result = param.getResult();
                sb.append(" algos=").append(result instanceof String[]
                    ? Arrays.toString((String[]) result) : String.valueOf(result));
                if (seen.add(sb.toString())) Log.i(TAG, sb.toString());
            }
        });
    }

    private static final java.util.Set<String> seen =
        java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());

    /** 专业模式在 request tag 上的名字：优先 mCaptureMode，其次 ApsRequestTag.mModeName。 */
    private static String mode(Object tag) {
        try {
            Object name = XposedHelpers.getObjectField(tag, "mCaptureMode");
            if (name instanceof String && ((String) name).contains("professional")) return (String) name;
        } catch (Throwable ignored) {
        }
        try {
            Object aps = XposedHelpers.getObjectField(tag, "mApsRequestTag");
            if (aps != null) {
                Object name = XposedHelpers.getObjectField(aps, "mModeName");
                if (name instanceof String) return (String) name;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
