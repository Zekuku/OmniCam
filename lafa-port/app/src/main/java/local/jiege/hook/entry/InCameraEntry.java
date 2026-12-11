package local.jiege.hook.entry;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * lafa port: a "色彩" entry in the camera's top setting bar. Tapping it opens an in-camera list of
 * the colour engines; choosing one writes a request that the module's root watcher binds into the
 * BasicTone LMT slot. The camera keeps running: the next capture reads the new table.
 */
public final class InCameraEntry {
    private static final String TAG = "InCameraEntry";
    private static final String MODULE_PACKAGE = "local.zk.camera";
    private static final String TAG_VIEW = "jiege_color_engine";
    private static final String TAG_PANEL = "jiege_color_panel";
    private static View currentPanel;
    private static final String REQUEST = "lafa_request";
    private static final String APPLIED = "lafa_applied";

    /** The module's look ids, in strip order; also the settings app's colour engine list. */
    public static final String[] LOOKS = {
        "stock", "film_portra400", "film_gold200", "film_fuji_c200", "film_gr_posi", "hncs_5550", "leica_m9_5550",
    };
    public static final String[] LABELS = {
        "原厂", "胶片 · Portra 400", "胶片 · Gold 200", "胶片 · Fuji C200", "理光 GR 正片", "哈苏 HNCS", "Leica M9",
    };

    private InCameraEntry() {}

    public static void installCamera(ClassLoader classLoader) {
        Class<?> camera = XposedHelpers.findClass("com.oplus.camera.Camera", classLoader);
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                final Activity activity = (Activity) param.thisObject;
                View decor = activity.getWindow().getDecorView();
                decor.post(() -> addEntry(activity));
                decor.postDelayed(() -> addEntry(activity), 1200);
            }
        };
        int hooked = 0;
        for (String name : new String[]{"onResume", "onCreate"}) {
            java.lang.reflect.Method method = findInHierarchy(camera, name);
            if (method != null) {
                XposedBridge.hookMethod(method, hook);
                hooked++;
            }
        }
        Log.i(TAG, "installed, hooked " + hooked);
    }

    private static java.lang.reflect.Method findInHierarchy(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == 0) return m;
            }
        }
        return null;
    }

    private static void addEntry(Activity activity) {
        try {
            View root = activity.findViewById(android.R.id.content);
            if (root == null) return;
            if (((ViewGroup) root).findViewWithTag(TAG_VIEW) != null) return;
            int id = activity.getResources().getIdentifier("oplus_setting_bar_right", "id", "com.oplus.camera");
            if (id == 0) return;
            View barView = activity.findViewById(id);
            if (!(barView instanceof ViewGroup)) {
                Log.i(TAG, "setting bar not found");
                return;
            }
            ViewGroup bar = (ViewGroup) barView;
            float density = activity.getResources().getDisplayMetrics().density;
            int size = Math.round(40 * density);
            int margin = Math.round(4 * density);

            ImageView button = new ImageView(activity);
            button.setTag(TAG_VIEW);
            try {
                Context module = activity.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY);
                int res = module.getResources().getIdentifier("ic_lafa_color", "drawable", MODULE_PACKAGE);
                if (res != 0) button.setImageDrawable(module.getResources().getDrawable(res, null));
            } catch (Throwable error) {
                Log.e(TAG, "icon load failed", error);
            }
            if (button.getDrawable() == null) {
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                bg.setColor(0x55000000);
                bg.setStroke(Math.max(1, margin / 4), 0x99FFFFFF);
                button.setBackground(bg);
            }
            button.setColorFilter(Color.WHITE);
            int pad = Math.round(8 * density);
            button.setPadding(pad, pad, pad, pad);
            button.setOnClickListener(view -> openSettings(activity));

            ViewGroup.LayoutParams params = bar instanceof LinearLayout
                    ? new LinearLayout.LayoutParams(size, size)
                    : new ViewGroup.LayoutParams(size, size);
            if (params instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) params).setMargins(margin, 0, margin, 0);
            }
            bar.addView(button, params);
            StringBuilder chain = new StringBuilder();
            View v = bar;
            for (int i = 0; i < 6 && v != null; i++) {
                chain.append(v.getClass().getSimpleName()).append('(').append(v.getWidth()).append('x').append(v.getHeight()).append(") ");
                v = v.getParent() instanceof View ? (View) v.getParent() : null;
            }
            Log.i(TAG, "entry added, chain: " + chain);
        } catch (Throwable error) {
            Log.e(TAG, "add entry failed", error);
        }
    }

    private static int currentIndex(Activity activity) {
        try {
            String applied = read(new File(activity.getFilesDir(), APPLIED)).trim();
            for (int i = 0; i < LOOKS.length; i++) if (LOOKS[i].equals(applied)) return i;
        } catch (Throwable ignored) {}
        return 0;
    }

    private static void openSettings(Activity activity) {
        try {
            android.content.Intent intent = new android.content.Intent();
            intent.setClassName(MODULE_PACKAGE, "local.jiege.ui.SettingsActivity");
            intent.putExtra("lafa_color", true);
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
            Log.i(TAG, "open settings");
        } catch (Throwable error) {
            Log.e(TAG, "open settings failed", error);
        }
    }

    private static void showLooks(Activity activity) {
        try {
            ViewGroup root = (ViewGroup) activity.findViewById(android.R.id.content);
            View bar0 = activity.findViewById(activity.getResources().getIdentifier("oplus_setting_bar_right", "id", "com.oplus.camera"));
            if (bar0 != null) {
                View p = (View) bar0.getParent();
                while (p != null && !p.getClass().getSimpleName().equals("ScreenRelativeLayout")) {
                    p = p.getParent() instanceof View ? (View) p.getParent() : null;
                }
                if (p instanceof ViewGroup) root = (ViewGroup) p;
            }
            if (root == null) return;
            if (currentPanel != null && currentPanel.getParent() == root) {
                root.removeView(currentPanel);
                currentPanel = null;
                return;
            }
            float density = activity.getResources().getDisplayMetrics().density;
            LinearLayout panel = new LinearLayout(activity);
            panel.setTag(TAG_PANEL);
            panel.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF0121212);
            bg.setCornerRadius(18 * density);
            bg.setStroke(Math.max(1, Math.round(density)), 0x55FFFFFF);
            panel.setBackground(bg);
            int pad = Math.round(10 * density);
            panel.setPadding(pad, pad, pad, pad);

            TextView title = new TextView(activity);
            title.setText("色彩引擎");
            title.setTextColor(Color.WHITE);
            title.setTextSize(14f);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            title.setPadding(pad, pad / 2, pad, pad);
            panel.addView(title);

            int checked = currentIndex(activity);
            for (int i = 0; i < LABELS.length; i++) {
                final int index = i;
                TextView row = new TextView(activity);
                row.setText((i == checked ? "●  " : "○  ") + LABELS[i]);
                row.setTextColor(i == checked ? 0xFF7CC4FF : Color.WHITE);
                row.setTextSize(15f);
                row.setPadding(pad, pad, pad, pad);
                row.setOnClickListener(view -> {
                    write(new File(activity.getFilesDir(), REQUEST), LOOKS[index]);
                    Toast.makeText(activity, "已切换：" + LABELS[index] + "（下一张照片生效）", Toast.LENGTH_SHORT).show();
                    if (currentPanel != null) { currentPanel.setVisibility(View.GONE); currentPanel = null; }
                    Log.i(TAG, "look selected " + LOOKS[index]);
                });
                panel.addView(row);
            }

            android.widget.FrameLayout.LayoutParams params = new android.widget.FrameLayout.LayoutParams(
                    Math.round(230 * density), ViewGroup.LayoutParams.WRAP_CONTENT);
            params.gravity = android.view.Gravity.END | android.view.Gravity.BOTTOM;
            params.rightMargin = Math.round(12 * density);
            params.bottomMargin = Math.round(90 * density);
            root.addView(panel, params);
            currentPanel = panel;
            Log.i(TAG, "panel shown, current=" + checked);
        } catch (Throwable error) {
            Log.e(TAG, "panel failed", error);
        }
    }

    private static String read(File file) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[(int) file.length()];
            int n = in.read(buffer);
            return new String(buffer, 0, Math.max(0, n)).trim();
        } catch (Throwable error) {
            return "";
        }
    }

    private static void write(File file, String value) {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(value.getBytes());
            out.getFD().sync();
        } catch (Throwable error) {
            Log.e(TAG, "write request failed", error);
        }
    }
}
