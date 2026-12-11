package local.jiege.hook.highpixel;

import android.media.MediaFormat;

import java.io.File;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * 哈苏超清 4K 实况的色域标签：像素是 sRGB 级（BT.709）的颜色，相机却按 HDR 默认标成 BT.2020，
 * 播放器按 BT.2020 解释 → 只有高像素模式的实况“过艳”（普通模式的像素确实是 BT.2020，所以正常）。
 *
 * <p>实测（2026-11-06）：50MP 实况片段按 BT.2020 矩阵解出的 RGB 与封面的 sRGB 值逐块一致
 * （台灯/图标/金属罐/桌面差 2–4 级）；而普通模式的实况片段与封面按 BT.2020 才对得上。
 *
 * <p>做法：相机在 {@code oh.y1.H1} 里用
 * {@code CameraConfig.getConfigIntArrayValue("com.oplus.camera.livephoto.color.dataspace.value")}
 * 决定实况编码的色彩（格式是 {@code [range, standard, transfer]}，不配时走 HDR 默认 {2,6,7}）。
 * 这里只在高像素模式建格式时把它答成 {@code {1,1,7}} = 全范围 / BT.709 / HLG：
 * 色域按 BT.709（不再被放大），HDR 曲线保留。
 * marker {@code files/jiege/hp_livecolor_bt709} 控制，关掉即回相机默认。
 */
public final class HighPixelLiveColor {
    private static final String TAG = "HighPixelLiveColor";
    private static final String PRESENTER = "oh.y1";
    private static final String BUILD_FORMATS = "H1";
    /** 类名来自反编译：com.oplus.camera.configure.CameraConfig。 */
    private static final String CAMERA_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String DATASPACE_KEY = "com.oplus.camera.livephoto.color.dataspace.value";
    private static final String HIGH_PIXEL_MODE = "high_pixel_mode";
    private static final File ENABLE =
        new File("/data/user/0/com.oplus.camera/files/jiege/hp_livecolor_bt709");
    private static final String MODE_KEY = "pref_camera_mode_key";

    /** MediaFormat: COLOR_RANGE_FULL / COLOR_STANDARD_BT709 / COLOR_TRANSFER_HLG. */
    private static final int[] BT709_HLG = {1, 1, 7};

    /** H1 调用的线程里是否在为高像素模式建实况格式（CameraConfig 的读取发生在 H1 内部）。 */
    private static final ThreadLocal<Boolean> HIGH_PIXEL = new ThreadLocal<>();

    private static boolean logged;
    private static boolean loggedName;
    private static boolean loggedDataspace;
    private static ClassLoader loader;
    private static long modeCheckedAt;
    private static boolean highPixelMode;
    private static long checkedAt;
    private static boolean on;

    private HighPixelLiveColor() {}

    public static void installCamera(ClassLoader classLoader) {
        loader = classLoader;
        Log.guard(TAG, "high pixel live colour", () -> {
            Class<?> presenter = XposedHelpers.findClass(PRESENTER, classLoader);
            XposedBridge.hookAllMethods(presenter, BUILD_FORMATS, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    HIGH_PIXEL.set(refresh() && isHighPixel(param.thisObject));
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!Boolean.TRUE.equals(HIGH_PIXEL.get())) return;
                        Object result = param.getResult();
                        if (result instanceof MediaFormat[]) {
                            for (MediaFormat format : (MediaFormat[]) result) {
                                if (format == null) continue;
                                String mime = format.getString(MediaFormat.KEY_MIME);
                                if (mime == null || !mime.startsWith("video/")) continue;
                                int width = format.containsKey(MediaFormat.KEY_WIDTH)
                                    ? format.getInteger(MediaFormat.KEY_WIDTH) : 0;
                                if (width < 4096) continue;
                                int old = format.containsKey("color-standard")
                                    ? format.getInteger("color-standard") : -1;
                                format.setInteger("color-standard", 1);
                                format.setInteger("color-transfer", 7);
                                format.setInteger("color-range", 1);
                                if (!logged) {
                                    logged = true;
                                    Log.i(TAG, "high pixel live " + width + "x"
                                        + (format.containsKey(MediaFormat.KEY_HEIGHT)
                                            ? format.getInteger(MediaFormat.KEY_HEIGHT) : 0)
                                        + " colour " + old + " -> 1 (BT.709/HLG/full)");
                                }
                            }
                        }
                    } finally {
                        HIGH_PIXEL.remove();
                    }
                }
            });
            Class<?> config = XposedHelpers.findClass(CAMERA_CONFIG, classLoader);
            XposedHelpers.findAndHookMethod(config, "getConfigIntArrayValue", String.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!refresh()) return;
                        if (!DATASPACE_KEY.equals(param.args[0])) return;
                        boolean hp = isHighPixelMode();
                        if (!loggedDataspace) {
                            loggedDataspace = true;
                            Log.i(TAG, "dataspace requested, highPixel=" + hp
                                + (hp ? " -> BT.709/HLG/full" : " -> camera default"));
                        }
                        if (!hp) return;
                        param.setResult(BT709_HLG.clone());
                    }
                });
            Log.i(TAG, "installed" + (refresh() ? "" : " (idle)"));
        });
    }

    /** 相机当前模式（DataManager 的 pref_camera_mode_key），缓存 500 ms。 */
    private static synchronized boolean isHighPixelMode() {
        long now = System.currentTimeMillis();
        if (modeCheckedAt != 0 && now - modeCheckedAt < 500) return highPixelMode;
        modeCheckedAt = now;
        try {
            Object key = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("cb.a", loader), "b", MODE_KEY);
            Object manager = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("com.oplus.camera.data.DataManager", loader), "getInstance");
            Object value = XposedHelpers.callMethod(manager, "b", key, "common");
            highPixelMode = "highPixel".equals(value);
        } catch (Throwable error) {
            highPixelMode = false;
            if (!loggedName) {
                loggedName = true;
                Log.e(TAG, "mode state", error);
            }
        }
        return highPixelMode;
    }

    private static boolean isHighPixel(Object presenter) {
        String name = modeName(presenter);
        String normalized = name.toLowerCase().replace("_", "");
        boolean high = normalized.equals("highpixel") || normalized.equals("highpixelmode");
        if (!loggedName) {
            loggedName = true;
            Log.i(TAG, "presenter mode name: '" + name + "' highPixel=" + high);
        }
        return high;
    }

    private static String modeName(Object presenter) {
        try {
            Object name = XposedHelpers.callMethod(presenter, "getCurrentModeName");
            return name instanceof String ? (String) name : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < 500) return on;
        checkedAt = now;
        boolean was = on;
        on = ENABLE.exists() && Settings.get(ModuleSettings.HASSELBLAD_HP);
        if (was != on) logged = false;
        return on;
    }
}
