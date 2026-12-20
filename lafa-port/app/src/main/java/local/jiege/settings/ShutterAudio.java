package local.jiege.settings;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import java.io.IOException;

/** Audio sources shared by the module's preview and the camera's shutter player. */
public final class ShutterAudio {
    private static final String CAMERA_PACKAGE = "com.oplus.camera";
    private static final String MODULE_PACKAGE = "local.zk.camera";

    private ShutterAudio() {}

    public static int modernResource(Context camera) {
        int resource = rawResource(camera, "camera_shutter_v1");
        return resource != 0 ? resource : rawResource(camera, "camera_shutter");
    }

    public static AssetFileDescriptor open(Context context, int style)
            throws IOException, PackageManager.NameNotFoundException {
        switch (style) {
            case ModuleSettings.SHUTTER_SOUND_RETRO:
                return packageContext(context, MODULE_PACKAGE).getAssets()
                    .openFd("shutter_sounds/hasselblad_click.mp3");
            case ModuleSettings.SHUTTER_SOUND_GR:
                return packageContext(context, MODULE_PACKAGE).getAssets()
                    .openFd("gr_sounds/camera_gr_shutter.ogg");
            case ModuleSettings.SHUTTER_SOUND_MODERN:
            case ModuleSettings.SHUTTER_SOUND_XPAN:
                Context camera = packageContext(context, CAMERA_PACKAGE);
                int resource = style == ModuleSettings.SHUTTER_SOUND_MODERN
                    ? modernResource(camera) : rawResource(camera, "camera_xpan_shutter_sound");
                return resource == 0 ? null : camera.getResources().openRawResourceFd(resource);
            default:
                return null;
        }
    }

    private static Context packageContext(Context context, String packageName)
            throws PackageManager.NameNotFoundException {
        return packageName.equals(context.getPackageName()) ? context : context.createPackageContext(packageName, 0);
    }

    private static int rawResource(Context camera, String name) {
        return camera.getResources().getIdentifier(name, "raw", CAMERA_PACKAGE);
    }
}
