package local.jiege.hook.mastermode;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * 大师效果（饱和度 / 对比度）注入探针：把值送进调色盘，看照片到底认不认。
 *
 * <p>背景见 {@code artifacts/master-effect/README.md} §七：大师效果面板口走不到，但滤镜 Presenter
 * （{@code gg.p}，符号表里的 {@code FilterPresenter}）里有现成的 {@code m3(int contrast, int saturation)}，
 * 它把值写进 {@code key_palette_contrast} / {@code key_palette_saturation}，重建调色盘 LUT；
 * 拍照请求里再由 {@code onPrepareCaptureRequest} 读出来，变成 {@code com.oplus.master.saturation} /
 * {@code com.oplus.master.contrast} 两个请求参数。
 *
 * <p>本类只做一件小事：拍照请求准备时，把 {@code files/jiege/master_effect.txt} 里的值交给 {@code m3}
 * （每帧现读，值变了才写；改文件不用重启相机）。文件形如 {@code sat=60,con=30}，也接受纯数字 {@code 60,30}。
 * 没有文件就完全不装钩子。
 */
public final class MasterPaletteProbe {
    private static final String TAG = "MasterEffect";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File FILE = new File(ROOT, "master_effect.txt");

    private static volatile int lastCon = Integer.MIN_VALUE;
    private static volatile int lastSat = Integer.MIN_VALUE;
    private static boolean loggedNulls;

    private MasterPaletteProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.i(TAG, "probe install: file=" + FILE.exists());
        if (!FILE.exists()) return;

        Log.guard(TAG, "palette write", () -> {
            final Symbols symbols = Symbols.get();
            java.lang.reflect.Method target = symbols.method("FilterPresenter.captureRequest");
            Log.i(TAG, "hooking " + target.getDeclaringClass().getName() + "." + target.getName());
            XposedBridge.hookMethod(target, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object presenter = param.thisObject;
                    Object l = field(presenter, "L");
                    Object m = field(presenter, "M");
                    if (!loggedNulls) {
                        loggedNulls = true;
                        Log.i(TAG, "presenter palette handlers: L(contrast)=" + (l == null ? "null" : "ok")
                            + " M(saturation)=" + (m == null ? "null" : "ok"));
                    }
                    if (l == null || m == null) return;
                    int[] values = read();
                    if (values == null) return;
                    if (values[0] == lastCon && values[1] == lastSat) return;
                    lastCon = values[0];
                    lastSat = values[1];
                    Log.i(TAG, "m3(contrast=" + values[0] + ", saturation=" + values[1] + ")");
                    try {
                        XposedHelpers.callMethod(presenter, "m3", values[0], values[1]);
                        Log.i(TAG, "m3 returned");
                    } catch (Throwable t) {
                        Log.i(TAG, "m3 failed: " + t);
                    }
                }
            });
        });
    }

    private static Object field(Object target, String name) {
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable t) {
            return null;
        }
    }

    /** {@code sat=60,con=30} or {@code 60,30}; null when the file cannot be parsed. */
    private static int[] read() {
        String text;
        try (FileInputStream in = new FileInputStream(FILE)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            text = new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (Throwable t) {
            Log.i(TAG, "read failed: " + t);
            return null;
        }
        Integer sat = null;
        Integer con = null;
        for (String part : text.split("[,\\s]+")) {
            String[] pair = part.split("=");
            if (pair.length == 2) {
                String key = pair[0].trim().toLowerCase();
                Integer value = number(pair[1]);
                if (value == null) continue;
                if (key.startsWith("sat")) sat = value;
                else if (key.startsWith("con")) con = value;
            } else if (pair.length == 1 && sat == null) {
                sat = number(part);
            } else if (pair.length == 1) {
                con = number(part);
            }
        }
        if (sat == null && con == null) return null;
        return new int[] {con == null ? 0 : con, sat == null ? 0 : sat};
    }

    private static Integer number(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (Throwable t) {
            return null;
        }
    }
}
