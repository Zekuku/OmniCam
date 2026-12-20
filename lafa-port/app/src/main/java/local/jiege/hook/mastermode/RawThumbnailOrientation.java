package local.jiege.hook.mastermode;

import android.graphics.Bitmap;
import android.view.View;

import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/** Supplies the upright RAW preview to the camera thumbnail on the first capture refresh. */
public final class RawThumbnailOrientation {
    private static final String DNG = "image/x-adobe-dng";
    private static final String PREVIOUS = "rawThumbnail.previous";
    private static final ThreadLocal<Replacement> current = new ThreadLocal<>();

    private record Replacement(View view, Bitmap original, Bitmap upright) {}

    private RawThumbnailOrientation() {}

    public static void install(ClassLoader loader) {
        try {
            // 7.006.424 names: cq.q2 (controller; fields d/h kept), eq.e (RAW data),
            // refresh H(I)V (the int-animation path), ThumbImageView.q2.
            Class<?> controller = XposedHelpers.findClass("cq.q2", loader);
            Class<?> thumbnail = XposedHelpers.findClass(
                    "com.oplus.camera.control.ThumbImageView", loader);
            Class<?> data = XposedHelpers.findClass("eq.e", loader);
            Field viewField = XposedHelpers.findField(controller, "d");
            Field dataField = XposedHelpers.findField(controller, "h");
            Field mime = XposedHelpers.findField(data, "c");
            Field orientation = XposedHelpers.findField(data, "i");
            Field cached = XposedHelpers.findField(data, "y");
            Field alternateRaw = XposedHelpers.findField(data, "k");
            Field original = XposedHelpers.findField(data, "g");
            Field upright = XposedHelpers.findField(data, "h");

            var refresh = XposedHelpers.findMethodExact(controller, "H", int.class);
            var show = XposedHelpers.findMethodExact(thumbnail, "q2", Bitmap.class,
                    int.class, boolean.class, boolean.class);

            XposedBridge.hookMethod(refresh, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws IllegalAccessException {
                    Replacement previous = current.get();
                    if (previous != null) param.setObjectExtra(PREVIOUS, previous);
                    current.remove();

                    // Animation 1 is the fresh capture update. The cache refresh uses animation 0.
                    if ((int) param.args[0] != 1 || !Settings.get(ModuleSettings.MASTER_MODE_UNLOCK)) return;
                    Object frame = dataField.get(param.thisObject);
                    if (frame == null || !DNG.equals(mime.get(frame)) || cached.getBoolean(frame)
                            || alternateRaw.getBoolean(frame) || Math.floorMod(orientation.getInt(frame), 180) != 90) {
                        return;
                    }
                    View view = (View) viewField.get(param.thisObject);
                    Bitmap source = (Bitmap) original.get(frame);
                    Bitmap preview = (Bitmap) upright.get(frame);
                    if (view == null || source == null || preview == null
                            || source.isRecycled() || preview.isRecycled()
                            || source.getWidth() <= source.getHeight()
                            || preview.getWidth() != source.getHeight()
                            || preview.getHeight() != source.getWidth()) return;

                    current.set(new Replacement(view, source, preview));
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Replacement previous = (Replacement) param.getObjectExtra(PREVIOUS);
                    if (previous == null) current.remove();
                    else current.set(previous);
                }
            });
            XposedBridge.hookMethod(show, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Replacement replacement = current.get();
                    if (replacement == null || param.thisObject != replacement.view()
                            || param.args[0] != replacement.original() || (int) param.args[1] != 1) return;
                    // Keep the thumbnail data intact for the cache and Gallery handoff.
                    param.args[0] = replacement.upright();
                }
            });
        } catch (Throwable error) {
            XposedBridge.log("RawThumbnailOrientation: camera hook unavailable: " + error);
        }
    }
}
