package local.jiege.hook;

import android.os.ParcelFileDescriptor;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import local.jiege.hook.common.Log;

/** Supplies the original Reno PND110 paper texture to the POP Polaroid preview on lafa. */
final class PopPolaroidPreview {
    private static final String TAG = "PopPolaroidPreview";
    private static final String FILTER_SDK =
            "com.oplus.ocs.camera.ipusdk.processunit.filter.FilterProcessUnitSDK";
    private static final String VENDOR_LAYER =
            "/odm/etc/camera/meishe_lut/polaroid-layer1.rgba";
    private static final String RESOURCE = "pop-polaroid-layer1.rgba";
    private static final int LAYER_BYTES = 480 * 360 * 4;

    private PopPolaroidPreview() {}

    static void install(ClassLoader classLoader) throws IOException {
        if (new File(VENDOR_LAYER).canRead()) return;

        XposedHelpers.findAndHookMethod(FILTER_SDK, classLoader,
                "fillRetroCameraPreviewParams", String.class, new XC_MethodHook() {
                    private ParcelFileDescriptor layer;
                    private boolean attempted;

                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (param.hasThrowable() || !"polaroid_sdr.mslut".equals(param.args[0])) {
                            return;
                        }
                        String path = layerPath();
                        if (path == null) return;

                        Object preview = XposedHelpers.getObjectField(param.thisObject, "mPreviewSDK");
                        XposedHelpers.callMethod(preview, "setEffectStringValue",
                                "Polaroid Layer1 Data Path", path);
                    }

                    private synchronized String layerPath() {
                        if (!attempted) {
                            attempted = true;
                            try {
                                layer = openLayer();
                            } catch (IOException error) {
                                Log.e(TAG, "cannot load paper texture", error);
                            }
                        }
                        return layer == null ? null : "/proc/self/fd/" + layer.getFd();
                    }
                });
    }

    private static ParcelFileDescriptor openLayer() throws IOException {
        File temp = File.createTempFile("polaroid-preview-", ".rgba",
                new File("/data/user/0/com.oplus.camera/cache"));
        ParcelFileDescriptor layer = null;
        try {
            try (InputStream input = PopPolaroidPreview.class.getClassLoader()
                    .getResourceAsStream(RESOURCE);
                    FileOutputStream output = new FileOutputStream(temp)) {
                if (input == null || input.transferTo(output) != LAYER_BYTES) {
                    throw new IOException("paper texture missing or incomplete");
                }
            }
            // The native preview opens this FD by path. Unlink the copy so it disappears when
            // the camera process exits and the hook's descriptor closes.
            layer = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY);
            Files.delete(temp.toPath());
            return layer;
        } catch (IOException error) {
            if (layer != null) layer.close();
            Files.deleteIfExists(temp.toPath());
            throw error;
        }
    }
}
