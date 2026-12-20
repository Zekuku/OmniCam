package local.jiege.hook.gr;

import java.io.File;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * GR's own style panel (gr_style_layout) instead of the master effect bar.
 *
 * <p>{@code nf.q.H2} (openBasicEffectMenu) decides which panel to build before it looks at the
 * mode: when {@code com.oplus.feature.effect.style.support} is true it builds the master panel
 * (layout {@code master_style_layout}, the master effect bar), and only when the tag is false does
 * it reach the GR branch and build the GR panel (layout {@code gr_style_layout}, the GR filter
 * types and image settings).
 * {@link local.jiege.hook.mastermode.MasterModeUnlock} turns that vendor tag on for the master
 * mode; the tag is global, so on the stock GR mode the style button opened the master bar.
 *
 * <p>H2 also reuses the panel cached in field {@code k} without rebuilding, so a panel built in
 * one mode followed the presenter into the other. The presenter is per activity, not per mode.
 *
 * <p>{@code GrModeHooks} already carries both guards for the GR port, but the port only runs
 * outside lafa; lafa keeps the stock GR mode, so the guards are installed here: answer false for
 * the style tag while H2 runs in GR, and release a cached panel of another mode on the way in.
 *
 * <p>Marker {@code files/jiege/gr_style_panel_off} restores the old behaviour without uninstalling.
 */
public final class GrStylePanelGuard {
    private static final String TAG = "RicohGrPort";
    private static final String STYLE_SUPPORT = "com.oplus.feature.effect.style.support";
    private static final String CAMERA_CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/gr_style_panel_off");

    private GrStylePanelGuard() {}

    public static void installCamera(final ClassLoader classLoader) {
        if (OFF.exists()) {
            Log.i(TAG, "GR style panel guard off (marker)");
            return;
        }
        final Symbols symbols = Symbols.get();
        final ThreadLocal<Boolean> inGrMenu = new ThreadLocal<>();
        Log.guard(TAG, "GR style panel", () -> {
            XposedHelpers.findAndHookMethod(symbols.cls("CaptureParams"), "H2", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    if (!"gr".equals(symbols.get("FeaturePresenter.modeName", param.thisObject))) return;
                    Object panel = symbols.get("CaptureParams.panel", param.thisObject);
                    if (panel != null && !symbols.cls("GrChips").isInstance(panel)) {
                        // A panel built in another mode; drop it so H2 builds the GR one.
                        symbols.call("CaptureParams.releasePanel", param.thisObject);
                    }
                    inGrMenu.set(Boolean.TRUE);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    inGrMenu.remove();
                    try {
                        Object panel = symbols.get("CaptureParams.panel", param.thisObject);
                        Log.i(TAG, "GR style panel " + (panel == null ? "null" : panel.getClass().getName()));
                    } catch (Throwable error) {
                        Log.e(TAG, "GR style panel read", error);
                    }
                }
            });
            // H2 checks the tag before the GR branch; in GR answer it as the stock build would.
            XposedHelpers.findAndHookMethod(CAMERA_CONFIG, classLoader, "getConfigBooleanValue",
                String.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!Boolean.TRUE.equals(inGrMenu.get())) return;
                        if (STYLE_SUPPORT.equals(param.args[0])) param.setResult(Boolean.FALSE);
                    }
                });
            // One cached panel is shared by every mode; release it when switching into GR or
            // master so the next H2 builds that mode's own panel.
            XposedBridge.hookMethod(symbols.method("CaptureParams.onModeSwitch"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object stage = param.args[0];
                        Object value = stage == null ? null : symbols.get("ModeSwitchStage.stage", stage);
                        if (!(value instanceof Integer) || (Integer) value != 2) return;
                        Object target = symbols.get("ModeSwitchStage.toMode", stage);
                        if (!"gr".equals(target) && !"professional".equals(target)) return;
                        if (symbols.get("CaptureParams.panel", param.thisObject) != null) {
                            symbols.call("CaptureParams.releasePanel", param.thisObject);
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "release panel on switch", error);
                    }
                }
            });
            Log.i(TAG, "GR style panel guard installed");
        });
    }
}
