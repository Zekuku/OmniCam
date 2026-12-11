package local.jiege.hook.mastermode;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import java.io.File;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Reconnects the stock professional preset pager (ig.h). All views, swipes, preset-to-filter
 * mapping, page animations and lifecycle cleanup remain the camera's own.
 *
 * The professional feature table must contain feature.filter before camera startup. Resolve its
 * presenter from the current Activity's FeatureManager on every open: a presenter cached from
 * photo/POP/GR has its own mode and filter list even when its listener reports professional.
 *
 * On this ROM the entry opens CaptureParams.E2 directly, bypassing the normal pager setup.
 * Complete that setup with FilterPresenter.L3 after E2. The stock B3/C3 paging transaction then
 * calls p1(mappedFilter), but without the palette p1 does not select i3's ordinary-filter branch.
 * Scope the ordinary-filter flags to p1 and restore them afterwards. That transaction already
 * applies the filter, so save its index without a second DataManager notification: the original
 * notification produced repeated selection callbacks on this ROM (round 62).
 */
public final class MasterFilterStrip {
    private static final String TAG = "MasterStrip";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File OFF = new File(ROOT, "master_filter_strip_off");
    private static final String MASTER = "professional";
    private static final String FILTER = "com.oplus.camera.feature.filter";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean errorLogged;

    private MasterFilterStrip() {}

    public static void installCamera(ClassLoader loader) {
        // Share the existing effect-menu feature gate; no diagnostic marker is needed.
        if (OFF.exists() || !new File(ROOT, "master_effect_menu").exists()
                || !new File(ROOT, "master_style_ui").exists()) return;
        final ThreadLocal<Integer> applying = new ThreadLocal<>();
        Log.guard(TAG, "preset filter transaction", () -> {
            Class<?> beans = XposedHelpers.findClass("fg.e", loader);
            XposedBridge.hookAllMethods(beans, "x", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (applying.get() != null && MASTER.equals(p.args[0])) {
                        // fg.e.x(mode, listener, index, notify): persist, without reapplying it.
                        p.args[3] = false;
                    }
                }
            });
            XposedHelpers.findAndHookMethod("gg.p", loader, "p1", int.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    if (!MASTER.equals(XposedHelpers.callMethod(p.thisObject, "getCameraMode"))) return;
                    Integer depth = applying.get();
                    applying.set(depth == null ? 1 : depth + 1);
                    p.setObjectExtra("masterStrip.flags", new boolean[]{
                        XposedHelpers.getBooleanField(p.thisObject, "z"),
                        XposedHelpers.getBooleanField(p.thisObject, "A"),
                        XposedHelpers.getBooleanField(p.thisObject, "B")});
                    XposedHelpers.setBooleanField(p.thisObject, "z", true);
                    XposedHelpers.setBooleanField(p.thisObject, "A", false);
                    XposedHelpers.setBooleanField(p.thisObject, "B", false);
                }

                @Override protected void afterHookedMethod(MethodHookParam p) {
                    Object saved = p.getObjectExtra("masterStrip.flags");
                    if (!(saved instanceof boolean[])) return;
                    boolean[] flags = (boolean[]) saved;
                    try {
                        XposedHelpers.setBooleanField(p.thisObject, "z", flags[0]);
                        XposedHelpers.setBooleanField(p.thisObject, "A", flags[1]);
                        XposedHelpers.setBooleanField(p.thisObject, "B", flags[2]);
                    } finally {
                        Integer depth = applying.get();
                        if (depth == null || depth <= 1) applying.remove();
                        else applying.set(depth - 1);
                    }
                }
            });
        });
        Log.guard(TAG, "stock pager entry", () -> {
            Class<?> params = Symbols.get().cls("CaptureParams");
            XposedHelpers.findAndHookMethod(params, "E2", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable()) return;
                    // Finish E2 before the pager changes the camera's view hierarchy.
                    MAIN.post(MasterFilterStrip::showCurrentPager);
                }
            });
        });
    }

    private static void showCurrentPager() {
        Activity activity = MasterEffectMenuProbe.currentActivity();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            Object manager = Symbols.get().call("FeatureManager.of", null, activity);
            Object filter = XposedHelpers.callMethod(manager, "a", FILTER);
            if (filter == null || !MASTER.equals(XposedHelpers.callMethod(filter, "getCameraMode"))) return;
            // Query the live listener as well: ignore a pending callback after switching modes.
            if (!MASTER.equals(XposedHelpers.callMethod(filter, "getCurrentModeName"))) return;
            Object pager = XposedHelpers.getObjectField(filter, "R0");
            if (pager != null && !Boolean.TRUE.equals(XposedHelpers.callMethod(pager, "h"))) {
                XposedHelpers.callMethod(filter, "L3", true);
            }
        } catch (Throwable error) {
            if (!errorLogged) {
                errorLogged = true;
                Log.e(TAG, "stock pager entry", error);
            }
        }
    }
}
