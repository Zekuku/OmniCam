#include <cstdint>
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <vector>
#include <android/log.h>

#include "native_hooks.h"

// POP port, native half: the POP retro settings and Meishe LUTs are staged by service.sh under
// the camera's private files. Reads of the ODM paths are redirected there when a staged copy
// exists, so no ODM directory has to be replaced for POP. Meishe LUT reads are also served from
// The same hooks serve the natural photo mode's tuning json (natural_mode.cpp).
static int (*originalOpenat)(int, const char *, int, ...);
static int (*originalFaccessat)(int, const char *, int, int);
static int (*originalFstatat)(int, const char *, void *, int);
static FILE *(*originalFopen)(const char *, const char *);
// Bionic's fortified open() does not go through openat(); the tuning json is read this way.
static int (*originalOpen2)(const char *, int);
// Plain open(): the decision-tree json (libAlgoInterface) is read with it.
static int (*originalOpen)(const char *, int, ...);

static constexpr char kOdmLut[] = "/odm/etc/camera/meishe_lut/";
static constexpr char kAppLut[] = "/data/user/0/com.oplus.camera/files/pop_port/meishe_lut/";

// 2026-12-14: BasicTone 的 SC32Lut 安全副本。模块 sc_lut.sh 为大师饱和度把 sat=+100 的
// SC32Lut6..8 做了色度放大，旧生成器没有把结果收回 [0,1]，出现 <0 / >1 的表值。POP「基础」
// 走引擎 BasicTone 时，自然饱和度正值会触发 fuseSCLut，越界表值在引擎里变成大片品红/彩虹
// 色块（真机 A/B：sc_lut.sh on 复现、off 消失）。这里在安装 libc 钩子前，把 /odm 当前的
// SC32Lut0..8 读出来做保持亮度与色相的色域压缩，写到相机私有目录，再由 open/fopen 重定向。
// 库存表与已经合规的表保持不变；每次启动重算，所以 sc_lut.sh on/off 都能跟上。
static constexpr char kScLutDir[] = "/odm/etc/camera/basictone/lmt/";
static constexpr char kScLutPrefix[] = "SC32Lut";
static constexpr char kSafeScDir[] = "/data/user/0/com.oplus.camera/files/jiege/sc32_safe";
// POP only: the lafa_look module stages the Reno 17 Pro (PND110) SC32 tables under the camera's
// private dir (pop.sh payload/pop_sc32_reno). Its contrast axis carries brightness and its
// saturation axis is real, unlike the weak lafa tables. Both POP consumers (BasicTone capture and
// CombineLut preview) read these; other modes keep the stock-derived sc32_safe tables.
static constexpr char kPopScDir[] = "/data/user/0/com.oplus.camera/files/jiege/pop_sc32_reno";
static constexpr int kScPoints = 32 * 32 * 32;
static constexpr int kScFloats = kScPoints * 3;
static std::atomic<bool> scRemapLogged{false};
static std::atomic<bool> scPopRemapLogged{false};

static float compressChannel(float value, float gray) {
    if (!std::isfinite(value)) return 0.0f;
    const float delta = value - gray;
    float t = 1.0f;
    if (delta > 0.0f) {
        const float limit = (1.0f - gray) / delta;
        if (limit < t) t = limit;
    } else if (delta < 0.0f) {
        const float limit = -gray / delta;
        if (limit < t) t = limit;
    }
    if (t < 0.0f) t = 0.0f;
    float out = gray + delta * t;
    if (out < 0.0f) out = 0.0f;
    if (out > 1.0f) out = 1.0f;
    return out;
}

// Returns true when at least one table value was outside [0,1] and had to be compressed.
static bool prepareSafeSc32Luts() {
    mkdir(kSafeScDir, 0700);
    int written = 0;
    int changed = 0;
    for (int i = 0; i < 9; ++i) {
        char src[512];
        char dst[512];
        char tmp[520];
        std::snprintf(src, sizeof(src), "%s%s%d", kScLutDir, kScLutPrefix, i);
        std::snprintf(dst, sizeof(dst), "%s/%s%d", kSafeScDir, kScLutPrefix, i);
        std::snprintf(tmp, sizeof(tmp), "%s.tmp", dst);
        FILE *in = std::fopen(src, "rb");
        if (!in) continue;
        std::vector<float> values(kScFloats);
        const bool ok = std::fread(values.data(), sizeof(float), kScFloats, in) ==
                        static_cast<size_t>(kScFloats);
        std::fclose(in);
        if (!ok) continue;
        bool tableChanged = false;
        for (int p = 0; p < kScPoints; ++p) {
            const int ib = p;
            const int ig = kScPoints + p;
            const int ir = 2 * kScPoints + p;
            const float b = values[ib];
            const float g = values[ig];
            const float r = values[ir];
            float gray = 0.299f * r + 0.587f * g + 0.114f * b;
            if (!std::isfinite(gray)) gray = 0.0f;
            const bool oob = !std::isfinite(b) || b < 0.0f || b > 1.0f ||
                             !std::isfinite(g) || g < 0.0f || g > 1.0f ||
                             !std::isfinite(r) || r < 0.0f || r > 1.0f;
            if (!oob) continue;
            tableChanged = true;
            values[ib] = compressChannel(b, gray);
            values[ig] = compressChannel(g, gray);
            values[ir] = compressChannel(r, gray);
        }
        if (tableChanged) changed++;
        FILE *out = std::fopen(tmp, "wb");
        if (!out) continue;
        const bool wrote = std::fwrite(values.data(), sizeof(float), kScFloats, out) ==
                           static_cast<size_t>(kScFloats);
        std::fclose(out);
        if (wrote && std::rename(tmp, dst) == 0) {
            written++;
        } else {
            unlink(tmp);
        }
    }
    char line[192];
    std::snprintf(line, sizeof(line), "Sc32Safe: staged %d/9 tables (%d clamped)", written, changed);
    __android_log_print(ANDROID_LOG_INFO, "PopPort", "%s", line);
    hookProbe(line);
    return written > 0;
}

static thread_local int bypass;
static thread_local void *gCaller;

// lafa: the ODM ret/4 LUT remaps are PMA110's POP port and are not used here; only the natural
// photo mode's tuning json is redirected.
static bool naturalOnly;

void installNaturalPathRemap(HookFunction hook);

static bool destExists(const char *path) {
    if (!path || bypass) {
        return false;
    }
    bypass = 1;
    int ok = access(path, F_OK);
    bypass = 0;
    return ok == 0;
}

// 理光 GR 专属 LMT 目录（第 82 轮 · C 步，成片侧）。
// 原厂理光成片走 native BasicTone，按路径读 /odm/etc/camera/basictone/lmt 的 64³ 表；这些表
// 又是大师取景器借用的同一套，只能靠 service.sh 换表。这里在 libc 路径层把"理光模式下调 lmt
// 目录"的读请求改到私有副本 files/ricoh_gr/lmt（开机 stage 的原厂逐字节拷贝），/odm 就不必
// 为理光让路。开关是 files/jiege/gr_lmt_redirect（不存在即完全不介入），模式读 live_mode。
static constexpr char kOdmLmt[] = "/odm/etc/camera/basictone/lmt/";
static constexpr char kGrLmt[] = "/data/user/0/com.oplus.camera/files/ricoh_gr/lmt/";
static constexpr char kLiveModePath[] = "/data/user/0/com.oplus.camera/files/jiege/live_mode";
static constexpr char kGrRedirectFlag[] = "/data/user/0/com.oplus.camera/files/jiege/gr_lmt_redirect";

static std::atomic<int> grCached{0};
static std::atomic<long long> grCheckedMs{0};
static int grRedirectOn = -1;

static long long nowMs() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<long long>(ts.tv_sec) * 1000 + ts.tv_nsec / 1000000;
}

static bool modeIsGr() {
    const long long now = nowMs();
    if (now - grCheckedMs.load(std::memory_order_relaxed) < 250) {
        return grCached.load(std::memory_order_relaxed) == 1;
    }
    grCheckedMs.store(now, std::memory_order_relaxed);
    char buf[24] = {0};
    const int fd = originalOpen(kLiveModePath, O_RDONLY);
    int n = -1;
    if (fd >= 0) {
        n = static_cast<int>(read(fd, buf, sizeof(buf) - 1));
        close(fd);
    }
    const bool gr = n >= 2 && buf[0] == 'g' && buf[1] == 'r';
    grCached.store(gr ? 1 : 0, std::memory_order_relaxed);
    return gr;
}

static const char *grLmtRemapPath(const char *path, char *buf, size_t n) {
    const size_t prefix = sizeof(kOdmLmt) - 1;
    if (std::strncmp(path, kOdmLmt, prefix) != 0) {
        return nullptr;
    }
    if (grRedirectOn < 0) {
        bypass = 1;
        const bool on = access(kGrRedirectFlag, F_OK) == 0;
        bypass = 0;
        grRedirectOn = on ? 1 : 0;
        __android_log_print(ANDROID_LOG_INFO, "GrLmt",
                            "capture lmt redirect %s", on ? "on" : "off (marker missing)");
        if (!on) {
            return nullptr;
        }
    }
    if (!grRedirectOn || !modeIsGr()) {
        return nullptr;
    }
    std::snprintf(buf, n, "%s%s", kGrLmt, path + prefix);
    return destExists(buf) ? buf : nullptr;
}

static bool modeIsPop();

static const char *scLutRemapPath(const char *path, char *buf, size_t n) {
    const size_t dirLen = sizeof(kScLutDir) - 1;
    if (std::strncmp(path, kScLutDir, dirLen) != 0) return nullptr;
    const char *base = path + dirLen;
    const size_t prefixLen = sizeof(kScLutPrefix) - 1;
    if (std::strncmp(base, kScLutPrefix, prefixLen) != 0) return nullptr;
    const char *digit = base + prefixLen;
    if (*digit < '0' || *digit > '9' || digit[1] != '\0') return nullptr;
    char pop[512];
    std::snprintf(pop, sizeof(pop), "%s/%s", kPopScDir, base);
    const bool popReady = modeIsPop() && destExists(pop);
    if (popReady) {
        std::snprintf(buf, n, "%s", pop);
        if (!scPopRemapLogged.exchange(true)) {
            __android_log_print(ANDROID_LOG_INFO, "PopPort", "sc32 pop remap active: %s -> %s",
                                path, buf);
        }
    } else {
        std::snprintf(buf, n, "%s/%s", kSafeScDir, base);
        if (!destExists(buf)) return nullptr;
        if (!scRemapLogged.exchange(true)) {
            __android_log_print(ANDROID_LOG_INFO, "PopPort", "sc32 safe remap active: %s -> %s",
                                path, buf);
        }
    }
    return buf;
}

// POP colour temperature (M4.3): the lafa ROM's CWCM32Lut0..8 are tone curves, not colour
// tables, so BasicTone turns 色温/色调 into brightness. The lafa_look module stages the PMA110
// (Find X9 Ultra) colour tables under files/jiege/cwcm_color; while the live mode is retroCamera,
// serve those copies for the ODM paths. Other modes keep the stock ODM tables.
static constexpr char kOdmCwcm32[] = "/odm/etc/camera/basictone/lmt/CWCM32Lut";
static constexpr char kOdmCwcm16[] = "/odm/etc/camera/basictone/lmt/CWCM16Lut";
static constexpr char kAppCwcm[] = "/data/user/0/com.oplus.camera/files/jiege/cwcm_color/";
static std::atomic<bool> cwcmRemapLogged{false};
static std::atomic<int> cwcmDiag{0};

static std::atomic<long long> popCheckedMs{0};
static std::atomic<int> popCached{-1};

static bool modeIsPop() {
    const long long now = nowMs();
    const int cached = popCached.load(std::memory_order_relaxed);
    if (cached >= 0 && now - popCheckedMs.load(std::memory_order_relaxed) < 250) {
        return cached == 1;
    }
    popCheckedMs.store(now, std::memory_order_relaxed);
    char buf[24] = {0};
    const int fd = originalOpen(kLiveModePath, O_RDONLY);
    int n = -1;
    if (fd >= 0) {
        n = static_cast<int>(read(fd, buf, sizeof(buf) - 1));
        close(fd);
    }
    static constexpr char kPop[] = "retroCamera";
    const bool pop = n == static_cast<int>(sizeof(kPop) - 1)
        && std::strncmp(buf, kPop, sizeof(kPop) - 1) == 0;
    popCached.store(pop ? 1 : 0, std::memory_order_relaxed);
    return pop;
}

static const char *cwcmRemapPath(const char *path, char *buf, size_t n) {
    if (std::strncmp(path, "/odm/", 5) == 0 && std::strstr(path, "CWCM") != nullptr &&
        cwcmDiag.fetch_add(1) < 8) {
        char line[256];
        std::snprintf(line, sizeof(line), "cwcm odm read: %s (pop=%d)", path, int(modeIsPop()));
        hookProbe(line);
    }
    const char *digit = nullptr;
    const char *suffix = nullptr;
    const size_t p32 = sizeof(kOdmCwcm32) - 1;
    const size_t p16 = sizeof(kOdmCwcm16) - 1;
    if (std::strncmp(path, kOdmCwcm32, p32) == 0) {
        digit = path + p32;
        suffix = "32";
    } else if (std::strncmp(path, kOdmCwcm16, p16) == 0) {
        digit = path + p16;
        suffix = "16";
    } else {
        return nullptr;
    }
    if (digit[0] < '0' || digit[0] > '8' || digit[1] != '\0') return nullptr;
    if (!modeIsPop()) return nullptr;
    std::snprintf(buf, n, "%sCWCM%sLut%c", kAppCwcm, suffix, digit[0]);
    if (!destExists(buf)) return nullptr;
    if (!cwcmRemapLogged.exchange(true)) {
        char line[256];
        std::snprintf(line, sizeof(line), "cwcm colour remap active: %s -> %s", path, buf);
        hookProbe(line);
        __android_log_print(ANDROID_LOG_INFO, "PopPort", "%s", line);
    }
    return buf;
}

static const char *remap(const char *path, char *buf, size_t n) {
    if (bypass || !path) {
        return path;
    }
    if (const char *mapped = scLutRemapPath(path, buf, n)) {
        return mapped;
    }
    if (const char *mapped = cwcmRemapPath(path, buf, n)) {
        return mapped;
    }
    // 25MP serves the capture decision table (oplus_camera_preview_decision_config.json) and must
    // be checked before the naturalOnly early return below; otherwise it is unreachable on lafa.
    if (const char *mapped = unlock25mpRemapPath(path, buf, n)) {
        return mapped;
    }
    if (naturalOnly) {
        const char *mapped = grLmtRemapPath(path, buf, n);
        if (mapped) {
            return mapped;
        }
        mapped = naturalRemapPath(path, buf, n);
        if (mapped) {
            return mapped;
        }
        return path;
    }
    if (const char *mapped = naturalRemapPath(path, buf, n)) {
        return mapped;
    }
    if (std::strncmp(path, kOdmLut, sizeof(kOdmLut) - 1) == 0) {
        std::snprintf(buf, n, "%s%s", kAppLut, path + sizeof(kOdmLut) - 1);
        if (destExists(buf)) {
            return buf;
        }
    }
    return path;
}

static int hookedOpenat(int dirfd, const char *path, int flags, ...) {
    gCaller = __builtin_return_address(0);
    mode_t mode = 0;
    if (flags & O_CREAT) {
        __builtin_va_list args;
        __builtin_va_start(args, flags);
        mode = __builtin_va_arg(args, int);
        __builtin_va_end(args);
    }
    char buf[512];
    const char *mapped = remap(path, buf, sizeof(buf));
    if (flags & O_CREAT) {
        return originalOpenat(dirfd, mapped, flags, mode);
    }
    return originalOpenat(dirfd, mapped, flags);
}

static int hookedOpen(const char *path, int flags, ...) {
    gCaller = __builtin_return_address(0);
    mode_t mode = 0;
    if (flags & (O_CREAT | O_TMPFILE)) {
        __builtin_va_list args;
        __builtin_va_start(args, flags);
        mode = __builtin_va_arg(args, int);
        __builtin_va_end(args);
    }
    char buf[512];
    const char *mapped = remap(path, buf, sizeof(buf));
    if (flags & (O_CREAT | O_TMPFILE)) {
        return originalOpen(mapped, flags, mode);
    }
    return originalOpen(mapped, flags);
}

static int hookedFaccessat(int dirfd, const char *path, int mode, int flags) {
    char buf[512];
    return originalFaccessat(dirfd, remap(path, buf, sizeof(buf)), mode, flags);
}

static int hookedFstatat(int dirfd, const char *path, void *st, int flags) {
    char buf[512];
    return originalFstatat(dirfd, remap(path, buf, sizeof(buf)), st, flags);
}

static FILE *hookedFopen(const char *path, const char *mode) {
    gCaller = __builtin_return_address(0);
    char buf[512];
    return originalFopen(remap(path, buf, sizeof(buf)), mode);
}

static int hookedOpen2(const char *path, int flags) {
    gCaller = __builtin_return_address(0);
    char buf[512];
    return originalOpen2(remap(path, buf, sizeof(buf)), flags);
}

static void hookSymbol(HookFunction hook, void *handle, const char *symbol, void *replacement, void **original) {
    hookExport(hook, handle, symbol, replacement, original, "PopPort");
}

void installNaturalPathRemap(HookFunction hook) {
    naturalOnly = true;
    installPopPathRemap(hook);
}

void installPopPathRemap(HookFunction hook) {
    prepareSafeSc32Luts();
    void *libc = dlopen("libc.so", RTLD_NOW);
    if (libc) {
        hookSymbol(hook, libc, "openat", reinterpret_cast<void *>(hookedOpenat), reinterpret_cast<void **>(&originalOpenat));
        // Bionic access() delegates to faccessat(). Hooking both also relocates
        // access()'s PLT tail branch, which is not a valid indirect BTI landing.
        hookSymbol(hook, libc, "faccessat", reinterpret_cast<void *>(hookedFaccessat), reinterpret_cast<void **>(&originalFaccessat));
        hookSymbol(hook, libc, "fstatat", reinterpret_cast<void *>(hookedFstatat), reinterpret_cast<void **>(&originalFstatat));
        hookSymbol(hook, libc, "fopen", reinterpret_cast<void *>(hookedFopen), reinterpret_cast<void **>(&originalFopen));
        hookSymbol(hook, libc, "__open_2", reinterpret_cast<void *>(hookedOpen2), reinterpret_cast<void **>(&originalOpen2));
        hookSymbol(hook, libc, "open", reinterpret_cast<void *>(hookedOpen), reinterpret_cast<void **>(&originalOpen));
    }
    __android_log_print(ANDROID_LOG_INFO, "PopPort", "native path remap ready");
}
