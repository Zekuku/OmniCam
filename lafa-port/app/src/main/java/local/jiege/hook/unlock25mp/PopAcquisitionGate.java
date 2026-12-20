package local.jiege.hook.unlock25mp;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.util.concurrent.atomic.AtomicBoolean;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/** Experimental 424 gate for ALGO_HR_REAR_50M, before APS preview metadata is queued. */
public final class PopAcquisitionGate {
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String TAG = "PopAcquisitionGate";
    // Original limit is 3, relaxed limit is 999. Do not alter the producer's tag or session counter.
    private static final int LIMIT_REACHED = 999;

    private PopAcquisitionGate() {}

    static boolean shouldBlock(Object mode, boolean highPixel) {
        return !highPixel && ("retro_camera_mode".equals(mode) || "retroCamera".equals(mode));
    }

    public static void install(ClassLoader loader) {
        Class<?> processor = XposedHelpers.findClass(SDK + "consumer.ApsProcessor", loader);
        Class<?> keys = XposedHelpers.findClass(SDK + "common.util.ParameterKeys", loader);
        Object countKey = XposedHelpers.getStaticObjectField(keys, "KEY_COMMON_50M_CAP_NUM");
        AtomicBoolean logged = new AtomicBoolean();
        AtomicBoolean warned = new AtomicBoolean();
        XposedHelpers.findAndHookMethod(processor, "fillMeta",
            SDK + "consumer.apsAdapter.adapter.ImageCategory$MetaItemInfo",
            SDK + "common.util.CameraRequestTag", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || param.args[0] == null || param.args[1] == null) return;
                    try {
                        Object mode = XposedHelpers.getObjectField(param.args[1], "mCaptureMode");
                        if (!shouldBlock(mode, Settings.get(ModuleSettings.POP_HIGH_PIXEL))) return;
                        XposedHelpers.callMethod(param.args[0], "setParameter", countKey, LIMIT_REACHED);
                        if (logged.compareAndSet(false, true)) Log.i(TAG, "POP 50MP eligibility veto submitted");
                    } catch (Throwable error) {
                        if (warned.compareAndSet(false, true)) Log.e(TAG, "cannot submit POP 50MP veto", error);
                    }
                }
            });
    }
}
