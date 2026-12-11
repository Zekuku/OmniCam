package local.jiege.hook.natural;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.jiege.hook.common.Log;

/**
 * POP 「流光胶片 / 灼影」light leak.
 *
 * <p>Muse's meicam (2.0) draws this with its {@code LightFlow} effect; the lafa ROM ships meicam
 * 1.5.0-GR.2, which has no such effect — the SDK's {@code "LightFlow Enable"} parameter is rejected
 * by the native renderer ({@code Invalid boolean paramId: LightFlow Enable}). The look is therefore
 * composited by {@code pop_glow.cpp} on top of the filtered frame: the stock leak texture
 * {@code /odm/etc/camera/filters_res/overlay_p4_3_weak.png} (warm bands along the left and right
 * edges) is added in the Meishe render output, which is the same texture the camera feeds to the
 * live-photo encoder, and on the P010 host buffer of the still capture.
 *
 * <p>Only the glow filter's frames are touched: the flag is set from
 * {@code FilterIpuAdapter.drawFrame} when the filter name is {@code glow_sdr_gen*} and the capture
 * mode is {@code retroCamera}. Every other POP filter, every normal-photo filter and the whole
 * non-POP camera stay byte-identical.
 *
 * <p>The still is decided per file, not by the current filter: a POP JPEG is written 10-30 s after
 * the shutter, by which time the user may have switched filters. A 流光 run is therefore kept as an
 * interval ({@link #glowSince} .. {@link #glowEndedAt}) and the still is stamped only when its own
 * capture moment falls inside it. The file name knows the capture time to the second, which cannot
 * tell a shot taken 0.3 s before a filter switch from one 0.3 s after it, so the camera's still
 * request ({@code CameraDevice.takePicture}) is recorded as well and decides when it matches.
 *
 * <p>Markers (in {@code /data/user/0/com.oplus.camera/files/jiege}, re-read twice a second):
 * <ul>
 *   <li>{@code pop_glow_off} — turn the leak off (stock 流光 look).</li>
 *   <li>{@code pop_glow_strength} — float 0..4, default 3.0 (preview/HLG).</li>
 *   <li>{@code pop_glow_still_strength} — float 0..3, default 2.2 (still JPEG).</li>
 *   <li>{@code pop_glow_zoom} — float 0.5..4, default 1.0 (larger pushes the bands out of frame).</li>
 *   <li>{@code pop_glow_mirror} — swap the left and right bands.</li>
 *   <li>{@code pop_glow_rotate} — 0 / 1 / 2: quarter turns for the preview texture (default 1: the
 *       preview buffer is landscape, the viewfinder is rotated 90°).</li>
 * </ul>
 */
final class PopGlow {
    private static final String TAG = "PopGlow";
    private static final File DIR = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File OFF = new File(DIR, "pop_glow_off");
    private static final File STRENGTH = new File(DIR, "pop_glow_strength");
    private static final File STILL_STRENGTH = new File(DIR, "pop_glow_still_strength");
    private static final File ZOOM = new File(DIR, "pop_glow_zoom");
    private static final File MIRROR = new File(DIR, "pop_glow_mirror");
    private static final File ROTATE = new File(DIR, "pop_glow_rotate");
    private static final File STAGED = new File(DIR, "glow/overlay.png");

    /** The filter type of 流光胶片 in the POP filter group. */
    private static final String GLOW = "glow_sdr_gen";
    private static final String MODE = "retroCamera";

    private static volatile boolean loaded;
    private static volatile Bitmap cached, stillCached;
    private static long loadTriedAt, settingsAt;
    private static boolean enabled = true, mirror;
    private static int rotate = 1;
    private static float strength = 3.0f, stillStrength = 2.2f, zoom = 1.0f;
    private static boolean previewActive;
    /** mode switches away from POP for a moment keep arriving; they must not turn the leak back on. */
    private static volatile long leftPopAt;

    /** The selection of the 流光 run in progress; 0 = not in 流光. */
    private static volatile long glowSince;
    /** Start of the last 流光 run that already ended; 0 = 流光 was never left. */
    private static volatile long glowStartOfLastRun;
    /** When the last 流光 run ended; 0 = 流光 was never left. */
    private static volatile long glowEndedAt;

    /**
     * The last frame the preview filter drew while 流光 was selected, and how long a run may go
     * without such a frame before it counts as over. The camera can leave POP without a mode-switch
     * call we see (observed 11-05 13:10—13:23: a normal-photo session kept being judged 流光), but
     * it then stops drawing filtered frames altogether, so a stale timestamp is the reliable sign.
     */
    private static volatile long lastGlowFrameAt;
    private static final long FRAME_GRACE = 1200;

    /**
     * Still requests as the camera made them: when, and whether 流光 was drawing right then. The
     * JPEG's name only carries whole seconds, so a shot taken just before a filter switch and one
     * taken just after look identical there; this decides them.
     */
    private static final int CAPTURE_SLOTS = 64;
    private static final long[] CAPTURED_AT = new long[CAPTURE_SLOTS];
    private static final boolean[] CAPTURED_GLOW = new boolean[CAPTURE_SLOTS];
    private static int capturedNext, captureLogs, modeLogs;
    /** The last mode pair printed, so repeated stage events do not use up the log budget. */
    private static volatile String modeLogged;

    /** {@code .IMG20261104221101}: "IMG" + yyyyMMddHHmmss; 12 digits kept for older names. */
    private static final Pattern STAMP = Pattern.compile("IMG(\\d{14}|\\d{12})");

    private PopGlow() {}

    static void install(ClassLoader classLoader) {
        Log.guard(TAG, "draw frame", () -> hookDrawFrame(classLoader));
        Log.guard(TAG, "mode switch", () -> hookModeSwitch());
        Log.guard(TAG, "mode event", () -> hookModeEvent(classLoader));
        Log.guard(TAG, "capture", () -> hookCapture(classLoader));
        Log.guard(TAG, "overlay", PopGlow::loadOverlay);
        Log.guard(TAG, "still", PopGlowStill::install);
        Log.i(TAG, "installed");
    }

    private static void hookDrawFrame(ClassLoader classLoader) throws Throwable {
        Class<?> adapter = XposedHelpers.findClass(
            "com.oplus.camera.filter.ipuadapter.FilterIpuAdapter", classLoader);
        XposedBridge.hookAllMethods(adapter, "drawFrame", new XC_MethodHook() {
            private int seen;

            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length < 16) return;
                String mode = String.valueOf(param.args[15]);
                Object value = param.args[6];
                String name = value instanceof String ? (String) value : "";
                if (seen < 5) {
                    seen++;
                    Log.i(TAG, "drawFrame mode=" + mode + " filter=" + name);
                }
                if (!mode.startsWith(MODE)) {
                    apply(false);
                    return;
                }
                apply(isGlow(name));
            }
        });
    }

    /**
     * POP can be left without the preview adapter drawing another frame (normal photo mode renders no
     * filter), so clear the flag on the mode switch. The glue symbol is the one NaturalMode already
     * uses for the soften switch.
     */
    private static void hookModeSwitch() throws Throwable {
        XposedBridge.hookMethod(local.jiege.hook.common.Symbols.get().method("ModeSwitch.switch"),
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    String to = param.args.length > 1 && param.args[1] instanceof String ? (String) param.args[1] : null;
                    if (to != null && !to.isEmpty() && !MODE.equals(to)) {
                        leftPopAt = System.currentTimeMillis();
                        apply(false);
                    }
                }
            });
    }

    /**
     * The still request is the moment the shot's filter is already the selected one, and it happens
     * even when the JPEG only lands half a minute later. Recorded so the file name's whole seconds
     * (which straddle a filter switch) are not the only witness. Hooking the public camera device
     * entry covers the delegate chain below it; the adapters are listed for builds that call them
     * directly.
     */
    private static void hookCapture(ClassLoader classLoader) {
        for (String type : new String[] {
            "com.oplus.ocs.camera.CameraDevice",
            "com.oplus.ocs.camera.CameraDeviceAdapter",
            "com.oplus.ocs.camera.CameraDeviceAdapterV2",
        }) {
            try {
                XposedBridge.hookAllMethods(XposedHelpers.findClass(type, classLoader), "takePicture",
                    new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            noteCapture();
                        }
                    });
            } catch (Throwable error) {
                Log.i(TAG, "capture entry " + type + " absent");
            }
        }
    }

    /**
     * The mode-switch stage events ({@code vm.l.j(stage, cameraId, curMode, toMode)}) are the only
     * place the camera states both mode names; the log proves the order (11-05 13:33:
     * {@code cur=aiScenery to=retroCamera}). A switch whose target is not POP ends the 流光 run right
     * away, so the frame grace is only the fallback for a switch that never says so. The class name
     * is obfuscated, so a missing class is not an error.
     */
    private static void hookModeEvent(ClassLoader classLoader) {
        try {
            XposedBridge.hookAllMethods(XposedHelpers.findClass("vm.l", classLoader), "j",
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args.length != 4) return;
                        String from = String.valueOf(param.args[2]);
                        String to = String.valueOf(param.args[3]);
                        String pair = from + "->" + to;
                        if (!pair.equals(modeLogged) && modeLogs < 20) {
                            modeLogs++;
                            modeLogged = pair;
                            Log.i(TAG, "mode switch cur=" + from + " to=" + to);
                        }
                        if (!MODE.equals(to)) apply(false);
                    }
                });
        } catch (Throwable error) {
            Log.i(TAG, "mode switch event absent");
        }
    }

    /**
     * The preview flag follows the filter every frame; a 流光 run is the interval between the first
     * glow frame and the first frame of another filter. Stills are decided against it later, when
     * the JPEG is written — see {@link #stillWanted(File)}.
     */
    private static synchronized void apply(boolean glowNow) {
        long now = System.currentTimeMillis();
        if (!loaded && glowNow && now - loadTriedAt > 2000) {
            loadTriedAt = now;
            loadOverlay();
        }
        readSettings();
        if (!enabled) glowNow = false;
        if (glowNow && now - leftPopAt < 3000) glowNow = false;
        if (glowNow) {
            if (glowSince == 0) glowSince = now;
            lastGlowFrameAt = now;
        } else if (glowSince != 0) {
            glowStartOfLastRun = glowSince;
            glowEndedAt = now;
            glowSince = 0;
        }
        nativeSetParams(strength, zoom, mirror, rotate);
        if (glowNow == previewActive) return;
        previewActive = glowNow;
        // The native still paths work in the sensor's landscape buffer, so their bands come out
        // rotated on the portrait JPEG (and the host path wrote chroma at half stride, which showed
        // as a magenta band across the middle). The still is composited in image space by
        // PopGlowStill instead, so the capture flag stays off.
        nativeSetActive(glowNow, false);
        Log.i(TAG, glowNow ? "leak on (" + parameters() + ")" : "leak off");
    }

    /** The leak texture for the still composite (the native preview owns its own copy). */
    static Bitmap overlay() {
        if (!loaded) loadOverlay();
        return cached;
    }

    /**
     * The same texture as the viewfinder shows it: flipped top-to-bottom.
     *
     * <p>The preview texture is the sensor's <em>landscape</em> frame and the viewfinder turns it 90°
     * ({@code pop_glow.cpp}'s {@code uRotate}=1 turns the texture lookup instead), so along the band
     * the preview's top is the texture's bottom. The still JPEG is already upright, so compositing
     * the texture as stored put the warm end of the right band at the bottom of the photo instead of
     * the top. Flip only vertically: the bands stay left/right (the strong one still on the right).
     */
    static Bitmap stillOverlay() {
        Bitmap source = overlay();
        if (source == null) return null;
        synchronized (PopGlow.class) {
            if (stillCached == null) {
                int width = source.getWidth(), height = source.getHeight();
                Bitmap flipped = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(flipped);
                canvas.scale(1f, -1f, 0f, height / 2f);
                canvas.drawBitmap(source, 0f, 0f, null);
                stillCached = flipped;
            }
            return stillCached;
        }
    }

    /** Preview strength (HLG domain), 0..2. */
    static float strength() {
        readSettings();
        return strength;
    }

    /** Preview zoom of the leak texture (1.0 = the bands sit on the frame edges). */
    static float zoom() {
        readSettings();
        return zoom;
    }

    /** Still strength (display sRGB), 0..3; the JPEG composite scales the texture before the add. */
    static float stillStrength() {
        readSettings();
        return stillStrength;
    }

    /**
     * Whether the still written to {@code file} was taken while 流光 was drawing.
     *
     * <p>Uses the capture time in the file name (the camera names the temp JPEG {@code IMG} +
     * {@code yyyyMMddHHmmss}) instead of the current filter, because the write lands 10-30 s after
     * the shutter. When the camera's still request was recorded for that moment, that record wins
     * (the name only has whole seconds). Otherwise the 流光 interval decides, and the boundaries are
     * biased against stamping a photo from the filter the user switched to: a shot in the same
     * second as the switch is only owned by the run when the whole second is inside it.
     */
    static boolean stillWanted(File file) {
        readSettings();
        expireStaleRun(System.currentTimeMillis());
        String name = file == null ? "" : file.getName();
        long taken = captureTime(name);
        int recorded = taken < 0 ? -1 : recordedGlow(taken);
        boolean wanted;
        if (!enabled) {
            wanted = false;
        } else if (recorded >= 0) {
            wanted = recorded == 1;
        } else if (taken < 0) {
            wanted = false;  // an unreadable name: never add the leak by guessing
        } else if (glowSince != 0) {
            wanted = taken + 999 >= glowSince;  // a shot in the same second as the selection is ours
        } else {
            wanted = glowEndedAt != 0 && taken >= glowStartOfLastRun && taken + 999 < glowEndedAt;
        }
        Log.i(TAG, "still " + name + " taken=" + (taken < 0 ? "?" : time(taken))
            + (recorded < 0 ? "" : " capture=" + (recorded == 1 ? "glow" : "other"))
            + " run=" + (glowSince != 0 ? "open" : "closed") + " -> " + wanted);
        return wanted;
    }

    /**
     * Records a still request from the camera. Called from the {@code takePicture} hook, i.e. with
     * the filter the shot will be processed with already selected.
     */
    static synchronized void noteCapture() {
        long now = System.currentTimeMillis();
        expireStaleRun(now);
        CAPTURED_AT[capturedNext] = now;
        CAPTURED_GLOW[capturedNext] = glowSince != 0;
        capturedNext = (capturedNext + 1) % CAPTURE_SLOTS;
        if (captureLogs < 8) {
            captureLogs++;
            Log.i(TAG, "capture " + time(now) + " glow=" + (glowSince != 0)
                + (glowSince != 0 ? " age=" + (now - lastGlowFrameAt) + "ms" : ""));
        }
    }

    /**
     * Ends a 流光 run whose frames stopped arriving: the camera is no longer drawing the glow (it
     * left POP, or the preview is gone), so the run cannot be the owner of anything shot afterwards.
     */
    private static synchronized void expireStaleRun(long now) {
        if (glowSince == 0 || now - lastGlowFrameAt <= FRAME_GRACE) return;
        glowStartOfLastRun = glowSince;
        glowEndedAt = lastGlowFrameAt;
        glowSince = 0;
        if (previewActive) {
            previewActive = false;
            nativeSetActive(false, false);
            Log.i(TAG, "leak off (no 流光 frame for " + (now - lastGlowFrameAt) + " ms)");
        }
    }

    /** -1 = no still request recorded near that second, else 1/0 for the leak state at the shutter. */
    private static int recordedGlow(long taken) {
        long closest = Long.MAX_VALUE;
        int state = -1;
        synchronized (PopGlow.class) {
            for (int slot = 0; slot < CAPTURE_SLOTS; slot++) {
                long at = CAPTURED_AT[slot];
                if (at == 0) continue;
                long distance = Math.abs(at - (taken + 500));
                if (distance > 2000 || distance >= closest) continue;
                closest = distance;
                state = CAPTURED_GLOW[slot] ? 1 : 0;
            }
        }
        return state;
    }

    /** The capture time in {@code IMGyyyyMMddHHmmss} (local zone), -1 when the name has none. */
    private static long captureTime(String name) {
        Matcher matcher = STAMP.matcher(name);
        if (!matcher.find()) return -1;
        String digits = matcher.group(1);
        SimpleDateFormat format = new SimpleDateFormat(
            digits.length() == 14 ? "yyyyMMddHHmmss" : "yyMMddHHmmss", Locale.US);
        format.setLenient(false);
        try {
            return format.parse(digits).getTime();
        } catch (ParseException error) {
            return -1;
        }
    }

    private static String time(long millis) {
        return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date(millis));
    }

    private static String parameters() {
        return "strength=" + strength + " zoom=" + zoom + " mirror=" + mirror;
    }

    private static boolean isGlow(String type) {
        return type != null && type.contains(GLOW);
    }

    private static synchronized void loadOverlay() {
        if (loaded) return;
        Bitmap bitmap = null;
        try {
            if (STAGED.isFile()) bitmap = BitmapFactory.decodeFile(STAGED.getPath());
        } catch (Throwable error) {
            Log.e(TAG, "staged overlay", error);
        }
        if (bitmap == null) {
            try (InputStream in = PopGlow.class.getResourceAsStream("/glow_overlay.png")) {
                if (in != null) bitmap = BitmapFactory.decodeStream(in);
            } catch (Throwable error) {
                Log.e(TAG, "bundled overlay", error);
            }
        }
        if (bitmap == null) {
            Log.e(TAG, "overlay unavailable", new IllegalStateException(STAGED + " and /glow_overlay.png"));
            return;
        }
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        int[] argb = new int[width * height];
        bitmap.getPixels(argb, 0, width, 0, 0, width, height);
        nativeSetOverlay(argb, width, height);
        cached = bitmap;
        loaded = true;
        Log.i(TAG, "overlay " + width + "x" + height + (STAGED.isFile() ? " (staged)" : " (bundled)"));
    }

    /** Re-reads the marker files at most twice a second. */
    private static void readSettings() {
        long now = System.currentTimeMillis();
        if (settingsAt != 0 && now - settingsAt < 500) return;
        settingsAt = now;
        enabled = !OFF.exists();
        strength = number(STRENGTH, 3.0f);
        stillStrength = number(STILL_STRENGTH, 2.2f);
        zoom = number(ZOOM, 1.0f);
        mirror = MIRROR.exists();
        rotate = Math.round(number(ROTATE, 1));
    }

    private static float number(File file, float fallback) {
        String value = firstLine(file);
        if (value == null || value.isEmpty()) return fallback;
        try {
            return Float.parseFloat(value.trim());
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    private static String firstLine(File file) {
        if (!file.isFile()) return null;
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            return reader.readLine();
        } catch (Throwable error) {
            return null;
        }
    }

    private static native void nativeSetOverlay(int[] argb, int width, int height);
    private static native void nativeSetActive(boolean preview, boolean capture);
    private static native void nativeSetParams(float strength, float zoom, boolean mirror, int rotate);
    private static native void nativeDrawOverlay(int texture, int width, int height);
}
