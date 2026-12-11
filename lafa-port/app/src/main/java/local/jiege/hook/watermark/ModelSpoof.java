package local.jiege.hook.watermark;

import android.content.Context;
import android.hardware.HardwareBuffer;
import android.system.Os;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModelPresets;
import local.jiege.settings.ModuleSettings;

/**
 * Model disguise in the camera: the model text of the master watermark, and the EXIF Model.
 *
 * Watermark: WatermarkProcessParameter (its members are not obfuscated) keeps the market name the
 * master watermark renders (mMarketName, and mEnMarketName for styles that ask for the English
 * name); it is replaced just before the parameter is turned into the render info. The renderer
 * also asks MarketNameInfo (symbols MarketName.*) directly, so that answers the disguise too.
 *
 * EXIF: every Java path that writes the Model tag (still photo, sticker, pano, HEIC) builds the
 * tag with OplusExifInterface.buildTag(TAG_MODEL, name), so the value is replaced there. The EXIF
 * disguise only applies while the watermark disguise is on. LensModel and the Make tag are left
 * as they are. Nothing here touches system properties, so other apps still see the real device.
 *
 * Settings are read at every use, so changes apply to the next photo.
 */
public final class ModelSpoof {
    private static final String TAG = "ModelSpoof";
    private static final String PARAMETER = "com.oplus.ocs.camera.ipuapi.process.watermark.entity.WatermarkProcessParameter";
    private static final String EXIF = "com.oplus.exif.OplusExifInterface";
    private static final String ICC = "com.oplus.camera.jni.IccProfile";
    private static final String EXIF_PARAMS = "com.oplus.camera.jni.ExifParams";

    private ModelSpoof() {}

    public static void installCamera(final ClassLoader classLoader) {
        Log.guard(TAG, "watermark model", () -> hookWatermark(classLoader));
        Log.guard(TAG, "EXIF model", () -> hookExif(classLoader));
        Log.guard(TAG, "native EXIF model", () -> hookNativeExif(classLoader));
        Log.guard(TAG, "JPEG bytes", () -> hookJpegWrite(classLoader));
        Log.guard(TAG, "HEIC EXIF model", () -> hookHeic(classLoader));
        Log.guard(TAG, "HEIC file", () -> hookHeicFile());
    }

    /** The model name of the selected preset. */
    private static String model() {
        return ModelPresets.nameFor(Settings.getString(ModuleSettings.MODEL_PRESET_ID), Settings.getString(ModuleSettings.MODEL_CUSTOM_PRESETS));
    }

    private static void hookWatermark(ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod(PARAMETER, classLoader, "covertToWatermarkYuvInfo", Context.class, boolean.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK)) return;
                String name = model();
                XposedHelpers.setObjectField(param.thisObject, "mMarketName", name);
                XposedHelpers.setObjectField(param.thisObject, "mEnMarketName", name);
                Log.i(TAG, "watermark market name " + name);
            }
        });
        // The renderer also reads the market name straight from MarketNameInfo (GR styles do), which
        // answers with the system market name.
        XC_MethodHook marketName = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK)) param.setResult(model());
            }
        };
        XposedBridge.hookMethod(Symbols.get().method("MarketName.name"), marketName);
        XposedBridge.hookMethod(Symbols.get().method("MarketName.enName"), marketName);
        Log.i(TAG, "watermark hook installed");
    }

    private static void hookExif(ClassLoader classLoader) {
        final Class<?> exif = XposedHelpers.findClass(EXIF, classLoader);
        final int tagModel = XposedHelpers.getStaticIntField(exif, "TAG_MODEL");
        XposedHelpers.findAndHookMethod(exif, "buildTag", int.class, Object.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if ((Integer) param.args[0] != tagModel) return;
                if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                param.args[1] = model();
                Log.i(TAG, "EXIF Model tag " + param.args[1]);
            }
        });
        // buildTag is tiny and compiled callers may inline it past the hook above, so the Model tag is also
        // forced right before any write of the EXIF block (writeExif / rewriteExif / forceRewriteExif).
        XC_MethodHook beforeWrite = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                try {
                    Object tag = XposedHelpers.callMethod(param.thisObject, "buildTag", tagModel, (Object) model());
                    if (tag != null) XposedHelpers.callMethod(param.thisObject, "setTag", tag);
                    Log.i(TAG, "EXIF write " + param.method.getName() + ", Model " + model() + (tag == null ? " (tag refused)" : ""));
                } catch (Throwable error) {
                    Log.e(TAG, "EXIF Model before write failed", error);
                }
            }
        };
        XposedBridge.hookAllMethods(exif, "writeExif", beforeWrite);
        XposedBridge.hookAllMethods(exif, "rewriteExif", beforeWrite);
        XposedBridge.hookAllMethods(exif, "forceRewriteExif", beforeWrite);
        Log.i(TAG, "EXIF hook installed");
    }

    /** Guards the ParcelFileDescriptor close hook from re-entering while it patches a HEIC file. */
    private static final ThreadLocal<Boolean> heicPatching = new ThreadLocal<>();
    /** Writable output descriptors duplicated at open time (the native HEIC writer closes the original). */
    private static final Map<Object, java.io.FileDescriptor> heicFds = Collections.synchronizedMap(new WeakHashMap<>());
    /** At most this many duplicated output descriptors are held (see remember). */
    private static final int MAX_REMEMBERED_FDS = 8;
    /** Streams that started a JPEG (their later chunks may hold the camera's appended data). */
    private static final Map<Object, Boolean> jpegStreams = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<Boolean> patching = new ThreadLocal<>();
    private static volatile String deviceModel;

    /**
     * The camera's JPEG files carry the model name written by native code (the HAL/APS result, not the
     * Java EXIF writer), so the bytes are patched on their way to the file: every FileOutputStream write
     * that starts a JPEG, and later writes to the same stream. The size never changes (JpegModelPatcher).
     * The hardware-buffer writer hands the bytes to native code directly; it is only logged for now.
     */
    private static void hookJpegWrite(ClassLoader classLoader) {
        XC_MethodHook write = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (patching.get() != null || !(param.args[0] instanceof byte[])) return;
                byte[] data = (byte[]) param.args[0];
                int off = param.args.length == 1 ? 0 : (Integer) param.args[1];
                int len = param.args.length == 1 ? data.length : (Integer) param.args[2];
                if (len < 64 || off < 0 || off + len > data.length) return;
                boolean start = data[off] == (byte) 0xFF && data[off + 1] == (byte) 0xD8 && data[off + 2] == (byte) 0xFF;
                if (!start && !jpegStreams.containsKey(param.thisObject)) return;
                if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                patching.set(Boolean.TRUE);
                try {
                    if (start) jpegStreams.put(param.thisObject, Boolean.TRUE);
                    JpegModelPatcher.Result result = JpegModelPatcher.patch(data, off, len, deviceModel(), model());
                    if (start || result.changed()) {
                        Log.i(TAG, "JPEG write " + len + " bytes" + (start ? " (start)" : "") + ": Model " + (result.exif ? (result.thumbnail ? "replaced (thumbnail space)" : "replaced") : result.tooLong ? "NOT replaced, name too long" : "unchanged")
                            + ", appended copies " + result.appended + ", was " + result.original);
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "JPEG patch failed", error);
                } finally {
                    patching.remove();
                }
            }
        };
        XposedHelpers.findAndHookMethod(FileOutputStream.class, "write", byte[].class, write);
        XposedHelpers.findAndHookMethod(FileOutputStream.class, "write", byte[].class, int.class, int.class, write);
        XposedHelpers.findAndHookMethod("com.oplus.camera.jni.FormatConverter", classLoader, "writeHardwareBufferToFile", HardwareBuffer.class, int.class, long.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                // The writer closes the descriptor, so keep a duplicate for after the write.
                // fromFd(int) would ADOPT the native fd: closing it later closes a number native may
                // have already closed and reused, and the patch below would pwrite another file.
                // Os.dup gives us an fd of our own; adoptFd only owns that duplicate.
                try {
                    // Os.dup owns a new fd; the native descriptor stays native's to close.
                    param.setObjectExtra("file", Os.dup(fileDescriptorOf((Integer) param.args[1])));
                } catch (Throwable error) {
                    Log.e(TAG, "hardware buffer file unavailable", error);
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                java.io.FileDescriptor file = (java.io.FileDescriptor) param.getObjectExtra("file");
                if (file == null) return;
                try {
                    if (Boolean.TRUE.equals(param.getResult())) Log.i(TAG, "hardware buffer wrote " + param.args[2] + " bytes: " + patchFile(file));
                } catch (Throwable error) {
                    Log.e(TAG, "hardware buffer file patch failed", error);
                } finally {
                    try {
                        android.system.Os.close(file);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        Log.i(TAG, "JPEG write hooks installed");
    }

    /**
     * Patches a JPEG the camera's native code has just written (the full-size result, which replaces the
     * quick snapshot) through the camera's own descriptor: the file's path is the media provider's lower
     * path, which the camera may not open again. The file is read, patched in place by JpegModelPatcher
     * and only the changed byte ranges are written back, so the file size and everything else stay as
     * they are.
     */
    /** A FileDescriptor view of a raw fd number; only for Os.dup/pread, never for close ownership. */
    private static java.io.FileDescriptor fileDescriptorOf(int fd) throws Exception {
        java.io.FileDescriptor descriptor = new java.io.FileDescriptor();
        java.lang.reflect.Field value = java.io.FileDescriptor.class.getDeclaredField("descriptor");
        value.setAccessible(true);
        value.setInt(descriptor, fd);
        return descriptor;
    }

    private static String patchFile(java.io.FileDescriptor file) throws Exception {
        long length = Os.fstat(file).st_size;
        if (length > 256L * 1024 * 1024) return "too large";
        byte[] data = new byte[(int) length];
        for (int read = 0; read < data.length; ) {
            int n = Os.pread(file, data, read, data.length - read, read);
            if (n <= 0) throw new java.io.EOFException("read " + read + " of " + data.length);
            read += n;
        }
        byte[] before = data.clone();
        String name = model();
        JpegModelPatcher.GrowResult grow = JpegModelPatcher.grow(data, name);
        if (grow != null && grow.changed()) {
            replacePhotoBytes(file, before, grow.data);
            String size = grow.grown ? ", file +" + (grow.data.length - length) + " B" : "";
            return "Model replaced (thumbnail kept" + size + "), appended copies " + grow.appended + ", was " + grow.original;
        }
        JpegModelPatcher.Result result = JpegModelPatcher.patch(data, 0, data.length, deviceModel(), name);
        if (!result.changed()) return result.tooLong ? "name too long, not replaced" : "nothing to replace, was " + result.original;
        replacePhotoBytes(file, before, data);
        return "Model " + (result.exif ? (result.thumbnail ? "replaced (thumbnail space)" : "replaced") : "unchanged") + ", appended copies " + result.appended + ", was " + result.original;
    }

    /** The device's own market name, the way the camera takes it for EXIF (for chunks without a Model tag). */
    private static String deviceModel() {
        String cached = deviceModel;
        if (cached != null) return cached;
        String value = "";
        try {
            Class<?> properties = Class.forName("android.os.SystemProperties");
            for (String key : new String[] {"ro.vendor.oplus.market.enname", "ro.vendor.oplus.market.name"}) {
                value = (String) properties.getMethod("get", String.class, String.class).invoke(null, key, "");
                if (!value.isEmpty()) break;
            }
        } catch (Throwable ignored) {
        }
        deviceModel = value;
        return value;
    }

    /**
     * The native JPEG encoder (pano / YUV paths) writes Model from ExifParams.exifModel, which the
     * camera fills with the market name, so it is replaced before the call.
     */
    private static void hookNativeExif(ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod(ICC, classLoader, "convertYuv2JpegWithExifParams",
            byte[].class, int.class, int.class, int.class, XposedHelpers.findClass(EXIF_PARAMS, classLoader), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args[4] == null || !Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                    XposedHelpers.setObjectField(param.args[4], "exifModel", model());
                    Log.i(TAG, "native JPEG exifModel " + model());
                }
            });
        Log.i(TAG, "native EXIF hook installed");
    }

    /**
     * HEIC: HeicProcessor hands the Exif block ("Exif\0\0" + TIFF, no JPEG APP1) to OplusHeifWriter, which
     * builds the HEIF container around it. A bigger block is safe here, so the name is appended after the
     * existing TIFF instead of taking the thumbnail's bytes; the writer recomputes the item length.
     */
    private static void hookHeic(ClassLoader classLoader) {
        Class<?> writer = null;
        try {
            writer = XposedHelpers.findClass("com.oplus.media.OplusHeifWriter", classLoader);
        } catch (Throwable first) {
            try {
                writer = Class.forName("com.oplus.media.OplusHeifWriter");
            } catch (Throwable ignored) {
            }
        }
        if (writer == null) {
            Log.i(TAG, "HEIC writer class not present");
            return;
        }
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                if (param.args.length < 2 || !(param.args[1] instanceof byte[])) return;
                try {
                    byte[] exif = (byte[]) param.args[1];
                    byte[] patched = JpegModelPatcher.patchExifBlock(exif, model());
                    if (patched != null) {
                        param.args[1] = patched;
                        Log.i(TAG, "HEIC EXIF Model " + model() + " (" + exif.length + " -> " + patched.length + " bytes)");
                    }
                } catch (Throwable error) {
                    Log.e(TAG, "HEIC EXIF patch failed", error);
                }
            }
        };
        int installed = 0;
        for (java.lang.reflect.Method method : writer.getDeclaredMethods()) {
            if (!"processPrimaryImage".equals(method.getName())) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length == 3 && params[0] == byte[].class && params[1] == byte[].class && params[2] == java.io.FileDescriptor.class) {
                XposedBridge.hookMethod(method, hook);
                installed++;
            }
        }
        Log.i(TAG, "HEIC hook installed (" + installed + ")");
        // The main HEIC is handed to nativeProcessHeicPhotoFrame; patch its Exif argument before the
        // native writer builds the item (the Java processPrimaryImage wrapper is not always called).
        try {
            XposedHelpers.findAndHookMethod(writer, "nativeProcessHeicPhotoFrame",
                long.class, byte[].class, byte[].class, java.io.FileDescriptor.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                        if (param.args.length < 3 || !(param.args[2] instanceof byte[])) return;
                        try {
                            byte[] exif = (byte[]) param.args[2];
                            byte[] patched = JpegModelPatcher.patchExifBlock(exif, model());
                            if (patched != null) {
                                param.args[2] = patched;
                                Log.i(TAG, "HEIC native EXIF Model " + model() + " (" + exif.length + " -> " + patched.length + " bytes)");
                            }
                        } catch (Throwable error) {
                            Log.e(TAG, "HEIC native EXIF patch failed", error);
                        }
                    }
                });
            Log.i(TAG, "HEIC native hook installed");
        } catch (Throwable error) {
            Log.i(TAG, "HEIC native hook unavailable: " + error);
        }
    }

    /**
     * The camera's main HEIC is written by native code and closes its file descriptor before Java's
     * ParcelFileDescriptor.close runs, so the descriptor is duplicated as soon as the camera opens it
     * and the finished file is patched through that duplicate at close time. JPEG outputs are left to
     * the JPEG hooks.
     */
    private static void hookHeicFile() {
        XC_MethodHook opened = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                if (param.args.length < 2 || !(param.args[1] instanceof String)) return;
                String mode = (String) param.args[1];
                if (!mode.contains("w")) return;
                Object result = param.getResult();
                if (!(result instanceof android.os.ParcelFileDescriptor)) return;
                remember((android.os.ParcelFileDescriptor) result);
            }
        };
        try {
            XposedHelpers.findAndHookMethod(android.content.ContentResolver.class, "openFileDescriptor",
                android.net.Uri.class, String.class, opened);
            Log.i(TAG, "HEIC output hook installed");
        } catch (Throwable error) {
            Log.i(TAG, "HEIC output hook unavailable: " + error);
        }
        try {
            XposedHelpers.findAndHookMethod(android.content.ContentResolver.class, "openFileDescriptor",
                android.net.Uri.class, String.class, android.os.CancellationSignal.class, opened);
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.findAndHookMethod(android.os.ParcelFileDescriptor.class, "open", java.io.File.class, int.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK) || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                    if (param.args.length < 2 || !(param.args[1] instanceof Integer)) return;
                    if (((Integer) param.args[1] & 0x20000000) == 0) return;
                    Object result = param.getResult();
                    if (result instanceof android.os.ParcelFileDescriptor) remember((android.os.ParcelFileDescriptor) result);
                }
            });
        } catch (Throwable ignored) {
        }
        XC_MethodHook close = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                java.io.FileDescriptor dup = heicFds.remove(param.thisObject);
                if (dup == null) return;
                boolean patch = false;
                try {
                    if (Boolean.TRUE.equals(heicPatching.get()) || !Settings.get(ModuleSettings.MODEL_SPOOF_WATERMARK)
                            || !Settings.get(ModuleSettings.MODEL_SPOOF_EXIF)) return;
                    patch = true;
                    heicPatching.set(Boolean.TRUE);
                    patchHeic(dup);
                } catch (Throwable error) {
                    Log.e(TAG, "HEIC file patch failed", error);
                } finally {
                    if (patch) heicPatching.remove();
                    try {
                        Os.close(dup);
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        XposedHelpers.findAndHookMethod(android.os.ParcelFileDescriptor.class, "close", close);
        Log.i(TAG, "HEIC file hook installed");
    }

    /**
     * Keeps a duplicate of a writable ParcelFileDescriptor so it survives the native close.
     *
     * <p>The map is weak-keyed: if the camera drops a descriptor without closing it, the entry
     * disappears but the duplicate fd does not — one leak per output, EMFILE in a long session.
     * Bounded so a skipped close cannot accumulate; at most this many outputs are ever in flight.
     */
    private static void remember(android.os.ParcelFileDescriptor pfd) {
        try {
            java.io.FileDescriptor fd = pfd.getFileDescriptor();
            if (fd == null || heicFds.containsKey(pfd)) return;
            synchronized (heicFds) {
                while (heicFds.size() >= MAX_REMEMBERED_FDS) {
                    java.util.Iterator<java.io.FileDescriptor> it = heicFds.values().iterator();
                    java.io.FileDescriptor oldest = it.hasNext() ? it.next() : null;
                    it.remove();
                    if (oldest != null) {
                        try {
                            Os.close(oldest);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                heicFds.put(pfd, Os.dup(fd));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void patchHeic(java.io.FileDescriptor dup) throws Exception {
        long length = Os.fstat(dup).st_size;
        if (length < 12 || length > 64L * 1024 * 1024) return;
        byte[] head = new byte[12];
        if (Os.pread(dup, head, 0, 12, 0) != 12) return;
        if (head[4] != 'f' || head[5] != 't' || head[6] != 'y' || head[7] != 'p') return;
        String brand = new String(head, 8, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
        if (!"heic".equals(brand) && !"heix".equals(brand) && !"mif1".equals(brand) && !"msf1".equals(brand)) return;
        byte[] data = new byte[(int) length];
        for (int read = 0; read < data.length; ) {
            int n = Os.pread(dup, data, read, data.length - read, read);
            if (n <= 0) return;
            read += n;
        }
        byte[] before = data.clone();
        String name = model();
        byte[] patched = HeicModelPatcher.patch(data, name);
        if (patched == null) {
            // Distinguish "no Exif item to patch" from a real failure: the JPEG path logs both.
            Log.i(TAG, "HEIC file not patched (no Exif item or unsupported layout), " + before.length + " bytes");
            return;
        }
        replacePhotoBytes(dup, before, patched);
        Log.i(TAG, "HEIC file patched " + before.length + " -> " + patched.length + " bytes, Model " + name);
    }

    /**
     * File-descriptor outputs may not have a path the camera can atomically replace.
     * Keep the original bytes until the write finishes and restore the changed range on an I/O error.
     */
    private static void replacePhotoBytes(java.io.FileDescriptor file, byte[] original, byte[] replacement) throws Exception {
        int first = 0;
        int common = Math.min(original.length, replacement.length);
        while (first < common && original[first] == replacement[first]) first++;
        int end = replacement.length;
        if (original.length == end) {
            while (end > first && original[end - 1] == replacement[end - 1]) end--;
        }
        if (first == end && original.length == replacement.length) return;
        int written = first;
        boolean resized = false;
        try {
            while (written < end) {
                int n = Os.pwrite(file, replacement, written, end - written, written);
                if (n <= 0) throw new java.io.IOException("photo write stopped at " + written);
                written += n;
            }
            if (replacement.length < original.length) {
                Os.ftruncate(file, replacement.length);
                resized = true;
            }
            Os.fsync(file);
        } catch (android.system.ErrnoException | java.io.IOException writeError) {
            try {
                int restoreEnd = resized ? original.length : Math.min(written, original.length);
                for (int offset = first; offset < restoreEnd; ) {
                    int n = Os.pwrite(file, original, offset, restoreEnd - offset, offset);
                    if (n <= 0) throw new java.io.IOException("photo rollback stopped at " + offset);
                    offset += n;
                }
                if (resized || written > original.length) Os.ftruncate(file, original.length);
                if (resized || written > first) Os.fsync(file);
            } catch (android.system.ErrnoException | java.io.IOException rollbackError) {
                writeError.addSuppressed(rollbackError);
            }
            throw writeError;
        }
    }
}
