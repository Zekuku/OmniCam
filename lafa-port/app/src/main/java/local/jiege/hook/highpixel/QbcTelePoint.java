package local.jiege.hook.highpixel;

import java.io.File;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import local.jiege.hook.common.Log;

/**
 * 第 294 轮实验三：把长焦的「点档倍率」从 6.0 改成 5.4（长焦相对倍率 2.0，约 130mm）。
 *
 * <p>前两轮结论：只往轮盘里插一个 5.4 点档，预览会跟、拍照不跟——相机拍照时读的是自己那张
 * 「点档 → 倍率」表（{@code com.oplus.more.tele.zoom.point.value}，在 {@code m9.a$c.<clinit>} 里经
 * {@code CameraConfig.j(String, boolean)} 读入），表里写死 6.0，所以成片 EXIF 永远是 389mm / DZ 5.99。
 *
 * <p>所以这里直接改读数：marker {@code hp_qbc_tele54} 在时，这个键返回 5.4（只影响 HP 模式下的长焦档；
 * 不开 marker 一个字节都不动）。代价是轮盘上原来是 6× 的那颗变成 5.4×。
 */
public final class QbcTelePoint {
    private static final String TAG = "QbcTelePoint";
    private static final String CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String KEY = "com.oplus.more.tele.zoom.point.value";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/hp_qbc_tele54");
    private static final float RATIO = 5.4f;

    private static boolean logged;

    private QbcTelePoint() {}

    public static void install(ClassLoader classLoader) {
        Log.guard(TAG, "tele point 5.4", () -> {
            Class<?> config = XposedHelpers.findClass(CONFIG, classLoader);
            XposedBridge.hookAllMethods(config, "j", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!MARKER.exists()) return;
                    if (param.args.length < 1 || !(param.args[0] instanceof String)) return;
                    if (!KEY.equals(param.args[0])) return;
                    Object out = param.getResult();
                    if (!(out instanceof Float)) return;
                    if ((Float) out == RATIO) return;
                    param.setResult(RATIO);
                    if (!logged) {
                        logged = true;
                        Log.i(TAG, "tele point " + out + " -> " + RATIO + " (qbc experiment)");
                    }
                }
            });
            Log.i(TAG, "installed");
        });
    }
}
