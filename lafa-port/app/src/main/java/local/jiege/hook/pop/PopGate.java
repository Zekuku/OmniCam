package local.jiege.hook.pop;

import java.io.File;

import local.jiege.hook.common.Log;
import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * The single POP gate (docs/pop-mode-port-plan.md M1 / S8, M1.3).
 *
 * <p>Before this class {@code ModuleEntry.popHooks()} and {@code NaturalMode.installCamera()} read
 * the module's POP switch separately and both failed open: an unreadable settings mirror still
 * installed the POP hooks, so a camera whose POP config layers were dropped could recreate the
 * retroCamera row and open a mode with a frozen viewfinder. The two reads could also drift apart.
 *
 * <p>Now both call sites ask this gate. The switch is read once per process and, when it is on,
 * {@link PopReadiness} answers whether POP can actually run (receipt, symbols, layers, final
 * unit/feature content, manifest and every required asset). The merged answer is cached so the
 * camera's hot path does not re-hash the manifest's required assets; a read or readiness failure counts as <b>not
 * ready</b> (no POP hook installed). The camera restarts after the switch changes, so one value per
 * process is enough, and the A/B marker {@code files/jiege/no_pop} is still honoured on every call
 * without caching.
 */
public final class PopGate {
    private static final String TAG = "PopGate";
    private static final File MARKER =
        new File("/data/user/0/com.oplus.camera/files/jiege/no_pop");
    private static final Object LOCK = new Object();
    /** null = not read yet in this process. */
    private static Boolean enabled;
    private static String reason = "unread";

    private PopGate() {}

    /** True only when the switch could be read and is on, POP is ready, and the A/B marker is absent. */
    public static boolean enabled() {
        if (MARKER.exists()) return false;
        synchronized (LOCK) {
            if (enabled != null) return enabled;
            try {
                boolean value = Settings.get(ModuleSettings.POP_MODE);
                if (!value) {
                    enabled = Boolean.FALSE;
                    reason = "off";
                } else {
                    PopReadinessCore.Result readiness = PopReadiness.check();
                    enabled = readiness.ready;
                    reason = readiness.ready ? "on" : "not ready: " + readiness.reason;
                    if (!readiness.ready) {
                        Log.i(TAG, "POP not ready (" + readiness.reason + ") " + readiness.diagnostics);
                    }
                }
            } catch (Throwable error) {
                // Unreadable mirror = not ready = do not install. Cache the answer so hot paths do
                // not log a stack trace on every call.
                enabled = Boolean.FALSE;
                reason = "settings unreadable: " + error.getClass().getSimpleName();
                Log.e(TAG, "POP switch unreadable; POP hooks not installed", error);
            }
            return enabled;
        }
    }

    /** "unread" / "on" / "off" / "not ready: ..." / "settings unreadable: ..." / "marker no_pop" for one log line. */
    public static String reason() {
        if (MARKER.exists()) return "marker no_pop";
        synchronized (LOCK) {
            return reason;
        }
    }
}
