package local.jiege.hook.mastermode;

import android.hardware.camera2.CaptureRequest;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import local.jiege.hook.common.Log;

/**
 * 只读探针（marker {@code files/jiege/video_hdr_probe}）：片门全开 + HDR 颜色为什么偏艳。
 *
 * <p>背景（{@code artifacts/opengate/README.md}「片门全开 + HDR 偏艳」）：同一机位，4K HDR 正常，
 * 片门全开(4096×3072) HDR 平均饱和度高 1.85 倍；SDR 没有这个差别；**取景器里就偏**。
 * 两段文件的色彩标签、Dolby Vision 配置逐字段相同，所以差别在「谁把什么数值送进了预览/编码」。
 *
 * <p>本类只读，做四件事：
 * <ol>
 *   <li>{@code CameraConfig} 里 HDR/色彩相关的键的实际取值（元素表见任务书 §4.2）；</li>
 *   <li>{@code BaseMode.R8(int)} 返回的预览显示 dataspace（HDR 类型 → int[] 白名单）；</li>
 *   <li>{@code getSupportFunction("func_support_hdr_transform_lut")} 这类特性门的实际结果，
 *       并附带 {@code BaseMode.u2}（该门的另一个条件）；</li>
 *   <li>录像配置 {@code Parameter} 的全量键值（按 VIDEO_SIZE 去重打一次），以及请求里
 *       色彩/传递函数/dataspace 相关的键。</li>
 * </ol>
 *
 * <p>事故教训（HANDOFF §8 60fps 一节）：模块初始化阶段**不要**读相机 App 自身类的静态字段
 * （会触发 {@code <clinit>} 把主线程锁死）。本类只在 {@code installCamera} 里挂方法钩子，
 * 所有取值都在钩子体里、相机初始化完之后才做；静态字段只碰 SDK 的 {@code UConfigureKeys}。
 */
public final class VideoHdrProbe {
    private static final String TAG = "VideoHdrProbe";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/video_hdr_probe");
    private static final int MAX_LINES = 300;
    private static final Set<String> SEEN = new HashSet<>();
    private static int lines;

    /** 任务书 §4.2 列出的可疑键 + 同族。 */
    private static final String[] PREFIXES = {
        "com.oplus.camera.preview.hdr",
        "com.oplus.camera.hdr.to.sdr",
        "com.oplus.camera.common.cap.preview.hdr",
        "com.oplus.camera.preview.8bit.hdr",
        "com.oplus.camera.hdr.transform",
        "com.oplus.camera.movie.hdr",
        "com.oplus.camera.video.hdr",
    };

    /** 录像配置里要看的键（UConfigureKeys 的静态字段名）。 */
    private static final String[] VIDEO_KEYS = {
        "VIDEO_SIZE", "VIDEO_FPS", "VIDEO_ENCODER", "VIDEO_BITRATE",
        "VIDEO_10BIT_ENABLE", "VIDEO_HLG10_MODE", "VIDEO_3HDR_MODE", "VIDEO_DATASPACE",
        "VIDEO_DOLBY_MODE", "KEY_MOVIE_HDR_ENABLE", "PREVIEW_HDR_ENABLE", "ULTRA_HDR_ENABLE",
        "KEY_HVXSHDR_ENABLE", "COLOR_MODE_SRGB",
    };

    /** 请求参数里关心的词。 */
    private static final String[] REQUEST_WORDS = {
        "color", "colorspace", "dataspace", "tonemap", "transfer", "gamut",
        "hdr", "lut", "gamma", "saturation", "range",
    };

    private static final ThreadLocal<Boolean> INSIDE = new ThreadLocal<>();
    private static final Set<String> DUMPED = new HashSet<>();
    private static Class<?> configureKeys;

    private VideoHdrProbe() {}

    public static void installCamera(ClassLoader loader) {
        if (!MARKER.exists()) return;
        installConfigKeys(loader);
        installPreviewDataspace(loader);
        installSupportFunction(loader);
        installVideoParameter(loader);
        installRequestKeys(loader);
        installEncoderFormat();
        Log.i(TAG, "installed (read only)");
    }

    /** 1. CameraConfig 里 HDR/色彩键的实际取值。 */
    private static void installConfigKeys(ClassLoader loader) {
        Log.guard(TAG, "CameraConfig.getConfigBooleanValue", () -> {
            Class<?> config = XposedHelpers.findClass("com.oplus.camera.configure.CameraConfig", loader);
            XposedHelpers.findAndHookMethod(config, "getConfigBooleanValue", String.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        noteConfig(param.args[0], param.getResult());
                    }
                });
        });
        Log.guard(TAG, "CameraConfig.d", () -> {
            Class<?> config = XposedHelpers.findClass("com.oplus.camera.configure.CameraConfig", loader);
            XposedHelpers.findAndHookMethod(config, "d", String.class, boolean.class, boolean.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        noteConfig(param.args[0], param.getResult());
                    }
                });
        });
        Log.guard(TAG, "CameraConfig.u", () -> {
            Class<?> config = XposedHelpers.findClass("com.oplus.camera.configure.CameraConfig", loader);
            XposedHelpers.findAndHookMethod(config, "u", String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    noteConfig(param.args[0], param.getResult());
                }
            });
        });
        Log.guard(TAG, "CameraConfig.l", () -> {
            Class<?> config = XposedHelpers.findClass("com.oplus.camera.configure.CameraConfig", loader);
            XposedHelpers.findAndHookMethod(config, "l", String.class, int[].class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        noteConfig(param.args[0], param.getResult());
                    }
                });
        });
    }

    /** 2. 预览显示 dataspace：0/1/4/5 = 不同的 HDR 类型，返回 int[]（dataspace 白名单）。 */
    private static void installPreviewDataspace(ClassLoader loader) {
        Log.guard(TAG, "BaseMode.R8", () -> XposedHelpers.findAndHookMethod(
            "com.oplus.camera.module.BaseMode", loader, "R8", int.class,
            new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    say("displayDataspace", "R8(" + param.args[0] + ") -> " + array(param.getResult()));
                }
            }));
        // BaseMode.wi(boolean) 是写 u2 的唯一入口；u2 又是 HDR 变换 LUT 那个门的条件之一。
        Log.guard(TAG, "BaseMode.wi", () -> XposedHelpers.findAndHookMethod(
            "com.oplus.camera.module.BaseMode", loader, "wi", boolean.class,
            new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    say("u2", "wi(" + param.args[0] + ") -> u2=" + boolField(param.thisObject)
                        + " @" + param.thisObject.getClass().getSimpleName());
                }
            }));
    }

    /** 3. HDR 变换 LUT 的特性门：谁答 true、谁答 false。 */
    private static void installSupportFunction(ClassLoader loader) {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object name = param.args.length > 0 ? param.args[0] : null;
                if (!interesting(String.valueOf(name))) return;
                if (Boolean.TRUE.equals(INSIDE.get())) return;
                INSIDE.set(Boolean.TRUE);
                try {
                    say("support", name + " -> " + param.getResult()
                        + " u2=" + boolField(param.thisObject)
                        + " hl=" + callInt(param.thisObject, "Hl")
                        + " @" + param.method.getDeclaringClass().getSimpleName());
                } finally {
                    INSIDE.set(Boolean.FALSE);
                }
            }
        };
        for (String name : new String[] {"gn.g", "fn.w0", "com.oplus.camera.module.BaseMode"}) {
            Log.guard(TAG, "getSupportFunction " + name, () -> XposedHelpers.findAndHookMethod(
                name, loader, "getSupportFunction", String.class, hook));
        }
    }

    /** 4. 录像配置 Parameter：按「尺寸 + HDR 状态」去重，整份键值打一次。 */
    private static void installVideoParameter(ClassLoader loader) {
        Log.guard(TAG, "VideoMode.updateFpsRangeByVideoType", () -> {
            Class<?> parameter = XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.parameter.Parameter", loader);
            XposedHelpers.findAndHookMethod(
                "com.oplus.ocs.camera.producer.mode.VideoMode", loader,
                "updateFpsRangeByVideoType", parameter,
                XposedHelpers.findClass(
                    "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder", loader),
                String.class, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        dumpParameter(param.args[0]);
                    }
                });
        });
        // 会话真正下发的尺寸在 ApsRequestTag 里（configure 末尾写进去），比 Parameter 更可信。
        Log.guard(TAG, "ApsRequestTag sizes", () -> {
            Class<?> tag = XposedHelpers.findClass(
                "com.oplus.ocs.camera.common.util.ApsRequestTag", loader);
            Class<?> mode = XposedHelpers.findClass(
                "com.oplus.ocs.camera.producer.mode.BaseMode", loader);
            for (java.lang.reflect.Method method : mode.getDeclaredMethods()) {
                if (!method.getReturnType().equals(tag)) continue;
                XposedHelpers.findAndHookMethod(mode, method.getName(), new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        Object value = param.getResult();
                        if (value == null) return;
                        say("tag", method.getName() + " video=" + field(value, "mOutputVideoSize")
                            + " inVideo=" + field(value, "mInputVideoSize")
                            + " preview=" + field(value, "mPreviewSize")
                            + " picture=" + field(value, "mPictureSize")
                            + " hdrTransform=" + field(value, "mbPreviewHdrTransformEnable"));
                    }
                });
            }
        });
    }

    /** 5. 请求里色彩相关的键（每帧会调，去重后只剩唯一键值对）。 */
    private static void installRequestKeys(ClassLoader loader) {
        Log.guard(TAG, "PreviewParameter$Builder.set", () -> XposedHelpers.findAndHookMethod(
            XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.parameter.PreviewParameter$Builder", loader),
            "set", CaptureRequest.Key.class, Object.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    String name = String.valueOf(param.args[0]);
                    if (!interesting(name)) return;
                    say("request", name + " = " + value(param.args[1]));
                }
            }));
        Log.guard(TAG, "Parameter.set custom", () -> XposedHelpers.findAndHookMethod(
            XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.parameter.Parameter", loader),
            "set", XposedHelpers.findClass(
                "com.oplus.ocs.camera.metadata.RequestKey", loader), Object.class,
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    String name = keyName(param.args[0]);
                    if (!interesting(name)) return;
                    say("set", name + " = " + value(param.args[1]));
                }
            }));
    }

    /** 6. 编码器交给 MediaCodec 的颜色键（标签已证实相同，这里只做闭环）。 */
    private static void installEncoderFormat() {
        Log.guard(TAG, "MediaFormat.setInteger", () -> XposedHelpers.findAndHookMethod(
            android.media.MediaFormat.class, "setInteger", String.class, int.class,
            new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    String name = String.valueOf(param.args[0]);
                    if (!interesting(name)) return;
                    say("encoder", name + " = " + param.args[1]);
                }
            }));
    }

    private static void noteConfig(Object key, Object result) {
        String name = String.valueOf(key);
        if (!interesting(name)) return;
        say("config", name + " = " + value(result));
    }

    private static void dumpParameter(Object parameter) {
        if (parameter == null) return;
        try {
            Object size = read(parameter, "VIDEO_SIZE");
            Object fps = read(parameter, "VIDEO_FPS");
            // 去重键要把 HDR 状态一起算进去：先选尺寸再开 HDR 时，两次配置必须各打一份。
            String id = size + "/" + fps
                + "/10bit=" + read(parameter, "VIDEO_10BIT_ENABLE")
                + "/hlg=" + read(parameter, "VIDEO_HLG10_MODE")
                + "/3hdr=" + read(parameter, "VIDEO_3HDR_MODE")
                + "/ds=" + read(parameter, "VIDEO_DATASPACE")
                + "/dv=" + read(parameter, "VIDEO_DOLBY_MODE")
                + "/mhdr=" + read(parameter, "KEY_MOVIE_HDR_ENABLE");
            synchronized (DUMPED) {
                if (!DUMPED.add(id)) return;
            }
            say("video", "==== " + id + " ====");
            for (String name : VIDEO_KEYS) {
                say("video", name + " = " + value(read(parameter, name)));
            }
            // 整份自定义键里带色彩/HDR 字的，一并打出来（这次没枚举过的键才能发现）
            for (Object key : list(parameter)) {
                String name = keyName(key);
                if (!interesting(name)) continue;
                if (isVideoKey(name)) continue;
                say("video", name + " = " + value(XposedHelpers.callMethod(parameter, "get", key)));
            }
        } catch (Throwable error) {
            Log.e(TAG, "dumpParameter", error);
        }
    }

    private static boolean isVideoKey(String name) {
        for (String known : VIDEO_KEYS) if (known.equals(name)) return true;
        return false;
    }

    private static List<?> list(Object parameter) {
        try {
            Object keys = XposedHelpers.callMethod(parameter, "getCustomKeys");
            if (keys instanceof List) return (List<?>) keys;
        } catch (Throwable ignored) {
            // 拿不到就只打固定键
        }
        return new ArrayList<>();
    }

    private static Object read(Object parameter, String fieldName) {
        try {
            if (configureKeys == null) {
                configureKeys = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.metadata.UConfigureKeys", parameter.getClass().getClassLoader());
            }
            Object key = XposedHelpers.getStaticObjectField(configureKeys, fieldName);
            return XposedHelpers.callMethod(parameter, "get", key);
        } catch (Throwable error) {
            return "<" + error.getClass().getSimpleName() + ">";
        }
    }

    private static String keyName(Object key) {
        if (key == null) return "null";
        try {
            return String.valueOf(XposedHelpers.callMethod(key, "getKeyName"));
        } catch (Throwable error) {
            return String.valueOf(key);
        }
    }

    private static boolean interesting(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase();
        for (String word : REQUEST_WORDS) if (lower.contains(word)) return true;
        for (String prefix : PREFIXES) if (lower.startsWith(prefix)) return true;
        return false;
    }

    private static String boolField(Object target) {
        if (target == null) return "?";
        try {
            return String.valueOf(XposedHelpers.getBooleanField(target, "u2"));
        } catch (Throwable error) {
            return "<" + error.getClass().getSimpleName() + ">";
        }
    }

    /** 读任意对象的字段（ApsRequestTag 的尺寸/标志都靠它）。 */
    private static String field(Object target, String name) {
        if (target == null) return "?";
        try {
            return String.valueOf(XposedHelpers.getObjectField(target, name));
        } catch (Throwable error) {
            return "<" + error.getClass().getSimpleName() + ">";
        }
    }

    private static String callInt(Object target, String method) {
        if (target == null) return "?";
        try {
            return String.valueOf(XposedHelpers.callMethod(target, method));
        } catch (Throwable error) {
            return "<" + error.getClass().getSimpleName() + ">";
        }
    }

    private static String value(Object item) {
        if (item == null) return "null";
        if (item instanceof int[]) return array(item);
        if (item instanceof Object[]) {
            StringBuilder text = new StringBuilder("[");
            for (Object one : (Object[]) item) text.append(value(one)).append(',');
            return text.append(']').toString();
        }
        return String.valueOf(item);
    }

    private static String array(Object item) {
        if (!(item instanceof int[])) return value(item);
        StringBuilder text = new StringBuilder("[");
        for (int one : (int[]) item) text.append(one).append(' ');
        return text.append(']').toString();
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
