package local.jiege.hook.livephoto;

import android.app.Activity;
import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.util.concurrent.atomic.AtomicBoolean;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/** Select the stock minimum-UV copy option for unstabilized high-pixel live watermark frames. */
public final class LiveChromaCopy {
    private static final String TAG = "LiveChromaCopy";
    private static final String WATERMARKED_HP = "jiege.liveChromaCopy.watermarkedHp";
    private static final String PREVIOUS_SCOPE = "jiege.liveChromaCopy.previousScope";
    private static final int ENABLE_EIS = 0x4000;
    private static final ThreadLocal<Boolean> FRAME = new ThreadLocal<>();
    private static final AtomicBoolean logged = new AtomicBoolean();

    private LiveChromaCopy() {}

    public static void installCamera(ClassLoader loader) {
        Log.guard(TAG, "live watermark chroma", () -> {
            // 7.006.424: sh.w1 is the live photo session, sh.r1 the live photo presenter, qh.y the
            // clip encoder and mh.a the packet its A8 takes (both renamed by R8 in this build).
            Class<?> session = XposedHelpers.findClass("sh.w1", loader);
            Class<?> presenter = XposedHelpers.findClass("sh.r1", loader);
            Class<?> encoder = XposedHelpers.findClass("qh.y", loader);
            Class<?> packet = XposedHelpers.findClass("mh.a", loader);
            // The operation bitmask (field a) is the one sh.r1.onResume rebuilds; 7.006.424 moved
            // that class to rh.a (sh.r1's onResume does sget/sput Lrh/a;->a:I).
            Class<?> flags = XposedHelpers.findClass("rh.a", loader);
            Class<?> bufferUtils = XposedHelpers.findClass(
                "com.oplus.camera.common.utils.HardwareBufferUtils", loader);

            XposedHelpers.findAndHookConstructor(session, Activity.class, presenter, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || !Settings.get(ModuleSettings.LIVEPHOTO_EIS_OFF)) return;
                    if (!"highPixel".equals(XposedHelpers.callMethod(param.args[1], "getCurrentModeName"))
                        || !XposedHelpers.getBooleanField(param.thisObject, "b")) return;
                    Object clipEncoder = XposedHelpers.getObjectField(param.thisObject, "o");
                    if (clipEncoder != null) {
                        XposedHelpers.setAdditionalInstanceField(clipEncoder, WATERMARKED_HP, Boolean.TRUE);
                    }
                }
            });
            XposedHelpers.findAndHookMethod(encoder, "A8", packet, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    param.setObjectExtra(PREVIOUS_SCOPE, FRAME.get());
                    boolean enabled = Boolean.TRUE.equals(
                        XposedHelpers.getAdditionalInstanceField(param.thisObject, WATERMARKED_HP))
                        && (XposedHelpers.getStaticIntField(flags, "a") & ENABLE_EIS) == 0;
                    if (enabled) FRAME.set(Boolean.TRUE);
                    else FRAME.remove();
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(param.getObjectExtra(PREVIOUS_SCOPE))) FRAME.set(Boolean.TRUE);
                    else FRAME.remove();
                }
            });
            XposedHelpers.findAndHookMethod(bufferUtils, "copy", HardwareBuffer.class, HardwareBuffer.class,
                boolean.class, boolean.class, boolean.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if (!Boolean.TRUE.equals(FRAME.get()) || !Boolean.FALSE.equals(param.args[2])
                            || !Boolean.FALSE.equals(param.args[4])) return;
                        HardwareBuffer src = (HardwareBuffer) param.args[0];
                        HardwareBuffer dst = (HardwareBuffer) param.args[1];
                        if (src == null || dst == null || src.isClosed() || dst.isClosed()
                            || !isYuv420(src.getFormat()) || src.getFormat() != dst.getFormat()
                            || src.getWidth() != dst.getWidth() || src.getHeight() != dst.getHeight()) return;

                        // nativeCopy otherwise starts at one chroma plane and can copy a full
                        // interleaved span one byte past the allocation. The last argument selects
                        // the earlier of the stock U/V addresses.
                        param.args[4] = Boolean.TRUE;
                        if (logged.compareAndSet(false, true)) {
                            Log.i(TAG, "minimum UV for " + src.getWidth() + "x" + src.getHeight()
                                + " format=" + src.getFormat());
                        }
                    }
                });
        });
    }

    private static boolean isYuv420(int format) {
        return format == ImageFormat.YUV_420_888 || format == ImageFormat.NV21;
    }
}
