package local.jiege.hook.mastermode;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;

import java.io.File;
import java.lang.reflect.Constructor;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * 大师效果菜单探针：进大师模式后直接调用原厂的 {@code onEnterEffectStyleUI()}（{@code kf.n.o2}），
 * 看原厂菜单（{@code kf.n.E2()} 的 else 分支 → {@code nf.d1}，布局 {@code master_effect_layout}）
 * 在 lafa 上能不能真的建起来。
 *
 * <p>原厂链路：某个按钮点击 → {@code CaptureParams.onEnterEffectStyleUI()} → 若当前不是
 * "vibe" 模式就 {@code openBasicEffectMenu()} → {@code new nf.d1(...)} 并 addView 到主界面上层。
 * lafa 的大师模式（mode = "professional"）走的就是这条 else 分支，条目是
 * 对比度 / 饱和度 / 锐度 / 暗角（{@code q9.f.Q0/P0/T0/U0}）。
 *
 * <p>只在 {@code files/jiege/master_effect_menu} 存在时装；进大师模式后自动调一次（每次进入调一次），
 * 用来验证原厂面板可不可用。验证通过后，这个类会让位给真正的入口按钮接线。
 */
public final class MasterEffectMenuProbe {
    private static final String TAG = "MasterEffectMenu";
    private static final String DIR = "/data/user/0/com.oplus.camera/files/jiege";
    private static final File MARKER = new File(DIR, "master_effect_menu");
    /** 有它时改成「点原厂右入口按钮」，用来验证原厂自己的点击流程（而不是我们直接调 o2）。 */
    private static final File CLICK_MARKER = new File(DIR, "master_effect_click");
    /** 有它时进大师模式仍然自动把面板弹出来（调试用）；没有它就只靠右入口按钮点击。 */
    private static final File AUTO_MARKER = new File(DIR, "master_effect_auto");

    private static final String MODE_KEY = "pref_camera_mode_key";
    private static final String MASTER = "professional";

    private static volatile Object presenter;
    private static Activity activity;
    private static ClassLoader loader;
    private static boolean master;
    /** E2（openBasicEffectMenu）是否真的跑过——o2 的早退分支不会留下任何日志。 */
    private static volatile boolean e2Ran;
    private static boolean opened;
    private static volatile boolean pollErrorLogged;

    /** 原厂右入口按钮（滤镜/风格化那个）上挂的监听，用来在「其它模式」时把点击转回原厂。 */
    private static View.OnClickListener entryProxy;
    private static boolean entryWired;

    private MasterEffectMenuProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.i(TAG, "probe install: marker=" + MARKER.exists());
        if (!MARKER.exists()) return;
        loader = classLoader;

        final Symbols symbols = Symbols.get();
        Log.guard(TAG, "presenter instance", () -> {
            Class<?> type = symbols.cls("CaptureParams");
            Log.i(TAG, "hooking constructors of " + type.getName());
            XposedBridge.hookAllConstructors(type, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject != null) presenter = param.thisObject;
                }
            });
        });

        Log.guard(TAG, "camera resume", () -> {
            Class<?> camera = XposedHelpers.findClass("com.oplus.camera.Camera", classLoader);
            XC_MethodHook hook = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    final Activity current = (Activity) param.thisObject;
                    activity = current;
                    View decor = current.getWindow().getDecorView();
                    decor.postDelayed(() -> logStockEntry(current), 2500);
                    decor.postDelayed(() -> logStockEntry(current), 6000);
                }
            };
            for (String name : new String[] {"onCreate", "onResume"}) {
                java.lang.reflect.Method method = findInHierarchy(camera, name);
                if (method != null) XposedBridge.hookMethod(method, hook);
            }
            poll();
            Log.i(TAG, "entry wiring enabled (auto=" + AUTO_MARKER.exists() + ")");
        });
        Log.i(TAG, "installed");
    }

    private static java.lang.reflect.Method findInHierarchy(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == 0) return m;
            }
        }
        return null;
    }

    private static void poll() {
        final Handler main = new Handler(Looper.getMainLooper());
        main.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    boolean now = isMasterMode();
                    if (now != master) {
                        master = now;
                        opened = false;
                        e2Ran = false;
                        Log.i(TAG, "master mode " + now);
                        if (now && AUTO_MARKER.exists()) {
                            main.postDelayed(MasterEffectMenuProbe::open, 2500);
                        }
                        if (!now) hidePanel();
                    }
                    if (now) wireEntryButton();
                } catch (Throwable error) {
                    if (!pollErrorLogged) {
                        pollErrorLogged = true;
                        Log.e(TAG, "mode poll", error);
                    }
                }
                main.postDelayed(this, 500);
            }
        }, 300);
    }

    /**
     * 把大师效果面板挂到原厂右侧那个「图层/风格化」按钮上：大师模式里点它开关面板，
     * 其它模式原样转回原厂监听器。相机切模式时可能重建按钮/重设监听，所以每 500ms 检查一次。
     */
    private static void wireEntryButton() {
        final Activity current = activity;
        if (current == null) return;
        View view = findById(current, "camera_menu_right_enter_button");
        if (view == null) return;
        try {
            Object info = XposedHelpers.callMethod(view, "getListenerInfo");
            final Object existing = XposedHelpers.getObjectField(info, "mOnClickListener");
            if (existing == entryProxy) return;
            final Object original = existing;
            if (entryProxy == null) {
                entryProxy = new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (!isMasterMode()) {
                            if (original instanceof View.OnClickListener) {
                                ((View.OnClickListener) original).onClick(v);
                            }
                            return;
                        }
                        togglePanel();
                    }
                };
            }
            view.setOnClickListener(entryProxy);
            Log.i(TAG, "entry wired: view=" + view.getClass().getSimpleName()
                    + " original=" + (original == null ? "null" : original.getClass().getName()));
        } catch (Throwable error) {
            if (!entryWired) {
                entryWired = true;
                Log.e(TAG, "wire entry", error);
            }
        }
    }

    /** 大师模式里点入口按钮：面板开着就收起，没开就调 E2 建出来。 */
    private static void togglePanel() {
        View panel = findPanel();
        if (panel != null && panel.getVisibility() == View.VISIBLE) {
            panel.setVisibility(View.GONE);
            Log.i(TAG, "entry: panel hidden");
            return;
        }
        Log.i(TAG, "entry: opening panel");
        opened = false;
        e2Ran = false;
        openWithRetry(3);
    }

    private static View findPanel() {
        Activity current = activity;
        if (current == null) return null;
        View panel = findById(current, "master_style_layout");
        if (panel == null) panel = findById(current, "master_effect_menu_layout");
        return panel;
    }

    private static View findById(Activity current, String name) {
        int id = current.getResources().getIdentifier(name, "id", "com.oplus.camera");
        return id == 0 ? null : current.findViewById(id);
    }

    private static void hidePanel() {
        View panel = findPanel();
        if (panel != null && panel.getVisibility() == View.VISIBLE) {
            panel.setVisibility(View.GONE);
            Log.i(TAG, "panel hidden (left master)");
        }
    }

    private static void open() {
        openWithRetry(0);
    }

    /**
     * 调 o2 打开原厂效果菜单。CaptureParams 实例是在相机启动后某个时刻才 new 出来的，
     * 进大师模式那一下不一定已经拿到，所以 presenter 为空时按 500ms 间隔重试，最多 40 次（20 秒）。
     */
    private static void openWithRetry(final int attempt) {
        if (opened) return;
        if (CLICK_MARKER.exists()) {
            opened = true;
            clickStockEntry();
            return;
        }
        Object target = presenter;
        if (target == null) {
            if (attempt == 0) Log.i(TAG, "open: presenter=null, waiting");
            if (attempt >= 40) {
                Log.i(TAG, "open: gave up, presenter still null");
                opened = true;
                return;
            }
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> openWithRetry(attempt + 1), 500);
            return;
        }
        Log.i(TAG, "open: presenter=" + target.getClass().getName() + " (attempt " + attempt + ")");
        try {
            hookMenuBuilder(target.getClass());
            if (attempt >= 3 && !e2Ran) {
                // o2 的早退分支（暂停 / 切换动画 / 预设未初始化）挡住了；直接调面板构建试试。
                Log.i(TAG, "calling E2 directly");
                XposedHelpers.callMethod(target, "E2");
                Log.i(TAG, "E2 direct returned");
            } else {
                XposedHelpers.callMethod(target, "o2");
                Log.i(TAG, "o2 returned");
            }
            if (!e2Ran && attempt < 6) {
                // o2 的早退分支（暂停 / 模式切换动画 / 预设未初始化）不会建面板，隔一会儿再试。
                new Handler(Looper.getMainLooper()).postDelayed(
                        () -> openWithRetry(attempt + 1), 1500);
                return;
            }
            opened = true;
            if (activity != null) {
                activity.getWindow().getDecorView().postDelayed(
                        () -> reportPanel(activity, "after o2"), 1500);
            }
        } catch (Throwable error) {
            Log.e(TAG, "o2 failed", error);
        }
    }

    /** 记录 E2（openBasicEffectMenu）跑完后 this.k 里到底建出了哪个面板。 */
    private static boolean builderHooked;

    private static void hookMenuBuilder(Class<?> presenterType) {
        if (builderHooked) return;
        builderHooked = true;
        try {
            java.lang.reflect.Method build = presenterType.getDeclaredMethod("E2");
            XposedBridge.hookMethod(build, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    e2Ran = true;
                    Log.i(TAG, "E2 before");
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object panel = XposedHelpers.getObjectField(param.thisObject, "k");
                        Log.i(TAG, "E2 after: k=" + (panel == null ? "null"
                                : panel.getClass().getName() + " view="
                                + describe(XposedHelpers.getObjectField(panel, "e"))));
                    } catch (Throwable error) {
                        Log.e(TAG, "E2 after", error);
                    }
                }
            });
            Log.i(TAG, "hooked E2");
        } catch (Throwable error) {
            Log.e(TAG, "hook E2", error);
        }
    }

    private static String describe(Object view) {
        if (!(view instanceof View)) return String.valueOf(view);
        View v = (View) view;
        int id = v.getId();
        String name = id == 0 ? "0" : v.getResources().getResourceEntryName(id);
        return v.getClass().getSimpleName() + " id=" + name + " vis=" + v.getVisibility()
                + " " + bounds(v);
    }

    /** 点原厂右入口按钮（滤镜/风格化那个），看它自己的点击流程会不会把效果栏打开。 */
    private static void clickStockEntry() {
        final Activity current = activity;
        if (current == null) { Log.i(TAG, "click: activity is null"); return; }
        current.runOnUiThread(() -> {
            try {
                ViewGroup root = (ViewGroup) current.findViewById(android.R.id.content);
                int id = current.getResources().getIdentifier(
                        "camera_menu_right_enter_button", "id", "com.oplus.camera");
                View view = id == 0 || root == null ? null : root.findViewById(id);
                Log.i(TAG, "click: view=" + (view == null ? "null" : view.getClass().getName()
                        + " visible=" + view.getVisibility() + " clickable=" + view.isClickable()));
                if (view == null) return;
                boolean ok = view.performClick();
                Log.i(TAG, "click: performClick=" + ok);
                Object listener = XposedHelpers.getObjectField(
                        XposedHelpers.callMethod(view, "getListenerInfo"), "mOnClickListener");
                Log.i(TAG, "click: listener=" + (listener == null ? "null"
                        : listener.getClass().getName()));
                current.getWindow().getDecorView().postDelayed(
                        () -> reportPanel(current, "after click"), 1500);
            } catch (Throwable error) {
                Log.e(TAG, "click stock entry", error);
            }
        });
    }

    private static void reportPanel(Activity current, String when) {
        try {
            for (String res : new String[] {"master_effect_menu_layout", "master_style_layout"}) {
                int id = current.getResources().getIdentifier(res, "id", "com.oplus.camera");
                View panel = id == 0 ? null : current.findViewById(id);
                Log.i(TAG, when + ": " + res + "=" + (panel == null ? "null"
                        : panel.getVisibility() + " " + bounds(panel)));
            }
        } catch (Throwable error) {
            Log.e(TAG, "report panel", error);
        }
    }

    private static void logStockEntry(Activity current) {
        try {
            ViewGroup root = (ViewGroup) current.findViewById(android.R.id.content);
            if (root == null) return;
            int id = current.getResources().getIdentifier(
                    "camera_menu_right_enter_button", "id", "com.oplus.camera");
            Log.i(TAG, "stock entry id=0x" + Integer.toHexString(id));
            if (id == 0) return;
            View view = root.findViewById(id);
            Log.i(TAG, "stock entry view=" + (view == null ? "null"
                    : view.getClass().getName() + " visible=" + view.getVisibility()
                    + " enabled=" + view.isEnabled() + " clickable=" + view.isClickable()
                    + " desc=" + view.getContentDescription()
                    + " bounds=" + bounds(view)));
        } catch (Throwable error) {
            Log.e(TAG, "stock entry lookup", error);
        }
    }

    private static String bounds(View view) {
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        return location[0] + "," + location[1] + " " + view.getWidth() + "x" + view.getHeight();
    }

    /** 给同包的 MasterFilterStrip 用：它已经在稳定地跟踪 Activity 与 CaptureParams。 */
    static Activity currentActivity() {
        return activity;
    }

    /** CaptureParams（`kf.n`）实例，没拿到就是 null。 */
    static Object currentCaptureParams() {
        return presenter;
    }

    private static boolean isMasterMode() {
        Object key = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("cb.a", loader), "b", MODE_KEY);
        Object manager = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("com.oplus.camera.data.DataManager", loader), "getInstance");
        Object value = XposedHelpers.callMethod(manager, "b", key, "common");
        return MASTER.equals(value);
    }
}
