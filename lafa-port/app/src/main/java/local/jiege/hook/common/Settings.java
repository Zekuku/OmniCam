package local.jiege.hook.common;

import android.os.SystemClock;

import de.robv.android.xposed.XSharedPreferences;
import local.jiege.settings.ModuleSettings;

/**
 * Reads the module settings inside hooked apps. Changes apply within a second.
 *
 * <p><b>Why the mirror file is not re-read on every call (round 61 lag fix):</b> several hooks run
 * on hot paths (every preview frame / every request build), and each of them called this class. It
 * is {@code synchronized}, so a {@code hasFileChanged()} + {@code reload()} inside the call kept the
 * class monitor busy and re-parsed the XML over and over; a thread dump taken while the camera UI
 * was frozen showed the main thread and the camera unit callback thread both blocked entering
 * {@code Settings.get} (frame {@code Settings.get+80}) while the UI rendered 2 frames in 10 s.
 * The file is now checked at most once a second, which is far below the time a user needs to flip a
 * switch in the settings app, and the hot path is a plain map lookup.
 */
public final class Settings {
    private static final String MODULE_PACKAGE = "local.zk.camera";
    /** How often the mirrored preferences file may be re-read. */
    private static final long CHECK_MS = 1000;

    private static XSharedPreferences preferences;
    private static long checkedAt;
    private static int reloads;

    private Settings() {}

    public static synchronized boolean get(String key) {
        return preferences().getBoolean(key, ModuleSettings.defaultValue(key));
    }

    public static synchronized int getInt(String key) {
        return preferences().getInt(key, ModuleSettings.defaultInt(key));
    }

    public static synchronized String getString(String key) {
        return preferences().getString(key, ModuleSettings.defaultString(key));
    }

    private static XSharedPreferences preferences() {
        if (preferences == null) {
            preferences = new XSharedPreferences(MODULE_PACKAGE, ModuleSettings.FILE);
            checkedAt = SystemClock.elapsedRealtime();
            return preferences;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - checkedAt < CHECK_MS) return preferences;
        checkedAt = now;
        try {
            if (preferences.hasFileChanged()) {
                preferences.reload();
                reloads++;
                if (reloads <= 3 || reloads % 500 == 0) {
                    Log.i("Settings", "mirror reloaded x" + reloads);
                }
            }
        } catch (Throwable error) {
            Log.e("Settings", "reload", error);
        }
        return preferences;
    }
}
