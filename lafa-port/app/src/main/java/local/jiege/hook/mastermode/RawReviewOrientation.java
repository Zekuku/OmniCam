package local.jiege.hook.mastermode;

import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Corrects the two preview inputs for the camera's first review of a portrait DNG. */
public final class RawReviewOrientation {
    private static final String DNG = "image/x-adobe-dng";
    private static final String PREVIEW_BITMAP = "preview_bitmap";
    private static final String ALREADY_ROTATED = "is_quick_already_rotated";
    private static final String PREVIOUS_REVIEW = "rawReview.previous";
    private static final ThreadLocal<Review> currentReview = new ThreadLocal<>();

    private static final class Review {
        final int angle;
        Bitmap upright;
        Bitmap rotated;
        Intent intent;
        Bitmap sensorPreview;

        Review(int angle) {
            this.angle = angle;
        }
    }

    private RawReviewOrientation() {}

    public static void installCamera(ClassLoader loader) {
        try {
            // 7.006.424 names: eq.e (RAW data), ih.i (review host), ih.g (task), zp.w0.wc
            // (entry), pa.z.u (bitmap rotate), fh.o.r (bounds). ih.g's constructor has a boolean
            // between the host and the bitmap.
            Class<?> data = XposedHelpers.findClass("eq.e", loader);
            Class<?> host = XposedHelpers.findClass("ih.i", loader);
            Class<?> task = XposedHelpers.findClass("ih.g", loader);
            Field angle = XposedHelpers.findField(data, "i");
            Field quick = XposedHelpers.findField(data, "j");
            Method entry = XposedHelpers.findMethodExact("zp.w0", loader, "wc", View.class, Uri.class,
                    String.class, Bitmap.class, int.class, int.class, data);
            Method rotate = XposedHelpers.findMethodExact("pa.z", loader, "u", Bitmap.class, int.class);
            Method setClip = XposedHelpers.findMethodExact(Intent.class, "setClipData", ClipData.class);
            Method bounds = XposedHelpers.findMethodExact("fh.o", loader, "r", Bitmap.class);
            var show = XposedHelpers.findConstructorExact(task, host, boolean.class, Bitmap.class,
                    int.class, Intent.class, Rect.class);

            XposedBridge.hookMethod(rotate, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Review review = currentReview.get();
                    if (review == null || review.upright != null || (int) param.args[1] != review.angle) return;
                    Bitmap input = (Bitmap) param.args[0];
                    Bitmap output = (Bitmap) param.getResult();
                    if (input == null || input.getWidth() >= input.getHeight() || output == null
                            || output.getWidth() != input.getHeight()
                            || output.getHeight() != input.getWidth()) return;
                    review.upright = input;
                    review.rotated = output;
                }
            });
            XposedBridge.hookMethod(setClip, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Review review = currentReview.get();
                    if (review == null || review.upright == null) return;
                    Intent intent = (Intent) param.thisObject;
                    Intent item = previewItem(intent);
                    if (item != null && item.getParcelableExtra(PREVIEW_BITMAP, Bitmap.class) == review.upright) {
                        review.intent = intent;
                    }
                }
            });
            XposedBridge.hookMethod(bounds, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    Review review = currentReview.get();
                    if (review == null || review.rotated == null || param.args[0] != review.rotated
                            || review.intent == null || review.intent.getBooleanExtra(ALREADY_ROTATED, false)) {
                        return;
                    }
                    // The camera window needs upright pixels. With the original rotation flag,
                    // Gallery expects sensor-oriented pixels and applies the file's orientation.
                    Bitmap sensor = (Bitmap) XposedBridge.invokeOriginalMethod(rotate, null,
                            new Object[]{review.upright, -review.angle});
                    if (sensor == null || sensor.getWidth() != review.rotated.getWidth()
                            || sensor.getHeight() != review.rotated.getHeight()) return;
                    review.sensorPreview = sensor;
                    param.args[0] = review.upright;
                }
            });
            XposedBridge.hookMethod(show, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    Review review = currentReview.get();
                    // 424 ctor: (host, boolean, bitmap, int, intent, rect).
                    if (review == null || review.sensorPreview == null || param.args[2] != review.rotated
                            || param.args[4] != review.intent) return;
                    Intent item = previewItem(review.intent);
                    if (item == null || item.getParcelableExtra(PREVIEW_BITMAP, Bitmap.class) != review.upright) {
                        return;
                    }
                    item.putExtra(PREVIEW_BITMAP, review.sensorPreview);
                    param.args[2] = review.upright;
                }
            });
            XposedBridge.hookMethod(entry, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) throws IllegalAccessException {
                    Review previous = currentReview.get();
                    if (previous != null) param.setObjectExtra(PREVIOUS_REVIEW, previous);
                    currentReview.remove();
                    Object thumbnail = param.args[6];
                    if (!DNG.equals(param.args[2]) || thumbnail == null || !quick.getBoolean(thumbnail)) return;
                    int degrees = angle.getInt(thumbnail);
                    if (Math.floorMod(degrees, 180) == 90) currentReview.set(new Review(degrees));
                }

                @Override protected void afterHookedMethod(MethodHookParam param) {
                    Review previous = (Review) param.getObjectExtra(PREVIOUS_REVIEW);
                    if (previous == null) currentReview.remove();
                    else currentReview.set(previous);
                }
            });
        } catch (Throwable error) {
            XposedBridge.log("RawReviewOrientation: camera hook unavailable: " + error);
        }
    }

    private static Intent previewItem(Intent intent) {
        ClipData clip = intent.getClipData();
        return clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).getIntent();
    }
}
