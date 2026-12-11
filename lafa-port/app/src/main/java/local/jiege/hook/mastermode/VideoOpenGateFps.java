package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * 让「片门全开」的帧率菜单不再提供 60/120。
 *
 * <p>实测结论（{@code artifacts/opengate/README.md}）：片门全开（4096×3072）下 App 已经把
 * {@code CONTROL_AE_TARGET_FPS_RANGE} 送到 {@code [60,60]}，但底层对这条流只回 30fps
 * （4K 3840×2160 同请求能到 60.27fps）。也就是说菜单里的 60 是个做不到的选项，选它只会得到
 * 一段 30fps 的文件。
 *
 * <p>菜单里每个帧率项的可选性由
 * {@code sq.k.L0(String sizeType, String fpsType)} 算出来（见 {@code sq.k.P0}：把返回值写进
 * 菜单项的启用位）。这里只在这一个判定上加一条：片门全开 + 60/120 答 false，
 * 其余尺寸、其余帧率一律原样放行。不改尺寸、不改帧率设置、不碰传感器。
 *
 * <p>开关：marker {@code files/jiege/video_open_gate_fps}，删掉后重启相机即恢复原厂菜单。
 */
public final class VideoOpenGateFps {
    private static final String TAG = "OpenGateFps";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/video_open_gate_fps");
    private static final String OPEN_GATE = "video_size_open_gate";
    private static final Set<String> BLOCKED = new HashSet<>();
    private static final Set<String> SAID = new HashSet<>();

    static {
        BLOCKED.add("60");
        BLOCKED.add("120");
    }

    private VideoOpenGateFps() {}

    public static void installCamera(ClassLoader loader) {
        if (!MARKER.exists()) return;

        Log.guard(TAG, "L0", () -> XposedHelpers.findAndHookMethod(
            "sq.k", loader, "L0", String.class, String.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object size = param.args[0];
                    Object fps = param.args[1];
                    if (!OPEN_GATE.equals(size)) return;
                    if (!BLOCKED.contains(String.valueOf(fps))) return;
                    param.setResult(Boolean.FALSE);
                    once("hidden " + fps + "fps for " + size);
                }
            }));

        Log.i(TAG, "installed, hidden fps on " + OPEN_GATE + ": " + BLOCKED);
    }

    private static synchronized void once(String message) {
        if (!SAID.add(message)) return;
        Log.i(TAG, message);
    }
}
