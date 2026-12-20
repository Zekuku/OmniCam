package local.jiege.hook.livephoto;

import android.opengl.GLES20;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import local.jiege.hook.common.Log;

/**
 * Probe: which GLSL programs does the live-photo video pipeline use?
 *
 * <p>第三/四十四轮 both tried to change the clip's pixels at the shader stage and got no effect, and
 * the frame that reaches the encoder is written by {@code sh.j3} (VideoEffectPipeline) through the
 * generic GL draw helper ({@code com.oplus.camera.common.gl.x} in 7.006.120). To change its tone
 * curve we first have to know which shader it links, so this probe records:
 *
 * <ul>
 *   <li>every {@code glShaderSource} while the marker exists → {@code files/jiege/shaders/NN_*.glsl};
 *   <li>the program → shader mapping ({@code glAttachShader});
 *   <li>which program is bound inside {@code sh.j3.onDrawFrame} ({@code glUseProgram}), which is the
 *       draw that feeds the encoder.</li>
 * </ul>
 *
 * <p>Marker {@code files/jiege/live_shader_probe}. Nothing is modified, so the camera behaves exactly
 * as without it. Remove the marker (or the files) to stop.
 */
public final class LiveVideoShaderProbe {
    private static final String TAG = "LiveShader";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File ENABLE = new File(ROOT, "live_shader_probe");
    private static final File OUT = new File(ROOT, "shaders");

    private static final ConcurrentHashMap<Integer, String> SHADER_NAME = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, List<Integer>> PROGRAM_SHADERS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Boolean> USED_LOGGED = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Boolean> SOURCE_SEEN = new ConcurrentHashMap<>();
    private static final AtomicInteger COUNT = new AtomicInteger();
    private static final AtomicInteger DRAW = new AtomicInteger();
    private static final ThreadLocal<Boolean> IN_DRAW = new ThreadLocal<>();

    private LiveVideoShaderProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "shader source probe", () -> {
            XposedBridge.hookAllMethods(GLES20.class, "glShaderSource", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    if (param.args.length < 2 || !(param.args[1] instanceof String)) return;
                    try {
                        record(((Number) param.args[0]).intValue(), (String) param.args[1]);
                    } catch (Throwable error) {
                        Log.e(TAG, "record", error);
                    }
                }
            });
            XposedBridge.hookAllMethods(GLES20.class, "glAttachShader", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    try {
                        int program = ((Number) param.args[0]).intValue();
                        int shader = ((Number) param.args[1]).intValue();
                        PROGRAM_SHADERS.computeIfAbsent(program, k -> new ArrayList<>()).add(shader);
                    } catch (Throwable ignored) {
                    }
                }
            });
            XposedBridge.hookAllMethods(GLES20.class, "glUseProgram", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists() || !Boolean.TRUE.equals(IN_DRAW.get())) return;
                    try {
                        int program = ((Number) param.args[0]).intValue();
                        if (USED_LOGGED.putIfAbsent(program, Boolean.TRUE) != null) return;
                        List<Integer> shaders = PROGRAM_SHADERS.get(program);
                        StringBuilder names = new StringBuilder();
                        if (shaders != null) {
                            for (int shader : shaders) {
                                String name = SHADER_NAME.get(shader);
                                if (names.length() > 0) names.append(' ');
                                names.append(name == null ? ("shader#" + shader) : name);
                            }
                        }
                        Log.i(TAG, "video draw uses program " + program + ": " + names);
                    } catch (Throwable ignored) {
                    }
                }
            });
            Class<?> pipeline = XposedHelpers.findClass("sh.j3", classLoader);
            XposedBridge.hookAllConstructors(pipeline, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    Log.i(TAG, "VideoEffectPipeline created");
                }
            });
            XposedBridge.hookAllMethods(pipeline, "onInit", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!ENABLE.exists()) return;
                    Log.i(TAG, "VideoEffectPipeline.onInit");
                }
            });
            XposedBridge.hookAllMethods(pipeline, "onDrawFrame", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (ENABLE.exists()) {
                        IN_DRAW.set(Boolean.TRUE);
                        int n = DRAW.incrementAndGet();
                        if (n <= 3) Log.i(TAG, "onDrawFrame #" + n);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    IN_DRAW.remove();
                }
            });
            XposedBridge.hookAllMethods(pipeline, "onInit", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (ENABLE.exists()) Log.i(TAG, "onInit");
                }
            });
            Log.i(TAG, "installed" + (ENABLE.exists() ? " (armed)" : " (idle)"));
        });
    }

    private static synchronized void record(int shader, String source) {
        if (SOURCE_SEEN.putIfAbsent(source.hashCode(), Boolean.TRUE) != null) return;
        int index = COUNT.incrementAndGet();
        boolean fragment = source.contains("gl_FragColor")
            || source.contains("texture2D")
            || source.contains("precision mediump float")
            || source.contains("precision highp float");
        String name = String.format("%02d_%s.glsl", index, fragment ? "frag" : "vert");
        if (!OUT.isDirectory() && !OUT.mkdirs()) return;
        try (FileOutputStream out = new FileOutputStream(new File(OUT, name))) {
            out.write(source.getBytes("UTF-8"));
        } catch (Throwable ignored) {
            return;
        }
        SHADER_NAME.put(shader, name);
        String head = source.replace('\n', ' ').replace('\r', ' ').trim();
        if (head.length() > 110) head = head.substring(0, 110);
        Log.i(TAG, "shader " + name + " (" + source.length() + " chars) " + head);
    }
}
