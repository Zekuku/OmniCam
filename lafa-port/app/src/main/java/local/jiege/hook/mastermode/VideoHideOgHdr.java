package local.jiege.hook.mastermode;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.Iterator;
import java.util.List;
import local.jiege.hook.common.Log;

/**
 * 片门全开时隐藏视频「格式」菜单里的 HDR / LOG 选项（marker files/jiege/video_hide_og_hdr，默认关）。
 *
 * <p>机制（第97轮只读探针 FmtMenuProbe 实测确证）：
 * {@code vo.b.getVisibleItemList()} 是格式菜单的显示源——它 new 一个 ArrayList，
 * 只把 {@code vo/c.k == true} 的项加进去；UI 显示这个列表。
 *
 * <p>判断当前尺寸的方式（第98轮修正）：
 * 不能只靠 {@code sq.k.L0} 记录——切回 4K 时 L0 不一定被调用，缓存会停在 open_gate，
 * 导致 4K 也被过滤（实测回归：4K 下 LOG 旁的说明按钮被误删）。
 * 现在改为在过滤前**实时读 DataManager 里的当前视频尺寸**（照 {@code sq.k.P0} 的读法）：
 * {@code sqk.w -> n6.r5()/c2()} + {@code Util.P(key,cameraId)} + {@code DataManager.b(key, default)}。
 * 读不到就不过滤（宁可让 OG 露出 HDR，也不误伤 4K）。
 *
 * <p>只移除返回列表里的 hdr/log 项；不碰相机链路、不改 vo/c 字段、不改录像参数。
 */
public final class VideoHideOgHdr {
    private static final String TAG = "HideOgHdr";
    /** 反向开关：存在这个 marker 时完全不改菜单（恢复原厂 HDR/LOG）。默认不存在 = 功能生效。 */
    private static final File OPT_OUT =
        new File("/data/user/0/com.oplus.camera/files/jiege/video_show_og_hdr");
    private static final String OPEN_GATE = "video_size_open_gate";
    private static final String FORMAT_KEY = "pref_master_video_format_key";
    private static volatile Object sqk;
    private static volatile String lastL0Size = "";

    private VideoHideOgHdr() {}

    public static void installCamera(ClassLoader loader) {
        if (OPT_OUT.exists()) return;
        // 只缓存实例：不动 L0 返回值（保留 VideoOpenGateFps 的帧率隐藏）
        Log.guard(TAG, "L0", () -> XposedHelpers.findAndHookMethod(
            "sq.k", loader, "L0", String.class, String.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    sqk = p.thisObject;
                    if (p.args[0] != null) lastL0Size = String.valueOf(p.args[0]);
                }
            }));
        // K() 在相机启动时必调一次，用它兜底拿到 sq.k 实例
        Log.guard(TAG, "K", () -> XposedHelpers.findAndHookMethod(
            "sq.k", loader, "K", String.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    sqk = p.thisObject;
                }
            }));
        Log.guard(TAG, "visible", () -> XposedHelpers.findAndHookMethod(
            "vo.b", loader, "getVisibleItemList", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    String key;
                    try {
                        key = String.valueOf(XposedHelpers.callMethod(p.thisObject, "getOptionKey"));
                    } catch (Throwable ignore) {
                        return;
                    }
                    if (!FORMAT_KEY.equals(key)) return;
                    // 实时读，不用缓存；读不到返回空 -> 不过滤
                    if (!OPEN_GATE.equals(currentVideoSize())) return;
                    Object result = p.getResult();
                    if (!(result instanceof List)) return;
                    List<?> list = (List<?>) result;
                    java.util.List<String> removed = new java.util.ArrayList<>();
                    Iterator<?> it = list.iterator();
                    while (it.hasNext()) {
                        Object item = it.next();
                        if (item == null) continue;
                        String value;
                        try {
                            value = String.valueOf(XposedHelpers.getObjectField(item, "b"));
                        } catch (Throwable ignore) {
                            continue;
                        }
                        if ("hdr".equals(value) || "log".equals(value)) {
                            try {
                                it.remove();
                                removed.add(value);
                            } catch (Throwable error) {
                                Log.i(TAG, "remove failed for " + value + ": " + error);
                            }
                        }
                    }
                    if (!removed.isEmpty()) Log.i(TAG, "removed " + removed + " for " + OPEN_GATE);
                }
            }));
        Log.i(TAG, "installed (default on), opt-out=" + OPT_OUT.getPath());
    }

    /**
     * 实时读当前视频尺寸；失败返回空串（调用方据此不过滤）。
     * 读法照 sq.k.P0：sq.k 继承 zq/g，取其 w 字段（n6）-> 尺寸 DataKey -> DataManager。
     */
    private static String currentVideoSize() {
        Object host = sqk;
        if (host == null) return lastL0Size;
        try {
            Object n6 = XposedHelpers.getObjectField(host, "w");
            if (n6 == null) return lastL0Size;
            Object sizeKeyName = XposedHelpers.callMethod(n6, "r5");
            Object dataKey = XposedHelpers.callMethod(n6, "c2");
            if (sizeKeyName == null || dataKey == null) return lastL0Size;
            Object camera = XposedHelpers.getObjectField(host, "g");
            int cameraId = camera == null
                ? 0 : ((Number) XposedHelpers.callMethod(camera, "getCameraId")).intValue();
            String defaultSize = String.valueOf(XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("com.oplus.camera.util.Util", host.getClass().getClassLoader()),
                "P", sizeKeyName, cameraId));
            Object dm = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("com.oplus.camera.data.DataManager",
                    host.getClass().getClassLoader()), "getInstance");
            Object value = XposedHelpers.callMethod(dm, "b", dataKey, defaultSize);
            return value == null ? lastL0Size : String.valueOf(value);
        } catch (Throwable error) {
            // 读不到就不用缓存兜底，避免误伤别的尺寸
            Log.i(TAG, "size read failed: " + error);
            return "";
        }
    }
}
