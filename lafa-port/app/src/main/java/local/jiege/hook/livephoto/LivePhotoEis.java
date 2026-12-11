package local.jiege.hook.livephoto;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * 实况照片：关掉相机应用侧的视频防抖（EIS）。
 *
 * <p>{@code oh.y1.onResume} rebuilds the live photo operation bitmask {@code nh.a.a} for the next
 * session. Bit {@code 0x4000} ({@code FLAG_ENABLE_EIS}) is set only when
 * {@code CameraConfig.d("com.oplus.camera.livephoto.enable.eis", false, false)} is true and the
 * {@code persist.camera.livephoto.disable.eis} property is not. With the bit set the presenter logs
 * {@code FLAG_ENABLE_EIS} and starts {@code OCAM_LivePhoto.EISWrapper}, whose moving crop is what
 * makes the video track narrower than the still and hides the frame edges (the 流光 light band
 * "waves" in playback). Clearing the bit drops the moving EIS window: no {@code photoEisMatrix} /
 * {@code photoEisCropFactor} is written into the clip's {@code lpex}, the framing stays put, and the
 * clip is visibly shakier. (The live clip keeps its base video-mode framing, ~1.11 narrower than
 * the still, with or without EIS; see HANDOFF §8.9 第二十五轮.)
 *
 * <p>Hooked on the {@code d(String, boolean, boolean)Z} overload only: {@code CameraConfig} has
 * other {@code d} overloads, and {@code getConfigBooleanValue(String)} is a separate copy of the
 * same reader used by the preview GL path, which must stay stock. Since the bitmask is rebuilt when
 * the live photo presenter resumes, a changed setting applies after the camera is reopened
 * (SettingsStore already stops it when a switch changes).
 */
public final class LivePhotoEis {
    private static final String TAG = "LivePhotoEis";
    private static final String CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String ENABLE_KEY = "com.oplus.camera.livephoto.enable.eis";
    /** {@code CameraConfig.d}: the keyed reader that oh.y1.onResume uses for the EIS flag. */
    private static final String READER = "d";
    private static boolean suppressedLogged;

    private LivePhotoEis() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "live photo EIS flag", () -> {
            Class<?> config = XposedHelpers.findClass(CONFIG, classLoader);
            XposedHelpers.findAndHookMethod(config, READER, String.class, boolean.class, boolean.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!ENABLE_KEY.equals(param.args[0])) return;
                        if (!Settings.get(ModuleSettings.LIVEPHOTO_EIS_OFF)) return;
                        param.setResult(Boolean.FALSE);
                        if (!suppressedLogged) {
                            suppressedLogged = true;
                            Log.i(TAG, "FLAG_ENABLE_EIS suppressed");
                        }
                    }
                });
            Log.i(TAG, "installed");
        });
    }
}
