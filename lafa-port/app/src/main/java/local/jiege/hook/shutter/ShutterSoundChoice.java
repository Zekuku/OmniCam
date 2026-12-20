package local.jiege.hook.shutter;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.SoundPool;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;
import local.jiege.settings.ShutterAudio;

/** OPUS-style replacement for common capture sounds, including lafa's substitute shutter. */
final class ShutterSoundChoice {
    private ShutterSoundChoice() {}

    /** Returns zero to let the caller load the original resource. */
    static int load(SoundPool pool, Context context, int resource, int priority) {
        if (context == null || !"com.oplus.camera".equals(context.getPackageName())) return 0;
        int style = Settings.getInt(ModuleSettings.SHUTTER_SOUND);
        if (style == ModuleSettings.SHUTTER_SOUND_MODERN || !isCommonShutter(context, resource)) return 0;
        try (AssetFileDescriptor sound = ShutterAudio.open(context, style)) {
            // The descriptor overload avoids re-entering the resource and path load hooks.
            return sound == null ? 0 : pool.load(sound, priority);
        } catch (Exception error) {
            Log.e("ShutterSound", "shutter sound style " + style + " unavailable", error);
            return 0;
        }
    }

    private static boolean isCommonShutter(Context context, int resource) {
        try {
            switch (context.getResources().getResourceName(resource)) {
                case "com.oplus.camera:raw/camera_shutter":
                case "com.oplus.camera:raw/camera_shutter_v1":
                case "com.oplus.camera:raw/camera_moon_shutter":
                case "com.oplus.camera:raw/camera_moon_shutter_low_loudness":
                    return true;
                default:
                    return false;
            }
        } catch (android.content.res.Resources.NotFoundException ignored) {
            return false;
        }
    }

}
