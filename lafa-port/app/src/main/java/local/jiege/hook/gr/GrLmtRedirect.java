package local.jiege.hook.gr;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * 理光 GR 专属 LMT 目录：预览端读取重定向（第 82 轮 · C 步）。
 *
 * 原厂理光的预览和成片都读共享的 /odm/etc/camera/basictone/lmt，而这套表同时被大师取景器
 * 借用，两边需求相反，只能靠 service.sh 来回换表（第 81 轮）。这一步把**理光预览**的读取
 * 路径改到我们自己的副本 files/ricoh_gr/lmt（bin/gr_lmt.sh 开机 stage，内容是原厂逐字节拷贝），
 * 于是理光预览不再看 /odm 的当前状态：大师表挂着也不会把理光带灰。
 *
 * 只动 GR 这一个分支：Lut3d.load 第 3 个参数就是模式名，命中 "gr" 时用 ThreadLocal 标记，
 * 紧接着 CombineLutHelper.init 的 args[0]（LMT 目录）换成私有目录；进出 GR 时把 Lut3d.index
 * 置 -1 让缓存失效，否则会沿用别的模式加载过的那份。
 *
 * 目录不存在或必要的表不齐时直接不装，理光继续走原厂路径 —— 宁可退回旧行为也不黑屏。
 * 成片链路不经过这里（native BasicTone 读 /odm），另做 native 路径重定向。
 */
public final class GrLmtRedirect {
    private static final String TAG = "GrLmt";
    private static final String GR_LMT_DIR = "/data/user/0/com.oplus.camera/files/ricoh_gr/lmt";

    private GrLmtRedirect() {}

    public static void installCamera(final ClassLoader classLoader) {
        if (!hasPreviewTables(new File(GR_LMT_DIR))) {
            Log.i(TAG, "GR preview tables incomplete, using stock path");
            return;
        }
        final Symbols symbols = Symbols.get();
        final ThreadLocal<Boolean> grLoading = new ThreadLocal<>();
        Log.guard(TAG, "GR preview LMT redirect", () -> {
            XposedBridge.hookMethod(symbols.method("Lut3d.load"), new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    boolean gr = "gr".equals(param.args[2]);
                    // Entering or leaving GR invalidates the cached LUT (index = -1).
                    if (gr != "gr".equals(symbols.get("Lut3d.mode", param.thisObject))) {
                        symbols.set("Lut3d.index", param.thisObject, -1);
                    }
                    grLoading.set(gr);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    grLoading.remove();
                }
            });
            XposedBridge.hookAllMethods(
                    XposedHelpers.findClass("com.oplus.ocs.camera.CombineLutHelper", classLoader), "init",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!Boolean.TRUE.equals(grLoading.get())) return;
                            param.args[0] = GR_LMT_DIR;
                            Log.i(TAG, "GR preview LMT -> " + GR_LMT_DIR);
                        }
                    });
            Log.i(TAG, "GR preview LMT redirect installed: " + GR_LMT_DIR);
        });
    }

    private static boolean hasPreviewTables(File directory) {
        for (int index = 0; index < 6; index++) {
            if (!isReadableTable(new File(directory, "LMTLut" + index))) return false;
        }
        return isReadableTable(new File(directory, "Photo/Sensor0/LMTLut0"));
    }

    private static boolean isReadableTable(File table) {
        return table.isFile() && table.canRead() && table.length() > 0;
    }
}
