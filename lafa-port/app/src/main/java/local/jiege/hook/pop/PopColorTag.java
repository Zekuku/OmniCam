package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.RandomAccessFile;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * POP stills are written with a Display P3 ICC profile while the pixels and the EXIF colour space are
 * sRGB ({@code ColorSpace=1}, {@code InteropIndex=R98}), so a gallery that honours the profile shows
 * the photo more saturated than the viewfinder. Round 54 measured it on the colour chart: distance to
 * the viewfinder 24.1 with the profile honoured, 16.8 with it ignored (to the live frame: 21.9 vs
 * 13.4). Round 55 takes the profile off rather than converting the pixels: an ICC-less JPEG is read
 * as sRGB, which is what the pixels already are and what the EXIF already says.
 *
 * <p>The profile segment keeps its length and only its marker changes from APP2 (0xE2) to APP3
 * (0xE3), which readers ignore. That matters for POP's Ultra HDR stills: the gain map after the main
 * image is located by an MPF offset, and deleting 566 bytes in front of it would move the image
 * without moving the offset. Flipping one byte keeps every offset valid and the edit is reversible.
 *
 * <p>Three places can put the profile on, so all three are handled:
 * <ul>
 *   <li>{@code IccProfile.writeJpegIccProfile(fd)} — the thumbnail caches (skipped, as before);</li>
 *   <li>{@code StillWriter.e0(File)} — the cover JPEG the gallery shows first (patched on disk);</li>
 *   <li>{@code IccProfile.convertYuv2JpegWithExifParams} / {@code compressBitmap} — the JPEG bytes
 *       themselves, in case the file is produced from those (patched in the returned array).</li>
 * </ul>
 *
 * <p>Only stills whose shutter happened while POP was drawing are touched. A capture is tied to its
 * file by the timestamp in the file name ({@code IMGyyyyMMddHHmmss}), the same way
 * {@code PopGlow.stillWanted} does it; when no capture record matches, nothing is changed.
 */
public final class PopColorTag {
    private static final String TAG = "PopColorTag";
    /** A still's ICC is written within this window after the last POP preview frame. */
    private static final long POP_GRACE_MS = 4000;
    /** A shutter this soon after a POP preview frame is a POP shot. */
    private static final long CAPTURE_WINDOW_MS = 1500;
    private static final byte[] ICC_ID = "ICC_PROFILE\u0000".getBytes();
    private static final int MARK_APP2 = 0xE2;
    private static final int MARK_APP3 = 0xE3;
    private static final int SLOTS = 8;
    private static final Pattern STAMP = Pattern.compile("IMG(\\d{14}|\\d{12})");

    private static final long[] CAPTURED_AT = new long[SLOTS];
    private static final boolean[] CAPTURED_POP = new boolean[SLOTS];
    private static int capturedNext;
    private static volatile long popPreviewAt;
    private static volatile boolean installed;

    private PopColorTag() {}

    public static void installCamera(ClassLoader classLoader) {
        if (installed) return;
        installed = true;
        Log.guard(TAG, "preview mode", () -> hookPreviewMode(classLoader));
        Log.guard(TAG, "jpeg icc", () -> hookIcc(classLoader));
        Log.guard(TAG, "capture", () -> hookCapture(classLoader));
        Log.guard(TAG, "still tag", () -> hookStillWriter(classLoader));
        Log.guard(TAG, "encoder tag", () -> hookEncoders(classLoader));
    }

    /** The preview adapter names the capture mode in argument 15; remember when POP was last seen. */
    private static void hookPreviewMode(ClassLoader classLoader) throws Throwable {
        Class<?> adapter = XposedHelpers.findClass(
            "com.oplus.camera.filter.ipuadapter.FilterIpuAdapter", classLoader);
        XposedBridge.hookAllMethods(adapter, "drawFrame", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args.length < 16) return;
                if ("retroCamera".equals(String.valueOf(param.args[15]))) {
                    popPreviewAt = System.currentTimeMillis();
                }
            }
        });
    }

    private static void hookIcc(ClassLoader classLoader) throws Throwable {
        Class<?> profile = XposedHelpers.findClass("com.oplus.camera.jni.IccProfile", classLoader);
        XposedBridge.hookAllMethods(profile, "writeJpegIccProfile", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (param.args.length < 1 || !(param.args[0] instanceof Integer)) return;
                    if (System.currentTimeMillis() - popPreviewAt > POP_GRACE_MS) return;
                    String path = descriptorPath((Integer) param.args[0]);
                    if (path == null || !path.contains("IMG")) return;
                    param.setResult(null);
                    Log.i(TAG, "cover icc skipped " + path);
                } catch (Throwable error) {
                    Log.e(TAG, "cover icc hook failed", error);
                }
            }
        });
    }

    /**
     * Records, per shutter, whether POP was drawing. The still lands up to a minute later, so the
     * record is keyed by the capture time in the file name rather than by "the mode right now".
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

    private static synchronized void noteCapture() {
        long now = System.currentTimeMillis();
        int last = (capturedNext - 1 + SLOTS) % SLOTS;
        if (CAPTURED_AT[last] != 0 && now - CAPTURED_AT[last] < 300) return;   // same shot, deeper layer
        boolean pop = now - popPreviewAt < CAPTURE_WINDOW_MS;
        CAPTURED_AT[capturedNext] = now;
        CAPTURED_POP[capturedNext] = pop;
        capturedNext = (capturedNext + 1) % SLOTS;
        Log.i(TAG, "capture " + (pop ? "pop" : "other"));
    }

    /** The cover JPEG the gallery shows first is written by the still writer. */
    private static void hookStillWriter(ClassLoader classLoader) throws Throwable {
        XposedBridge.hookMethod(Symbols.get().method("StillWriter.e0"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length < 1 || !(param.args[0] instanceof File)) return;
                if (!Boolean.TRUE.equals(param.getResult())) return;
                File file = (File) param.args[0];
                if (!popShot(file)) return;
                try {
                    int changed = stripIcc(file);
                    if (changed > 0) Log.i(TAG, "still icc off " + file.getName() + " (" + changed + ")");
                } catch (Throwable error) {
                    Log.e(TAG, "still icc strip failed", error);
                }
            }
        });
    }

    /** The JPEG bytes themselves, for whatever the full size file is produced from. */
    private static void hookEncoders(ClassLoader classLoader) throws Throwable {
        Class<?> profile = XposedHelpers.findClass("com.oplus.camera.jni.IccProfile", classLoader);
        for (final String name : new String[] {"convertYuv2JpegWithExifParams", "compressBitmap"}) {
            try {
                XposedBridge.hookAllMethods(profile, name, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (!(param.getResult() instanceof byte[])) return;
                            if (System.currentTimeMillis() - popPreviewAt > POP_GRACE_MS) return;
                            byte[] patched = stripIcc((byte[]) param.getResult());
                            if (patched != null) {
                                param.setResult(patched);
                                Log.i(TAG, "encoded icc off " + name);
                            }
                        } catch (Throwable error) {
                            Log.e(TAG, "encoder icc hook failed", error);
                        }
                    }
                });
            } catch (Throwable error) {
                Log.i(TAG, "encoder " + name + " absent");
            }
        }
    }

    /** Whether the shutter that produced {@code file} happened in POP (by the name's timestamp). */
    private static synchronized boolean popShot(File file) {
        long taken = captureTime(file.getName());
        if (taken < 0) return false;
        for (int i = 0; i < SLOTS; i++) {
            if (CAPTURED_AT[i] == 0) continue;
            if (Math.abs(CAPTURED_AT[i] - taken) <= 1500) return CAPTURED_POP[i];
        }
        return false;
    }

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

    /** Turns every ICC APP2 of the file into an ignored APP3, in place. @return how many */
    private static int stripIcc(File file) throws Throwable {
        RandomAccessFile raf = new RandomAccessFile(file, "rw");
        try {
            long pos = 2, length = raf.length();
            byte[] pair = new byte[2];
            byte[] sig = new byte[ICC_ID.length];
            int changed = 0;
            while (pos + 4 <= length) {
                raf.seek(pos);
                raf.readFully(pair);
                if ((pair[0] & 0xFF) != 0xFF) break;
                int marker = pair[1] & 0xFF;
                if (marker == 0xDA) break;                    // start of scan: no more segments
                if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { pos += 2; continue; }
                raf.readFully(pair);
                int segmentLength = ((pair[0] & 0xFF) << 8) | (pair[1] & 0xFF);
                if (segmentLength < 2) break;
                if (marker == MARK_APP2 && segmentLength >= ICC_ID.length + 2) {
                    raf.readFully(sig);
                    if (Arrays.equals(sig, ICC_ID)) {
                        raf.seek(pos + 1);
                        raf.write(MARK_APP3);
                        changed++;
                    }
                }
                pos += 2 + segmentLength;
            }
            return changed;
        } finally {
            try { raf.close(); } catch (Throwable ignored) { }
        }
    }

    /** Same edit on JPEG bytes; null when there is no ICC to take off. */
    private static byte[] stripIcc(byte[] data) {
        int pos = 2, changed = 0;
        byte[] copy = null;
        while (pos + 4 <= data.length) {
            if ((data[pos] & 0xFF) != 0xFF) return changed == 0 ? null : copy;
            int marker = data[pos + 1] & 0xFF;
            if (marker == 0xDA) break;
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) { pos += 2; continue; }
            int length = ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            if (length < 2) break;
            if (marker == MARK_APP2 && length >= ICC_ID.length + 2) {
                boolean match = true;
                for (int i = 0; i < ICC_ID.length; i++) {
                    if (data[pos + 4 + i] != ICC_ID[i]) { match = false; break; }
                }
                if (match) {
                    if (copy == null) copy = data.clone();
                    copy[pos + 1] = (byte) MARK_APP3;
                    changed++;
                }
            }
            pos += 2 + length;
        }
        return changed == 0 ? null : copy;
    }

    /** Whether an APPn segment payload is an ICC profile; the still rewrite path uses it. */
    public static boolean isIcc(byte[] payload) {
        return payload.length >= ICC_ID.length
            && Arrays.equals(Arrays.copyOf(payload, ICC_ID.length), ICC_ID);
    }

    private static String descriptorPath(int fd) {
        try {
            return new File("/proc/self/fd/" + fd).getCanonicalPath();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
