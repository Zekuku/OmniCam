package local.jiege.hook.palette;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;
import local.jiege.hook.common.Log;

/**
 * Temporary probe (第 196 轮): log every CombineLutHelper.init and Lut3dDataManager.f call with a
 * sequence number (no de-duplication) so a repeated init is still visible.
 * Marker-gated: files/jiege/combine_lut_probe.
 */
public final class CombineLutProbe {
    private static final String TAG = "CombineLutProbe";
    private static final File ON =
        new File("/data/user/0/com.oplus.camera/files/jiege/combine_lut_probe");
    private static final AtomicInteger SEQ = new AtomicInteger();

    private CombineLutProbe() {}

    public static void installCamera(final ClassLoader classLoader) {
        Log.guard(TAG, "init probe", () -> {
            Class<?> helper = XposedHelpers.findClass("com.oplus.ocs.camera.CombineLutHelper", classLoader);
            XposedBridge.hookAllMethods(helper, "init", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ON.isFile()) return;
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < param.args.length; i++) {
                        if (i > 0) sb.append(" | ");
                        sb.append(param.args[i]);
                    }
                    Log.i(TAG, "#" + SEQ.incrementAndGet() + " init(" + param.args.length + "): " + sb);
                }
            });
            XposedBridge.hookAllMethods(
                XposedHelpers.findClass("com.oplus.camera.common.utils.Lut3dDataManager", classLoader),
                "f", new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!ON.isFile()) return;
                        int type = ((Integer) param.args[0]).intValue();
                        int camera = ((Integer) param.args[1]).intValue();
                        String mode = String.valueOf(param.args[2]);
                        String fields = "";
                        try {
                            Object self = param.thisObject;
                            fields = " M=" + XposedHelpers.getIntField(self, "M")
                                + " O=" + XposedHelpers.getIntField(self, "O")
                                + " P=" + XposedHelpers.getObjectField(self, "P");
                        } catch (Throwable ignored) {
                        }
                        Log.i(TAG, "#" + SEQ.incrementAndGet() + " f(" + type + "," + camera + "," + mode + ")"
                            + fields);
                    }

                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!ON.isFile()) return;
                        Log.i(TAG, "#" + SEQ.incrementAndGet() + " f -> " + param.getResult());
                    }
                });
            // process(IIIIFFF[I)[F — the actual coefficients the preview renderer applies.
            XposedBridge.hookAllMethods(helper, "process", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!ON.isFile()) return;
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < param.args.length; i++) {
                        if (i > 0) sb.append(" | ");
                        Object v = param.args[i];
                        sb.append(v instanceof int[] ? java.util.Arrays.toString((int[]) v) : v);
                    }
                    Log.i(TAG, "#" + SEQ.incrementAndGet() + " process(" + param.args.length + "): " + sb);
                }
            });
            Log.i(TAG, "installed");
        });
    }
}
