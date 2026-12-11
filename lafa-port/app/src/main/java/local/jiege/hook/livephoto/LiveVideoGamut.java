package local.jiege.hook.livephoto;

import android.opengl.GLES20;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

import local.jiege.hook.common.Log;

/**
 * Round 47: put the live clip's colour back into BT.2020 without losing the HDR tag.
 *
 * <p>第四十七轮的归因：实况视频有自己的一对着色器（{@code VideoEffectPipeline} 用 program 3，
 * 即 44/45 与 46/47），它们把预览纹理按 <b>BT.601</b> 转成 RGB，之后只做 HDR 变换 LUT 和 3D look
 * LUT，<b>没有任何一步把 primaries 转成 BT.2020</b>；而编码器 surface 的 dataspace 是 BT.2020，
 * 于是文件里写着 BT.2020、像素却是 sRGB/BT.709 色域 → 播放器把 709 的颜色当 2020 展开，就是“过艳”。
 *
 * <p>直接把文件的 VUI 改成 BT.709 能让颜色对上（实测绿色色度误差 0.176 → 0.022），代价是播放器
 * 不再把它当 HDR 处理。所以这里换个做法：<b>标签保持 BT.2020/HLG（真 HDR）</b>，在视频着色器的
 * 最后把像素从 BT.709 转到 BT.2020——按 HLG 曲线在线性光里转，再编回 HLG。
 *
 * <p>只改含 {@code uNeedHdrTransform} + {@code oetfHlgInv} 的片元着色器（即实况视频那两个），取景器
 * 与成片链路不受影响。marker {@code files/jiege/live_video_gamut} 控制，删掉即恢复原样。
 */
public final class LiveVideoGamut {
    private static final String TAG = "LiveVideoGamut";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File ENABLE = new File(ROOT, "live_video_gamut");
    private static final AtomicInteger PATCHED = new AtomicInteger();
    private static final AtomicInteger SEEN = new AtomicInteger();
    private static final AtomicInteger CANDIDATES = new AtomicInteger();

    /**
     * BT.709 -> BT.2020 primaries, linear light (BT.2087 / ISO 18477). Applied per channel after the
     * HLG inverse OETF, then re-encoded with the HLG OETF so the file stays a real HLG signal.
     */
    private static final String MATRIX =
        "mat3(0.6274039, 0.0690973, 0.0163914, "
            + "0.3292830, 0.9195404, 0.0880133, "
            + "0.0433131, 0.0113623, 0.8955953)";

    private LiveVideoGamut() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "live video gamut", () -> {
            XposedBridge.hookAllMethods(GLES20.class, "glShaderSource", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    if (param.args.length < 2 || !(param.args[1] instanceof String)) return;
                    try {
                        String source = (String) param.args[1];
                        SEEN.incrementAndGet();
                        if (source.contains("uNeedHdrTransform") && CANDIDATES.getAndIncrement() < 6) {
                            Log.i(TAG, "candidate shader (" + source.length() + " chars, match="
                                + isVideoShader(source) + ")");
                        }
                        if (!isVideoShader(source)) return;
                        String patched = patch(source);
                        if (patched == null) return;
                        param.args[1] = patched;
                        Log.i(TAG, "patched video shader #" + PATCHED.incrementAndGet()
                            + " (" + source.length() + " -> " + patched.length() + " chars)");
                    } catch (Throwable error) {
                        Log.e(TAG, "patch shader", error);
                    }
                }
            });
            Log.i(TAG, "installed" + (ENABLE.exists() ? " (armed)" : " (idle)"));
        });
    }

    /** The live-photo video shaders only: they carry the HDR transform and the HLG helpers. */
    private static boolean isVideoShader(String source) {
        return source.contains("uNeedHdrTransform")
            && source.contains("oetfHlgInv")
            && source.contains("vFragColor")
            && source.contains("void main()");
    }

    private static String patch(String source) {
        if (source.contains("jgsGamut")) return null;
        int end = source.lastIndexOf('}');
        if (end <= 0) return null;
        String block = "\n    // jgsGamut: BT.709 -> BT.2020 in linear light (round 47)\n"
            + "    {\n"
            + "        vec3 jgsLin = vec3(oetfHlgInv(vFragColor.r), oetfHlgInv(vFragColor.g),"
            + " oetfHlgInv(vFragColor.b));\n"
            + "        jgsLin = " + MATRIX + " * jgsLin;\n"
            + "        vFragColor.r = clamp(oetfHlg(jgsLin.r), 0.0, 1.0);\n"
            + "        vFragColor.g = clamp(oetfHlg(jgsLin.g), 0.0, 1.0);\n"
            + "        vFragColor.b = clamp(oetfHlg(jgsLin.b), 0.0, 1.0);\n"
            + "    }\n";
        return source.substring(0, end) + block + source.substring(end);
    }
}
