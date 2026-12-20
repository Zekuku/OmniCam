package local.jiege.hook.highpixel;

import android.util.Size;

import java.io.File;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * 哈苏超清 + 实况：静止图锁 1200 万（4096×3072）。
 *
 * <p>亮场景下相机有时会把静止图切到 50MP 的 HQRAW 路线（6144×8192），那条路线和 4K 实况叠在
 * 一起时输出全零封面，改配置也只能救回 12.5MP 那条。所以实况开着时把
 * {@code HighPixelMode.U9}（7.006.424；原 {@code um.s.T9}）答成 4096×3072，直接避开 50MP
 * 路线；实况关掉时不干预，50MP 照常。
 *
 * <p>只随「哈苏超清」开关生效。
 */
public final class HighPixelLiveSize {
    private static final String TAG = "HighPixelLive";
    private static final Size SIZE = new Size(4096, 3072);
    private static final String LIVE_KEY = "pref_live_photo_key";
    /** 实验：marker 存在时不锁 12MP，让相机按原逻辑选 50MP，验证 50MP 实况还能不能救。 */
    private static final File ALLOW_50M =
        new File("/data/user/0/com.oplus.camera/files/jiege/hp_allow_50m");
    /** 实验：marker 存在时强制 50MP（8192×6144），测 50MP + 实况。 */
    private static final File FORCE_50M =
        new File("/data/user/0/com.oplus.camera/files/jiege/hp_force_50m");
    /** 正式开关：模块设置「哈苏超清 → 实况也拍 50MP」（marker 可覆盖，方便实验）。 */
    private static boolean fiftyMpLive() {
        return FORCE_50M.exists()
            || Settings.get(ModuleSettings.HASSELBLAD_HP_50M_LIVE);
    }

    private static ClassLoader loader;
    private static boolean logged;
    private static Boolean cachedLive;

    private HighPixelLiveSize() {}

    public static void installCamera(ClassLoader classLoader) {
        loader = classLoader;
        Log.guard(TAG, "12MP still with live", () -> {
            // 7.006.424: the high pixel mode class is wm.d0 (symbol HighPixelMode); the
            // still-size decision method was renamed T9 -> U9. um.s is now an R8 synthetic
            // Supplier, so the old literal made hookAllMethods silently match nothing.
            Class<?> mode = Symbols.get().cls("HighPixelMode");
            XposedBridge.hookAllMethods(mode, "U9", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!Settings.get(ModuleSettings.HASSELBLAD_HP) || !liveOn()) return;
                    if (fiftyMpLive()) {
                        param.setResult(new Size(8192, 6144));
                        if (!logged) {
                            logged = true;
                            Log.i(TAG, "U9 -> 8192x6144 (50MP live)");
                        }
                        return;
                    }
                    if (ALLOW_50M.exists()) return;
                    param.setResult(SIZE);
                    if (!logged) {
                        logged = true;
                        Log.i(TAG, "U9 -> 4096x3072 (live on)");
                    }
                }
            });
            Log.i(TAG, "installed");
        });
    }

    /** 实况开关是相机的 DataManager 键，U9 决策时读一次。 */
    private static boolean liveOn() {
        try {
            Object key = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("gb.a", loader), "b", LIVE_KEY);
            Object manager = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("com.oplus.camera.data.DataManager", loader), "getInstance");
            Object value = XposedHelpers.callMethod(manager, "b", key, "off");
            return value instanceof String && "on".equals(value);
        } catch (Throwable error) {
            if (cachedLive == null) {
                cachedLive = Boolean.FALSE;
                Log.e(TAG, "live state", error);
            }
            return false;
        }
    }
}
