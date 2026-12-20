package local.jiege.hook.wide;

import android.os.SystemClock;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * 1x 快捷焦段 = 主摄满幅 21mm（第七十三轮）。让相机**自己**把 1x 那一档请求成 0.875。
 *
 * <p>数据流（第七十三轮只读探针 {@link Wide21Wheel} 实测）：
 * <pre>
 *   com.oplus.available.sat.all.zoomvalues   ← 0.6(16),1(24),…,12(289) 只提供「比例→焦距」标签
 *   com.oplus.ultar.wide.zoom.point.value    → 0.6   ┐
 *   （代码里写死的 1.0）                       → 1.0   │ d2.H 逐档 addClickPoints
 *   com.oplus.dual.zoom.value                → 2.0   │   ↓
 *   com.oplus.second.zoom.point.specific.value → 3.0   │ d2.b = 点档列表（=轮盘上那 5 个圈）
 *   com.oplus.more.tele.zoom.point.value     → 6.0   ┘ d2.c = 全部档位，给 ZoomSeekBar
 * </pre>
 *
 * <p>第七十四轮（Zeku 要求轮盘 6 个圈、升序 0.6/0.8/1/2/3/6）：点档名单上限是 6，而第六个点档
 * 是 10.0 —— 实机从来不画它。于是把这个废格子回收给 1.0，同时 1.0 那格改成 0.875，
 * 再把 {@code d2.b} 排成升序，就得到 0.6 / 0.875 / 1.0 / 2 / 3 / 6 六档。
 *
 * <p>第七十五轮（Zeku 要求把 6× 换成 2.7×）：HAL 的 wide→tele 分界就在 2.7
 * （{@code [SATSwitchRatio] CameraSwitchRatio = 0.875; 2.7}），2.7 正是长焦原生倍率
 * （物理 15.38mm / 等效 65mm）。所以 {@code d2.i} 里 6.0 那一档直接改成 2.7，轮盘变成
 * 0.6 / 0.875 / 1 / 2 / 2.7 / 3 —— 点 2.7 就是「刚换到长焦、不再裁」。
 *
 * <p>第七十六轮（大师模式）：大师模式的「默认广角焦段」是 1.16(28mm)，所以点档基准变成 1.1、
 * 0.8 整档消失。现在只在 professional 模式下把 1.16 校正成 1(24)，并在 1.0 被换成 0.875 之后
 * 补一格 1.0（大师模式没有 10x 废格子可回收），轮盘于是也是 0.6 / 0.8 / 1 / 2 / 2.7 / 3。
 *
 * <p>所有改动都不碰「启动时的变焦」——启动仍是 1.0，符合相机"自己请求的变焦=实际变焦"：
 * <ol>
 *   <li>钩 {@code d2.i(F)} / {@code d2.j(F)}（addClickPoints / addZoomPoints）：把 1.0 那一档
 *       换成 <b>0.875</b>；{@code d2.i} 里 10.0 那一格换成 1.0、6.0 那一格换成 <b>2.7</b>，
 *       并把点档列表排序；</li>
 *   <li>钩 {@code CameraConfig.u("com.oplus.available.sat.all.zoomvalues")}：把 {@code 0.875(21)}
 *       插进列表，好让 0.875 那一档有「21mm」标签（{@code yl.g.b} = 焦距）。原 1(24) 保留。</li>
 * </ol>
 *
 * <p>HAL 的另一半：{@code [SATSwitchRatio]} 的换镜头点必须挪到 0.875，否则 0.875 会被判给超广角
 * （16mm 数码变焦到 21mm）。用 {@code artifacts/wide21/rebase.sh on --sat-switch 0.875} 挂表 +
 * 重启 HAL 进程。
 *
 * <p>marker {@code files/jiege/wide21sat}（测试用）优先；正式开关是模块设置
 * {@code wide_21mm_stop}。两者都关时一行代码都不执行。
 */
public final class Wide21Stop {
    private static final String TAG = "Wide21Stop";
    /** 第 294 轮实验：把 2× 点档换成 1.75×（42mm）。仍由实验 marker 控制，第 304 步接入开关。 */
    private static final File QBC_ZOOM_MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/hp_qbc_zoom");
    private static final float QBC_ZOOM_RATIO = 1.75f;
    /**
     * 长焦那颗点档 6× 换成 5.4×：拍照请求回写长焦相对倍率 5.4 / 3.0 = 1.8，成片 130mm。
     *
     * <p>第 294 轮只认实验 marker {@code hp_qbc_zoom_tele}；本轮改由模块设置驱动——哈苏超清 +
     * 焦段拓展同时打开才生效。原生侧（APS 判决配置）读不到 App 设置，所以由
     * {@code HasselbladHighPixel} 在相机启动时把开关同步成 marker {@code hp_tele54_binning}。
     */
    private static final float QBC_TELE_RATIO = 5.4f;
    private static boolean loggedQbcZoom;
    private static boolean loggedQbcTele;
    static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21sat");
    /** 哈苏超清总开关的强制 marker。与 {@code HasselbladHighPixel} 用同一个文件、同一优先级。 */
    private static final File HP_MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/hasselblad_hp");
    /** 0.875 = 21/24：主摄满幅 21mm，HAL 的换镜头点也要一起挪到这里。 */
    private static final float RATIO = 0.875f;
    /** 轮盘上 1x 那一档的原始比例（d2 里写死 1.0f）。 */
    private static final float ONE = 1.0f;
    /**
     * 第六个点档（10x）：实机从来画不出来，白占 d2.i 的 6 个名额。
     * 第七十四轮回收它改回 1.0，轮盘就能同时有 0.6 / 0.875 / 1 / 2 / 3 / 6 六档。
     */
    private static final float UNUSED_SLOT = 10.0f;
    /** 第五个点档（6x，com.oplus.more.tele.zoom.point.value）：第七十五轮换成 2.7x。 */
    private static final float TELE_SLOT = 6.0f;
    /** XPAN 原生点档里的 2×（主摄数码 48mm），由「焦段拓展」开关决定去留。 */
    private static final float TWO_SLOT = 2.0f;
    /** 2.7 = HAL 的 wide→tele 分界，也是长焦原生倍率（15.38mm / 等效 65mm）。 */
    private static final float TELE_RATIO = 2.7f;
    /**
     * 哈苏超清（highPixel / 200M）模式的 mode 串。这个模式里长焦档那一格不生成：
     * 相机要建 200M + 潜望镜的会话组合，HAL 直接拒绝（logcat：{@code Camera 2: Unsupported
     * set of inputs/outputs provided}），点 2.7 / 2.72 / 2.9 都会被打回 1x；连原厂 HAL 也这样。
     * 只有相机自己登记过的 3x 能停在长焦，所以这个模式只保留 0.6 / 0.8 / 1 / 3 四档。
     */
    private static final String HIGH_PIXEL_MODE = "highpixel";
    /** XPAN 模式代号：与哈苏超清一样走单摄原生档（0.6 / 1.0 / 2.0 / 3.0）+ 关裁切。 */
    private static final String XPAN_MODE = "xpan";
    /** 大师模式（professional）里「默认广角焦段」返回的那一档：1.16(28mm)。 */
    private static final float PRO_BASE = 1.16f;
    /** 大师模式代号，见 ZoomValues.m("professional")。 */
    private static final String PRO_MODE = "professional";
    /** yl.f ：把偏好里的「默认广角焦段」解析成 yl.g。 */
    private static final String ZOOM_FOCAL = "yl.f";
    /** 哈苏超清里长焦那格实际落在 3.0（轮盘上显示成 2.7）。 */
    private static final float TELE_LABEL = 3.0f;
    /** 0.875 那一档显示成 0.9（四舍五入到一位小数，Zeku 第七十九轮要求）。 */
    private static final String WIDE_LABEL = "0.9";
    private static boolean loggedLabel;
    private static boolean loggedUnitLabel;
    /** 点档上限：d2.i 里的计数到 6 就丢弃。 */
    private static final int MAX_POINTS = 6;
    private static final String EXTRA_BASE = "wide21.basePoint";
    private static final String STOP = "0.875(21)";
    /**
     * 长焦那一档的「比例→毫米」标签。点 2.7× 时轮盘会先把文字换成等效焦距（65mm），
     * 那张表里没有 2.7 这一项，查不到就整串空掉——所以必须和 0.875(21) 一样补进标签表。
     */
    private static final String TELE_STOP = "2.7(65)";
    /** 哈苏超清「焦段拓展」两档的毫米标签，格式与上面一致：比例(等效毫米)。 */
    private static final String HP_WIDE_STOP = "1.75(42)";
    private static final String HP_TELE_STOP = "5.4(130)";
    private static final String CONFIG = "com.oplus.camera.configure.CameraConfig";
    /** 档位文字的格式化器：bm.h.a(F, String, Z) -> String。 */
    private static final String ZOOM_TEXT = "bm.h";
    /**
     * 档位文字的第二个生产点：ZoomUnit（{@code wr.l0.b(F)}）用 {@code DecimalFormat("#.#")} + DOWN
     * 把 0.875 截成 "0.8"。惯性变焦条、ZoomSeekBar 的静态档位、设置页的档位文字都从这里出，
     * 所以只在 bm.h 那一层改文字会漏掉普通照片 / 风光 / 视频这几个模式。
     */
    private static final String ZOOM_UNIT = "wr.l0";
    /**
     * 轮盘档位文字的格式化方法：ZoomSeekBar.e6(F) 经 {@code bm.h.a(比例, 单位, ...)} 出字符串。
     * <p>7.006.424 的 ZoomSeekBar 里 {@code e6} 已经是 long 字段（不是方法），这个钩子在新包上
     * 命中不了；只影响「当前档胶囊」那一处文字，待重新映射。
     */
    private static final String ZOOM_BAR = "com.oplus.camera.feature.zoom.view.ZoomSeekBar";
    /** 变焦 presenter（第七十三轮定位：d2.i/d2.j = addClickPoints/addZoomPoints）。 */
    private static final String ZOOM_UI = "com.oplus.camera.feature.zoom.ui.d2";
    /** 「比例→焦距」标签表：bm.f.l 在 SAT 模式下读这一份。 */
    private static final String ALL_STOPS = "com.oplus.available.sat.all.zoomvalues";
    /** 「默认广角焦段」的候选表：0.875(21) 放最前面。 */
    private static final String WIDE_STOPS = "com.oplus.available.wide.zoomvalues";
    private static final String NO_SAT_STOPS = "com.oplus.available.none.sat.all.zoomvalues";
    private static final String SETTING = local.jiege.settings.ModuleSettings.WIDE_21MM_STOP;
    /** 第八十轮拆开：长焦那一半单独一个开关。 */
    private static final String TELE_SETTING = local.jiege.settings.ModuleSettings.TELE_65_STOP;
    /** 第十轮补：哈苏超清「焦段拓展」开关（2× + 6× 两个快捷档）。 */
    private static final String ZOOM_EXTEND_SETTING = local.jiege.settings.ModuleSettings.HP_ZOOM_EXTEND;
    /** XPAN 专区的「焦段拓展」：控制 2× / 6× 两个快捷焦段与 6.0 的倍率上限。 */
    private static final String EXTRA_SETTING =
        local.jiege.settings.ModuleSettings.ZOOM_EXTRA_STOPS;
    private static final long CHECK_MS = 1000;

    private static long checkedAt;
    private static boolean on;
    private static boolean markered;
    private static boolean wideSwitch;
    private static boolean teleSwitch;
    /** 哈苏超清「焦段拓展」：打开才有 2× 和 6× 两个快捷档。 */
    private static boolean zoomExtendSwitch;
    private static boolean hasselbladSwitch;
    private static boolean loggedPoint;
    private static boolean loggedSlot;
    private static boolean loggedTele;
    private static boolean loggedSort;
    private static boolean loggedXpanSix;
    private static boolean loggedXpanRange;
    private static boolean loggedHpRange;
    private static boolean loggedExtraOff;
    private static boolean loggedSetting;
    private static boolean loggedList;
    private static boolean loggedForMode;
    private static boolean loggedSettingsList;
    private static boolean loggedMenu;
    private static boolean loggedDefaultStop;
    private static boolean loggedBackOne;
    /** 我们自己补调 d2.i(1.0) 时置位，免得再被 1.0->0.875 规则吃掉。 */
    private static final ThreadLocal<Boolean> PASSTHROUGH = new ThreadLocal<Boolean>() {
        @Override protected Boolean initialValue() { return Boolean.FALSE; }
    };
    private static Object stopValue;
    /** 最近一次 {@code yl.f.e(mode)} 拿到的模式名（小写），给「按模式微调档位」用。 */
    private static volatile String lastMode = "";
    private Wide21Stop() {}

    /** 给同一功能里的其它类用：功能是否打开（哈苏超清按自己的总开关算）。 */
    static boolean enabled() {
        return active();
    }

    /** 当前是否处于哈苏超清（highPixel / 200M）模式。 */
    static boolean isHighPixel() {
        return highPixel();
    }

    /** 最近一次建轮盘档位的 presenter（d2）；给 Wide21HiRes 读「当前倍率」用。 */
    private static volatile Object presenter;

    /**
     * 用户最近一次「点档」请求的比例（{@code d2.s0(F)} 的入参）。第七十八轮实测：轮盘视图的
     * getCurrentZoom() 在拍照请求构建那一刻并不可靠（点 0.6 后仍读到 1.0），会误把超广角照片
     * 也写成 21mm；点档本身带的目标比例才是准的，所以改成记这一路。
     */
    private static volatile float lastTap = -1f;
    /** 上一次记过的点档列表，变了才再记一行。 */
    private static volatile String lastPoints = "";

    /**
     * 相机此刻的倍率。轮盘的当前倍率只有 seekbar 视图知道（{@code view.g.getCurrentZoom()}，
     * view.g = ZoomSeekBar 的子类），读不到就退回 {@code zl.g0.l2()}，再不行就当 1.0。
     */
    static float currentZoom() {
        Object p = presenter;
        if (p != null) {
            try {
                Object view = XposedHelpers.getObjectField(p, "Z");
                Object value = XposedHelpers.callMethod(view, "getCurrentZoom");
                if (value instanceof Number) return ((Number) value).floatValue();
            } catch (Throwable ignored) {
                // fall through
            }
            try {
                Object model = XposedHelpers.getObjectField(p, "H0");
                Object value = XposedHelpers.callMethod(model, "l2");
                if (value instanceof Number) return ((Number) value).floatValue();
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return 1.0f;
    }

    /** 最近一次点档请求的比例；还没点过时返回 -1。 */
    static float lastTap() {
        return lastTap;
    }

    /** Marker wins over the module switches; every switch off disables every hook effect. */
    private static boolean on() {
        refresh();
        return on;
    }

    /** 主摄满画幅那一半（0.9x 档、21mm 标签与 EXIF）。 */
    static boolean wideOn() {
        refresh();
        return markered || wideSwitch;
    }

    /** XPAN 的「焦段拓展」开关：2× 与 6× 两个快捷焦段是否显示。 */
    static boolean xpanExtra() {
        return setting(EXTRA_SETTING, "zoom_extra_stops");
    }

    /** 长焦满画幅那一半（2.7x 档、65mm 标签与 EXIF）。 */
    static boolean teleOn() {
        refresh();
        return markered || teleSwitch;
    }

    private static void refresh() {
        long now = SystemClock.elapsedRealtime();
        if (now - checkedAt < CHECK_MS) return;
        checkedAt = now;
        markered = MARKER.exists();
        wideSwitch = setting(SETTING, "wide_21mm_stop");
        teleSwitch = setting(TELE_SETTING, "tele_65_stop");
        zoomExtendSwitch = setting(ZOOM_EXTEND_SETTING, "hp_zoom_extend");
        hasselbladSwitch = HP_MARKER.exists()
            || setting(local.jiege.settings.ModuleSettings.HASSELBLAD_HP, "hasselblad_hp");
        on = markered || wideSwitch || teleSwitch;
    }

    /** 哈苏超清（200M）模式：它的会话组合撑不起长焦，这一档干脆不生成。 */
    private static boolean highPixel() {
        return lastMode.contains(HIGH_PIXEL_MODE);
    }

    /** 哈苏超清「焦段拓展」是否打开（模块设置，1 秒内生效）。 */
    private static boolean zoomExtend() {
        refresh();
        return zoomExtendSwitch;
    }

    /** 哈苏超清总开关（marker 优先，与 {@code HasselbladHighPixel} 同口径）。 */
    static boolean hasselbladOn() {
        refresh();
        return hasselbladSwitch;
    }

    /**
     * 哈苏超清「焦段拓展」的两档：主摄 1.8×（原生 2.0 档，轮盘显示 1.8，EXIF 42mm）与长焦 5.4×（成片 130mm）。
     *
     * <p>第 294 轮那两颗实验 marker（{@code hp_qbc_zoom_tele} / {@code hp_tele54_binning}）由这对
     * 开关等价替代，正式使用不需要手工建文件。
     */
    private static boolean hpExtra() {
        return highPixel() && zoomExtend() && hasselbladOn();
    }

    /**
     * 给 {@code Wide21HiRes} 用：轮盘此刻有没有 1.7× 这一档（原厂 2.0 那格）。
     *
     * <p>只有「哈苏超清 + 焦段拓展」同时开着才把 2.0 显示成 1.7，所以 EXIF 写 42mm 也只看这一对开关；
     * 拓展关掉时 2.0 不是轮盘档，捏合到 2.0 的照片不允许被写成 42。
     */
    static boolean hpOneSeven() {
        return hpExtra();
    }

    /** 当前是否处于 XPAN 模式。 */
    static boolean isXpanMode() {
        return lastMode.contains(XPAN_MODE);
    }

    /**
     * 大师模式（professional）。第八十三轮曾用它把大师并入「原生档 + 关裁切」单摄路线；
     * 2026-11-18 Zeku 拍板大师改回 SAT 多摄后，本方法已不再被 {@link #nativeStops()} 调用，
     * 保留仅为备用/可读，不产生任何行为。
     */
    static boolean isProMode() {
        return lastMode.contains(PRO_MODE);
    }

    /**
     * 走「停在镜头原生档、关掉数码裁切」这条路线的模式。
     *
     * <p>2026-11-18（Zeku 拍板）：**大师模式改回 SAT 多摄融合**，所以这里对哈苏超清与 XPAN 为真。
     * 大师模式恢复标准点档路径：1.0→0.875、6.0→2.7，由 HAL 的换镜头分界（0.875 / 2.7）
     * 直接切到主摄满幅 / 长焦原生，不再走「关裁切」那套。
     *
     * <p>哈苏超清与 XPAN 都是单摄链路，每颗镜头只有一个「合法最广档」，比它更广的请求会被
     * 拒绝或切到更广的物理镜头（如 XPAN 下 0.875 会切到超广角 Camera 2），所以走原生档 + 关裁切。
     */
    static boolean nativeStops() {
        return highPixel() || isXpanMode();
    }

    /**
     * 第八十三轮：单摄链路里「主摄满画幅」这一半是否应当生效。
     *
     * <p>它同时决定两件事，缺一不可，否则会出现「标签写着 0.9 但点下去还是 24mm」：
     * <ol>
     *   <li>轮盘上 1.0 那一档要不要显示成 0.9；</li>
     *   <li>拍照请求要不要加 {@code DisableZoomCrop}（见 {@code Wide21HiRes}）。</li>
     * </ol>
     * <p>成片焦距不归它管：第 309 轮起由 HAL 的焦距表原生写出 21mm。
     * 大师模式与哈苏超清共用同一套判据，只是各自还有一个「模式专属」的前置条件。
     */
    static boolean wideFullFrame() {
        // 哈苏超清自己就是「满画幅」模式：0.9×（21mm）随总开关生效，与全局「主摄满画幅」解耦。
        // 其它模式（XPAN、大师、普通照片）沿用原来的口径，行为不变。
        if (highPixel()) return hasselbladOn();
        return nativeStops() && wideOn();
    }

    /** 第八十三轮：单摄链路里「长焦满画幅」这一半是否应当生效（对应 3.0 档显示 2.7、EXIF 65mm）。 */
    static boolean teleFullFrame() {
        // 同上：哈苏超清的 2.7×（65mm）只看自己的总开关。
        if (highPixel()) return hasselbladOn();
        return nativeStops() && teleOn();
    }

    /**
     * 轮盘/点档改写要不要动手：普通模式看两个全局满画幅开关；哈苏超清看自己的总开关
     * （这样两个全局开关都关掉时，哈苏超清的三档仍然成立）。
     */
    static boolean active() {
        return on() || (highPixel() && hasselbladOn());
    }

    /** The module switch; a settings mirror that cannot answer must not abort the hook install. */
    private static boolean setting(String key, String label) {
        try {
            return local.jiege.hook.common.Settings.get(key);
        } catch (Throwable error) {
            if (!loggedSetting) {
                loggedSetting = true;
                Log.e(TAG, "setting " + label + " unreadable", error);
            }
            return false;
        }
    }

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "photo focal lengths", () -> PhotoFocalLengths.install(classLoader));
        Log.guard(TAG, "zoom points", () -> installPointHooks(classLoader));
        Log.guard(TAG, "stop labels", () -> installStopListHook(classLoader));
        Log.guard(TAG, "default wide stop", () -> installDefaultStopHook(classLoader));
        Log.guard(TAG, "high pixel labels", () -> installLabelHook(classLoader));
        Log.guard(TAG, "unit labels", () -> installUnitLabelHook(classLoader));
        Log.guard(TAG, "tap ratio", () -> installTapHook(classLoader));
        Log.guard(TAG, "two x session restore", () -> installTwoXRestore(classLoader));
        Log.guard(TAG, "qbc zoom restore", () -> installQbcZoomRestore(classLoader));
        Log.guard(TAG, "high pixel wheel sync", () -> installHighPixelWheelSync(classLoader));
        Log.guard(TAG, "xpan range", () -> installXpanRangeHook(classLoader));
        Log.guard(TAG, "hp range", () -> installHpRangeHook(classLoader));
        Log.i(TAG, "installed v86, marker=" + (MARKER.exists() ? "on" : "off")
            + " wide=" + wideOn() + " tele=" + teleOn());
    }

    /**
     * 哈苏超清里相机只能停在 1x / 3x（再宽的会话建不起来），但成片已经是 21mm / 65mm。
     * 轮盘上的数字跟着「实际画面」走：1.0 显示成 0.9、3.0 显示成 2.7（单位是 mm 时显示 21 / 65）。
     * 纯粹改文字，不动任何请求，所以不会把相机打回 1x。
     */
    private static void installLabelHook(ClassLoader classLoader) {
        // 轮盘上的静态档位（0.6 / 1 / 3）走的是格式化器本体 bm.h.a(比例, 单位, 是否)，
        // 只钩 ZoomSeekBar.e6 只能改到「当前档胶囊」。
        Class<?> format = XposedHelpers.findClass(ZOOM_TEXT, classLoader);
        for (Method method : format.getDeclaredMethods()) {
            if (!"a".equals(method.getName())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 3 || params[0] != float.class
                || params[1] != String.class || params[2] != boolean.class) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    float ratio = (Float) param.args[0];
                    String text = String.valueOf(param.getResult());
                    if (wideOn() && Math.abs(ratio - RATIO) <= 0.01f) {
                        param.setResult(relabel(text, "21", WIDE_LABEL));
                        return;
                    }
                    // 第八十三轮：两个开关各管各的一半——只开主摄时不把 3.0 写成 2.7，
                    // 只开长焦时不把 1.0 写成 0.9，否则标签会指向一个实际没生效的档位。
                    if (wideFullFrame() && Math.abs(ratio - ONE) <= 0.01f) {
                        param.setResult(relabel(text, "21", WIDE_LABEL));
                        if (!loggedLabel) {
                            loggedLabel = true;
                            Log.i(TAG, "label " + text + " -> " + param.getResult());
                        }
                    } else if (teleFullFrame() && Math.abs(ratio - TELE_LABEL) <= 0.01f) {
                        param.setResult(relabel(text, "65", "2.7"));
                    } else if (hpExtra() && Math.abs(ratio - TELE_SLOT) <= 0.01f) {
                        param.setResult(relabel(text, "130", "5.4"));
                    } else if (hpExtra() && Math.abs(ratio - TWO_SLOT) <= 0.01f) {
                        param.setResult(relabel(text, "42", "1.8"));
                    }
                }
            });
            break;
        }
        Class<?> bar = XposedHelpers.findClass(ZOOM_BAR, classLoader);
        for (Method method : bar.getDeclaredMethods()) {
            if (!"b6".equals(method.getName())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 1 || params[0] != float.class) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    float ratio = (Float) param.args[0];
                    String text = String.valueOf(param.getResult());
                    if (wideOn() && Math.abs(ratio - RATIO) <= 0.01f) {
                        param.setResult(relabel(text, "21", WIDE_LABEL));
                        return;
                    }
                    // 第八十三轮：两个开关各管各的一半——只开主摄时不把 3.0 写成 2.7，
                    // 只开长焦时不把 1.0 写成 0.9，否则标签会指向一个实际没生效的档位。
                    if (wideFullFrame() && Math.abs(ratio - ONE) <= 0.01f) {
                        param.setResult(relabel(text, "21", WIDE_LABEL));
                        if (!loggedLabel) {
                            loggedLabel = true;
                            Log.i(TAG, "label " + text + " -> " + param.getResult());
                        }
                    } else if (teleFullFrame() && Math.abs(ratio - TELE_LABEL) <= 0.01f) {
                        param.setResult(relabel(text, "65", "2.7"));
                    } else if (hpExtra() && Math.abs(ratio - TELE_SLOT) <= 0.01f) {
                        param.setResult(relabel(text, "130", "5.4"));
                    } else if (hpExtra() && Math.abs(ratio - TWO_SLOT) <= 0.01f) {
                        param.setResult(relabel(text, "42", "1.8"));
                    }
                }
            });
            break;
        }
        installDrawLabelHook(bar);
    }

    /**
     * 档位文字的第二个生产点：{@code ZoomUnit}（{@code wr.l0.b(F)}）与 {@code bm.h.c(F)} 都用
     * {@code DecimalFormat("#.#")} + {@code RoundingMode.DOWN} 把 0.875 截成 "0.8"。
     * 惯性变焦条 / 快捷焦段栏 / 设置页的档位文字有一部分直接走这条，绕过 {@code bm.h.a}，
     * 所以单独在这一层补一次：只把 0.875 的显示改成 0.9，返回值本身不参与变焦计算。
     */
    private static void installUnitLabelHook(ClassLoader classLoader) {
        int hooked = 0;
        for (String name : new String[] {ZOOM_UNIT, ZOOM_TEXT}) {
            Class<?> owner;
            try {
                owner = XposedHelpers.findClass(name, classLoader);
            } catch (Throwable error) {
                Log.e(TAG, name + " unavailable", error);
                continue;
            }
            for (Method method : owner.getDeclaredMethods()) {
                String label = method.getName();
                if (!"b".equals(label) && !"c".equals(label)) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 1 || params[0] != float.class) continue;
                if (method.getReturnType() != String.class) continue;
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        float ratio = (Float) param.args[0];
                        String text = String.valueOf(param.getResult());
                        if (text.contains("mm")) return;
                        // 第十轮补：点按那一瞬间轮盘走的是这条「比例→文字」通道（ZoomUnit /
                        // ZOOM_TEXT），它只按原始比例出 1 / 3，轮盘于是整排闪回 0.6/1/2/3/6。
                        // 这里按同一套判据把 1.0 写 0.9、3.0 写 2.7，动画期间也就一致了。
                        if (wideFullFrame() && Math.abs(ratio - ONE) <= 0.01f) {
                            param.setResult(text.endsWith("×") ? WIDE_LABEL + "×" : WIDE_LABEL);
                            return;
                        }
                        if (teleFullFrame() && Math.abs(ratio - TELE_LABEL) <= 0.01f) {
                            param.setResult(text.endsWith("×") ? "2.7×" : "2.7");
                            return;
                        }
                        if (!wideOn()) return;
                        if (Math.abs(ratio - RATIO) > 0.01f) return;
                        param.setResult(text.endsWith("×") ? WIDE_LABEL + "×" : WIDE_LABEL);
                        if (!loggedUnitLabel) {
                            loggedUnitLabel = true;
                            Log.i(TAG, "unit label " + text + " -> " + param.getResult());
                        }
                    }
                });
                hooked++;
            }
        }
        Log.i(TAG, "unit label hooks=" + hooked);
    }

    /**
     * 轮盘上静态档位（0.6 / 1 / 3）的文字并不是上面那两个格式化器出的，最后是以 String
     * 交给 Canvas 绘制方法画出来的，所以在这一层按「整串相等」替换。只改文字，不改数值。
     *
     * <p>7.006.424：I6->W6、V8->Z8、s8->D8、na->ta、ua->Ea、n7->o7、p7->D7（prototype 与
     * strings 一一对应；旧的 e6 在 424 是 long 字段，文字方法换成了 b6，另见 installLabelHook）。
     */
    private static void installDrawLabelHook(Class<?> bar) {
        int hooked = 0;
        for (Method method : bar.getDeclaredMethods()) {
            String name = method.getName();
            if (!"W6".equals(name) && !"Z8".equals(name) && !"D8".equals(name)
                && !"ta".equals(name) && !"Ea".equals(name)
                && !"o7".equals(name) && !"D7".equals(name)) continue;
            boolean hasCanvas = false;
            for (Class<?> type : method.getParameterTypes()) {
                if ("android.graphics.Canvas".equals(type.getName())) hasCanvas = true;
            }
            if (!hasCanvas) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    boolean hp = nativeStops();
                    boolean wide = wideFullFrame();
                    boolean tele = teleFullFrame();
                    // 0.875 那一格的 "0.8" 是格式化层直接出的字面量，普通照片 / 风光 / 视频
                    // 不是 nativeStops 模式，所以这里必须只看「主摄满画幅」开关，否则漏改。
                    boolean wideStop = wideOn();
                    for (int i = 0; i < param.args.length; i++) {
                        if (!(param.args[i] instanceof String)) continue;
                        String text = (String) param.args[i];
                        // 0.875 四舍五入成 0.9：先把已格式化的 0.8 改掉（只在主摄满画幅开关打开时）。
                        if (wideStop && "0.8".equals(text)) { param.args[i] = WIDE_LABEL; continue; }
                        if (wideStop && "0.8\u00d7".equals(text)) { param.args[i] = WIDE_LABEL + "\u00d7"; continue; }
                        if (wideStop && "0.875".equals(text)) { param.args[i] = WIDE_LABEL; continue; }
                        if (!hp) continue;
                        if (wide && ("1".equals(text) || "1.0".equals(text))) param.args[i] = WIDE_LABEL;
                        else if (tele && ("3".equals(text) || "3.0".equals(text))) param.args[i] = "2.7";
                        else if (wide && "1\u00d7".equals(text)) param.args[i] = WIDE_LABEL + "\u00d7";
                        else if (tele && "3\u00d7".equals(text)) param.args[i] = "2.7\u00d7";
                        else if (hpExtra() && ("6".equals(text) || "6.0".equals(text))) {
                            param.args[i] = "5.4";
                        } else if (hpExtra() && "6\u00d7".equals(text)) {
                            param.args[i] = "5.4\u00d7";
                        } else if (hpExtra() && ("2".equals(text) || "2.0".equals(text))) {
                            param.args[i] = "1.8";
                        } else if (hpExtra() && "2\u00d7".equals(text)) {
                            param.args[i] = "1.8\u00d7";
                        }
                    }
                }
            });
            hooked++;
        }
        Log.i(TAG, "draw label hooks=" + hooked);
    }

    /** 单位是 mm 就换成等效焦距；带 × 的保持后缀，否则直接给倍率。 */
    private static String relabel(String text, String mm, String zoom) {
        if (text.contains("mm")) return text.replaceFirst("\\d+(\\.\\d+)?", mm);
        if (text.endsWith("\u00d7")) return zoom + "\u00d7";
        return zoom;
    }

    /**
     * 第十轮（真机探针链）：会话回调里 {@code zl.g0.R3(1.0)} 把 50MP 的倍率写回 1.0，随后
     * {@code d2.k()} 按「当前可用倍率区间」（此刻是 1.0~1.0）把轮盘的 {@code d2.i} 夹成 1.0，
     * {@code G3}（未映射，历史方法名）再拿这个 1.0 去 {@code d2.s0}，选中圈于是弹回 0.9。这里只补一处：夹取之后，
     * 如果模式确实是 50MP、用户刚点的是 2×、而且模型倍率（{@code yl.f.h}）真的是 2.0，
     * 就把显示倍率还回 2.0。不碰任何请求、不碰其他档位。
     */
    private static void installHighPixelWheelSync(ClassLoader loader) {
        Class<?> type = XposedHelpers.findClass(ZOOM_UI, loader);
        XposedHelpers.findAndHookMethod(type, "k", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                // 1.7×：会话倍率是 1.75，轮盘按原生 2.0 那一格停，夹取之后要还回 2.0，
                // 否则选中圈会弹到 0.9（第 303 轮实测过的现象）。
                if (hpWide17() && isHighPixel50Mp(loader)
                        && Math.abs(lastTap - TWO_SLOT) <= 1e-4f) {
                    try {
                        float now = XposedHelpers.getFloatField(p.thisObject, "i");
                        if (Math.abs(now - TWO_SLOT) > 1e-4f) {
                            XposedHelpers.setFloatField(p.thisObject, "i", TWO_SLOT);
                            Log.i(TAG, "hp 1.7 wheel " + now + " -> " + TWO_SLOT);
                        }
                    } catch (Throwable ignored) {
                    }
                    return;
                }
                if (!twoXTap() || !isHighPixel50Mp(loader)) return;
                if (modelRatio(p.thisObject) < 1.999f) return;
                try {
                    if (XposedHelpers.getFloatField(p.thisObject, "i") >= 1.999f) return;
                    XposedHelpers.setFloatField(p.thisObject, "i", 2f);
                } catch (Throwable ignored) {
                    // Presenter shape changed; leave the original value alone.
                }
            }
        });
    }

    /**
     * XPAN 的倍率上限被相机自己定在长焦原生 3.0（探针实测：进模式时
     * {@code d2.H(min=0.6, max=3.0, cur=1.0)}；点 6× 后 {@code s0(6.0)} 只闪一下，max 3.0 把
     * cur 夹回去并自动回点 3.0，成片仍是 65mm）。原厂点档表也没有 6.0 这一格。
     *
     * <p>这里只抬上限、不动别的：把交给轮盘的 max 改成 6.0，轮盘就能停在 6×，
     * 6.0 走原厂 {@code d2.s0} → {@code zl.g0} 的数码变焦（成片 144mm、数字倍率约 2.2）。
     * 两个入口都要改：
     * <ul>
     *   <li>{@code d2.H(min, max, cur, rect, cap, z)}：进模式/重建轮盘时的整表；</li>
     *   <li>{@code d2.e0(cur, min, max)}：缩放过程中的增量更新。</li>
     * </ul>
     * 只在 XPAN 且「开启长焦满画幅」打开时生效，哈苏超清与其他模式完全不受影响。
     */
    private static void installXpanRangeHook(ClassLoader loader) {
        Class<?> type = XposedHelpers.findClass(ZOOM_UI, loader);
        for (Method method : type.getDeclaredMethods()) {
            if (!"H".equals(method.getName()) || method.getParameterTypes().length != 6) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.args[1] instanceof Float)) return;
                    if (!xpanRange()) return;
                    if (((Float) param.args[1]) >= TELE_SLOT) return;
                    param.args[1] = TELE_SLOT;
                    if (!loggedXpanRange) {
                        loggedXpanRange = true;
                        Log.i(TAG, "xpan max zoom 3.0 -> 6.0 (" + lastMode + ")");
                    }
                }
            });
            break;
        }
        XposedHelpers.findAndHookMethod(type, "e0", float.class, float.class, float.class,
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.args[2] instanceof Float)) return;
                    if (!xpanRange()) return;
                    if (((Float) param.args[2]) < TELE_SLOT) param.args[2] = TELE_SLOT;
                }
            });
    }

    /** XPAN 的 6× 只在「原生点档 + 长焦满画幅开关」这条路上有意义。 */
    private static boolean xpanRange() {
        return on() && teleOn() && isXpanMode() && xpanExtra();
    }

    /**
     * 哈苏超清的倍率上限：不抬高的话，点档表里就算有 5.4，seekbar 也画不出来
     * （XPAN 的 6× 当初就是同一处 {@code d2.H(...)} 的 max 参数，见 {@link #installXpanRangeHook}）。
     * 只有「哈苏超清 + 焦段拓展」时抬到 6.0，关掉拓展立刻回到 3.0，轮盘也就回到三档。
     */
    private static boolean hpRange() {
        return hpExtra();
    }

    private static void installHpRangeHook(ClassLoader loader) {
        Class<?> type = XposedHelpers.findClass(ZOOM_UI, loader);
        for (Method method : type.getDeclaredMethods()) {
            if (!"H".equals(method.getName()) || method.getParameterTypes().length != 6) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.args[1] instanceof Float)) return;
                    if (!hpRange()) return;
                    if (((Float) param.args[1]) >= TELE_SLOT) return;
                    param.args[1] = TELE_SLOT;
                    if (!loggedHpRange) {
                        loggedHpRange = true;
                        Log.i(TAG, "hp max zoom -> 6.0 (" + lastMode + ")");
                    }
                }
            });
            break;
        }
        XposedHelpers.findAndHookMethod(type, "e0", float.class, float.class, float.class,
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.args[2] instanceof Float)) return;
                    if (!hpRange()) return;
                    if (((Float) param.args[2]) < TELE_SLOT) param.args[2] = TELE_SLOT;
                }
            });
    }

    /** 2× 在 50MP 里的两个已知回写点：{@code yl.f.g(2.0)} 的换算结果、buildSession 的 {@code a2()}。 */
    private static void installTwoXRestore(ClassLoader loader) {
        XposedHelpers.findAndHookMethod("yl.f", loader, "g", float.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!twoXTap() || !isHighPixel50Mp(loader)) return;
                if (!Float.valueOf(2f).equals(p.args[0])) return;
                if (!Float.valueOf(1f).equals(p.getResult())) return;
                p.setResult(2f);
            }
        });
        XposedHelpers.findAndHookMethod("zl.g0", loader, "a2", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!twoXTap() || !isHighPixel50Mp(loader)) return;
                if (!Float.valueOf(1f).equals(p.getResult())) return;
                if (!calledFrom("buildSession")) return;
                p.setResult(2f);
            }
        });
    }

    private static boolean twoXTap() {
        return highPixel() && zoomExtend() && Math.abs(lastTap - 2f) <= 1e-4f;
    }

    /**
     * 主摄那颗 1.7× 档（1.75）是否生效：哈苏超清 + 焦段拓展，或实验 marker {@code hp_qbc_zoom}。
     *
     * <p>它和 2× 一样走「回写」那条链路：相机在 50MP 里把 {@code yl.f.g(1.75)} 换算成 1.0、
     * {@code zl.g0.a2()} 也回 1.0，模块再把它们顶回 1.75，轮盘才停得住。
     */
    /**
     * 1.7×（请求 1.75）默认**关闭**。
     *
     * <p>第 306 轮：同一个包 19:51 能拍出 42mm，稍后又让 HAL 在
     * {@code libcamxtintlessalgo.so} 断言闪退——不是稳定配置，且和场景有关。
     * 先只在 marker {@code files/jiege/hp_zoom17} 存在时才启用，默认 1.7 档按原生 2×（48mm）出。
     */
    private static boolean hpWide17() {
        /*
         * 第 308 轮实测：0.9 关裁切后画面就是满幅 21mm（和普通照片 0.9 的实测比例 0.98），
         * 这时请求 1.75 得到的是 21 × 1.75 = 36.75mm，不是 42mm —— 1.75 只对「1×=24mm」的
         * 基准成立。所以 1.8 档默认改成**请求原厂 2.0 + 关裁切**：21 × 2.0 = 42mm，EXIF 42 / DZ 2.0。
         * 1.75 那条路只留作单变量对照：建 marker files/jiege/hp_zoom17 才启用。
         */
        if (!new File("/data/user/0/com.oplus.camera/files/jiege/hp_zoom17").exists()) return false;
        return highPixel() && hpExtra();
    }

    /**
     * 哈苏超清 50MP 里相机只认每颗镜头的原生档：{@code yl.f.g(5.4)} 会换算成 1.0、
     * {@code zl.g0.a2()} 也回 1.0，轮盘于是弹回 1×。这里按「哪一档」把它们顶回去：
     * <ul>
     *   <li>5.4 → 长焦相对倍率 5.4 / 3.0 = 1.8（APS 按长焦 72mm 基准裁，成片 130mm）；</li>
     *   <li>1.7× 档（原生 2.0）不在这里改写，请求保持 2.0，焦距由 HAL 表算 42mm。</li>
     * </ul>
     */
    private static void installQbcZoomRestore(ClassLoader loader) {
        XposedHelpers.findAndHookMethod("yl.f", loader, "g", float.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!isHighPixel50Mp(loader)) return;
                if (!(p.args[0] instanceof Float)) return;
                // 主线程这一路是轮盘自己在算「当前倍率」，改它会把这个圈画到错误的位置上
                // （真机：点 5.4 后圆点跑到 2.7 那一格、2.7 的标签被盖住）。只有相机线程
                // （会话/拍照请求）才换成相对倍率。
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return;
                float arg = (Float) p.args[0];
                float ratio = -1f;
                if ((arg == QBC_TELE_RATIO || arg == TELE_SLOT) && hpExtra()) {
                    ratio = QBC_TELE_RATIO / TELE_LABEL;
                }
                // 1.7×（= 原厂 2.0 那格）：和 5.4 一模一样，在**请求生成之前**把倍率换成 1.75。
                // 绝不能等请求建好再改 CONTROL_ZOOM_RATIO——那样裁切/传感器配置还是 2.0 的，
                // HAL 会断言闪退（第 303 轮）。这里换完，zoom_ratio、裁切、APS 判决一起按 1.75 走。
                else if (arg == TWO_SLOT && hpWide17()) {
                    ratio = QBC_ZOOM_RATIO;
                }
                if (ratio < 0) return;
                Object out = p.getResult();
                if (out instanceof Float && (Float) out == ratio) return;
                p.setResult(ratio);
                Log.i(TAG, "hp extra: yl.f.g " + arg + " -> " + ratio + " (was " + out + ")");
            }
        });
        /*
         * 会话回写（zl.g0.a2）故意**不改**：真机实测把 a2 顶成 1.75 / 5.4 会让相机多登记一格，
         * 轮盘上就出现两个「1.7」或两个「5.4」。原生值留着，只在请求换算（yl.f.g）这一层换成
         * 相对倍率，圆圈和选中圈都由原厂那一格负责。
         */
    }

    /**
     * 轮盘点档列表的「最后一道」快照。哈苏超清这一排是 {@code d2.i} 逐档累出来的：
     * 哪一档没进去、或者超过 6 个被相机丢掉，只能看最终列表。列表一变就记一行，
     * 只在哈苏超清 + 焦段拓展下记录。
     */
    private static void logClickPoints(Object presenter) {
        if (!(highPixel() && hasselbladOn())) return;
        try {
            Object value = XposedHelpers.getObjectField(presenter, "b");
            if (!(value instanceof List)) return;
            String now = String.valueOf(value);
            if (now.equals(lastPoints)) return;
            lastPoints = now;
            String all = "";
            try {
                all = String.valueOf(XposedHelpers.getObjectField(presenter, "c"));
            } catch (Throwable ignored) {
            }
            Log.i(TAG, "hp click points " + now + " | all " + all);
        } catch (Throwable ignored) {
            // presenter 形状变了就不记
        }
    }

    private static boolean qbcZoomTap() {
        return lightly() || Math.abs(lastTap - QBC_ZOOM_RATIO) <= 1e-4f;
    }

    /** marker 打开时这一次点档就是实验档；不吃「必须点过 1.75」的条件，避免首帧漏算。 */
    private static boolean lightly() {
        return QBC_ZOOM_MARKER.exists() && highPixel();
    }

    private static boolean calledFrom(String method) {
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            if (frame.getClassName().equals("zl.g0") && frame.getMethodName().equals(method)) return true;
        }
        return false;
    }

    private static float modelRatio(Object presenter) {
        try {
            Object model = XposedHelpers.getObjectField(presenter, "H0");
            Object state = XposedHelpers.getObjectField(model, "i");
            return XposedHelpers.getFloatField(state, "h");
        } catch (Throwable ignored) {
            return -1f;
        }
    }

    /** 记录用户点档的目标比例（{@code d2.s0(F)}），供 Wide21HiRes 判断这次拍照要不要关裁切。 */
    private static void installTapHook(ClassLoader classLoader) {
        Class<?> type = XposedHelpers.findClass(ZOOM_UI, classLoader);
        for (Method method : type.getDeclaredMethods()) {
            if (!"s0".equals(method.getName())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 1 || params[0] != float.class) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    float tap = (Float) param.args[0];
                    // 这里**不能**把 6.0 改写成 5.4：轮盘用这个值去找当前停在哪个圈，
                    // 5.4 不是相机登记过的档，会就近吸附到 2.7 那一格（真机现象）。
                    // 5.4 / 1.7 的换算只放在拍照请求那一层（yl.f.g）。
                    lastTap = tap;
                    if (QBC_ZOOM_MARKER.exists() || hpExtra()) {
                        Log.i(TAG, "tap zoom " + lastTap);
                    }
                }
            });
            break;
        }
    }

    /**
     * The presenter adds every wheel stop through {@code i(F)} (click points, max 6) and
     * {@code j(F)} (all points); the 1x entry is the hard-coded 1.0f. Replace it with 0.875 so the
     * camera itself asks for the 21 mm full-frame ratio.
     */
    private static void installPointHooks(ClassLoader classLoader) {
        Class<?> type = XposedHelpers.findClass(ZOOM_UI, classLoader);
        int hooked = 0;
        for (Method method : type.getDeclaredMethods()) {
            String name = method.getName();
            if (!"i".equals(name) && !"j".equals(name)) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 1 || params[0] != float.class) continue;
            final boolean clickPoints = "i".equals(name);
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    boolean fullFrame = active();
                    if (clickPoints && fullFrame) presenter = param.thisObject;
                    if (PASSTHROUGH.get()) return;
                    if (PhotoFocalLengths.handles(param.thisObject)) return;
                    float value = (Float) param.args[0];

                    // 「焦段拓展」关掉时，把相机登记进 50MP 点档表的 6× 收回去（2× 在 after 里不再补），
                    // 轮盘就回到原厂四档；开着才保留 6× 并补 2×。
                    if (clickPoints && highPixel() && !zoomExtend()
                        && Math.abs(value - TELE_SLOT) <= 1e-4f
                        && isHighPixel50Mp(param.thisObject.getClass().getClassLoader())) {
                        param.setResult(null);
                        return;
                    }
                    // 2× 那格在哈苏超清里代表 1.8×（42mm，第 315 轮把显示从 1.7 改成 1.8）。同 6× 的道理：底下的值留 2.0，
                    // 否则圆圈画不出来；显示写「1.7」，请求保持纳管前的 2.0，
                    // 焦距由 HAL 的 NonSAT 表按 2.0 锚点算成 42mm（第 314 轮改回）。
                    // 关掉「焦段拓展」时 2× 与 6× 两格一起收回，轮盘只剩 0.6 / 0.9 / 2.7。
                    if (clickPoints && highPixel() && !hpExtra()
                        && Math.abs(value - TWO_SLOT) <= 1e-4f
                        && isHighPixel50Mp(param.thisObject.getClass().getClassLoader())) {
                        param.setResult(null);
                        return;
                    }
                    // XPAN ships a 2× click point. Its own setting controls visibility.
                    if (clickPoints && isXpanMode() && !xpanExtra()
                        && Math.abs(value - TWO_SLOT) <= 1e-4f) {
                        param.setResult(null);
                        if (!loggedExtraOff) {
                            loggedExtraOff = true;
                            Log.i(TAG, "xpan 2x hidden (extra stops off)");
                        }
                        return;
                    }
                    if (!fullFrame) return;
                    if (nativeStops() && (wideOn() || teleOn() || (highPixel() && hasselbladOn()))) {
                        // 单摄链路（哈苏超清第七十八轮、大师第八十三轮）：每颗镜头只有几档
                        // 「合法原生倍率」——超广角 0.6、主摄 1.0（及 2.0 数码档）、长焦 3.0。
                        // 比它更广的请求会被会话重建拒绝（哈苏超清）或被判给更广的镜头
                        // （大师：0.875→超广角、2.7→主摄，就是 Zeku 报的现象）。所以这里
                        // **不请求 0.875 / 2.7**，只保留相机自己登记过的原生档，满幅由
                        // Wide21HiRes 关掉数码裁切实现：
                        //   超广角 0.6 → 16mm（本来就满幅，不用动）
                        //   主摄   1.0 → 21mm（关掉 1.1429 裁切）
                        //   长焦   3.0 → 65mm（关掉 1.11 裁切）
                        // 显示层再把 1.0 写「0.9」、3.0 写「2.7」，轮盘上就是 16 / 21 / 65。
                        // 保留相机登记的 6.0（数码变焦），继续跳过 10.0（废格子）。
                        if (!clickPoints) return;   // j() 灌全量刻度，保持相机原样
                        // 5.4×（130mm）用原厂那格 6× 的坑位：**底下的值仍然是 6.0**，
                        // 因为轮盘的圆圈是按相机认得的原生档画出来的，换成 5.4 后画不出来
                        // （真机实测：点档表里明明有 5.4，轮盘只剩 0.6 / 0.9 / 2.7）。
                        // 所以 6.0 照常登记，只在显示层写「5.4」、点档时当成 5.4 处理。
                        if (Math.abs(value - UNUSED_SLOT) <= 1e-4f) {
                            param.setResult(null);
                            if (!loggedTele) {
                                loggedTele = true;
                                Log.i(TAG, "d2 " + param.method.getName() + " " + value
                                    + " skipped (" + lastMode + ")");
                            }
                            return;
                        }
                        // 哈苏超清两档基础焦段直接请求满幅倍率（第 78 轮验过这条老路）：
                        //   1.0 → 0.875（主摄满幅 21mm，DZ 1.0000）
                        //   3.0 → 2.7  （长焦原生 65mm）
                        // 2.0 / 6.0 保持原样，交给显示层写 1.7 / 5.4。
                        /*
                         * 0.9×（21mm）走「停原生 1.0 + 关裁切」，**不请求 0.875**。
                         * 第 305 轮单变量：一旦会话按 0.875 建，1.7× 的 1.75 正好是它的 2 倍，
                         * 落在 HAL 的 ISZ 边界上 → libcamxtintlessalgo 断言、相机闪退。
                         *
                         * 第 309 轮：EXIF 焦距**不再由模块改写**——相机按
                         * [EquivalentFocalLengthIn35mmSAT] 分段线性表自己算（1.0→24、2.7→65）；
                         * 把主摄段改成 1.0→21 之后，0.9× 与 1.8× 都由 HAL 原生写对。
                         * 这里保持原样（停相机自己认的原生档），画面口径由 DisableZoomCrop 决定。
                         */
                        // 第八十三轮：2× 是相机原生登记过的合法档（主摄数码 2.0，等效约 48mm），
                        // Zeku 要求保留并点得动。它本来就在点档表里，这里只保证不被误删。
                        return;
                    }
                    if (Math.abs(value - ONE) <= 1e-4f && wideOn()) {
                        param.args[0] = RATIO;
                        param.setObjectExtra(EXTRA_BASE, Boolean.TRUE);
                        if (!loggedPoint) {
                            loggedPoint = true;
                            Log.i(TAG, "d2 " + param.method.getName() + " 1.0 -> " + RATIO);
                        }
                    } else if (clickPoints && wideOn() && Math.abs(value - UNUSED_SLOT) <= 1e-4f) {
                        // 10x 那一格从来不显示，回收给 1x，让 0.875 单独占一格。
                        // 只动点档 i()：j() 灌的是全量刻度 d2.c（本来就排好序），别去搅它。
                        param.args[0] = ONE;
                        if (!loggedSlot) {
                            loggedSlot = true;
                            Log.i(TAG, "d2 " + param.method.getName() + " 10.0 -> 1.0 (recycled slot)");
                        }
                    } else if (clickPoints && teleOn() && Math.abs(value - TELE_SLOT) <= 1e-4f) {
                        // 6x 换成 2.7x：HAL 一过 2.7 就切长焦，点它就是长焦原生、不再裁。
                        param.args[0] = TELE_RATIO;
                        if (!loggedTele) {
                            loggedTele = true;
                            Log.i(TAG, "d2 " + param.method.getName() + " 6.0 -> " + TELE_RATIO
                                + " (tele native)");
                        }
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (on() && !PASSTHROUGH.get() && isXpanMode()) {
                        addXpanSix(param.thisObject);
                    }
                    if (!clickPoints) return;
                    boolean addTwo = !PASSTHROUGH.get() && highPixel() && zoomExtend()
                        && Math.abs((Float) param.args[0] - TELE_SLOT) <= 1e-4f
                        && isHighPixel50Mp(param.thisObject.getClass().getClassLoader());
                    if (!active() && !addTwo) return;
                    // 有的模式（大师）没有 10x 那一格可回收，1x 会整档消失：补一个 1.0 回来。
                    if (param.getObjectExtra(EXTRA_BASE) != null && !highPixel() && wideOn()) {
                        addBackOne(param.thisObject);
                    }
                    if (addTwo) addHighPixelTwo(param.thisObject);
                    sortClickPoints(param.thisObject);
                    logClickPoints(param.thisObject);
                }
            });
            hooked++;
        }
        if (hooked == 0) Log.i(TAG, "zoom points: no i/j(float) on " + ZOOM_UI);
    }

    /**
     * 大师模式的「默认广角焦段」解析出来是 1.16(28mm)：点档基准于是变成 1.1，1x 名存实亡。
     * 这里只在 professional 模式下、且结果确实是 1.16 时，换成 1(24) —— 与照片模式一致，
     * 轮盘上才会出现 1×，并让 {@link #installPointHooks} 的 1.0 -> 0.875 规则有机会命中。
     */
    private static void installDefaultStopHook(ClassLoader classLoader) {
        Class<?> type = XposedHelpers.findClass(ZOOM_FOCAL, classLoader);
        int hooked = 0;
        for (Method method : type.getDeclaredMethods()) {
            if (!"e".equals(method.getName())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length != 1 || params[0] != String.class) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object mode = param.args[0];
                    if (mode != null) {
                        String next = String.valueOf(mode).toLowerCase(Locale.ROOT);
                        if (!next.equals(lastMode)) {
                            lastMode = next;
                            lastTap = -1f;
                        }
                    }
                    if (!on()) return;
                    Object result = param.getResult();
                    if (result == null || mode == null) return;
                    String modeName = String.valueOf(mode).toLowerCase(Locale.ROOT);
                    float ratio;
                    try {
                        ratio = XposedHelpers.getFloatField(result, "a");
                    } catch (Throwable error) {
                        return;
                    }
                    if (!modeName.contains(PRO_MODE)) return;
                    if (Math.abs(ratio - PRO_BASE) > 5e-3f) return;
                    try {
                        Constructor<?> constructor =
                            result.getClass().getDeclaredConstructor(String.class, String.class);
                        constructor.setAccessible(true);
                        param.setResult(constructor.newInstance("1", "24"));
                        if (!loggedDefaultStop) {
                            loggedDefaultStop = true;
                            Log.i(TAG, "default wide stop 1.16 -> 1(24) in " + mode);
                        }
                    } catch (Throwable error) {
                        if (!loggedDefaultStop) {
                            loggedDefaultStop = true;
                            Log.e(TAG, "default wide stop rewrite failed", error);
                        }
                    }
                }
            });
            hooked++;
        }
        if (hooked == 0) Log.i(TAG, "default wide stop: no e(String) on " + ZOOM_FOCAL);
    }

    /**
     * 1x 那格被换成 0.875 后，若这个模式没有 10x 废格子可回收（大师模式就是这样），
     * 点档就会少一个 1x。这里在原调用之后补一次 {@code d2.i(1.0f)}，把 1x 加回列表。
     */
    @SuppressWarnings("rawtypes")
    private static void addBackOne(Object presenter) {
        try {
            Object value = XposedHelpers.getObjectField(presenter, "b");
            if (!(value instanceof List)) return;
            List list = (List) value;
            for (Object item : list) {
                if (!(item instanceof Number)) continue;
                if (Math.abs(((Number) item).floatValue() - ONE) < 1e-3f) return;
            }
            if (list.size() >= MAX_POINTS) return;
            PASSTHROUGH.set(Boolean.TRUE);
            try {
                XposedHelpers.callMethod(presenter, "i", ONE);
            } finally {
                PASSTHROUGH.set(Boolean.FALSE);
            }
            if (!loggedBackOne) {
                loggedBackOne = true;
                Log.i(TAG, "click point 1.0 kept next to 0.875");
            }
        } catch (Throwable error) {
            if (!loggedBackOne) {
                loggedBackOne = true;
                Log.e(TAG, "keep 1.0 click point failed", error);
            }
        }
    }

    /**
     * XPAN 的原厂点档表只有 0.6 / 1 / 2 / 3（探针实测：{@code d2.i} 依次收到
     * 0.6/1.0/2.0/3.0，{@code d2.j} 也只有 0.6/1.0/2.0/3.0/1.16/1.45），没有 6.0，
     * 所以光放开 {@code UNUSED_SLOT} 的过滤不会冒出 6×。这里按原厂自己的登记方式
     * （{@code d2.j} 全量刻度 + {@code d2.i} 点档）补一格长焦数码 6.0：
     * 6x 属于长焦，沿用「开启长焦满画幅」开关；只补一次，列表已有 6.0 或满了就不动。
     */
    private static void addXpanSix(Object presenter) {
        if (!teleOn() || !xpanExtra()) return;
        Object value;
        try {
            value = XposedHelpers.getObjectField(presenter, "b");
        } catch (Throwable error) {
            return;
        }
        if (!(value instanceof List)) return;
        List<?> points = (List<?>) value;
        if (points.size() >= MAX_POINTS) return;
        for (Object item : points) {
            if (item instanceof Number
                && Math.abs(((Number) item).floatValue() - TELE_SLOT) < 1e-3f) return;
        }
        PASSTHROUGH.set(Boolean.TRUE);
        try {
            XposedHelpers.callMethod(presenter, "j", TELE_SLOT);
            XposedHelpers.callMethod(presenter, "i", TELE_SLOT);
        } catch (Throwable error) {
            if (!loggedXpanSix) {
                loggedXpanSix = true;
                Log.e(TAG, "xpan 6x click point failed", error);
            }
            return;
        } finally {
            PASSTHROUGH.set(Boolean.FALSE);
        }
        if (!loggedXpanSix) {
            loggedXpanSix = true;
            Log.i(TAG, "xpan click point 6.0 added (" + lastMode + ")");
        }
    }

    private static boolean isHighPixel50Mp(ClassLoader loader) {
        try {
            // 原厂高像素模式用 u9.e.Q（pref_camera_200m）的 on/off 状态选择 200MP 变焦配置。
            // 7.006.424：q9.e -> u9.e，字段 Q 未改名（同一个 "pref_camera_200m" DataKey）。
            // 找不到就落进 catch 返回 false，即「不是 50MP」，不会抛异常。
            Class<?> managerClass = XposedHelpers.findClass("com.oplus.camera.data.DataManager", loader);
            Class<?> keyClass = XposedHelpers.findClass("u9.e", loader);
            Object manager = XposedHelpers.callStaticMethod(managerClass, "getInstance");
            Object key = XposedHelpers.getStaticObjectField(keyClass, "Q");
            return "off".equals(XposedHelpers.callMethod(manager, "b", key, "off"));
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * 第 294 轮实验：marker {@code files/jiege/hp_qbc_zoom} 在时，把 2× 那一档换成 1.75×
     * （APS 相对倍率正好 2.0、约 42mm），用来验证「QBC 只在硬件原生裁切倍数上有效」这个猜测。
     * 只在哈苏超清 + 焦段拓展下生效，默认不存在。
     */
    private static float twoSlot() {
        return QBC_ZOOM_MARKER.exists() ? QBC_ZOOM_RATIO : 2.0f;
    }

    /**
     * 第 294 轮实验二：在长焦点档表里补一个 5.4×（相对倍率 2.0，约 130mm），和 6× 并存。
     * 相机侧点档上限 6 个：现有 0.6 / 1.0 / 2.0 / 3.0 / 6.0 正好剩一位。
     */
    /*
     * 5.4× 不再往点档表里插一格：真机证明插进去的那一格轮盘画不出来，而原厂 6× 那格
     * 只要把显示改成 5.4 就天然可用（第 299 轮）。所以这里不再有 addQbcTelePoint。
     */

    private static void addHighPixelTwo(Object presenter) {
        // 字段名随相机小版本变化：这里抛出去会跳过同一回调里的排序/日志（轮盘顺序又乱）。
        Object value;
        try {
            value = XposedHelpers.getObjectField(presenter, "b");
        } catch (Throwable error) {
            if (!loggedQbcZoom) {
                loggedQbcZoom = true;
                Log.e(TAG, "hp 2x slot: presenter has no b", error);
            }
            return;
        }
        if (!(value instanceof List)) return;
        List<?> points = (List<?>) value;
        final float slot = twoSlot();
        // 长焦那颗可能是原厂 6.0，也可能被 QbcTelePoint 改成了 5.4（第 294 轮实验三）。
        boolean teleAnchor = points.contains(TELE_SLOT) || points.contains(QBC_TELE_RATIO);
        if (points.size() >= MAX_POINTS || points.contains(slot) || !teleAnchor) return;
        PASSTHROUGH.set(Boolean.TRUE);
        try {
            // 原厂分别登记显示点和全量倍率。让 j() 自己检查可用范围。
            XposedHelpers.callMethod(presenter, "j", slot);
            XposedHelpers.callMethod(presenter, "i", slot);
            if (slot != 2.0f && !loggedQbcZoom) {
                loggedQbcZoom = true;
                Log.i(TAG, "hp 2x slot -> " + slot + " (qbc experiment)");
            }
        } finally {
            PASSTHROUGH.remove();
        }
    }

    /**
     * d2.b 是轮盘那几个圈的数据（ArrayList&lt;Float&gt;）。相机按插入顺序装进去
     * （0.6 / 0.875 / 2 / 3 / 2.7 / 回收槽），这里排成升序，轮盘上才是 0.6→0.8→1→2→2.7→3。
     */
    @SuppressWarnings("rawtypes")
    private static void sortClickPoints(Object presenter) {
        try {
            Object value = XposedHelpers.getObjectField(presenter, "b");
            if (!(value instanceof List)) return;
            List list = (List) value;
            if (list.size() < 2) return;
            java.util.Collections.sort(list, new java.util.Comparator<Object>() {
                @Override public int compare(Object left, Object right) {
                    return Float.compare(((Number) left).floatValue(),
                        ((Number) right).floatValue());
                }
            });
            if (!loggedSort) {
                loggedSort = true;
                Log.i(TAG, "click points sorted: " + list);
            }
        } catch (Throwable error) {
            if (!loggedSort) {
                loggedSort = true;
                Log.e(TAG, "click points sort failed", error);
            }
        }
    }

    /**
     * 往「比例 → 焦距」表里补我们自己的两档：{@code 0.875(21)} 与 {@code 2.7(65)}。
     *
     * <p>这张表只决定标签文字（轮盘的档位来自 {@code d2.i/j} 的点档列表），补进去才有点档时
     * 那一下「21mm / 65mm」的显示；2.7 缺项时相机会把整串文字清空，表现成「2.7X 消失」。
     */
    private static void installStopListHook(ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod(CONFIG, classLoader, "u", String.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!active()) return;
                Object key = param.args[0];
                boolean wideList = WIDE_STOPS.equals(key);
                boolean labelList = ALL_STOPS.equals(key) || NO_SAT_STOPS.equals(key);
                if (!wideList && !labelList) return;
                Object result = param.getResult();
                if (!(result instanceof List)) return;
                List<?> list = (List<?>) result;
                // 0.875(21)：广角候选表放最前面；标签表插在 0.6(16) 后面（保持升序）。
                boolean needWide = (wideOn() || (highPixel() && hasselbladOn()))
                    && !containsValue(list, STOP);
                // 2.7(65)：点 2.7 时那一下毫米数靠这张表，缺了它文字会整串消失。
                boolean needTele = labelList && (teleOn() || (highPixel() && hasselbladOn()))
                    && !containsValue(list, TELE_STOP);
                // 哈苏超清「焦段拓展」两档：这张表缺一项，轮盘上那一格的文字会整串消失、
                // 连点档都画不出来（第 78 轮 2.7 的同一个坑）。所以标签要一起补。
                // 第 303 轮：往这张表里塞 1.75(42) / 5.4(130) 会让轮盘多出相机不认的档，
                // 拍照时 HAL 断言（点 1.7× 闪退）。两格靠原厂 2.0 / 6.0 的坑位 + 显示层改名即可。
                boolean needHpWide = false;
                boolean needHpTele = false;
                if (!needWide && !needTele && !needHpWide && !needHpTele) return;
                List<Object> copy = new ArrayList<>(list.size() + 4);
                if (wideList && needWide) copy.add(STOP);
                copy.addAll(list);
                if (labelList && needWide) insertAfter(copy, "0.6(", STOP);
                if (needTele) insertAfter(copy, "2(", TELE_STOP);
                if (needHpWide) insertAfter(copy, "1(", HP_WIDE_STOP);
                if (needHpTele) insertAfter(copy, "3(", HP_TELE_STOP);
                param.setResult(copy);
                if (!loggedList) {
                    loggedList = true;
                    Log.i(TAG, "labels " + key + " wide=" + needWide + " tele=" + needTele);
                }
            }
        });
    }

    private static boolean containsValue(List<?> list, String value) {
        for (Object item : list) {
            if (value.equals(String.valueOf(item))) return true;
        }
        return false;
    }

    /** 按升序插到以 {@code prefix} 开头的第一项后面；找不到就追加到末尾。 */
    private static void insertAfter(List<Object> list, String prefix, String value) {
        for (int i = 0; i < list.size(); i++) {
            if (String.valueOf(list.get(i)).startsWith(prefix)) {
                list.add(i + 1, value);
                return;
            }
        }
        list.add(value);
    }
}
