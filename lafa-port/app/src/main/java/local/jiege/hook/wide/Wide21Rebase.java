package local.jiege.hook.wide;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * 21/24/28/35 重定基·应用侧（第六十轮实验，默认关）。
 *
 * <p>背景：24mm 不是另一颗镜头，是主摄（原生 21mm）的 1.1429× 裁切。照片模式 1x 的裁切在
 * HAL/ISP 的 zoom crop 层，应用层加请求标签只能「放开 1x」或「全不裁」，
 * 做不出 1.14×=24 这种线性重定基。这一类的另一半是 HAL 表
 * {@code /odm/etc/camera/CameraHWConfiguration.config} 的 {@code [EquivalentFocalLengthIn35mmSAT]}
 * ——如果 HAL 用它把 zoom 比例换算成裁切，那么把整段按 21/24 缩放后，比例 1.0 就是 21mm、
 * 1.1429 是 24mm、1.3333 是 28mm、1.6667 是 35mm。
 *
 * <p>本类只改<b>应用侧的焦段列表</b>（设置页「默认广角焦段」和变焦缓存），让这些比例能选到、
 * 标签对得上；HAL 表由 {@code artifacts/wide21/rebase.sh} 用 bind mount 挂，不动 /odm 原文件。
 * <b>不改 SAT 分界</b>（0.6–1.0 超广角、1.0+ 主摄保持原厂）。
 *
 * <p>生效：模块设置 {@code wide_21mm_rebase} 或 marker {@code files/jiege/wide21r}（marker 优先）。
 * 关掉时一行都不执行，相机完全按原厂列表。相机重启后生效。
 */
public final class Wide21Rebase {
    private static final String TAG = "Wide21Rebase";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/wide21r");
    private static final String CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String DATA_MANAGER = "com.oplus.camera.data.DataManager";
    private static final String WIDE_LIST_PREF = "pref_wide_lens_focal_length_list";

    /** 主摄 21mm 为 1.0：24/28/35 的线性重定基。 */
    private static final List<String> WIDE_STOPS =
        Collections.unmodifiableList(Arrays.asList("1(21)", "1.1429(24)", "1.3333(28)", "1.6667(35)"));
    /** 人像只有广角与 35mm 两档，35mm 变成 1.6667。 */
    private static final List<String> PORTRAIT_STOPS =
        Collections.unmodifiableList(Arrays.asList("1(21)", "1.6667(35)"));

    private static final String CONFIG_WIDE = "com.oplus.available.wide.zoomvalues";
    private static final String CONFIG_PRO_WIDE = "com.oplus.available.pro.wide.zoomvalues";
    private static final String CONFIG_PORTRAIT_WIDE = "com.oplus.available.portrait.wide.zoomvalues";

    private static Symbols symbols;
    private static List<Object> parsedWide;
    private static List<Object> parsedPortrait;

    private Wide21Rebase() {}

    public static void installCamera(ClassLoader classLoader) {
        symbols = Symbols.get();
        Log.guard(TAG, "zoom stops", () -> installListHook(classLoader));
        Log.guard(TAG, "zoom value cache", Wide21Rebase::installForModeHook);
        Log.guard(TAG, "wide list preference", () -> installPreferenceHook(classLoader));
        Log.i(TAG, "installed, setting=" + Settings.get(ModuleSettings.WIDE_21MM_REBASE)
            + " marker=" + (MARKER.exists() ? "on" : "off"));
    }

    private static boolean enabled() {
        return MARKER.exists() || Settings.get(ModuleSettings.WIDE_21MM_REBASE);
    }

    /** The raw config lists ("1(24),1.16(28),1.45(35)") that ZoomValues.forMode reads. */
    private static void installListHook(ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod(CONFIG, classLoader, "u", String.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!enabled()) return;
                Object key = param.args[0];
                if (!(key instanceof String)) return;
                Object result = param.getResult();
                if (!(result instanceof List)) return;
                List<String> stops;
                if (CONFIG_WIDE.equals(key) || CONFIG_PRO_WIDE.equals(key)) stops = WIDE_STOPS;
                else if (CONFIG_PORTRAIT_WIDE.equals(key)) stops = PORTRAIT_STOPS;
                else return;
                if (same(result, stops)) return;
                param.setResult(new ArrayList<>(stops));
                Log.i(TAG, key + " -> " + stops);
            }
        });
    }

    /**
     * The parsed stops are cached statically by ZoomValues, so a camera that already asked for the
     * photo list before this hook was installed keeps the stock three entries. Recognise the stock
     * ratios (1.0 / 1.16 / 1.45, or 1.0 / 1.45 for portrait) and swap in the parsed rebased stops.
     */
    private static void installForModeHook() {
        Method forMode = symbols.method("ZoomValues.forMode");
        XposedBridge.hookMethod(forMode, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!enabled()) return;
                Object result = param.getResult();
                if (!(result instanceof List)) return;
                List<?> list = (List<?>) result;
                List<String> stops = stockSignature(list);
                if (stops == null) return;
                List<Object> parsed = parsed(stops);
                if (parsed == null || parsed.isEmpty()) return;
                param.setResult(new ArrayList<>(parsed));
                Log.i(TAG, "forMode(" + param.args[0] + ") -> " + stops + " (was " + list.size() + " stops)");
            }
        });
    }

    /** The "默认广角焦段" page prefers the stored string over the config list. */
    private static void installPreferenceHook(ClassLoader classLoader) {
        Class<?> dataKey = XposedHelpers.findClass("com.oplus.camera.data.DataKey", classLoader);
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!enabled()) return;
                Object key = param.args[0];
                if (key == null) return;
                Object name;
                try {
                    name = XposedHelpers.getObjectField(key, "f");
                } catch (Throwable ignored) {
                    return;
                }
                if (!WIDE_LIST_PREF.equals(name)) return;
                Object result = param.getResult();
                if (!(result instanceof String)) return;
                String text = (String) result;
                String stops = join(WIDE_STOPS);
                if (stops.equals(text)) return;
                // Keep a stored custom list only if it already uses the rebased stops.
                if (text.contains("1.1429(") && text.contains("1.6667(")) return;
                param.setResult(stops);
                Log.i(TAG, WIDE_LIST_PREF + " -> " + stops + " (was " + text + ")");
            }
        };
        XposedHelpers.findAndHookMethod(DATA_MANAGER, classLoader, "c", dataKey, hook);
        XposedHelpers.findAndHookMethod(DATA_MANAGER, classLoader, "b", dataKey, Object.class, hook);
    }

    /** Stock wide list ratios -> the rebased stops they should become; null when not the stock list. */
    private static List<String> stockSignature(List<?> list) {
        if (list.size() == 3 && ratio(list, 0) == 1.0f && near(ratio(list, 1), 1.16f) && near(ratio(list, 2), 1.45f)) {
            return WIDE_STOPS;
        }
        if (list.size() == 2 && ratio(list, 0) == 1.0f && near(ratio(list, 1), 1.45f)) {
            return PORTRAIT_STOPS;
        }
        return null;
    }

    private static float ratio(List<?> list, int index) {
        Object item = list.get(index);
        if (item instanceof String) {
            String text = (String) item;
            int open = text.indexOf('(');
            try {
                return Float.parseFloat(open > 0 ? text.substring(0, open) : text);
            } catch (NumberFormatException ignored) {
                return -1f;
            }
        }
        try {
            return XposedHelpers.getFloatField(item, "a");
        } catch (Throwable ignored) {
            return -1f;
        }
    }

    private static boolean near(float value, float expected) {
        return Math.abs(value - expected) < 0.02f;
    }

    /** Parsed stop objects for a stop list, cached; the caller gets its own copy. */
    private static synchronized List<Object> parsed(List<String> stops) {
        boolean wide = stops == WIDE_STOPS;
        List<Object> cached = wide ? parsedWide : parsedPortrait;
        if (cached == null) {
            Object result = null;
            try {
                result = symbols.call("ZoomValues.parseWide", null, new ArrayList<>(stops));
            } catch (Throwable error) {
                Log.e(TAG, "parseWide", error);
                return null;
            }
            if (!(result instanceof List)) return null;
            //noinspection unchecked
            cached = new ArrayList<>((List<Object>) result);
            if (wide) parsedWide = cached;
            else parsedPortrait = cached;
        }
        return cached;
    }

    private static boolean same(Object raw, List<String> stops) {
        if (!(raw instanceof List) || ((List<?>) raw).size() != stops.size()) return false;
        List<?> list = (List<?>) raw;
        for (int i = 0; i < stops.size(); i++) {
            if (!stops.get(i).equals(String.valueOf(list.get(i)))) return false;
        }
        return true;
    }

    private static String join(List<String> stops) {
        StringBuilder text = new StringBuilder();
        for (String stop : stops) {
            if (text.length() > 0) text.append(',');
            text.append(stop);
        }
        return text.toString();
    }
}
