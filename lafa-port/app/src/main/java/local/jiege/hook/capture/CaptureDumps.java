package local.jiege.hook.capture;

import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/** Capture switches are read when the camera process starts. */
public final class CaptureDumps {
    private CaptureDumps() {}

    private static native void nativeConfigure(boolean raw, boolean ccm, boolean hdrt);

    public static void installCamera() {
        // The log page's master switch gates all three dumps: turning collection off must stop the
        // dumps too, even if a dump switch was left on. A settings read failure fails open.
        // All four reads are inside the try: one unreadable settings mirror used to throw out of
        // installCamera and take every hook installed after it down with it.
        boolean master = true;
        boolean raw = false, ccm = false, hdrt = false;
        try {
            master = Settings.get(ModuleSettings.LOG_CAPTURE);
            raw = Settings.get(ModuleSettings.DUMP_RAW);
            ccm = Settings.get(ModuleSettings.DUMP_CCM);
            hdrt = Settings.get(ModuleSettings.DUMP_HDRT);
        } catch (Throwable error) {
            android.util.Log.e("CaptureDumps", "dump switches", error);
        }
        nativeConfigure(master && raw, master && ccm, master && hdrt);
    }
}
