package local.jiege.hook.mastermode;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 大师模式解锁：让没有大师模式的机型（lafa / realme GT8 Pro）把「专业模式」显示成「大师模式」。
 *
 * <p>相机里，大师模式和专业模式是同一个模式（mode id 4，mode_data.db 里的 {@code professional}）。
 * 它显示成哪一个，取决于一个总闸 {@code com.oplus.feature.master.mode.version}：
 * <ul>
 *   <li>{@code la.l0.W()} = 该值 &gt; 0 → 大师模式；否则专业模式（CameraConfig.j 缺省返回 0）</li>
 *   <li>模式标题、大师效果菜单（{@code com.oplus.camera.feature.capture_params}）、
 *       大师 LMT/ODT 影调、大师水印/预设、RAW MAX 等都挂在这个值上</li>
 * </ul>
 *
 * <p>OP Camera PRO 3.3.20 的做法（见 {@code artifacts/master-mode-reverse/master-mode.md}）：
 * 在 {@code UpdateHelper.getValidConfigData} 返回的 vendor tag 配置里追加
 * {@code com.oplus.feature.master.mode.version = 2.0}（更高版本留 M2 评估），
 * 不新增模式、不改 camera_unit_config。本类复刻这一步。
 *
 * <p>开关：模块设置「拍摄 → 大师模式」（{@link ModuleSettings#MASTER_MODE_UNLOCK}）；
 * M1.1b 起是「原生大师复刻实验」测试开关，默认 false。实验时也可以直接用 marker 文件
 * {@code files/jiege/master_mode} 强制打开，重启相机生效。
 *
 * <p>M1.1b 的身份隔离：只有 **master=true + XPAN=false + M1.1a 候选已挂载** 时
 * （{@link MasterX10Controller#masterActive()}）才写
 * {@code com.oplus.feature.master.mode.version=2.0}。TAGS_15 / hq.raw / force_super_raw /
 * 哈苏 / 铭牌 / 新版效果 UI 都不随身份写（见 {@code LEGACY_*} 常量）；RAW 路由（installRawSuper）
 * 本阶段原样保留，只记录安装状态，M1.2 再整套禁用。
 */
public final class MasterModeUnlock {
    private static final String TAG = "MasterMode";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String UPDATE_HELPER =
        "com.oplus.ocs.camera.consumer.apsAdapter.update.UpdateHelper";
    private static final String CAMERA_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String KEY_VERSION = "com.oplus.feature.master.mode.version";

    /** 原厂新版效果 UI 的开关 tag（marker {@code master_style_ui} 控制）。 */
    private static final String KEY_STYLE_UI = "com.oplus.feature.effect.style.support";

    private static final File STYLE_UI = new File(ROOT, "master_style_ui");

    /**
     * 哈苏风格总闸（marker {@code master_hasselblad_style}）。
     *
     * <p>{@code ra/g.f()} 读 {@code CameraConfig.y("com.oplus.use.hasselblad.style.support", true)}
     * 再 {@code Byte.parseByte}，&gt; 0 为真并缓存进静态字段 {@code ra/g.b}；
     * {@code MainShutterButton.na()} 在它为真时用 {@code color_shutter_button_bg_halo_color_hasselblad}
     * （哈苏橙）给快门光晕上色，否则用白色。
     *
     * <p>2026-11-14 第 60 轮实测：开这一条只把快门按钮从白色（227,227,227）变成哈苏橙（236,137,55），
     * 顶栏/模式条/其它图标逐像素无差异（A/B 截图比对），所以**默认常开**——Zeku 的验收标准就是
     * 「快门是哈苏橙」。marker {@code master_hasselblad_off} 可关。
     */
    private static final String KEY_HASSELBLAD = "com.oplus.use.hasselblad.style.support";
    private static final File HASSELBLAD_OFF = new File(ROOT, "master_hasselblad_off");

    /**
     * 原厂双层铭牌开关：随新版大师效果 UI 启用，marker {@code master_filter_label_off} 可关。
     *
     * <p>{@code ig/h.<clinit>} 用 {@code CameraConfig.d(key, false, false)} 读。
     * 上层滤镜名本来就有；这条额外创建下层胶片标签与 HASSELBLAD 图案，颜色/布局由原厂 z() 切换。
     * 静态 final，必须在相机进程启动时注入。
     */
    private static final String KEY_FILTER_LABEL = "com.oplus.feature.master.film.filter.label.enable";
    private static final File FILTER_LABEL = new File(ROOT, "master_filter_label");
    private static final File FILTER_LABEL_OFF = new File(ROOT, "master_filter_label_off");

    private static final String KEY_FORCE_SUPER_RAW =
        "com.oplus.feature.professional.super.raw.force";

    /** 大师模式总闸的值：2.0 = 大师 v2（lafa 的原厂资源只到这一档）。 */
    private static final String VERSION = "2.0";

    /**
     * M1.1b：身份只写 {@link #KEY_VERSION}=2.0（见 {@link #writeIdentity}）。HQ RAW、
     * TAGS_15、force_super_raw、哈苏、铭牌、新版效果 UI 都不再和身份绑定；下面的
     * {@code LEGACY_*} 常量是「其它功能各自门控」，本阶段全部 false，M2/M3 再逐项打开。
     *
     * <p>这些常量故意用 {@code false} 而不是 marker：M1.1b 的测试开关只允许出现身份这一条 tag，
     * 不给「加一个文件就多写一组 tag」留运行期入口。
     */
    private static final boolean LEGACY_TAGS15_ENABLED = false;
    private static final boolean LEGACY_HQ_RAW_ENABLED = false;
    private static final boolean LEGACY_FORCE_SUPER_RAW_ENABLED = false;

    /**
     * 旧「默认常开（续四十二）」的一加 15 出厂 master 标签组。
     *
     * <p>M1.1b 起**不再随身份写**：身份只有 {@link #KEY_VERSION}=2.0；这组 tag 由
     * {@link #LEGACY_TAGS15_ENABLED} 门控，本阶段 false。M2/M3 需要时再逐条评估，
     * 不许一次打包回去（尤其 SAT / parallel / disable.fallback / captureparam / preset）。
     */
    private static final String[][] TAGS_15 = {
        {"com.oplus.master.mode.aps.parallel.support", "Byte", "1"},
        {"com.oplus.feature.master.mode.sat.support", "Byte", "1"},
        {"com.oplus.master.mode.disable.fallback.support", "Byte", "1"},
        {"com.oplus.camera.master.captureparam.version", "Byte", "1"},
        {"com.oplus.camera.master.preset.function.flags", "Int32", "3"},
    };

    /**
     * 大师 RAW 改走专业模式那条 super_raw 单帧链路（**随大师开关常开，无单独 marker**）。
     *
     * <p>专业模式拍 RAW 的参数是 {@code raw_value=super_raw} → 决策表命中
     * {@code ALGO_SUPER_RAW_NOLINT}（6 帧合成、RAW16 4096×3072），由 APS 直接写 DNG，
     * 颜色正常（2026-11-14 实测 IMG20261114164654.dng，10.4 MB，ColorMatrix 有值）。
     *
     * <p>大师原来走 {@code hq_raw / jpg_max} → {@code ALGO_HYBRIDRAW_MASTER_HQRAW}，
     * 那条路要 50MP 原始帧、本机 HAL 给不出，算法只能把 12MP 裁切 2× 重建到 7488×5616，
     * 而重建要的 IPE gamma Y 表 / LTM 锚点 HAL 也不给 → 42MP 惨白偏粉，甚至 0B。
     *
     * <p>大师开关打开时：① {@code BaseMode.la()} 在大师模式下把 "raw" 改答 "super_raw"；
     * ② {@code hq.raw.support=0}（RAW MAX 消失）、版本保持 2.0（JPG MAX 不出现），格式菜单只剩 JPG / RAW；
     * ③ {@code master.mode.sat.support=0} 且 hook {@code ApsDataConvert.getApsModeName}
     * 把 capture_mode 从 "master" 改回 "professional"（super_raw 节点只认 CAPMODE_PROFESSIONAL）。
     */
    private static final java.util.concurrent.atomic.AtomicBoolean superLogged =
        new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean apsModeLogged =
        new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean rawValueLogged =
        new java.util.concurrent.atomic.AtomicBoolean();

    /** 1+15 algo_switch_config 的 master 拍照节（算法白名单与 lafa professional 一致）。 */
    private static final String MASTER_CAPTURE =
        "{\"mode\":\"master\",\"entity\":[{\"id\":0,\"enable\":1,"
        + "\"aps_algo_blurless\":0,\"aps_algo_bokeh\":0,\"aps_algo_hdr\":0,"
        + "\"aps_algo_lowlight_hdr\":0,\"aps_algo_raw_hdr\":0,\"aps_algo_pf\":0,"
        + "\"aps_algo_fusion\":0,\"aps_algo_rectify\":1,\"aps_algo_supernight\":0,"
        + "\"aps_algo_superphoto\":0,\"aps_algo_watermark\":1,\"aps_algo_face_beauty\":0,"
        + "\"aps_algo_rotate_mirror\":1,\"aps_algo_filter\":1,\"aps_algo_single_blur\":0,"
        + "\"aps_algo_upscale\":1,\"aps_algo_video_blur\":0,\"aps_algo_super_text\":0,"
        + "\"aps_algo_face_info\":1,\"aps_algo_dered_eye\":0,\"aps_algo_super_raw\":1,"
        + "\"aps_algo_raw2yuv\":1,\"aps_algo_basic_tone\":1,\"aps_algo_cfr\":1,"
        + "\"aps_algo_hdr_transform\":1,\"aps_algo_mfnr\":1},"
        + "{\"id\":1,\"enable\":1,\"aps_algo_none\":1}]}";

    /** 1+15 algo_switch_config 的 master 预览节。 */
    private static final String MASTER_PREVIEW =
        "{\"mode\":\"master\",\"entity\":[{\"id\":0,\"camera_num\":1,"
        + "\"separate_preview_video\":0,\"pipelines\":{\"preview\":{\"enable\":1,"
        + "\"master_input_width\":1440,\"master_input_height\":1080,"
        + "\"slave_input_width\":0,\"slave_input_height\":0,"
        + "\"third_input_width\":0,\"third_input_height\":0,"
        + "\"output_width\":1440,\"output_height\":1080,\"skip_frame_cnt\":0,"
        + "\"pipeline_copy_from\":\"\",\"algonode_copy_from\":\"\","
        + "\"algo_list\":[\"preview_default\"]},\"video\":{\"enable\":0},"
        + "\"asd\":{\"enable\":0}}}]}";

    private static File marker;
    private static long checkedAt;
    private static boolean on;
    /** M1.1b：master-only + 候选已挂载 + 未回滚（{@link MasterX10Controller#masterActive()}）。 */
    private static boolean active;
    /**
     * XPAN 开关（第 268 轮定位、第 287 轮收口）：XPAN 的「物理滤镜」列表要 master 的算法/采集配置，
     * 但**不要**「大师身份」的 vendor tag（版本号/HQ RAW/一加 15 那五条）。大师关、XPAN 开时只补前者。
     */
    private static boolean xpan;
    private static boolean logged;
    /** algo_switch_config 补节只记一次（与 vendor tag 的日志分开，方便验证两处都生效）。 */
    private static boolean algoLogged;
    private static boolean probed;


    private MasterModeUnlock() {}

    public static void installCamera(ClassLoader classLoader) {
        marker = new File(ROOT, "master_mode");
        refresh();
        Log.guard(TAG, "APS vendor tag patch", () -> {
            Class<?> helper = XposedHelpers.findClass(UPDATE_HELPER, classLoader);
            XposedHelpers.findAndHookMethod(helper, "getValidConfigData", Context.class, String.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        patch(param);
                    }
                });
            Log.i(TAG, "installed, master_requested=" + on + ", xpan=" + xpan
                + ", master_active=" + active
                + ", candidate=" + (MasterX10Controller.candidateReady() ? "mounted" : "absent")
                + ", rollback=" + MasterX10Controller.rollbackFlag()
                + ", version=" + version());
        });
        // 第 268 轮：XPAN 与大师解耦。M1.1b 起身份 tag 只在 active 时写（patch()），
        // master 关 / master+xpan / 候选没挂 / 回滚 时 la.l0.W() 必须为假；这个 hook 当兜底，
        // 防止以后又有人把版本号写回去。
        Log.guard(TAG, "master gate", () -> installMasterGate(classLoader));
        // 只读探针：确认相机最后读到的值（APS tag -> CameraConfig 这条链有没有通）。
        Log.guard(TAG, "CameraConfig probe", () -> {
            Class<?> config = XposedHelpers.findClass(CAMERA_CONFIG, classLoader);
            XposedHelpers.findAndHookMethod(config, "w", String.class, boolean.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (probed || !KEY_VERSION.equals(param.args[0])) return;
                        probed = true;
                        Log.i(TAG, "CameraConfig " + KEY_VERSION + " = " + param.getResult());
                    }
                });
        });
        // 大师成片的 Ultra HDR（ProXDR 增益图）。
        // 照片模式：PhotoMode.onConfigure 读 UConfigureKeys.ULTRA_HDR_ENABLE=="on" → mbUltraHdrEnable=true，
        // 决策里才有 aps_algo_fb_hdr_convert + aps_algo_hdr_transform（超 HDR 增益图）。
        // 专业/大师模式：ProfessionalMode.onConfigure 读到的是 off，所以决策只有
        // [mfnr, cfr, rotate_mirror, upscale]，成片没有增益图 → 相册里没有 ProXDR 标记。
        // 这里把专业模式的会话 tag / 每次拍照的请求 tag 都补成 true（marker master_ultrahdr_off 可关）。
        Log.guard(TAG, "professional ultra hdr", () -> installUltraHdr(classLoader));
        // 大师 RAW：master active 时安装（改走专业模式 super_raw 单帧链路）。
        // M1.1b 只记录安装状态，不拍 RAW、不改路由；M1.2 整套禁用。
        Log.guard(TAG, "master raw super", () -> installRawSuper(classLoader));
        // 大师快门放行（默认常开，续四十二；原为 marker master_shutter_bypass）。
        // HSProfessionalCapMode.onCameraShutterButtonClick（um.n.Gf）里：
        //   if (Ce() && !isTalkBack) { log "return"; return true; }
        // Ce() = super.Ce()（触摸拍摄开关） && CaptureParamView.K() > -1 && X3() && Jc()。
        // lafa 的 SAT master 天生让 Ce() 为真，快门被当成「参数面板没关」直接吞掉。
        // 这里只在 Gf 调用的第一次 Ce() 上答假（ThreadLocal 限定），放行到正常拍照路径。
        Log.guard(TAG, "master shutter bypass", () -> {
            Class<?> mode = XposedHelpers.findClass("um.n", classLoader);
            final ThreadLocal<Integer> ceCalls = new ThreadLocal<>();
            de.robv.android.xposed.XposedBridge.hookAllMethods(mode, "Gf",
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        ceCalls.set(0);
                    }
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        ceCalls.remove();
                    }
                });
            de.robv.android.xposed.XposedBridge.hookAllMethods(mode, "Ce",
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        Integer n = ceCalls.get();
                        if (n == null) return;
                        if (n == 0) {
                            if (Boolean.TRUE.equals(p.getResult())) {
                                p.setResult(Boolean.FALSE);
                                Log.i(TAG, "shutter bypass: Ce() -> false");
                            }
                        }
                        ceCalls.set(n + 1);
                    }
                });
            Log.i(TAG, "shutter bypass installed");
        });
        // 实验（marker master_hdr_force）：直接把「预览 HDR transform」的配置读点答真，
        // 看会话的 mbPreviewHdrTransformEnable 会不会跟着变。
        Log.guard(TAG, "hdr force probe", () -> {
            if (!hdrForce()) return;
            Class<?> config = XposedHelpers.findClass(CAMERA_CONFIG, classLoader);
            for (java.lang.reflect.Method m : config.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                if (pt.length < 1 || pt[0] != String.class) continue;
                if (m.getReturnType() != boolean.class) continue;
                try {
                    de.robv.android.xposed.XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam p) {
                            if ("com.oplus.camera.preview.hdr.transform.support".equals(p.args[0])) {
                                p.setResult(Boolean.TRUE);
                                String line = "FORCE " + p.method.getName() + " = true";
                                if (setLog.add(line)) Log.i(TAG, line);
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
            // E(mode, int, surface, size) 是「按模式配置预览表面」的入口；照片模式在里面
            // 会算出 HLG/1010102 并调 D(...)，大师模式算出来是 SDR，所以 D 根本不调用。
            // 这里在 E 之后补一次 D(surface, size, HLG, RGBA1010102)。
            Class<?> hdrE = XposedHelpers.findClassIfExists("co.l0", classLoader);
            if (hdrE != null) {
                try {
                    de.robv.android.xposed.XposedBridge.hookAllMethods(hdrE, "E",
                        new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                if (!hdrForce()) return;
                                if (p.args.length < 4 || p.args[2] == null || p.args[3] == null) return;
                                try {
                                    XposedHelpers.callMethod(p.thisObject, "D",
                                        p.args[2], p.args[3], 302383104, 43);
                                    Log.i(TAG, "FORCE preview surface -> HLG/1010102 after E");
                                } catch (Throwable error) {
                                    Log.e(TAG, "call D after E", error);
                                }
                            }
                        });
                } catch (Throwable error) {
                    Log.e(TAG, "hook E", error);
                }
            }
            // 关键：照片模式用 D(surface, size, 302383104 /*HLG P3*/, 43 /*RGBA_1010102*/)
            // 把预览表面配成 10bit HDR；大师模式没有这步。marker 开时补上。
            Class<?> hdrSurface = XposedHelpers.findClassIfExists("co.l0", classLoader);
            if (hdrSurface != null) {
                try {
                    de.robv.android.xposed.XposedBridge.hookAllMethods(hdrSurface, "D",
                        new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam p) {
                                if (!hdrForce()) return;
                                if (p.args.length < 4) return;
                                if (Integer.valueOf(302383104).equals(p.args[2])
                                    && Integer.valueOf(43).equals(p.args[3])) return;
                                Log.i(TAG, "FORCE preview surface ds=" + p.args[2] + " fmt=" + p.args[3]
                                    + " -> HLG(302383104)/RGBA1010102(43)");
                                p.args[2] = 302383104;
                                p.args[3] = 43;
                            }
                        });
                } catch (Throwable error) {
                    Log.e(TAG, "hook preview surface hdr", error);
                }
            }
            // PreviewHDRControl（7.006.424: co.l0，原 bo.f0）里设置预览 surface/dataspace 的调用，先记参数。
            Class<?> hdr = XposedHelpers.findClassIfExists("co.l0", classLoader);
            if (hdr != null) {
                for (String mn : new String[] {"s", "u", "x", "D", "E"}) {
                    try {
                        de.robv.android.xposed.XposedBridge.hookAllMethods(hdr, mn,
                            new XC_MethodHook() {
                                @Override protected void afterHookedMethod(MethodHookParam p) {
                                    StringBuilder sb = new StringBuilder("HDRC " + p.method.getName());
                                    for (Object a : p.args) {
                                        sb.append(' ').append(a instanceof android.view.Surface ? "Surface" : a);
                                    }
                                    String line = sb.toString();
                                    if (setLog.add(line)) Log.i(TAG, line);
                                }
                            });
                    } catch (Throwable ignored) {
                    }
                }
            }
            // PreviewHDRControl 的 override：i=启用, j=dataspace, k=format。
            // 照片模式 E() 里走的就是这组值；大师模式 i=false 所以退回 SDR。
            Class<?> hdrCtl = XposedHelpers.findClassIfExists("co.l0", classLoader);
            if (hdrCtl != null) {
                try {
                    de.robv.android.xposed.XposedBridge.hookAllConstructors(hdrCtl,
                        new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                if (!hdrForce()) return;
                                try {
                                    XposedHelpers.setBooleanField(p.thisObject, "i", true);
                                    XposedHelpers.setIntField(p.thisObject, "j", 302383104);
                                    XposedHelpers.setIntField(p.thisObject, "k", 43);
                                    Log.i(TAG, "FORCE PreviewHDRControl override i/j/k");
                                } catch (Throwable error) {
                                    Log.e(TAG, "set override", error);
                                }
                            }
                        });
                } catch (Throwable error) {
                    Log.e(TAG, "hook co.l0 ctor", error);
                }
            }
            // 应用侧 BaseMode.ze()（字段 u2）：HDR 预览变换的总开关，照片 true / 大师 false。
            Class<?> appMode = XposedHelpers.findClassIfExists(
                "com.oplus.camera.module.BaseMode", classLoader);
            if (appMode != null) {
                try {
                    de.robv.android.xposed.XposedBridge.hookAllMethods(appMode, "ze",
                        new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                if (!hdrForce()) return;
                                if (Boolean.TRUE.equals(p.getResult())) return;
                                p.setResult(Boolean.TRUE);
                                String line = "FORCE ze() = true";
                                if (setLog.add(line)) Log.i(TAG, line);
                            }
                        });
                } catch (Throwable error) {
                    Log.e(TAG, "hook ze", error);
                }
            }
            // SDK 的 CameraConfigHelper.getConfigValue(Key, def)：把预览 HDR 相关的配置读点答真，
            // 让 APS 真正走预览 HDR 变换（不然只是表面 HLG、内容是 SDR，会偏绿）。
            Class<?> helper = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.producer.info.CameraConfigHelper", classLoader);
            if (helper != null) {
                try {
                    de.robv.android.xposed.XposedBridge.hookAllMethods(helper, "getConfigValue",
                        new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                if (!hdrForce()) return;
                                if (p.args.length < 1 || p.args[0] == null) return;
                                String key = String.valueOf(p.args[0]).toUpperCase();
                                if (!key.contains("PREVIEW_HDR")) return;
                                if (Boolean.TRUE.equals(p.getResult())) return;
                                p.setResult(Boolean.TRUE);
                                String line = "FORCE cfg " + key + " = true";
                                if (setLog.add(line)) Log.i(TAG, line);
                            }
                        });
                } catch (Throwable error) {
                    Log.e(TAG, "hook CameraConfigHelper", error);
                }
            }
            // 真正的开关：SDK 的 BaseMode.isPreviewHdrTransformEnable(cameraType)。
            // 它 = isPreviewHdrEnable(cameraType) && KEY_PREVIEW_HDR_TRANSFORM_SUPPORT。
            Class<?> sdkMode = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.producer.mode.BaseMode", classLoader);
            if (sdkMode != null) {
                try {
                    de.robv.android.xposed.XposedBridge.hookAllMethods(sdkMode,
                        "isPreviewHdrTransformEnable", new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                String mode = "";
                                try {
                                    mode = (String) XposedHelpers.callMethod(p.thisObject, "getModeName");
                                } catch (Throwable ignored) {
                                }
                                if (p.getResult().equals(Boolean.TRUE)) return;
                                if (!mode.contains("professional") && !mode.contains("master")) return;
                                p.setResult(Boolean.TRUE);
                                String line = "FORCE sdk " + mode + " previewHdrTransform = true";
                                if (setLog.add(line)) Log.i(TAG, line);
                            }
                        });
                } catch (Throwable error) {
                    Log.e(TAG, "hook sdk preview hdr", error);
                }
            }
            Class<?> wg = XposedHelpers.findClassIfExists("ah.f", classLoader);
            if (wg != null) {
                de.robv.android.xposed.XposedBridge.hookAllConstructors(wg, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            java.lang.reflect.Field f = wg.getDeclaredField("X");
                            f.setAccessible(true);
                            f.setBoolean(null, true);
                            Log.i(TAG, "FORCE ah.f.X = true");
                        } catch (Throwable error) {
                            Log.e(TAG, "set ah.f.X", error);
                        }
                    }
                });
            }
        });
        // 实验（marker master_hdr_probe）：列出 ConfigureKey 枚举与 PreviewConfig 字段，
        // 并把 setParameter 的调用记下来（photo / master 各跑一次对比）。
        Log.guard(TAG, "hdr param probe", () -> {
            if (!new File(ROOT, "master_hdr_probe").exists()) return;
            Class<?> key = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.CameraParameter$ConfigureKey", classLoader);
            if (key != null && key.isEnum()) {
                for (Object c : key.getEnumConstants()) {
                    String n = ((Enum<?>) c).name();
                    if (n.contains("HDR") || n.contains("PREVIEW") || n.contains("BIT") || n.contains("TRANSFORM")) {
                        Log.i(TAG, "KEY " + n);
                    }
                }
            }
            Class<?> pc = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.CameraDeviceConfig$PreviewConfig", classLoader);
            if (pc != null) {
                for (java.lang.reflect.Field f : pc.getDeclaredFields()) {
                    Log.i(TAG, "PCFG " + f.getType().getSimpleName() + " " + f.getName());
                }
                for (java.lang.reflect.Constructor<?> ctor : pc.getDeclaredConstructors()) {
                    Log.i(TAG, "PCTOR " + java.util.Arrays.toString(ctor.getParameterTypes()));
                }
            }
            Class<?> builder = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.CameraDeviceConfig$Builder", classLoader);
            if (builder == null) builder = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.common.parameter.SdkCameraDeviceConfig$Builder", classLoader);
            if (builder != null) {
                for (java.lang.reflect.Method m : builder.getDeclaredMethods()) {
                    if (!"setParameter".equals(m.getName())) continue;
                    try {
                        de.robv.android.xposed.XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override protected void beforeHookedMethod(MethodHookParam p) {
                                if (p.args.length < 2 || p.args[1] == null) return;
                                if (!hdrForce()) return;
                                String key = String.valueOf(p.args[0]);
                                if (key.contains("com.oplus.camera.preview.hdr.enable")) {
                                    if (Boolean.TRUE.equals(p.args[1])) return;
                                    p.args[1] = Boolean.TRUE;
                                    Log.i(TAG, "FORCE preview.hdr.enable = true");
                                } else if (key.contains("com.oplus.feature.ultra.hdr.enable")) {
                                    if ("on".equals(p.args[1])) return;
                                    p.args[1] = "on";
                                    Log.i(TAG, "FORCE ultra.hdr.enable = on");
                                }
                            }
                        });
                        de.robv.android.xposed.XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override protected void afterHookedMethod(MethodHookParam p) {
                                String line = "PARAM " + p.args[0] + "=" + p.args[1];
                                if (setLog.add(line)) Log.i(TAG, line);
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        // 实验（marker master_hdr_probe）：把建会话那个 SDK 配置对象的 setter 全列出来。
        Log.guard(TAG, "hdr builder probe", () -> {
            if (!new File(ROOT, "master_hdr_probe").exists()) return;
            for (String name : new String[] {
                "com.oplus.ocs.camera.common.parameter.SdkCameraDeviceConfig$Builder",
                "com.oplus.ocs.camera.CameraDeviceConfig$Builder",
                "com.oplus.ocs.camera.CameraDeviceConfigAdapter"}) {
                Class<?> type = XposedHelpers.findClassIfExists(name, classLoader);
                if (type == null) { Log.i(TAG, "PROBE missing " + name); continue; }
                for (java.lang.reflect.Method m : type.getDeclaredMethods()) {
                    if (type.getSimpleName().contains("Builder") || type.getSimpleName().contains("Adapter")) {
                        Log.i(TAG, "ALL " + type.getSimpleName() + "#" + m.getName()
                            + java.util.Arrays.toString(m.getParameterTypes()));
                    }
                    if (m.getName().toLowerCase().contains("hdr")
                        || m.getName().toLowerCase().contains("preview")
                        || m.getName().toLowerCase().contains("bit")
                        || m.getName().toLowerCase().contains("dataspace")) {
                        Log.i(TAG, "PROBE " + name + "#" + m.getName()
                            + java.util.Arrays.toString(m.getParameterTypes()));
                    }
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length == 1 && pt[0] == boolean.class) {
                        final String label = type.getSimpleName() + "#" + m.getName();
                        try {
                            de.robv.android.xposed.XposedBridge.hookMethod(m,
                                new XC_MethodHook() {
                                    @Override protected void afterHookedMethod(MethodHookParam p) {
                                        String line = "SET " + label + "=" + p.args[0];
                                        if (setLog.add(line)) Log.i(TAG, line);
                                    }
                                });
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        });
        // 实验（marker master_preview_hdr）：把专业模式的「预览 HDR transform」支持函数答真，
        // 看大师取景器会不会走普通拍照那条 HDR 预览（显示端进 EDR），从而不再发白。
        Log.guard(TAG, "preview hdr probe", () -> installSupportProbe(classLoader));
    }

    /**
     * 第 268 轮：大师总闸 {@code la.l0.W()}（= CameraConfig 的 master.mode.version > 0）。
     *
     * <p>XPAN 的「物理滤镜」列表由 IPU 按模式下发，只有 master 配置在场时才有内容；
     * 但同一个总闸也决定「专业」是否显示成「大师」。这里把它拆开：vendor 表保留 master 配置，
     * W() 在「大师关、XPAN 开」时答假，界面保持专业，不出现大师入口/影调/效果菜单。
     */
    private static final java.util.concurrent.atomic.AtomicBoolean gateLogged =
        new java.util.concurrent.atomic.AtomicBoolean();

    private static void installMasterGate(ClassLoader classLoader) {
        // 7.006.424: la.l0 -> pa.s0, W()Z -> a0()Z（同 ints [1,0,0]、同 CameraConfig.j(String,Z)F）。
        Class<?> clazz = XposedHelpers.findClassIfExists("pa.s0", classLoader);
        if (clazz == null) {
            Log.i(TAG, "master gate: pa.s0 not found, skipped");
            return;
        }
        XposedHelpers.findAndHookMethod(clazz, "a0", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (active || !xpan) return;
                if (Boolean.TRUE.equals(param.getResult()) && gateLogged.compareAndSet(false, true)) {
                    Log.i(TAG, "master gate: pa.s0.a0() -> false (XPAN on, master UI off)");
                }
                param.setResult(Boolean.FALSE);
            }
        });
        Log.i(TAG, "master gate installed");
    }

    private static final String SUPPORT_KEY = "func_support_preview_hdr";
    private static boolean supportProbed;
    private static final java.util.Set<String> setLog =
        java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private static final java.util.Set<String> supportDump =
        java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static void installSupportProbe(ClassLoader classLoader) {
        for (String id : new String[] {"BaseMode", "ProMode", "PhotoMode", "GrMode"}) {
            Class<?> type;
            try {
                type = local.jiege.hook.common.Symbols.get().cls(id);
            } catch (Throwable ignored) {
                continue;
            }
            if (type == null) continue;
            try {
                XposedHelpers.findAndHookMethod(type, "getSupportFunction", String.class,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            String key = (String) param.args[0];
                            if (new File(ROOT, "master_support_dump").exists()) {
                                String line = "SUP|" + param.thisObject.getClass().getName() + "|" + key
                                    + "|" + param.getResult();
                                if (supportDump.add(line)) Log.i(TAG, line);
                            }
                            boolean renderLut = "key_support_preview_render_lut".equals(key);
                            boolean hdrKey = SUPPORT_KEY.equals(key)
                                || "func_support_hdr_transform".equals(key)
                                || "key_support_hdr_upper_transform".equals(key);
                            if (!hdrKey && !renderLut) return;
                            if (!supportProbed) {
                                supportProbed = true;
                                Log.i(TAG, "support " + param.thisObject.getClass().getName()
                                    + "." + key + " = " + param.getResult());
                            }
                            if (renderLut && new File(ROOT, "master_no_preview_lut").exists()) {
                                param.setResult(Boolean.FALSE);
                                if (supportProbed) Log.i(TAG, "forced " + key + " = false");
                            } else if (hdrKey && new File(ROOT, "master_preview_hdr").exists()) {
                                param.setResult(Boolean.TRUE);
                                if (supportProbed) Log.i(TAG, "forced " + key + " = true");
                            }
                        }
                    });
            } catch (Throwable ignored) {
                // 该类没有覆写这个方法，跳过。
            }
        }
    }

    /**
     * 大师预览的旧「强制预览 HDR」钩子：**默认关**，只有 marker {@code master_hdr_force} 才开。
     *
     * <p>2026-11-12（续四十二）：SAT master 必须关掉这组钩子。之前的 23:25/23:27 两次进程死亡
     * 就是「SAT 配置 + 强制预览 HDR」冲突；关掉后 SAT master 预览 45 秒+ 稳定、拍照成功。
     * 所以这里不再由 {@code master_mode} 打开，只认独立的 opt-in marker（做实验时才用）。
     *
     * <p>旧注释（续五）：64³ 大师表只有 HDR(HLG) 表面下才能和成片对上，所以曾把它和大师模式绑在一起。
     */
    private static boolean hdrForce() {
        if (new File(ROOT, "master_hdr_off").exists()) return false;
        return new File(ROOT, "master_hdr_force").exists();
    }

    /**
     * M1.1b：rawSuper 只在 master active（master-only + 候选已挂 + 未回滚）时安装。
     *
     * <p>本阶段**不改 RAW 路由**，只记录安装状态；M1.2 会把整套 rawSuper
     * （{@code la()} raw→super_raw + {@code getApsModeName} master→professional）
     * 作为独立变量禁用。
     */
    private static boolean rawSuper() {
        return active;
    }

    /**
     * 旧 TAGS_15 的取值（hq.raw 强制 0）。M1.1b 只被 {@link #LEGACY_TAGS15_ENABLED}
     * / {@link #LEGACY_HQ_RAW_ENABLED} 的关闭分支引用，正常路径不会调用；保留是为了
     * M2/M3 逐项评估时有据可查，不是随身份写入。
     */
    private static String tagValue(String key, String value) {
        if ("com.oplus.feature.master.hq.raw.support".equals(key)) return "0";
        return value;
    }

    /**
     * 实验（marker {@code master_raw_super}）：大师的 RAW 交给专业模式的 super_raw 链路。
     *
     * <p>{@code BaseMode.la()} 是 raw_value 的唯一出口（{@code um.z.Y7} 组装 configure 时调用，
     * classes12.txt:1ea32a）。大师选「RAW」时它返回 "raw"，而决策表里没有 raw 分支
     * （只有 hq_raw / jpg_max / super_raw / none），所以改成 "super_raw" 就能命中
     * {@code ALGO_SUPER_RAW_NOLINT}。只在 {@code um.n}（大师）实例上改，其它模式不动。
     */
    private static void installRawSuper(ClassLoader classLoader) {
        if (!rawSuper()) return;
        Class<?> base = XposedHelpers.findClassIfExists(
            "com.oplus.camera.module.BaseMode", classLoader);
        Class<?> master = XposedHelpers.findClassIfExists("um.n", classLoader);
        if (base == null || master == null) {
            Log.i(TAG, "raw super: BaseMode/um.n not found, base=" + base + ", master=" + master);
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(base, "la", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!master.isInstance(param.thisObject)) return;
                    // M1.1b 只记录真实的 raw_value；本阶段不拍 RAW、不把 hook 已安装
                    // 当成「原生大师链已走通」。
                    Object value = param.getResult();
                    if (rawValueLogged.compareAndSet(false, true)) {
                        Log.i(TAG, "raw super: master BaseMode.la() -> " + value
                            + " (recorded only; RAW not exercised in M1.1b)");
                    }
                    if (!"raw".equals(value)) return;
                    param.setResult("super_raw");
                    if (superLogged.compareAndSet(false, true)) {
                        Log.i(TAG, "raw super: master BaseMode.la() raw -> super_raw (M1.2 removal item)");
                    }
                }
            });
            installApsModeName(classLoader);
            Log.i(TAG, "raw super: hook installed (M1.2 removal item; RAW routing unchanged in M1.1b)");
        } catch (Throwable error) {
            Log.e(TAG, "hook BaseMode.la", error);
        }
    }

    /**
     * 把 APS 的 {@code capture_mode} 从 "master" 改回 "professional"。
     *
     * <p>决策节点 {@code ALGO_SUPER_RAW_NOLINT} 的条件是
     * {@code captureMode == APS_CAPMODE_PROFESSIONAL && rawValue == "super_raw"}；
     * 2026-11-14 实测：只置 {@code sat.support=0} 不够——{@code ApsDataConvert.getApsModeName}
     * 先看 {@code isSupportMasterModeV1()}，为假时直接返回 "master"（SDK 22cb50-22cb84），
     * 于是 doProcessImages 仍是 captureMode 33 + ALGO_NONE，RAW 帧没人编码 → 0B。
     * 这里只在结果为 "master" 时改写，其它模式不受影响。
     */
    private static void installApsModeName(ClassLoader classLoader) {
        Class<?> clazz = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.consumer.ApsDataConvert", classLoader);
        if (clazz == null) {
            clazz = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.consumer.ApsDataConvert", classLoader.getParent());
        }
        if (clazz == null) {
            Log.i(TAG, "raw super: ApsDataConvert not found");
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(clazz, "getApsModeName", String.class, int.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!"master".equals(param.getResult())) return;
                        param.setResult("professional");
                        if (apsModeLogged.compareAndSet(false, true)) {
                            Log.i(TAG, "raw super: capture_mode master -> professional");
                        }
                    }
                });
        } catch (Throwable error) {
            Log.e(TAG, "hook getApsModeName", error);
        }
    }

    /**
     * 大师成片是否开 Ultra HDR（ProXDR）：**默认关**，只有 marker {@code master_ultrahdr_try} 才试。
     *
     * <p>2026-11-10 实测：professional 的拍摄决策是配置表定死的
     * `[aps_algo_mfnr, aps_algo_cfr, aps_algo_rotate_mirror, aps_algo_upscale]`，
     * 把 `mbUltraHdrEnable` 强答真**不改决策**、却会让快门拍完没有文件（静默失败）。
     * 所以这里默认不插手，只留一个 opt-in 开关给后续做「决策表/原生」那条路。
     */
    private static boolean ultraHdrWanted() {
        return new File(ROOT, "master_ultrahdr_try").exists()
            && !new File(ROOT, "master_ultrahdr_off").exists();
    }

    private static void installUltraHdr(ClassLoader classLoader) {
        Class<?> pro = XposedHelpers.findClassIfExists(
            "com.oplus.ocs.camera.producer.mode.ProfessionalMode", classLoader);
        if (pro == null) {
            Class<?> sdkPro = XposedHelpers.findClassIfExists(
                "com.oplus.ocs.camera.producer.mode.ProfessionalMode",
                classLoader.getParent());
            if (sdkPro == null) {
                Log.i(TAG, "ProfessionalMode not found");
                return;
            }
            pro = sdkPro;
        }
        final Class<?> type = pro;
        // 会话级：ApsRequestTag.mbUltraHdrEnable
        try {
            de.robv.android.xposed.XposedBridge.hookAllMethods(type, "onConfigure",
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!ultraHdrWanted()) return;
                        for (Object arg : param.args) {
                            if (arg == null) continue;
                            try {
                                XposedHelpers.setBooleanField(arg, "mbUltraHdrEnable", true);
                                if (ultraLogged.add("session")) {
                                    Log.i(TAG, "FORCE professional mbUltraHdrEnable = true (session)");
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
        } catch (Throwable error) {
            Log.e(TAG, "hook ProfessionalMode.onConfigure", error);
        }
        // 请求级：CameraRequestTag.mbUltraHdrEnable（专业模式本来根本不写这个字段）
        try {
            de.robv.android.xposed.XposedBridge.hookAllMethods(type, "updateStageParameter",
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!ultraHdrWanted()) return;
                        for (Object arg : param.args) {
                            if (arg == null) continue;
                            try {
                                XposedHelpers.setBooleanField(arg, "mbUltraHdrEnable", true);
                                if (ultraLogged.add("request")) {
                                    Log.i(TAG, "FORCE professional mbUltraHdrEnable = true (request)");
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                });
        } catch (Throwable error) {
            Log.e(TAG, "hook ProfessionalMode.updateStageParameter", error);
        }
    }

    private static final java.util.Set<String> ultraLogged =
        java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static String version() {
        return VERSION;
    }

    private static void patch(XC_MethodHook.MethodHookParam param) {
        refresh();
        // 第 268 轮：XPAN 的物理滤镜列表来自大师胶片滤镜集。master 关、XPAN 开时仍要补
        // master 算法/采集配置，否则 IPU 的 xpan 项为 0，一进 XPAN 就 IndexOutOfBounds。
        // M1.1b：master 只在 active（master-only + 候选已挂 + 未回滚）时写身份；
        // master+xpan / 候选没挂 / 回滚 都走 xpan-only 或直接返回，绝不写身份。
        if (!active && !xpan) return;
        Object result = param.getResult();
        if (!(result instanceof String)) return;
        String json = stripBom((String) result);
        if (json.isEmpty()) return;
        // algo_switch_config：master active 时由 M1.1a 候选提供两个 master 节，运行时不再补；
        // xpan-only 仍补旧的 1+15 节（M1.0b 行为，XPAN 物理滤镜需要）。
        if (json.contains("\"aps_capture_configs\"")) {
            if (active) {
                if (!algoLogged) {
                    algoLogged = true;
                    Log.i(TAG, "master algo: mounted M1.1a candidate supplies the master sections; "
                        + "runtime algo patch skipped");
                }
                return;
            }
            String patched = patchAlgoSwitch(json);
            if (patched != null) {
                param.setResult(patched);
                if (!algoLogged) {
                    algoLogged = true;
                    Log.i(TAG, "patched algo_switch_config: master capture + preview sections (xpan-only)");
                }
            }
            return;
        }
        try {
            JSONArray data;
            JSONObject root = null;
            if (json.charAt(0) == '[') {
                data = new JSONArray(json);
            } else if (json.charAt(0) == '{') {
                root = new JSONObject(json);
                data = root.optJSONArray("file_data");
            } else {
                return;
            }
            // 只改 vendor tag 表：其它配置（模式表、特性表）里没有 VendorTag，直接放过。
            if (data == null || data.length() == 0) return;
            JSONObject first = data.optJSONObject(0);
            if (first == null || first.optString("VendorTag").isEmpty()) return;

            Map<String, JSONObject> existing = new HashMap<>();
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                if (item != null) existing.put(item.optString("VendorTag"), item);
            }
            int changed = 0;
            if (active) {
                // M1.1b：身份单独写入，只有这一条。
                changed += writeIdentity(data, existing);
                // 其它功能各自门控；本阶段常量全 false，不写 TAGS_15/hq.raw/force_super_raw。
                if (LEGACY_TAGS15_ENABLED) {
                    for (String[] tag : TAGS_15) {
                        JSONObject item = existing.get(tag[0]);
                        if (item == null) {
                            item = new JSONObject();
                            item.put("VendorTag", tag[0]);
                            data.put(item);
                            existing.put(tag[0], item);
                        }
                        item.put("Type", tag[1]);
                        item.put("Count", "1");
                        item.put("Value", tagValue(tag[0], tag[2]));
                        changed++;
                    }
                }
                if (LEGACY_HQ_RAW_ENABLED) {
                    changed += putTag(data, existing,
                        "com.oplus.feature.master.hq.raw.support",
                        tagValue("com.oplus.feature.master.hq.raw.support", "1"), true);
                }
                if (LEGACY_FORCE_SUPER_RAW_ENABLED) {
                    // M1.0b 修复：force_super_raw 只在大师真开时写；本阶段门控关闭，不写。
                    changed += putTag(data, existing, KEY_FORCE_SUPER_RAW, "0", true);
                }
            } else {
                // xpan-only（master 关或 master+xpan 被拒）：M1.0b 的既有行为，不写身份。
                // 第 268/287 轮：XPAN 的物理滤镜列表要 master 的算法/采集配置，但不要大师身份；
                // 哈苏橙快门是 XPAN/专业既有外观（第 60 轮），这里保持，不随 master 身份写。
                // 实验（marker master_style_ui）：打开原厂「新版效果 UI」。
                if (STYLE_UI.exists()) {
                    JSONObject item = existing.get(KEY_STYLE_UI);
                    if (item == null) {
                        item = new JSONObject();
                        item.put("VendorTag", KEY_STYLE_UI);
                        data.put(item);
                        existing.put(KEY_STYLE_UI, item);
                    }
                    item.put("Type", "Byte");
                    item.put("Count", "1");
                    item.put("Value", "1");
                    changed++;
                }
                // 第 60 轮（marker master_hasselblad_off 可关）：哈苏风格总闸 → 快门换成哈苏橙。
                changed += putTag(data, existing, KEY_HASSELBLAD, "1", !HASSELBLAD_OFF.exists());
                // 第63轮：新版大师效果 UI 同时启用原厂双层铭牌；保留旧 opt-in 兼容。
                changed += putTag(data, existing, KEY_FILTER_LABEL, "1",
                    !FILTER_LABEL_OFF.exists() && (STYLE_UI.exists() || FILTER_LABEL.exists()));
            }
            if (changed == 0) return;
            param.setResult(root != null ? root.toString() : data.toString());
            if (!logged) {
                logged = true;
                if (active) {
                    Log.i(TAG, "patched identity only: " + KEY_VERSION + "=" + version()
                        + " (M1.1b; tags15=" + LEGACY_TAGS15_ENABLED
                        + ", hq.raw=" + LEGACY_HQ_RAW_ENABLED
                        + ", force_super_raw=" + LEGACY_FORCE_SUPER_RAW_ENABLED + ")");
                } else {
                    Log.i(TAG, "patched " + changed + " vendor tags, master version off "
                        + "(xpan-only, no identity tags)");
                }
            }
        } catch (Throwable error) {
            Log.e(TAG, "patch config", error);
        }
    }

    /**
     * M1.1b 的唯一身份写入：{@code com.oplus.feature.master.mode.version=2.0}。
     * 不附带 hq.raw / TAGS_15 / force_super_raw / 哈苏 / 铭牌 / 新版效果 UI。
     */
    private static int writeIdentity(JSONArray data, Map<String, JSONObject> existing)
        throws Exception {
        JSONObject item = existing.get(KEY_VERSION);
        if (item == null) {
            item = new JSONObject();
            item.put("VendorTag", KEY_VERSION);
            data.put(item);
            existing.put(KEY_VERSION, item);
        }
        item.put("Type", "Float");
        item.put("Count", "1");
        item.put("Value", version());
        return 1;
    }

    /** 往 vendor tag 表里写一条 Byte=1（marker 不存在时什么都不做），返回写入条数。 */
    private static int putTag(JSONArray data, Map<String, JSONObject> existing, String key,
                              String value, boolean enable) throws Exception {
        if (!enable) return 0;
        JSONObject item = existing.get(key);
        if (item == null) {
            item = new JSONObject();
            item.put("VendorTag", key);
            data.put(item);
            existing.put(key, item);
        }
        item.put("Type", "Byte");
        item.put("Count", "1");
        item.put("Value", value);
        return 1;
    }

    /** 把 1+15 的 master 拍照/预览节插进 lafa 的 algo_switch_config（已有就不动）。 */
    private static String patchAlgoSwitch(String json) {
        try {
            JSONObject root = new JSONObject(stripComments(json));
            boolean changed = addMode(root.optJSONArray("aps_capture_configs"), MASTER_CAPTURE);
            changed |= addMode(root.optJSONArray("aps_preview_configs"), MASTER_PREVIEW);
            return changed ? root.toString() : null;
        } catch (Throwable error) {
            Log.e(TAG, "patch algo switch", error);
            return null;
        }
    }

    private static boolean addMode(JSONArray arr, String section) throws Exception {
        if (arr == null) return false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item != null && "master".equals(item.optString("mode"))) return false;
        }
        arr.put(new JSONObject(section));
        return true;
    }

    /** 去掉 // 行注释（跳过字符串里的 //），org.json 不吃注释。 */
    private static String stripComments(String text) {
        StringBuilder out = new StringBuilder(text.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                continue;
            }
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                while (i < text.length() && text.charAt(i) != '\n') i++;
                out.append('\n');
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String stripBom(String text) {
        int start = 0;
        while (start < text.length() && (text.charAt(start) == '\uFEFF'
            || Character.isWhitespace(text.charAt(start)))) {
            start++;
        }
        return start == 0 ? text : text.substring(start);
    }

    private static synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < 500) return on;
        checkedAt = now;
        boolean wasOn = on;
        boolean wasXpan = xpan;
        boolean wasActive = active;
        on = Settings.get(ModuleSettings.MASTER_MODE_UNLOCK);
        xpan = Settings.get(ModuleSettings.XPAN_MODE);
        // M1.1b：master 是否真正启用由控制器统一判定（master-only + 候选已挂 + 未回滚）。
        // master+xpan / 候选没挂 / 回滚 都不算 active，不会写身份，也不会创建 LMT marker。
        active = MasterX10Controller.masterActive();
        // marker = 给 root 模块看的开关（service.sh 据此把 6 张 64³ 大师表换成空表，修取景器发白）。
        if (marker != null) {
            try {
                if (active && !marker.exists()) {
                    marker.createNewFile();
                } else if (!active && marker.exists()) {
                    marker.delete();
                }
            } catch (Throwable ignored) {
            }
        }
        if (wasOn != on || wasXpan != xpan || wasActive != active) {
            logged = false;
            algoLogged = false;
        }
        return on;
    }
}
