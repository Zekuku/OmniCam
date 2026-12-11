package local.jiege.hook.common;

/**
 * 相机设置里的「超清优先」。
 *
 * <p>它存在相机的 DataManager 键 {@code pref_capture_resolution_list} 里（开 = "high"，关 =
 * "standard"），会话里由 {@code BaseMode.uc()} 折算成 {@code paramsHolder->full_bining_qbc_open}，
 * 也正是 25M 决策节点 ALGO_HR_REAR_50M 的 eq1 条件。25MP 的干预（强制放大标记、主摄/长焦的落盘
 * 尺寸）只在它为 "high" 时生效；相机里没开「超清优先」就保持原厂 12.5MP。
 *
 * <p>读的是相机自己的 DataKey（{@code DataKeys.prefs}），500 ms 内复用上次结果；读失败按「没开」
 * 处理（原厂行为），只记一次日志。
 */
public final class HighResolution {
    private static final String TAG = "HighResolution";
    /** 相机「超清优先」的偏好名（App 里 DataKey 的 x4 常量）。 */
    private static final String PREF = "pref_capture_resolution_list";
    private static final String HIGH = "high";
    private static final String STOCK = "standard";
    private static final long CHECK_MS = 500;

    private static ClassLoader loader;
    private static long checkedAt;
    private static boolean high;
    private static Boolean announced;
    private static boolean failed;

    private HighResolution() {}

    public static void install(ClassLoader classLoader) {
        loader = classLoader;
    }

    /** True while the camera's 「超清优先」 is on; false when it is off or cannot be read. */
    public static synchronized boolean on() {
        long now = System.currentTimeMillis();
        if (checkedAt != 0 && now - checkedAt < CHECK_MS) return high;
        checkedAt = now;
        if (loader == null) return false;
        boolean value = false;
        try {
            Symbols symbols = Symbols.get();
            Object key = symbols.call("DataKeys.prefs", null, String.class, PREF);
            value = HIGH.equals(DataStore.get(symbols, loader, key, STOCK));
        } catch (Throwable error) {
            if (!failed) {
                failed = true;
                Log.e(TAG, "read " + PREF, error);
            }
        }
        if (announced == null || announced != value) {
            announced = value;
            Log.i(TAG, "超清优先 " + (value ? "on" : "off (stock 12.5MP)"));
        }
        high = value;
        return high;
    }
}
