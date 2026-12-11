package local.jiege.hook.wide;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/**
 * 广角 21mm 解锁（设置开关 wide_21mm）。
 *
 * <p>这台机器的广角主摄是 21mm（5.0mm 镜头 / 1-1.56" 底），但相机默认把它裁到 24mm
 * （EXIF DigitalZoomRatio=1.1429），设置里的"默认广角焦段"只有 24/28/35。21mm 不是另一颗
 * 镜头，是主摄不裁切的全画幅；对应相机内部的比例是 0.875（应用里 1.0 = 24mm）。
 *
 * <p>本类只做两件应用侧的事：
 * <ul>
 *   <li>往广角/变焦的 stop 列表里加 {@code 0.875(21)}，设置页和变焦条就会出现 21mm；</li>
 *   <li>把 SAT 的主摄/超广角分界从 1.0 改成 0.875，让 0.875 走主摄而不是超广角。</li>
 * </ul>
 * APS 侧另有一份同名 SAT 配置（native 解密），由 {@code natural_mode.cpp} 的
 * {@code patchApsSatRange} 在解密后按 {@code files/jiege/wide21} 标记改写；两者必须一起变，
 * 否则应用选了主摄、APS 仍按超广角处理。
 *
 * <p>关闭开关时只删标记、不装任何改写；相机重启后完全回到原厂列表和分界。
 */
public final class Wide21mm {
    private static final String TAG = "Wide21mm";
    private static final String CONFIG = "com.oplus.camera.configure.CameraConfig";
    private static final String MARKER = "/data/user/0/com.oplus.camera/files/jiege/wide21";
    private static final String STOP = "0.875(21)";

    /** 这些列表里的条目是 "比例(等效焦距)"；加 21mm 后设置页/变焦条会显示。 */
    private static final Set<String> LIST_KEYS = new HashSet<>();
    static {
        LIST_KEYS.add("com.oplus.available.wide.zoomvalues");
        LIST_KEYS.add("com.oplus.available.pro.wide.zoomvalues");
        LIST_KEYS.add("com.oplus.available.sat.all.zoomvalues");
        LIST_KEYS.add("com.oplus.available.none.sat.all.zoomvalues");
    }

    private static final String MAIN_RANGE = "com.oplus.sat.main.zoom.range";
    private static final String ULTRA_WIDE_RANGE = "com.oplus.sat.ultrawide.zoom.range";
    private static final float WIDE_21_RATIO = 0.875f;
    /** Hand the wide lens over a little below 21mm so 0.875 is unambiguously the main camera. */
    private static final float SAT_HANDOFF = 0.8f;
    private static final String DATA_MANAGER = "com.oplus.camera.data.DataManager";
    private static final String WIDE_LIST_PREF = "pref_wide_lens_focal_length_list";
    private static final String CUSTOM_WIDE_ZOOM_PREF = "pref_custom_wide_zoom_value_key";
    private static final String DEFAULT_ZOOM = "com.oplus.default.current.zoom.value";

    private Wide21mm() {}

    /** Called before the native library loads, so the APS decrypt hook sees the marker. */
    public static void prepareMarker() {
        syncNativeMarker();
    }

    public static void installCamera(ClassLoader classLoader) {
        syncNativeMarker();
        installListHook(classLoader);
        installForModeHook();
        installPreferenceHook(classLoader);
        installDefaultZoomHook(classLoader);
        installSatHook(classLoader);
        Log.i(TAG, "installed");
    }

    /** The raw config lists ("1(24),1.16(28),..."), read by ZoomValues.forMode on a cache miss. */
    private static void installListHook(ClassLoader classLoader) {
        Log.guard(TAG, "zoom stops", () -> {
            XposedHelpers.findAndHookMethod(CONFIG, classLoader, "u", String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!Settings.get(ModuleSettings.WIDE_21MM)) return;
                    Object key = param.args[0];
                    if (!(key instanceof String) || !LIST_KEYS.contains(key)) return;
                    Object result = param.getResult();
                    if (!(result instanceof List)) return;
                    List<?> list = (List<?>) result;
                    if (alreadyHasStop(list)) return;
                    List<Object> copy = new ArrayList<>(list);
                    copy.add(STOP);
                    param.setResult(copy);
                    Log.i(TAG, "stop added to " + key);
                }
            });
        });
    }

    /**
     * The settings page reads the parsed stops through ZoomValues.forMode, which caches them in a
     * static Hashtable. If the camera already asked for the photo stop list before this hook was
     * installed, the cache has the stock three entries and the raw-list hook never runs again.
     * Appending the parsed 0.875(21) here also covers that cached path.
     */
    private static void installForModeHook() {
        Log.guard(TAG, "zoom value cache", () -> {
            Symbols symbols = Symbols.get();
            Method forMode = symbols.method("ZoomValues.forMode");
            Log.i(TAG, "forMode hook installed: " + forMode.getDeclaringClass().getName()
                + "." + forMode.getName());
            XposedBridge.hookMethod(forMode, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!Settings.get(ModuleSettings.WIDE_21MM)) return;
                    Object mode = param.args[0];
                    Log.i(TAG, "forMode called: " + mode);
                    // Portrait and GR deliberately use their own 35/85 and 28/40 stops.
                    if ("portrait".equals(mode) || "gr".equals(mode)) return;
                    Object result = param.getResult();
                    if (!(result instanceof List)) return;
                    List<?> list = (List<?>) result;
                    if (alreadyHasStop(list)) return;
                    List<Object> copy = new ArrayList<>(list);
                    Object parsed = null;
                    try {
                        List<?> one = (List<?>) symbols.call("ZoomValues.parseWide", null,
                            Collections.singletonList(STOP));
                        if (one != null && !one.isEmpty()) parsed = one.get(0);
                    } catch (Throwable ignored) {
                    }
                    copy.add(parsed != null ? parsed : STOP);
                    param.setResult(copy);
                    Log.i(TAG, "stop added to forMode(" + mode + ")");
                }
            });
        });
    }

    /**
     * The "默认广角焦段" page prefers the stored {@code pref_wide_lens_focal_length_list} string
     * over the config list when that string is non-empty. Add 21mm there too, otherwise the page
     * keeps showing the old three entries even though the config list has the new stop.
     */
    private static void installPreferenceHook(ClassLoader classLoader) {
        Log.guard(TAG, "wide list preference", () -> {
            Class<?> dataKey = XposedHelpers.findClass("com.oplus.camera.data.DataKey", classLoader);
            XC_MethodHook hook = new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    boolean enabled = Settings.get(ModuleSettings.WIDE_21MM);
                    Object key = param.args[0];
                    if (key == null) return;
                    Object name;
                    try {
                        name = XposedHelpers.getObjectField(key, "f");
                    } catch (Throwable ignored) {
                        return;
                    }
                    if (!enabled) {
                        // Switch off: hide a value that an earlier enabled session persisted.
                        Object stored = param.getResult();
                        if (stored instanceof String) {
                            String text = (String) stored;
                            if (text.contains("0.875(")) {
                                if (CUSTOM_WIDE_ZOOM_PREF.equals(name)) {
                                    param.setResult("1(24)");
                                } else if (WIDE_LIST_PREF.equals(name)) {
                                    param.setResult(text.replace(",0.875(21)", "")
                                        .replace("0.875(21),", ""));
                                }
                            }
                        }
                        return;
                    }
                    if (CUSTOM_WIDE_ZOOM_PREF.equals(name)) {
                        Object selected = param.getResult();
                        if (selected instanceof String && !((String) selected).contains("0.875(")) {
                            param.setResult(STOP);
                            Log.i(TAG, "default focal length -> " + STOP);
                        }
                        return;
                    }
                    if (!WIDE_LIST_PREF.equals(name)) return;
                    Object result = param.getResult();
                    if (!(result instanceof String)) return;
                    String text = (String) result;
                    if (text.contains("0.875(")) return;
                    List<String> values = new ArrayList<>();
                    for (String part : text.split(",")) {
                        if (!part.trim().isEmpty()) values.add(part.trim());
                    }
                    values.add(STOP);
                    values.sort(Comparator.comparingDouble(Wide21mm::zoomRatio));
                    StringBuilder joined = new StringBuilder();
                    for (String value : values) {
                        if (joined.length() > 0) joined.append(',');
                        joined.append(value);
                    }
                    param.setResult(joined.toString());
                    Log.i(TAG, "stop added to pref: " + joined);
                }
            };
            XposedHelpers.findAndHookMethod(DATA_MANAGER, classLoader, "c", dataKey, hook);
            XposedHelpers.findAndHookMethod(DATA_MANAGER, classLoader, "b", dataKey,
                Object.class, hook);
        });
    }

    /**
     * The camera's own default zoom key. Reading it as 0.875 is what actually makes the wide lens
     * open at 21mm; the preference page only stores the user's choice.
     */
    private static void installDefaultZoomHook(ClassLoader classLoader) {
        Log.guard(TAG, "default zoom", () -> {
            XposedHelpers.findAndHookMethod(CONFIG, classLoader, "i", float.class, String.class,
                new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!Settings.get(ModuleSettings.WIDE_21MM)) return;
                        if (DEFAULT_ZOOM.equals(param.args[1])) {
                            param.setResult(WIDE_21_RATIO);
                            Log.i(TAG, "default zoom read -> " + WIDE_21_RATIO);
                        }
                    }
                });
        });
    }

    /**
     * 0.9× 档（{@code wide_21mm_stop}）也要把 SAT 分界挪到 {@link #SAT_HANDOFF}。
     *
     * <p>只开新开关时这里原本不生效：HAL 换镜头表（模块 {@code wide21.sh}）把换镜头点挪到 0.875，
     * 而 APS 解密配置里仍是 {@code ultrawide 0.6,1.0 / main 1.0,3.5}（2026-12-01 第 266 轮 dump 实测），
     * 也就是 **HAL 说 0.875 是主摄、APS 说 0.875 是超广角**。两层对不上时处理链会拿超广角的参数
     * 去处理主摄的帧，是 0.9× 偶发暗片（提亮/HDR 转换整段没跑）的头号嫌疑，所以两个开关共用同一份补丁。
     */
    private static boolean satHandoffEnabled() {
        try {
            // 第 266 轮曾把 WIDE_21MM_STOP 也算进来（让 APS 与 HAL 在 0.875 上一致），但 2026-12-01 晚
            // 干净包实测：把 APS 的 0.875 判成主摄后，0.9× 变成 **100% 暗片**（5/5、6/6，mean≈6.4，
            // hdrStat 1 / cvtm -1），而不打这条补丁时只有"会话第一张"会暗、后续正常。
            // 所以在弄清香为什么之前先回退：这条只认旧开关 WIDE_21MM，0.9× 不再触发。
            return Settings.get(ModuleSettings.WIDE_21MM);
        } catch (Throwable error) {
            Log.e(TAG, "SAT setting unreadable", error);
            return false;
        }
    }

    /** Move the app-side SAT handoff so 0.875 is routed to the main camera, not the ultra-wide. */
    private static void installSatHook(ClassLoader classLoader) {
        Log.guard(TAG, "SAT handoff", () -> {
            XposedHelpers.findAndHookMethod(CONFIG, classLoader, "f", String.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!satHandoffEnabled()) return;
                    Object key = param.args[0];
                    if (!(key instanceof String)) return;
                    Object result = param.getResult();
                    if (!(result instanceof float[])) return;
                    float[] range = (float[]) result;
                    if (range.length < 2) return;
                    float[] copy = range.clone();
                    if (MAIN_RANGE.equals(key) && copy[0] > SAT_HANDOFF) {
                        copy[0] = SAT_HANDOFF;
                    } else if (ULTRA_WIDE_RANGE.equals(key) && copy[1] > SAT_HANDOFF) {
                        copy[1] = SAT_HANDOFF;
                    } else {
                        return;
                    }
                    param.setResult(copy);
                    Log.i(TAG, "SAT " + key + " -> " + copy[0] + "," + copy[1]);
                }
            });
        });
    }

    /**
     * Native APS config patch reads this marker; create/delete it before the camera opens.
     *
     * <p>跟随 {@link #satHandoffEnabled()}：0.9× 档（{@code wide_21mm_stop}）与旧的 21mm 档
     * （{@code wide_21mm}）共用同一条 APS 补丁。只在状态变化时动文件，便于频繁调用。
     */
    static void syncNativeMarker() {
        File marker = new File(MARKER);
        try {
            boolean want = satHandoffEnabled();
            if (want == marker.exists()) return;
            if (want) {
                File parent = marker.getParentFile();
                if (parent != null) parent.mkdirs();
                if (marker.createNewFile() || marker.exists()) {
                    Log.i(TAG, "native marker present (APS SAT range -> " + SAT_HANDOFF + ")");
                }
            } else if (marker.delete()) {
                Log.i(TAG, "native marker removed");
            }
        } catch (Throwable error) {
            Log.e(TAG, "native marker sync failed", error);
        }
    }

    private static boolean alreadyHasStop(List<?> list) {
        for (Object item : list) {
            if (item instanceof String && ((String) item).startsWith("0.875(")) return true;
            if (item != null && String.valueOf(item).startsWith("0.875(")) return true;
        }
        return false;
    }

    private static double zoomRatio(Object item) {
        if (item instanceof String) {
            String text = (String) item;
            int open = text.indexOf('(');
            try {
                return Double.parseDouble(open > 0 ? text.substring(0, open) : text);
            } catch (NumberFormatException ignored) {
                return Double.MAX_VALUE;
            }
        }
        try {
            return XposedHelpers.getFloatField(item, "a");
        } catch (Throwable ignored) {
            return Double.MAX_VALUE;
        }
    }
}
