package local.jiege.hook.xpan;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * GT8's camera APK ships the whole XPAN UI, but 49 of its drawables are 0-byte stubs. In
 * particular xpan_triangle_indicator_with_shadow (0x7f080a29) is a layer-list whose only item
 * points at xpan_triangle_indicator_with_shadow_bg (0x7f080a2a, a 0-byte webp). Inflating it makes
 * LayerDrawable throw "item tag requires a drawable" and kills the camera Activity.
 *
 * <p>These are supplied from module assets/xpan_res, extracted from the reference Find X10 Pro Max
 * camera. The main hook targets androidx.core.content.a$a.b(Context,int), the exact bridge the
 * XPAN widget calls when it loads 0x7f080a29. Returning a real Drawable there avoids inflating the
 * broken layer-list entirely.
 */
final class XpanAssets {
    private static final String TAG = "XpanAssets";
    private static final String BRIDGE = "androidx.core.content.a$a";
    private static final Map<Integer, String> ASSETS = new HashMap<>();
    // 0x7f080a29 is the layer-list itself (not 0-byte on GT8), but its only child is the stub.
    // Answer it directly with the reference triangle bitmap so the layer-list is never inflated.
    private static final int LAYER_ID = 0x7f080a29;
    private static final String LAYER_ASSET = "7f080a2a.png";

    private XpanAssets() {}

    static void install(ClassLoader loader) {
        loadIndex();
        Log.i(TAG, "index loaded: " + ASSETS.size() + " stub drawables");
        // 开机自检：主动读一次关键图，确认模块 APK 里的资源可读（不用进 XPAN 就能判断）。
        Bitmap probe = readBitmap(LAYER_ASSET);
        Log.i(TAG, "SELFCHECK " + LAYER_ASSET + " = " +
            (probe == null ? "FAIL" : (probe.getWidth() + "x" + probe.getHeight())));
        // The XPAN exposure wheel calls ContextCompat.getDrawable -> androidx.core.content.a$a.b.
        // Hook that app-side bridge with the相机 class loader: reliable, no framework hook needed.
        try {
            Class<?> bridge = XposedHelpers.findClass(BRIDGE, loader);
            XposedHelpers.findAndHookMethod(bridge, "b", Context.class, int.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        int id = (Integer) p.args[1];
                        String asset = null;
                        if (id == LAYER_ID) asset = LAYER_ASSET;
                        else asset = ASSETS.get(id);
                        if (asset == null) return;
                        Context ctx = (Context) p.args[0];
                        Drawable d = load(asset, ctx == null ? null : ctx.getResources());
                        if (d != null) {
                            p.setResult(d);
                            Log.i(TAG, "bridge " + Integer.toHexString(id) + " -> " + asset);
                        }
                    }
                });
            Log.i(TAG, "bridge hook installed on " + BRIDGE);
        } catch (Throwable e) {
            Log.e(TAG, "bridge hook failed", e);
        }
        // Some builds use the reordered (int, Context) helper a.b; cover it too.
        try {
            Class<?> compat = XposedHelpers.findClass("androidx.core.content.a", loader);
            XposedHelpers.findAndHookMethod(compat, "b", int.class, Context.class,
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        int id = (Integer) p.args[0];
                        String asset = (id == LAYER_ID) ? LAYER_ASSET : ASSETS.get(id);
                        if (asset == null) return;
                        Context ctx = (Context) p.args[1];
                        Drawable d = load(asset, ctx == null ? null : ctx.getResources());
                        if (d != null) { p.setResult(d); Log.i(TAG, "compat bridge " + Integer.toHexString(id)); }
                    }
                });
            Log.i(TAG, "compat bridge hook installed");
        } catch (Throwable e) {
            Log.i(TAG, "compat bridge hook skipped: " + e.getMessage());
        }
        // Belt-and-braces: also answer the raw Resources lookups for the stubbed IDs.
        try {
            XposedHelpers.findAndHookMethod(Resources.class, "getDrawable",
                int.class, Resources.Theme.class, new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        int id = (Integer) p.args[0];
                        String asset = ASSETS.get(id);
                        if (asset == null) return;
                        Drawable d = load(asset, (Resources) p.thisObject);
                        if (d != null) { p.setResult(d); Log.i(TAG, "res " + Integer.toHexString(id)); }
                    }
                });
            Log.i(TAG, "Resources hook installed");
        } catch (Throwable e) {
            Log.e(TAG, "Resources hook failed", e);
        }
    }

    private static void loadIndex() {
        ASSETS.put(LAYER_ID, LAYER_ASSET);
        String apk = Symbols.modulePath();
        if (apk == null) {
            Log.i(TAG, "module path null");
            return;
        }
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry entry = zip.getEntry("assets/xpan_res/index.json");
            if (entry == null) {
                Log.i(TAG, "index.json missing (hardcoded layer fallback still active)");
                return;
            }
            try (BufferedReader r = new BufferedReader(new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8))) {
                String line, id = null, asset = null;
                while ((line = r.readLine()) != null) {
                    if (line.contains("res_id")) id = jsonValue(line);
                    if (line.contains("asset")) asset = jsonValue(line);
                    if (id != null && asset != null) {
                        try { ASSETS.put((int) Long.parseLong(id.substring(2), 16), asset); } catch (Throwable ignored) {}
                        id = null; asset = null;
                    }
                }
            }
        } catch (Throwable e) { Log.e(TAG, "read index", e); }
    }

    private static String jsonValue(String line) {
        int c = line.indexOf(':');
        if (c < 0) return null;
        String v = line.substring(c + 1).trim();
        int a = v.indexOf('"'), b = v.lastIndexOf('"');
        return (a >= 0 && b > a) ? v.substring(a + 1, b) : null;
    }

    private static Drawable load(String asset, Resources res) {
        Bitmap bm = readBitmap(asset);
        if (bm == null) return null;
        try {
            Drawable d = new BitmapDrawable(res, bm);
            Log.i(TAG, "decoded " + asset + " " + bm.getWidth() + "x" + bm.getHeight());
            return d;
        } catch (Throwable t) {
            Log.e(TAG, "make drawable " + asset, t);
            return null;
        }
    }

    /**
     * Decoded icons by asset name. Every panel rebuild asks for the same stubs again; each miss used
     * to reopen the module APK and decode the whole image on the main thread. The cache is dropped
     * when the APK itself changes (update), so a new build never shows the old icons.
     */
    private static final Map<String, Bitmap> ICONS = new java.util.concurrent.ConcurrentHashMap<>();
    private static String iconStamp;

    private static void cacheStamp(String apk) {
        File file = new File(apk);
        String stamp = apk + ":" + file.length() + ":" + file.lastModified();
        if (stamp.equals(iconStamp)) return;
        ICONS.clear();
        iconStamp = stamp;
    }

    /** Read the image straight out of the module APK (class-loader resources are not visible in the camera process). */
    private static Bitmap readBitmap(String asset) {
        String apk = Symbols.modulePath();
        if (apk == null) { Log.i(TAG, "module path null"); return null; }
        cacheStamp(apk);
        Bitmap cached = ICONS.get(asset);
        if (cached != null && !cached.isRecycled()) return cached;
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry e = zip.getEntry("assets/xpan_res/" + asset);
            if (e == null) { Log.i(TAG, "zip entry missing " + asset); return null; }
            try (InputStream in = zip.getInputStream(e)) {
                Bitmap bitmap = BitmapFactory.decodeStream(in);
                if (bitmap != null) ICONS.put(asset, bitmap);
                return bitmap;
            }
        } catch (Throwable t) {
            Log.e(TAG, "readBitmap " + asset, t);
            return null;
        }
    }
}
