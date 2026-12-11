package local.jiege.hook.natural;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * POP 流光「灼影」on the still capture.
 *
 * <p>The still is filtered outside every render entry this app exposes (the meicam
 * {@code MsRenderHDRTexture}/{@code MsRenderHdrHostBuffer}/{@code MsRenderHardwareBuffer} hooks, the
 * SDK's {@code MeisheRender.render*}, and {@code android::filterProcess} in libAlgoInterface all stay
 * silent while a POP still is written, yet the still does read the filter's LUT), so the leak is
 * composited into the JPEG the camera just wrote. {@code xn.n.e0(File, byte[], HardwareBuffer, long,
 * long)} is that write; it runs before the live-photo clip is appended, so the cover is complete at
 * that point.
 *
 * <p>The camera's own APPn segments (EXIF, XMP, the Display P3 ICC profile) are spliced back onto the
 * re-encoded image, so orientation and colour do not move; the two quality tables are the encoder's.
 * Only stills whose own capture time falls in a 流光 run take this path (see
 * {@link PopGlow#stillWanted(File)}).
 *
 * <p>Ultra HDR: the still is a Motion-Photo-style container — the main JPEG, then the gain-map image
 * (and this ROM's extra image) appended after the main image's EOI, with the MPF entry and the XMP
 * {@code Container:Directory} describing them. Re-encoding only the main image must keep that
 * trailer and re-point the MPF's second-image offset at the new position, otherwise the photo keeps
 * HDR metadata that points at nothing (the gallery then renders it inconsistently with the other
 * filters). {@link Trailer} does exactly that; when the file has no trailer the photo is written the
 * old way.
 */
public final class PopGlowStill {
    private static final String TAG = "PopGlowStill";
    private static final int QUALITY = 97;
    /** Debug: keep a byte copy of the camera's own still before compositing (marker). */
    private static final File KEEP = new File("/data/user/0/com.oplus.camera/files/jiege/pop_glow_keep_original");
    private static final File ORIGINAL = new File("/data/user/0/com.oplus.camera/files/glow_original.jpg");

    private PopGlowStill() {}

    static void install() {
        Log.guard(TAG, "still writer", () -> XposedBridge.hookMethod(
            Symbols.get().method("StillWriter.e0"), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.args[0] instanceof File)) return;
                    File file = (File) param.args[0];
                    boolean wanted = PopGlow.stillWanted(file);
                    Log.i(TAG, "write " + file.getName() + " " + file.length() + " result=" + param.getResult()
                        + " wanted=" + wanted);
                    if (!Boolean.TRUE.equals(param.getResult()) || !wanted) return;
                    try {
                        apply(file);
                    } catch (Throwable error) {
                        Log.e(TAG, "composite failed", error);
                    }
                }
            }));
        Log.i(TAG, "installed");
    }

    private static void apply(File file) throws Throwable {
        // The camera writes the still to a hidden temp name (".IMG2026…") before it renames it.
        String name = file.getName().toLowerCase();
        boolean still = name.endsWith(".jpg") || name.endsWith(".jpeg") || name.startsWith(".img");
        if (!still) return;
        if (!file.isFile() || file.length() < 1_000_000) return;
        if (KEEP.exists()) keepOriginal(file);
        // The viewfinder's orientation, not the raw texture (see PopGlow.stillOverlay).
        Bitmap overlay = PopGlow.stillOverlay();
        if (overlay == null) return;

        Bitmap photo = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (photo == null) return;
        int width = photo.getWidth(), height = photo.getHeight();
        if ((long) width * height < 8_000_000L) {
            photo.recycle();
            return;
        }

        Bitmap editable = photo.isMutable() ? photo : photo.copy(Bitmap.Config.ARGB_8888, true);
        if (editable != photo) photo.recycle();
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
        float strength = PopGlow.stillStrength();
        // Scale the RGB before the add: Paint alpha saturates at 1.0, and the leak is tuned above it.
        paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[] {
            strength, 0, 0, 0, 0,
            0, strength, 0, 0, 0,
            0, 0, strength, 0, 0,
            0, 0, 0, 1, 0,
        }));
        // Follow the preview's zoom so the cover and the viewfinder keep the same band position.
        float zoom = PopGlow.zoom();
        float halfW = width * zoom / 2f, halfH = height * zoom / 2f;
        RectF target = new RectF(width / 2f - halfW, height / 2f - halfH, width / 2f + halfW, height / 2f + halfH);
        new Canvas(editable).drawBitmap(overlay, null, target, paint);
        rewriteStill(file, editable, true, QUALITY, "leak on strength " + strength);
        editable.recycle();
    }

    /**
     * Encodes {@code edited} and writes it back into {@code file}, splicing the camera's own APPn
     * segments (EXIF, XMP, ICC when {@code dropIcc} is false) and its Ultra-HDR trailer back on.
     * Used by the POP light leak.
     */
    public static void rewriteStill(File file, Bitmap edited, boolean dropIcc, String note) {
        rewriteStill(file, edited, dropIcc, QUALITY, note);
    }

    private static void rewriteStill(File file, Bitmap edited, boolean dropIcc, int quality, String note) {
        int width = edited.getWidth(), height = edited.getHeight();
        long start = System.currentTimeMillis();
        List<byte[]> appSegments;
        try {
            appSegments = readAppSegments(file, dropIcc);
        } catch (Throwable error) {
            Log.e(TAG, "app segments unreadable", error);
            return;
        }
        ByteArrayOutputStream encoded = new ByteArrayOutputStream(8 << 20);
        if (!edited.compress(Bitmap.CompressFormat.JPEG, quality, encoded)) return;
        byte[] jpeg = encoded.toByteArray();
        int body = firstBodyMarker(jpeg);
        if (body < 0) return;
        int total = 2;
        int header = 2;
        byte[] mpf = null;
        for (byte[] segment : appSegments) {
            if (mpf == null && isMpf(segment)) {
                mpf = segment;
                header = total;
            }
            total += segment.length;
        }
        int mainSize = total + (jpeg.length - body);
        // Ultra-HDR trailer: the gain-map image follows the main EOI. Re-point the MPF at it.
        Trailer trailer = Trailer.read(file);
        int trailerSize = 0;
        if (trailer != null && mpf != null && mpf.length >= 8 + trailer.entry + 32) {
            int tiff = header + 8;  // the MPF segment is written at the same place it was read from
            writeInt(mpf, 8 + trailer.entry + 4, mainSize, trailer.bigEndian);
            writeInt(mpf, 8 + trailer.entry + 24, mainSize - tiff, trailer.bigEndian);
            trailerSize = (int) (file.length() - trailer.at);
        } else {
            trailer = null;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(mainSize + Math.max(trailerSize, 0) + 1024);
        try {
            out.write(0xFF);
            out.write(0xD8);
            for (byte[] segment : appSegments) out.write(segment);
            out.write(jpeg, body, jpeg.length - body);
            if (trailer != null) copy(file, trailer.at, out);
            try (FileOutputStream stream = new FileOutputStream(file, false)) {
                out.writeTo(stream);
            }
        } catch (Throwable error) {
            Log.e(TAG, "still rewrite failed", error);
            return;
        }
        Log.i(TAG, note + " " + file.getName() + " " + width + "x" + height
            + (trailer != null ? " hdr trailer " + trailerSize : " no hdr trailer")
            + " took " + (System.currentTimeMillis() - start) + " ms");
    }

    /** Debug helper: copy the camera's untouched still so the leak composite can be compared. */
    private static void keepOriginal(File file) {
        try (java.io.InputStream in = new java.io.FileInputStream(file);
             java.io.OutputStream out = new java.io.FileOutputStream(ORIGINAL, false)) {
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            Log.i(TAG, "kept original " + ORIGINAL.length() + " bytes");
        } catch (Throwable error) {
            Log.e(TAG, "keep original failed", error);
        }
    }

    /**
     * The trailing images of the camera's still: everything after the main image's EOI (here the
     * gain-map JPEG plus this ROM's extra image). Only the position is needed — the MPF entry table
     * is patched so image 2 starts right after the re-encoded main image.
     */
    private static final class Trailer {
        final long at;
        final int entry;
        final boolean bigEndian;

        Trailer(long at, int entry, boolean bigEndian) {
            this.at = at;
            this.entry = entry;
            this.bigEndian = bigEndian;
        }

        /** @return null when the file is not an Ultra-HDR container or the trailer is not safe to keep */
        static Trailer read(File file) {
            try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
                if (in.readUnsignedByte() != 0xFF || in.readUnsignedByte() != 0xD8) return null;
                long tiff = -1;
                int entry = -1;
                boolean big = true;
                int images = -1;
                while (true) {
                    int prefix = in.read();
                    if (prefix < 0) return null;
                    if (prefix != 0xFF) continue;
                    int marker;
                    do {
                        marker = in.read();
                    } while (marker == 0xFF);
                    if (marker < 0) return null;
                    int length = (in.readUnsignedByte() << 8) | in.readUnsignedByte();
                    if (length < 2) return null;
                    long data = in.getFilePointer();
                    if (marker == 0xE2 && length >= 8) {
                        byte[] head = new byte[8];
                        in.readFully(head);
                        if (head[0] == 'M' && head[1] == 'P' && head[2] == 'F' && head[3] == 0) {
                            in.seek(data + 4);
                            byte[] header = new byte[8];
                            in.readFully(header);
                            big = header[0] == 'M' && header[1] == 'M';
                            long ifd = readU32(header, 4, big);
                            in.seek(data + 4 + ifd);
                            int count = readU16(in, big);
                            for (int k = 0; k < count; k++) {
                                byte[] e = new byte[12];
                                in.readFully(e);
                                int tag = readU16(e, 0, big);
                                long value = readU32(e, 8, big);
                                if (tag == 0xB001) images = (int) value;
                                else if (tag == 0xB002) entry = (int) value;
                            }
                            tiff = data + 4;
                        }
                    }
                    in.seek(data + length - 2);
                    if (marker == 0xDA) {
                        long mainEnd = scanToEoi(in);
                        if (mainEnd < 0 || tiff < 0 || entry < 0 || images != 2) return null;
                        if (mainEnd + 2 > in.length()) return null;
                        in.seek(mainEnd);
                        if (in.readUnsignedByte() != 0xFF || in.readUnsignedByte() != 0xD8) return null;
                        if (containsFtyp(in, mainEnd)) return null;  // a clip is already appended: leave it alone
                        return new Trailer(mainEnd, entry, big);
                    }
                }
            } catch (Throwable error) {
                Log.e(TAG, "trailer parse failed", error);
                return null;
            }
        }

        private static long scanToEoi(RandomAccessFile in) throws Throwable {
            long at = in.getFilePointer();
            byte[] buffer = new byte[1 << 16];
            int previous = -1;
            int read;
            while ((read = in.read(buffer)) > 0) {
                for (int i = 0; i < read; i++) {
                    int b = buffer[i] & 0xFF;
                    if (previous == 0xFF && b == 0xD9) return at + i + 1;
                    previous = b;
                }
                at += read;
            }
            return -1;
        }

        private static boolean containsFtyp(RandomAccessFile in, long from) throws Throwable {
            in.seek(from);
            byte[] buffer = new byte[1 << 16];
            long scanned = 0;
            int read;
            while ((read = in.read(buffer)) > 0 && scanned < (3L << 20)) {
                for (int i = 0; i + 3 < read; i++) {
                    if (buffer[i] == 'f' && buffer[i + 1] == 't' && buffer[i + 2] == 'y' && buffer[i + 3] == 'p')
                        return true;
                }
                scanned += read;
            }
            return false;
        }
    }

    private static void copy(File file, long from, ByteArrayOutputStream out) throws Throwable {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            in.seek(from);
            byte[] buffer = new byte[1 << 16];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        }
    }

    private static boolean isMpf(byte[] segment) {
        return segment.length > 12 && (segment[0] & 0xFF) == 0xFF && (segment[1] & 0xFF) == 0xE2
            && segment[4] == 'M' && segment[5] == 'P' && segment[6] == 'F' && segment[7] == 0;
    }

    private static int readU16(byte[] data, int at, boolean big) {
        int a = data[at] & 0xFF, b = data[at + 1] & 0xFF;
        return big ? (a << 8) | b : (b << 8) | a;
    }

    private static int readU16(RandomAccessFile in, boolean big) throws Throwable {
        int a = in.readUnsignedByte(), b = in.readUnsignedByte();
        return big ? (a << 8) | b : (b << 8) | a;
    }

    private static long readU32(byte[] data, int at, boolean big) {
        long v = 0;
        for (int i = 0; i < 4; i++) {
            int b = data[at + i] & 0xFF;
            if (big) v = (v << 8) | b;
            else v |= (long) b << (8 * i);
        }
        return v;
    }

    private static void writeInt(byte[] data, int at, int value, boolean big) {
        for (int i = 0; i < 4; i++) {
            int shift = big ? (3 - i) * 8 : i * 8;
            data[at + i] = (byte) (value >>> shift);
        }
    }

    /**
     * The camera's APPn/COM segments, copied verbatim so EXIF, XMP and the colour profile survive.
     * {@code dropIcc} skips the camera's ICC profile (the POP stills carry Display P3 over sRGB
     * pixels, and the rewrite must not carry that label over either).
     */
    private static List<byte[]> readAppSegments(File file, boolean dropIcc) throws Throwable {
        List<byte[]> segments = new ArrayList<>();
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            if (in.readUnsignedByte() != 0xFF || in.readUnsignedByte() != 0xD8) return segments;
            while (true) {
                int prefix = in.read();
                if (prefix < 0) break;
                if (prefix != 0xFF) continue;
                int marker;
                do {
                    marker = in.read();
                } while (marker == 0xFF);
                if (marker <= 0) break;
                if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    segments.add(new byte[] {(byte) 0xFF, (byte) marker});
                    continue;
                }
                if (marker == 0xDA) break;  // start of scan: the metadata is done
                int length = (in.readUnsignedByte() << 8) | in.readUnsignedByte();
                if (length < 2) break;
                byte[] data = new byte[length - 2];
                in.readFully(data);
                boolean keep = (marker >= 0xE0 && marker <= 0xEF) || marker == 0xFE;
                if (!keep) continue;
                // Round 55: the camera tags POP stills with Display P3 over sRGB pixels; PopColorTag
                // takes that profile off, so the rewrite must not carry it over either.
                if (dropIcc && marker == 0xE2 && isIcc(data)) continue;
                byte[] segment = new byte[4 + data.length];
                segment[0] = (byte) 0xFF;
                segment[1] = (byte) marker;
                segment[2] = (byte) (length >> 8);
                segment[3] = (byte) length;
                System.arraycopy(data, 0, segment, 4, data.length);
                segments.add(segment);
            }
        }
        return segments;
    }

    /** Whether an APPn payload is the camera's ICC profile. */
    private static boolean isIcc(byte[] payload) {
        byte[] id = "ICC_PROFILE\u0000".getBytes();
        if (payload.length < id.length) return false;
        for (int i = 0; i < id.length; i++) {
            if (payload[i] != id[i]) return false;
        }
        return true;
    }

    /** Offset of the first DQT/SOF/DHT/DRI marker, i.e. where the encoder's own tables start. */
    private static int firstBodyMarker(byte[] jpeg) {
        int i = 2;
        while (i + 3 < jpeg.length) {
            if ((jpeg[i] & 0xFF) != 0xFF) {
                i++;
                continue;
            }
            int marker = jpeg[i + 1] & 0xFF;
            if (marker >= 0xE0 && marker <= 0xEF) {
                int length = ((jpeg[i + 2] & 0xFF) << 8) | (jpeg[i + 3] & 0xFF);
                i += 2 + length;
                continue;
            }
            if (marker == 0xDB || marker == 0xC0 || marker == 0xC1 || marker == 0xC2 || marker == 0xC4) return i;
            if (marker == 0xDA) return i;
            i += 2;
        }
        return -1;
    }
}
