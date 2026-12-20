package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;
import local.jiege.hook.common.Log;

/**
 * 大师预览的 LUT 编码域：补上照片模式在 3D LUT 之前那一步「HDR 变换」。
 *
 * <p>证据链（{@code artifacts/master-mode-reverse/master-mode.md} §3.5）：
 * <ul>
 *   <li>预览的 3D LUT（64³ 大师表 + SC/CWCM/ODT 融合后的组合表）由 GL 着色器
 *       {@code render_3dlut_texture_fragment_shader} 应用；</li>
 *   <li>该着色器在套表之前有一段 {@code if (uNeedHdrTransform) { 每通道查 1024 宽的 1D 表 }}，
 *       即「把 SDR 编码的预览像素换成 HLG 码值」，因为 64³ 大师表是按 HLG/HDR 域设计的；</li>
 *   <li>这条 1D 曲线来自 {@code IEffectProcessor.getHdrTransformData()}（实现类 {@code zf.u}，
 *       内部取 {@code wg.g.j()}）；照片模式有，大师模式返回 null；</li>
 *   <li>所以大师预览是「把 SDR 当 HLG 喂给大师表」，中位亮度被抬到 178–185（成片 118）。</li>
 * </ul>
 *
 * <p>本类做两件事，全部由 marker {@code files/jiege/master_hdr_force} 门控（默认关）：
 * <ol>
 *   <li>记录照片模式真正注入的那条 1024 点曲线（写 {@code files/jiege/hdr_curve.bin}）；</li>
 *   <li>大师模式里 {@code getHdrTransformData()} 返回 null 时，把同一条曲线补回去。</li>
 * </ol>
 * 另带一个只读探针：把上传给 GL 的组合 3D 表的关键采样写日志（marker {@code master_lut_dump}
 * 时再整表落盘），用来核对「组合表到底长什么样」。
 */
public final class MasterHdrDomain {
    private static final String TAG = "MasterHdrDomain";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File MARKER = new File(ROOT, "master_hdr_force");
    private static final File CURVE_FILE = new File(ROOT, "hdr_curve.bin");
    private static final File DUMP_MARKER = new File(ROOT, "master_lut_dump");
    /** 着色器里 {@code color.rgb * 1023.0} → 1024 宽的 1D 纹理。 */
    private static final int CURVE_SIZE = 1024;

    private static volatile float[] curve;
    private static volatile boolean injected;
    private static volatile boolean noCurveLogged;
    private static volatile Object cachedData;

    private MasterHdrDomain() {}

    public static void installCamera(ClassLoader classLoader) {
        // 1) 只读探针 + 曲线记录：gl.q.q(true, curve) 是「把 1D 曲线交给渲染器」的最后一步。
        //    7.006.424：真正的渲染器从 com.oplus.camera.common.gl.o 搬到 ...gl.q（同名 gl.o 已是
        //    2 方法的小诱饵类），p -> q、v -> w。
        Log.guard(TAG, "preview hdr curve probe", () -> {
            Class<?> gl = XposedHelpers.findClassIfExists("com.oplus.camera.common.gl.q", classLoader);
            if (gl == null) return;
            try {
                XposedHelpers.findAndHookMethod(gl, "q", boolean.class, float[].class,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args.length < 2) return;
                            if (!Boolean.TRUE.equals(param.args[0])) return;
                            if (!(param.args[1] instanceof float[])) return;
                            remember((float[]) param.args[1], "gl.q");
                        }
                    });
            } catch (Throwable error) {
                Log.e(TAG, "hook gl.q", error);
            }
            // 组合 3D 表上传：记录 lutSize / 表长 / 灰阶采样（用于核对编码域）。
            try {
                XposedHelpers.findAndHookMethod(gl, "w", float[].class, int.class, boolean.class,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args.length < 3) return;
                            if (!(param.args[0] instanceof float[])) return;
                            float[] lut = (float[]) param.args[0];
                            int size = param.args[1] instanceof Integer ? (Integer) param.args[1] : 0;
                            boolean enable = Boolean.TRUE.equals(param.args[2]);
                            sampleLut(lut, size, enable);
                        }
                    });
            } catch (Throwable error) {
                Log.e(TAG, "hook gl.w", error);
            }
        });

        // 2) 补曲线：zf.u.getHdrTransformData() 是 bo.g.e 决定要不要开 uNeedHdrTransform 的地方。
        Log.guard(TAG, "hdr transform data", () -> {
            // 7.006.424: zf.u -> cg.p, p9.c -> t9.c; getHdrTransformData keeps its name and now
            // returns t9.c (same ([F[F) constructor / a() accessor).
            Class<?> impl = XposedHelpers.findClassIfExists("cg.p", classLoader);
            if (impl == null) {
                Log.i(TAG, "cg.p not found");
                return;
            }
            Class<?> data = XposedHelpers.findClassIfExists("t9.c", classLoader);
            try {
                XposedHelpers.findAndHookMethod(impl, "getHdrTransformData", new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        Object result = param.getResult();
                        if (result != null) {
                            Object array = readArray(result);
                            if (array instanceof float[]) remember((float[]) array, "getHdrTransformData");
                            cachedData = result;
                            return;
                        }
                        if (!MARKER.exists() || data == null) return;
                        float[] c = curve != null ? curve : loadCurve();
                        if (c == null) {
                            if (!noCurveLogged) {
                                noCurveLogged = true;
                                Log.i(TAG, "no SDR->HLG curve available yet (open photo mode once)");
                            }
                            return;
                        }
                        try {
                            Object patched = XposedHelpers.newInstance(data,
                                new Class<?>[] {float[].class, float[].class},
                                c, cachedData == null ? null : readArray(cachedData));
                            param.setResult(patched);
                            if (!injected) {
                                injected = true;
                                Log.i(TAG, String.format(Locale.US,
                                    "FORCE HdrTransformData injected, %d points, c[0.25]=%.3f "
                                        + "c[0.41]=%.3f c[0.50]=%.3f c[1.0]=%.3f",
                                    c.length, at(c, 0.25f), at(c, 0.41f), at(c, 0.5f), at(c, 1f)));
                            }
                        } catch (Throwable error) {
                            Log.e(TAG, "inject HdrTransformData", error);
                        }
                    }
                });
            } catch (Throwable error) {
                Log.e(TAG, "hook getHdrTransformData", error);
            }
        });
    }

    /** 记下照片模式注入的曲线；只在 marker 在场时落盘，收工删掉即可。 */
    private static synchronized void remember(float[] data, String from) {
        if (data.length < CURVE_SIZE) return;
        float[] copy = new float[CURVE_SIZE];
        System.arraycopy(data, 0, copy, 0, CURVE_SIZE);
        boolean changed = curve == null || !same(curve, copy);
        curve = copy;
        if (changed) {
            Log.i(TAG, String.format(Locale.US,
                "%s curve len=%d c[0]=%.3f c[0.25]=%.3f c[0.41]=%.3f c[0.50]=%.3f c[0.75]=%.3f c[1.0]=%.3f",
                from, data.length, at(copy, 0f), at(copy, 0.25f), at(copy, 0.41f),
                at(copy, 0.5f), at(copy, 0.75f), at(copy, 1f)));
            saveCurve(copy);
        }
    }

    private static void saveCurve(float[] data) {
        if (!MARKER.exists()) return;
        try (FileOutputStream out = new FileOutputStream(CURVE_FILE)) {
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(data.length * 4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (float value : data) buffer.putFloat(value);
            out.write(buffer.array());
        } catch (Throwable error) {
            Log.e(TAG, "save curve", error);
        }
    }

    private static float[] loadCurve() {
        if (!MARKER.exists() || !CURVE_FILE.isFile()) return null;
        long size = CURVE_FILE.length();
        if (size != CURVE_SIZE * 4L) return null;
        try {
            byte[] raw = new byte[(int) size];
            try (java.io.FileInputStream in = new java.io.FileInputStream(CURVE_FILE)) {
                int read = 0;
                while (read < raw.length) {
                    int n = in.read(raw, read, raw.length - read);
                    if (n <= 0) break;
                    read += n;
                }
            }
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(raw)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            float[] data = new float[CURVE_SIZE];
            for (int i = 0; i < data.length; i++) data[i] = buffer.getFloat();
            curve = data;
            Log.i(TAG, "curve loaded from " + CURVE_FILE.getName());
            return data;
        } catch (Throwable error) {
            Log.e(TAG, "load curve", error);
            return null;
        }
    }

    private static Object readArray(Object data) {
        try {
            return XposedHelpers.callMethod(data, "a");
        } catch (Throwable error) {
            return null;
        }
    }

    private static final java.util.Set<String> lutSeen =
        java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /** 组合 3D LUT 的只读采样：灰阶 0/0.10/0.25/0.41/0.50/0.75/1.0，外加整表落盘。 */
    private static void sampleLut(float[] lut, int size, boolean enable) {
        if (size <= 1) return;
        String key = "v" + lut.length + "@" + size + (enable ? "+" : "-");
        if (!lutSeen.add(key)) return;
        StringBuilder sb = new StringBuilder("LUT ").append(lut.length)
            .append(" floats, size=").append(size).append(", enable=").append(enable).append(" gray:");
        float[] points = {0f, 0.10f, 0.25f, 0.41f, 0.50f, 0.75f, 1.0f};
        for (float p : points) {
            sb.append(' ').append(p).append("->");
            try {
                int index = Math.round(p * (size - 1));
                int base = 3 * ((index * size + index) * size + index);
                sb.append(String.format(Locale.US, "%.3f", lut[base]));
            } catch (Throwable ignored) {
                sb.append("?");
            }
        }
        Log.i(TAG, sb.toString());
        if (!DUMP_MARKER.exists()) return;
        try (FileOutputStream out = new FileOutputStream(new File(ROOT, "lut_" + lut.length + "_" + size + ".bin"))) {
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(lut.length * 4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (float value : lut) buffer.putFloat(value);
            out.write(buffer.array());
            Log.i(TAG, "LUT dumped, " + lut.length + " floats");
        } catch (Throwable error) {
            Log.e(TAG, "dump lut", error);
        }
    }

    private static float at(float[] data, float position) {
        int index = Math.round(position * (data.length - 1));
        return data[Math.max(0, Math.min(data.length - 1, index))];
    }

    private static boolean same(float[] a, float[] b) {
        for (int i = 0; i < a.length; i++) {
            if (Math.abs(a[i] - b[i]) > 1e-6f) return false;
        }
        return true;
    }
}
