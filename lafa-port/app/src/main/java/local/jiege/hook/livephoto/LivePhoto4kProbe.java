package local.jiege.hook.livephoto;

import android.graphics.ImageFormat;
import android.media.ImageReader;
import android.util.Size;
import android.view.Surface;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.io.File;
import local.jiege.hook.common.Log;

/**
 * Probe: can the photo session carry a real 4K/8K video output stream?
 *
 * <p>The live clip is composited from the preview texture (1920x1440), which is why its detail stops
 * there. The only way to a real 4K clip is to have the session output a video stream of that size
 * and feed it to the live encoder. Whether the camera HAL accepts such a combination on a photo
 * session is unknown, and that is what this probe answers - nothing is consumed and nothing is
 * recorded.
 *
 * <p>{@code bn.h} (PreviewProcessor.createCaptureSession) builds a {@code CameraDeviceConfig} with
 * a preview list and a picture list, then calls {@code build()}. A video output is added the same
 * way the video mode does it:
 *
 * <pre>
 *   new VideoConfig(String cameraType, Size size, Surface surface)
 *   builder.setVideoConfig(config)
 * </pre>
 *
 * so this hooks {@code setPictureConfig} (the last call before build) and adds one, with a
 * throw-away {@link ImageReader} as the surface. If the HAL refuses the combination the session
 * fails ("Unsupported set of inputs/outputs", black preview) - drop the marker and restart.
 *
 * <p>Marker {@code live_4k_probe} holds "WxH" (default 3840x2160). Camera type is the one the photo
 * session logs ("rear_sat"). Experiment only: every mode that builds a device config gets the extra
 * stream while the marker is on, so switch it off as soon as the answer is known.
 */
public final class LivePhoto4kProbe {
    private static final String TAG = "LivePhoto4k";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String BUILDER = "com.oplus.ocs.camera.CameraDeviceConfig$Builder";
    private static final String VIDEO_CONFIG = "com.oplus.ocs.camera.CameraDeviceConfig$VideoConfig";
    private static final String CAMERA_TYPE = "rear_sat";

    private static File marker;
    private static long checkedAt;
    private static boolean on;
    private static Size target;
    private static ImageReader reader;
    private static boolean added;

    private LivePhoto4kProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        marker = new File(ROOT, "live_4k_probe");
        refresh();
        Log.guard(TAG, "4k stream probe", () -> {
            Class<?> builder = XposedHelpers.findClass(BUILDER, classLoader);
            XposedBridge.hookAllMethods(builder, "setPictureConfig", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!refresh() || !on) return;
                    try {
                        addVideoStream(classLoader, param.thisObject);
                    } catch (Throwable error) {
                        Log.e(TAG, "add video stream", error);
                    }
                }
            });
        });
        Log.i(TAG, "installed, want=" + on);
    }

    private static void addVideoStream(ClassLoader classLoader, Object builder) {
        Size size = target;
        if (reader == null) {
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(),
                ImageFormat.PRIVATE, 4);
        }
        Surface surface = reader.getSurface();
        Class<?> config = XposedHelpers.findClass(VIDEO_CONFIG, classLoader);
        Object video = XposedHelpers.newInstance(config, CAMERA_TYPE, size, surface);
        XposedHelpers.callMethod(builder, "setVideoConfig", video);
        if (!added) {
            added = true;
            Log.i(TAG, "added video stream " + size.getWidth() + "x" + size.getHeight()
                + " cameraType " + CAMERA_TYPE);
        }
    }

    private static synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < 500) return on;
        checkedAt = now;
        on = marker != null && marker.exists();
        if (on) {
            Size size = new Size(3840, 2160);
            try {
                String text = new String(java.nio.file.Files.readAllBytes(marker.toPath())).trim();
                if (!text.isEmpty()) {
                    String[] p = text.toLowerCase().split("x");
                    size = new Size(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()));
                }
            } catch (Throwable ignored) {
                // default above
            }
            if (target == null || !target.equals(size)) {
                target = size;
                if (reader != null) {
                    reader.close();
                    reader = null;
                }
                added = false;
            }
        } else if (target != null) {
            target = null;
            added = false;
        }
        return on;
    }
}
