package local.jiege.hook.pop;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * POP (retroCamera) still capture: feed the four panel values to the vendor BasicTone path.
 *
 * <p>The capture meta carries the four {@code KEY_MASTER_MODE_*} values, so the vendor BasicTone
 * node runs its classic (non-palette) path with the same saturation/contrast/tone/temperature the
 * panel shows. The palette request grant is intentionally left at the vendor default (FALSE):
 * BasicTone's palette path loads SimTool_Palette_Photo_Normal.ini and only consumes
 * saturation/contrast, while the classic path loads SimTool_Photo_Master.ini (SC/CWCM 32) and
 * consumes all four axes. This hook leaves the vendor palette grant alone.
 *
 * <p>SDR style (M4.6 fix): the SDR capture decision drops {@code aps_algo_basic_tone} together with
 * the HDR nodes, so the master values had no consumer and the still ignored every slider. When the
 * panel is non-neutral, add BasicTone back to the final capture algorithm list (same position as the
 * Ultra HDR list). At all-zero the node is left out on purpose: BasicTone's precheck returns early
 * for POP all-zero and would hand its 10-bit P010 input to the encoder unchanged.
 *
 * <p>Rear camera only since 2026-12-19: with {@code aps_algo_basic_tone} in a FRONT POP capture's
 * algorithm list, this ROM's still goes through the deferred offline JPEG path and the HAL rejects
 * the request ("ExecuteRequest failed 5"), after which libAlgoProcess aborts the camera with
 * "send ipe request failed" (measured 16:40, 20:34, 21:14, 21:25, 21:30, 21:35 — every front POP
 * still with a non-neutral panel). The front keeps its stock pipeline and the four sliders stay a
 * preview-only effect until a working vendor path is found.
 *
 * <p>Still behind the same gates: only {@code retroCamera} (the run-time {@code Lut3d.mode}
 * field), and only while neither {@code no_palette_capture} nor {@code pop_adjust_capture_off}
 * exists. At all-zero the four meta keys are still copied and BasicTone is not added.
 */
public final class PopPaletteCapture {
    private static final String TAG = "PopPaletteCapture";
    /** Existing symbol: Lut3dDataManager.mode (instance String). */
    private static final String MODE = "Lut3d.mode";
    private static final String POP = "retroCamera";
    /** The four panel values the vendor writes in addPictureMeta, in capture-meta order. */
    private static final String[] MASTER_KEYS = {
        "KEY_MASTER_MODE_SATURATION",
        "KEY_MASTER_MODE_CONTRAST",
        "KEY_MASTER_MODE_CYAN_MAGENTA",
        "KEY_MASTER_MODE_COLD_WARM",
    };
    private static final String[] MASTER_FIELDS = {
        "mSaturationValue",
        "mContrastValue",
        "mCyanMagentaValue",
        "mColdWarmValue",
    };
    private static final String[] MASTER_NAMES = {"sat", "light", "tone", "temp"};

    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/no_palette_capture");
    private static final File OFF_M43 =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_capture_off");

    private static Field lutField;
    private static Field modeField;

    private PopPaletteCapture() {}

    public static void installCamera(ClassLoader classLoader) {
        try {
            Symbols symbols = Symbols.get();
            if (!symbols.has(MODE)) {
                Log.i(TAG, "palette capture unavailable: missing " + MODE);
                return;
            }
            Field mode = symbols.field(MODE);
            if (!String.class.equals(mode.getType()) || Modifier.isStatic(mode.getModifiers())) {
                Log.i(TAG, "palette capture unavailable: mode field is not an instance String");
                return;
            }
            Field lut = lutSingleton(mode.getDeclaringClass());
            if (lut == null) {
                Log.i(TAG, "palette capture unavailable: lut singleton is not unique");
                return;
            }
            final Object algorithmKey;
            try {
                Class<?> processor = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.consumer.ApsProcessor", classLoader);
                Class<?> tagClass = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.common.util.CameraRequestTag", classLoader);
                Class<?> keys = XposedHelpers.findClass(
                    "com.oplus.ocs.camera.common.util.ParameterKeys", classLoader);
                algorithmKey = XposedHelpers.getStaticObjectField(keys, "KEY_CAPTURE_ALGO_LIST");
                if (algorithmKey == null) {
                    throw new IllegalStateException("KEY_CAPTURE_ALGO_LIST is null");
                }
                final Object[] masterKeys = new Object[MASTER_KEYS.length];
                for (int i = 0; i < MASTER_KEYS.length; i++) {
                    Object masterKey = XposedHelpers.getStaticObjectField(keys, MASTER_KEYS[i]);
                    if (masterKey == null) {
                        throw new IllegalStateException(MASTER_KEYS[i] + " is null");
                    }
                    masterKeys[i] = masterKey;
                }
                final String[] masterFields = new String[MASTER_FIELDS.length];
                for (int i = 0; i < MASTER_FIELDS.length; i++) {
                    Field field = tagClass.getDeclaredField(MASTER_FIELDS[i]);
                    if (field.getType() != int.class) {
                        throw new IllegalStateException(MASTER_FIELDS[i] + " is not int");
                    }
                    field.setAccessible(true);
                    masterFields[i] = MASTER_FIELDS[i];
                }
                mode.setAccessible(true);
                lut.setAccessible(true);
                modeField = mode;
                lutField = lut;
                XposedHelpers.findAndHookMethod(processor, "createMetaItemInfo", tagClass,
                    new XC_MethodHook() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable() || OFF.exists() || OFF_M43.exists()) return;
                            try {
                                if (!POP.equals(mode())) return;
                                Object tag = param.args[0];
                                Object meta = param.getResult();
                                if (meta == null) return;
                                int[] values = new int[masterKeys.length];
                                String[] before = new String[masterKeys.length];
                                for (int i = 0; i < masterKeys.length; i++) {
                                    values[i] = XposedHelpers.getIntField(tag, masterFields[i]);
                                    before[i] = String.valueOf(
                                        XposedHelpers.callMethod(meta, "get", masterKeys[i]));
                                    XposedHelpers.callMethod(meta, "setParameter", masterKeys[i],
                                        Integer.valueOf(values[i]));
                                }
                                String[] original = (String[]) XposedHelpers.callMethod(
                                    meta, "get", algorithmKey);
                                String[] effective = original;
                                if (rearCamera(tag) && PopAdjustCapture.shouldWrite(values)) {
                                    effective = PopCaptureAlgos.withBasicTone(original);
                                    if (effective != original) {
                                        XposedHelpers.callMethod(meta, "setParameter", algorithmKey,
                                            effective);
                                    }
                                }
                                StringBuilder line = new StringBuilder(160);
                                line.append("palette capture meta request=")
                                    .append(XposedHelpers.getIntField(tag, "mRequestId"))
                                    .append(" meta@").append(System.identityHashCode(meta))
                                    .append(" tag(sat/light/tone/temp)=").append(values[0]).append('/')
                                    .append(values[1]).append('/').append(values[2]).append('/')
                                    .append(values[3]);
                                for (int i = 0; i < masterKeys.length; i++) {
                                    Object after = XposedHelpers.callMethod(meta, "get", masterKeys[i]);
                                    line.append(' ').append(MASTER_NAMES[i]).append('=')
                                        .append(before[i]).append("->").append(after);
                                }
                                line.append(" algos=").append(Arrays.toString(effective));
                                if (effective != original) {
                                    line.append(" (basic_tone added, was ")
                                        .append(Arrays.toString(original)).append(')');
                                }
                                Log.i(TAG, line.toString());
                            } catch (Throwable error) {
                                Log.e(TAG, "palette capture meta", error);
                            }
                        }
                    });
            } catch (Throwable error) {
                Log.e(TAG, "palette capture unavailable: final meta hook not ready", error);
                return;
            }
            Log.i(TAG, "installed: capture master mode keys (palette grant left at vendor default"
                + ", BasicTone for SDR)"
                + (OFF.exists() || OFF_M43.exists() ? " (marker off)" : ""));
        } catch (Throwable error) {
            Log.e(TAG, "install failed", error);
        }
    }

    /** The single static field (on the manager or an inner class) whose type is the manager. */
    private static Field lutSingleton(Class<?> lut) {
        List<Class<?>> holders = new ArrayList<>();
        holders.add(lut);
        for (Class<?> inner : lut.getDeclaredClasses()) holders.add(inner);
        Field found = null;
        for (Class<?> holder : holders) {
            for (Field field : holder.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) continue;
                if (field.getType() != lut) continue;
                if (found != null) return null;
                found = field;
            }
        }
        return found;
    }

    /** Current mode name, or null when it cannot be read; callers never write on null. */
    private static String mode() {
        try {
            Object manager = lutField.get(null);
            Object value = modeField.get(manager);
            return value instanceof String ? (String) value : null;
        } catch (Throwable error) {
            return null;
        }
    }

    /**
     * Rear camera only: this ROM's FRONT still cannot carry aps_algo_basic_tone (the deferred
     * offline JPEG request is rejected by the HAL and the camera aborts). An unreadable camera id
     * is treated as "front" so the guard stays in place instead of risking the abort.
     */
    private static boolean rearCamera(Object tag) {
        try {
            return XposedHelpers.getIntField(tag, "mRearFrontCameraId") == 0;
        } catch (Throwable error) {
            return false;
        }
    }
}
