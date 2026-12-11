package local.jiege.hook.palette;

import android.opengl.EGL14;
import android.opengl.EGLContext;
import dalvik.system.BaseDexClassLoader;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Gallery process (com.coloros.gallery3d): palette editing in the photo editor ("色彩风格": style
 * list, palette panel, re-edit of the camera's filter + palette from the photo's filter.info).
 *
 * Two gaps on this device:
 *   - feature_is_support_color_palette requires ro.product.first_api_level >= 37 (this device
 *     shipped with 36); every other term holds. The hook answers true for that one switch.
 *   - palette mode renders through CombineLutProcessUnitSDK and PaletteColorTable, which the
 *     system com.oplus.camera.unit.sdk.jar lacks. service.sh stages the X10 build of that jar in
 *     files/jiege_ipu; the gallery's shared-library loader for it is replaced by one over the
 *     staged jar (the JNI libraries it loads, libCombineLutJni etc., are identical on both),
 *     kept off the APS texture entry this device lacks (GL pipeline with P010 input instead).
 * Which photos the editor treats as palette photos: GalleryPaletteScope.
 */
public final class GalleryColorPalette {
    private static final String TAG = "GalleryColorPalette";
    private static final String FEATURE = "feature_is_support_color_palette";
    private static final String SDK_JAR = "com.oplus.camera.unit.sdk.jar";
    private static final String TEXTURE_MANAGER =
        "com.oplus.tbluniformeditor.plugins.colorpalette.TexutureColorPaletteManager";
    private static final String STAGED_DIR = "/data/user/0/com.coloros.gallery3d/files/jiege_ipu/";
    private static final String STAGED_SDK = STAGED_DIR + SDK_JAR;
    private static final File STAGED_READY = new File(STAGED_DIR, "ready");
    private static final String LIBRARY_PATH = "/product/lib64:/system/lib64";

    private GalleryColorPalette() {}

    /** Before anything in the gallery touches the camera unit SDK. */
    public static void installGallery(ClassLoader classLoader) {
        if (!replaceSdkLoader(classLoader)) return;
        try {
            XposedBridge.hookMethod(Symbols.get().method("Config.getBoolean"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (FEATURE.equals(param.args[0])) param.setResult(Boolean.TRUE);
                }
            });
            GalleryPaletteScope.install(classLoader);
            Log.i(TAG, "gallery palette editor enabled");
        } catch (Throwable error) {
            Log.e(TAG, "gallery palette switch hook failed", error);
        }
    }

    /**
     * The loader the framework builds for a system shared library (ApplicationLoaders): a shared
     * native namespace, which the SDK's JNI libraries in /product need for their system deps.
     */
    private static ClassLoader sharedLibraryLoader(ClassLoader parent) {
        int targetSdk = android.os.Build.VERSION.SDK_INT;
        return (ClassLoader) XposedHelpers.callStaticMethod(
            XposedHelpers.findClass("com.android.internal.os.ClassLoaderFactory", null), "createClassLoader",
            new Class<?>[] {String.class, String.class, String.class, ClassLoader.class, int.class, boolean.class, String.class},
            STAGED_SDK, LIBRARY_PATH, LIBRARY_PATH, parent, targetSdk, true, null);
    }

    /**
     * The X10 SDK sends a gallery request with GL input/output textures straight to the APS
     * texture entry, which this device's APS lacks ("no origin image"). Without that branch the
     * SDK takes its GL pipeline: the texture is converted to P010 on the GPU and handed to
     * ipuColorPaletteProcess, whose gallery input on this device is P010. That pipeline shares
     * the caller's GL context, which this gallery does not pass for texture requests; the
     * context current on the calling thread is given to the SDK.
     */
    private static void p010PathOnly(ClassLoader sdkLoader) {
        String sdk = "com.oplus.ocs.camera.ipusdk.processunit.palette.PaletteProcessUnitSDK";
        XposedHelpers.findAndHookMethod(sdk, sdkLoader, "isTextureRequest", XC_MethodReplacement.returnConstant(Boolean.FALSE));
        XposedHelpers.findAndHookMethod(sdk, sdkLoader, "processImage", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                EGLContext context = EGL14.eglGetCurrentContext();
                if (context == null || context == EGL14.EGL_NO_CONTEXT) return;
                if (XposedHelpers.getObjectField(param.thisObject, "mShareGlContext") != null) return;
                XposedHelpers.callMethod(param.thisObject, "setShareGlContext", EGL14.eglGetCurrentDisplay(), context);
            }
        });
    }

    /**
     * The gallery's precompiled bridge reads request and result keys at the offsets of the
     * system SDK's fields. After replacing that SDK, resolve the fields by their DEX references.
     */
    private static void deoptimizePaletteBridge(ClassLoader galleryLoader) throws ReflectiveOperationException {
        Class<?> manager = XposedHelpers.findClassIfExists(TEXTURE_MANAGER, galleryLoader);
        if (manager == null) return;
        Class<?> bridge = manager.getDeclaredField("paletteProcessUnit").getType();
        Method deoptimize = XposedBridge.class.getMethod("deoptimizeMethod", Member.class);
        for (Method method : bridge.getDeclaredMethods()) {
            if (!Modifier.isAbstract(method.getModifiers()) && !Modifier.isNative(method.getModifiers())) {
                deoptimize.invoke(null, method);
            }
        }
    }

    /** Palette mode without the newer SDK fails every filter render, so the switch follows this. */
    private static boolean replaceSdkLoader(ClassLoader classLoader) {
        if (!STAGED_READY.isFile() || !STAGED_READY.canRead() || !new File(STAGED_SDK).canRead()) {
            Log.i(TAG, "staged camera unit SDK not ready: " + STAGED_SDK);
            return false;
        }
        try {
            ClassLoader[] loaders = (ClassLoader[]) XposedHelpers.getObjectField(classLoader, "sharedLibraryLoaders");
            if (loaders == null) {
                Log.i(TAG, "no shared library loaders on " + classLoader);
                return false;
            }
            for (int i = 0; i < loaders.length; i++) {
                ClassLoader loader = loaders[i];
                if (loader instanceof BaseDexClassLoader && loader.toString().contains(SDK_JAR)) {
                    ClassLoader replacement = sharedLibraryLoader(loader.getParent());
                    p010PathOnly(replacement);
                    GalleryFilters.install(replacement);
                    loaders[i] = replacement;
                    Log.guard(TAG, "gallery palette bridge deoptimization", () -> deoptimizePaletteBridge(classLoader));
                    return true;
                }
            }
            Log.i(TAG, "camera unit SDK loader not found among " + loaders.length + " shared loaders");
        } catch (Throwable error) {
            Log.e(TAG, "camera unit SDK loader replacement failed", error);
        }
        return false;
    }
}
