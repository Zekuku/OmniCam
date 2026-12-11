package local.jiege.hook.palette;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import de.robv.android.xposed.XposedBridge;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Preview LUT refresh on mode change (第 191 轮).
 *
 * Symptom: entering 哈苏超清 from another mode shows a stale/over-contrasty viewfinder; opening
 * the palette, moving a value and pressing 重置 (00/00) makes the preview correct again.
 *
 * Cause: {@code Lut3dDataManager.f(type, camera, mode)} caches the basic-tone environment on the
 * (type, camera) pair only (fields M/O) and returns early when they match; the mode name is not
 * part of the key. Switching between two modes that resolve to the same (type, camera) therefore
 * keeps the previous mode's LUT until something forces a re-init — the palette update path does,
 * which is why 滑两下 + 重置 fixes it.
 *
 * Fix: when the mode string changes, clear the cached pair so f() rebuilds the LUT for the new
 * mode. Per-instance last mode is tracked in a weak map; a marker files/jiege/lut_mode_refresh_off
 * disables the hook without a rebuild.
 */
public final class PreviewLutModeRefresh {
    private static final String TAG = "LutModeRefresh";
    // 第 196 轮：默认关。实测这个 hook（无论只失效缓存还是强制重跑 init）都会让哈苏超清取景
    // 出现暖/冷反复跳变，而原厂只是进模式后收敛一次。先把我们自己从链路里摘出去，
    // 等原生侧确认真正的暖色来源后再决定是否需要它。
    private static final File ON =
        new File("/data/user/0/com.oplus.camera/files/jiege/lut_mode_refresh_on");
    private static final Map<Object, String> LAST =
        Collections.synchronizedMap(new WeakHashMap<Object, String>());
    private static final Map<Object, String> LAST_MODE =
        Collections.synchronizedMap(new WeakHashMap<Object, String>());
    private static final ThreadLocal<Boolean> REFRESHING = new ThreadLocal<Boolean>();
    private static volatile Object manager;
    private static volatile int lastType = Integer.MIN_VALUE;
    private static volatile int lastCamera = Integer.MIN_VALUE;

    private PreviewLutModeRefresh() {}

    public static void installCamera(final ClassLoader classLoader) {
        Log.guard(TAG, "mode refresh", () -> {
            XposedHelpers.findAndHookMethod(
                "com.oplus.camera.common.utils.Lut3dDataManager", classLoader,
                "f", int.class, int.class, String.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        // 记住这次初始化的实例与 (type, camera)：换模式后用它来重跑 init。
                        manager = param.thisObject;
                        lastType = ((Integer) param.args[0]).intValue();
                        lastCamera = ((Integer) param.args[1]).intValue();
                        if (!ON.isFile()) return;
                        Object self = param.thisObject;
                        String mode = (String) param.args[2];
                        String last = LAST.get(self);
                        if (mode == null || mode.equals(last)) return;
                        LAST.put(self, mode);
                        try {
                            int type = XposedHelpers.getIntField(self, "M");
                            int camera = XposedHelpers.getIntField(self, "O");
                            XposedHelpers.setIntField(self, "M", Integer.MIN_VALUE);
                            XposedHelpers.setIntField(self, "O", Integer.MIN_VALUE);
                            Log.i(TAG, "mode " + last + " -> " + mode
                                + " (cache " + type + "/" + camera + " cleared)");
                        } catch (Throwable error) {
                            Log.e(TAG, "clear cache failed", error);
                        }
                    }
                });
            // Java-side LUT cache: Lut3d caches the loaded table by index; switching modes must
            // invalidate it or the previous mode's table is reused (same trick as GrLmtRedirect).
            final ThreadLocal<String> changedMode = new ThreadLocal<String>();
            final Symbols symbols = Symbols.get();
            XposedBridge.hookMethod(symbols.method("Lut3d.load"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ON.isFile()) return;
                    Object self = param.thisObject;
                    Object mode = param.args.length > 2 ? param.args[2] : null;
                    String name = mode instanceof String ? (String) mode : null;
                    if (name == null) return;
                    // 每次 load 都让 Lut3d 的缓存失效：换模式后 load 可能被调用多次（含同名的后续调用），
                    // 只按名字变化去失效会漏掉真正沿用旧表的那一次（第 191 轮实测：按上次名字判断仍会残留旧 LUT）。
                    try {
                        symbols.set("Lut3d.index", self, Integer.valueOf(-1));
                        synchronized (LAST_MODE) {
                            String last = LAST_MODE.get(self);
                            if (!name.equals(last)) {
                                LAST_MODE.put(self, name);
                                Log.i(TAG, "Lut3d invalidate mode " + last + " -> " + name);
                            }
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "Lut3d invalidate failed", error);
                    }
                    changedMode.set(name);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    // 第 196 轮实测：在这里强制调用 f() 重算，会让哈苏超清的取景在"暖/冷"两态之间
                    // 反复跳变（R/B 1.06↔1.26 连续多帧）。原始行为只是进模式后 3–4 秒内收敛一次。
                    // 因此只保留 Lut3d 缓存失效，不再主动重跑初始化。
                    String mode = changedMode.get();
                    changedMode.remove();
                    if (mode == null) return;
                    REFRESHING.remove();
                }
            });
            Log.i(TAG, "installed");
        });
    }
}
