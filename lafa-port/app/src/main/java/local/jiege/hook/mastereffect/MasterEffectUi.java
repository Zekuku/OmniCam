package local.jiege.hook.mastereffect;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;

/**
 * 大师模式里的「效果」面板：快捷焦段右侧一个圆形入口，点开是一排滑杆（饱和度 / 对比度 / 暗角 / 锐度）。
 *
 * 原厂的这套面板（nf.a3，master_effect_layout）在 lafa 上没有任何入口：它唯一的创建者
 * kf.n.E2() 只在「理光 GR」分支里被调用，大师模式走不到。所以这里自己画一个，行为照原厂：
 * 滑杆 0–100，默认 0，重置回 0，值在模式/相机重启后保留。
 *
 * 数值落地：
 *   files/jiege/master_effect_ui.txt   本面板的四个值（sat=…,con=…,vig=…,sha=…），给其它 hook 读；
 *   files/jiege/master_effect.txt      MasterPaletteProbe 读的两个值（sat=…,con=…），
 *                                      拍照请求前写进调色盘（取景器立刻变色）。
 * 暗角 / 锐度目前没有相机请求参数可写，先只存值，等成片链路打通再接。
 */
public final class MasterEffectUi {
    private static final String TAG = "MasterEffectUi";
    private static final String DIR = "/data/user/0/com.oplus.camera/files/jiege";
    private static final File VALUES = new File(DIR, "master_effect_ui.txt");
    private static final File PALETTE = new File(DIR, "master_effect.txt");

    private static final String MODE_KEY = "pref_camera_mode_key";
    private static final String MASTER = "professional";

    private static final String TAG_ENTRY = "jiege_master_effect_entry";
    private static final String TAG_OVERLAY = "jiege_master_effect_overlay";

    private static final String[] NAMES = {"饱和度", "对比度", "暗角", "锐度"};
    private static final String[] KEYS = {"sat", "con", "vig", "sha"};

    private static final int[] values = new int[4];
    private static Activity activity;
    private static FrameLayout overlay;
    private static View entry;
    private static LinearLayout panel;
    private static boolean master;
    private static ClassLoader loader;
    private static volatile boolean loggedMode;

    private MasterEffectUi() {}

    public static void installCamera(ClassLoader classLoader) {
        loader = classLoader;
        load();
        Class<?> camera = XposedHelpers.findClass("com.oplus.camera.Camera", classLoader);
        XC_MethodHook hook = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                final Activity current = (Activity) param.thisObject;
                View decor = current.getWindow().getDecorView();
                decor.post(() -> attach(current));
                decor.postDelayed(() -> attach(current), 1500);
            }
        };
        int hooked = 0;
        for (String name : new String[]{"onCreate", "onResume"}) {
            java.lang.reflect.Method method = findInHierarchy(camera, name);
            if (method != null) {
                XposedBridge.hookMethod(method, hook);
                hooked++;
            }
        }
        Log.i(TAG, "installed, hooked " + hooked + " values " + describe());
    }

    private static java.lang.reflect.Method findInHierarchy(Class<?> type, String name) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == 0) return m;
            }
        }
        return null;
    }

    private static void attach(Activity current) {
        try {
            ViewGroup root = (ViewGroup) current.findViewById(android.R.id.content);
            if (root == null) return;
            if (overlay != null && overlay.getParent() == root) {
                applyModeVisibility();
                return;
            }
            activity = current;
            overlay = new FrameLayout(current);
            overlay.setTag(TAG_OVERLAY);
            overlay.setClipChildren(false);
            root.addView(overlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            entry = buildEntry(current);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    dp(current, 52), dp(current, 52), Gravity.END | Gravity.BOTTOM);
            params.rightMargin = dp(current, 90);
            params.bottomMargin = dp(current, 168);
            overlay.addView(entry, params);
            entry.setVisibility(View.GONE);

            watchMode();
            Log.i(TAG, "attached");
        } catch (Throwable error) {
            Log.e(TAG, "attach failed", error);
        }
    }

    private static View buildEntry(Activity current) {
        final TextView button = new TextView(current);
        button.setTag(TAG_ENTRY);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x66000000);
        bg.setStroke(Math.max(1, dp(current, 1)), 0x99FFFFFF);
        button.setBackground(bg);
        button.setText("效果");
        button.setTextColor(Color.WHITE);
        button.setTextSize(12f);
        button.setGravity(Gravity.CENTER);
        button.setAlpha(0.92f);
        button.setOnClickListener(view -> togglePanel(current));
        return button;
    }

    private static void watchMode() {
        final Handler main = new Handler(Looper.getMainLooper());
        final Runnable poll = new Runnable() {
            @Override public void run() {
                try {
                    boolean now = isMasterMode();
                    if (now != master) {
                        master = now;
                        Log.i(TAG, "master mode " + now);
                        applyModeVisibility();
                    }
                } catch (Throwable error) {
                    if (!loggedMode) {
                        loggedMode = true;
                        Log.e(TAG, "mode poll", error);
                    }
                }
                main.postDelayed(this, 500);
            }
        };
        main.postDelayed(poll, 300);
    }

    private static void applyModeVisibility() {
        if (entry == null) return;
        entry.setVisibility(master ? View.VISIBLE : View.GONE);
        if (!master && panel != null) panel.setVisibility(View.GONE);
    }

    private static boolean isMasterMode() {
        Object key = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("cb.a", loader), "b", MODE_KEY);
        Object manager = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("com.oplus.camera.data.DataManager", loader), "getInstance");
        Object value = XposedHelpers.callMethod(manager, "b", key, "common");
        return MASTER.equals(value);
    }

    private static void togglePanel(Activity current) {
        if (panel != null && panel.getVisibility() == View.VISIBLE) {
            panel.setVisibility(View.GONE);
            return;
        }
        if (panel == null) {
            panel = buildPanel(current);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                    dp(current, 340), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            overlay.addView(panel, params);
        }
        panel.setVisibility(View.VISIBLE);
        Log.i(TAG, "panel shown " + describe());
    }

    private static LinearLayout buildPanel(Activity current) {
        LinearLayout root = new LinearLayout(current);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF0121212);
        bg.setCornerRadius(dp(current, 18));
        bg.setStroke(Math.max(1, dp(current, 1)), 0x55FFFFFF);
        root.setBackground(bg);
        int pad = dp(current, 10);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout header = new LinearLayout(current);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView title = new TextView(current);
        title.setText("大师效果");
        title.setTextColor(Color.WHITE);
        title.setTextSize(14f);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, titleParams);

        TextView reset = new TextView(current);
        reset.setText("重置");
        reset.setTextColor(0xFF7CC4FF);
        reset.setTextSize(12f);
        reset.setOnClickListener(view -> {
            for (int i = 0; i < values.length; i++) values[i] = 0;
            save();
            for (int i = 0; i < root.getChildCount(); i++) refreshRow(i);
            Log.i(TAG, "reset");
        });
        header.addView(reset);
        root.addView(header);

        for (int i = 0; i < NAMES.length; i++) root.addView(buildRow(current, i, pad));
        return root;
    }

    private static View buildRow(Activity current, final int index, int pad) {
        LinearLayout row = new LinearLayout(current);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, pad / 2, 0, 0);
        row.setTag("row" + index);

        LinearLayout labels = new LinearLayout(current);
        labels.setOrientation(LinearLayout.HORIZONTAL);
        TextView name = new TextView(current);
        name.setText(NAMES[index]);
        name.setTextColor(0xFFDDDDDD);
        name.setTextSize(12f);
        labels.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView value = new TextView(current);
        value.setTag("value");
        value.setText(String.valueOf(values[index]));
        value.setTextColor(Color.WHITE);
        value.setTextSize(12f);
        labels.addView(value);
        row.addView(labels);

        SeekBar bar = new SeekBar(current);
        bar.setTag("bar");
        bar.setMax(100);
        bar.setProgress(values[index]);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                values[index] = progress;
                value.setText(String.valueOf(progress));
                save();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                Log.i(TAG, KEYS[index] + "=" + values[index] + " " + describe());
            }
        });
        row.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(current, 26)));
        return row;
    }

    private static void refreshRow(int index) {
        if (panel == null || index >= panel.getChildCount()) return;
        View row = panel.getChildAt(index);
        if (!(row instanceof ViewGroup) || !("row" + index).equals(row.getTag())) return;
        ViewGroup group = (ViewGroup) row;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof SeekBar) ((SeekBar) child).setProgress(values[index]);
            if (child instanceof ViewGroup) {
                ViewGroup labels = (ViewGroup) child;
                for (int j = 0; j < labels.getChildCount(); j++) {
                    View label = labels.getChildAt(j);
                    if ("value".equals(label.getTag()) && label instanceof TextView) {
                        ((TextView) label).setText(String.valueOf(values[index]));
                    }
                }
            }
        }
    }

    private static void load() {
        String text = read(VALUES);
        for (String part : text.split("[,\\n]")) {
            String[] kv = part.trim().split("=");
            if (kv.length != 2) continue;
            int index = indexOf(kv[0].trim());
            if (index < 0) continue;
            try {
                values[index] = Math.max(0, Math.min(100, Integer.parseInt(kv[1].trim())));
            } catch (NumberFormatException ignored) {
                // A corrupted value keeps the default.
            }
        }
    }

    private static void save() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) text.append(',');
            text.append(KEYS[i]).append('=').append(values[i]);
        }
        write(VALUES, text.toString());
        // The palette probe reads this one; saturation / contrast only for now.
        write(PALETTE, "sat=" + values[0] + ",con=" + values[1]);
    }

    private static String describe() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) text.append(' ');
            text.append(KEYS[i]).append('=').append(values[i]);
        }
        return text.toString();
    }

    private static int indexOf(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return i;
        return -1;
    }

    private static int dp(Activity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private static String read(File file) {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[(int) Math.min(file.length(), 4096)];
            int count = in.read(buffer);
            return count <= 0 ? "" : new String(buffer, 0, count, "UTF-8").trim();
        } catch (Throwable missing) {
            return "";
        }
    }

    private static void write(File file, String text) {
        try {
            //noinspection ResultOfMethodCallIgnored
            file.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(text.getBytes("UTF-8"));
                out.getFD().sync();
            }
        } catch (Throwable error) {
            Log.e(TAG, "write " + file.getName() + " failed", error);
        }
    }
}
