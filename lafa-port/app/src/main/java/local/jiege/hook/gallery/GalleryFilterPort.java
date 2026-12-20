package local.jiege.hook.gallery;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.util.List;
import local.jiege.hook.common.Log;
import local.jiege.hook.filters.FilterCatalog;
import local.jiege.hook.filters.FilterEntry;

/**
 * Gallery process: the module's filters in the photo editor's filter / colour style lists.
 *
 * <p>This is the gallery-filter half that used to ride on the palette SDK replacement. The module
 * no longer ships or stages a camera unit SDK (the ROM's native palette panel and its own SDK are
 * used), so the hook goes straight onto the loader the gallery builds for the system
 * {@code com.oplus.camera.unit.sdk.jar}. Replacing that loader is not needed and is deliberately
 * not done: only {@code FilterGroupManager.init} is hooked after the SDK fills its groups.
 *
 * <p>The gallery lists the SDK's filter groups; after they are built the normal catalog entries are
 * appended to the common group. Master mode is left stock. Imported LUTs are left out, as is any
 * entry whose LUT is not in the shared LUT folders. Appending keeps the stock indices, which
 * watermarks refer to.
 */
public final class GalleryFilterPort {
    private static final String TAG = "GalleryFilters";
    private static final String MANAGER = "com.oplus.ocs.camera.ipusdk.processunit.filter.list.FilterGroupManager";
    private static final String SDK_JAR = "com.oplus.camera.unit.sdk.jar";
    private static final String[] LUT_DIRS = {"/odm/etc/camera/meishe_lut/", "/odm/etc/camera/filters_lut/"};

    private GalleryFilterPort() {}

    /** Gallery process entry: find the system camera-unit SDK loader and append the module filters. */
    public static void installGallery(ClassLoader galleryLoader) {
        ClassLoader sdk = findSdkLoader(galleryLoader);
        if (sdk == null) {
            Log.i(TAG, "camera unit SDK loader not found; gallery filters left stock");
            return;
        }
        install(sdk);
    }

    private static ClassLoader findSdkLoader(ClassLoader galleryLoader) {
        try {
            Object value = XposedHelpers.getObjectField(galleryLoader, "sharedLibraryLoaders");
            if (!(value instanceof ClassLoader[])) return null;
            for (ClassLoader loader : (ClassLoader[]) value) {
                if (loader != null && loader.toString().contains(SDK_JAR)) return loader;
            }
        } catch (Throwable error) {
            Log.e(TAG, "camera unit SDK loader lookup failed", error);
        }
        return null;
    }

    private static void install(ClassLoader sdkLoader) {
        try {
            final Class<?> manager = XposedHelpers.findClass(MANAGER, sdkLoader);
            XposedHelpers.findAndHookMethod(manager, "init", android.content.Context.class, boolean.class, boolean.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    int normal = append(XposedHelpers.getStaticObjectField(manager, "sFilterGroup"));
                    Log.i(TAG, "gallery filters added: normal " + normal);
                }
            });
        } catch (Throwable error) {
            Log.e(TAG, "gallery filter hook failed", error);
        }
    }

    @SuppressWarnings("unchecked")
    private static int append(Object group) {
        int added = 0;
        try {
            List<String> types = (List<String>) XposedHelpers.getObjectField(group, "mBackTypeList");
            for (FilterEntry entry : FilterCatalog.get().entries()) {
                if (!entry.enabled) continue;
                if (types.contains(entry.id) || !lutExists(entry.id)) continue;
                String name = entry.title != null ? entry.title : "R.string." + entry.nameResource;
                XposedHelpers.callMethod(group, "addBack", entry.id, name);
                added++;
            }
        } catch (Throwable error) {
            Log.e(TAG, "gallery filters failed", error);
        }
        return added;
    }

    private static boolean lutExists(String type) {
        for (String dir : LUT_DIRS) {
            if (new File(dir + type).isFile()) return true;
        }
        return false;
    }
}
