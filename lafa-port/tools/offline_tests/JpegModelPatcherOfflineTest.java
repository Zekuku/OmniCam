import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import local.jiege.hook.watermark.JpegModelPatcher;

public final class JpegModelPatcherOfflineTest {
    private static final int MODEL_ENTRY = 10;
    private static final byte[] TRAILER = {(byte) 0xff, (byte) 0xd9, 42, 17};

    public static void main(String[] args) {
        for (ByteOrder order : new ByteOrder[] {ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN}) {
            byte[] original = tiff(order, "Maker Camera");
            byte[] inplace = jpeg(original);
            JpegModelPatcher.patch(inplace, 0, inplace.length, null, "AB");
            check("in-place short model", "AB", JpegModelPatcher.readModel(inplace, 0));
            check("in-place inline Model count", 3, ByteBuffer.wrap(inplace).order(order).getInt(12 + MODEL_ENTRY + 4));
            check("in-place trailer", true, hasTrailer(inplace));

            byte[] grownShort = JpegModelPatcher.grow(jpeg(original), "AB").data;
            check("grow path short model", "AB", JpegModelPatcher.readModel(grownShort, 0));
            check("grow path short size", jpeg(original).length, grownShort.length);
            check("grow path short trailer", true, hasTrailer(grownShort));

            byte[] oldInline = tiff(order, "Old");
            byte[] expandedInlineJpeg = JpegModelPatcher.grow(jpeg(oldInline), "Longer Model").data;
            check("inline JPEG grows out of line", "Longer Model", JpegModelPatcher.readModel(expandedInlineJpeg, 0));
            byte[] sameInline = JpegModelPatcher.patchExifBlock(oldInline.clone(), "New");
            check("inline EXIF stays inline", "New", JpegModelPatcher.readModel(jpeg(sameInline), 0));
            check("inline EXIF size", oldInline.length, sameInline.length);
            byte[] expandedExif = JpegModelPatcher.patchExifBlock(oldInline.clone(), "Longer Model");
            check("inline EXIF grows out of line", "Longer Model", JpegModelPatcher.readModel(jpeg(expandedExif), 0));
            byte[] shrunkExif = JpegModelPatcher.patchExifBlock(original.clone(), "New");
            check("EXIF shrinks to inline", "New", JpegModelPatcher.readModel(jpeg(shrunkExif), 0));

            byte[] exact = tiff(order, "Camera");
            byte[] fixed = jpeg(exact);
            byte[] unchanged = fixed.clone();
            JpegModelPatcher.Result result = JpegModelPatcher.patch(fixed, 0, fixed.length, null, "Seven77");
            check("fixed JPEG reports no space for the terminator", true, result.tooLong);
            check("fixed JPEG preserves its bytes without space", true, Arrays.equals(unchanged, fixed));

            byte[] afterExif = Arrays.copyOf(fixed, fixed.length + 12);
            System.arraycopy("Camera".getBytes(StandardCharsets.US_ASCII), 0, afterExif, fixed.length, 6);
            result = JpegModelPatcher.patch(afterExif, 0, afterExif.length, null, "Seven77");
            check("appended model is still patched", 1, result.appended);
            check("appended model field", "Seven77", new String(afterExif, fixed.length, 7, StandardCharsets.US_ASCII));
            check("appended patch preserves original JPEG", true, Arrays.equals(fixed, Arrays.copyOf(afterExif, fixed.length)));

            byte[] withThumbnail = tiffWithThumbnail(order, exact);
            byte[] fixedThumbnail = jpeg(withThumbnail);
            result = JpegModelPatcher.patch(fixedThumbnail, 0, fixedThumbnail.length, null, "Seven77");
            check("fixed JPEG uses its thumbnail when necessary", true, result.thumbnail);
            check("fixed JPEG replacement in thumbnail", "Seven77", JpegModelPatcher.readModel(fixedThumbnail, 0));

            byte[] badThumbnail = tiffWithThumbnail(order, exact);
            ByteBuffer.wrap(badThumbnail).order(order).putInt(exact.length + 10, Integer.MAX_VALUE);
            byte[] fixedBadThumbnail = jpeg(badThumbnail);
            unchanged = fixedBadThumbnail.clone();
            result = JpegModelPatcher.patch(fixedBadThumbnail, 0, fixedBadThumbnail.length, null, "Seven77");
            check("fixed JPEG rejects out-of-range thumbnail", true, result.tooLong);
            check("fixed JPEG with an out-of-range thumbnail preserves its bytes", true, Arrays.equals(unchanged, fixedBadThumbnail));

            byte[] grownThumbnail = JpegModelPatcher.grow(jpeg(withThumbnail), "Seven77").data;
            check("grown JPEG retains its thumbnail bytes", true, Arrays.equals(
                Arrays.copyOfRange(withThumbnail, withThumbnail.length - 16, withThumbnail.length),
                Arrays.copyOfRange(grownThumbnail, 12 + withThumbnail.length - 16, 12 + withThumbnail.length)));
            byte[] expanded = JpegModelPatcher.grow(jpeg(exact), "Seven77").data;
            check("JPEG grows for missing terminator byte", jpeg(exact).length + 8, expanded.length);
            check("JPEG stores the terminator", (byte) 0, expanded[expanded.length - TRAILER.length - 1]);
            check("JPEG exact-capacity model", "Seven77", JpegModelPatcher.readModel(expanded, 0));
            check("JPEG grown trailer", true, hasTrailer(expanded));
        }
        System.out.println("JPEG/EXIF model storage checks passed");
    }

    private static byte[] tiff(ByteOrder order, String name) {
        byte[] value = name.getBytes(StandardCharsets.US_ASCII);
        final int externalValue = 26;
        byte[] result = new byte[externalValue + (value.length + 1 > 4 ? value.length + 1 : 0)];
        ByteBuffer buffer = ByteBuffer.wrap(result).order(order);
        result[0] = result[1] = (byte) (order == ByteOrder.LITTLE_ENDIAN ? 'I' : 'M');
        buffer.putShort(2, (short) 42);
        buffer.putInt(4, 8);
        buffer.putShort(8, (short) 1);
        buffer.putShort(MODEL_ENTRY, (short) 0x0110);
        buffer.putShort(MODEL_ENTRY + 2, (short) 2);
        buffer.putInt(MODEL_ENTRY + 4, value.length + 1);
        int valueAt = MODEL_ENTRY + 8;
        if (value.length + 1 > 4) {
            buffer.putInt(valueAt, externalValue);
            valueAt = externalValue;
        }
        System.arraycopy(value, 0, result, valueAt, value.length);
        return result;
    }

    private static byte[] tiffWithThumbnail(ByteOrder order, byte[] tiff) {
        int ifd = tiff.length;
        int thumbnail = ifd + 30;
        byte[] result = Arrays.copyOf(tiff, thumbnail + 16);
        ByteBuffer buffer = ByteBuffer.wrap(result).order(order);
        buffer.putInt(MODEL_ENTRY + 12, ifd);
        buffer.putShort(ifd, (short) 2);
        buffer.putShort(ifd + 2, (short) 0x0201);
        buffer.putInt(ifd + 10, thumbnail);
        buffer.putShort(ifd + 14, (short) 0x0202);
        buffer.putInt(ifd + 22, 16);
        Arrays.fill(result, thumbnail, result.length, (byte) 13);
        return result;
    }

    private static byte[] jpeg(byte[] tiff) {
        byte[] result = new byte[12 + tiff.length + TRAILER.length];
        ByteBuffer buffer = ByteBuffer.wrap(result);
        buffer.putInt(0xffd8ffe1);
        buffer.putShort((short) (tiff.length + 8));
        buffer.put(new byte[] {'E', 'x', 'i', 'f', 0, 0});
        buffer.put(tiff);
        buffer.put(TRAILER);
        return result;
    }

    private static boolean hasTrailer(byte[] data) {
        return Arrays.equals(TRAILER, Arrays.copyOfRange(data, data.length - TRAILER.length, data.length));
    }

    private static void check(String what, Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError(what + " expected " + expected + " but got " + actual);
    }
}
