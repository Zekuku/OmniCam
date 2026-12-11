package local.jiege.hook.palette;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import local.jiege.hook.common.Log;

/**
 * Palette preview gate (第 189/190 轮): keep the viewfinder identical to "palette off" while the
 * palette's 影调/饱和度 are both 0, and only join the palette LUT once a value actually moves.
 *
 * Why: with {@code com.oplus.feature.color.palette.support} on, {@code Lut3dDataManager.g(mode)}
 * answers true for common/portrait/night no matter what the panel values are, so the preview loads
 * the palette combine ({@code CombineLutHelper.init(..., "/odm/etc/camera/basictone/palette")})
 * from the first frame. That path bakes a base tone into the viewfinder: measured on the real
 * device at 0/0 the preview was darker in the shadows, brighter in the highlights and ~15% more
 * saturated than palette-off (round 189). The palette SCLut itself is an identity table at 0/0, so
 * the base look comes from the palette path, not from the values.
 *
 * Fix: hook {@code g(mode)} and answer false while tone==0 && sat==0. The normal combine still
 * builds the base LUT (filters keep working), the palette LUT is skipped, and the preview matches
 * palette-off. The values are learned from {@code gg.p.m3(tone, saturation)} (the presenter's
 * palette callback) and from {@code PalettePanelView.applyColorRecipe(...)} (the panel's saved
 * recipe). When a value is non-zero the gate opens and the app's own LUT refresh (the palette
 * update thread already posts one for every change) re-runs the init with the palette directory.
 *
 * 默认关：第 190 轮真机验证发现，跳过 palette LUT 的 init 后，面板拖动会走到未初始化的
 * LUT 更新路径，相机 native crash。因此目前只有 files/jiege/palette_gate_on 存在时才启用；
 * 需要先理清 Lut3dDataManager.init 与 palette 更新线程的生命周期，再改成默认开。
 */
public final class PalettePreviewGate {
    private static final String TAG = "PaletteGate";
    // 默认关：本轮验证发现「面板 0/0 时不开调色盘 LUT」会让调色盘更新线程在未初始化的
    // LUT 上跑，拖动数值时相机 native crash（第 190 轮，exit-info APP CRASH(NATIVE)）。
    // 在把 init/update 生命周期理清之前，只有显式放这个 marker 才启用。
    private static final File ON =
        new File("/data/user/0/com.oplus.camera/files/jiege/palette_gate_on");

    private static volatile int tone;
    private static volatile int saturation;
    private static volatile boolean known;
    private static volatile String lastDecision = "";

    private PalettePreviewGate() {}

    public static void installCamera(final ClassLoader classLoader) {
        Log.guard(TAG, "palette preview gate", () -> {
            // 1) value source: the presenter callback invoked for every panel change.
            XposedHelpers.findAndHookMethod("gg.p", classLoader, "m3", int.class, int.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        set(((Integer) param.args[0]).intValue(),
                            ((Integer) param.args[1]).intValue(), "m3");
                    }
                });

            // 2) value source: the panel's saved recipe, applied when the menu is created/opened.
            Class<?> panel = XposedHelpers.findClass(
                "com.oplus.ocs.camera.ipuapi.process.filter.palette.PalettePanelView", classLoader);
            XposedBridge.hookAllMethods(panel, "applyColorRecipe", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        int t = XposedHelpers.getIntField(param.thisObject, "mCurrentTone");
                        int s = XposedHelpers.getIntField(param.thisObject, "mCurrentSaturation");
                        set(t, s, "recipe");
                    } catch (Throwable ignored) {
                        // Field names are build-specific; the m3 source still covers live drags.
                    }
                }
            });

            // 3) the gate: skip the palette LUT init while the values are neutral.
            XposedBridge.hookAllMethods(
                XposedHelpers.findClass("com.oplus.camera.common.utils.Lut3dDataManager", classLoader),
                "g", new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!ON.isFile()) return;
                        // Default is 0/0: a fresh camera process starts on the neutral preview and the
                        // gate opens as soon as a panel value (m3 / recipe) reports a non-zero value.
                        if (tone != 0 || saturation != 0) return;
                        param.setResult(Boolean.FALSE);
                        decide("neutral mode=" + param.args[0]);
                    }
                });
            Log.i(TAG, "installed (enabled by " + ON + ")");
        });
    }

    private static void set(int t, int s, String source) {
        if (tone == t && saturation == s) return;
        tone = t;
        saturation = s;
        known = true;
        Log.i(TAG, "values tone=" + t + " sat=" + s + " from " + source);
        decide("values");
    }

    private static void decide(String why) {
        String state = (tone == 0 && saturation == 0) ? "palette-off" : "palette-on";
        if (state.equals(lastDecision)) return;
        lastDecision = state;
        Log.i(TAG, "preview -> " + state + " (" + why + ")");
    }
}
