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
import local.jiege.hook.filters.FilterCatalog;
import local.jiege.hook.filters.FilterEntry;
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
    private static final Map<Object, WeakReference<Object>> presenters = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, WeakReference<Object>> beautyUis = Collections.synchronizedMap(new WeakHashMap<>());
    /** The presenter whose strip is open from a long press, or null. */
    private static Object open;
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
    /** When the strip opened: the gesture that opens it must not also pick a page. */
    private static long openedAt;
    private static boolean shown;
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

    public static void installCamera(ClassLoader classLoader) {
        final Symbols symbols = Symbols.get();
        Log.guard(TAG, "instances", () -> trackInstances(symbols));
        Log.guard(TAG, "long press", () -> hookButton(classLoader));
        Log.guard(TAG, "strip only", () -> hookStripOnly(symbols, classLoader));
        Log.guard(TAG, "palette switch", () -> hookPalette(symbols));
        Log.guard(TAG, "strip items", () -> hookItems(symbols, classLoader));
        Log.guard(TAG, "strip callbacks", () -> hookStrip(symbols));
        Log.guard(TAG, "menu hide", () -> hookHide(symbols, classLoader));
        Log.guard(TAG, "strip draw window", () -> hookDrawWindow(symbols, classLoader));
    }

    /** FilterPresenter, the beauty menu UI, the effect panel and the control UI per activity. */
    private static void trackInstances(Symbols symbols) {
        trackByActivity(symbols.cls("FilterPresenter"), presenters);
        trackByActivity(symbols.cls("BeautyUi"), beautyUis);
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
            if (presenter == null) {
                Log.i(TAG, "open: presenter unknown (" + activity + ")");
                return false;
            }
            Symbols symbols = Symbols.get();
            boolean master = MASTER.equals(symbols.get("FeaturePresenter.modeName", presenter));
            Log.i(TAG, "open: mode=" + symbols.get("FeaturePresenter.modeName", presenter) + ", master=" + master
                + ", beauty=" + (beautyUi != null));
            if (master) {
                Log.i(TAG, "long press ignored: master filter strip removed");
                return false;
            }
            if (beautyUi == null) {
                Log.i(TAG, "long press ignored: beauty menu unknown");
                return false;
            }
            if (open != null) {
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
            if (!show(symbols, activity, presenter, beautyUi)) {
                forcePalette = false;
                return false;
            }
            openedAt = System.currentTimeMillis();
            normalOpened = true;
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

    private static boolean show(Symbols symbols, Activity activity, Object presenter, Object beautyUi) throws Throwable {
        if (open == null) savedPaletteList = (Boolean) symbols.get("FilterPresenter.paletteList", presenter);
        normalSelection = new StripSelection(presenter);
        open = presenter;
        symbols.set("FilterPresenter.paletteList", presenter, Boolean.TRUE);
        shown = false;
        opening = true;
        try {
            // the filter entry's tap past its beauty checks: menu type 3, animated
            symbols.call("BeautyUi.openMenu", beautyUi, 3, Boolean.TRUE, Boolean.TRUE, Boolean.FALSE);
        } finally {
            opening = false;
        }
        if (!shown) {
            Log.i(TAG, "strip not opened, the filter entry refused");
            return false;
        }
        Log.i(TAG, "strip opened (palette filters)");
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
        pendingPage = -1;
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

    /** Answers "the palette is in play" while the strip is opened or open (see forcePalette). */
    private static void hookPalette(Symbols symbols) {
        XposedBridge.hookMethod(symbols.method("FilterPresenter.palette"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!forcePalette || stripOnly) return;
                if (Boolean.FALSE.equals(param.getResult())) param.setResult(Boolean.TRUE);
            }
        });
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
                        cardNames(pages, resources, classLoader);
                        param.args[listArg] = pages;
                        return;
                    }
                    if (!(param.args[2] instanceof Integer)) return;
                    forgetNames(symbols, presenter);
                    ArrayList<Object> pages = new ArrayList<>(items);
                    cardNames(pages, resources, classLoader);
                    param.args[listArg] = pages;
                    param.args[2] = currentPage(symbols, presenter);
                } catch (Throwable error) {
                    Log.e(TAG, "strip items failed", error);
                }
            }
        });
    }

    /**
     * The names the cards show: a catalog filter's title, 标准 (effect_style_standard) for 无
     * (camera_filter_none). Renamed items are copies; custom preset names are kept.
     */
    private static void cardNames(List<Object> items, android.content.res.Resources resources, ClassLoader classLoader) throws Throwable {
        int none = resources.getIdentifier("camera_filter_none", "string", CAMERA);
        int standard = resources.getIdentifier("effect_style_standard", "string", CAMERA);
        String noneName = none == 0 ? null : resources.getString(none);
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            String type = (String) XposedHelpers.getObjectField(item, "mType");
            FilterEntry entry = type == null ? null : FilterCatalog.get().find(type);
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
                if (presenter == null) return;
                param.setResult(null);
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
