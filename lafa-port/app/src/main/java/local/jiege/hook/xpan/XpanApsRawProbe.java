package local.jiege.hook.xpan;

import android.graphics.ImageFormat;
import android.media.Image;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import local.jiege.hook.common.Log;

/** Samples main-camera RAW at the ImageReader-to-APS handoff. */
final class XpanApsRawProbe {
    private static final String TAG = "XpanApsRaw";
    private static final String ADAPTER = "com.oplus.ocs.camera.consumer.apsAdapter.";
    private static final File ENABLED = new File(
        "/data/user/0/com.oplus.camera/files/jiege/xpan_raw16_probe");
    private static final File COMPARE_HP = new File(
        "/data/user/0/com.oplus.camera/files/jiege/xpan_raw16_compare_hp");
    private static final File XPAN_SESSION = new File(
        "/data/user/0/com.oplus.camera/files/jiege/xpan_raw_case");
    private static final int WIDTH = 8192;
    private static final int HEIGHT = 6144;
    private static final int PATCH_SIZE = 16;

    private XpanApsRawProbe() {}

    static void install(ClassLoader loader) {
        if (!ENABLED.isFile()) {
            Log.i(TAG, "raw probe off: marker missing");
            return;
        }
        boolean compareHp = COMPARE_HP.isFile();
        Log.i(TAG, "raw probe armed compareHp=" + compareHp);
        AtomicInteger taken = new AtomicInteger();
        Log.guard(TAG, "APS raw handoff", () -> XposedHelpers.findAndHookMethod(
            ADAPTER + "APSClient", loader, "addFrameBuff", ADAPTER + "adapter.ApsCaptureParam",
            String[].class, String[].class, ADAPTER + "adapter.ApsWatermarkParam",
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (taken.get() >= 16 || param.args[0] == null) return;
                    boolean xpan = XPAN_SESSION.isFile();
                    if (!xpan && !compareHp) return;
                    try {
                        Object buffer = XposedHelpers.callMethod(param.args[0], "getImageBuffer");
                        if (buffer == null) return;
                        Image image = (Image) XposedHelpers.callMethod(buffer, "getImage");
                        if (image == null || image.getWidth() != WIDTH || image.getHeight() != HEIGHT) return;
                        if (taken.getAndIncrement() >= 16) return;
                        sample(image, xpan);
                    } catch (RuntimeException error) {
                        if (taken.getAndIncrement() < 16) Log.e(TAG, "read APS image", error);
                    }
                }
            }));
    }

    private static void sample(Image image, boolean xpan) {
        long timestamp = image.getTimestamp();
        int format = image.getFormat();
        String frame = "xpan=" + xpan + " time=" + timestamp + " format=" + format;
        if (format != ImageFormat.RAW10 && format != ImageFormat.RAW_SENSOR) {
            Log.i(TAG, frame + " unsupported layout");
            return;
        }
        Image.Plane[] planes = image.getPlanes();
        if (planes.length != 1) {
            Log.i(TAG, frame + " planes=" + planes.length);
            return;
        }
        Image.Plane plane = planes[0];
        ByteBuffer bytes = plane.getBuffer().asReadOnlyBuffer();
        int stride = plane.getRowStride();
        boolean packed = format == ImageFormat.RAW10;
        int rowBytes = packed ? WIDTH * 5 / 4 : WIDTH * 2;
        int pixelStride = plane.getPixelStride();
        Log.i(TAG, frame + " stride=" + stride + " pixelStride=" + pixelStride
            + " length=" + bytes.remaining());
        if (stride < rowBytes || (packed ? pixelStride != 0 : pixelStride != 2)
            || (HEIGHT - 1L) * stride + rowBytes > bytes.remaining()) return;

        // The 3x3 probe shares the exact 16x16, four-aligned coordinates read by HybridRaw.
        for (int gy = 0; gy < 3; gy++) {
            int py = (HEIGHT * (gy + 1) / 4) & ~3;
            for (int gx = 0; gx < 3; gx++) {
                int px = (WIDTH * (gx + 1) / 4) & ~3;
                int[] sums = new int[16];
                for (int y = 0; y < PATCH_SIZE; y++) {
                    int row = bytes.position() + (py + y) * stride;
                    for (int x = 0; x < PATCH_SIZE; x++) {
                        int column = px + x;
                        int word = packed ? raw10(bytes, row, column)
                            : (bytes.get(row + 2 * column) & 255)
                                | ((bytes.get(row + 2 * column + 1) & 255) << 8);
                        sums[(y % 4) * 4 + x % 4] += word;
                    }
                }
                Log.i(TAG, frame + " grid=" + gx + "," + gy + " sums=" + Arrays.toString(sums));
            }
        }
    }

    private static int raw10(ByteBuffer bytes, int row, int column) {
        int group = row + 5 * (column / 4);
        int lane = column % 4;
        return ((bytes.get(group + lane) & 255) << 2)
            | (((bytes.get(group + 4) & 255) >>> (2 * lane)) & 3);
    }
}
