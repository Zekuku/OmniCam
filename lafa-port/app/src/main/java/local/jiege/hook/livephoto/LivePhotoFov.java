package local.jiege.hook.livephoto;

import android.media.MediaFormat;
import android.util.Size;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Method;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * Live photo framing: make the clip cover the same field of view as its own cover.
 *
 * <p>The clip is not recorded from a stream of its own: the camera composites it from the preview
 * stream in {@code sh.j3} (VideoEffectPipeline). Each frame's metadata carries
 * {@code image_crop_preview_width/height} - the session's crop preview size, which on this ROM is
 * the video-mode size 1728x1296 - and {@code image_scale_x/y}. The draw sets its
 * viewport to that size and scales the whole texture by {@code texture x scale / viewport}, so the
 * region of the stream the clip keeps is {@code viewport / scale}. With the stock values (1920x1440
 * stream, 1728x1296 viewport, scale 1) that region is 0.9 of the stream in each axis: the clip is a
 * 1.11 centre crop of the still (HANDOFF 8.9, 25th round).
 *
 * <p>Without the photo watermark, answering {@code image_scale_x/y} with
 * {@code cropPreview / pipelineInput} (1728/1920 = 0.9) makes the kept region the whole 4:3 stream
 * and the clip keeps its stock 1728x1296 canvas.
 *
 * <p><b>With the photo watermark</b> that scale answer no longer reaches the draw: the camera
 * composites the clip through the watermark canvas path and keeps the centre 1728x1296 (a 0.9
 * centre crop of the still, measured 2026-11-29). The watermark also pads the clip source buffer to
 * 1.25x the preview width (1920 -> 2400). The working fix is to answer {@code sh.k2.m} (the session
 * crop preview) with the full preview size while the watermark is on, and to keep the clip encoder
 * on that preview canvas. The clip is then the whole preview stream with the still's field of view;
 * the still's watermark band is composited by the gallery from the clip metadata, as before.
 *
 * <p>Markers (files/jiege, default off):
 * <pre>
 *   fov_trace  log the live photo sizes, the per-frame scale and the clip frames
 *   fov_off    answer the stock scale, for an A/B against the fix (debug only)
 * </pre>
 * Everything is resolved by name at install time; a member that does not match only turns this
 * piece off ({@link Log#guard}), never the camera.
 */
public final class LivePhotoFov {
    private static final String TAG = "LivePhotoFov";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final String IMAGE_DATA = "com.oplus.camera.feature.livephoto.data.ImageData";
    private static final String SCALE_X = "image_scale_x";
    private static final String SCALE_Y = "image_scale_y";
    private static final String MODE_KEY = "pref_camera_mode_key";
    private static final String WATERMARK_KEY = "pref_watermark_capture_switch_key";

    private static File traceMarker;
    private static File offMarker;
    private static long checkedAt;
    private static boolean trace;
    private static boolean off;
    private static boolean wanted;
    /** Set from the main thread by the session crop-preview hook; read per frame by the encoder. */
    private static volatile boolean fullPreview;
    private static ClassLoader loader;
    private static long stateAt;
    private static boolean watermark;
    private static long modeAt;
    private static String mode = "";
    private static int frames;

    /** Resolved once: the metadata class is {@code ImageData.f}, and it is obfuscated. */
    private static Method metaGetFloat;
    private static Method metaPutObject;
    private static Class<?> flags;

    private LivePhotoFov() {}

    public static void installCamera(final ClassLoader classLoader) {
        loader = classLoader;
        traceMarker = new File(ROOT, "fov_trace");
        offMarker = new File(ROOT, "fov_off");
        Log.guard(TAG, "live photo framing", () -> {
            Class<?> image = XposedHelpers.findClass(IMAGE_DATA, classLoader);
            Class<?> meta = XposedHelpers.findField(image, "f").getType();
            metaGetFloat = XposedHelpers.findMethodExact(meta, "d", String.class);
            metaPutObject = XposedHelpers.findMethodExact(meta, "j", Object.class, String.class);
            // rh.a.a carries the live photo operation flags; 0x4000 is FLAG_ENABLE_EIS.
            flags = XposedHelpers.findClass("rh.a", classLoader);
            hookSizes(classLoader);
            hookClip(classLoader);
        });
        refresh();
        Log.i(TAG, "installed, fov fix wanted=" + wanted);
    }

    /** The sizes the live session picks: what the presenter asks and what the encoder is given. */
    private static void hookSizes(final ClassLoader classLoader) throws Throwable {
        Class<?> presenter = XposedHelpers.findClass("sh.r1", classLoader);
        XposedBridge.hookAllMethods(presenter, "J1", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!refresh() || !trace) return;
                Log.i(TAG, "J1(" + siz(param.args[0]) + ", " + sizArray(param.args[1]) + ", camera "
                    + param.args[2] + ", arg3 " + (param.args.length > 3 ? param.args[3] : "-")
                    + ") -> " + formats(param.getResult()));
            }
        });
        /*
         * The watermark path keeps the clip on the video-mode crop preview (1728x1296 = 0.9 of
         * the 1920x1440 stream). Answering the *preview* size here makes the whole stream the clip
         * canvas; the encoder format is kept in step by LiveClipSize. Only while the photo
         * watermark is on - without it the stock canvas and the scale answer above already match.
         */
        // sh.k2 is oh.t2 in 7.006.120 and m is its old l: the crop-preview decision.
        Class<?> utils = XposedHelpers.findClass("sh.k2", classLoader);
        XposedBridge.hookAllMethods(utils, "m", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!refresh() || !wanted) return;
                if (!(param.args[1] instanceof Size) || !(param.getResult() instanceof Size)) return;
                /* Runs on the camera main thread, the only thread allowed to touch DataManager
                 * here; the encoder thread below only reads the cached flag. */
                boolean full = watermarkOn() && "common".equals(modeName());
                fullPreview = full;
                if (!full) return;
                Size preview = (Size) param.args[1];
                Size result = (Size) param.getResult();
                if (preview.equals(result)) return;
                param.setResult(preview);
                if (trace) Log.i(TAG, "crop preview " + result + " -> " + preview);
            }
        });
        // sh.w1 is oh.e2 in 7.006.120 (the live session object); 424 kept j/k/x/o, so this trace
        // prints real sizes. It is trace only, the fix itself does not depend on it.
        Class<?> session = XposedHelpers.findClass("sh.w1", classLoader);
        XposedBridge.hookAllConstructors(session, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!refresh() || !trace) return;
                Object liveSession = param.thisObject;
                Log.i(TAG, "session: preview=" + siz(field(liveSession, "j"))
                    + " active=" + sizArray(field(liveSession, "k"))
                    + " cropPreview=" + siz(field(liveSession, "x")));
                Object encoder = field(liveSession, "o");
                if (encoder == null) return;
                Log.i(TAG, "encoder: input=" + siz(field(encoder, "X0"))
                    + " cropPreview=" + siz(field(encoder, "Y0")));
            }
        });
    }

    /**
     * {@code qh.y.A8} takes every frame the clip encoder is fed and writes the scale into its
     * metadata right before queueing it for the GL thread, so the answer has to be in place here.
     */
    private static void hookClip(final ClassLoader classLoader) throws Throwable {
        // qh.y is the clip encoder class (renamed by R8 in 424); A8, X0 and Y0 kept their names.
        Class<?> encoder = XposedHelpers.findClass("qh.y", classLoader);
        XposedBridge.hookAllMethods(encoder, "A8", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                refresh();
                if (metaGetFloat == null) return;
                Object image = field(param.args[0], "e");
                Object meta = image == null ? null : field(image, "f");
                if (meta == null) return;
                try {
                    Object input = field(param.thisObject, "X0");
                    Object crop = field(param.thisObject, "Y0");
                    if (!(input instanceof Size) || !(crop instanceof Size)) return;
                    float x = (Float) metaGetFloat.invoke(meta, SCALE_X);
                    float y = (Float) metaGetFloat.invoke(meta, SCALE_Y);
                    if (trace && frames % 30 == 0) {
                        Log.i(TAG, "frame " + frames + " scale " + x + "x" + y + " input " + siz(input)
                            + " cropPreview " + siz(crop));
                    }
                    frames++;
                    if (off || !wanted || eisRunning()) return;
                    /* With the watermark on the session already runs on the whole preview (see
                     * hookSizes), so the crop ratio is 1:1 and there is nothing to widen. */
                    if (fullPreview) return;
                    float fx = ((Size) crop).getWidth() / (float) ((Size) input).getWidth();
                    float fy = ((Size) crop).getHeight() / (float) ((Size) input).getHeight();
                    if (fx <= 0f || fy <= 0f) return;
                    if (Math.abs(x - fx) < 1e-4f && Math.abs(y - fy) < 1e-4f) return;
                    metaPutObject.invoke(meta, Float.valueOf(fx), SCALE_X);
                    metaPutObject.invoke(meta, Float.valueOf(fy), SCALE_Y);
                    if (trace) Log.i(TAG, "draw scale " + x + "x" + y + " -> " + fx + "x" + fy);
                } catch (Throwable error) {
                    Log.e(TAG, "frame", error);
                }
            }
        });
        Class<?> pipeline = XposedHelpers.findClass("sh.j3", classLoader);
        XposedBridge.hookAllMethods(pipeline, "r", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!refresh() || !trace || frames > 400) return;
                Object image = param.args[0];
                Log.i(TAG, "clip frame buffer " + dims(XposedHelpers.callMethod(image, "b")));
            }
        });
    }

    /**
     * True while the app-side EIS is on. The margin the scale answer drops is exactly the room the
     * EIS window moves in; the watermark path below relies on the crop preview instead.
     */
    private static boolean eisRunning() {
        if (flags == null) return true;
        try {
            return (XposedHelpers.getStaticIntField(flags, "a") & 0x4000) != 0;
        } catch (Throwable error) {
            return true;
        }
    }

    /**
     * Markers and the setting are re-read twice a second instead of on every frame: the clip thread
     * runs at 30 fps and {@code XSharedPreferences} stats its file on each read. The camera mode
     * and the photo-watermark switch are cached on the same cadence.
     */
    private static synchronized boolean refresh() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < 500) return true;
        checkedAt = now;
        trace = traceMarker != null && traceMarker.exists();
        off = offMarker != null && offMarker.exists();
        wanted = Settings.get(ModuleSettings.LIVEPHOTO_EIS_OFF);
        return true;
    }

    private static synchronized boolean watermarkOn() {
        long now = System.currentTimeMillis();
        if (stateAt != 0 && now - stateAt < 500) return watermark;
        stateAt = now;
        try {
            Object key = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("gb.a", loader), "b", WATERMARK_KEY);
            Object manager = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("com.oplus.camera.data.DataManager", loader),
                "getInstance");
            Object value = XposedHelpers.callMethod(manager, "b", key, "off");
            watermark = value instanceof String && "on".equals(value);
        } catch (Throwable error) {
            watermark = false;
        }
        return watermark;
    }

    private static synchronized String modeName() {
        long now = System.currentTimeMillis();
        if (modeAt != 0 && now - modeAt < 500) return mode;
        modeAt = now;
        try {
            Object key = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("gb.a", loader), "b", MODE_KEY);
            Object manager = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("com.oplus.camera.data.DataManager", loader),
                "getInstance");
            Object value = XposedHelpers.callMethod(manager, "b", key, "common");
            mode = value instanceof String ? (String) value : "";
        } catch (Throwable error) {
            mode = "";
        }
        return mode;
    }

    private static Object field(Object target, String name) {
        if (target == null) return null;
        try {
            return XposedHelpers.getObjectField(target, name);
        } catch (Throwable error) {
            return null;
        }
    }

    private static String siz(Object size) {
        return size instanceof Size ? ((Size) size).getWidth() + "x" + ((Size) size).getHeight()
            : String.valueOf(size);
    }

    private static String sizArray(Object array) {
        if (!(array instanceof Object[])) return String.valueOf(array);
        StringBuilder text = new StringBuilder("[");
        for (Object item : (Object[]) array) {
            if (text.length() > 1) text.append(' ');
            text.append(siz(item));
        }
        return text.append(']').toString();
    }

    private static String formats(Object array) {
        if (!(array instanceof MediaFormat[])) return String.valueOf(array);
        StringBuilder text = new StringBuilder("[");
        for (MediaFormat format : (MediaFormat[]) array) {
            if (text.length() > 1) text.append(' ');
            text.append(format == null ? "null"
                : format.getInteger("width") + "x" + format.getInteger("height"));
        }
        return text.append(']').toString();
    }

    private static String dims(Object buffer) {
        if (buffer == null) return "null";
        try {
            return XposedHelpers.callMethod(buffer, "getWidth") + "x"
                + XposedHelpers.callMethod(buffer, "getHeight");
        } catch (Throwable error) {
            return String.valueOf(buffer);
        }
    }
}
