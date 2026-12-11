package local.jiege.hook.livephoto;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.io.File;

import local.jiege.hook.common.Log;

/**
 * Probe: does this camera accept a high-resolution preview stream?
 *
 * <p>The Find X9 Ultra's 哈苏超清 mode gets its 4K live clip from a second preview stream: its
 * use case is {@code [preview, preview_high_res]} (Muse ships that config in
 * {@code module/payload/camera_unit_config}). lafa's stock config lists the same two
 * {@code *_hires_case} entries and the app already knows the surface type - it builds a
 * {@code PreviewConfig(3840x2160, type 12)} whenever {@code BaseMode.sf("type_preview_high_res")}
 * says yes - so the question is only whether the HAL will deliver that stream here.
 *
 * <p>Marker {@code hi_res_preview}: answers yes to that surface type. Pair it with a use case that
 * lists a {@code preview_high_res} entry (the config side is edited on the device, see HANDOFF
 * 第三十四轮), otherwise the app asks for a surface the use case does not have.
 */
public final class HighResPreviewProbe {
    private static final String TAG = "HiResPreview";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String TYPE = "type_preview_high_res";

    private static File marker;
    private static long checkedAt;
    private static boolean on;
    private static boolean asked;

    private HighResPreviewProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        marker = new File(ROOT, "hi_res_preview");
        refresh();
        Log.guard(TAG, "high res preview probe", () -> {
            Class<?> mode = XposedHelpers.findClass("com.oplus.camera.module.BaseMode", classLoader);
            XposedBridge.hookAllMethods(mode, "sf", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!refresh()) return;
                    if (!TYPE.equals(param.args[0])) return;
                    param.setResult(Boolean.TRUE);
                    if (!asked) {
                        asked = true;
                        Log.i(TAG, "asking for a " + TYPE + " surface");
                    }
                }
            });
        });
        Log.i(TAG, "installed, want=" + on);
    }

    private static synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < 500) return on;
        checkedAt = now;
        on = marker != null && marker.exists();
        return on;
    }
}
