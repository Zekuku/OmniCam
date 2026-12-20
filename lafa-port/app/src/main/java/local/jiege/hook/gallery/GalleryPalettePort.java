package local.jiege.hook.gallery;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * Gallery process: enable the ROM's own palette editor.
 *
 * <p>The retired palette chain replaced the gallery's camera-unit SDK loader with an X10 copy and
 * staged a jar. The 12-03 ROM already carries the palette classes in the system
 * {@code /product/framework/com.oplus.camera.unit.sdk.jar} ({@code PaletteColorTable},
 * {@code PaletteSeekbarColorTable}, {@code PaletteProcessUnitSDK}), so no loader replacement or
 * staged SDK is needed. What the ROM still gates is the feature switch itself:
 * {@code feature_is_support_color_palette} requires {@code ro.product.first_api_level >= 37}, while
 * this device shipped with 36. Answer it true and let {@link GalleryPaletteScope} decide per photo
 * whether the editor opens in palette or stock filter mode.
 */
public final class GalleryPalettePort {
    private static final String TAG = "GalleryPalette";
    private static final String FEATURE = "feature_is_support_color_palette";

    private GalleryPalettePort() {}

    public static void installGallery(ClassLoader classLoader) {
        try {
            XposedBridge.hookMethod(Symbols.get().method("Config.getBoolean"), new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (FEATURE.equals(param.args[0])) param.setResult(Boolean.TRUE);
                }
            });
            GalleryPaletteScope.install(classLoader);
            Log.i(TAG, "gallery palette editor enabled (system SDK)");
        } catch (Throwable error) {
            Log.e(TAG, "gallery palette switch hook failed", error);
        }
    }
}
