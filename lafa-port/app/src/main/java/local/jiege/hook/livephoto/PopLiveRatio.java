package local.jiege.hook.livephoto;

import android.content.Context;
import android.media.MediaFormat;
import android.util.Size;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import local.jiege.hook.common.Log;

/**
 * POP live clips follow the selected picture ratio (1:1, 16:9), like the still.
 *
 * <p>The clip canvas is the session crop-preview size, not the preview-stream size:
 * <pre>
 *   sh.w1.j = sh.r1.S0 (preview 1920x1440)
 *   sh.w1.x = sh.k2.m(ctx, j, orientation, e7, flag)   -> qh.y.Y0 / clip canvas
 *   sh.r1.J1 uses the same sh.k2.m result for the encoder MediaFormat
 *   qh.y.X0 = j (preview input), qh.y.Y0 = x (clip canvas), W0 = !(j.equals(x))
 * </pre>
 * The normal camera already runs this shape (input 1920x1440, clip 1728x1296), so the vendor
 * pipeline supports a clip canvas smaller than the preview.  POP only differs in that no retro
 * output-size table exists on lafa, so {@code sh.k2.m} returns the preview size for every ratio.
 *
 * <p>Fix:
 * <ol>
 *   <li>after {@code sh.k2.m}, in retroCamera only, answer the clip canvas for the current ratio:
 *       1:1 -&gt; 1440x1440, 16:9 -&gt; 1920x1080 (from the 1920x1440 preview), 4:3 -&gt; unchanged.</li>
 *   <li>before each {@code qh.y.A8}, keep {@code image_scale_x/y} at 1.0 so the draw keeps the
 *       centred target region of the 4:3 preview (a crop) instead of stretching the whole frame.</li>
 *   <li>before {@code qh.y.q8}, restore COLOR_FormatSurface for those two canvases: qh.y decides
 *       from the MediaFormat color-format whether to create the encoder input surface, and the
 *       VideoEffectPipeline needs that surface whenever output != input (it logs
 *       "processFrame, error has no surface" and produces zero frames otherwise).</li>
 * </ol>
 * S0/j and X0 stay the preview size; only the clip canvas (x) and the encoder color-format change.
 * 4:3 keeps the PopTrace flexible-buffer path byte-for-byte.
 *
 * <p>Everything is resolved before the first hook is registered: a half-installed crop without
 * the matching Surface would make 1:1/16:9 zero-frame again.
 */
public final class PopLiveRatio {
    private static final String TAG = "PopLiveRatio";
    private static final String IMAGE_DATA =
        "com.oplus.camera.feature.livephoto.data.ImageData";
    private static final String SCALE_X = "image_scale_x";
    private static final String SCALE_Y = "image_scale_y";
    private static final int PREVIEW_WIDTH = 1920;
    private static final int PREVIEW_HEIGHT = 1440;
    private static final int SQUARE_SIDE = 1440;
    private static final int WIDE_WIDTH = 1920;
    private static final int WIDE_HEIGHT = 1080;
    /** MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface. */
    private static final int COLOR_SURFACE = 0x7F000789;

    private static Class<?> modeUtils;
    private static Method modeCheck;
    private static Method metaPutObject;
    private static volatile String logged;
    private static volatile String loggedError;

    private PopLiveRatio() {}

    public static void installCamera(ClassLoader loader) {
        Log.guard(TAG, "POP live ratio", () -> {
            modeUtils = XposedHelpers.findClass("pa.s0", loader);
            modeCheck = XposedHelpers.findMethodExact(modeUtils, "F");

            Class<?> image = XposedHelpers.findClass(IMAGE_DATA, loader);
            Class<?> meta = XposedHelpers.findField(image, "f").getType();
            metaPutObject = XposedHelpers.findMethodExact(meta, "j", Object.class, String.class);

            Class<?> utils = XposedHelpers.findClass("sh.k2", loader);
            Method crop = XposedHelpers.findMethodExact(utils, "m",
                Context.class, Size.class, int.class, Integer.class, boolean.class);

            Class<?> encoder = XposedHelpers.findClass("qh.y", loader);
            Class<?> config = XposedHelpers.findClass("qh.y$c", loader);
            Class<?> frame = XposedHelpers.findClass("mh.a", loader);
            Method prepare = XposedHelpers.findMethodExact(encoder, "q8",
                config, MediaFormat.class, int.class, int.class, boolean.class);
            Method feed = XposedHelpers.findMethodExact(encoder, "A8", frame);
            XposedHelpers.findField(encoder, "X0");
            XposedHelpers.findField(encoder, "Y0");

            XposedBridge.hookMethod(crop, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!isRetro()) return;
                        Object e7 = param.args.length > 3 ? param.args[3] : null;
                        Object preview = param.args.length > 1 ? param.args[1] : null;
                        if (!(e7 instanceof Integer) || !(preview instanceof Size)) return;
                        Size target = targetFor((Integer) e7, (Size) preview);
                        if (target == null) return;
                        param.setResult(target);
                        log("crop " + name((Integer) e7) + " " + preview + " -> " + target);
                    } catch (Throwable error) {
                        errorOnce("crop ratio failed", error);
                    }
                }
            });

            XposedBridge.hookMethod(prepare, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object value = param.args.length > 1 ? param.args[1] : null;
                        if (!(value instanceof MediaFormat)) return;
                        MediaFormat format = (MediaFormat) value;
                        if (!format.containsKey(MediaFormat.KEY_WIDTH)
                            || !format.containsKey(MediaFormat.KEY_HEIGHT)) return;
                        int width = format.getInteger(MediaFormat.KEY_WIDTH);
                        int height = format.getInteger(MediaFormat.KEY_HEIGHT);
                        if (!isCropCanvas(width, height)) return;
                        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_SURFACE);
                        log("surface " + width + "x" + height);
                    } catch (Throwable error) {
                        errorOnce("surface format failed", error);
                    }
                }
            });

            /* priority 49: after LivePhotoFov's default-50 A8 hook on this runtime. */
            XposedBridge.hookMethod(feed, new XC_MethodHook(49) {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (metaPutObject == null) return;
                        Object input = field(param.thisObject, "X0");
                        Object crop = field(param.thisObject, "Y0");
                        if (!(input instanceof Size) || !(crop instanceof Size)) return;
                        Size in = (Size) input;
                        Size canvas = (Size) crop;
                        if (in.getWidth() != PREVIEW_WIDTH || in.getHeight() != PREVIEW_HEIGHT) return;
                        if (!isCropCanvas(canvas.getWidth(), canvas.getHeight())) return;
                        Object image = field(param.args.length > 0 ? param.args[0] : null, "e");
                        Object meta = image == null ? null : field(image, "f");
                        if (meta == null) return;
                        metaPutObject.invoke(meta, Float.valueOf(1.0f), SCALE_X);
                        metaPutObject.invoke(meta, Float.valueOf(1.0f), SCALE_Y);
                    } catch (Throwable error) {
                        errorOnce("crop scale failed", error);
                    }
                }
            });
            Log.i(TAG, "installed (crop canvas)");
        });
    }

    private static boolean isCropCanvas(int width, int height) {
        return (width == SQUARE_SIDE && height == SQUARE_SIDE)
            || (width == WIDE_WIDTH && height == WIDE_HEIGHT);
    }

    /** pa.s0.F() is the camera's own "current mode == retroCamera" check (main thread only). */
    private static boolean isRetro() {
        try {
            return Boolean.TRUE.equals(modeCheck.invoke(null));
        } catch (Throwable error) {
            return false;
        }
    }

    private static Size targetFor(Integer ratio, Size preview) {
        if (ratio == null || preview == null) return null;
        /* Only the known POP preview maps to the vendor live-size table. */
        if (preview.getWidth() != PREVIEW_WIDTH || preview.getHeight() != PREVIEW_HEIGHT) return null;
        if (ratio == 2) return new Size(SQUARE_SIDE, SQUARE_SIDE);
        if (ratio == 1) return new Size(WIDE_WIDTH, WIDE_HEIGHT);
        return null;
    }

    private static String name(Integer ratio) {
        if (ratio == 1) return "16:9";
        if (ratio == 2) return "1:1";
        return "e7=" + ratio;
    }

    private static void log(String text) {
        if (text.equals(logged)) return;
        logged = text;
        Log.i(TAG, "POP live ratio " + text);
    }

    /** One line per distinct failure instead of one per frame. */
    private static void errorOnce(String what, Throwable error) {
        String key = what + ": " + error;
        if (key.equals(loggedError)) return;
        loggedError = key;
        Log.e(TAG, what, error);
    }

    private static Object field(Object target, String name) {
        if (target == null) return null;
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable error) {
            return null;
        }
    }
}
