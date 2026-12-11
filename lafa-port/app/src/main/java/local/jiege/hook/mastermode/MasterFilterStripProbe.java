package local.jiege.hook.mastermode;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.io.File;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * 大师滤镜条诊断探针（第 61 轮，**调试注入，默认不装**）。
 *
 * <p>目标：一次上机把「原厂那套滤镜条（名牌 + 圆点 + 左右滑）」在大师模式里的真实状态问清楚：
 * <ol>
 *   <li>lafa 的 IPU 到底有没有下发 master 滤镜组（`sProFilterGroup` / `sMasterFilterSize` 非空？）；</li>
 *   <li>原厂自己会不会建 / 显示 {@code ig/h}（效果栏一开就该有，见 `FilterSource.showFilterUi`）；</li>
 *   <li>滑块条本体 `p0` 在不在、可不可见、有没有盖住取景框；</li>
 *   <li>名牌文字是谁写的、写成了什么。</li>
 * </ol>
 *
 * <p>开关：marker {@code files/jiege/master_strip_probe}。没有它完全不装任何钩子。
 * 验收后删 marker（或直接删本文件）即可。
 */
public final class MasterFilterStripProbe {
    private static final String TAG = "MasterStrip";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File MARKER = new File(ROOT, "master_strip_probe");
    /** 每帧都会调的钩子只打前几条，避免刷屏。 */
    private static final java.util.Set<String> SEEN = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private static ClassLoader loader;
    private static Activity activity;
    private static boolean dumped;

    private MasterFilterStripProbe() {}

    public static void installCamera(ClassLoader classLoader) {
        if (!MARKER.exists()) {
            Log.i(TAG, "probe off (no marker)");
            return;
        }
        loader = classLoader;
        Log.i(TAG, "probe installing");
        Log.guard(TAG, "filter group", () -> hookFilterGroup(classLoader));
        Log.guard(TAG, "presenter", () -> hookPresenter(classLoader));
        Log.guard(TAG, "style strip", () -> hookStyleStrip(classLoader));
        Log.guard(TAG, "filter menu", () -> hookFilterMenu(classLoader));
        Log.guard(TAG, "camera resume", () -> hookResume(classLoader));
        Log.guard(TAG, "strip touch", () -> hookStripTouch(classLoader));
        Log.i(TAG, "probe installed");
    }

    /** IPU 下发的滤镜组：有没有 "master" 这一档、多少条。 */
    private static void hookFilterGroup(ClassLoader classLoader) {
        Class<?> manager = XposedHelpers.findClassIfExists(
            "com.oplus.camera.filter.FilterGroupManager", classLoader);
        if (manager == null) {
            Log.i(TAG, "FilterGroupManager not found");
            return;
        }
        for (java.lang.reflect.Method m : manager.getDeclaredMethods()) {
            if (!m.getName().startsWith("initFilterGroup") && !"initFromIpu".equals(m.getName())) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    StringBuilder sb = new StringBuilder("group ").append(param.method.getName()).append('(');
                    for (Object arg : param.args) {
                        if (arg instanceof String) sb.append(arg);
                        else if (arg instanceof List) sb.append("list=").append(((List<?>) arg).size());
                        else if (arg != null && arg.getClass() == Integer.class) sb.append(arg);
                        sb.append(',');
                    }
                    sb.append(')');
                    Log.i(TAG, sb.toString());
                    logGroups(manager);
                }
            });
        }
    }

    /** 把 master / style / filter 三个组的条数打出来（这是「条里有没有内容」的直接答案）。 */
    private static void logGroups(Class<?> manager) {
        for (String[] f : new String[][] {
            {"sProFilterGroup", "master"}, {"sStyleFilterGroup", "style"}, {"sFilterGroup", "photo"}}) {
            try {
                Object group = XposedHelpers.getStaticObjectField(manager, f[0]);
                Object types = group == null ? null
                    : XposedHelpers.callMethod(group, "getTypeList", Boolean.FALSE);
                int size = types instanceof List ? ((List<?>) types).size() : -1;
                String head = "";
                if (types instanceof List && size > 0) {
                    List<?> list = (List<?>) types;
                    head = " head=" + list.subList(0, Math.min(3, size));
                }
                Log.i(TAG, "group " + f[1] + " size=" + size + head);
            } catch (Throwable error) {
                Log.i(TAG, "group " + f[1] + " unreadable: " + error);
            }
        }
        try {
            Log.i(TAG, "sMasterFilterSize=" + XposedHelpers.getStaticIntField(manager, "sMasterFilterSize"));
        } catch (Throwable ignored) {
        }
    }

    /** FilterPresenter：列表数量、当前下标、当前名字、重建入口。 */
    private static void hookPresenter(ClassLoader classLoader) {
        Class<?> presenter = XposedHelpers.findClassIfExists("gg.p", classLoader);
        if (presenter == null) {
            Log.i(TAG, "gg.p not found");
            return;
        }
        hookLogged(presenter, "k2", "types");       // 滤镜类型列表
        hookLogged(presenter, "X1", "index");       // 当前项下标
        hookLogged(presenter, "d2", "name");        // 当前项名字
        hookLogged(presenter, "n2", "count");       // 数量
        XposedBridge.hookAllMethods(presenter, "L3", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Log.i(TAG, "gg/p.L3(" + param.args[0] + ")");
            }
        });
    }

    /** 只打第一次出现的值，避免每帧刷屏。 */
    private static void hookLogged(Class<?> type, String name, String label) {
        try {
            XposedBridge.hookAllMethods(type, name, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object result = param.getResult();
                    String text = result instanceof List
                        ? "list=" + ((List<?>) result).size()
                        : String.valueOf(result);
                    if (!SEEN.add(label + "=" + text)) return;
                    Log.i(TAG, "gg/p." + name + " -> " + text);
                }
            });
        } catch (Throwable error) {
            Log.i(TAG, "hook gg/p." + name + " failed: " + error);
        }
    }

    /** ig/h：建条、显示、写名牌、收起。 */
    private static void hookStyleStrip(ClassLoader classLoader) {
        Class<?> strip = XposedHelpers.findClassIfExists("ig.h", classLoader);
        if (strip == null) {
            Log.i(TAG, "ig.h not found");
            return;
        }
        XposedBridge.hookAllMethods(strip, "g", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Log.i(TAG, "ig/h.g(" + param.args[0] + "," + param.args[1] + "," + param.args[2] + ")");
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                logViews(strip, param.thisObject, "after g");
            }
        });
        XposedBridge.hookAllMethods(strip, "v", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Log.i(TAG, "ig/h.v(" + param.args[0] + ")");
            }
        });
        XposedBridge.hookAllMethods(strip, "z", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Log.i(TAG, "ig/h.z(" + param.args[0] + ")");
            }
        });
        XposedBridge.hookAllMethods(strip, "e", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                Log.i(TAG, "ig/h.e(" + param.args[0] + "," + param.args[1] + ")");
            }
        });
    }

    private static void logViews(Class<?> strip, Object instance, String when) {
        for (String[] f : new String[][] {
            {"d", "p0"}, {"h", "name"}, {"g", "dots"}, {"e", "back"}}) {
            try {
                Object value = XposedHelpers.getObjectField(instance, f[0]);
                if (!(value instanceof View)) {
                    Log.i(TAG, when + " " + f[1] + "=" + value);
                    continue;
                }
                View view = (View) value;
                int[] at = new int[2];
                view.getLocationOnScreen(at);
                Log.i(TAG, when + " " + f[1] + "=" + view.getClass().getSimpleName()
                    + " vis=" + view.getVisibility() + " " + at[0] + "," + at[1]
                    + " " + view.getWidth() + "x" + view.getHeight()
                    + (view instanceof TextView ? " text=" + ((TextView) view).getText() : ""));
            } catch (Throwable error) {
                Log.i(TAG, when + " " + f[1] + " unreadable: " + error);
            }
        }
    }

    /** 我们自己的滤镜条入口（LegacyFilterPanel 走 FilterMenu.show）也记一条，区分两套 UI。 */
    private static void hookFilterMenu(ClassLoader classLoader) {
        try {
            // FilterMenu 是混淆类，靠 Symbols 的指纹找，别硬编码类名。
            java.lang.reflect.Method show = Symbols.get().method("FilterMenu.show");
            XposedBridge.hookMethod(show, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Log.i(TAG, "FilterMenu.show(" + param.args[0] + "," + param.args[1] + ")");
                }
            });
        } catch (Throwable error) {
            Log.i(TAG, "FilterMenu.show hook skipped: " + error);
        }
    }

    /**
     * 滑块条本体 p0 到底收不收得到手势：挂 onTouchEvent，只记 DOWN/UP（滑动时 MOVE 太多）。
     * 收不到就是被上面那层效果栏吃掉了。
     */
    private static void hookStripTouch(ClassLoader classLoader) {
        Class<?> strip = XposedHelpers.findClassIfExists(
            "com.oplus.camera.feature.filter.view.p0", classLoader);
        if (strip == null) {
            Log.i(TAG, "p0 not found");
            return;
        }
        try {
            XposedBridge.hookAllMethods(strip, "onTouchEvent", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object event = param.args[0];
                    if (event == null) return;
                    try {
                        int action = (Integer) XposedHelpers.callMethod(event, "getActionMasked");
                        if (action != 0 && action != 1) return;
                        float x = (Float) XposedHelpers.callMethod(event, "getX");
                        float y = (Float) XposedHelpers.callMethod(event, "getY");
                        Log.i(TAG, "p0 touch action=" + action + " x=" + x + " y=" + y);
                    } catch (Throwable ignored) {
                    }
                }
            });
            Log.i(TAG, "hooked p0.onTouchEvent");
        } catch (Throwable error) {
            Log.i(TAG, "hook p0 touch failed: " + error);
        }
    }

    /** 进大师后 3 秒把整棵视图树里和滤镜条有关的节点打一遍（一次就够）。 */
    private static void hookResume(ClassLoader classLoader) {
        Class<?> camera = XposedHelpers.findClassIfExists("com.oplus.camera.Camera", classLoader);
        if (camera == null) return;
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                final Activity current = (Activity) param.thisObject;
                activity = current;
                if (dumped) return;
                dumped = true;
                new Handler(Looper.getMainLooper()).postDelayed(
                    () -> dumpTree(current), 12000);
            }
        };
        for (String name : new String[] {"onCreate", "onResume"}) {
            for (Class<?> c = camera; c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals(name) || m.getParameterTypes().length != 0) continue;
                    try {
                        XposedBridge.hookMethod(m, hook);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static void dumpTree(Activity current) {
        try {
            ViewGroup root = (ViewGroup) current.findViewById(android.R.id.content);
            if (root == null) return;
            StringBuilder sb = new StringBuilder();
            walk(root, sb, 0);
            for (String line : sb.toString().split("\n")) Log.i(TAG, "tree " + line);
        } catch (Throwable error) {
            Log.e(TAG, "dump tree", error);
        }
    }

    private static void walk(View view, StringBuilder sb, int depth) {
        if (depth > 22) return;
        if (view.getVisibility() != View.GONE || depth < 6) {
            int id = view.getId();
            String name = id == 0 ? "" : safeName(view, id);
            String tag = view.getClass().getSimpleName();
            boolean interesting = name.contains("filter") || name.contains("effect") || name.contains("style")
                || name.contains("p0") || tag.contains("Filter") || tag.contains("Effect");
            if (interesting) {
                int[] at = new int[2];
                view.getLocationOnScreen(at);
                sb.append(indent(depth)).append(tag).append(" id=").append(name)
                  .append(" vis=").append(view.getVisibility())
                  .append(' ').append(at[0]).append(',').append(at[1])
                  .append(' ').append(view.getWidth()).append('x').append(view.getHeight())
                  .append(view instanceof TextView ? " text=" + ((TextView) view).getText() : "")
                  .append('\n');
            }
        }
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) walk(group.getChildAt(i), sb, depth + 1);
    }

    private static String safeName(View view, int id) {
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "0x" + Integer.toHexString(id);
        }
    }

    private static String indent(int depth) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) sb.append("  ");
        return sb.toString();
    }
}
