package local.jiege.hook.palette;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import local.jiege.hook.common.Log;

/**
 * 预览独立调色盘基础表（第 193 轮）。
 *
 * 调色盘的预览与成片共用 /odm/etc/camera/basictone/lmt：调色盘路径会读 64³ 的
 * LMTPhotoLut0..3 当“基础影调”，0/0 也套上去，所以取景器和“关闭调色盘”不一样。
 * 成片（X10 BasicTone）必须用 Muse 原表，不能动；预览则可以换成恒等表。
 *
 * 做法：只改 App 侧 CombineLutHelper.init 的调色盘调用（六参、最后一参是 palette 目录），
 * 把第一个参数 lmt 目录换成我们自己的目录（LMTPhotoLut0..3 = identity64）。成片链路不经过
 * 这个 Java 接口，仍读 /odm 原表。
 *
 * 目录由模块 palette.sh 开机 stage（见 bin/palette.sh），这里只负责改写参数；
 * marker files/jiege/palette_preview_tables_off 可整条关掉。
 */
public final class PalettePreviewTables {
    private static final String TAG = "PaletteTables";
    private static final String DIR = "/data/user/0/com.oplus.camera/files/jiege/palette_preview/lmt";
    // 第 196 轮：默认关。私有表对预览的影响只有饱和度一点变化（成片不受影响），
    // 且暖色经实测不是它造成的；先摘掉，避免 80 MB 副本和额外变量。
    private static final File ON =
        new File("/data/user/0/com.oplus.camera/files/jiege/palette_preview_tables_on");
    private static final File READY = new File(DIR, "LMTPhotoLut0");

    private PalettePreviewTables() {}

    public static void installCamera(final ClassLoader classLoader) {
        Log.guard(TAG, "preview tables", () -> {
            Class<?> helper = XposedHelpers.findClass("com.oplus.ocs.camera.CombineLutHelper", classLoader);
            XposedBridge.hookAllMethods(helper, "init", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    boolean marker = !ON.isFile();
                    boolean ready = READY.isFile();
                    boolean paletteCall = param.args.length == 6 && param.args[5] instanceof String;
                    if (!paletteCall) {
                        Log.i(TAG, "init(" + param.args.length + ") not palette, untouched");
                        return;
                    }
                    if (marker || !ready) {
                        Log.i(TAG, "SKIPPED marker=" + marker + " ready=" + ready
                            + " -> lmt stays " + param.args[0]);
                        return;
                    }
                    param.args[0] = DIR;
                    Log.i(TAG, "REDIRECT lmt -> " + DIR + " (setting=" + param.args[2] + ") ready=" + ready);
                }
            });
            Log.i(TAG, "installed (dir=" + DIR + ")");
        });
    }
}
