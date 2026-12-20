package local.jiege.hook.pop;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * POP high pixel (lafa): with「POP 高像素」on, a POP capture that APS decides as the 50MP plan
 * (featureType 60) is saved at photo mode's 25M size (4416x5888, ~26MP). Every other POP capture
 * — switch off, or the 25MP thresholds not met — keeps the stock 12.5M size of the selected
 * picture ratio (4:3 4096x3072, 1:1 3072x3072, 16:9 4096x2304). The stock 2EXP plan would
 * otherwise be upscaled to 4416x5888 on its own (fT=77), so the upscale node and the
 * output/pref/crop sizes are forced back to that stock size. Face is not a 25MP gate; the scene
 * thresholds (including motion/HDR) stay with「放宽 25MP 成片限制」and its sub-switch.
 *
 * <p>Two things had to be borrowed from photo mode:
 * <ol>
 *   <li>the request must ask APS for the upscale ({@code CameraRequestTag.mbScaleEnable}); retro
 *       mode leaves it false, so photo mode's 「超清优先」 path never runs for POP. The bit is set
 *       after {@code ApsProcessor.createMetaItemInfo}, the same place the 25MP unlock hooks it;</li>
 *   <li>{@code ApsProcessor.updateUpscaleSize} only applies the 25M output size for
 *       photo/super-text requests, so while that call runs a POP request is presented as
 *       photo_mode (restored right after).</li>
 * </ol>
 *
 * <p>Captures with a face are upscaled too (Muse parity). That needs one extra step: POP's rear
 * face retouch node ({@code aps_algo_facebase_retouch}, libOPAlgoCamAiUnifySkin) is built for the
 * stock 12.5M 8-bit buffer and reads past a 25M image (SIGSEGV in
 * {@code fp16Tofp32_neon_accelerate_convert}). Muse removes that node from every rear POP capture;
 * this port never installed that guard, so the node is dropped here for the captures that are
 * actually upscaled, and only when a face is in frame. Stock 12.5M captures (switch off, dark
 * scenes fall back there on their own) and the front camera keep the stock pipeline.
 */
final class PopHighPixel {
    private static final String TAG = "PopPort";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String PHOTO_MODE = "photo_mode";
    private static final String FACE_RETOUCH = "aps_algo_facebase_retouch";
    private static final String UPSCALE = "aps_algo_upscale";
    private static final String SAVED_MODE = "pop.captureMode";
    private static final String STOCK_SIZE = "pop.stockSize";

    /** Diagnostics fields, resolved once: null when this build names them differently. */
    private static Object algoListKey;
    private static Object faceRetouchKey;
    private static Object outputSizeKey;
    private static Object outputWidthKey;
    private static Object outputHeightKey;
    private static Object prefOutputWidthKey;
    private static Object prefOutputHeightKey;
    private static Object cropWidthKey;
    private static Object cropHeightKey;
    private static String lastStockSize;
    private static String lastRequestSize;
    private static String lastFallback;

    private PopHighPixel() {}

    static void install(ClassLoader classLoader) {
        Class<?> processor = XposedHelpers.findClass(SDK + "consumer.ApsProcessor", classLoader);
        Class<?> tagClass = XposedHelpers.findClass(SDK + "common.util.CameraRequestTag", classLoader);
        try {
            Class<?> keys = XposedHelpers.findClass(SDK + "common.util.ParameterKeys", classLoader);
            algoListKey = XposedHelpers.getStaticObjectField(keys, "KEY_CAPTURE_ALGO_LIST");
            faceRetouchKey = XposedHelpers.getStaticObjectField(keys, "KEY_FACEBASE_RETOUCH_ENABLE");
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: face guard keys unavailable", error);
        }
        try {
            Class<?> keys = XposedHelpers.findClass(SDK + "common.util.ParameterKeys", classLoader);
            outputSizeKey = XposedHelpers.getStaticObjectField(keys, "KEY_OUTPUT_SIZE");
            outputWidthKey = XposedHelpers.getStaticObjectField(keys, "KEY_OUTPUT_WIDTH");
            outputHeightKey = XposedHelpers.getStaticObjectField(keys, "KEY_OUTPUT_HEIGHT");
            prefOutputWidthKey = XposedHelpers.getStaticObjectField(keys, "KEY_PREF_OUTPUT_WIDTH");
            prefOutputHeightKey = XposedHelpers.getStaticObjectField(keys, "KEY_PREF_OUTPUT_HEIGHT");
            cropWidthKey = XposedHelpers.getStaticObjectField(keys, "KEY_CROP_WIDTH");
            cropHeightKey = XposedHelpers.getStaticObjectField(keys, "KEY_CROP_HEIGHT");
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: output size keys unavailable", error);
        }
        int hooked = 0;
        for (Method method : processor.getDeclaredMethods()) {
            if (!"updateUpscaleSize".equals(method.getName())) continue;
            Class<?>[] parameters = method.getParameterTypes();
            int tagIndex = -1;
            int metaIndex = -1;
            for (int i = 0; i < parameters.length; i++) {
                if (parameters[i] == tagClass) tagIndex = i;
                if (parameters[i].getName().endsWith("MetaItemInfo")) metaIndex = i;
            }
            if (tagIndex < 0) continue;
            final int index = tagIndex;
            final int metaArg = metaIndex;
            XposedBridge.hookMethod(method, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Object tag = param.args[index];
                    if (tag == null || !popCapture(tag)) return;
                    // 尺寸钉回原厂，前后置都要做：前置不钉就会请求全传感器 6528x4896，HAL 的全尺寸
                    // 路径不做竖屏旋转，成片变 4896x3676 横图（2026-12-19 21:41 实测；此前钉在
                    // 4096x3072 时成片是 3072x4096 竖图）。
                    if (stockSizeWanted(tag)) {
                        int[] stock = stockSizeFor(tag);
                        param.setObjectExtra(STOCK_SIZE, stock);
                        forceTagStockSize(tag, stock);
                    }
                    // 25MP 那套（顶替成 photo_mode 骗 upscale）只对后置。
                    if (!rearCamera(tag)) return;
                    if (!highPixelWanted(tag)) return;
                    Object mode = XposedHelpers.getObjectField(tag, "mCaptureMode");
                    param.setObjectExtra(SAVED_MODE, mode);
                    XposedHelpers.setObjectField(tag, "mCaptureMode", PHOTO_MODE);
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Object tag = param.args[index];
                    Object mode = param.getObjectExtra(SAVED_MODE);
                    if (mode != null) XposedHelpers.setObjectField(tag, "mCaptureMode", mode);
                    if (metaArg < 0 || tag == null || !popCapture(tag)) return;
                    if (stockSizeWanted(tag)) {
                        Object extra = param.getObjectExtra(STOCK_SIZE);
                        int[] stock = extra instanceof int[] ? (int[]) extra : stockSizeFor(tag);
                        forceStockSize(param.args[metaArg], stock);
                    }
                }
            });
            hooked++;
        }
        if (hooked == 0) throw new IllegalStateException("ApsProcessor.updateUpscaleSize(..., CameraRequestTag) not found");
        hookRequest(processor, tagClass);
        Log.i(TAG, "POP high pixel hook installed: methods=" + hooked
            + " setting=" + Settings.get(ModuleSettings.POP_HIGH_PIXEL));
    }

    /**
     * Photo mode asks APS for the 25M upscale through this bit; retro mode never does, so the
     * request would keep POP's 12.5M size no matter how the mode is named later. Set the same bit
     * after the metadata is built, exactly like NaturalMode's 25MP unlock does for photo mode.
     *
     * <p>Face captures first drop the rear face-retouch node: it overruns a 25M buffer. The log
     * line has the whole capture algorithm list so a device test can tell whether the node was
     * there at all.
     */
    private static void hookRequest(Class<?> processor, Class<?> tagClass) {
        XposedBridge.hookAllMethods(processor, "createMetaItemInfo", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object tag = null;
                for (Object arg : param.args) if (arg != null && tagClass.isInstance(arg)) tag = arg;
                if (tag == null || !popCapture(tag)) return;
                // 前置不走 POP 高像素：不删节点、不改尺寸、不触碰 APS 输出参数。
                if (!rearCamera(tag)) return;
                boolean face;
                try {
                    face = XposedHelpers.getBooleanField(tag, "mbIsDetectFace");
                } catch (Throwable error) {
                    return;
                }
                // The vendor sends retro captures to its 25M upscale plan on its own (measured on
                // 7.006.424: pop_high_pixel=false still yields 4416x5888, fT=77), so the retouch
                // node tuned for a 12.5M buffer has to go for every POP face capture — not only
                // while pop_high_pixel asks for the upscale. Beauty is still the user's call:
                // with beauty on the retouch is exactly what was requested, so keep it there.
                if (face && rearCamera(tag) && !faceBeautyOn(tag)) dropFaceRetouch(param.getResult());
                // Beauty keeps the stock 12.5M size even when APS does not call updateUpscaleSize for
                // this capture: a face-beauty POP request otherwise comes out 1536x2048 (measured
                // 2026-12-19 22:25). Force the tag and the meta here as well.
                if (faceBeautyOn(tag)) {
                    int[] stock = stockSizeFor(tag);
                    forceTagStockSize(tag, stock);
                    forceStockSize(param.getResult(), stock);
                    dropUpscale(param.getResult());
                    Log.i(TAG, "POP beauty capture: stock size forced " + stock[0] + "x" + stock[1]);
                    return;
                }
                int feature = featureType(tag);
                boolean stockSize = feature != 60 || !fourThree(tag)
                    || !Settings.get(ModuleSettings.POP_HIGH_PIXEL);
                if (stockSize) {
                    // 前置必须留住 aps_algo_upscale：BasicTone 的 basictoneProc 依赖 upscale 节点，
                    // 删掉后 endCapture 报 "basictoneProc's dependency: upscale is invalid" 直接
                    // force exit，随后 offlineIPEProc 的 IPE 请求失败把相机 SIGABRT 掉
                    // （2026-12-19 21:25 真机：flow_error_debug + send ipe request failed，每次
                    // 前置 POP 非零调节都复现）。后置保持原来的删除逻辑（那段是给 POP 高像素控
                    // 制假 25MP 的，与前置无关）。
                    if (feature != 60 && rearCamera(tag)) dropUpscale(param.getResult());
                    return;
                }
                if (!highPixelWanted(tag)) return;
                try {
                    if (XposedHelpers.getBooleanField(tag, "mbScaleEnable")) return;
                    XposedHelpers.setBooleanField(tag, "mbScaleEnable", true);
                } catch (Throwable error) {
                    return;
                }
                Log.i(TAG, "POP high pixel: asking APS for the upscale (face=" + face + ")");
            }
        });
    }

    private static int featureType(Object tag) {
        try {
            return XposedHelpers.getIntField(tag, "mApsDecisionFeatureType");
        } catch (Throwable error) {
            return -1;
        }
    }

    /** Drops the native upscale node from retro captures that must not become 25MP. */
    private static void dropUpscale(Object meta) {
        if (meta == null || algoListKey == null) return;
        try {
            Object current = XposedHelpers.callMethod(meta, "get", algoListKey);
            List<String> algorithms = asList(current);
            if (algorithms == null) return;
            List<String> kept = new ArrayList<>();
            for (String algorithm : algorithms) if (!UPSCALE.equals(algorithm)) kept.add(algorithm);
            if (kept.size() == algorithms.size()) return;
            XposedHelpers.callMethod(meta, "setParameter", algoListKey,
                (Object) kept.toArray(new String[0]));
            Log.i(TAG, "POP high pixel: upscale node dropped " + algorithms + " -> " + kept);
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: upscale node not dropped", error);
        }
    }

    /**
     * POP only gets a 25MP file when the vendor selected the 50MP plan (featureType 60) and
     * 「POP 高像素」 is on. Every other retro capture must keep the stock 12.5MP output: the stock
     * 2EXP plan is otherwise upscaled to 4416x5888 on its own (fT=77), which would turn "switch
     * off" or "thresholds not met" into a fake 25MP file.
     */
    private static boolean stockSizeWanted(Object tag) {
        try {
            // Beauty has priority over 高像素: with face beauty on, APS drops a POP capture to
            // 1536x2048 on 7.006.424 unless the stock 12.5M size is written back (measured
            // 2026-12-19: hp on + beauty on = 3.1MP; hp off, which forces the same sizes = 12.5MP).
            if (faceBeautyOn(tag)) return true;
            if (!Settings.get(ModuleSettings.POP_HIGH_PIXEL)) return true;
            if (!fourThree(tag)) return true;
            return featureType(tag) != 60;
        } catch (Throwable error) {
            return true;
        }
    }

    /** True when the requested picture size is 4:3, the ratio that retains 25MP. */
    private static boolean fourThree(Object tag) {
        try {
            Object aps = XposedHelpers.getObjectField(tag, "mApsRequestTag");
            Object value = aps == null ? null : XposedHelpers.getObjectField(aps, "mPictureSize");
            if (!(value instanceof android.util.Size)) return true;
            android.util.Size size = (android.util.Size) value;
            int longSide = Math.max(size.getWidth(), size.getHeight());
            int shortSide = Math.min(size.getWidth(), size.getHeight());
            if (longSide <= 0 || shortSide <= 0) return true;
            return Math.abs((double) longSide / shortSide - 4.0 / 3.0) < 0.02;
        } catch (Throwable error) {
            return true;
        }
    }

    /**
     * The stock (non-25MP) output size for the ratio selected in the camera UI. The camera
     * carries that picture size in ApsRequestTag.mPictureSize (4096x3072, 3072x3072 or
     * 4096x2304); forcing 4096x3072 here made the 1:1 and 16:9 POP stills come out 4:3.
     * Falls back to the stock 4:3 size when the field is missing or empty.
     */
    private static int[] stockSizeFor(Object tag) {
        try {
            Object aps = XposedHelpers.getObjectField(tag, "mApsRequestTag");
            if (aps != null) {
                Object value = XposedHelpers.getObjectField(aps, "mPictureSize");
                String text = String.valueOf(value);
                if (!text.equals(lastRequestSize)) {
                    lastRequestSize = text;
                    Log.i(TAG, "POP high pixel: request picture size " + text);
                }
                if (value instanceof android.util.Size) {
                    android.util.Size size = (android.util.Size) value;
                    int w = size.getWidth();
                    int h = size.getHeight();
                    int longSide = Math.max(w, h);
                    int shortSide = Math.min(w, h);
                    if (w > 0 && h > 0 && longSide <= 4096 && shortSide >= 1024) {
                        return new int[] {longSide, shortSide, 0, 0};
                    }
                }
            }
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: request picture size", error);
        }
        if (!"4096x3072".equals(lastFallback)) {
            lastFallback = "4096x3072";
            Log.i(TAG, "POP high pixel: request picture size unavailable, using 4096x3072");
        }
        return new int[] {4096, 3072, 0, 0};
    }

    /** Makes the request tag carry the stock output sizes for this capture. */
    private static void forceTagStockSize(Object tag, int[] size) {
        try {
            XposedHelpers.setObjectField(tag, "mUpScaleOutputSize", size);
            XposedHelpers.setObjectField(tag, "mHighDefinitionOutputSize", size);
            XposedHelpers.setObjectField(tag, "mForceUpScaleSize", size);
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: tag stock output size", error);
        }
    }

    /** Overrides all APS output/pref/crop sizes of one retro capture to the selected ratio. */
    private static void forceStockSize(Object meta, int[] size) {
        if (meta == null || outputSizeKey == null || outputWidthKey == null || outputHeightKey == null) return;
        try {
            XposedHelpers.callMethod(meta, "setParameter", outputSizeKey,
                (Object) new int[] {size[0], size[1], 0, 0});
            XposedHelpers.callMethod(meta, "setParameter", outputWidthKey, Integer.toString(size[0]));
            XposedHelpers.callMethod(meta, "setParameter", outputHeightKey, Integer.toString(size[1]));
            if (prefOutputWidthKey != null) {
                XposedHelpers.callMethod(meta, "setParameter", prefOutputWidthKey, Integer.toString(size[0]));
            }
            if (prefOutputHeightKey != null) {
                XposedHelpers.callMethod(meta, "setParameter", prefOutputHeightKey, Integer.toString(size[1]));
            }
            if (cropWidthKey != null) {
                XposedHelpers.callMethod(meta, "setParameter", cropWidthKey, Integer.toString(size[0]));
            }
            if (cropHeightKey != null) {
                XposedHelpers.callMethod(meta, "setParameter", cropHeightKey, Integer.toString(size[1]));
            }
            String text = size[0] + "x" + size[1];
            if (!text.equals(lastStockSize)) {
                lastStockSize = text;
                Log.i(TAG, "POP high pixel: stock output size " + text);
            }
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: stock output size", error);
        }
    }

    /** Removes the 12.5M-sized face retouch node (Muse's guard) and turns its switch off. */
    private static void dropFaceRetouch(Object meta) {
        if (meta == null || algoListKey == null) {
            Log.i(TAG, "POP face guard: skipped, meta=" + (meta == null ? "null" : "ok")
                + " key=" + (algoListKey == null ? "null" : "ok"));
            return;
        }
        try {
            Object current = XposedHelpers.callMethod(meta, "get", algoListKey);
            List<String> algorithms = asList(current);
            if (algorithms == null) {
                Log.i(TAG, "POP face guard: algo list unreadable, type="
                    + (current == null ? "null" : current.getClass().getName()));
                return;
            }
            List<String> kept = new ArrayList<>();
            for (String algorithm : algorithms) if (!FACE_RETOUCH.equals(algorithm)) kept.add(algorithm);
            boolean removed = kept.size() != algorithms.size();
            // One line per face capture so a device test can tell "the node is not in this
            // build's plan" from "the guard never ran".
            Log.i(TAG, "POP face guard: " + (removed ? "dropped " + FACE_RETOUCH : "node absent")
                + " was " + algorithms + " now " + kept);
            if (!removed) {
                if (faceRetouchKey != null) clearFaceRetouchSwitch(meta);
                return;
            }
            XposedHelpers.callMethod(meta, "setParameter", algoListKey,
                (Object) kept.toArray(new String[0]));
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: face retouch node not dropped", error);
        }
        if (faceRetouchKey == null) return;
        try {
            XposedHelpers.callMethod(meta, "setParameter", faceRetouchKey, Integer.valueOf(0));
            Log.i(TAG, "POP high pixel with face: face retouch switch off");
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: face retouch switch not cleared", error);
        }
    }

    /** The algorithm list as strings; accepts String[] and List<String>, null when unusable. */
    private static List<String> asList(Object value) {
        if (value instanceof String[]) return new ArrayList<>(Arrays.asList((String[]) value));
        if (value instanceof Iterable) {
            List<String> out = new ArrayList<>();
            for (Object item : (Iterable<?>) value) if (item instanceof String) out.add((String) item);
            return out;
        }
        return null;
    }

    /** Turns the face retouch capture switch off without touching the node list. */
    private static void clearFaceRetouchSwitch(Object meta) {
        try {
            XposedHelpers.callMethod(meta, "setParameter", faceRetouchKey, Integer.valueOf(0));
            Log.i(TAG, "POP high pixel with face: face retouch switch off");
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: face retouch switch not cleared", error);
        }
    }

    private static boolean popCapture(Object tag) {
        Object mode = XposedHelpers.getObjectField(tag, "mCaptureMode");
        return mode instanceof String && ((String) mode).toLowerCase().contains("retro");
    }

    private static boolean rearCamera(Object tag) {
        try {
            return XposedHelpers.getIntField(tag, "mRearFrontCameraId") == 0;
        } catch (Throwable error) {
            return false;
        }
    }

    /**
     * Use the vendor's effective state for this request, after it has resolved the DataKey,
     * native/classical selection and default levels. APS consumes this same flag as beauty enable;
     * reading a saved state string here would miss the selected style and camera context.
     * A missing flag conservatively keeps stock resolution instead of enabling an unsafe upscale.
     */
    /** Beauty switch on the tag; an unreadable field is treated as "on" so the guard stays out. */
    private static boolean faceBeautyOn(Object tag) {
        try {
            return XposedHelpers.getBooleanField(tag, "mbFaceBeautyOpen");
        } catch (Throwable error) {
            Log.e(TAG, "POP high pixel: face beauty flag unreadable", error);
            return true;
        }
    }

    private static boolean highPixelWanted(Object tag) {
        if (!Settings.get(ModuleSettings.POP_HIGH_PIXEL)) return false;
        try {
            return !XposedHelpers.getBooleanField(tag, "mbFaceBeautyOpen");
        } catch (Throwable error) {
            return false;
        }
    }
}
