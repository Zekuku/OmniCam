package local.jiege.hook.mastermode;

import android.content.Context;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * 把本机滤镜引擎没有下发的原厂大师胶片滤镜补进大师滤镜组（第 64 轮）。
 *
 * <p>背景：原厂相机代码里认识这些大师滤镜（`ig/h` 的铭牌白名单、`FilterHelper`
 * 的拍照滤镜编号都包含它们），但 lafa 的 IPU 只给大师组下发了 19 项，其中没有
 * Portra/和光、800T、正片、反差黑白、CCD —— 所以参考机上能看到的“和光 / Portra 胶片”
 * 铭牌在本机永远出不来。
 *
 * <p>三项依赖都已核对：
 * <ol>
 *   <li><b>LUT 文件</b>：`/odm/etc/camera/meishe_lut/` 下存在（缺失的不添加，避免黑卡）；</li>
 *   <li><b>拍照滤镜编号</b>：`FilterHelper.sFilterPathConvertMap` 里本来就有这些类型
 *       （`800t_master.bin`、`portra400_master.bin`、`positive_master.bin`、
 *       `blackandwhite_HC_master.bin`、`ccd_base_cold/warm.bin`），不借号；</li>
 *   <li><b>名称资源</b>：用原厂自己的字符串（和光 / 800T 胶片 / 正片 胶片 /
 *       TX400 胶片 / CCD）。</li>
 * </ol>
 *
 * <p>只动大师组 `sProFilterGroup`，照片/人像/夜景等组一律不碰。
 * 开关：marker `files/jiege/master_stock_filters_off` 可关；默认启用，
 * 但**运行时逐项检查 LUT 文件存在**，缺文件的那一项不会出现。
 */
public final class MasterStockFilters {
    private static final String TAG = "MasterStockFilters";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File OFF = new File(ROOT, "master_stock_filters_off");
    private static final String GROUP_MANAGER = "com.oplus.camera.filter.FilterGroupManager";
    private static final String LUT_DIR = "/odm/etc/camera/meishe_lut/";
    private static final String CAMERA = "com.oplus.camera";

    /**
     * 类型 -> 名称资源。插入顺序即显示顺序（都放在大师组末尾，紧跟原有 19 项之后）。
     *
     * <p>`portra400_master.bin` 排在第一位：参考截图里的“和光 / Portra 胶片”就是它。
     */
    private static final Map<String, String> FILTERS = new LinkedHashMap<>();

    static {
        FILTERS.put("portra400_master.bin", "camera_filter_oplus_he_guang");            // 和光
        FILTERS.put("800t_master.bin", "camera_filter_oplus_ni_hong_film_hint");        // 800T 胶片
        FILTERS.put("positive_master.bin", "camera_filter_oplus_nong_yu_film_hint");    // 正片 胶片
        FILTERS.put("blackandwhite_HC_master.bin", "camera_filter_oplus_fanchaheibai_film_hint"); // TX400 胶片
        FILTERS.put("ccd_base_cold.bin", "camera_filter_oplus_ccd_film_hint");          // CCD
        FILTERS.put("ccd_base_warm.bin", "camera_filter_oplus_ccd_film_hint");
    }

    private MasterStockFilters() {}

    public static void installCamera(ClassLoader classLoader) {
        // M1.0a：大师关 + XPAN 关（stock）时不得往大师组注入。XPAN 开时保持旧行为，
        // 否则 XPAN 的物理滤镜列表会被弄空。OFF marker 仍然有效。
        if (MasterX10Controller.stock()) {
            Log.i(TAG, "stock state: master filters not injected");
            return;
        }
        // M1.1a：master 请求但功能未启用（master=true、masterEnabled=false）时同样不注入。
        // XPAN 单开仍需注入（物理滤镜轮），所以这里用 masterFilterCarrier() 而不是 !stock()。
        if (!MasterX10Controller.masterFilterCarrier()) {
            Log.i(TAG, "master not enabled: master filters not injected (receipt="
                + MasterX10Controller.receipt() + ")");
            return;
        }
        if (OFF.exists()) {
            Log.i(TAG, "stock master filters off (marker)");
            return;
        }
        try {
            Class<?> manager = XposedHelpers.findClass(GROUP_MANAGER, classLoader);
            for (String name : new String[] {"initFromIpu", "initFilterGroupFromIpu"}) {
                XposedBridge.hookAllMethods(manager, name, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        Context context = null;
                        for (Object arg : param.args) if (arg instanceof Context) context = (Context) arg;
                        inject(manager, context);
                    }
                });
            }
            Log.i(TAG, "installed");
        } catch (Throwable error) {
            Log.e(TAG, "install failed", error);
        }
    }

    private static void inject(Class<?> manager, Context context) {
        if (context == null) return;
        try {
            Object group = XposedHelpers.getStaticObjectField(manager, "sProFilterGroup");
            if (group == null) return;
            @SuppressWarnings("unchecked")
            List<String> types = (List<String>) XposedHelpers.getObjectField(group, "mBackTypeList");
            if (types == null) return;
            int added = 0;
            for (Map.Entry<String, String> entry : FILTERS.entrySet()) {
                String type = entry.getKey();
                if (types.contains(type)) continue;
                if (!present(type)) {
                    Log.i(TAG, "skip " + type + ": LUT missing");
                    continue;
                }
                int nameId = context.getResources().getIdentifier(entry.getValue(), "string", CAMERA);
                if (nameId == 0) {
                    Log.i(TAG, "skip " + type + ": name resource missing");
                    continue;
                }
                XposedHelpers.callMethod(group, "addBack", type, Integer.valueOf(nameId));
                added++;
            }
            if (added > 0) {
                Log.i(TAG, "master group +" + added + " stock film filters, now "
                    + ((List<?>) XposedHelpers.getObjectField(group, "mBackTypeList")).size());
            }
        } catch (Throwable error) {
            Log.e(TAG, "inject failed", error);
        }
    }

    /** A filter renders a black card without its LUT, so it is listed only when the file is there. */
    private static boolean present(String type) {
        try {
            return new File(LUT_DIR + type).isFile();
        } catch (Throwable error) {
            return false;
        }
    }
}
