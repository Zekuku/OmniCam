package local.jiege.hook.livephoto;

import android.media.MediaFormat;
import android.util.Size;

import java.io.File;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;

import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * Watermark vs live clip: keep the clip on the un-watermarked canvas.
 *
 * <p>With the photo watermark on, the camera builds the live clip formats from the watermarked
 * cover canvas (a white band added at the bottom), and the main clip changes with it:
 *
 * <pre>
 *   normal photo : 1728x1296 (no watermark) -> 1944x1296 (3:2, band folded into the aspect)
 *   high pixel   : 4096x3072 (no watermark) -> 4608x3072 (wider than the 4096x3072 preview)
 * </pre>
 *
 * The wider normal clip no longer has the same field of view as the still (the viewfinder
 * extension is computed against the un-watermarked crop), and the high pixel clip asks the clip
 * copy thread for 512 more columns than the preview stream has.
 *
 * <p>Fix: with the viewfinder extension on ({@code livephoto_eis_off}), watermarked sessions keep
 * the stock watermark canvas (normal photo 2160x1440 after {@link LivePhotoFov} widens the session
 * crop preview to the whole preview; high pixel 4608x3072). The canvas matches the cover's aspect
 * and carries the band, so the gallery plays it without cropping the band away. The high-pixel
 * source buffer and copy are handled separately by {@link LiveChromaCopy}.
 *
 * <p>Un-watermarked sessions keep the scene-only canvas (normal 1728x1296, high pixel 4096x3072).
 *
 * <p>Marker {@code live_clip_size_off} turns this off for A/B (the stock watermarked sizes return).
 */
public final class LiveClipSize {
    private static final String TAG = "LiveClipSize";
    private static final String PRESENTER = "sh.r1";
    private static final String BUILD_FORMATS = "J1";
    private static final Size NORMAL = new Size(1728, 1296);
    private static final Size HIGH_PIXEL = new Size(4096, 3072);
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/live_clip_size_off");
    private static String logged;

    private LiveClipSize() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "clip canvas", () -> {
            Class<?> presenter = XposedHelpers.findClass(PRESENTER, classLoader);
            // 7.006.424's builder carries one more boolean argument than the previous build;
            // hook the exact 4-argument signature so the formats are still built by that method.
            XposedHelpers.findAndHookMethod(presenter, BUILD_FORMATS, Size.class, Size[].class, int.class,
                boolean.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (OFF.isFile()) return;
                    if (!Settings.get(ModuleSettings.LIVEPHOTO_EIS_OFF)) return;
                    Object result = param.getResult();
                    if (!(result instanceof MediaFormat[])) return;
                    String mode;
                    Size target;
                    try {
                        // J1 already reads the mode and the watermark decision from this presenter.
                        // The persisted settings can belong to a different or previous session.
                        mode = (String) XposedHelpers.callMethod(param.thisObject, "getCurrentModeName");
                        target = targetFor(mode);
                        if (target == null) return;
                        // Watermark flag moved to n1 in 7.006.424 (the field carrying the old
                        // name is a float[] there), so read it by the new name.
                        boolean watermarked = XposedHelpers.getBooleanField(param.thisObject, "n1");
                        if (watermarked) {
                            // Both modes keep the stock watermark canvas: the gallery plays it as
                            // the full cover (band included), so shrinking it to the scene-only
                            // canvas makes the band area black. LivePhotoFov widens the session
                            // crop preview instead, which keeps this canvas at the still's field
                            // of view.
                            return;
                        }
                    } catch (RuntimeException | LinkageError error) {
                        Log.e(TAG, "clip session unavailable", error);
                        return;
                    }
                    if (target == null || target.getWidth() <= 0 || target.getHeight() <= 0) return;
                    StringBuilder changed = new StringBuilder();
                    for (MediaFormat format : (MediaFormat[]) result) {
                        if (format == null) continue;
                        String mime = format.getString(MediaFormat.KEY_MIME);
                        if (mime == null || !mime.startsWith("video/")) continue;
                        int width = integer(format, MediaFormat.KEY_WIDTH);
                        int height = integer(format, MediaFormat.KEY_HEIGHT);
                        if (width <= 0 || height <= 0) continue;
                        if (width == target.getWidth() && height == target.getHeight()) continue;
                        format.setInteger(MediaFormat.KEY_WIDTH, target.getWidth());
                        format.setInteger(MediaFormat.KEY_HEIGHT, target.getHeight());
                        if (changed.length() > 0) changed.append(", ");
                        changed.append(width).append('x').append(height);
                    }
                    if (changed.length() == 0) return;
                    String now = changed + " -> " + target.getWidth() + "x" + target.getHeight()
                        + " (" + mode + ")";
                    if (!now.equals(logged)) {
                        logged = now;
                        Log.i(TAG, "clip " + now);
                    }
                }
            });
            Log.i(TAG, "installed");
        });
    }

    private static Size targetFor(String name) {
        if ("highPixel".equals(name)) return HIGH_PIXEL;
        if ("common".equals(name)) return NORMAL;
        return null;
    }

    private static int integer(MediaFormat format, String key) {
        try {
            return format.getInteger(key);
        } catch (Throwable error) {
            return 0;
        }
    }
}
