package local.jiege.hook.palette;

import android.util.Log;
import dalvik.system.DexClassLoader;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;

/**
 * Brings the IPU SDK palette tables the stock camera references but lafa's camera APK does not
 * bundle (PaletteSeekbarColorTable / PaletteColorTable and their rows). The dex is appended to the
 * app class loader first; if the hidden addDexPath is unavailable, a DexClassLoader plus a
 * loadClass hook answers the four names.
 */
public final class PaletteSdkPort {
    private static final String TAG = "PaletteSdk";
    private static final String DEX = "files/jiege/ipu/x10_palette_sdk.dex";
    private static final String[] MISSING = {
        "com.oplus.ocs.camera.ipusdk.processunit.filter.palette.PaletteSeekbarColorTable",
        "com.oplus.ocs.camera.ipusdk.processunit.filter.palette.PaletteSeekbarColorRow",
        "com.oplus.ocs.camera.ipusdk.processunit.filter.palette.PaletteColorTable",
        "com.oplus.ocs.camera.ipusdk.processunit.filter.palette.PaletteColorRow",
    };
    private static final ThreadLocal<Boolean> LOADING = new ThreadLocal<>();
    private static DexClassLoader sdk;
    private static ClassLoader app;

    private PaletteSdkPort() {}

    public static void installCamera(ClassLoader classLoader, String dataDir) {
        final File dex = new File(dataDir, DEX);
        Log.e(TAG, "install dataDir=" + dataDir + " dex=" + dex + " exists=" + dex.isFile()
                + " len=" + dex.length() + " loader=" + classLoader);
        if (!dex.isFile()) return;
        app = classLoader;
        if (appendToPath(classLoader, dex)) {
            Log.e(TAG, "addDexPath ok, no hook needed");
            return;
        }
        try {
            final File cache = new File(dataDir, "code_cache");
            sdk = new DexClassLoader(dex.getAbsolutePath(), cache.getAbsolutePath(), null, classLoader);
            Log.e(TAG, "dexloader ok sdk=" + sdk);
            XposedBridge.hookAllMethods(ClassLoader.class, "loadClass", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (LOADING.get() != null) return;
                    if (param.thisObject != app) return;
                    if (param.args.length == 0 || !(param.args[0] instanceof String)) return;
                    String name = (String) param.args[0];
                    if (!isMissing(name)) return;
                    Log.e(TAG, "hit " + name + " self=" + param.thisObject);
                    LOADING.set(Boolean.TRUE);
                    try {
                        Class<?> c = sdk.loadClass(name);
                        param.setResult(c);
                        Log.e(TAG, "loaded " + name + " -> " + c);
                    } catch (Throwable t) {
                        Log.e(TAG, "load " + name + " failed", t);
                    } finally {
                        LOADING.remove();
                    }
                }
            });
            Log.e(TAG, "loadClass hook installed");
        } catch (Throwable t) {
            Log.e(TAG, "install failed", t);
        }
    }

    /** BaseDexClassLoader.addDexPath(String[, boolean]): appends the SDK dex to the app loader. */
    private static boolean appendToPath(ClassLoader classLoader, File dex) {
        try {
            XposedHelpers.callMethod(classLoader, "addDexPath", dex.getAbsolutePath());
            return true;
        } catch (Throwable oneArg) {
            Log.e(TAG, "addDexPath(String) failed: " + oneArg);
        }
        try {
            XposedHelpers.callMethod(classLoader, "addDexPath", dex.getAbsolutePath(), Boolean.FALSE);
            return true;
        } catch (Throwable twoArg) {
            Log.e(TAG, "addDexPath(String, boolean) failed: " + twoArg);
        }
        return false;
    }

    private static boolean isMissing(String name) {
        for (String missing : MISSING) {
            if (missing.equals(name)) return true;
        }
        return false;
    }
}
