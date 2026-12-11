package local.jiege.hook.watermark;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Rewrites the model name in JPEG bytes the camera has already encoded (its native code writes the
 * name, so Java cannot set it beforehand). Pure Java, no Android classes.
 *
 * The name is replaced in place and the data never changes size: the camera's photos are multi-picture
 * files (main picture, gain map, appended camera data) whose offset tables would all be wrong if the
 * leading Exif segment grew. Two places carry the name:
 *
 *   the IFD0 Model tag of the leading Exif APP1 segment: a name that fits the old value, including its
 *   terminating zero, is written in place and the tag count follows. A longer one
 *   takes the embedded thumbnail's bytes instead (the thumbnail pointers are cleared, the file size
 *   stays the same);
 *   the camera's appended data, where the name sits in a zero-padded field: outside the Exif
 *   segment, a zero-terminated copy of the old name is replaced while the name fits in the old name plus the
 *   zero padding behind it.
 */
public final class JpegModelPatcher {
    private static final int TAG_MODEL = 0x0110;
    private static final int TYPE_ASCII = 2;

    private JpegModelPatcher() {}

    /** What {@link #patch} did. */
    public static final class Result {
        public boolean exif;
        /** The name did not fit the Model tag, so it took the embedded thumbnail's space. */
        public boolean thumbnail;
        public int appended;
        public boolean tooLong;
        public String original;

        public boolean changed() {
            return exif || appended > 0;
        }
    }

    /** What {@link #grow} did. */
    public static final class GrowResult {
        /** The patched bytes: the same array for an in-place write, a longer one after growing APP1. */
        public byte[] data;
        public boolean exif;
        public boolean grown;
        public int appended;
        public String original;

        public boolean changed() {
            return exif || appended > 0;
        }
    }

    /** The Model tag of the leading Exif segment of {@code data[base..]}, or null. */
    public static String readModel(byte[] data, int base) {
        return readModel(Tiff.find(data, base));
    }

    private static String readModel(Tiff tiff) {
        if (tiff == null) return null;
        int entry = tiff.modelEntry();
        if (entry < 0) return null;
        int count = tiff.buffer.getInt(entry + 4);
        int valueAt = tiff.modelValueAt(entry, count);
        if (valueAt < 0) return null;
        int end = valueAt;
        while (end < valueAt + count && tiff.buffer.get(end) != 0) end++;
        byte[] bytes = new byte[end - valueAt];
        for (int i = 0; i < bytes.length; i++) bytes[i] = tiff.buffer.get(valueAt + i);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Replaces the model in {@code data[base..base+length)} in place. {@code fallbackOriginal} is the
     * name to look for when the region has no readable Model tag (a chunk of a file that does not start
     * at the JPEG header); it may be null.
     */
    public static Result patch(byte[] data, int base, int length, String fallbackOriginal, String name) {
        Result result = new Result();
        byte[] value = name.getBytes(StandardCharsets.UTF_8);
        Tiff tiff = Tiff.find(data, base);
        String found = readModel(tiff);
        String original = found != null && !found.isEmpty() ? found : fallbackOriginal;
        result.original = original;
        if (original == null || original.isEmpty() || original.equals(name)) return result;
        if (found != null && !found.isEmpty()) {
            switch (patchModelTag(data, tiff, value)) {
                case 1: result.exif = true; break;
                case 2: result.exif = true; result.thumbnail = true; break;
                case -1: result.tooLong = true; break;
                default: break;
            }
        }
        int appendedAt = tiff == null ? base : tiff.start + tiff.length;
        result.appended = patchAppended(data, appendedAt, base + length - appendedAt,
            original.getBytes(StandardCharsets.UTF_8), value);
        return result;
    }

    /**
     * The full-file path: replaces the Model tag and, when the name does not fit the old value, grows
     * the Exif APP1 segment by the name (and its zero) instead of taking the thumbnail's space. The
     * embedded thumbnail stays; the file grows by that many bytes and the multi-picture entry of the
     * main image is corrected accordingly. Returns null when the file has no readable Model tag.
     */
    public static GrowResult grow(byte[] jpeg, String name) {
        Tiff tiff = Tiff.find(jpeg, 0);
        if (tiff == null) return null;
        String found = readModel(tiff);
        if (found == null || found.isEmpty() || found.equals(name)) return null;
        int entry = tiff.modelEntry();
        if (entry < 0) return null;
        byte[] value = name.getBytes(StandardCharsets.UTF_8);
        int oldCount = tiff.buffer.getInt(entry + 4);
        int oldValueAt = tiff.modelValueAt(entry, oldCount);
        if (oldValueAt < 0) return null;
        GrowResult result = new GrowResult();
        result.original = found;
        byte[] data = jpeg;
        if (value.length < 4) {
            tiff.putInlineModel(entry, value);
            if (oldCount > 4) Arrays.fill(data, oldValueAt, oldValueAt + oldCount, (byte) 0);
        } else if (value.length < oldCount && oldCount > 4) {
            Arrays.fill(data, oldValueAt, oldValueAt + oldCount, (byte) 0);
            System.arraycopy(value, 0, data, oldValueAt, value.length);
            tiff.buffer.putInt(entry + 4, value.length + 1);
        } else {
            // Insert at the end of the Exif APP1: the thumbnail stays where it is and the new value
            // simply follows it. Every later segment moves by the same amount; the MPF main-image
            // size is the only size field that has to follow.
            int segmentLength = ((jpeg[4] & 0xFF) << 8) | (jpeg[5] & 0xFF);
            int insertAt = 4 + segmentLength;
            int extra = value.length + 1;
            if (insertAt < 12 || insertAt > jpeg.length || segmentLength + extra > 0xFFFF) return null;
            data = new byte[jpeg.length + extra];
            System.arraycopy(jpeg, 0, data, 0, insertAt);
            System.arraycopy(value, 0, data, insertAt, value.length);
            data[insertAt + value.length] = 0;
            System.arraycopy(jpeg, insertAt, data, insertAt + extra, jpeg.length - insertAt);
            int newLength = segmentLength + extra;
            data[4] = (byte) (newLength >> 8);
            data[5] = (byte) newLength;
            ByteBuffer b = ByteBuffer.wrap(data).order(tiff.buffer.order());
            b.putInt(entry + 4, value.length + 1);
            b.putInt(entry + 8, insertAt - tiff.start);
            if (oldCount > 4) Arrays.fill(data, oldValueAt, oldValueAt + oldCount, (byte) 0);
            updateMpfMainSize(data, extra);
            result.grown = true;
        }
        result.exif = true;
        result.data = data;
        int appendedAt = tiff.start + tiff.length + (data.length - jpeg.length);
        result.appended = patchAppended(data, appendedAt, data.length - appendedAt,
            found.getBytes(StandardCharsets.UTF_8), value);
        return result;
    }

    /**
     * Patches the Model of a raw Exif block: the HEIF Exif item ("Exif\0\0" + TIFF, or a four-byte
     * offset + "Exif\0\0" + TIFF) or a bare TIFF block. Returns the block (a new, longer array when the
     * name did not fit) or null when there is no Model tag. The thumbnail is never touched: a longer
     * name is appended after the existing TIFF data.
     */
    public static byte[] patchExifBlock(byte[] exif, String name) {
        int tiffStart = tiffStartOf(exif);
        if (tiffStart < 0) return null;
        Tiff tiff = Tiff.at(exif, tiffStart, exif.length - tiffStart);
        if (tiff == null) return null;
        int entry = tiff.modelEntry();
        if (entry < 0) return null;
        String found = readModel(tiff);
        if (found != null && found.equals(name)) return exif;
        byte[] value = name.getBytes(StandardCharsets.UTF_8);
        int oldCount = tiff.buffer.getInt(entry + 4);
        int oldValueAt = tiff.modelValueAt(entry, oldCount);
        if (oldValueAt < 0) return null;
        if (value.length < 4) {
            tiff.putInlineModel(entry, value);
            if (oldCount > 4) Arrays.fill(exif, oldValueAt, oldValueAt + oldCount, (byte) 0);
            return exif;
        }
        if (oldCount > 4 && value.length < oldCount) {
            Arrays.fill(exif, oldValueAt, oldValueAt + oldCount, (byte) 0);
            System.arraycopy(value, 0, exif, oldValueAt, value.length);
            tiff.buffer.putInt(entry + 4, value.length + 1);
            return exif;
        }
        byte[] grown = Arrays.copyOf(exif, exif.length + value.length + 1);
        System.arraycopy(value, 0, grown, exif.length, value.length);
        grown[exif.length + value.length] = 0;
        ByteBuffer b = ByteBuffer.wrap(grown).order(tiff.buffer.order());
        b.putInt(entry + 4, value.length + 1);
        b.putInt(entry + 8, exif.length - tiffStart);
        if (oldCount > 4) Arrays.fill(grown, oldValueAt, oldValueAt + oldCount, (byte) 0);
        return grown;
    }

    /** TIFF start inside a raw Exif block: 0, after "Exif\0\0", or after the HEIF four-byte offset. */
    private static int tiffStartOf(byte[] d) {
        if (d == null || d.length < 8) return -1;
        if (d[0] == 0 && d[1] == 0 && d[2] == 0 && d[3] > 0 && d.length >= 10
                && d[4] == 'E' && d[5] == 'x' && d[6] == 'i' && d[7] == 'f' && d[8] == 0 && d[9] == 0) {
            int start = 4 + (d[3] & 0xFF);
            if (start + 8 <= d.length && (d[start] == 'M' || d[start] == 'I')) return start;
        }
        if (d.length >= 6 && d[0] == 'E' && d[1] == 'x' && d[2] == 'i' && d[3] == 'f' && d[4] == 0 && d[5] == 0) return 6;
        if (d[0] == 'M' && d[1] == 'M') return 0;
        if (d[0] == 'I' && d[1] == 'I') return 0;
        return -1;
    }

    /** Adds {@code extra} to the MPF main-image (entry 0) size after the Exif segment grew. */
    private static void updateMpfMainSize(byte[] data, int extra) {
        for (int i = 0; i + 12 < data.length; i++) {
            if ((data[i] & 0xFF) != 0xFF || (data[i + 1] & 0xFF) != 0xE2) continue;
            int segmentLength = ((data[i + 2] & 0xFF) << 8) | (data[i + 3] & 0xFF);
            int payload = i + 4;
            if (segmentLength < 12 || payload + 12 > data.length) continue;
            if (data[payload] != 'M' || data[payload + 1] != 'P' || data[payload + 2] != 'F' || data[payload + 3] != 0) continue;
            int tiffStart = payload + 4;
            ByteOrder order = data[tiffStart] == 'M' && data[tiffStart + 1] == 'M' ? ByteOrder.BIG_ENDIAN
                : data[tiffStart] == 'I' && data[tiffStart + 1] == 'I' ? ByteOrder.LITTLE_ENDIAN : null;
            if (order == null) return;
            ByteBuffer b = ByteBuffer.wrap(data).order(order);
            int ifd = tiffStart + b.getInt(tiffStart + 4);
            if (ifd < tiffStart || ifd + 2 > data.length) return;
            int entries = b.getShort(ifd) & 0xFFFF;
            for (int k = 0; k < entries; k++) {
                int entry = ifd + 2 + 12 * k;
                if (entry + 12 > data.length) return;
                if ((b.getShort(entry) & 0xFFFF) == 0xB002) {
                    int entriesAt = tiffStart + b.getInt(entry + 8);
                    if (entriesAt + 8 <= data.length) {
                        int sizeAt = entriesAt + 4;
                        b.putInt(sizeAt, b.getInt(sizeAt) + extra);
                    }
                    return;
                }
            }
            return;
        }
    }

    /**
     * 1 replaced in the tag, 2 replaced in the embedded thumbnail's space (the thumbnail is dropped),
     * 0 nothing to do, -1 the name does not fit and there is no thumbnail to take the space from.
     */
    private static int patchModelTag(byte[] data, Tiff tiff, byte[] value) {
        int entry = tiff.modelEntry();
        if (entry < 0) return 0;
        ByteBuffer b = tiff.buffer;
        int oldCount = b.getInt(entry + 4);
        int valueAt = tiff.modelValueAt(entry, oldCount);
        if (valueAt < 0) return 0;
        if (value.length < 4) {
            tiff.putInlineModel(entry, value);
            if (oldCount > 4) Arrays.fill(data, valueAt, valueAt + oldCount, (byte) 0);
            return 1;
        }
        if (value.length >= oldCount) return patchWithThumbnail(data, tiff, entry, valueAt, oldCount, value);
        Arrays.fill(data, valueAt, valueAt + oldCount, (byte) 0);
        System.arraycopy(value, 0, data, valueAt, value.length);
        b.putInt(entry + 4, value.length + 1);
        return 1;
    }

    /**
     * A model longer than the camera's own name does not fit the Model tag, and the Exif segment is
     * sized exactly (growing it would move the multi-picture offset tables), so the name goes into the
     * embedded thumbnail's bytes instead: IFD1's thumbnail pointers are cleared (the gallery builds its
     * own thumbnails; the file keeps its size and every other tag) and the Model tag is pointed there.
     * Returns 2 when it worked.
     */
    private static int patchWithThumbnail(byte[] data, Tiff tiff, int modelEntry, int oldValueAt, int oldCount, byte[] value) {
        int ifd1 = tiff.ifd1();
        if (ifd1 < 0) return -1;
        int count = tiff.entryCount(ifd1);
        if (count <= 0) return -1;
        int thumbAt = -1;
        int thumbLength = -1;
        int offsetEntry = -1;
        int lengthEntry = -1;
        for (int i = 0; i < count; i++) {
            int entry = ifd1 + 2 + 12 * i;
            if (entry + 12 > tiff.start + tiff.length) return -1;
            int tag = tiff.buffer.getShort(entry) & 0xFFFF;
            if (tag == 0x0201) {
                thumbAt = tiff.buffer.getInt(entry + 8);
                offsetEntry = entry;
            } else if (tag == 0x0202) {
                thumbLength = tiff.buffer.getInt(entry + 8);
                lengthEntry = entry;
            }
        }
        if (thumbAt < 0 || thumbLength < value.length + 1 || offsetEntry < 0 || lengthEntry < 0) return -1;
        // The name must sit inside the Exif segment and after the IFD tables it would otherwise overwrite.
        if (thumbAt > tiff.length - thumbLength) return -1;
        int thumbAbs = tiff.start + thumbAt;
        if (thumbAbs < ifd1 + 2 + 12 * count + 4) return -1;
        if (thumbAbs < oldValueAt + oldCount && thumbAbs + value.length + 1 > oldValueAt) return -1;
        // The thumbnail is dropped: both pointers go to zero, so readers do not see its broken start.
        tiff.buffer.putInt(offsetEntry + 8, 0);
        tiff.buffer.putInt(lengthEntry + 8, 0);
        Arrays.fill(data, oldValueAt, oldValueAt + oldCount, (byte) 0);
        System.arraycopy(value, 0, data, thumbAbs, value.length);
        data[thumbAbs + value.length] = 0;
        tiff.buffer.putInt(modelEntry + 4, value.length + 1);
        tiff.buffer.putInt(modelEntry + 8, thumbAt);
        return 2;
    }

    /** Zero-terminated copies of the old name in the region, replaced in place; returns how many. */
    private static int patchAppended(byte[] data, int base, int length, byte[] old, byte[] value) {
        int end = Math.min(data.length, base + length);
        int replaced = 0;
        for (int at = base; at + old.length < end; at++) {
            if (data[at] != old[0] || data[at + old.length] != 0 || !regionEquals(data, at, old)) continue;
            int zeros = 0;
            while (at + old.length + zeros < end && data[at + old.length + zeros] == 0) zeros++;
            if (value.length + 1 > old.length + zeros) continue;
            Arrays.fill(data, at, at + old.length, (byte) 0);
            System.arraycopy(value, 0, data, at, value.length);
            replaced++;
            at += old.length;
        }
        return replaced;
    }

    private static boolean regionEquals(byte[] data, int at, byte[] what) {
        for (int i = 1; i < what.length; i++) {
            if (data[at + i] != what[i]) return false;
        }
        return true;
    }

    /** The leading Exif APP1 segment as a TIFF block. */
    private static final class Tiff {
        final ByteBuffer buffer;
        final int start;
        final int length;

        private Tiff(ByteBuffer buffer, int start, int length) {
            this.buffer = buffer;
            this.start = start;
            this.length = length;
        }

        static Tiff find(byte[] data, int base) {
            if (base < 0 || data.length < base + 20) return null;
            if ((data[base] & 0xFF) != 0xFF || (data[base + 1] & 0xFF) != 0xD8 || (data[base + 2] & 0xFF) != 0xFF || (data[base + 3] & 0xFF) != 0xE1) return null;
            int segmentLength = ((data[base + 4] & 0xFF) << 8) | (data[base + 5] & 0xFF);
            if (data[base + 6] != 'E' || data[base + 7] != 'x' || data[base + 8] != 'i' || data[base + 9] != 'f' || data[base + 10] != 0 || data[base + 11] != 0) return null;
            return at(data, base + 12, segmentLength - 8);
        }

        /** A TIFF block that starts at {@code start} (the HEIF Exif item, or the JPEG APP1 payload). */
        static Tiff at(byte[] data, int start, int length) {
            if (data == null || start < 0 || length < 8 || start + length > data.length) return null;
            ByteOrder order = data[start] == 'M' && data[start + 1] == 'M' ? ByteOrder.BIG_ENDIAN
                : data[start] == 'I' && data[start + 1] == 'I' ? ByteOrder.LITTLE_ENDIAN : null;
            if (order == null) return null;
            return new Tiff(ByteBuffer.wrap(data).order(order), start, length);
        }

        /** Absolute position of the IFD0 Model entry (ASCII), or -1. */
        int modelEntry() {
            int ifd = ifd0();
            if (ifd < 0) return -1;
            int entries = buffer.getShort(ifd) & 0xFFFF;
            for (int i = 0; i < entries; i++) {
                int entry = ifd + 2 + 12 * i;
                if (entry + 12 > start + length) return -1;
                if ((buffer.getShort(entry) & 0xFFFF) == TAG_MODEL && (buffer.getShort(entry + 2) & 0xFFFF) == TYPE_ASCII) return entry;
            }
            return -1;
        }

        int modelValueAt(int entry, int count) {
            if (count < 1) return -1;
            if (count <= 4) return entry + 8;
            int offset = buffer.getInt(entry + 8);
            if (offset < 8 || offset > length - count) return -1;
            return start + offset;
        }

        void putInlineModel(int entry, byte[] value) {
            buffer.putInt(entry + 4, value.length + 1);
            buffer.putInt(entry + 8, 0);
            System.arraycopy(value, 0, buffer.array(), entry + 8, value.length);
        }

        /** Absolute position of IFD0, or -1. */
        int ifd0() {
            int ifd = start + buffer.getInt(start + 4);
            if (ifd < start || ifd + 2 > start + length) return -1;
            return ifd;
        }

        /** Absolute position of IFD1 (the thumbnail directory), or -1. */
        int ifd1() {
            int ifd = ifd0();
            if (ifd < 0) return -1;
            int entries = buffer.getShort(ifd) & 0xFFFF;
            int next = ifd + 2 + 12 * entries;
            if (next + 4 > start + length) return -1;
            int offset = buffer.getInt(next);
            if (offset <= 0) return -1;
            int absolute = start + offset;
            if (absolute < start || absolute + 2 > start + length) return -1;
            return absolute;
        }

        /** Entry count of an IFD at an absolute position. */
        int entryCount(int ifd) {
            if (ifd < start || ifd + 2 > start + length) return -1;
            int entries = buffer.getShort(ifd) & 0xFFFF;
            if (ifd + 2 + 12 * entries > start + length) return -1;
            return entries;
        }
    }
}
