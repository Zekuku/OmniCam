package local.jiege.settings;

/**
 * Settings shared by the settings UI (writer) and the hooks (reader, via LSPosed's
 * xposedsharedprefs). Keys and defaults live only here.
 */
public final class ModuleSettings {
    /** SharedPreferences file name in the module app. */
    public static final String FILE = "module_settings";

    /**
     * POP master switch. On: the module mounts the four retroCamera config layers (config/pop) and
     * the camera-side POP hooks run. Off: those mounts are dropped, the POP row is removed from the
     * camera's mode library (it lives in the app-private mode_data.db, so a stale row would open a
     * mode whose configs are gone and freeze the viewfinder), and no POP hook is installed.
     */
    public static final String POP_MODE = "pop_mode";
    /** POP: let POP use photo mode's 25M output size decision in good light. */
    public static final String POP_HIGH_PIXEL = "pop_high_pixel";
    /** POP captures as SDR (8-bit JPEG) instead of Ultra HDR. */
    public static final String POP_SDR_STYLE = "pop_sdr_style";

    /** Shutter sound: master switch for the two cases below. */
    public static final String SHUTTER_ALWAYS = "shutter_always";
    public static final String SHUTTER_IN_SILENT = "shutter_in_silent";
    public static final String SHUTTER_IN_VIBRATE = "shutter_in_vibrate";
    /** Shutter sound: own volume (SHUTTER_VOLUME percent, on the media stream) in every ringer mode. */
    public static final String SHUTTER_VOLUME_CUSTOM = "shutter_volume_custom";
    /** Integer setting, 0-100. */
    public static final String SHUTTER_VOLUME = "shutter_volume";

    /** Flash and live photo state kept per mode instead of shared by all photo modes. */
    public static final String FLASH_PER_MODE = "flash_per_mode";
    public static final String LIVE_PHOTO_PER_MODE = "live_photo_per_mode";

    /**
     * Live photos: cover the still's field of view (no 1.11 clip crop) and drop the app-side EIS,
     * so the video is shaky. Restart the camera to apply.
     */
    public static final String LIVEPHOTO_EIS_OFF = "livephoto_eis_off";

    /**
     * 广角 21mm：把主摄的裁切放开到全画幅（21mm），并在"默认广角焦段"里增加 21mm。
     * 相机的 SAT 分界从 1.0 下移到 0.875，应用与 APS 两处同时改；相机重启后生效。
     *
     * <p>已证伪（第五十七轮）：0.875 会被 SAT 判给超广角，画质更差。保留键与实现只为存档，
     * 设置页不显示。第七十三轮起改用 {@link #WIDE_21MM_STOP}。
     */
    public static final String WIDE_21MM = "wide_21mm";

    /**
     * 21/24/28/35 重定基（第六十轮实验，默认关）：配合 HAL 表
     * {@code [EquivalentFocalLengthIn35mmSAT]} 按 21/24 缩放后，把应用里的广角焦段列表改成
     * 1(21) / 1.1429(24) / 1.3333(28) / 1.6667(35)。只换标签和默认焦段，不动 SAT 分界。
     * marker {@code files/jiege/wide21r} 优先于本开关。相机重启后生效。
     */
    public static final String WIDE_21MM_REBASE = "wide_21mm_rebase";

    /**
     * 1x 快捷焦段换成主摄满幅 21mm（第七十三轮，默认关）。
     *
     * <p>轮盘上那 5 个圈就是变焦 presenter（{@code e2}）的「点档」列表：0.6 / 1.0 / 2.0 / 3.0 / 6.0。
     * 打开后把 1.0 那一档换成 <b>0.875</b>（= 21/24），相机点它就是自己请求 0.875，启动时的变焦
     * 仍是 1.0（这一条不能瞒着相机，否则相机起不来）。同时给
     * {@code com.oplus.available.sat.all.zoomvalues} 插入 {@code 0.875(21)} 当标签。
     * <p><b>必须</b>配合 root 模块的 HAL 开关（换镜头点 0.875），否则 0.875 会落到超广角。
     * marker {@code files/jiege/wide21sat} 优先于本开关。相机重启后生效。
     */
    public static final String WIDE_21MM_STOP = "wide_21mm_stop";

    /**
     * 长焦满画幅：轮盘上把 6x 那一格换成 2.7x（长焦原生 65mm，点它不再裁切），哈苏超清里
     * 则把 3x 的 72mm 放开成 65mm（停 3x、关掉 1.11x 那道裁切）。
     *
     * <p>这一半不需要改 HAL：2.7 本来就是 {@code [SATSwitchRatio] CameraSwitchRatio} 的
     * wide→tele 分界，HAL 表只需为 {@link #WIDE_21MM_STOP} 把 0.875 挪进来。
     * marker {@code files/jiege/wide21sat} 优先于本开关。相机重启后生效。
     */
    public static final String TELE_65_STOP = "tele_65_stop";

    /**
     * 焦段拓展（XPAN 专区，默认关）：给 XPAN 的轮盘加 2× 与 6× 两个快捷焦段。
     *
     * <p>2× 是相机原生登记的点档（主摄数码 48mm），原厂 XPAN 轮盘本来就有；6× 是长焦数码
     * （等效 144mm，DigitalZoomRatio≈2.22），原厂点档表没有、由 {@code Wide21Stop} 补一格。
     * 打开时还会把 XPAN 的模式倍率上限从 3.0 抬到 6.0（否则点 6× 会被夹回 2.7）。
     * 关闭后两个档都从轮盘消失，倍率上限回到原厂 3.0。
     * marker {@code files/jiege/wide21sat} 仍优先于本类开关的「开」。重开相机后生效。
     */
    public static final String ZOOM_EXTRA_STOPS = "zoom_extra_stops";

    /**
     * 调色盘：开启后模块挂 X9U/X10 的四个 BasicTone 库、三份相机配置（含 aps_algo_color_palette）、
     * basictone palette 数据与 X10 SDK dex，并装上成片 capture hook，相机里出现调色盘入口
     * （普通拍照等），取景器与成片都会套用。关闭=完全回原厂（原厂 libBasicTonePhoto、配置里 0 处
     * palette、无挂载）。默认关；切换后相机会被守护进程自动关一次，下次打开生效。
     */
    public static final String PALETTE = "palette";


    /** Master mode: restore effects that the normal-mode version of a filter has. */
    public static final String MASTER_EFFECT_NEON = "master_effect_neon";
    public static final String MASTER_EFFECT_PORTRA = "master_effect_portra";

    /** Master colour (MasterLooks): family index, and the chosen Lumix style / film. Integer settings. */
    public static final String MASTER_LOOK = "master_look";
    public static final String MASTER_LOOK_OPPO = "master_look_oppo";
    public static final String MASTER_HNCS_INTENT = "master_hncs_intent";
    public static final String MASTER_HNCS_CURVE = "master_hncs_curve";
    public static final String MASTER_LOOK_LUMIX = "master_look_lumix";
    public static final String MASTER_LOOK_FILM = "master_look_film";
    public static final String MASTER_LOOK_PRINT = "master_look_print";
    // Backend controls; intentionally not displayed in the settings UI yet. Percent, 50..150.
    public static final String MASTER_FILM_DENSITY_C = "master_film_density_c";
    public static final String MASTER_FILM_DENSITY_M = "master_film_density_m";
    public static final String MASTER_FILM_DENSITY_Y = "master_film_density_y";
    public static final String MASTER_LOOK_CANON = "master_look_canon";
    public static final String MASTER_LOOK_DARKTABLE = "master_look_darktable";
    public static final String MASTER_LOOK_BASIC = "master_look_basic";
    // Look parameters (MasterLooks.paramsFor): 1/100 of the displayed unit (EV, exponent, factor) or percent.
    public static final String MASTER_BASIC_GAMMA = "master_basic_gamma";
    public static final String MASTER_AGX_BLACK = "master_agx_black";
    public static final String MASTER_AGX_WHITE = "master_agx_white";
    public static final String MASTER_AGX_TOE = "master_agx_toe";
    public static final String MASTER_AGX_SHOULDER = "master_agx_shoulder";
    public static final String MASTER_FILMIC_BLACK = "master_filmic_black";
    public static final String MASTER_FILMIC_WHITE = "master_filmic_white";
    public static final String MASTER_SIGMOID_CONTRAST = "master_sigmoid_contrast";
    public static final String MASTER_SIGMOID_HUE = "master_sigmoid_hue";
    /** Master colour mode (MasterLooks.MODE_*): 0 replace the stock LMT, 1 blend with it. */
    public static final String MASTER_LOOK_MODE = "master_look_mode";
    /** Blend mode: how much of the chosen look replaces the stock tone / colour, percent (100 = all of it). */
    public static final String MASTER_BLEND_TONE = "master_blend_tone";
    public static final String MASTER_BLEND_COLOUR = "master_blend_colour";
    /** Master colour exposure compensation in 1/100 EV on top of the engine default (no UI yet). */
    public static final String MASTER_LOOK_EXPOSURE = "master_look_exposure";
    /** Master colour exposure alignment to the stock look (MasterAlign.*): added to the exposure compensation. */
    public static final String MASTER_ALIGN = "master_align";

    /** Normal video: keep normal filters at 4K30 / 4K60 / 1080p60 (stock falls back to 1080p30). */
    public static final String VIDEO_FILTER_HIGH_SPEC = "video_filter_high_spec";

    /**
     * Professional video: expose the stock "Open Gate" (片门全开, 4096×3072) size option.
     * Two gates: {@code r9.i.p()} and the size list from {@code Util.V(id, "pref_video_size_key")}.
     * Only adds the menu entry; sizes/fps/lens routing/stabilisation stay stock.
     */
    public static final String VIDEO_OPEN_GATE = "video_open_gate";

    /** Natural photo mode: master switch, the two features it turns off, and the extra softening (0-100 %). */
    public static final String NATURAL_MODE = "natural_mode";
    public static final String NATURAL_NO_AI_DETAIL = "natural_no_ai_detail";
    public static final String NATURAL_NO_LCE = "natural_no_lce";
    public static final String NATURAL_SOFTEN = "natural_soften";

    /**
     * Master switch for the log page: the module's always-on collector (config/logs_off) and the
     * three capture dumps below. Off = no log collection and no dumps, even if a dump key is left on.
     */
    public static final String LOG_CAPTURE = "log_capture";
    /** Independent capture dumps, read when the camera process starts. */
    public static final String DUMP_RAW = "dump_raw";
    public static final String DUMP_CCM = "dump_ccm_vec";
    public static final String DUMP_HDRT = "dump_hdrtransform";

    /**
     * Normal photo 25MP: relaxes the ALGO_HR_REAR_50M gates of the capture decision config (applies
     * after the camera restarts). Only effective while 相机设置 → 超清优先 is on: with it off the
     * module leaves the stock 12.5MP path alone (see HighResolution).
     */
    public static final String UNLOCK_25MP = "unlock_25mp";
    /** 25MP: the user-set ISO ceiling (stock 1000; slider 2000-12800, default 12800 = effectively off). */
    public static final String UNLOCK_25MP_ISO = "unlock_25mp_iso";
    /** 25MP: the user-set shutter ceiling in milliseconds (stock 67; slider 67-1000, default 1000). */
    public static final String UNLOCK_25MP_SHUTTER = "unlock_25mp_shutter";
    /** 25MP「去除 25MP 运动和 HDR 场景检测」: also drop those gates, so motion / backlit scenes still try 25MP. */
    public static final String UNLOCK_25MP_FORCE = "unlock_25mp_force";

    /** 哈苏超清: OP Camera PRO's vendor tags (4K live preview, Hasselblad mode) + the live feature (applies when the camera opens). */
    public static final String HASSELBLAD_HP = "hasselblad_hp";

    /**
     * 大师模式：给相机的 vendor tag 配置加 {@code com.oplus.feature.master.mode.version = 2.0}，
     * 让没有大师模式的机型把「专业模式」（mode id 4）显示成大师模式。重启相机生效。
     */
    public static final String MASTER_MODE_UNLOCK = "master_mode_unlock";

    /** XPAN 模式：开启 OPPO Find X 系列同款的 XPAN 模式（版本 3 + RAW 多帧管线）。重启相机生效。 */
    public static final String XPAN_MODE = "xpan_mode";

    /**
     * XPAN「放宽真 50MP 成片限制」：默认关，**也是 native 真 50MP 路径的唯一开关**。
     * 打开后由下面四个数值顶替原厂的 HQRAW 门限，XPAN 按这些阈值走真 50MP（fType 60）；
     * 关闭 = 12.5MP 分箱 + 放大（fType 63），与未安装本开关时一致。
     *
     * <p>只镜像成 marker {@code files/jiege/xpan_limits}——native 读不到模块设置。决策表在相机
     * 启动时解密一次，所以切换后要重开相机；四个值不满足时仍可能退回 63/61。
     *
     * <p><b>风险：</b>放宽门槛后高光更容易爆、暗部噪点更多，极端设置下可能出现黑片；默认值保持原厂口径。
     */
    public static final String XPAN_LIMITS_RELAX = "xpan_limits_relax";
    /** 真 50MP 的 ISO（去 DRC）上限；滑块 400-12800、默认 1650（原厂 hqRawIsoThr 的上沿）。 */
    public static final String XPAN_LIMIT_ISO = "xpan_limit_iso";
    /** 真 50MP 的环境亮度下限（fwkLuxIdx）；滑块 100-1200、默认 420（原厂 hqRawLuxThr 的上沿）。 */
    public static final String XPAN_LIMIT_LUX = "xpan_limit_lux";
    /** 真 50MP 的夜景亮度下限；滑块 100-1200、默认 380（原厂 hqRawNightLuxThr 的上沿）。 */
    public static final String XPAN_LIMIT_NIGHT = "xpan_limit_night";
    /** 真 50MP 的光比（drcGain）上限，存十分之一；滑块 5-80、默认 15 即 1.5。 */
    public static final String XPAN_LIMIT_DRC = "xpan_limit_drc";

    /**
     * 哈苏超清: live photos keep the 50MP still size (6144x8192, binning plan + aps_algo_upscale)
     * instead of being locked to 12MP. Off = the verified 12MP behaviour.
     */
    public static final String HASSELBLAD_HP_50M_LIVE = "hasselblad_hp_50m_live";

    /**
     * 哈苏超清「放宽真 50MP 成片限制」：本开关直接控制 HQRAW 节点的五道门槛，数值来自下面五个
     * 滑块（{@code files/jiege/hp_gates}），不再有第二级开关。打开后 native 把主摄/长焦的
     * {@code zoomRatio} 窗口与 plan[0] 上界抬到 2.05，让 1.7×（APS 倍率 2.0）跟随主摄、5.4×
     * （APS 倍率 1.8）跟随长焦；0.9x/1x/2.7x/3x 仍在窗口内，2x（2.2857）/6x（2.2187）/0.6x 仍被挡在
     * 外面（fType 63）。实况开着时仍按第 43 轮的门控回退（否则 50MP 实况黑封面）。
     * 重启相机生效，默认关。
     */
    public static final String HASSELBLAD_HP_FORCE_HQRAW = "hasselblad_hp_force_hqraw";

    /** 增益上限（{@code currentdrcGain}，等于 drc_gain）；存储 = 实际值 × 10，160 表示「不限制」。 */
    public static final String HP_GATE_GAIN = "hp_gate_gain";
    /** 主摄亮度阈值（{@code fwkLuxIdx}，logicCameraId 2，1.7× 跟随）；5000 表示「不限制」。 */
    public static final String HP_GATE_LUX_MAIN = "hp_gate_lux_main";
    /** 主摄 ISO 上限（{@code fwkDrcIso}，logicCameraId 2，1.7× 跟随）；20000 表示「不限制」。 */
    public static final String HP_GATE_ISO_MAIN = "hp_gate_iso_main";
    /** 长焦亮度阈值（{@code fwkLuxIdx}，logicCameraId 4，5.4× 跟随）；5000 表示「不限制」。 */
    public static final String HP_GATE_LUX_TELE = "hp_gate_lux_tele";
    /** 长焦 ISO 上限（{@code fwkDrcIso}，logicCameraId 4，5.4× 跟随）；20000 表示「不限制」。 */
    public static final String HP_GATE_ISO_TELE = "hp_gate_iso_tele";
    /** 滑块的「不限制」档：JPEG 用不到这么大，写这个值等于原厂补丁的全放开。 */
    public static final int HP_GATE_GAIN_UNLIMITED = 160;
    public static final int HP_GATE_LUX_UNLIMITED = 5000;
    public static final int HP_GATE_ISO_UNLIMITED = 20000;
    /** 滑块最小值 = 原厂门槛（再严就是关掉真 50MP，没有意义）。 */
    public static final int HP_GATE_GAIN_FACTORY = 40;        // 4.0
    public static final int HP_GATE_LUX_MAIN_FACTORY = 300;
    public static final int HP_GATE_ISO_MAIN_FACTORY = 2000;
    public static final int HP_GATE_LUX_TELE_FACTORY = 320;
    public static final int HP_GATE_ISO_TELE_FACTORY = 3200;


    /**
     * 哈苏超清实况的颜色标准（第六十六轮）：{@link #HP_LIVE_COLOR_HLG2020} = 相机标 709+HLG，
     * 拍完把像素转成 BT.2020/HLG（要转码，约 15 秒）；{@link #HP_LIVE_COLOR_SDR709} = 直接把片段
     * 标成 BT.709/SDR，不转码（快，但没有 HDR 亮度）。只影响 highPixel 模式的实况片段。
     */
    public static final String HP_LIVE_COLOR_MODE = "hp_live_color_mode";
    public static final int HP_LIVE_COLOR_HLG2020 = 0;
    public static final int HP_LIVE_COLOR_SDR709 = 1;

    /** 哈苏超清: filters and palette (menu entries and the palette capture / preview path). */
    public static final String HIGH_PIXEL_EFFECTS = "high_pixel_effects";

    /**
     * 哈苏超清「焦段拓展」：在 50MP 轮盘上补 2×（主摄数码档）和 6× 两个快捷焦段。
     * 关掉就恢复原厂的四档轮盘（点档那一刻读一次设置，1 秒内生效）。
     */
    public static final String HP_ZOOM_EXTEND = "hp_zoom_extend";

    /** Photo, portrait and 哈苏超清 (with its palette) list the master filters in the master order (applies after the camera restarts). */
    public static final String NORMAL_FOLLOWS_MASTER = "normal_follows_master";

    /** Experimental: replace a stock soft light level with a physically simulated filter (applies when the camera opens). */
    public static final String SOFT_LIGHT_WEAK_HDF = "soft_light_weak_hdf";
    public static final String SOFT_LIGHT_MEDIUM_BLACK_MIST = "soft_light_medium_black_mist";
    public static final String SOFT_LIGHT_STRONG_WHITE_MIST = "soft_light_strong_white_mist";

    /** Master captures with a replaced soft light skip HDRTransform's local contrast fusion. */
    public static final String SOFT_LIGHT_NO_LOCAL_CONTRAST = "soft_light_no_local_contrast";

    /** Experimental: XPAN photos become live photos playing the developing animation (applies after the camera restarts). */
    public static final String XPAN_DEVELOPING_LIVE = "xpan_developing_live";

    /** Experimental: XPan 取景净化, each part on its own (applies when the camera opens). */
    public static final String XPAN_CLEAN_SMALL_MASK = "xpan_clean_small_mask";
    public static final String XPAN_CLEAN_LARGE_MASK = "xpan_clean_large_mask";
    public static final String XPAN_CLEAN_ANIMATION = "xpan_clean_animation";

    /** Watermark: the XPAN watermark applies only in XPAN mode (saved aside and cleared in other modes). */
    public static final String XPAN_WATERMARK_ISOLATION = "xpan_watermark_isolation";

    /** Model disguise: watermark text, and the EXIF Model (only while the watermark disguise is on). */
    public static final String MODEL_SPOOF_WATERMARK = "model_spoof_watermark";
    public static final String MODEL_SPOOF_EXIF = "model_spoof_exif";
    /** String settings: the selected model preset id, and the user's presets (ModelPresets JSON). */
    public static final String MODEL_PRESET_ID = "model_preset_id";
    public static final String MODEL_CUSTOM_PRESETS = "model_custom_presets";

    /** How the quick filter strip opens from the master card / palette entry: FILTER_PANEL_* (integer). */
    public static final String FILTER_PANEL_TRIGGER = "filter_panel_trigger";
    public static final int FILTER_PANEL_NONE = 0;
    public static final int FILTER_PANEL_SWIPE_UP = 1;
    public static final int FILTER_PANEL_LONG_PRESS = 2;

    private ModuleSettings() {}

    public static String defaultString(String key) {
        if (MODEL_PRESET_ID.equals(key)) return ModelPresets.DEFAULT_ID;
        if (MODEL_CUSTOM_PRESETS.equals(key)) return "[]";
        throw new IllegalArgumentException("Unknown string setting " + key);
    }

    public static int defaultInt(String key) {
        if (HP_GATE_GAIN.equals(key)) return HP_GATE_GAIN_UNLIMITED;
        if (HP_GATE_LUX_MAIN.equals(key) || HP_GATE_LUX_TELE.equals(key)) return HP_GATE_LUX_UNLIMITED;
        if (HP_GATE_ISO_MAIN.equals(key) || HP_GATE_ISO_TELE.equals(key)) return HP_GATE_ISO_UNLIMITED;
        if (XPAN_LIMIT_ISO.equals(key)) return 1650;
        if (XPAN_LIMIT_LUX.equals(key)) return 420;
        if (XPAN_LIMIT_NIGHT.equals(key)) return 380;
        if (XPAN_LIMIT_DRC.equals(key)) return 15;
        if (UNLOCK_25MP_ISO.equals(key)) return 12800;
        if (UNLOCK_25MP_SHUTTER.equals(key)) return 1000;
        if (SHUTTER_VOLUME.equals(key)) return 60;
        if (FILTER_PANEL_TRIGGER.equals(key)) return FILTER_PANEL_SWIPE_UP;
        if (HP_LIVE_COLOR_MODE.equals(key)) return HP_LIVE_COLOR_HLG2020;
        if (NATURAL_SOFTEN.equals(key)) return 0;
        if (MASTER_FILM_DENSITY_C.equals(key) || MASTER_FILM_DENSITY_M.equals(key) || MASTER_FILM_DENSITY_Y.equals(key)) return 100;
        if (MASTER_LOOK_PRINT.equals(key) || MASTER_HNCS_INTENT.equals(key) || MASTER_HNCS_CURVE.equals(key)) return 0;
        if (MASTER_LOOK.equals(key)) return MasterLooks.isLafa()
            ? MasterLooks.FAMILY_OPPO : MasterLooks.FAMILY_HNCS;
        Integer parameter = MasterLooks.paramDefault(key);
        if (parameter != null) return parameter;
        if (MASTER_LOOK_MODE.equals(key)) return MasterLooks.MODE_REPLACE;
        if (MASTER_BLEND_TONE.equals(key) || MASTER_BLEND_COLOUR.equals(key)) return 100;
        if (MASTER_LOOK_OPPO.equals(key) || MASTER_LOOK_LUMIX.equals(key) || MASTER_LOOK_FILM.equals(key) || MASTER_LOOK_EXPOSURE.equals(key) || MASTER_ALIGN.equals(key)
                || MASTER_LOOK_CANON.equals(key) || MASTER_LOOK_DARKTABLE.equals(key)
                || MASTER_LOOK_BASIC.equals(key)) {
            return 0;
        }
        throw new IllegalArgumentException("Unknown integer setting " + key);
    }

    /**
     * Every switch starts off, so a freshly installed module leaves the camera exactly as stock until
     * the user turns something on (Zeku, 2026-11-29). Values already saved by the user are untouched;
     * this only feeds keys that were never written. The full key list stays here so unknown keys still
     * fail fast instead of silently reading as off.
     */
    public static boolean defaultValue(String key) {
        switch (key) {
            case SHUTTER_ALWAYS:
            case SHUTTER_VOLUME_CUSTOM:
            case VIDEO_FILTER_HIGH_SPEC:
            case POP_SDR_STYLE:
            case NATURAL_MODE:
            case DUMP_RAW:
            case DUMP_CCM:
            case DUMP_HDRT:
            case NORMAL_FOLLOWS_MASTER:
            case XPAN_WATERMARK_ISOLATION:
            case MODEL_SPOOF_WATERMARK:
            case MODEL_SPOOF_EXIF:
            case SOFT_LIGHT_WEAK_HDF:
            case SOFT_LIGHT_MEDIUM_BLACK_MIST:
            case SOFT_LIGHT_STRONG_WHITE_MIST:
            case SOFT_LIGHT_NO_LOCAL_CONTRAST:
            case XPAN_DEVELOPING_LIVE:
            case XPAN_CLEAN_SMALL_MASK:
            case XPAN_CLEAN_LARGE_MASK:
            case XPAN_CLEAN_ANIMATION:
            case HASSELBLAD_HP:
            case HASSELBLAD_HP_50M_LIVE:
            case HASSELBLAD_HP_FORCE_HQRAW:
            case MASTER_MODE_UNLOCK:
            case XPAN_MODE:
            case XPAN_LIMITS_RELAX:
            case LIVEPHOTO_EIS_OFF:
            case WIDE_21MM:
            case WIDE_21MM_REBASE:
            case WIDE_21MM_STOP:
            case PALETTE:
            case ZOOM_EXTRA_STOPS:
            case LOG_CAPTURE:
            case POP_MODE:
            case POP_HIGH_PIXEL:
            case UNLOCK_25MP:
            case UNLOCK_25MP_FORCE:
            case TELE_65_STOP:
            case HIGH_PIXEL_EFFECTS:
            case HP_ZOOM_EXTEND:
            case SHUTTER_IN_SILENT:
            case SHUTTER_IN_VIBRATE:
            case MASTER_EFFECT_NEON:
            case MASTER_EFFECT_PORTRA:
            case FLASH_PER_MODE:
            case LIVE_PHOTO_PER_MODE:
            case NATURAL_NO_AI_DETAIL:
            case NATURAL_NO_LCE:
            case VIDEO_OPEN_GATE:
                return false;
            default:
                throw new IllegalArgumentException("Unknown setting " + key);
        }
    }
}
