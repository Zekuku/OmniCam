package local.jiege.hook.xpan;

import java.io.File;

import local.jiege.hook.common.Log;

/**
 * Round 268: keeps the XPAN HDR-transform instruction patches scoped to the XPAN mode.
 *
 * <p>When libAlgoInterface.so is patched, the change lives in the process's code pages, so every
 * capture in that process runs the XPAN branch of the HDR nodes. A normal photo then skips the
 * HDR->SDR conversion and writes a linear frame — the 0.9x "dark photo" signature
 * ({@code hdrStat 1 / lightUp 0 / cvtm -1}). The patch used to be applied when the library loaded,
 * i.e. on every camera start, which polluted normal shooting for the whole session.
 *
 * <p>This class drives the native side from the mode the camera is switching to
 * ({@link local.jiege.hook.modestate.LiveMode#write}): entering XPAN applies the 9 instruction
 * patches, leaving restores the stock bytes. It also owns the {@code files/jiege/xpan_raw_case}
 * marker, which gates the newer per-call XPAN helpers (they additionally check capMode == 34).
 *
 * <p>Outside XPAN the library is byte-identical to stock, so no restart is needed to recover.
 */
public final class XpanHdrGate {
    private static final String TAG = "XpanHdr";
    private static final String XPAN = "xpan";
    private static final File DIR = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File MARKER = new File(DIR, "xpan_raw_case");

    /** Last mode this gate acted on; null until the first mode is published. */
    private static Boolean lastXpan;

    private XpanHdrGate() {}

    private static native void nativeSetXpan(boolean on);

    /**
     * Called for every mode the camera switches to (and by the launch watcher). Applies the XPAN
     * patches only in XPAN and restores stock bytes for every other mode.
     */
    public static synchronized void onMode(String mode) {
        if (mode == null || mode.isEmpty()) return;
        boolean xpan = XPAN.equals(mode);
        if (lastXpan != null && lastXpan == xpan) return;
        lastXpan = xpan;
        syncMarker(xpan);
        try {
            nativeSetXpan(xpan);
        } catch (Throwable error) {
            Log.e(TAG, "nativeSetXpan(" + xpan + ")", error);
            return;
        }
        Log.i(TAG, "mode " + mode + " -> xpan hdr patches " + (xpan ? "on" : "off"));
    }

    /**
     * Called once when the camera process starts: the previous session's XPAN state must not leak
     * into the new one. The launch watcher publishes the restored mode a moment later.
     */
    public static synchronized void reset() {
        lastXpan = false;
        syncMarker(false);
        try {
            nativeSetXpan(false);
        } catch (Throwable error) {
            Log.e(TAG, "reset", error);
            return;
        }
        Log.i(TAG, "reset: xpan hdr patches off, marker cleared");
    }

    private static void syncMarker(boolean xpan) {
        try {
            if (xpan) {
                if (!DIR.exists()) DIR.mkdirs();
                if (!MARKER.exists() && !MARKER.createNewFile()) {
                    Log.i(TAG, "could not create " + MARKER);
                }
            } else if (MARKER.exists() && !MARKER.delete()) {
                Log.i(TAG, "could not delete " + MARKER);
            }
        } catch (Throwable error) {
            Log.e(TAG, "syncMarker " + xpan, error);
        }
    }
}
