package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.HashSet;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * 只读探针（marker {@code files/jiege/video_decision_probe}）：专业视频的 HDR 决策输入。
 *
 * <p>为什么查这个（{@code artifacts/opengate/README.md}「片门全开 + HDR：决定性验证」）：
 * 片门全开(4096×3072) 的 HDR 像素实测更接近 BT.709（SDR）曲线，4K(3840×2160) 正常。
 * 已知 {@code func_support_hdr_transform} 在录像会话里恒为 false，而
 * {@code func_support_hdr_transform_lut} 随 {@code hl} 在 true/false 间摆动。
 *
 * <p>{@code hl} 来自 {@code gn.g.Hl()} → {@code Il()}（{@code r9/d} 决策结构），由五个输入决定：
 * <pre>
 *   vk()  → a   (r9.f.a 的第一个条件)
 *   Re()  → b
 *   h2()  → c
 *   Yj()  → d   (logvideo 档位)
 *   Vj()  → e
 * </pre>
 * 其中 {@code r9.f.a} 与 {@code r9.j.a} 会对这五个值做判定并返回 1..6 的决策号。
 * 本类把五个输入 + 决策号 + 视频尺寸一起打出来，4K 与片门全开各录一次即可对比。
 *
 * <p>只读；只 hook SDK 类与 {@code r9.*} 决策类，不在初始化阶段碰相机 App 自身的静态字段。
 */
public final class VideoDecisionProbe {
    private static final String TAG = "VideoDecisionProbe";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/video_decision_probe");
    private static final int MAX_LINES = 120;
    private static final Set<String> SEEN = new HashSet<>();
    private static int lines;

    private VideoDecisionProbe() {}

    public static void installCamera(ClassLoader loader) {
        if (!MARKER.exists()) return;

        // 1. 决策号本体：Hl() 的返回值（1..6）
        Log.guard(TAG, "gn.g.Hl", () -> XposedHelpers.findAndHookMethod(
            "gn.g", loader, "Hl", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    say("Hl", "decision=" + param.getResult()
                        + " size=" + call(param.thisObject, "i7")
                        + " fps=" + call(param.thisObject, "La"));
                }
            }));

        // 2. 五个输入：Il() 构造 r9/d 时逐个取值
        Log.guard(TAG, "gn.g.Il", () -> XposedHelpers.findAndHookMethod(
            "gn.g", loader, "Il", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object d = param.getResult();
                    if (d == null) return;
                    say("inputs", "size=" + call(param.thisObject, "i7")
                        + " vk(a)=" + call(param.thisObject, "vk")
                        + " Re(b)=" + call(param.thisObject, "Re")
                        + " h2(c)=" + call(param.thisObject, "h2")
                        + " Yj(d)=" + call(param.thisObject, "Yj")
                        + " Vj(e)=" + call(param.thisObject, "Vj")
                        + " | struct a=" + field(d, "a") + " b=" + field(d, "b")
                        + " c=" + field(d, "c") + " d=" + field(d, "d")
                        + " e=" + field(d, "e"));
                }
            }));

        // 3. 决策函数本体：r9.f.a / r9.j.a，进/出都记（含入参结构）
        for (String cls : new String[] {"r9.f", "r9.j"}) {
            Log.guard(TAG, cls + ".a", () -> {
                Class<?> type = XposedHelpers.findClass(cls, loader);
                Class<?> arg = XposedHelpers.findClass("r9.d", loader);
                XposedHelpers.findAndHookMethod(type, "a", arg, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        Object d = param.args[0];
                        say(cls + ".in", "a=" + field(d, "a") + " b=" + field(d, "b")
                            + " c=" + field(d, "c") + " d=" + field(d, "d")
                            + " e=" + field(d, "e"));
                    }
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        say(cls + ".out", "-> " + param.getResult());
                    }
                });
            });
        }

        Log.i(TAG, "installed (read only)");
    }

    private static String call(Object target, String method) {
        if (target == null) return "?";
        try {
            Object value = XposedHelpers.callMethod(target, method);
            return String.valueOf(value);
        } catch (Throwable error) {
            return "<" + error.getClass().getSimpleName() + ">";
        }
    }

    private static String field(Object target, String name) {
        if (target == null) return "?";
        try {
            return String.valueOf(XposedHelpers.getObjectField(target, name));
        } catch (Throwable error) {
            return "<" + error.getClass().getSimpleName() + ">";
        }
    }

    private static void say(String kind, String line) {
        synchronized (SEEN) {
            if (lines >= MAX_LINES) return;
            if (!SEEN.add(kind + "|" + line)) return;
            lines++;
            Log.i(TAG, kind + ": " + line);
        }
    }
}
