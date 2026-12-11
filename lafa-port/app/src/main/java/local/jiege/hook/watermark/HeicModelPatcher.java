package local.jiege.hook.watermark;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Rewrites the Model of the Exif item inside a HEIF/HEIC container the camera has already written.
 * Pure Java, no Android classes.
 *
 * The camera writes the HEIC main image through native code, so the Java Exif hooks never see it.
 * The Exif item is an ISO-BMFF item located by "iinf" (item type "Exif") and "iloc"; its payload is
 * the same "Exif\0\0" + TIFF block the JPEG path uses. A longer model is appended to that item and
 * the bytes after it are shifted: every later iloc extent offset and the mdat box size are corrected,
 * the embedded thumbnail keeps its place. The file grows only by the name.
 */
public final class HeicModelPatcher {
    private HeicModelPatcher() {}


    /** Returns the patched file, or null when it has no Exif item / no Model tag. */
    public static byte[] patch(byte[] file, String name) {
        try {
            Meta meta = findMeta(file);
            if (meta == null) return null;
            int exifId = meta.exifItemId;
            if (exifId < 0) return null;
            // Do not touch a file that is still being written: every item must be inside it.
            for (Loc each : meta.locations) {
                for (int i = 0; i < each.offsets.length; i++) {
                    if (each.construction == 0 && each.base + each.offsets[i] + each.lengths[i] > file.length) return null;
                }
            }
            Loc loc = meta.exifLocation(exifId);
            if (loc == null || loc.construction != 0 || loc.offsets.length != 1) return null;
            int itemOffset = loc.base + loc.offsets[0];
            int itemLength = loc.lengths[0];
            if (itemOffset < 0 || itemLength <= 0 || itemOffset + itemLength > file.length) return null;
            byte[] item = Arrays.copyOfRange(file, itemOffset, itemOffset + itemLength);
            byte[] before = item.clone();
            byte[] patched = JpegModelPatcher.patchExifBlock(item, name);
            if (patched == null) return null;
            if (patched.length == itemLength) {
                if (Arrays.equals(patched, before)) return null;
                System.arraycopy(patched, 0, file, itemOffset, itemLength);
                return file;
            }
            int extra = patched.length - itemLength;
            if (extra <= 0) return null;
            byte[] grown = new byte[file.length + extra];
            System.arraycopy(file, 0, grown, 0, itemOffset);
            System.arraycopy(patched, 0, grown, itemOffset, patched.length);
            System.arraycopy(file, itemOffset + itemLength, grown, itemOffset + patched.length, file.length - itemOffset - itemLength);
            // Every later iloc extent moves by extra; the Exif item gets the extra bytes.
            for (Loc each : meta.locations) {
                for (int i = 0; i < each.offsets.length; i++) {
                    int offset = each.base + each.offsets[i];
                    int field = each.offsetFields[i];
                    if (each.itemId == exifId) {
                        put(grown, each.lengthFields[i], each.lengthSizes[i], each.lengths[i] + extra);
                    } else if (each.construction == 0 && offset >= itemOffset + itemLength) {
                        put(grown, field, each.offsetSizes[i], each.offsets[i] + extra);
                    }
                }
            }
            // The mdat box that holds the item grows with it.
            for (Box box : topLevel(file)) {
                if (!"mdat".equals(box.type)) continue;
                if (itemOffset >= box.start && itemOffset < box.start + box.size) {
                    if (box.header == 16) put(grown, box.start + 8, 8, box.size + extra);
                    else put(grown, box.start, 4, box.size + extra);
                    break;
                }
            }
            return grown;
        } catch (Throwable error) {
            return null;
        }
    }

    private static void put(byte[] data, int at, int size, int value) {
        for (int i = size - 1; i >= 0; i--) {
            data[at + i] = (byte) value;
            value >>>= 8;
        }
    }

    private static int read(byte[] data, int at, int size) {
        int value = 0;
        for (int i = 0; i < size; i++) value = (value << 8) | (data[at + i] & 0xFF);
        return value;
    }

    private static final class Box {
        final String type;
        final int start;
        final int size;
        final int header;
        final int body;

        Box(String type, int start, int size, int header) {
            this.type = type;
            this.start = start;
            this.size = size;
            this.header = header;
            this.body = start + header;
        }

        int end() {
            return start + size;
        }
    }

    private static List<Box> topLevel(byte[] data) {
        List<Box> boxes = new ArrayList<>();
        int at = 0;
        while (at + 8 <= data.length) {
            long size = read(data, at, 4) & 0xFFFFFFFFL;
            String type = new String(data, at + 4, 4, StandardCharsets.ISO_8859_1);
            int header = 8;
            if (size == 1) {
                if (at + 16 > data.length) break;
                size = ((long) read(data, at + 8, 4) << 32) | (read(data, at + 12, 4) & 0xFFFFFFFFL);
                header = 16;
            } else if (size == 0) {
                size = data.length - at;
            }
            if (size < header || at + size > data.length) break;
            boxes.add(new Box(type, at, (int) size, header));
            at += (int) size;
        }
        return boxes;
    }

    private static final class Loc {
        int itemId;
        int construction;
        int base;
        int[] offsets = new int[0];
        int[] lengths = new int[0];
        int[] offsetFields = new int[0];
        int[] lengthFields = new int[0];
        int[] offsetSizes = new int[0];
        int[] lengthSizes = new int[0];
    }

    private static final class Meta {
        int exifItemId = -1;
        final List<Loc> locations = new ArrayList<>();

        Loc exifLocation(int id) {
            for (Loc loc : locations) if (loc.itemId == id) return loc;
            return null;
        }
    }

    private static Meta findMeta(byte[] data) {
        for (Box top : topLevel(data)) {
            if (!"meta".equals(top.type)) continue;
            Meta meta = new Meta();
            for (Box child : children(data, top.body + 4, top.end())) {
                if ("iinf".equals(child.type)) {
                    parseIinf(data, child, meta);
                } else if ("iloc".equals(child.type)) {
                    parseIloc(data, child, meta);
                }
            }
            return meta;
        }
        return null;
    }

    private static List<Box> children(byte[] data, int start, int end) {
        List<Box> boxes = new ArrayList<>();
        int at = start;
        while (at + 8 <= end) {
            long size = read(data, at, 4) & 0xFFFFFFFFL;
            String type = new String(data, at + 4, 4, StandardCharsets.ISO_8859_1);
            int header = 8;
            if (size == 1) {
                if (at + 16 > end) break;
                size = ((long) read(data, at + 8, 4) << 32) | (read(data, at + 12, 4) & 0xFFFFFFFFL);
                header = 16;
            } else if (size == 0) {
                size = end - at;
            }
            if (size < header || at + size > end) break;
            boxes.add(new Box(type, at, (int) size, header));
            at += (int) size;
        }
        return boxes;
    }

    private static void parseIinf(byte[] data, Box iinf, Meta meta) {
        int version = data[iinf.body] & 0xFF;
        int at = iinf.body + 4;
        int count = read(data, at, version == 0 ? 2 : 4);
        at += version == 0 ? 2 : 4;
        for (int i = 0; i < count && at + 8 <= iinf.end(); i++) {
            long size = read(data, at, 4) & 0xFFFFFFFFL;
            String type = new String(data, at + 4, 4, StandardCharsets.ISO_8859_1);
            if (!"infe".equals(type) || size < 12 || at + size > iinf.end()) break;
            int infVersion = data[at + 8] & 0xFF;
            if (infVersion == 2) {
                int id = read(data, at + 12, 2);
                String itemType = new String(data, at + 16, 4, StandardCharsets.ISO_8859_1);
                if ("Exif".equals(itemType)) meta.exifItemId = id;
            } else if (infVersion == 3) {
                int id = read(data, at + 12, 4);
                String itemType = new String(data, at + 18, 4, StandardCharsets.ISO_8859_1);
                if ("Exif".equals(itemType)) meta.exifItemId = id;
            }
            at += (int) size;
        }
    }

    private static void parseIloc(byte[] data, Box iloc, Meta meta) {
        int version = data[iloc.body] & 0xFF;
        int at = iloc.body + 4;
        int first = data[at++] & 0xFF;
        int offsetSize = (first >> 4) & 0xF;
        int lengthSize = first & 0xF;
        int second = data[at++] & 0xFF;
        int baseSize = (second >> 4) & 0xF;
        int indexSize = version == 0 ? 0 : second & 0xF;
        int count = read(data, at, version == 2 ? 4 : 2);
        at += version == 2 ? 4 : 2;
        for (int i = 0; i < count; i++) {
            Loc loc = new Loc();
            loc.itemId = read(data, at, version == 2 ? 4 : 2);
            at += version == 2 ? 4 : 2;
            if (version == 1 || version == 2) {
                loc.construction = read(data, at, 2) & 0xF;
                at += 2;
            }
            at += 2; // data reference index
            loc.base = baseSize == 0 ? 0 : read(data, at, baseSize);
            at += baseSize;
            int extents = read(data, at, 2);
            at += 2;
            loc.offsets = new int[extents];
            loc.lengths = new int[extents];
            loc.offsetFields = new int[extents];
            loc.lengthFields = new int[extents];
            loc.offsetSizes = new int[extents];
            loc.lengthSizes = new int[extents];
            for (int e = 0; e < extents; e++) {
                loc.offsetFields[e] = at;
                loc.offsetSizes[e] = offsetSize;
                loc.offsets[e] = read(data, at, offsetSize);
                at += offsetSize;
                loc.lengthFields[e] = at;
                loc.lengthSizes[e] = lengthSize;
                loc.lengths[e] = read(data, at, lengthSize);
                at += lengthSize;
                if (indexSize > 0) at += indexSize;
            }
            meta.locations.add(loc);
        }
    }
}
