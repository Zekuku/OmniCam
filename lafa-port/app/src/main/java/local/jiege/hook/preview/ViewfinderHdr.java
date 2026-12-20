package local.jiege.hook.preview;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.hook.common.Symbols;
import local.jiege.settings.ModuleSettings;

/** OPUS viewfinder HDR, scoped to the camera's own preview surface and texture transform. */
public final class ViewfinderHdr {
    private static final String TAG = "ViewfinderHdr";
    private static final int TYPE_MASK = 0xFFFF0000;
    private static final int TYPE_HDR_EDR = 8 << 16;
    private static final int TYPE_HDR_IMAGE = 1 << 16;

    private ViewfinderHdr() {}

    public static void installCamera() {
        if (!Settings.get(ModuleSettings.VIEWFINDER_HDR)) return;
        Log.guard(TAG, "HDR preview", () -> {
            Symbols symbols = Symbols.get();
            Method applyFlags = symbols.method("ViewfinderEdr.applyFlags");
            Class<?> preview = symbols.cls("HdrTransformPreview");
            Field tolerance = symbols.field("HdrTransformPreview.tolerance");

            XposedBridge.hookAllConstructors(preview, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws IllegalAccessException {
                    // Keep the transform active even when the HDR/SDR ratio is near the native one.
                    tolerance.setFloat(null, Float.NEGATIVE_INFINITY);
                }
            });
            XposedBridge.hookMethod(applyFlags, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    int flags = (Integer) param.args[0];
                    if ((flags & TYPE_MASK) == TYPE_HDR_EDR) {
                        param.args[0] = (flags & ~TYPE_MASK) | TYPE_HDR_IMAGE;
                    }
                }
            });
            Log.i(TAG, "installed");
        });
    }
}
