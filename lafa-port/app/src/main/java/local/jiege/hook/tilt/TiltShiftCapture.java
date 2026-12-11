package local.jiege.hook.tilt;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import local.jiege.hook.common.Log;

/**
 * Tilt-shift mode.
 *
 * <p>Capture: the saved photo never got the tilt-shift algorithm. The engine takes the capture
 * algorithm list from the preview decision (ApsProcessor.mApsAlgoFlags), which has no tilt-shift
 * node; the list the app builds itself (getAlgoFromApp, which does contain aps_algo_tilt_shift) is
 * only used when there is no decision result. When the request carries a tilt-shift blur, the
 * algorithm is added to the list createMetaItemInfo produced, before the rotate/mirror node.
 *
 * <p>Preview: the band angle is built for the preview orientation, but the mask is generated for the
 * sensor-space texture, so a landscape preview comes out turned by 90 degrees (the same offset the
 * capture side had). The angle is the float field of the tiltshift parameter object, in radians;
 * the preview gets a copy with pi/2 taken off so the manager's own object - which onPrepareRequestTag
 * reads to build the capture bundle - is left untouched.
 */
public final class TiltShiftCapture {
    private static final String TAG = "TiltShift";
    private static final String SDK = "com.oplus.ocs.camera.";
    private static final String TILT_SHIFT = "aps_algo_tilt_shift";
    private static final String ROTATE_MIRROR = "aps_algo_rotate_mirror";
    /** Name of the band angle inside com.oplus.camera.feature.tiltshift.e. */
    private static final String PREVIEW_ANGLE = "e";
    private static final String ANGLE_ADJUSTMENT = TiltShiftCapture.class.getName() + ".angleAdjustment";

    private TiltShiftCapture() {}

    /**
     * The band angle is built in preview space (TiltShiftManager, from the on-screen orientation)
     * and handed to the capture as mTiltShiftRotateAngle. The capture algorithm runs on the sensor
     * buffer, which is rotated against the preview, so a landscape shot comes out with the band
     * turned by 90 degrees. A band is symmetric under 180 degrees, so taking 90 off is enough.
     */
    private static void rotateForLandscape(Object tag) {
        int rotation = displayRotation();
        if (rotation != android.view.Surface.ROTATION_90 && rotation != android.view.Surface.ROTATION_270) return;
        synchronized (tag) {
            try {
                int requestId = XposedHelpers.getIntField(tag, "mRequestId");
                Field field = tag.getClass().getDeclaredField("mTiltShiftRotateAngle");
                field.setAccessible(true);
                Object raw = field.get(tag);
                AngleAdjustment previous = (AngleAdjustment) XposedHelpers.getAdditionalInstanceField(tag, ANGLE_ADJUSTMENT);
                if (previous != null && previous.requestId == requestId && Objects.equals(previous.value, raw)) return;

                double angle = raw instanceof Number ? ((Number) raw).doubleValue()
                    : Double.parseDouble(String.valueOf(raw).trim());
                if (!Double.isFinite(angle)) return;
                double fixed = (angle % 360 - 90) % 360;
                if (fixed < 0) fixed += 360;
                if (field.getType() == String.class) {
                    field.set(tag, formatLike(String.valueOf(raw), fixed));
                } else if (field.getType() == float.class) {
                    field.setFloat(tag, (float) fixed);
                } else {
                    field.set(tag, fixed);
                }
                XposedHelpers.setAdditionalInstanceField(tag, ANGLE_ADJUSTMENT,
                    new AngleAdjustment(requestId, field.get(tag)));
                Log.i(TAG, "tilt angle " + angle + " -> " + fixed + " (landscape, sensor space)");
            } catch (Throwable error) {
                Log.e(TAG, "tilt angle fix failed", error);
            }
        }
    }

    private static final class AngleAdjustment {
        final int requestId;
        final Object value;

        AngleAdjustment(int requestId, Object value) {
            this.requestId = requestId;
            this.value = value;
        }
    }

    /**
     * The display rotation decides it: the tag's tilt fields are identical for portrait and landscape
     * (preview size always 1920x1440, angle always 90), so nothing inside the request can tell them
     * apart.
     */
    private static int displayRotation() {
        try {
            android.content.Context context = (android.content.Context) XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.AndroidAppHelper", null), "currentApplication");
            if (context == null) return -1;
            android.hardware.display.DisplayManager manager =
                (android.hardware.display.DisplayManager) context.getSystemService(android.content.Context.DISPLAY_SERVICE);
            if (manager == null) return -1;
            android.view.Display display = manager.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            return display == null ? -1 : display.getRotation();
        } catch (Throwable error) {
            return -1;
        }
    }

    /** Keeps the text form of the original value ("90.0" -> "0.0"). */
    private static String formatLike(String original, double value) {
        int dot = original.indexOf('.');
        int decimals = dot < 0 ? 0 : original.length() - dot - 1;
        return String.format(java.util.Locale.US, "%." + decimals + "f", value);
    }

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "capture algorithm", () -> hookCaptureList(classLoader));
        Log.guard(TAG, "tilt param", () -> hookParam(classLoader));
    }

    /**
     * TexturePreviewRequest only stores the parameter object; the mask is built later, from the
     * object's angle, in TiltShiftTexturePreview.d. Handing the preview a corrected copy here is
     * enough for the mask, and the manager's object keeps the value the capture bundle needs.
     */
    private static void hookParam(ClassLoader classLoader) {
        Class<?> request = XposedHelpers.findClass("com.oplus.camera.filter.texturepreview.TexturePreviewRequest", classLoader);
        XposedBridge.hookAllMethods(request, "getTiltShiftParam", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Object value = param.getResult();
                if (value == null) return;
                try {
                    if (!paramDumped) {
                        paramDumped = true;
                        Log.i(TAG, "tilt param " + describe(value));
                    }
                    Object preview = landscapePreviewParam(value);
                    if (preview != null) param.setResult(preview);
                } catch (Throwable error) {
                    Log.e(TAG, "tilt preview angle fix failed", error);
                }
            }
        });
    }

    /** The tiltshift parameter object, first time it is read: fields b/c/d/e plus the two flags. */
    private static String describe(Object value) {
        StringBuilder out = new StringBuilder(value.getClass().getName());
        for (Field field : value.getClass().getDeclaredFields()) {
            try {
                field.setAccessible(true);
                Object v = field.get(value);
                String text = String.valueOf(v);
                if (text.length() > 60) text = text.substring(0, 60) + "…";
                out.append(' ').append(field.getName()).append('=').append(text);
            } catch (Throwable ignored) {
                // skip
            }
        }
        return out.toString();
    }

    private static boolean paramDumped;
    private static float lastLoggedAngle = Float.NaN;

    /**
     * A copy of the parameter object with the band angle taken back by pi/2, or null when the display
     * is not landscape. The copy keeps everything else (band centre b/c, clear distance d, flags) as
     * the manager just built it; a fresh copy per read keeps a centre dragged by the user in step.
     */
    private static Object landscapePreviewParam(Object source) throws Exception {
        int rotation = displayRotation();
        if (rotation != android.view.Surface.ROTATION_90 && rotation != android.view.Surface.ROTATION_270) return null;
        if (!resolveHolder(source.getClass())) return null;
        float original = holderAngle.getFloat(source);
        if (!Float.isFinite(original)) return null;
        Object copy = holderConstructor.newInstance();
        for (Field field : holderFields) field.set(copy, field.get(source));
        float fixed = (float) normalize(original - Math.PI / 2);
        holderAngle.setFloat(copy, fixed);
        if (fixed != lastLoggedAngle) {
            lastLoggedAngle = fixed;
            Log.i(TAG, "preview angle " + original + " -> " + fixed
                + " (landscape, display rotation " + rotation + ")");
        }
        return copy;
    }

    private static Class<?> holderType;
    private static Field[] holderFields;
    private static Field holderAngle;
    private static Constructor<?> holderConstructor;

    /** Finds the float angle field once per parameter class; false when this build has no such field. */
    private static boolean resolveHolder(Class<?> type) throws Exception {
        if (type == holderType) return holderAngle != null;
        holderType = type;
        holderFields = type.getDeclaredFields();
        holderAngle = null;
        holderConstructor = null;
        for (Field field : holderFields) {
            field.setAccessible(true);
            if (PREVIEW_ANGLE.equals(field.getName()) && field.getType() == float.class) holderAngle = field;
        }
        if (holderAngle == null) {
            Log.i(TAG, "tilt param " + type.getName() + " has no float " + PREVIEW_ANGLE + " field");
            return false;
        }
        holderConstructor = type.getDeclaredConstructor();
        holderConstructor.setAccessible(true);
        return true;
    }

    /** Radians into (-pi, pi], so -2pi comes out as (almost) 0 rather than a second turn. */
    private static double normalize(double radians) {
        double wrapped = radians % (Math.PI * 2);
        if (wrapped <= -Math.PI) return wrapped + Math.PI * 2;
        if (wrapped > Math.PI) return wrapped - Math.PI * 2;
        return wrapped;
    }

    /** One-time dump of the request tag: the capture side reads its tilt fields from here. */
    private static boolean dumped;

    private static void dumpOnce(Object tag) {
        if (dumped) return;
        dumped = true;
        StringBuilder out = new StringBuilder("tilt tag fields:");
        for (java.lang.reflect.Field f : tag.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object v = f.get(tag);
                String text = v instanceof Object[] ? java.util.Arrays.deepToString((Object[]) v) : String.valueOf(v);
                if (text.length() > 120) text = text.substring(0, 120) + "…";
                out.append(' ').append(f.getName()).append('=').append(text);
            } catch (Throwable ignored) {
                // skip
            }
        }
        Log.i(TAG, out.toString());
    }

    private static void hookCaptureList(ClassLoader classLoader) {
        Class<?> processor = XposedHelpers.findClass(SDK + "consumer.ApsProcessor", classLoader);
        Class<?> tagClass = XposedHelpers.findClass(SDK + "common.util.CameraRequestTag", classLoader);
        final Object algorithmKey = XposedHelpers.getStaticObjectField(
            XposedHelpers.findClass(SDK + "common.util.ParameterKeys", classLoader), "KEY_CAPTURE_ALGO_LIST");
        XposedHelpers.findAndHookMethod(processor, "createMetaItemInfo", tagClass, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable()) return;
                try {
                    Object tag = param.args[0];
                    if (!XposedHelpers.getBooleanField(tag, "mbTiltShiftOpen")
                            || XposedHelpers.getIntField(tag, "mTiltShiftBlurValue") <= 0) return;
                    dumpOnce(tag);
                    rotateForLandscape(tag);
                    Object meta = param.getResult();
                    String[] algorithms = (String[]) XposedHelpers.callMethod(meta, "get", algorithmKey);
                    if (algorithms == null) return;
                    List<String> updated = new ArrayList<>(Arrays.asList(algorithms));
                    if (updated.contains(TILT_SHIFT)) return;
                    int insertion = updated.indexOf(ROTATE_MIRROR);
                    updated.add(insertion < 0 ? updated.size() : insertion, TILT_SHIFT);
                    XposedHelpers.callMethod(meta, "setParameter", algorithmKey, (Object) updated.toArray(new String[0]));
                    Log.i(TAG, "tilt-shift capture algorithm added " + updated);
                } catch (Throwable t) { Log.e(TAG, "capture algorithm update failed", t); }
            }
        });
    }
}
