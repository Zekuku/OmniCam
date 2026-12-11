package local.jiege.hook.livephoto;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import local.jiege.hook.common.Log;
import local.jiege.hook.common.Symbols;

/**
 * 哈苏超清实况片段的颜色：相机把 BT.709 色域的像素写成 BT.2020 标签（或写成非标准的
 * BT.709+HLG），两种都不对。这里在相机**写完实况文件之后**把片段重新编码成真正的
 * BT.2020/HLG（标签也是标准的 bt2020nc/bt2020/arib-std-b67），再拼回 JPEG 尾部。
 *
 * <p>第五十四轮的测量与裁决（Zeku 在相册里对着封面挑）：源像素 = BT.709 矩阵 + BT.709 色域 +
 * HLG 曲线；精确换算成 BT.2020（不加饱和度）就是他要的那一版。证据与工具在
 * {@code artifacts/live-quality/color54/}。
 *
 * <p>链路（全部在手机内完成，已验证与电脑版逐块一致）：
 * MediaCodec 解 10-bit P010 → HLG 反 OETF → 709→2020 矩阵 → HLG OETF → MediaCodec 编 10-bit
 * P010/Main10 → MediaMuxer（音频 copy）→ 拼回 JPEG 并同步 XMP 两处长度。
 *
 * <p>触发：{@code StillWriter.e0} 返回后文件只有封面，片段是之后才追加的；所以这里起一个后台
 * 定时检查文件，等「XMP 里的 MotionPhoto 长度 + ftyp 位置」和文件大小对得上，再交给转码线程。
 * 处理期间原文件不动，写临时文件再改名；失败就原样保留（等于退回 A 方案）。
 *
 * <p>开关：默认开启；建 {@code files/jiege/livecolor_encode_off} 可整体关掉（等于回到 A 方案）。
 * {@code livecolor_encode_keep} 会把原文件留一份到 {@code files/jiege/livecolor_backup/}。
 */
public final class LiveColorEncode {
    private static final String TAG = "LiveColorEncode";
    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    private static final File OFF = new File(ROOT, "livecolor_encode_off");
    private static final File KEEP = new File(ROOT, "livecolor_encode_keep");
    private static final File BACKUP = new File(ROOT, "livecolor_backup");

    private static final int P010 = 0x36;
    /** Only the 50MP live case (the main clip). */
    private static final int MAIN_W = 4096, MAIN_H = 3072;
    private static final int MAIN_BITRATE = 45_000_000;
    private static final int SUB_BITRATE = 20_000_000;

    private static final double KR709 = 0.2126, KB709 = 0.0722;
    private static final double KR2020 = 0.2627, KB2020 = 0.0593;

    /** linear BT.709 -> linear BT.2020, 16.16. */
    private static final int[][] M = {
        {41118, 21580, 2839},
        {4528, 60263, 745},
        {1074, 5768, 58694},
    };

    private static final int[] INV = new int[1024];
    private static final int[] FWD = new int[65536];
    private static final int[] Y16 = new int[1024];
    private static final int[] C16 = new int[1024];
    private static volatile boolean luts;

    private static final long WAIT_FOR_CLIP_MS = 90_000;
    private static final long TRANSCODE_STALL_MS = 20_000;
    private static final long FIRST_CHECK_INTERVAL_MS = 250;
    private static final long MAX_CHECK_INTERVAL_MS = 2_000;
    private static final ScheduledExecutorService CLIP_CHECKER = Executors.newSingleThreadScheduledExecutor();
    private static final Set<String> QUEUED = Collections.synchronizedSet(new HashSet<String>());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    private LiveColorEncode() {}

    public static void installCamera(ClassLoader classLoader) {
        Log.guard(TAG, "still writer", () -> XposedBridge.hookMethod(
            Symbols.get().method("StillWriter.e0"), new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        // 每次实况只打一行跳过原因，否则真机上根本分不清「不需要转」和「没触发」。
                        if (OFF.exists() || LivePhotoColor.sdr709()
                            || "retroCamera".equals(LivePhotoColor.lastMode())) {
                            Log.i(TAG, "skip: off=" + OFF.exists() + " sdr709=" + LivePhotoColor.sdr709()
                                + " mode=" + LivePhotoColor.lastMode());
                            return;
                        }
                        if (!Boolean.TRUE.equals(param.getResult())) {
                            Log.i(TAG, "skip: still writer returned " + param.getResult());
                            return;
                        }
                        if (!(param.args[0] instanceof File)) {
                            Log.i(TAG, "skip: argument " + (param.args.length > 0 && param.args[0] != null
                                ? param.args[0].getClass().getName() : "null"));
                            return;
                        }
                        File file = (File) param.args[0];
                        if (file == null || !file.isFile() || file.length() < 1_000_000) {
                            Log.i(TAG, "skip: " + (file == null ? "null" : file.getName() + " " + (file.isFile() ? file.length() + " B" : "not a file")));
                            return;
                        }
                        String name = file.getName().toLowerCase(Locale.ROOT);
                        if (!name.endsWith(".jpg") && !name.endsWith(".jpeg") && !name.startsWith(".img")) {
                            Log.i(TAG, "skip: name " + file.getName());
                            return;
                        }
                        String path = file.getAbsolutePath();
                        if (!QUEUED.add(path)) return;
                        long deadline = SystemClock.elapsedRealtime() + WAIT_FOR_CLIP_MS;
                        try {
                            CLIP_CHECKER.execute(() -> checkForClip(file, path, deadline, FIRST_CHECK_INTERVAL_MS));
                        } catch (RuntimeException error) {
                            QUEUED.remove(path);
                            throw error;
                        }
                    } catch (Throwable error) {
                        Log.e(TAG, "hook", error);
                    }
                }
            }));
        Log.i(TAG, "installed" + (OFF.exists() ? " (off by marker)" : ""));
    }

    /** A missing clip schedules another check instead of taking up the transcode worker. */
    private static void checkForClip(File original, String path, long deadline, long retryDelay) {
        boolean scheduled = false;
        try {
            if (OFF.exists()) return;
            File live = completedPhoto(original);
            if (live == null) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0) return;
                long nextDelay = Math.min(retryDelay * 2, MAX_CHECK_INTERVAL_MS);
                CLIP_CHECKER.schedule(() -> checkForClip(original, path, deadline, nextDelay),
                    Math.min(remaining, retryDelay), TimeUnit.MILLISECONDS);
            } else {
                WORKER.execute(() -> {
                    try {
                        if (!OFF.exists()) process(live);
                    } catch (Throwable error) {
                        Log.e(TAG, "process " + live.getName(), error);
                    } finally {
                        QUEUED.remove(path);
                    }
                });
            }
            scheduled = true;
        } catch (Throwable error) {
            Log.e(TAG, "check clip " + original.getName(), error);
        } finally {
            if (!scheduled) QUEUED.remove(path);
        }
    }

    private static void process(File live) throws Throwable {
        long t0 = System.currentTimeMillis();
        BasicFileAttributes source = Files.readAttributes(live.toPath(), BasicFileAttributes.class);
        byte[] jpeg = Files.readAllBytes(live.toPath());
        int ftyp = findFtyp(jpeg);
        long videoLen = xmpLong(jpeg, "OpCamera:VideoLength");
        long motionLen = motionLength(jpeg);
        if (ftyp < 0 || videoLen <= 0 || motionLen <= 0 || ftyp + motionLen != jpeg.length) {
            Log.i(TAG, "container check failed, skip " + live.getName());
            return;
        }
        int tailLen = (int) (jpeg.length - ftyp - videoLen);
        File dir = new File(ROOT, "livecolor_tmp");
        if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("no tmp dir");
        File srcClip = new File(dir, "src.mp4");
        File dstClip = new File(dir, "out.mp4");
        byte[] clip;
        try {
            try (FileOutputStream out = new FileOutputStream(srcClip)) {
                out.write(jpeg, ftyp, (int) videoLen);
            }
            int[] mainSize = new int[2];
            if (!transcode(srcClip, dstClip, MAIN_BITRATE, MAIN_W, MAIN_H, mainSize)) {
                Log.i(TAG, "main clip is " + mainSize[0] + "x" + mainSize[1]
                    + ", not a 50MP clip needing color conversion, skip");
                return;
            }
            clip = Files.readAllBytes(dstClip.toPath());
            if (findFtyp(clip) != 0) throw new IOException("encoded clip has no MP4 header");
        } finally {
            srcClip.delete();
            dstClip.delete();
        }
        byte[] spliced = splice(jpeg, ftyp, (int) videoLen, clip, tailLen);
        // 开 EIS（默认开）时相机在尾部 jxrs trailer 里还塞了一段更短的子片段，像素同样是 BT.709、
        // 标签同样是 BT.2020；只转主片段的话那一段仍是假 HDR，所以整段尾部也要跟着转。
        // 子片段的契约是等长替换（rebuild 用 free box 补齐），长度不变，XMP 两处长度因此不用再动。
        int tailStart = ftyp + clip.length;
        // 先探一次再决定要不要进转换：EIS 关的常态尾部没有子片段，这样能省一次解码并留下
        // “为什么没转”的一行日志（convertSubVideo 自己在没有 ftyp 时是静默返回的）。
        // 只认“ftyp 前 4 字节的 box size 也落在尾部”的那一处：convertSubVideo 是从 ftyp-4
        // 开始整段盖回数组的，起点若落进主片段就会把主片段的尾巴改坏。
        int subFtyp = -1;
        if (tailLen > 100_000) {
            int at = indexOf(spliced, "ftyp", tailStart, spliced.length);
            if (at >= tailStart + 4) subFtyp = at;
        }
        if (subFtyp < 0) {
            Log.i(TAG, "sub clip: none in the " + tailLen + " B tail, skipped");
        } else {
            try {
                convertSubVideo(spliced, tailStart, dir);
            } catch (Throwable error) {
                // 子片段只在重建成功后才整体盖回 spliced，异常时那一段还是原字节；这里清掉半截
                // 临时文件，主片段照常落盘——子片段留 709 也比整张实况不写出去好。
                Log.i(TAG, "sub clip failed, kept as is: " + error);
                new File(dir, "sub_src.mp4").delete();
                new File(dir, "sub_out.mp4").delete();
            }
        }
        patchXmp(spliced, clip.length, clip.length + tailLen);
        replaceLivePhoto(live, source, spliced);
        scan(live);
        Log.i(TAG, "re-encoded " + live.getName() + ": clip " + videoLen + " -> " + clip.length
            + " B, file " + jpeg.length + " -> " + spliced.length + " B, "
            + (System.currentTimeMillis() - t0) + " ms");
    }

    /** Commit the finished photo in one rename, keeping the source if publishing fails. */
    private static void replaceLivePhoto(File live, BasicFileAttributes source, byte[] data) throws Exception {
        File staged = File.createTempFile(".livecolor_", ".tmp", live.getParentFile());
        try {
            writeAll(staged, data);
            BasicFileAttributes current = Files.readAttributes(live.toPath(), BasicFileAttributes.class);
            if (current.size() != source.size()
                || !current.lastModifiedTime().equals(source.lastModifiedTime())
                || !Objects.equals(current.fileKey(), source.fileKey())) {
                throw new IllegalStateException("photo changed during transcode: " + live.getName());
            }
            if (KEEP.exists()) backup(live);
            Files.move(staged.toPath(), live.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            // Keep the capture time: the gallery sorts by modification time, a transcode must not
            // jump the photo to the front of the album.
            Files.setLastModifiedTime(live.toPath(), source.lastModifiedTime());
        } finally {
            Files.deleteIfExists(staged.toPath());
        }
    }

    /** Check the declared clip position once. The camera may rename the cover between reads. */
    private static File completedPhoto(File original) throws Throwable {
        File current = original.isFile() ? original : findRenamed(original);
        if (current == null) return null;
        long size = current.length();
        if (size <= 2_000_000) return null;
        try {
            byte[] head = readHead(current, 256 * 1024);
            long motion = motionLength(head);
            long video = xmpLongQuiet(head, "OpCamera:VideoLength");
            if (video > 0 && video <= motion && motion < size && hasFtypAt(current, size - motion)) {
                return current;
            }
        } catch (FileNotFoundException error) {
            if (current.exists()) throw error;
        }
        return null;
    }

    /**
     * The camera removes the leading dot from the temporary name and may add a JPEG extension.
     * A similarly named file can be a different shot, so only look for those exact names.
     */
    private static File findRenamed(File original) {
        String name = original.getName();
        if (!name.startsWith(".")) return null;
        String base = name.substring(1);
        String lower = base.toLowerCase(Locale.ROOT);
        boolean hasExtension = lower.endsWith(".jpg") || lower.endsWith(".jpeg");
        String[] names = hasExtension ? new String[] {base}
                                      : new String[] {base, base + ".jpg", base + ".jpeg"};
        List<File> dirs = new ArrayList<>();
        File parent = original.getParentFile();
        if (parent != null) {
            dirs.add(parent);
            if (".RENAME_TMP".equals(parent.getName())) dirs.add(parent.getParentFile());
        }
        try {
            File dcim = android.os.Environment
                .getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DCIM);
            dirs.add(new File(dcim, "Camera"));
            dirs.add(dcim);
            dirs.add(android.os.Environment
                .getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES));
        } catch (Throwable ignored) {
        }
        dirs.add(new File("/storage/emulated/0/DCIM/Camera"));
        dirs.add(new File("/sdcard/DCIM/Camera"));
        for (File dir : dirs) {
            if (dir == null) continue;
            for (String candidate : names) {
                File direct = new File(dir, candidate);
                if (direct.isFile() && direct.length() > 0) return direct;
            }
        }
        return null;
    }

    private static boolean hasFtypAt(File file, long at) throws Throwable {
        if (at < 0 || at + 8 > file.length()) return false;
        try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(file, "r")) {
            in.seek(at + 4);
            byte[] tag = new byte[4];
            int n = in.read(tag);
            return n == 4 && tag[0] == 'f' && tag[1] == 't' && tag[2] == 'y' && tag[3] == 'p';
        }
    }

    private static void backup(File file) {
        try {
            if (!BACKUP.exists()) BACKUP.mkdirs();
            File dst = new File(BACKUP, file.getName());
            try (FileInputStream in = new FileInputStream(file);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[1 << 20];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            Log.i(TAG, "backup " + dst);
        } catch (Throwable error) {
            Log.e(TAG, "backup", error);
        }
    }

    private static void scan(File file) {
        try {
            android.content.Context context = (android.content.Context) Class
                .forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
            if (context != null) {
                MediaScannerConnection.scanFile(context, new String[] {file.getAbsolutePath()}, null, null);
            }
        } catch (Throwable error) {
            Log.e(TAG, "scan", error);
        }
    }

    // ------------------------------------------------------------------ colour
    private static void buildLuts() {
        if (luts) return;
        synchronized (LiveColorEncode.class) {
            if (luts) return;
            for (int i = 0; i < 1024; i++) {
                Y16[i] = (int) Math.round(i * 65536.0 / 1023.0);
                C16[i] = (int) Math.round((i - 512) * 65536.0 / 1023.0);
                double e = i / 1023.0;
                double lin = e <= 0.5 ? e * e / 3.0
                    : (Math.exp((e - 0.55991073) / 0.17883277) + 0.28466892) / 12.0;
                INV[i] = (int) Math.round(Math.min(1.0, Math.max(0.0, lin)) * 65535.0);
            }
            for (int i = 0; i < 65536; i++) {
                double e = i / 65535.0;
                double s = e <= 1.0 / 12.0 ? Math.sqrt(3.0 * e)
                    : 0.17883277 * Math.log(Math.max(1e-9, 12.0 * e - 0.28466892)) + 0.55991073;
                FWD[i] = (int) Math.round(Math.min(1.0, Math.max(0.0, s)) * 1023.0);
            }
            luts = true;
        }
    }

    /** BT.709/HLG P010 -> BT.2020/HLG P010, in place on {@code dst}. */
    private static void convertP010(ByteBuffer src, ByteBuffer dst, int w, int h) {
        ShortBuffer in = src.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        ShortBuffer out = dst.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        final int yCount = w * h;
        final int[] inv = INV, fwd = FWD, y16t = Y16, c16t = C16;
        final int m00 = M[0][0], m01 = M[0][1], m02 = M[0][2];
        final int m10 = M[1][0], m11 = M[1][1], m12 = M[1][2];
        final int m20 = M[2][0], m21 = M[2][1], m22 = M[2][2];
        final int cR = (int) Math.round(2 * (1 - KR709) * 65536);
        final int cB = (int) Math.round(2 * (1 - KB709) * 65536);
        final int cgCb = (int) Math.round(2 * (1 - KB709) * KB709 / (1 - KR709 - KB709) * 65536);
        final int cgCr = (int) Math.round(2 * (1 - KR709) * KR709 / (1 - KR709 - KB709) * 65536);
        final int cbDiv = 1927, crDiv = 1510;

        int threads = Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors() - 1));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        final int band = Math.max(2, ((h + threads - 1) / threads) & ~1);
        for (int t = 0; t < threads; t++) {
            final int y0 = t * band;
            // 最后一档必须收尾到 h：band 取整后 threads * band 常常小于 h（3072/7 -> 438*7=3066），
            // 剩下的几行永远不转换，成片底部会出现鬼影/黑边。
            final int y1 = (t == threads - 1) ? h : Math.min(h, (t + 1) * band);
            if (y0 >= h) break;
            futures.add(pool.submit(new Runnable() {
                @Override public void run() {
                    for (int y = y0; y < y1; y += 2) {
                        int chromaRow = yCount + (y >> 1) * w;
                        for (int x = 0; x < w; x += 2) {
                            int uvAt = chromaRow + x;
                            int cb = c16t[Math.min(1023, (in.get(uvAt) & 0xFFFF) >> 6)];
                            int cr = c16t[Math.min(1023, (in.get(uvAt + 1) & 0xFFFF) >> 6)];
                            int sumCb = 0, sumCr = 0;
                            for (int dy = 0; dy < 2; dy++) {
                                int row = (y + dy) * w + x;
                                for (int dx = 0; dx < 2; dx++) {
                                    int at = row + dx;
                                    int Y = (in.get(at) & 0xFFFF) >> 6;
                                    if (Y > 1023) Y = 1023;
                                    int base = y16t[Y];
                                    int R = base + (int) (((long) cR * cr) >> 16);
                                    int B = base + (int) (((long) cB * cb) >> 16);
                                    int G = base - (int) (((long) cgCb * cb) >> 16)
                                                 - (int) (((long) cgCr * cr) >> 16);
                                    R = R < 0 ? 0 : (R > 65536 ? 65536 : R);
                                    G = G < 0 ? 0 : (G > 65536 ? 65536 : G);
                                    B = B < 0 ? 0 : (B > 65536 ? 65536 : B);
                                    int rl = inv[Math.min(1023, R >> 6)];
                                    int gl = inv[Math.min(1023, G >> 6)];
                                    int bl = inv[Math.min(1023, B >> 6)];
                                    int r2 = (int) (((long) m00 * rl + (long) m01 * gl + (long) m02 * bl) >> 16);
                                    int g2 = (int) (((long) m10 * rl + (long) m11 * gl + (long) m12 * bl) >> 16);
                                    int b2 = (int) (((long) m20 * rl + (long) m21 * gl + (long) m22 * bl) >> 16);
                                    r2 = r2 < 0 ? 0 : (r2 > 65535 ? 65535 : r2);
                                    g2 = g2 < 0 ? 0 : (g2 > 65535 ? 65535 : g2);
                                    b2 = b2 < 0 ? 0 : (b2 > 65535 ? 65535 : b2);
                                    int r10 = fwd[r2], g10 = fwd[g2], b10 = fwd[b2];
                                    int y10 = (2627 * r10 + 6780 * g10 + 593 * b10) / 10000;
                                    sumCb += ((b10 - y10) * 1024) / cbDiv;
                                    sumCr += ((r10 - y10) * 1024) / crDiv;
                                    out.put(at, (short) (y10 << 6));
                                }
                            }
                            int ocb = 512 + (sumCb >> 2);
                            int ocr = 512 + (sumCr >> 2);
                            out.put(uvAt, (short) (Math.max(0, Math.min(1023, ocb)) << 6));
                            out.put(uvAt + 1, (short) (Math.max(0, Math.min(1023, ocr)) << 6));
                        }
                    }
                }
            }));
        }
        try {
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (Exception error) {
                    throw new RuntimeException(error);
                }
            }
        } finally {
            // 每帧新建的池必须收掉：get() 抛异常时原来的写法会漏 7 个非 daemon 线程。
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ transcode
    /** An already converted HDR clip or an SDR capture must not be converted as 709/HLG. */
    private static boolean hasOtherColorFormat(MediaFormat format) {
        return (format.containsKey(MediaFormat.KEY_COLOR_STANDARD)
                && format.getInteger(MediaFormat.KEY_COLOR_STANDARD) == MediaFormat.COLOR_STANDARD_BT2020)
            || (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)
                && format.getInteger(MediaFormat.KEY_COLOR_TRANSFER) == MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
    }

    private static boolean transcode(File src, File dst, int bitrate, int wantW, int wantH,
                                     int[] size) throws Exception {
        buildLuts();
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null, enc = null;
        MediaMuxer mux = null;
        int pendingFrame = -1;
        try {
            ex.setDataSource(src.getAbsolutePath());
            int vTrack = -1, aTrack = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) vTrack = i;
                else if (mime != null && mime.startsWith("audio/")) aTrack = i;
            }
            if (vTrack < 0) {
                return false;
            }
            MediaFormat vf = ex.getTrackFormat(vTrack);
            int width = vf.getInteger(MediaFormat.KEY_WIDTH);
            int height = vf.getInteger(MediaFormat.KEY_HEIGHT);
            size[0] = width;
            size[1] = height;
            if ((wantW > 0 && (width != wantW || height != wantH || hasOtherColorFormat(vf)))
                || (width & 1) != 0 || (height & 1) != 0) {
                return false;
            }
            int rotation = vf.containsKey("rotation-degrees") ? vf.getInteger("rotation-degrees") : 0;
            vf.setInteger(MediaFormat.KEY_COLOR_FORMAT, P010);
            ex.selectTrack(vTrack);

            dec = MediaCodec.createDecoderByType(vf.getString(MediaFormat.KEY_MIME));
            dec.configure(vf, null, null, 0);
            dec.start();

            MediaFormat ef = MediaFormat.createVideoFormat("video/hevc", width, height);
            ef.setInteger(MediaFormat.KEY_COLOR_FORMAT, P010);
            ef.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
            ef.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            ef.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            ef.setInteger(MediaFormat.KEY_PROFILE, 2);
            ef.setInteger(MediaFormat.KEY_LEVEL, 4096);
            ef.setInteger("color-standard", 6);
            ef.setInteger("color-transfer", 7);
            ef.setInteger("color-range", 1);
            enc = MediaCodec.createEncoderByType("video/hevc");
            enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            enc.start();

            mux = new MediaMuxer(dst.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (rotation != 0) mux.setOrientationHint(rotation);
            int muxVideo = -1, muxAudio = -1;
            if (aTrack >= 0) muxAudio = mux.addTrack(ex.getTrackFormat(aTrack));

            MediaCodec.BufferInfo dinfo = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo einfo = new MediaCodec.BufferInfo();
            boolean muxStarted = false, inputDone = false, decEos = false, encEos = false, encEosSent = false;
            MediaFormat outFormat = null;
            byte[] csd = null;
            int videoSamples = 0;
            long lastProgress = SystemClock.uptimeMillis();

            while (!encEos) {
                boolean progressed = false;
                if (!inputDone) {
                    int idx = dec.dequeueInputBuffer(10000);
                    if (idx >= 0) {
                        ByteBuffer buf = dec.getInputBuffer(idx);
                        int read = ex.readSampleData(buf, 0);
                        if (read < 0) {
                            dec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            dec.queueInputBuffer(idx, 0, read, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                        progressed = true;
                    }
                }
                if (!decEos) {
                    if (pendingFrame < 0) pendingFrame = dec.dequeueOutputBuffer(dinfo, 5000);
                    if (pendingFrame >= 0) {
                        // Keep this decoded frame until the encoder accepts it. Draining encoder
                        // output below can free the input slot needed by the next pass.
                        int ei = dinfo.size > 0 ? enc.dequeueInputBuffer(20000) : -1;
                        if (dinfo.size == 0 || ei >= 0) {
                            if (dinfo.size > 0) {
                                ByteBuffer db = dec.getOutputBuffer(pendingFrame);
                                db.position(dinfo.offset);
                                db.limit(dinfo.offset + dinfo.size);
                                ByteBuffer slice = db.slice().order(ByteOrder.LITTLE_ENDIAN);
                                ByteBuffer eb = enc.getInputBuffer(ei);
                                eb.clear();
                                convertP010(slice, eb, width, height);
                                enc.queueInputBuffer(ei, 0, width * height * 3, dinfo.presentationTimeUs, 0);
                            }
                            decEos = (dinfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                            int delivered = pendingFrame;
                            pendingFrame = -1;
                            dec.releaseOutputBuffer(delivered, false);
                            progressed |= dinfo.size > 0 || decEos;
                        }
                    }
                } else if (!encEosSent) {
                    int ei = enc.dequeueInputBuffer(20000);
                    if (ei >= 0) {
                        enc.queueInputBuffer(ei, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        encEosSent = true;
                        progressed = true;
                    }
                }

                int eout = enc.dequeueOutputBuffer(einfo, 5000);
                if (eout == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outFormat = enc.getOutputFormat();
                } else if (eout >= 0) {
                    if ((einfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        ByteBuffer eb = enc.getOutputBuffer(eout);
                        eb.position(einfo.offset);
                        eb.limit(einfo.offset + einfo.size);
                        csd = new byte[einfo.size];
                        eb.get(csd);
                    } else if (einfo.size > 0) {
                        if (!muxStarted && outFormat != null) {
                            if (csd != null && !outFormat.containsKey("csd-0")) {
                                outFormat.setByteBuffer("csd-0", ByteBuffer.wrap(csd));
                            }
                            muxVideo = mux.addTrack(outFormat);
                            mux.start();
                            muxStarted = true;
                        }
                        if (muxStarted) {
                            ByteBuffer eb = enc.getOutputBuffer(eout);
                            eb.position(einfo.offset);
                            eb.limit(einfo.offset + einfo.size);
                            mux.writeSampleData(muxVideo, eb, einfo);
                            videoSamples++;
                            progressed = true;
                        }
                    }
                    if ((einfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) encEos = true;
                    enc.releaseOutputBuffer(eout, false);
                }

                // Buffer polls and format notifications alone do not tell us the clip is advancing.
                long now = SystemClock.uptimeMillis();
                if (progressed) {
                    lastProgress = now;
                } else if (!encEos && now - lastProgress >= TRANSCODE_STALL_MS) {
                    throw new IOException("no clip transcode progress for " + TRANSCODE_STALL_MS + " ms");
                }
            }

            if (videoSamples == 0) throw new IOException("encoder produced no video samples");
            if (aTrack >= 0) {
                ex.unselectTrack(vTrack);
                ex.selectTrack(aTrack);
                ex.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                ByteBuffer ab = ByteBuffer.allocateDirect(256 * 1024);
                MediaCodec.BufferInfo ainfo = new MediaCodec.BufferInfo();
                while (true) {
                    ab.clear();
                    int read = ex.readSampleData(ab, 0);
                    if (read < 0) break;
                    ainfo.set(0, read, ex.getSampleTime(), 0);
                    mux.writeSampleData(muxAudio, ab, ainfo);
                    ex.advance();
                }
            }

            mux.stop();
            Log.i(TAG, "transcoded " + videoSamples + " video samples " + width + "x" + height);
            return true;
        } finally {
            if (mux != null) release("muxer", mux::release);
            if (enc != null) release("encoder", enc::release);
            if (dec != null) {
                if (pendingFrame >= 0) {
                    MediaCodec decoder = dec;
                    int abandoned = pendingFrame;
                    release("decoder output buffer", () -> decoder.releaseOutputBuffer(abandoned, false));
                }
                release("decoder", dec::release);
            }
            release("extractor", ex::release);
        }
    }

    private static void release(String name, Runnable release) {
        try {
            release.run();
        } catch (RuntimeException error) {
            Log.e(TAG, "release " + name, error);
        }
    }

    // ------------------------------------------------------------------ sub video
    /**
     * The EIS-enabled capture appends a second, shorter clip inside the OPPO "jxrs" trailer. Its
     * container is opaque and the trailer's metadata offsets are relative to it, so the replacement
     * must keep the exact same byte length: rebuild the MP4 and pad with a {@code free} box.
     */
    private static void convertSubVideo(byte[] data, int tailStart, File dir) throws Throwable {
        if (tailStart <= 0 || tailStart >= data.length - 100_000) return;
        int ftypAt = indexOf(data, "ftyp", tailStart, data.length);
        if (ftypAt < 0) return;
        int mp4Start = ftypAt - 4;
        int mp4End = walkMp4End(data, mp4Start);
        if (mp4End <= mp4Start) return;
        int mp4Len = mp4End - mp4Start;
        if (mp4Len < 100_000) return;
        Log.i(TAG, "sub-video " + mp4Len + " B at trailer+" + (mp4Start - tailStart));

        byte[] original = Arrays.copyOfRange(data, mp4Start, mp4End);
        byte[] extra = trailingMetadata(original);
        if (extra == null) {
            Log.i(TAG, "sub-video: cannot locate the trailing metadata, skip");
            return;
        }
        File src = new File(dir, "sub_src.mp4");
        File dst = new File(dir, "sub_out.mp4");
        try (FileOutputStream out = new FileOutputStream(src)) {
            out.write(original);
        }
        int[] size = new int[2];
        boolean ok;
        try {
            ok = transcode(src, dst, SUB_BITRATE, -1, -1, size);
        } finally {
            src.delete();
        }
        if (!ok) {
            dst.delete();
            Log.i(TAG, "sub-video: unexpected size " + size[0] + "x" + size[1] + ", skip");
            return;
        }
        byte[] encoded = readAll(dst);
        dst.delete();
        byte[] rebuilt = rebuild(encoded, mp4Len, extra);
        if (rebuilt == null) {
            Log.i(TAG, "sub-video: does not fit into " + mp4Len + " B, skip");
            return;
        }
        System.arraycopy(rebuilt, 0, data, mp4Start, mp4Len);
        Log.i(TAG, "sub-video re-encoded " + size[0] + "x" + size[1] + " into the same " + mp4Len + " B");
    }

    /**
     * The last bytes of the original mdat that are not sample data (the camera's metadata records).
     * Derived from the mdat payload size minus the sum of the sample sizes, so it does not depend on
     * understanding the trailer's JSON.
     */
    private static byte[] trailingMetadata(byte[] mp4) {
        int off = 0;
        int mdatOff = -1, mdatSize = 0, mdatHdr = 0, moovOff = -1, moovSize = 0;
        while (off + 8 <= mp4.length) {
            int size = readU32(mp4, off);
            String kind = new String(mp4, off + 4, 4, StandardCharsets.ISO_8859_1);
            int hdr = 8;
            if (size == 1) {
                long big = readU64(mp4, off + 8);
                if (big <= 0 || big > Integer.MAX_VALUE) return null;
                size = (int) big;
                hdr = 16;
            }
            if (size < 8 || off + size > mp4.length) return null;
            if ("mdat".equals(kind)) {
                mdatOff = off;
                mdatSize = size;
                mdatHdr = hdr;
            } else if ("moov".equals(kind)) {
                moovOff = off;
                moovSize = size;
            }
            off += size;
        }
        if (mdatOff < 0 || moovOff < 0) return null;
        long sampleTotal = 0;
        List<Integer> stsz = new ArrayList<>();
        collectBoxes(mp4, moovOff, moovOff + moovSize, "stsz", stsz);
        for (int at : stsz) {
            int fixed = readU32(mp4, at + 4);
            int count = readU32(mp4, at + 8);
            if (fixed != 0) {
                sampleTotal += (long) fixed * count;
            } else {
                for (int i = 0; i < count; i++) sampleTotal += readU32(mp4, at + 12 + i * 4);
            }
        }
        if (sampleTotal <= 0) return null;
        int payloadLen = mdatSize - mdatHdr;
        int extraLen = (int) (payloadLen - sampleTotal);
        if (extraLen < 0 || extraLen > payloadLen) return null;
        int payloadStart = mdatOff + mdatHdr;
        if (extraLen == 0) return new byte[0];
        return Arrays.copyOfRange(mp4, payloadStart + payloadLen - extraLen, payloadStart + payloadLen);
    }

    /** Rebuild {@code encoded} into exactly {@code targetLen} bytes, keeping {@code extra} at the end. */
    private static byte[] rebuild(byte[] encoded, int targetLen, byte[] extra) {
        int ftypOff = -1, ftypSize = 0, moovOff = -1, moovSize = 0, mdatOff = -1, mdatSize = 0, mdatHdr = 0;
        int off = 0;
        while (off + 8 <= encoded.length) {
            int size = readU32(encoded, off);
            String kind = new String(encoded, off + 4, 4, StandardCharsets.ISO_8859_1);
            int hdr = 8;
            if (size == 1) {
                long big = readU64(encoded, off + 8);
                if (big <= 0 || big > Integer.MAX_VALUE) return null;
                size = (int) big;
                hdr = 16;
            }
            if (size < 8 || off + size > encoded.length) return null;
            if ("ftyp".equals(kind)) {
                ftypOff = off;
                ftypSize = size;
            } else if ("moov".equals(kind)) {
                moovOff = off;
                moovSize = size;
            } else if ("mdat".equals(kind)) {
                mdatOff = off;
                mdatSize = size;
                mdatHdr = hdr;
            }
            off += size;
        }
        if (ftypOff != 0 || moovOff < 0 || mdatOff < 0) return null;
        int payloadLen = mdatSize - mdatHdr;
        int oldDataStart = mdatOff + mdatHdr;
        int freeSize = targetLen - ftypSize - moovSize - 16 - payloadLen - extra.length;
        if (freeSize < 8) return null;
        int newDataStart = ftypSize + moovSize + freeSize + 16;
        int delta = newDataStart - oldDataStart;
        byte[] moov = Arrays.copyOfRange(encoded, moovOff, moovOff + moovSize);
        patchChunkOffsets(moov, 0, moovSize, delta);

        ByteArrayOutputStream out = new ByteArrayOutputStream(targetLen);
        out.write(encoded, ftypOff, ftypSize);
        out.write(moov, 0, moov.length);
        writeU32(out, freeSize);
        out.write("free".getBytes(StandardCharsets.ISO_8859_1), 0, 4);
        for (int i = 8; i < freeSize; i++) out.write(0);
        writeU32(out, 1);
        out.write("mdat".getBytes(StandardCharsets.ISO_8859_1), 0, 4);
        writeU64(out, 16L + payloadLen + extra.length);
        out.write(encoded, oldDataStart, payloadLen);
        out.write(extra, 0, extra.length);
        byte[] result = out.toByteArray();
        return result.length == targetLen ? result : null;
    }

    /** Add {@code delta} to every stco/co64 entry inside the given box range. */
    private static void patchChunkOffsets(byte[] data, int start, int end, int delta) {
        List<Integer> stco = new ArrayList<>();
        List<Integer> co64 = new ArrayList<>();
        collectBoxes(data, start, end, "stco", stco);
        collectBoxes(data, start, end, "co64", co64);
        for (int at : stco) {
            int count = readU32(data, at + 4);
            for (int i = 0; i < count; i++) {
                int pos = at + 8 + i * 4;
                writeU32At(data, pos, (int) (readU32(data, pos) + delta));
            }
        }
        for (int at : co64) {
            int count = readU32(data, at + 4);
            for (int i = 0; i < count; i++) {
                int pos = at + 8 + i * 8;
                writeU64At(data, pos, readU64(data, pos) + delta);
            }
        }
    }

    /** Recursively collect boxes of the given type inside {@code [start, end)}. */
    private static void collectBoxes(byte[] data, int start, int end, String type, List<Integer> out) {
        int off = start;
        while (off + 8 <= end) {
            int size = readU32(data, off);
            String kind = new String(data, off + 4, 4, StandardCharsets.ISO_8859_1);
            int hdr = 8;
            if (size == 1) {
                long big = readU64(data, off + 8);
                if (big <= 0 || big > Integer.MAX_VALUE) return;
                size = (int) big;
                hdr = 16;
            }
            if (size < 8 || off + size > end) return;
            if (kind.equals(type)) {
                out.add(off + hdr);
            } else if (isContainer(kind)) {
                collectBoxes(data, off + hdr, off + size, type, out);
            }
            off += size;
        }
    }

    private static boolean isContainer(String kind) {
        return "moov".equals(kind) || "trak".equals(kind) || "mdia".equals(kind)
            || "minf".equals(kind) || "stbl".equals(kind) || "edts".equals(kind)
            || "dinf".equals(kind) || "udta".equals(kind) || "mvex".equals(kind)
            || "moof".equals(kind) || "traf".equals(kind);
    }

    private static int walkMp4End(byte[] data, int start) {
        int off = start;
        int end = start;
        while (off + 8 <= data.length) {
            long size = readU32(data, off);
            String kind = new String(data, off + 4, 4, StandardCharsets.ISO_8859_1);
            if (!("ftyp".equals(kind) || "moov".equals(kind) || "free".equals(kind)
                || "mdat".equals(kind) || "wide".equals(kind) || "skip".equals(kind))) {
                break;
            }
            if (size == 1) size = readU64(data, off + 8);
            if (size < 8 || off + size > data.length) break;
            end = (int) (off + size);
            off = end;
        }
        return end;
    }

    // ------------------------------------------------------------------ box helpers
    private static int readU32(byte[] d, int at) {
        return ((d[at] & 0xff) << 24) | ((d[at + 1] & 0xff) << 16)
            | ((d[at + 2] & 0xff) << 8) | (d[at + 3] & 0xff);
    }

    private static long readU64(byte[] d, int at) {
        return ((long) readU32(d, at) << 32) | (readU32(d, at + 4) & 0xffffffffL);
    }

    private static void writeU32At(byte[] d, int at, int v) {
        d[at] = (byte) (v >>> 24);
        d[at + 1] = (byte) (v >>> 16);
        d[at + 2] = (byte) (v >>> 8);
        d[at + 3] = (byte) v;
    }

    private static void writeU64At(byte[] d, int at, long v) {
        writeU32At(d, at, (int) (v >>> 32));
        writeU32At(d, at + 4, (int) v);
    }

    private static void writeU32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xff);
        out.write((v >>> 16) & 0xff);
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void writeU64(ByteArrayOutputStream out, long v) {
        writeU32(out, (int) (v >>> 32));
        writeU32(out, (int) v);
    }

    // ------------------------------------------------------------------ jpeg surgery
    private static byte[] readAll(File f) throws Exception {
        byte[] data = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return data;
    }

    private static byte[] readHead(File f, int max) throws Exception {
        int len = (int) Math.min(max, f.length());
        byte[] data = new byte[len];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < len) {
                int n = in.read(data, off, len - off);
                if (n < 0) break;
                off += n;
            }
        }
        return data;
    }

    private static int findFtyp(byte[] d) {
        for (int i = 4; i < d.length - 8; i++) {
            if (d[i] == 'f' && d[i + 1] == 't' && d[i + 2] == 'y' && d[i + 3] == 'p') return i - 4;
        }
        return -1;
    }

    private static int find(byte[] d, String s) {
        byte[] p = s.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = 0; i <= d.length - p.length; i++) {
            for (int j = 0; j < p.length; j++) if (d[i + j] != p[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static long xmpLong(byte[] d, String key) {
        long v = xmpLongQuiet(d, key);
        if (v < 0) throw new IllegalStateException("missing " + key);
        return v;
    }

    private static long xmpLongQuiet(byte[] d, String key) {
        int at = find(d, key + "=\"");
        if (at < 0) return -1;
        at += key.length() + 2;
        long v = 0;
        boolean any = false;
        while (at < d.length && d[at] >= '0' && d[at] <= '9') {
            v = v * 10 + (d[at++] - '0');
            any = true;
        }
        return any ? v : -1;
    }

    private static long motionLength(byte[] d) {
        int at = indexOf(d, "Item:Semantic=\"MotionPhoto\"", 0);
        if (at < 0) return -1;
        int len = indexOf(d, "Item:Length=\"", at);
        if (len < 0) return -1;
        int from = len + "Item:Length=\"".length();
        long v = 0;
        boolean any = false;
        for (int i = from; i < d.length && d[i] >= '0' && d[i] <= '9'; i++) {
            v = v * 10 + (d[i] - '0');
            any = true;
        }
        return any ? v : -1;
    }

    private static int indexOf(byte[] d, String s, int from, int to) {
        byte[] p = s.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = Math.max(0, from); i <= Math.min(d.length, to) - p.length; i++) {
            for (int j = 0; j < p.length; j++) if (d[i + j] != p[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static int indexOf(byte[] d, String s, int from) {
        byte[] p = s.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = Math.max(0, from); i <= d.length - p.length; i++) {
            for (int j = 0; j < p.length; j++) if (d[i + j] != p[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static byte[] splice(byte[] jpeg, int ftyp, int videoLen, byte[] clip, int tailLen) {
        byte[] out = new byte[ftyp + clip.length + tailLen];
        System.arraycopy(jpeg, 0, out, 0, ftyp);
        System.arraycopy(clip, 0, out, ftyp, clip.length);
        System.arraycopy(jpeg, ftyp + videoLen, out, ftyp + clip.length, tailLen);
        return out;
    }

    /** Rewrite both length fields inside the XMP, keeping the APP1 segment byte length. */
    private static void patchXmp(byte[] d, long videoLen, long motionLen) {
        int ns = find(d, "http://ns.adobe.com/xap/1.0/");
        if (ns < 0) throw new IllegalStateException("no xmp");
        int start = ns + "http://ns.adobe.com/xap/1.0/".length() + 1;
        int end = find(d, "</x:xmpmeta>");
        if (end < 0) throw new IllegalStateException("no xmp end");
        end += "</x:xmpmeta>".length();
        String xmp = new String(d, start, end - start, StandardCharsets.UTF_8);
        String a = replaceNumber(xmp, "OpCamera:VideoLength=\"", videoLen);
        String b = replaceMotion(a, motionLen);
        byte[] nb = b.getBytes(StandardCharsets.UTF_8);
        int want = end - start;
        if (nb.length > want) throw new IllegalStateException("xmp grew " + (nb.length - want) + " B");
        System.arraycopy(nb, 0, d, start, nb.length);
        for (int i = start + nb.length; i < end; i++) d[i] = ' ';
    }

    private static String replaceNumber(String s, String prefix, long value) {
        int at = s.indexOf(prefix);
        if (at < 0) throw new IllegalStateException("missing " + prefix);
        int from = at + prefix.length();
        int to = from;
        while (to < s.length() && Character.isDigit(s.charAt(to))) to++;
        return s.substring(0, from) + value + s.substring(to);
    }

    private static String replaceMotion(String s, long motionLen) {
        int at = s.indexOf("Item:Semantic=\"MotionPhoto\"");
        if (at < 0) throw new IllegalStateException("missing MotionPhoto item");
        int len = s.indexOf("Item:Length=\"", at);
        if (len < 0) throw new IllegalStateException("missing MotionPhoto length");
        int from = len + "Item:Length=\"".length();
        int to = from;
        while (to < s.length() && Character.isDigit(s.charAt(to))) to++;
        return s.substring(0, from) + motionLen + s.substring(to);
    }

    private static void writeAll(File f, byte[] data) throws Exception {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }
}
