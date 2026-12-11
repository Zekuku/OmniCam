package local.jiege.hook.livephoto;

import android.media.MediaFormat;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * 实况视频轨的颜色标签：相机的像素是 <b>BT.709/sRGB 色域</b>，文件却写成 BT.2020。
 *
 * <p>第四十八轮的归因（有代码与测量双重证据）：实况视频有自己的一对 GL 着色器
 * （{@code VideoEffectPipeline}，45/47 号），它们把预览纹理按 {@code itu_601_full_range} 转成 RGB，
 * 之后只做 HDR 变换 1D LUT 与 3D look LUT，<b>没有任何一步把 primaries 转成 BT.2020</b>；
 * 而编码器 surface 的 dataspace 是 BT.2020（{@code GraphicBufferSource: setting dataspace: 0xa060000}），
 * 于是文件里写着 BT.2020、像素却是 709 色域 → 播放器把 709 当 2020 展开，就是“过艳”。
 * 按 BT.2020 解色卡，绿色块色度 (0.204,0.751) 与封面 (0.300,0.600) 对不上；按 BT.709 解是 (0.310,0.584)，
 * 平均色度误差 0.066 → 0.045。
 *
 * <p>所以本类把编码器 MediaFormat 的 {@code color-standard} 答成 <b>BT.709</b>（transfer 仍 HLG、
 * range 仍 full）。实测文件 VUI 变成 {@code yuv420p10le(pc, bt709/bt709/arib-std-b67)}，颜色与封面一致
 * （Zeku 实拍确认）。这条不损失 HDR：播放时 {@code setExtendedRangeBrightness} 一样到 ratio 4.926，
 * 解码输出 dataspace 与 BT.2020 版完全相同。
 *
 * <p><b>只对哈苏超清（highPixel）的实况生效</b>。普通照片模式的实况是 1728×1296，像素本来就是
 * BT.2020（2026-11-09 实测：按 BT.2020 解与封面逐块色度差 0.0036，按 BT.709 解 0.0069），相机默认
 * 标签 {BT.2020, HLG, limited} 就是对的；这里若也改成 BT.709，会把 2020 的像素当 709 播 → 偏色。
 *
 * <p>颜色标准由设置 {@code hp_live_color_mode} 决定：0 = 709+HLG（再由 {@link LiveColorEncode}
 * 转成 2020/HLG，慢但真 HDR）；1 = 709+SDR（不转码，快、标准 SDR 标签，但没有 HDR 亮度）。
 *
 * <p>实验开关（默认关闭）：建空文件 {@code files/jiege/livephoto_color_bt2020} 可退回旧的
 * “BT.2020 标签 + 过饱和”行为，用于对照。另有 {@code files/jiege/livephoto_color_off} 可整体关掉本类。
 * 只改编码器的标签，不改像素。
 */
public final class LivePhotoColor {
    private static final String TAG = "LivePhotoColor";
    /** 实况 presenter：H1 返回 [主视频, 子视频] 的 MediaFormat。 */
    private static final String PRESENTER = "oh.y1";
    private static final String BUILD_FORMATS = "H1";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File OFF = new File(ROOT, "livephoto_color_off");

    /** MediaFormat.COLOR_STANDARD_BT709 / BT2020, COLOR_TRANSFER_HLG, COLOR_RANGE_FULL. */
    private static final int BT709 = 1;
    private static final int BT2020 = 6;
    private static final int HLG = 7;
    /** MediaFormat.COLOR_TRANSFER_SDR_VIDEO = BT.709 的 SDR 曲线。 */
    private static final int SDR = 3;
    private static final int FULL = 1;
    /** 兜底：即使模式名没认出来，4096 宽的主轨也按 50MP 处理（子视频仍靠模式名）。 */
    private static final int HIGH_PIXEL_MIN_WIDTH = 4096;
    /** 对照用：建这个空文件退回 BT.2020 标签（像素没变，只是播放器会过饱和）。 */
    private static final File EXPERIMENT_BT2020 = new File(ROOT, "livephoto_color_bt2020");

    /** Last mode name seen when the live video formats were built (read by {@link LiveColorEncode}). */
    private static volatile String lastMode = "";

    private static long checkedAt;
    private static boolean off;
    private static boolean logged;
    private static boolean loggedSkip;

    private LivePhotoColor() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "install", () -> {
            Class<?> presenter = XposedHelpers.findClass(PRESENTER, classLoader);
            XposedBridge.hookAllMethods(presenter, BUILD_FORMATS, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (disabled()) return;
                    lastMode = modeName(param.thisObject);
                    boolean highPixel = isHighPixel(lastMode);
                    boolean sdr = sdr709();
                    // POP (retroCamera) has its own LUT chain and a long verified history; leave
                    // its live clips exactly as they were until the same measurement is done there.
                    if ("retroCamera".equals(lastMode)) return;
                    Object result = param.getResult();
                    if (!(result instanceof MediaFormat[])) return;
                    for (MediaFormat format : (MediaFormat[]) result) {
                        if (format == null) continue;
                        try {
                            String mime = format.getString(MediaFormat.KEY_MIME);
                            if (mime == null || !mime.startsWith("video/")) continue;
                            int width = integer(format, MediaFormat.KEY_WIDTH);
                            if (!highPixel && width < HIGH_PIXEL_MIN_WIDTH) {
                                if (!loggedSkip) {
                                    loggedSkip = true;
                                    Log.i(TAG, "keep camera default for mode='" + lastMode + "' "
                                        + width + "x" + integer(format, MediaFormat.KEY_HEIGHT)
                                        + " (normal live is BT.2020 already)");
                                }
                                continue;
                            }
                            int oldStandard = integer(format, "color-standard");
                            int oldTransfer = integer(format, "color-transfer");
                            int oldRange = integer(format, "color-range");
                            boolean experiment2020 = !sdr && EXPERIMENT_BT2020.exists();
                            format.setInteger("color-standard", experiment2020 ? BT2020 : BT709);
                            format.setInteger("color-transfer", sdr ? SDR : HLG);
                            format.setInteger("color-range", FULL);
                            if (!logged) {
                                logged = true;
                                Log.i(TAG, "live video " + integer(format, MediaFormat.KEY_WIDTH) + "x"
                                    + integer(format, MediaFormat.KEY_HEIGHT) + " color ("
                                    + oldStandard + "," + oldTransfer + "," + oldRange + ") -> ("
                                    + integer(format, "color-standard") + ","
                                    + integer(format, "color-transfer") + ",1)"
                                    + (experiment2020 ? " BT.2020/HLG/full (experiment)"
                                        : sdr ? " BT.709/SDR/full (fast, no transcode)"
                                              : " BT.709/HLG/full (will transcode to 2020/HLG)"));
                            }
                        } catch (Throwable error) {
                            Log.e(TAG, "format color", error);
                        }
                    }
                }
            });
            Log.i(TAG, "installed" + (disabled() ? " (off)" : "")
                + " color mode=" + (sdr709() ? "SDR709 (fast)" : "HLG2020 (transcode)"));
        });
    }

    static String lastMode() {
        return lastMode;
    }

    /** 设置里选了 BT.709 + SDR（快速、不转码）？ */
    static boolean sdr709() {
        return Settings.getInt(ModuleSettings.HP_LIVE_COLOR_MODE)
            == ModuleSettings.HP_LIVE_COLOR_SDR709;
    }

    /** 哈苏超清的模式名（HANDOFF 里实测的模式切换日志用的是 {@code highPixel}）。 */
    private static boolean isHighPixel(String name) {
        String normalized = name == null ? "" : name.toLowerCase().replace("_", "");
        return normalized.equals("highpixel") || normalized.equals("highpixelmode");
    }

    private static String modeName(Object presenter) {
        try {
            Object name = XposedHelpers.callMethod(presenter, "getCurrentModeName");
            return name instanceof String ? (String) name : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int integer(MediaFormat format, String key) {
        try {
            return format.containsKey(key) ? format.getInteger(key) : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static synchronized boolean disabled() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < 500) return off;
        checkedAt = now;
        off = OFF.exists();
        return off;
    }
}
