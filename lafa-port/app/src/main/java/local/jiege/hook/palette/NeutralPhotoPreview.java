package local.jiege.hook.palette;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Uses the measured 0/0 reset table for the matching stock BasicTone preview.
 *
 * <p>第 203/204 轮：普通照片和哈苏超清进模式时按原厂 0/0 规则建出的预览表（694d6982）
 * 比调色盘重置后的同一张 0/0 表（a64c96c4）偏暖；实测取景吃的就是这张表，所以在纹理上传前
 * 把表换成重置表。第 272 轮 XPAN 也报同样的偏暖：真机日志里 XPAN 进模式建出的仍是
 * {@code mode=xpan type=1 camera=2 hash=694d6982}，与第 198 轮普通照片那张完全一样，
 * 于是把 xpan 一并纳入替换。
 *
 * <p>只换整表哈希精确等于 694d6982 的 64³ 表；调色盘值非 0、滤镜和其他模式都不会命中。
 * {@code files/jiege/neutral_photo_preview_off} 可整条关掉（含 XPAN）。
 */
public final class NeutralPhotoPreview {
    private static final String TAG = "NeutralPhotoPreview";
    private static final int SIZE = 64;
    private static final int COUNT = SIZE * SIZE * SIZE * 3;
    private static final int STOCK_HASH = 0x694d6982;
    private static final int RESET_HASH = 0xa64c96c4;
    private static final File OFF = new File("/data/user/0/com.oplus.camera/files/jiege/neutral_photo_preview_off");
    /** Modes measured to build the warm stock table on entry (第 198 / 204 / 272 轮). */
    private static final Set<String> MODES = Collections.unmodifiableSet(
        new HashSet<>(Arrays.asList("common", "highPixel", "xpan")));

    private NeutralPhotoPreview() {}

    public static void install(ClassLoader loader) {
        if (OFF.isFile()) return;
        Log.guard(TAG, "photo preview", () -> {
            // 7.006.424 names: renderer com.oplus.camera.common.gl.q, texture
            // com.oplus.camera.common.gl.t0 (field "o" keeps its name and now has type t0);
            // texture upload t0.H, draw A0(gl.c), renderer table upload w([FIZ).
            // Impersonating gl.* classes with the pre-OTA simple names are decoys (2 methods /
            // lambda only), so keep the fully qualified names above.
            // Lut3dDataManager fields: mode R, type O, camera Q ($b.a unchanged).
            Class<?> renderer = XposedHelpers.findClass("com.oplus.camera.common.gl.q", loader);
            Class<?> texture = XposedHelpers.findClass("com.oplus.camera.common.gl.t0", loader);
            Class<?> manager = XposedHelpers.findClass("com.oplus.camera.common.utils.Lut3dDataManager", loader);
            Class<?> holder = XposedHelpers.findClass(manager.getName() + "$b", loader);
            Field singleton = XposedHelpers.findField(holder, "a");
            Field mode = XposedHelpers.findField(manager, "R");
            Field type = XposedHelpers.findField(manager, "O");
            Field camera = XposedHelpers.findField(manager, "Q");
            Field lutTexture = XposedHelpers.findField(renderer, "o");
            ThreadLocal<Object> drawing = new ThreadLocal<>();
            final float[] reset = loadResetTable();
            XC_MethodHook swap = new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws IllegalAccessException {
                    Object state = singleton.get(null);
                    if (state == null || type.getInt(state) != 1 || camera.getInt(state) != 2) return;
                    Object captureMode = mode.get(state);
                    if (!MODES.contains(captureMode)) return;

                    if (param.args.length == 3) {
                        if (!Boolean.TRUE.equals(param.args[2]) || !Integer.valueOf(SIZE).equals(param.args[1])) return;
                    } else {
                        Object canvas = drawing.get();
                        if (canvas == null || lutTexture.get(canvas) != param.thisObject) return;
                    }
                    float[] table = (float[]) param.args[0];
                    if (table != null && table.length == COUNT && Arrays.hashCode(table) == STOCK_HASH) {
                        param.args[0] = reset;
                    }
                }
            };
            XposedHelpers.findAndHookMethod(renderer, "w", float[].class, int.class, boolean.class, swap);
            XposedHelpers.findAndHookMethod(texture, "H", float[].class, swap);
            XposedHelpers.findAndHookMethod(renderer, "A0", "com.oplus.camera.common.gl.c", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    param.setObjectExtra(TAG, drawing.get());
                    drawing.set(param.thisObject);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object previous = param.getObjectExtra(TAG);
                    if (previous == null) drawing.remove();
                    else drawing.set(previous);
                }
            });
            Log.i(TAG, "installed for common, highPixel and xpan BasicTone preview");
        });
    }

    private static float[] loadResetTable() throws IOException {
        String name = "assets/neutral_photo_preview.f32le";
        try (ZipFile apk = new ZipFile(Symbols.modulePath())) {
            java.util.zip.ZipEntry entry = apk.getEntry(name);
            if (entry == null) throw new IOException("missing " + name);
            try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(apk.getInputStream(entry)))) {
                float[] table = new float[COUNT];
                for (int i = 0; i < COUNT; i++) {
                    table[i] = Float.intBitsToFloat(Integer.reverseBytes(in.readInt()));
                }
                if (in.read() != -1 || Arrays.hashCode(table) != RESET_HASH) {
                    throw new IOException("unexpected reset texture payload");
                }
                return table;
            }
        }
    }
}
