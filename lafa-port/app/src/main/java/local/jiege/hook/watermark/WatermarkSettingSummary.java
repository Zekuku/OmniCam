package local.jiege.hook.watermark;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.DataStore;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Camera settings: the 水印 row's right-hand state.
 *
 * The gallery watermark page writes the capture switch through the gallery connection, and the
 * camera stores it as "pref_watermark_capture_switch_key" (off after the user turns the page's 照片水印
 * switch off - verified in the camera's own preferences). This build's settings page nevertheless
 * keeps showing 已开启, because the row text is built without reading that key. The row is a stock
 * view, so it is refreshed here from the same stored key when the settings page resumes: 已开启 when
 * the value is "on", 已关闭 when it is "off". Leave the assignment empty if the read fails.
 */
public final class WatermarkSettingSummary {
    private static final String TAG = "WatermarkSettingSummary";
    private static final String ACTIVITY = "com.oplus.camera.setting.CameraSettingActivity";
    private static final String SWITCH_KEY = "pref_watermark_capture_switch_key";
    private static final String ROW_TITLE = "水印";

    private WatermarkSettingSummary() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "settings summary", () -> {
            final Class<?> activity = XposedHelpers.findClass(ACTIVITY, classLoader);
            // onResume lives on one of the camera's base activities, not on this class.
            Class<?> declaring = activity;
            while (declaring != null && declaring != Object.class) {
                try {
                    declaring.getDeclaredMethod("onResume");
                    break;
                } catch (NoSuchMethodException missing) {
                    declaring = declaring.getSuperclass();
                }
            }
            if (declaring == null || declaring == Object.class) {
                throw new IllegalStateException("no onResume above " + activity.getName());
            }
            XposedHelpers.findAndHookMethod(declaring, "onResume", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!activity.isInstance(param.thisObject)) return;
                    final Activity page = (Activity) param.thisObject;
                    Handler handler = new Handler(Looper.getMainLooper());
                    for (long delay : new long[] {300L, 1200L, 2800L}) {
                        handler.postDelayed(() -> refresh(page, classLoader), delay);
                    }
                }
            });
            Log.i(TAG, "settings summary hooked, onResume in " + declaring.getName());
        });
    }

    private static void refresh(Activity page, ClassLoader classLoader) {
        if (page.isFinishing() || page.isDestroyed()) return;
        try {
            String resource = summaryResource(classLoader);
            int id = resource == null ? 0
                : page.getResources().getIdentifier(resource, "string", page.getPackageName());
            String text = id == 0 ? "" : page.getString(id);
            int changed = apply(page.getWindow().getDecorView(), text);
            if (changed > 0 && id != 0) Log.i(TAG, "watermark row -> " + text);
        } catch (Throwable error) {
            Log.e(TAG, "summary refresh failed", error);
        }
    }

    /**
     * Locates the row by its title (the settings row title is exactly 水印) and then the assignment
     * view inside that row's own container, so neighbouring rows (快门, 照片查看方向, ...) are left
     * alone.
     */
    private static int apply(View view, String text) {
        int changed = 0;
        if (view instanceof TextView) {
            CharSequence value = ((TextView) view).getText();
            if (value != null && ROW_TITLE.equals(value.toString())) {
                TextView assignment = assignmentOf((View) view);
                if (assignment != null && !text.contentEquals(assignment.getText())) {
                    assignment.setText(text);
                    changed = 1;
                }
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) changed += apply(group.getChildAt(i), text);
        }
        return changed;
    }

    /** title >> messageLayout >> row, with the assignment view next to messageLayout. */
    private static TextView assignmentOf(View title) {
        View row = title;
        while (row != null && !(row instanceof ViewGroup)) row = (View) row.getParent();
        if (row == null) return null;
        View parent = (View) row.getParent();
        if (parent instanceof ViewGroup) row = parent;
        return findAssignment((ViewGroup) row);
    }

    private static TextView findAssignment(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView && child.getId() != View.NO_ID
                    && "assignment".equals(entryName(child, child.getId()))) {
                return (TextView) child;
            }
            if (child instanceof ViewGroup) {
                TextView found = findAssignment((ViewGroup) child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static String entryName(View view, int id) {
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Use the camera's capture setting and its stock default for a key with no saved value. */
    private static String summaryResource(ClassLoader classLoader) {
        try {
            Symbols symbols = Symbols.get();
            Object key = DataStore.key(symbols, "Keys.styleId", SWITCH_KEY);
            Object value = DataStore.get(symbols, classLoader, key, "off");
            if ("on".equals(value)) return "camera_description_button_on";
            if ("off".equals(value)) return "camera_description_button_off";
        } catch (Throwable error) {
            Log.e(TAG, "watermark switch read failed", error);
        }
        return null;
    }
}
