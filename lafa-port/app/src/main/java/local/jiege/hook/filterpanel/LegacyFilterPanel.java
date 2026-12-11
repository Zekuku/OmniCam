package local.jiege.hook.filterpanel;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Reflection;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.hook.entry.InCameraEntry;
import local.jiege.hook.filters.FilterCatalog;
import local.jiege.hook.filters.FilterEntry;
import local.jiege.hook.filters.FilterScope;
import local.jiege.hook.masterfilter.MasterPresets;
import local.jiege.settings.ModuleSettings;

/**
 * A swipe up (default) or a long press on the right-hand enter button, as set in the settings app
 * (ModuleSettings.FILTER_PANEL_TRIGGER), opens the stock filter strip (the panel tilt-shift mode
 * opens with a tap) where a tap opens the master preset cards or the palette. The tap keeps its
 * stock behaviour.
 *
 * The cards and the palette pages are one stock list, the "style" pages of FilterPresenter
 * (styleMode: master mode, or a mode with the palette): in master mode the presets (custom ones
 * first, then one per visible filter), with the palette the palette's filters. The strip lists
 * these pages and picks one exactly as a swipe of the cards does (the page indicator's message 3:
 * clamp the page, store it, apply its filter, sync the palette, sync the pager), so a page brings
 * its own adjusted parameters, a custom preset its saved ones, a palette filter its remembered
 * palette and soft light values. While the strip scrolls, the selections of one frame are applied
 * once, for the page it ends on.
 *
 * Opening: the long press opens the menu the way tilt-shift mode's entry does, as the beauty menu's
 * filter menu (BeautyUi.openMenu = FaceBeautyUIManager.t(3) -> FaceBeautyBaseMenu -> BaseMode ->
 * FilterPresenter.showMenu), so the menu state, the hidden controls below and closing with a tap on
 * the preview are the camera's own. Master mode has no beauty feature, so no beauty menu: the beauty
 * menu is what hides the controls below (FaceBeautyUIManager.t ends with CameraUIManager.F9 ->
 * CameraControlUI.Wg(true)) and what makes a tap on the preview close the strip (TouchEventManager
 * d8 revokes the effect panel only while EffectPanelUIContainer.isExpanded(), which only the beauty
 * menu answers true; the filter menu neither answers it nor handles the revoke). In master mode the
 * menu shows its strip, the effect panel is told the filter menu expanded (EffectPanelUi.expand:
 * mode bar and entry buttons hidden) and the controls are hidden by Wg(true) after their visibility
 * is recorded. While the strip is open the panel answers isExpanded() true and a revoke hides the
 * strip (FilterMenu.hideAnimated). When the strip ends, the controls that were visible come back
 * through their own setters (main shutter, thumbnail, switch camera, side shutter) and the panel
 * collapses (EffectPanelUi.collapse, mode bar back). Only inside showMenu the palette (FilterPresenter.palette) and
 * the master cards (com.oplus.feature.effect.style.support) answer false, which leaves the strip.
 * The presenter's palette list flag is set while the strip is open, so its items are the style
 * list's filters. With the palette these are the pages; in master mode the items are built from
 * the preset list: a custom preset shows its preset name, a built-in one its filter's item. Every
 * strip build goes through FilterHelper.setImageResourceHorizontal. Names are the cards': catalog
 * filters by their catalog title, 无 as 标准 (FilterPresenter p3).
 *
 * Strip callbacks (FilterStripHost): current page, range check and selection answer for the
 * pages while the strip is open from a long press. The strip ends when its container fades out
 * (BottomEffectContainer.setVisibilityState), or when the camera shows the menu itself (a tap
 * opens the cards or the palette over the strip).
 */
public final class LegacyFilterPanel {
    private static final String TAG = "LegacyFilterPanel";
    private static final String MASTER = "professional";
    private static final String CAPTURE_PARAMS = "com.oplus.camera.feature.capture_params";
    private static final String EFFECT_STYLE = "com.oplus.feature.effect.style.support";
    private static final String FILTER_BEAN = "com.oplus.camera.filter.FilterBean";
    private static final String CAMERA = "com.oplus.camera";
    private static final String CONTAINER = "com.oplus.camera.common.view.BottomEffectContainer";
    /** Animation of the controls coming back, as CameraControlUI.Wg hides them. */
    private static final int CONTROLS_ANIMATION = 150;

    private static final Map<Object, WeakReference<Object>> presenters = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<Object>> beautyUis = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<Object>> effectPanels = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<Object>> controlUis = Collections.synchronizedMap(new WeakHashMap<>());
    /** Controls hidden for the master strip, and what was visible before (null: none hidden). */
    private static HiddenControls hiddenControls;
    /** The effect panel UI told that the filter menu is expanded (master mode path), or null. */
    private static WeakReference<Object> expandedPanel = new WeakReference<>(null);
    private static final String FILTER_MENU = "pref_filter_menu";
    /** The module's request file in the camera's files directory (see the lafa_look daemon). */
    private static final String REQUEST = "lafa_request";
    /** What the daemon last applied, written next to the request file. */
    private static final String APPLIED = "lafa_applied";
    /** The presenter whose strip is open from a long press, or null. */
    private static Object open;
    private static boolean openMaster;
    private static boolean savedPaletteList;
    /** True while the long press runs the filter entry's tap. */
    private static boolean opening;
    /** True while FilterPresenter.showMenu runs for the long press. */
    private static boolean stripOnly;
    /**
     * lafa: this ROM ships the palette off (key_support_palette is false), and the style pages the
     * strip lists are the palette's. While the strip is opened or open, the presenter is told the
     * palette is on; the stock palette answers are left alone the rest of the time.
     */
    private static boolean forcePalette;
    /**
     * lafa: the strip lists the module's colour looks (the LMT slots of the colour engine) instead
     * of the camera's filters. Selecting a page writes the module's request file; the camera's own
     * filter stays at none, so the look is the only thing that changes the colour.
     */
    private static boolean looks;
    /** The activity of the strip that is open, for its files directory (the request file). */
    private static Activity openActivity;
    /** When the strip opened: the gesture that opens it must not also pick a page. */
    private static long openedAt;
    /** The module's look ids, in strip order (see InCameraEntry.LOOKS). */
    private static final String[] LOOK_IDS = InCameraEntry.LOOKS;
    private static final String[] LOOK_NAMES = InCameraEntry.LABELS;
    private static boolean shown;
    /** Custom preset items of the current strip, named by their preset names. */
    private static final java.util.Set<Object> ownItems = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static int pendingPage = -1;
    private static volatile StripSelection normalSelection;

    /** One opening of the normal strip. The renderer queues pages and the main thread applies them. */
    private static final class StripSelection {
        final Object presenter;
        private int pending = -1;

        StripSelection(Object presenter) {
            this.presenter = presenter;
        }

        synchronized int current() {
            return pending;
        }

        synchronized boolean offer(int page) {
            boolean needsCallback = pending < 0;
            pending = page;
            return needsCallback;
        }

        synchronized int take() {
            int page = pending;
            pending = -1;
            return page;
        }
    }

    private LegacyFilterPanel() {}

    /** lafa: list the module's looks instead of the camera's filters (call before installCamera). */
    public static void setLooks(boolean enabled) {
        looks = enabled;
    }

    public static void installCamera(ClassLoader classLoader) {
        final Symbols symbols = Symbols.get();
        Log.guard(TAG, "instances", () -> trackInstances(symbols));
        Log.guard(TAG, "long press", () -> hookButton(classLoader));
        Log.guard(TAG, "strip only", () -> hookStripOnly(symbols, classLoader));
        Log.guard(TAG, "palette switch", () -> hookPalette(symbols));
        Log.guard(TAG, "filter menu shown", () -> hookFilterMenu(symbols));
        Log.guard(TAG, "look pages", () -> hookStyleCount(symbols));
        Log.guard(TAG, "strip items", () -> hookItems(symbols, classLoader));
        Log.guard(TAG, "strip callbacks", () -> hookStrip(symbols));
        Log.guard(TAG, "menu hide", () -> hookHide(symbols, classLoader));
        Log.guard(TAG, "preview tap", () -> hookPreviewTap(symbols));
        Log.guard(TAG, "strip input tone", () -> hookStripTone(classLoader));
        Log.guard(TAG, "strip draw window", () -> hookDrawWindow(symbols, classLoader));
    }

    /** FilterPresenter, the beauty menu UI, the effect panel and the control UI per activity. */
    private static void trackInstances(Symbols symbols) {
        trackByActivity(symbols.cls("FilterPresenter"), presenters);
        trackByActivity(symbols.cls("BeautyUi"), beautyUis);
        trackByActivity(symbols.cls("EffectPanelUi"), effectPanels);
        trackByActivity(symbols.cls("ControlUi"), controlUis);
    }

    private static void trackByActivity(Class<?> type, final Map<Object, WeakReference<Object>> instances) {
        XposedBridge.hookAllConstructors(type, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                // The beauty menu UI gets the application context and its presenter, which holds the activity.
                for (Object arg : param.args) {
                    Activity activity = arg instanceof Context ? activityOf((Context) arg) : null;
                    if (activity == null && arg != null && !(arg instanceof Context)) {
                        try {
                            activity = (Activity) Reflection.findFieldByType(arg, "android.app.Activity");
                        } catch (Throwable ignored) {
                            // not a presenter
                        }
                    }
                    if (activity != null) {
                        instances.put(activity, new WeakReference<>(param.thisObject));
                        return;
                    }
                }
            }
        });
    }

    private static Object of(Map<Object, WeakReference<Object>> instances, Activity activity) {
        WeakReference<Object> reference = activity == null ? null : instances.get(activity);
        return reference == null ? null : reference.get();
    }

    private static void hookButton(ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod("com.oplus.camera.ui.effectcontainer.MenuRightButton", classLoader, "onAttachedToWindow", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                View button = (View) param.thisObject;
                if (button.getId() <= 0 || !"camera_menu_right_enter_button".equals(button.getResources().getResourceEntryName(button.getId()))) return;
                button.setOnLongClickListener(view -> trigger() == ModuleSettings.FILTER_PANEL_LONG_PRESS && open(view));
                button.setOnTouchListener(new SwipeUp());
            }
        });
    }

    /** How the strip is opened (ModuleSettings.FILTER_PANEL_TRIGGER). */
    private static int trigger() {
        return Settings.getInt(ModuleSettings.FILTER_PANEL_TRIGGER);
    }

    /** Swipe distance that opens the strip, in dp. */
    private static final float SWIPE_UP_DP = 24f;

    /**
     * A swipe toward the top of the phone along its long side, whatever way the screen is turned,
     * opens the strip. The button then gets a cancel, so neither its tap nor its long press
     * follows; touches that do not swipe that way reach the button unchanged.
     */
    private static final class SwipeUp implements View.OnTouchListener {
        private float downX, downY;
        private boolean opened;

        @Override public boolean onTouch(View button, android.view.MotionEvent event) {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = event.getRawX();
                    downY = event.getRawY();
                    opened = false;
                    return false;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (opened) return true;
                    if (towardTop(button, event.getRawX() - downX, event.getRawY() - downY) < SWIPE_UP_DP * button.getResources().getDisplayMetrics().density) return false;
                    if (trigger() != ModuleSettings.FILTER_PANEL_SWIPE_UP || !open(button)) return false;
                    opened = true;
                    android.view.MotionEvent cancel = android.view.MotionEvent.obtain(event);
                    cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                    button.onTouchEvent(cancel);
                    cancel.recycle();
                    return true;
                default:
                    return opened;
            }
        }

        /** The movement toward the phone's top edge (its natural orientation), from a screen movement. */
        private static float towardTop(View button, float dx, float dy) {
            android.view.Display display = button.getDisplay();
            switch (display == null ? android.view.Surface.ROTATION_0 : display.getRotation()) {
                case android.view.Surface.ROTATION_90: return -dx;
                case android.view.Surface.ROTATION_180: return dy;
                case android.view.Surface.ROTATION_270: return dx;
                default: return -dy;
            }
        }
    }

    private static boolean open(View button) {
        Object normalAttempt = null;
        boolean normalOpened = false;
        try {
            Activity activity = activityOf(button.getContext());
            Object presenter = of(presenters, activity);
            Object beautyUi = of(beautyUis, activity);
            Object effectPanel = of(effectPanels, activity);
            if (presenter == null) {
                Log.i(TAG, "open: presenter unknown (" + activity + ")");
                return false;
            }
            Symbols symbols = Symbols.get();
            boolean master = MASTER.equals(symbols.get("FeaturePresenter.modeName", presenter));
            Log.i(TAG, "open: mode=" + symbols.get("FeaturePresenter.modeName", presenter) + ", master=" + master
                + ", beauty=" + (beautyUi != null) + ", panel=" + (effectPanel != null));
            // The beauty menu object of an earlier mode may outlive that mode: the path follows the mode.
            if (master) beautyUi = null;
            if (master ? effectPanel == null : beautyUi == null) {
                Log.i(TAG, "long press ignored: " + (master ? "effect panel" : "beauty menu") + " unknown");
                return false;
            }
            if (!master) {
                if (open != null) {
                    if (openMaster) return false;
                    if (open == presenter) return true;
                    finishClose(open);
                }
                normalAttempt = presenter;
                forcePalette = true;
                if (!Boolean.TRUE.equals(symbols.call("FilterPresenter.palette", presenter))) {
                    Log.i(TAG, "open: not a palette mode");
                    return false;
                }
                if (!Boolean.TRUE.equals(symbols.call("FilterPresenter.styleMode", presenter))) {
                    Log.i(TAG, "open: style pages off in this mode");
                    return false;
                }
            }
            if (!show(symbols, activity, presenter, beautyUi, effectPanel, master)) {
                forcePalette = false;
                return false;
            }
            openActivity = activity;
            openedAt = System.currentTimeMillis();
            normalOpened = !master;
            clearLookTable(activity);
            button.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "long press failed", error);
            return normalOpened;
        } finally {
            if (normalAttempt != null && !normalOpened) {
                if (open == normalAttempt) finishClose(normalAttempt);
                forcePalette = false;
                stripOnly = false;
            }
        }
    }

    private static boolean show(Symbols symbols, Activity activity, Object presenter, Object beautyUi, Object effectPanel, boolean master) throws Throwable {
        if (open == null) savedPaletteList = (Boolean) symbols.get("FilterPresenter.paletteList", presenter);
        normalSelection = master ? null : new StripSelection(presenter);
        open = presenter;
        openMaster = master;
        symbols.set("FilterPresenter.paletteList", presenter, Boolean.TRUE);
        shown = false;
        opening = true;
        try {
            if (!master) {
                // the filter entry's tap past its beauty checks: menu type 3, animated
                symbols.call("BeautyUi.openMenu", beautyUi, 3, Boolean.TRUE, Boolean.TRUE, Boolean.FALSE);
            } else {
                // master mode has no beauty menu: the strip, then the effect panel's own expand
                Object menu = menuOf(symbols, presenter);
                XposedHelpers.callMethod(menu, "setPaletteMode", Boolean.FALSE);
                symbols.call("FilterMenu.show", menu, "common", Boolean.TRUE);
                symbols.call("FilterPresenter.reloadStrip", presenter);
                symbols.call("EffectPanelUi.expand", effectPanel, FILTER_MENU);
                expandedPanel = new WeakReference<>(effectPanel);
                hideControls(symbols, activity);
                shown = true;
            }
        } finally {
            opening = false;
        }
        if (!shown) {
            if (master) close(menuOf(symbols, presenter));
            Log.i(TAG, "strip not opened, the filter entry refused");
            return false;
        }
        if (master) {
            Log.i(TAG, "strip opened (master presets, "
                + symbols.call("FilterPresenter.styleCount", presenter) + " pages, current " + currentPage(symbols, presenter) + ")");
        } else {
            Log.i(TAG, "strip opened (palette filters)");
        }
        return true;
    }

    /** Inside showMenu for the long press, neither the palette nor the master cards take the menu. */
    private static void hookStripOnly(Symbols symbols, ClassLoader classLoader) {
        XposedBridge.hookMethod(symbols.method("FilterPresenter.showMenu"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (opening && param.thisObject == open) stripOnly = true;
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!stripOnly) return;
                stripOnly = false;
                shown = !param.hasThrowable();
            }
        });
        XposedBridge.hookMethod(symbols.method("FilterPresenter.palette"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (stripOnly) param.setResult(Boolean.FALSE);
            }
        });
        XposedHelpers.findAndHookMethod("com.oplus.camera.configure.CameraConfig", classLoader, "getConfigBooleanValue", String.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (stripOnly && EFFECT_STYLE.equals(param.args[0])) param.setResult(Boolean.FALSE);
            }
        });
    }

    /** What the master strip hid, so that only the controls visible before come back. */
    private static final class HiddenControls {
        final WeakReference<Object> control;
        final boolean mainShutter, thumbnail, switchCamera, sideShutter, sideShutterEnabled;

        HiddenControls(Object control, Activity activity, View side) {
            this.control = new WeakReference<>(control);
            mainShutter = visible(activity, "shutter_button");
            thumbnail = visible(activity, "thumbnail");
            switchCamera = visible(activity, "switch_camera_button");
            sideShutter = side != null && side.getVisibility() == View.VISIBLE;
            sideShutterEnabled = side == null || side.isEnabled();
        }

        private static boolean visible(Activity activity, String name) {
            int id = activity.getResources().getIdentifier(name, "id", CAMERA);
            View view = id == 0 ? null : activity.findViewById(id);
            return view != null && view.getVisibility() == View.VISIBLE;
        }
    }

    /** The controls below the preview hidden as the beauty menu hides them (CameraControlUI.Wg(true)). */
    private static void hideControls(Symbols symbols, Activity activity) throws Throwable {
        Object control = of(controlUis, activity);
        if (control == null) {
            Log.i(TAG, "control UI unknown, controls stay");
            return;
        }
        hiddenControls = new HiddenControls(control, activity, (View) symbols.get("ControlUi.sideShutterView", control));
        symbols.call("ControlUi.hideControls", control, Boolean.TRUE);
    }

    private static void restoreControls(Symbols symbols) throws Throwable {
        HiddenControls hidden = hiddenControls;
        hiddenControls = null;
        Object control = hidden == null ? null : hidden.control.get();
        if (control == null) return;
        if (hidden.mainShutter) symbols.call("ControlUi.mainShutter", control, View.VISIBLE, CONTROLS_ANIMATION);
        if (hidden.thumbnail) symbols.call("ControlUi.thumbnail", control, View.VISIBLE, CONTROLS_ANIMATION);
        if (hidden.switchCamera) symbols.call("ControlUi.switchCamera", control, View.VISIBLE, CONTROLS_ANIMATION);
        if (hidden.sideShutter) symbols.call("ControlUi.sideShutter", control, View.VISIBLE);
        symbols.call("ControlUi.sideShutterEnabled", control, hidden.sideShutterEnabled);
    }

    /**
     * The strip's items are drawn from the preview stream. In master mode that stream is the HDR
     * frame before the master look, so the items came out grey and every one took the menu SDK's
     * HDR path (MeisheFilterSdk.isHdrTexture) each frame. As the camera does for XPAN
     * (FilterPresenter's ImageCallback), the strip model asks for the basic tone conversion
     * (FilterMenuCanvas2D: the mode's basic tone LUT into a 2D texture) before the items are drawn.
     * GLModelParam is made only by the strip builds (FilterHelper.setImageResource*), before
     * imageReady hands it to the GL thread.
     */
    private static void hookStripTone(ClassLoader classLoader) {
        XposedBridge.hookAllConstructors(XposedHelpers.findClass("com.oplus.camera.filter.GLModelParam", classLoader), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (open != null && openMaster) XposedHelpers.callMethod(param.thisObject, "setNeedBasicToneConvert", Boolean.TRUE);
            }
        });
    }

    /** Items drawn on each side of the centre item while the long-press strip is open. */
    /** The opening gesture's remaining movement must not pick a page (ms). */
    private static final int OPEN_SETTLE_MS = 600;
    private static final int DRAWN_AROUND_CENTRE = 4;

    /**
     * The menu SDK draws every strip item on every preview frame; with the long-press strip's 52
     * pages that cost the preview a third of its frames in master mode. The renderer can draw just
     * an index range (MeisheRender.drawFiltersFrame start / end; -1, -1 draws all) and the SDK
     * fills it from its own window (MeisheFilterSdk.mFilterItemDrawCount), but that window finds
     * the centre item along rect.top while this strip lays its items out along x with one top, so
     * it would stay at the first items. While the long-press strip is open the range is the items
     * around the one at the strip's scroll position (FilterStrip.indexAt of the position passed to
     * the SDK's draw). The list itself stays whole: the renderer keys its per-item caches and the
     * corner radius on it, and redraws everything whenever its content changes.
     */
    private static void hookDrawWindow(final Symbols symbols, ClassLoader classLoader) {
        // 每次绘制都要一份新的窗口数组：预览和实况/其它 surface 同时绘制时，共用一个数组
        // 会让后一次覆盖前一次的窗口，滤镜条漏画或闪烁。
        final ThreadLocal<int[]> pending = new ThreadLocal<>();
        XposedBridge.hookAllMethods(XposedHelpers.findClass("com.oplus.ocs.camera.ipusdk.processunit.filter.vendorsdk.meicam.MeisheFilterSdk", classLoader),
            "drawFiltersFrame", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object presenter = open;
                    if (presenter == null || param.args.length < 5 || !(param.args[0] instanceof List) || !(param.args[4] instanceof Float)) return;
                    try {
                        int size = ((List<?>) param.args[0]).size();
                        if (size <= 2 * DRAWN_AROUND_CENTRE + 1) return;
                        Object strip = symbols.get("FilterMenu.strip", menuOf(symbols, presenter));
                        int centre = Math.max(0, Math.min(size - 1, (Integer) symbols.call("FilterStrip.indexAt", strip, param.args[4])));
                        int[] window = new int[] {
                            Math.max(0, centre - DRAWN_AROUND_CENTRE),
                            Math.min(size - 1, centre + DRAWN_AROUND_CENTRE)};
                        pending.set(window);
                    } catch (Throwable error) {
                        Log.e(TAG, "strip draw window failed", error);
                    }
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    pending.remove();
                }
            });
        for (java.lang.reflect.Method method : XposedHelpers.findClass("com.meicam.effect.oppo.MeisheRender", classLoader).getDeclaredMethods()) {
            Class<?>[] types = method.getParameterTypes();
            // drawFiltersFrame(items, in, out, width, height, padding, start, end, is2d); the 8-argument one calls it
            if (!"drawFiltersFrame".equals(method.getName()) || types.length != 9) continue;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    int[] range = pending.get();
                    if (range == null) return;
                    param.args[6] = range[0];
                    param.args[7] = range[1];
                }
            });
        }
    }

    /**
     * While the master strip is open its effect panel counts as expanded, so a tap on the preview
     * revokes it (TouchEventManager d8); the revoke hides the strip as a tap above the menu does.
     */
    private static void hookPreviewTap(final Symbols symbols) {
        Class<?> base = symbols.cls("EffectPanelBase");
        XposedHelpers.findAndHookMethod(base, "isExpanded", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (open != null && param.thisObject == expandedPanel.get()) param.setResult(Boolean.TRUE);
            }
        });
        XposedBridge.hookMethod(symbols.method("EffectPanelBase.revoke"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Object presenter = open;
                if (presenter == null || param.thisObject != expandedPanel.get()) return;
                try {
                    symbols.call("FilterMenu.hideAnimated", menuOf(symbols, presenter), Boolean.TRUE);
                } catch (Throwable error) {
                    Log.e(TAG, "strip revoke failed", error);
                }
            }
        });
    }

    private static Object menuOf(Symbols symbols, Object presenter) throws Throwable {
        return symbols.call("FilterMenuHolder.menu", symbols.get("FilterPresenter.menus", presenter));
    }

    /** Ends with the strip's container fading out (every hide: the presenter's, a tap on the preview, ...). */
    private static void hookHide(Symbols symbols, ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod(CONTAINER, classLoader, "setVisibilityState", XposedHelpers.findClass(CONTAINER + "$VisibilityState", classLoader), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object presenter = open;
                if (presenter == null || opening) return;
                String state = String.valueOf(param.args[0]);
                if (!"FADING_OUT".equals(state) && !"HIDDEN".equals(state)) return;
                try {
                    Object menu = menuOf(Symbols.get(), presenter);
                    if (Reflection.findFieldByType(menu, CONTAINER) == param.thisObject) close(menu);
                } catch (Throwable error) {
                    Log.e(TAG, "strip close check failed", error);
                }
            }
        });
        XposedBridge.hookMethod(symbols.method("FilterMenu.show"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!opening) close(param.thisObject);
            }
        });
    }

    private static void close(Object menu) {
        Object presenter = open;
        if (presenter == null) return;
        try {
            if (menuOf(Symbols.get(), presenter) != menu) return;
        } catch (Throwable error) {
            Log.e(TAG, "strip close check failed", error);
            clearStripState();
            return;
        }
        finishClose(presenter);
    }

    private static void finishClose(Object presenter) {
        try {
            Symbols.get().set("FilterPresenter.paletteList", presenter, savedPaletteList);
        } catch (Throwable error) {
            Log.e(TAG, "strip close failed", error);
        }
        clearStripState();
    }

    private static void clearStripState() {
        normalSelection = null;
        open = null;
        forcePalette = false;
        openActivity = null;
        pendingPage = -1;
        Object panel = expandedPanel.get();
        expandedPanel = new WeakReference<>(null);
        if (panel != null) {
            try {
                restoreControls(Symbols.get());
                Symbols.get().call("EffectPanelUi.collapse", panel, FILTER_MENU, Boolean.TRUE, Boolean.TRUE);
            } catch (Throwable error) {
                Log.e(TAG, "effect panel collapse failed", error);
            }
        }
        Log.i(TAG, "strip closed");
    }

    /**
     * The strip's renderer redraws its name texture only when the current item changes
     * (FilterNameMarquee.updateMarqueeParams), so names of the list it showed before would stay.
     */
    private static void forgetNames(Symbols symbols, Object presenter) throws Throwable {
        Object strip = symbols.get("FilterMenu.strip", menuOf(symbols, presenter));
        Object renderer = Reflection.findFieldByType(strip, "com.oplus.camera.filter.GLProducerRender2DHorizontal");
        Object marquee = renderer == null ? null : XposedHelpers.getObjectField(renderer, "mFilterNameMarquee");
        if (marquee != null) XposedHelpers.setIntField(marquee, "mCurFilterIndex", -1);
    }

    /** The strip items: one per page. */
    /**
     * The stock filter strip is opened by tapping the entry as well; whichever path shows it, the
     * strip now picks camera filters, so a mounted BasicTone LMT has to go back to stock or the two
     * colour stages stack.
     */
    private static void hookFilterMenu(Symbols symbols) {
        XposedBridge.hookMethod(symbols.method("FilterPresenter.showMenu"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                // AndroidAppHelper.currentApplication() returns an Application, never an Activity:
                // the cast used to throw ClassCastException into the catch below, so this fallback
                // never ran. clearLookTable only needs getFilesDir(), so take it as a Context.
                Context context = openActivity;
                if (context == null) {
                    try {
                        Object app = XposedHelpers.callStaticMethod(
                            XposedHelpers.findClass("android.app.AndroidAppHelper", null), "currentApplication");
                        if (app instanceof Context) context = (Context) app;
                    } catch (Throwable error) {
                        Log.i(TAG, "filter menu: no context (" + error + ")");
                    }
                }
                if (context != null) clearLookTable(context);
            }
        });
    }

    /** Answers "the palette is in play" while the strip is opened or open (see forcePalette). */
    private static void hookPalette(Symbols symbols) {
        XposedBridge.hookMethod(symbols.method("FilterPresenter.palette"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!forcePalette || stripOnly) return;
                if (Boolean.FALSE.equals(param.getResult())) param.setResult(Boolean.TRUE);
            }
        });
    }

    /** The strip's page count is the look count while the looks are listed. */
    private static void hookStyleCount(Symbols symbols) {
        if (!looks) return;
        XposedBridge.hookMethod(symbols.method("FilterPresenter.styleCount"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                param.setResult(LOOK_IDS.length);
            }
        });
    }

    /**
     * The look pages: one card per look, using the stock cards' types so the strip keeps rendering
     * previews and only the names change. Card i is LOOK_IDS[i].
     */
    private static ArrayList<Object> lookItems(List<?> filterItems, ClassLoader classLoader) throws Throwable {
        ownItems.clear();
        ArrayList<Object> pages = new ArrayList<>(LOOK_IDS.length);
        for (int i = 0; i < LOOK_IDS.length; i++) {
            String type = i < filterItems.size()
                ? (String) XposedHelpers.getObjectField(filterItems.get(i), "mType") : LOOK_IDS[i];
            Object page = item(classLoader, type, LOOK_NAMES[i]);
            ownItems.add(page);
            pages.add(page);
        }
        return pages;
    }

    /**
     * The strip picks camera filters now (the looks are real filter LUTs), so a mounted BasicTone
     * LMT would stack its colour on top of the filter: ask the module to go back to stock. The
     * daemon applies it once the camera is left, so nothing here stops the running camera.
     */
    private static void clearLookTable(Context context) {
        try {
            File applied = new File(context.getFilesDir(), APPLIED);
            if (!applied.isFile()) return;
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            try (java.io.FileInputStream in = new java.io.FileInputStream(applied)) {
                byte[] chunk = new byte[128];
                for (int n; (n = in.read(chunk)) > 0; ) buffer.write(chunk, 0, n);
            }
            String current = new String(buffer.toByteArray(), "UTF-8").trim();
            if (current.isEmpty() || "stock".equals(current)) return;
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(context.getFilesDir(), REQUEST))) {
                out.write("stock\n".getBytes("UTF-8"));
            }
            Log.i(TAG, "look table " + current + " goes back to stock (the strip selects filters)");
        } catch (Throwable error) {
            Log.e(TAG, "look table reset failed", error);
        }
    }

    /** A look page was picked: write the module's request file; the camera's filter goes to none. */
    private static void selectLook(Symbols symbols, Object presenter, int page) throws Throwable {
        if (page < 0 || page >= LOOK_IDS.length) return;
        Activity activity = openActivity;
        if (activity == null) {
            Log.i(TAG, "look " + LOOK_IDS[page] + " not requested: no activity");
            return;
        }
        File request = new File(activity.getFilesDir(), REQUEST);
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(request)) {
            out.write((LOOK_IDS[page] + "\n").getBytes("UTF-8"));
        }
        // the look is the LMT slot; the camera's filter list goes back to its first entry (none)
        symbols.call("FilterPresenter.storeStyle", presenter, page);
        symbols.call("FilterPresenter.applyFilter", presenter, 0);
        symbols.call("FilterPresenter.syncPalette", presenter);
        Log.i(TAG, "look " + LOOK_IDS[page] + " requested (page " + page + ")");
    }

    private static void hookItems(final Symbols symbols, ClassLoader classLoader) {
        XposedBridge.hookAllMethods(XposedHelpers.findClass("com.oplus.camera.filter.FilterHelper", classLoader), "setImageResourceHorizontal", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    int listArg = -1;
                    for (int i = 0; i < param.args.length; i++) {
                        if (param.args[i] instanceof List) { listArg = i; break; }
                    }
                    if (listArg < 0) return;
                    List<?> items = (List<?>) param.args[listArg];
                    android.content.res.Resources resources = (android.content.res.Resources) param.args[0];
                    Object presenter = open;
                    if (presenter == null) {
                        // The stock strip (a tap on the filter entry): only the names change, so the
                        // module's filters show their catalog titles instead of the placeholder.
                        ArrayList<Object> pages = new ArrayList<>(items);
                        cardNames(pages, FilterScope.NORMAL, resources, classLoader);
                        param.args[listArg] = pages;
                        return;
                    }
                    if (!(param.args[2] instanceof Integer)) return;
                    forgetNames(symbols, presenter);
                    ArrayList<Object> pages;
                    if (openMaster) {
                        pages = presetItems(symbols, presenter, items, classLoader);
                        // the stock list arrives reversed where the strip runs right to left
                        if (Boolean.TRUE.equals(param.args[listArg - 1])) Collections.reverse(pages);
                    } else if (looks) {
                        pages = lookItems(items, classLoader);
                    } else {
                        pages = new ArrayList<>(items);
                    }
                    if (!looks || openMaster) {
                        cardNames(pages, openMaster ? FilterScope.MASTER : FilterScope.NORMAL, resources, classLoader);
                    }
                    param.args[listArg] = pages;
                    param.args[2] = currentPage(symbols, presenter);
                } catch (Throwable error) {
                    Log.e(TAG, "strip items failed", error);
                }
            }
        });
    }

    /** One item per preset page: custom presets by preset name, built-in ones as the filter's strip item. */
    private static ArrayList<Object> presetItems(Symbols symbols, Object presenter, List<?> filterItems, ClassLoader classLoader) throws Throwable {
        ownItems.clear();
        List<Object> presets = MasterPresets.list();
        int custom = MasterPresets.customCount(presets);
        int total = (Integer) symbols.call("FilterPresenter.styleCount", presenter);
        Map<String, Object> byType = new HashMap<>();
        for (Object item : filterItems) byType.put((String) XposedHelpers.getObjectField(item, "mType"), item);
        ArrayList<Object> pages = new ArrayList<>(total);
        for (int page = 0; page < total && page < presets.size(); page++) {
            Object preset = presets.get(page);
            String type = MasterPresets.filterType(preset);
            Object item = byType.get(type);
            String name = page < custom ? MasterPresets.name(preset) : null;
            if (name != null) {
                item = item(classLoader, type, name);
                ownItems.add(item);
            } else if (item == null) {
                item = item(classLoader, type, type);
            }
            pages.add(item);
        }
        return pages;
    }

    /**
     * The names the cards show: a catalog filter's title, 标准 (effect_style_standard) for 无
     * (camera_filter_none). Renamed items are copies; custom preset names are kept.
     */
    private static void cardNames(List<Object> items, FilterScope scope, android.content.res.Resources resources, ClassLoader classLoader) throws Throwable {
        int none = resources.getIdentifier("camera_filter_none", "string", CAMERA);
        int standard = resources.getIdentifier("effect_style_standard", "string", CAMERA);
        String noneName = none == 0 ? null : resources.getString(none);
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            if (ownItems.contains(item)) continue;
            String type = (String) XposedHelpers.getObjectField(item, "mType");
            FilterEntry entry = type == null ? null : FilterCatalog.get(scope).find(type);
            String name = entry != null && entry.title != null ? entry.title
                : standard != 0 && noneName != null && noneName.equals(XposedHelpers.getObjectField(item, "mName")) ? resources.getString(standard) : null;
            if (name != null) items.set(i, item(classLoader, type, name));
        }
    }

    private static Object item(ClassLoader classLoader, String type, Object name) throws Throwable {
        Object item = XposedHelpers.findClass(FILTER_BEAN, classLoader).getDeclaredConstructor().newInstance();
        XposedHelpers.setObjectField(item, "mType", type);
        XposedHelpers.setObjectField(item, "mName", name);
        return item;
    }

    private static void hookStrip(final Symbols symbols) {
        XposedBridge.hookMethod(symbols.method("FilterStripHost.current"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                StripSelection selection = normalSelection;
                Object presenter = selection == null ? open : selection.presenter;
                if (presenter == null) return;
                int page = selection == null ? pendingPage : selection.current();
                param.setResult(page >= 0 ? page : currentPage(symbols, presenter));
            }
        });
        XposedBridge.hookMethod(symbols.method("FilterStripHost.inRange"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                Object presenter = open;
                if (presenter == null) return;
                int page = (Integer) param.args[0];
                param.setResult(page >= 0 && page < (Integer) symbols.call("FilterPresenter.styleCount", presenter));
            }
        });
        XposedBridge.hookMethod(symbols.method("FilterStripHost.select"), new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                StripSelection selection = normalSelection;
                if (selection != null) {
                    param.setResult(null);
                    int page = (Integer) param.args[0];
                    if (page >= 0 && selection.offer(page)) {
                        main.post(() -> {
                            if (normalSelection != selection) return;
                            applyPendingPage(symbols, selection.presenter, selection.take());
                        });
                    }
                    return;
                }
                final Object presenter = open;
                if (presenter == null || !openMaster) return;
                param.setResult(null);
                boolean posted = pendingPage >= 0;
                pendingPage = (Integer) param.args[0];
                if (posted) return;
                main.post(() -> {
                    int page = pendingPage;
                    pendingPage = -1;
                    if (open == presenter) applyPendingPage(symbols, presenter, page);
                });
            }
        });
    }

    private static void applyPendingPage(Symbols symbols, Object presenter, int page) {
        if (page < 0) return;
        try {
            selectPage(symbols, presenter, page);
        } catch (Throwable error) {
            Log.e(TAG, "page selection failed", error);
        }
    }

    /** The current page; read with the palette answering as it is (styleCurrent asks it). */
    private static int currentPage(Symbols symbols, Object presenter) throws Throwable {
        boolean forced = stripOnly;
        stripOnly = false;
        try {
            return (Integer) symbols.call("FilterPresenter.styleCurrent", presenter);
        } finally {
            stripOnly = forced;
        }
    }

    /** The page indicator's selection (EffectStylePageIndicator, message 3), for one page. */
    private static void selectPage(Symbols symbols, Object presenter, int page) throws Throwable {
        // the swipe that opens the strip keeps moving over it; that movement is not a selection
        if (System.currentTimeMillis() - openedAt < OPEN_SETTLE_MS) {
            Log.i(TAG, "page " + page + " ignored, strip just opened");
            return;
        }
        if (looks) {
            selectLook(symbols, presenter, page);
            return;
        }
        if (!Boolean.TRUE.equals(symbols.call("FilterPresenter.styleMode", presenter))) return;
        if (Boolean.TRUE.equals(query(symbols, presenter, "isEffectMenuSeekBarOpen", Boolean.FALSE))) {
            Log.i(TAG, "page " + page + " not selected, adjustment bar open");
            return;
        }
        int total = (Integer) symbols.call("FilterPresenter.styleCount", presenter);
        if (!Boolean.TRUE.equals(symbols.call("FilterPresenter.clampStyle", presenter, page, total))) return;
        Object request = symbols.call("FilterPresenter.previewRequest", presenter);
        XposedHelpers.callMethod(request, "beginPresetSwitch");
        int target = (Integer) symbols.get("FilterPresenter.styleTarget", presenter);
        // beginPresetSwitch/markPresetSwitchReady 必须成对：中间任一符号调用失败若不留到 finally，
        // 切换标记会永久停在「切换中」，之后选页不落地、预览沿用它。
        try {
            symbols.call("FilterPresenter.storeStyle", presenter, target);
            symbols.call("FilterPresenter.applyFilter", presenter, symbols.call("FilterPresenter.styleFilter", presenter));
            symbols.call("FilterPresenter.syncPalette", presenter);
            query(symbols, presenter, "onFilterScrolling", Boolean.FALSE);
        } finally {
            XposedHelpers.callMethod(request, "markPresetSwitchReady");
        }
        symbols.call("StylePager.sync", symbols.get("FilterPresenter.pager", presenter), 1, target, total, Boolean.TRUE);
    }

    private static final Map<String, Object> keys = new HashMap<>();

    /** FeaturePresenter.feature on the capture parameter feature with the key of that name. */
    private static Object query(Symbols symbols, Object presenter, String keyName, Object fallback) throws Throwable {
        return symbols.call("FeaturePresenter.feature", presenter, CAPTURE_PARAMS, key(symbols, keyName), fallback);
    }

    private static Object key(Symbols symbols, String name) throws Throwable {
        synchronized (keys) {
            Object key = keys.get(name);
            if (key == null) {
                key = Reflection.findFeatureKey(symbols.cls("FeatureKeys"), symbols.cls("FeatureKey"), name);
                keys.put(name, key);
            }
            return key;
        }
    }

    private static Activity activityOf(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }
}
