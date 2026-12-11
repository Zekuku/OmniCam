package local.jiege.hook.modestate;

import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * Publishes the mode the camera is switching to, for the root module's mode-dependent mounts.
 *
 * The 6 64³ master tables (lmt/LMTLut0..5) are read both by the professional (master) preview and
 * by GR. They are only right for one of the two: GR wants the stock tables, the master preview
 * needs the luma-compensated ones (otherwise it shows the white veil). So the module swaps the six
 * slots whenever the camera changes mode, and needs to know the current mode from outside the
 * camera process. This file is that signal: the camera writes it before every mode switch.
 *
 * The camera reads the tables while the switch runs, so the signal alone is not enough: whoever
 * swaps the slots must have finished before the switch returns. {@link #awaitApplied} closes that
 * race by holding the switch at its start until the module reports the wanted state back.
 *
 * Paths: /data/user/0/com.oplus.camera/files/jiege/live_mode     (read by module service.sh)
 *        /data/user/0/com.oplus.camera/files/jiege/master_applied (written by module service.sh)
 */
public final class LiveMode {
    private static final File DIR = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File FILE = new File(DIR, "live_mode");
    private static final File TMP = new File(DIR, "live_mode.tmp");
    private static final File APPLIED = new File(DIR, "master_applied");
    private static final File MARKER = new File(DIR, "master_mode");
    private static final String MODE_KEY = "pref_camera_mode_key";
    private static final String PROFESSIONAL = "professional";
    private static final String XPAN = "xpan";

    private static volatile String last;
    private static volatile long lastWriteAt;

    private LiveMode() {}

    /** Records the mode being entered. Written atomically so the reader never sees half a name. */
    public static void write(String mode) {
        if (mode == null || mode.isEmpty() || mode.equals(last)) return;
        try {
            //noinspection ResultOfMethodCallIgnored
            DIR.mkdirs();
            FileOutputStream out = new FileOutputStream(TMP);
            try {
                out.write(mode.getBytes("UTF-8"));
            } finally {
                out.close();
            }
            if (!TMP.renameTo(FILE)) {
                //noinspection ResultOfMethodCallIgnored
                FILE.delete();
                //noinspection ResultOfMethodCallIgnored
                TMP.renameTo(FILE);
            }
            last = mode;
            lastWriteAt = System.currentTimeMillis();
        } catch (Throwable ignored) {
            // A missing signal only costs freshness: the module falls back to "not professional".
        }
        // 第268轮：XPAN 的 HDR 指令补丁只在 XPAN 会话里生效（否则普通照片也会走 XPAN 那条
        // HDR 分支，跳过 HDR→SDR 转换，落线性暗帧）。这里跟着模式切换打/还原。
        local.jiege.hook.xpan.XpanHdrGate.onMode(mode);
    }

    /**
     * Holds the mode switch until the module has swapped the 6 master slots for {@code mode}.
     *
     * This has to run inside the switch, before it proceeds: the camera loads the tables during the
     * switch, so a mount that lands even a few hundred milliseconds later is never picked up and
     * the preview keeps the wrong tables until the next switch (that was the "时好时坏" report).
     * The wait is bounded; when the module is absent or slow the switch just goes ahead late.
     */
    public static void awaitApplied(String mode, long timeoutMs) {
        if (mode == null || mode.isEmpty()) return;
        if (!MARKER.exists()) return;
        String want = (PROFESSIONAL.equals(mode) || XPAN.equals(mode)) ? "on" : "off";
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (want.equals(read(APPLIED))) return;
            try {
                Thread.sleep(10);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static String read(File file) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] buffer = new byte[32];
            int count = in.read(buffer);
            return count <= 0 ? "" : new String(buffer, 0, count, "UTF-8").trim();
        } catch (Throwable missing) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    // read-only probe
                }
            }
        }
    }

    /**
     * Launch restores the last mode through DataManager, not through ModeSwitch.switch, so the
     * switch hook alone leaves the signal missing until the user touches the mode bar. Poll the
     * mode the camera keeps in DataManager (the value HighPixelLiveColor reads) and publish it.
     *
     * DataManager updates a little after the switch hook fires, so the poll would otherwise write
     * the *old* mode back right after a switch and make the module swap the tables twice. Stay
     * quiet for a moment after any hook write and let the hook's value stand.
     */
    public static void startWatcher(final ClassLoader loader) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(2500);
                } catch (InterruptedException stopped) {
                    return;
                }
                Object key = null;
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        if (System.currentTimeMillis() - lastWriteAt > 2500) {
                            if (key == null) {
                                key = XposedHelpers.callStaticMethod(
                                        XposedHelpers.findClass("cb.a", loader), "b", MODE_KEY);
                            }
                            Object manager = XposedHelpers.callStaticMethod(
                                    XposedHelpers.findClass(
                                            "com.oplus.camera.data.DataManager", loader),
                                    "getInstance");
                            Object mode = XposedHelpers.callMethod(manager, "b", key, "common");
                            if (mode instanceof String) write((String) mode);
                        }
                    } catch (Throwable ignored) {
                        // DataManager is not up yet (or the key factory is missing): retry later.
                    }
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException stopped) {
                        return;
                    }
                }
            }
        }, "jiege-live-mode");
        thread.setDaemon(true);
        thread.start();
    }
}