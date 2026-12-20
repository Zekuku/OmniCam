package local.jiege.hook.common;

import de.robv.android.xposed.XposedBridge;

/** LSPosed log lines, prefixed with the feature tag; also kept for the exported log (Diagnostics). */
public final class Log {
    private Log() {}

    public static void i(String tag, String message) {
        String line = tag + ": " + message;
        XposedBridge.log(line);
        Diagnostics.record("I", line);
    }

    public static void e(String tag, String message, Throwable error) {
        String line = tag + ": " + message + " " + error;
        XposedBridge.log(line);
        Diagnostics.record("E", line + "\n" + android.util.Log.getStackTraceString(error));
    }

    /**
     * Runs one hook installer. A failure, typically a symbol that did not resolve on this app
     * build, turns off only that part; it is logged once with the reason.
     */
    public static void guard(String tag, String part, Installer installer) {
        try {
            installer.install();
        } catch (Throwable error) {
            e(tag, part + " unavailable", error);
        }
    }

    /**
     * One hook this camera build is allowed not to have: a 7.006.120-era class that no longer
     * exists on lafa (jjb.x0, gg.p, tq.b1, ql.h). It only turns off a probe/trace, so it is recorded
     * at info level instead of error level: the exported log still names the missing class, but the
     * health card no longer reports "N 条错误" on every camera start (Zeku, 2026-12-19).
     */
    public static void optional(String tag, String part, Throwable error) {
        String line = tag + ": " + part + " unavailable (optional) " + error;
        XposedBridge.log(line);
        Diagnostics.record("I", line);
    }

    /** Like [guard], but for an optional part: a failure is not counted as an error. */
    public static void optionalGuard(String tag, String part, Installer installer) {
        try {
            installer.install();
        } catch (Throwable error) {
            optional(tag, part, error);
        }
    }

    public interface Installer {
        void install() throws Throwable;
    }
}
