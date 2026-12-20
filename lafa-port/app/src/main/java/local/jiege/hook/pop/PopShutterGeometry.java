package local.jiege.hook.pop;

import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * POP port: keeps the shutter's drawing geometry centred when the shutter changes size.
 *
 * <p>On 7.006.424 the geometry method (REA: {@code MainShutterButton.k5(Canvas)}, called directly
 * by {@code onDraw}; proposal/rea/evidence.md) creates the ring and disc rectangles on the view
 * centre the first time it runs, and {@code onSizeChanged} never moves them. Stock X9U modes all
 * use the same shutter size, so this never shows. The ported POP mode uses a larger shutter
 * (288 px vs 264 px); once the shutter has been drawn at one size, the other size draws the inner
 * disc 12 px off centre on both axes (measured +11.5, +11.5) until the camera restarts.
 *
 * <p>The OTA renamed and reshuffled the fields: the old {@code b3/t4/H4/j1} names are now a
 * Bitmap/a boolean/a PathMeasure/absent, so nothing here uses a field name. The structural symbols
 * ({@code Shutter.*}, symbols.json) are the only handle. Two pairs cannot be told apart by their
 * read/write sets ({@code h3/l3} RectF, {@code k1/l1} int), so plan B groups them: "every RectF the
 * geometry method writes", "every LinearGradient the rounded-fill draw method reads", the sweep
 * gradient and the ring paint.
 *
 * <p>On a real size change the rectangles move to the new centre, the lazily built gradients are
 * dropped so the next draw rebuilds them at the same centre, the ring paint's SweepGradient is
 * translated by the same delta, and the view is invalidated. A missing behaviour marker or any
 * missing/mismatched symbol disables only this fix (the rest of POP is untouched).
 */
final class PopShutterGeometry {
    private static final String TAG = "PopPort";
    private static final String CLASS = "com.oplus.camera.control.MainShutterButton";
    /** Behaviour switch, default off (M4.1b creates it); absence must never install a hook. */
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_shutter_geometry");
    /** Every symbol this fix needs; one missing id disables the fix, not the camera. */
    private static final String[] REQUIRED = {
        "Shutter.draw", "Shutter.geometry", "Shutter.drawRounded", "Shutter.ringDraw",
        "Shutter.rects", "Shutter.linears", "Shutter.sweep", "Shutter.ringPaint",
    };
    private static boolean reported;

    private PopShutterGeometry() {}

    static void install(ClassLoader classLoader) {
        try {
            installChecked(classLoader);
        } catch (Throwable error) {
            Log.e(TAG, "shutter geometry unavailable", error);
        }
    }

    private static void installChecked(ClassLoader classLoader) {
        if (!MARKER.exists()) {
            off("marker absent");
            return;
        }
        Symbols symbols = Symbols.get();
        if (!symbols.has(REQUIRED)) {
            off("symbols missing: " + missing(symbols));
            return;
        }
        Method geometry = symbols.method("Shutter.geometry");
        Class<?>[] params = geometry.getParameterTypes();
        if (params.length != 1 || params[0] != android.graphics.Canvas.class
                || geometry.getReturnType() != Void.TYPE) {
            off("Shutter.geometry is not (Canvas)void");
            return;
        }
        final List<Field> rects = fields(symbols, "Shutter.rects", RectF.class);
        final List<Field> linears = fields(symbols, "Shutter.linears", android.graphics.LinearGradient.class);
        final List<Field> sweeps = fields(symbols, "Shutter.sweep", android.graphics.SweepGradient.class);
        final Field ringPaint = field(symbols, "Shutter.ringPaint", Paint.class);
        if (rects == null || linears == null || sweeps == null || ringPaint == null) {
            off("Shutter.* groups empty or mistyped");
            return;
        }
        XposedHelpers.findAndHookMethod(CLASS, classLoader, "onSizeChanged",
            Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    int width = (Integer) param.args[0], height = (Integer) param.args[1];
                    int oldWidth = (Integer) param.args[2], oldHeight = (Integer) param.args[3];
                    if (oldWidth == 0 || oldHeight == 0 || (width == oldWidth && height == oldHeight)) return;
                    try {
                        recentre(param.thisObject, rects, linears, sweeps, ringPaint,
                            oldWidth / 2f, oldHeight / 2f,
                            (width - oldWidth) / 2f, (height - oldHeight) / 2f);
                    } catch (Throwable error) {
                        Log.e(TAG, "shutter recentre failed", error);
                    }
                }
            });
        installTransition(geometry.getDeclaringClass(), rects);
    }

    // Resolve 424's nested controller from the shutter, without obfuscated names.
    private static void installTransition(Class<?> button, List<Field> rects) {
        Field owner = null, width = null;
        Method draw = null;
        for (Field link : button.getDeclaredFields()) {
            Class<?> type = link.getType();
            if (!type.getName().startsWith(button.getPackage().getName() + ".")
                    || !type.getName().contains("$")) continue;
            Field view = null, size = null;
            int ints = 0, views = 0;
            for (Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType() == button) { view = field; views++; }
                if (field.getType() == int.class) { size = field; ints++; }
            }
            if (views != 1 || ints != 1 || java.lang.reflect.Modifier.isFinal(size.getModifiers())) continue;
            for (Method method : type.getDeclaredMethods()) {
                if (method.getReturnType() != void.class || java.lang.reflect.Modifier.isStatic(method.getModifiers())
                        || !java.util.Arrays.equals(method.getParameterTypes(), new Class<?>[] {
                            android.graphics.Canvas.class, float.class, boolean.class })) continue;
                if (draw != null) return;
                draw = method;
                owner = view;
                width = size;
            }
        }
        if (draw == null) return;
        final Field target = owner, oldWidth = width;
        target.setAccessible(true);
        oldWidth.setAccessible(true);
        de.robv.android.xposed.XposedBridge.hookMethod(draw, new XC_MethodHook() {
            private static final String KEY = "pop.shutter.previousWidth";

            @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                if (!Boolean.TRUE.equals(param.args[2])) return; // only ordinary -> retro
                android.view.View v = (android.view.View) target.get(param.thisObject);
                int old = oldWidth.getInt(param.thisObject);
                int now = v.getWidth();
                if (old <= 0 || now <= old || now != v.getHeight()) return;
                boolean centred = false;
                for (Field field : rects) {
                    RectF r = (RectF) field.get(v);
                    if (r == null || r.isEmpty()) continue;
                    if (Math.abs(r.centerX() - old / 2f) <= 1f && Math.abs(r.centerY() - old / 2f) <= 1f) return;
                    if (Math.abs(r.centerX() - now / 2f) <= 1f && Math.abs(r.centerY() - now / 2f) <= 1f) centred = true;
                }
                if (!centred) return;
                // The cache already uses the new centre. Use the original zero-delta
                // branch for this layer only; keep saveLayerAlpha and y5 intact.
                param.setObjectExtra(KEY, old);
                oldWidth.setInt(param.thisObject, now);
            }

            @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                Integer old = (Integer) param.getObjectExtra(KEY);
                if (old != null) oldWidth.setInt(param.thisObject, old);
            }
        });
    }

    /**
     * Moves the rect group to the new centre. Only rectangles still centred on the old view centre
     * are moved (1 px tolerance): the geometry method writes a whole group of RectFs, but some are
     * scratch/empty buffers (REA: g3 = new RectF(), j3/k3/l3 = new RectF(0,0,0,0)) that must not
     * be shifted.
     * No field is selected by name or by position.
     */
    private static void recentre(Object button, List<Field> rects, List<Field> linears,
            List<Field> sweeps, Field ringPaint, float oldCx, float oldCy, float dx, float dy)
            throws IllegalAccessException {
        for (Field field : rects) {
            Object value = field.get(button);
            if (!(value instanceof RectF)) continue;
            RectF rect = (RectF) value;
            if (Math.abs(rect.centerX() - oldCx) > 1f || Math.abs(rect.centerY() - oldCy) > 1f) continue;
            rect.offset(dx, dy);
        }
        for (Field field : linears) field.set(button, null);
        for (Field field : sweeps) field.set(button, null);
        Object paint = ringPaint.get(button);
        if (paint instanceof Paint) translateShader((Paint) paint, dx, dy);
        ((android.view.View) button).invalidate();
    }

    /**
     * The ring paint's SweepGradient was built on the old centre in the geometry method; the shader
     * has no public centre, so move it by the same delta. Its local matrix is identity until the
     * class sets one, hence a plain post-translate is the whole transform.
     */
    private static void translateShader(Paint paint, float dx, float dy) {
        Shader shader = paint.getShader();
        if (!(shader instanceof android.graphics.SweepGradient)) return;
        Matrix matrix = new Matrix();
        shader.getLocalMatrix(matrix);
        matrix.postTranslate(dx, dy);
        shader.setLocalMatrix(matrix);
    }

    private static List<Field> fields(Symbols symbols, String id, Class<?> type) {
        List<Field> out = new ArrayList<>();
        for (Object value : symbols.all(id)) {
            if (!(value instanceof Field)) return null;
            Field field = (Field) value;
            if (field.getType() != type) return null;
            try {
                field.setAccessible(true);
            } catch (Throwable error) {
                return null;
            }
            out.add(field);
        }
        return out.isEmpty() ? null : out;
    }

    private static Field field(Symbols symbols, String id, Class<?> type) {
        Field field = symbols.field(id);
        if (field.getType() != type) return null;
        try {
            field.setAccessible(true);
        } catch (Throwable error) {
            return null;
        }
        return field;
    }

    private static String missing(Symbols symbols) {
        StringBuilder out = new StringBuilder();
        for (String id : REQUIRED) {
            if (symbols.has(id)) continue;
            if (out.length() > 0) out.append(", ");
            out.append(id);
        }
        return out.toString();
    }

    /** One line per process: the fix is stat'ed on every camera start. */
    private static void off(String reason) {
        if (reported) return;
        reported = true;
        Log.i(TAG, "shutter geometry off (" + reason + ")");
    }
}
