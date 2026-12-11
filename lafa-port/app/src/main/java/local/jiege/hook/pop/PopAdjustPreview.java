package local.jiege.hook.pop;

import android.os.SystemClock;

import java.io.File;
import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * Makes the POP adjust sliders reach the viewfinder (round 58).
 *
 * <p>Round 32 found the chain and round 58 measured it: the panel callback, the four
 * {@code Lut3dDataManager} setters, the combine ({@code CombineLutHelper.process}) and the four
 * {@code BaseMode} setters all run, and a new combined table is stored in {@code Lut3dDataManager.c}
 * for every slider tick. The viewfinder still never changed, because the table only reaches the
 * renderer from two places:
 * <ul>
 *   <li>{@code co.l.A0} -> {@code Lut3dDataManager.f(...)} -> only when the render type or the mode
 *       name changes (once per mode entry) -> {@code co.h} -> {@code gl.o.v(table, lutSize,
 *       true)};</li>
 *   <li>{@code gl.o.y0}, the per-frame draw, refreshes that same texture only while a filter preset
 *       switch is in flight ({@code k} set by {@code TexturePreviewRequest.beginPresetSwitch}) and
 *       only for two of the shader programs.</li>
 * </ul>
 * A slider drag does neither, so the new table sat unused. Measured: with the value changed,
 * {@code k=false}, zero uploads; replaying {@code gl.o.v} by hand changed the viewfinder pixels.
 *
 * <p>This hook replays {@code gl.o.v} on the GL thread when the table actually changed, which is
 * exactly the call the mode-entry path makes. It is limited to {@code retroCamera} (the mode name
 * {@code Lut3dDataManager.f} stored) and throttled, so a drag uploads at most ~12 times a second;
 * the last value of a drag is always applied because the identity check runs every frame.
 *
 * <p>Marker {@code files/jiege/pop_adjust_preview_off} disables it (A/B and rollback). Log tag
 * {@code PopAdjustPreview}: one line when the table is applied after a change, one when it settles.
 */
public final class PopAdjustPreview {
    private static final String TAG = "PopAdjustPreview";
    private static final File OFF =
        new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_preview_off");
    private static final long MIN_INTERVAL_MS = 80;
    private static final long SETTLE_LOG_MS = 1000;

    private static float[] applied;
    private static long appliedAt;
    private static long loggedAt;
    private static int appliedCount;
    private static boolean offLogged;
    /**
     * Resolved once: {@code apply} runs on the GL thread for every drawn frame, and looking the
     * fields up there (Class.forName + getDeclaredField) was measurably expensive (round 61 lag
     * hunt). The marker is only stat'ed once a second for the same reason.
     */
    private static Class<?> lutClass;
    private static Field holderField;
    private static Field modeField;
    private static Field dataField;
    private static Field sizeField;
    private static long markerCheckedAt;
    private static boolean off;

    private PopAdjustPreview() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "viewfinder table replay", () -> {
            Class<?> renderer = XposedHelpers.findClass("com.oplus.camera.common.gl.o", classLoader);
            lutClass = XposedHelpers.findClass(
                "com.oplus.camera.common.utils.Lut3dDataManager", classLoader);
            holderField = Class.forName(lutClass.getName() + "$b", false,
                lutClass.getClassLoader()).getDeclaredField("a");
            holderField.setAccessible(true);
            modeField = lutClass.getDeclaredField("P");
            modeField.setAccessible(true);
            dataField = lutClass.getDeclaredField("c");
            dataField.setAccessible(true);
            sizeField = lutClass.getDeclaredField("t");
            sizeField.setAccessible(true);
            XposedBridge.hookAllMethods(renderer, "y0", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    apply(param.thisObject);
                }
            });
        });
        Log.i(TAG, "installed");
    }

    private static void apply(Object renderer) {
        long stamp = SystemClock.uptimeMillis();
        if (stamp - markerCheckedAt >= 1000) {
            markerCheckedAt = stamp;
            off = OFF.exists();
            if (off && !offLogged) {
                offLogged = true;
                Log.i(TAG, "off (marker), stock viewfinder");
            } else if (!off) {
                offLogged = false;
            }
        }
        if (off) return;
        Object lut;
        try {
            lut = holderField.get(null);
        } catch (Throwable error) {
            return;
        }
        if (lut == null) return;
        try {
            if (!"retroCamera".equals(modeField.get(lut))) return;  // POP only, every other mode stock
            float[] table = (float[]) dataField.get(lut);
            if (table == null || table == applied) return;        // nothing new since the last draw
            long now = stamp;
            if (now - appliedAt < MIN_INTERVAL_MS) return;        // a drag ticks faster than this
            int lutSize = sizeField.getInt(lut);
            if (lutSize <= 0) return;
            XposedHelpers.callMethod(renderer, "v",
                new Class<?>[] {float[].class, int.class, boolean.class},
                new Object[] {table, lutSize, true});
            applied = table;
            appliedAt = now;
            appliedCount++;
            if (now - loggedAt >= SETTLE_LOG_MS) {
                loggedAt = now;
                Log.i(TAG, "viewfinder table " + appliedCount + " applied, lutSize " + lutSize);
            }
        } catch (Throwable error) {
            Log.e(TAG, "apply viewfinder table", error);
        }
    }
}
