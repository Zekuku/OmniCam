package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * Expose the stock professional-video Open Gate option (开关「开启OpenGate」，拍摄 Tab → 视频).
 *
 * <p>Turns on two stock gates:
 * <ol>
 *   <li>{@code v9.h.p()} — the feature gate (7.006.424; was {@code r9.i.p()});</li>
 *   <li>the size list the menu reads for {@code pref_video_size_key} — the entry is appended there.</li>
 * </ol>
 *
 * <p>424 NOTE: the old list came from {@code Util.V(int, String)}, which 7.006.424 inlined into
 * {@code Util.j1(int, String)}. The list itself is now produced by
 * {@code com.oplus.camera.common.config.CameraSettingsConfig.getSupportedList(String, boolean)}
 * (both {@code Util.j1} and the video-size menu builder {@code uq.k.R0} call it), so the append
 * happens there. The returned list is copied before adding the entry, as before.
 *
 * <p>Does not alter sizes, frame rates, lens routing or stabilisation; the recorded stream is still
 * whatever the camera natively produces for that size.
 *
 * <p>Read per call through {@link Settings} (cached ~1 s), so toggling the switch takes effect the
 * next time the menu is built — no camera restart needed for the menu itself.
 */
public final class VideoOpenGate {
    private static final String TAG = "VideoOpenGate";
    private static final String SIZE_KEY = "pref_video_size_key";
    private static final String OPEN_GATE = "video_size_open_gate";

    private VideoOpenGate() {}

    public static void installCamera(ClassLoader loader) {
        Log.guard(TAG, "stock option gate", () -> {
            // v9.h.p(): answer true so the size is offered. Only when the switch is on.
            XposedHelpers.findAndHookMethod("v9.h", loader, "p", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!on()) return;                 // off -> stock behaviour
                    param.setResult(true);
                }
            });
            // The size menu intersects the option with CameraSettingsConfig.getSupportedList(key, ...).
            // Copy the list; never mutate a cached stock list shared with other consumers.
            XposedHelpers.findAndHookMethod(
                "com.oplus.camera.common.config.CameraSettingsConfig", loader,
                "getSupportedList", String.class, boolean.class, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!SIZE_KEY.equals(param.args[0])) return;
                        if (!on()) return;             // off -> leave the stock list untouched
                        if (!(param.getResult() instanceof java.util.List)) return;
                        java.util.ArrayList<Object> values = new java.util.ArrayList<>(
                            (java.util.List<?>) param.getResult());
                        if (!values.contains(OPEN_GATE)) {
                            values.add(OPEN_GATE);
                            param.setResult(values);
                        }
                    }
                });
            Log.i(TAG, "installed (switch: " + ModuleSettings.VIDEO_OPEN_GATE + ")");
        });
    }

    /** The settings switch; a marker file still forces it on for debugging. */
    private static boolean on() {
        try {
            if (Settings.get(ModuleSettings.VIDEO_OPEN_GATE)) return true;
        } catch (Throwable ignored) {
            // settings not readable -> fall through to the marker
        }
        return new java.io.File(
            "/data/user/0/com.oplus.camera/files/jiege/video_open_gate").exists();
    }
}
