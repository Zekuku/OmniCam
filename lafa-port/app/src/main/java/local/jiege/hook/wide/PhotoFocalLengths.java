package local.jiege.hook.wide;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Extends the rear Photo mode's existing lens buttons using its native zoom lists. */
final class PhotoFocalLengths {
    static final float WIDE_FULL = 0.875f;
    private static final float WIDE_DOUBLE = 1.75f;
    private static final float TELE_FULL = 2.7f;
    private static final String PHOTO = "common";
    private static final ThreadLocal<Boolean> PHOTO_WHEEL = new ThreadLocal<>();

    private static boolean installed;

    private PhotoFocalLengths() {}

    static void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> presenter = XposedHelpers.findClass("com.oplus.camera.feature.zoom.ui.d2", loader);
        Class<?> config = XposedHelpers.findClass("jb.c", loader);
        Class<?> view = XposedHelpers.findClass("com.oplus.camera.feature.zoom.view.ZoomSeekBar", loader);
        Class<?> focal = XposedHelpers.findClass("yl.g", loader);
        Constructor<?> entry = focal.getDeclaredConstructor(String.class, String.class);
        entry.setAccessible(true);
        Method addClick = presenter.getDeclaredMethod("i", float.class);
        Method updateWheel = presenter.getDeclaredMethod("F", config, boolean.class);
        Method setPoints = view.getDeclaredMethod("Vc", float.class, focal, float.class, float.class,
            ArrayList.class, ArrayList.class, ArrayList.class, int.class, boolean.class, boolean.class,
            boolean.class, boolean.class, boolean.class, boolean.class, ArrayList.class, boolean.class,
            boolean.class, float.class, ArrayList.class, String.class);
        Method labels = XposedHelpers.findClass("bm.f", loader).getDeclaredMethod(
            "l", boolean.class, boolean.class, boolean.class, String.class);

        XposedBridge.hookMethod(addClick, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!handles(param.thisObject)) return;
                float ratio = (Float) param.args[0];
                if (Wide21Stop.wideOn()) {
                    if (ratio == 1f) param.args[0] = WIDE_FULL;
                    if (ratio == 2f) param.args[0] = WIDE_DOUBLE;
                }
                if (Wide21Stop.teleOn()) {
                    if (ratio == 3f) param.args[0] = TELE_FULL;
                    // The old full-frame layout used the extra tele button for 65 mm.
                    if (ratio == 6f || ratio == 10f) param.setResult(null);
                }
            }
        });

        XposedBridge.hookMethod(updateWheel, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                param.setObjectExtra("photoWheel", PHOTO_WHEEL.get());
                PHOTO_WHEEL.set(handles(param.thisObject));
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                PHOTO_WHEEL.set((Boolean) param.getObjectExtra("photoWheel"));
            }
        });

        XposedBridge.hookMethod(setPoints, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (!Boolean.TRUE.equals(PHOTO_WHEEL.get()) || !PHOTO.equals(param.args[19])) return;

                // Vc groups these focal-length entries between the lens buttons in its click list.
                List<?> stock = (List<?>) param.args[6];
                List<Object> cycle = new ArrayList<>();
                if (Wide21Stop.wideOn()) cycle.add(entry.newInstance("1", "24"));
                for (Object stop : stock) {
                    if (Wide21Stop.wideOn() && XposedHelpers.getFloatField(stop, "a") == 1f) continue;
                    cycle.add(stop);
                }
                if (Wide21Stop.teleOn()) {
                    int index = 0;
                    while (index < cycle.size() && XposedHelpers.getFloatField(cycle.get(index), "a") < 3f) {
                        index++;
                    }
                    if (index == cycle.size() || XposedHelpers.getFloatField(cycle.get(index), "a") != 3f) {
                        cycle.add(index, entry.newInstance("3", "72"));
                    }
                }
                param.args[6] = cycle;

                // The view uses the full scale for animation and the separate click list for circles.
                @SuppressWarnings("unchecked")
                ArrayList<Float> scale = new ArrayList<>((List<Float>) param.args[4]);
                for (Object value : (List<?>) param.args[5]) {
                    if (!scale.contains(value)) scale.add((Float) value);
                }
                scale.sort(Float::compare);
                param.args[4] = scale;
            }
        });

        XposedBridge.hookMethod(labels, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (!PHOTO.equals(param.args[3]) || !Wide21Stop.wideOn()) return;
                if (!(param.getResult() instanceof List<?> stock)) return;
                for (Object stop : stock) {
                    if (XposedHelpers.getFloatField(stop, "a") == WIDE_DOUBLE) return;
                }
                List<Object> updated = new ArrayList<>(stock);
                updated.add(entry.newInstance("1.75", "42"));
                updated.sort((left, right) -> Float.compare(
                    XposedHelpers.getFloatField(left, "a"), XposedHelpers.getFloatField(right, "a")));
                param.setResult(updated);
            }
        });
        installed = true;
        PhotoStartZoom.install(loader);
    }

    static boolean handles(Object presenter) {
        if (!installed || (!Wide21Stop.wideOn() && !Wide21Stop.teleOn())) return false;
        Object model = XposedHelpers.getObjectField(presenter, "H0");
        return model != null && PHOTO.equals(XposedHelpers.callMethod(model, "getCurrentModeName"))
            && Boolean.FALSE.equals(XposedHelpers.callMethod(model, "isFrontCamera"));
    }
}
