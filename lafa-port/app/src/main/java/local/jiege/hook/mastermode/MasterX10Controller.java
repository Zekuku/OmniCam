package local.jiege.hook.mastermode;

import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

import local.jiege.hook.common.Settings;
import local.jiege.settings.ModuleSettings;

/**
 * 大师 X10 的状态门控（只读解析，不写任何 tag / 配置）。
 *
 * <p>大师与 XPAN 是两个独立开关：{@code master_mode_unlock} 控制「大师身份」
 * （版本 tag / HQ RAW / 入口文案），{@code xpan_mode} 控制 XPAN 入口与物理滤镜。
 *
 * <p>M1.0a：两者都关（stock）时，任何大师滤镜/风格注入都必须归零。
 *
 * <p>M1.1a：大师的配置候选（{@code payload/master_x10/master/oplus_camera_algo_switch_config}）
 * 已经封存，但功能没有启用。
 *
 * <p>M1.1b：{@code master_mode_unlock} 变成可用的测试开关。**唯一启用组合是
 * master=true + xpan=false + POP=false，并且候选已经 bind 在
 * {@code /odm/etc/camera/config/oplus_camera_algo_switch_config} 上**；此时
 * {@link #masterActive()} 为真，{@link MasterModeUnlock} 只写身份
 * {@code com.oplus.feature.master.mode.version=2.0}。
 *
 * <p>master+xpan 明确不启用（XPAN 继续走 M1.0b 的最小变体，不写身份、不挂候选）；
 * 回滚命令 {@code master_x10.sh off} 会写 {@code files/jiege/master_x10_off}，
 * 即使设置还没关，这里也立即答 false（fail-closed）。
 */
public final class MasterX10Controller {
    public static final int STOCK = 0;
    public static final int MASTER = 1;
    public static final int XPAN = 2;
    public static final int MASTER_XPAN = 3;

    private static final File ROOT = new File("/data/user/0/com.oplus.camera/files/jiege");
    /** {@code master_x10.sh off} 写的回滚标记；enable 删除。 */
    private static final File ROLLBACK = new File(ROOT, "master_x10_off");
    private static final File ALGO = new File(
        "/odm/etc/camera/config/oplus_camera_algo_switch_config");
    /** M1.1a 候选的固定大小；用于在不解析整份配置的情况下确认「挂的是候选」。 */
    private static final long ALGO_SIZE = 163821L;
    private static final String MASTER_MODE_COMPACT = "\"mode\":\"master\"";
    private static final String MASTER_MODE_SPACED = "\"mode\": \"master\"";

    private static volatile boolean algoReady;
    private static volatile long algoCheckedAt;

    private MasterX10Controller() {}

    /** 当前请求状态：两个开关都读模块设置（相机进程内 1 秒内可见）。 */
    public static int state() {
        boolean master = Settings.get(ModuleSettings.MASTER_MODE_UNLOCK);
        boolean xpan = Settings.get(ModuleSettings.XPAN_MODE);
        if (master) {
            return xpan ? MASTER_XPAN : MASTER;
        }
        return xpan ? XPAN : STOCK;
    }

    /** 大师关 + XPAN 关：专业模式恢复原厂，不得注入大师滤镜/风格。 */
    public static boolean stock() {
        return state() == STOCK;
    }

    /** {@code master_x10.sh off} 的回滚标记（camera 侧；设置可能还没关）。 */
    public static boolean rollbackFlag() {
        return ROLLBACK.exists();
    }

    /**
     * M1.1b：M1.1a 候选是否真的 bind 在目标上。
     *
     * <p>用「大小 + 两个 master 节」判断，不解析整份 JSON；结果缓存 2 秒。候选没挂上时
     * 身份 tag 一律不写（fail-closed），避免出现「入口是大师、配置还是 stock」的半启用状态。
     */
    public static boolean candidateReady() {
        long now = SystemClock.elapsedRealtime();
        if (algoCheckedAt != 0 && now - algoCheckedAt < 2000) return algoReady;
        boolean ready = false;
        try {
            if (ALGO.isFile() && ALGO.length() == ALGO_SIZE) {
                byte[] data = new byte[(int) ALGO_SIZE];
                int off = 0;
                try (FileInputStream in = new FileInputStream(ALGO)) {
                    while (off < data.length) {
                        int read = in.read(data, off, data.length - off);
                        if (read <= 0) break;
                        off += read;
                    }
                }
                if (off == data.length) {
                    String text = new String(data, StandardCharsets.UTF_8);
                    ready = text.contains(MASTER_MODE_COMPACT) || text.contains(MASTER_MODE_SPACED);
                }
            }
        } catch (Throwable ignored) {
            // A missing/unreadable config is simply "not ready".
        }
        algoReady = ready;
        algoCheckedAt = now;
        return ready;
    }

    /**
     * M1.1b：大师是否真正启用。只有 master-only、未回滚、且 M1.1a 候选已挂载时才为真。
     *
     * <p>master+xpan 返回 false；XPAN 的入口/滤镜仍按 {@link #xpanActive()} 走 M1.0b。
     */
    public static boolean masterEnabled() {
        return state() == MASTER && !rollbackFlag() && candidateReady();
    }

    /** 是否收到 master 请求（master=true），与是否启用无关。 */
    public static boolean masterRequested() {
        int state = state();
        return state == MASTER || state == MASTER_XPAN;
    }

    /** 真正生效的大师。 */
    public static boolean masterActive() {
        return masterRequested() && masterEnabled();
    }

    /** XPAN 是否开着（与大师无关）。 */
    public static boolean xpanActive() {
        int state = state();
        return state == XPAN || state == MASTER_XPAN;
    }

    /**
     * 大师滤镜组的载体：XPAN 的物理滤镜轮，或已生效的大师。
     * master+xpan（未启用）仍由 XPAN 这条保留物理滤镜；master-only 未挂候选时不注入。
     */
    public static boolean masterFilterCarrier() {
        return xpanActive() || masterActive();
    }

    /** 未启用时的原因，写日志/回执用。 */
    public static String rejectReason() {
        if (rollbackFlag()) return "rollback flag set";
        if (state() == MASTER_XPAN) return "master+xpan not enabled in M1.1b";
        if (!candidateReady()) return "M1.1a candidate not mounted";
        return "not enabled";
    }

    /**
     * 状态回执文案。applied/master 这类回执里不允许出现假的 "master"：
     * 未启用时统一写 {@code not-enabled}。
     */
    public static String receipt() {
        int state = state();
        if (masterRequested()) {
            return masterEnabled() ? (state == MASTER_XPAN ? "master+xpan" : "master") : "not-enabled";
        }
        return state == XPAN ? "xpan" : "stock";
    }
}
