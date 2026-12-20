package local.jiege.hook.livephoto;

import android.media.MediaFormat;
import android.util.Size;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import java.io.File;
import local.jiege.hook.common.Log;

/**
 * Probe: make the normal photo mode ask for a 4096x3072 preview, at the decision point.
 *
 * <p>Every photo mode gets its preview size from {@code BaseMode.ca} (was {@code ba}) →
 * {@code um.y2.ca} (was {@code sm.l3.ba}), which first asks {@code O2()} (was {@code Q2}). For the
 * normal photo mode that is {@code um.y2.O2}; it maps the still size to the live clip size
 * (1728x1296 here) and returns null when live photo is off, letting {@code BaseMode.ca} pick from
 * {@code com.oplus.control.preview.sizes}.
 *
 * <p>The stock config key {@code com.oplus.camera.livephoto.pre.full.size.configure} would override
 * that result, but only when the photo ratio is literally "full" (verified on device: the key was
 * answered 4096x3072, the session still built a 1920x1440 ImageReader). So this probe answers
 * {@code O2()} itself, which is the same place the high-pixel mode returns its 4096x3072.
 *
 * <p>Difference from the 第三十一轮 experiment: that one resized the ImageReader after the decision
 * ({@code vm.c.f/g}); this one changes what the camera decides, before any stream exists. Whether
 * the HAL then gives real 12MP frames or an upscale is exactly what the probe measures (compare the
 * clip's edge energy with the still). 4096x3072 is in the HAL's picture/video size list and in
 * {@code availableStreamConfigurations}, so the size itself is supported.
 *
 * <p>Marker {@code live_preview_4k} holds "WxH" (default 4096x3072). Remove it and restart the
 * camera to go back to stock. Experiment only.
 */
public final class NormalLivePreviewProbe {
    private static final String TAG = "NormalLivePreview";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    /** Photo-mode base class that owns the preview-size decision. */
    private static final String PHOTO_MODE = "um.y2";
    private static final String O2 = "O2";
    /** Live-photo presenter: J1 builds the clip's MediaFormat from the preview size. */
    private static final String LIVE_PRESENTER = "sh.r1";
    private static final String J1 = "J1";
    /** Live-photo pipeline (qh.y, renamed by R8 in 424): Y7 (onPrepare) stores the crop preview size
     *  in Y0, which A8 turns into image_crop_preview_*; the GL viewport follows it. Y7/A8/Y0 kept names. */
    private static final String LIVE_PIPELINE = "qh.y";
    private static final String ON_PREPARE = "Y7";
    private static final String CROP_FIELD = "Y0";

    private static File marker;
    private static long checkedAt;
    private static boolean on;
    private static Size target;
    private static boolean answered;

    private NormalLivePreviewProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        marker = new File(ROOT, "live_preview_4k");
        refresh();
        Log.guard(TAG, "preview size override", () -> {
            Class<?> photoMode = XposedHelpers.findClass(PHOTO_MODE, classLoader);
            XposedBridge.hookAllMethods(photoMode, O2, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!refresh() || !on) return;
                    param.setResult(target);
                    if (!answered) {
                        answered = true;
                        Log.i(TAG, "O2 answered " + target.getWidth() + "x" + target.getHeight()
                            + " in " + param.thisObject.getClass().getName());
                    }
                }
            });
            Class<?> presenter = XposedHelpers.findClass(LIVE_PRESENTER, classLoader);
            XposedBridge.hookAllMethods(presenter, J1, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!refresh() || !on) return;
                    try {
                        rewriteFormats((MediaFormat[]) param.getResult(), target);
                    } catch (Throwable error) {
                        Log.e(TAG, "rewrite clip format", error);
                    }
                }
            });
            Class<?> pipeline = XposedHelpers.findClass(LIVE_PIPELINE, classLoader);
            XposedBridge.hookAllMethods(pipeline, ON_PREPARE, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!refresh() || !on) return;
                    try {
                        XposedHelpers.setObjectField(param.thisObject, CROP_FIELD, target);
                    } catch (Throwable error) {
                        Log.e(TAG, "crop preview size", error);
                    }
                }
            });
            Log.i(TAG, "installed, want=" + (on ? target : "off"));
        });
    }

    /**
     * The live encoder input is configured from these formats and {@code sh.j3.s} copies the
     * preview ImageData into it 1:1; a format smaller than the preview makes that copy run past
     * the buffer (SIGSEGV in HardwareBufferUtils.nativeCopy). Main video is the first video
     * format; the others (sub video) are left alone.
     */
    private static void rewriteFormats(MediaFormat[] formats, Size size) {
        if (formats == null) return;
        for (MediaFormat format : formats) {
            if (format == null || !format.containsKey(MediaFormat.KEY_WIDTH)) continue;
            int width = format.getInteger(MediaFormat.KEY_WIDTH);
            int height = format.getInteger(MediaFormat.KEY_HEIGHT);
            if (width <= 0 || height <= 0) continue;
            if (width == size.getWidth() && height == size.getHeight()) return;
            if (format.containsKey(MediaFormat.KEY_BIT_RATE)) {
                int bitrate = format.getInteger(MediaFormat.KEY_BIT_RATE);
                double scale = (double) size.getWidth() * size.getHeight() / ((double) width * height);
                format.setInteger(MediaFormat.KEY_BIT_RATE, (int) Math.min(Integer.MAX_VALUE,
                    Math.round(bitrate * scale)));
            }
            format.setInteger(MediaFormat.KEY_WIDTH, size.getWidth());
            format.setInteger(MediaFormat.KEY_HEIGHT, size.getHeight());
            Log.i(TAG, "clip format " + width + "x" + height + " -> " + size.getWidth() + "x"
                + size.getHeight());
            return;
        }
    }

    private static synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < 500) return on;
        checkedAt = now;
        boolean wasOn = on;
        on = marker != null && marker.exists();
        if (on) {
            Size size = new Size(4096, 3072);
            try {
                String text = new String(java.nio.file.Files.readAllBytes(marker.toPath())).trim();
                if (!text.isEmpty()) {
                    String[] p = text.toLowerCase().split("x");
                    size = new Size(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()));
                }
            } catch (Throwable ignored) {
                // default above
            }
            target = size;
        } else {
            target = null;
        }
        if (wasOn != on) answered = false;
        return on;
    }
}
