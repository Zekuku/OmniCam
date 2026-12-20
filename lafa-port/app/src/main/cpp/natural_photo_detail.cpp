// RMX5200 HybridRaw 7.006.424. Adjust only the stock EF1 detail passes.
#include <cstdio>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <mutex>

#include "native_hooks.h"

namespace {
constexpr char kTag[] = "NaturalPhotoDetail";

constexpr char kLibrary[] = "libOPAlgoCamHybridRaw.so";
constexpr char kTmc[] = "_ZN9CvTmcMain7processERKN9framework3ocl8CLBufferERS2_iiR17HybridRawMetadataifPhS8_S8_S8_PtPfPS2_SB_b";
constexpr char kGuide[] = "_ZN11GuideFilter5guideERKN9framework3ocl8CLBufferES4_RS2_ifPS2_RKb";
constexpr char kAppendInt[] = "_ZN9framework3ocl19CLKernelArgsBuilder9appendArgIiEERS1_RT_";

constexpr uintptr_t kGuideCall = 0xb3873c;
constexpr uintptr_t kBackContrastCall = 0xb3b188;
constexpr uintptr_t kClothContrastCall = 0xb3b190;
constexpr size_t kCaptureModeOffset = 0x28;
constexpr size_t kUiZoomOffset = 0xa884;
constexpr float kTeleZoom = 10.0f;
constexpr float kStockEpsilon = 0.01f;
constexpr float kMinEpsilon = 0.00001f;

using Tmc = int (*)(void *, const void *, void *, int, int, void *, int, float, uint8_t *,
                    uint8_t *, uint8_t *, uint8_t *, uint16_t *, float *, void *, void *, bool);
using Guide = int (*)(const void *, const void *, void *, int, float, void *, const bool &);
using AppendInt = void *(*)(void *, int &);
Tmc originalTmc;
Guide originalGuide;
AppendInt originalAppendInt;
std::once_flag installOnce;
std::atomic<uintptr_t> hybridBase{0};
std::atomic<unsigned> requested{0};
std::atomic<bool> armed{false};
std::atomic<bool> loggedTele{false};
std::atomic<bool> loggedSoften{false};
thread_local bool teleOff;
thread_local float softenAmount;
// The stock argument builder keeps the address until it submits the kernel.
int contrastDisabled = 0;

template <typename T>
T read(const void *ptr, size_t offset) {
    T value;
    std::memcpy(&value, static_cast<const char *>(ptr) + offset, sizeof(value));
    return value;
}

struct FrameScope {
    bool previousTele = teleOff;
    float previousSoften = softenAmount;

    explicit FrameScope(const void *metadata) {
        unsigned options = requested.load(std::memory_order_relaxed);
        int mode = options && metadata ? read<int>(metadata, kCaptureModeOffset) : 0;
        // Ordinary rear captures use these two HybridRaw modes on 7.006.424.
        // The Java capture guard independently requires APS photo_mode.
        bool photo = mode == 1 || mode == 10;
        float zoom = photo ? read<float>(metadata, kUiZoomOffset) : 0.0f;
        teleOff = photo && (options & 1) != 0 && zoom >= kTeleZoom && std::isfinite(zoom);
        softenAmount = photo ? static_cast<float>(options >> 1) / 100.0f : 0.0f;
    }

    ~FrameScope() {
        teleOff = previousTele;
        softenAmount = previousSoften;
    }
};

int process(void *self, const void *input, void *output, int width, int height, void *metadata,
            int index, float ratio, uint8_t *mask1, uint8_t *mask2, uint8_t *mask3, uint8_t *mask4,
            uint16_t *curve, float *gain, void *buffer1, void *buffer2, bool enabled) {
    const FrameScope scope(metadata);
    return originalTmc(self, input, output, width, height, metadata, index, ratio, mask1, mask2,
                       mask3, mask4, curve, gain, buffer1, buffer2, enabled);
}

int guide(const void *source, const void *guidance, void *output, int radius,
          float epsilon, void *ab, const bool &wait) {
    uintptr_t base = hybridBase.load(std::memory_order_relaxed);
    auto caller = reinterpret_cast<uintptr_t>(__builtin_return_address(0));
    if (softenAmount > 0 && base != 0 && caller == base + kGuideCall + 4
            && source == guidance && epsilon == kStockEpsilon) {
        // EF1 adds (source - filtered) to source. Lower regularization makes the
        // self-guided output closer to its source and reduces that extra detail.
        epsilon = kStockEpsilon * (1.0f - softenAmount) + kMinEpsilon * softenAmount;
        if (!loggedSoften.exchange(true, std::memory_order_relaxed)) {
            char message[80];
            std::snprintf(message, sizeof(message), "EF1 detail filter epsilon %.7f", epsilon);
            hookProbe(message);
        }
    }
    return originalGuide(source, guidance, output, radius, epsilon, ab, wait);
}

void *appendInt(void *self, int &value) {
    uintptr_t base = hybridBase.load(std::memory_order_relaxed);
    auto caller = reinterpret_cast<uintptr_t>(__builtin_return_address(0));
    if (teleOff && base != 0 && value == 1
            && (caller == base + kBackContrastCall + 4 || caller == base + kClothContrastCall + 4)) {
        if (!loggedTele.exchange(true, std::memory_order_relaxed)) {
            hookProbe("EF1 local contrast disabled (tele photo)");
        }
        return originalAppendInt(self, contrastDisabled);
    }
    return originalAppendInt(self, value);
}

bool matchesStockCalls(uintptr_t base) {
    auto *image = reinterpret_cast<const void *>(base);
    return read<uint32_t>(image, kGuideCall - 4) == 0x1e270100
        && read<uint32_t>(image, kGuideCall) == 0x94082749
        && read<uint32_t>(image, kBackContrastCall - 4) == 0x910733e1
        && read<uint32_t>(image, kBackContrastCall) == 0x94081c8a
        && read<uint32_t>(image, kClothContrastCall - 4) == 0x910793e1
        && read<uint32_t>(image, kClothContrastCall) == 0x94081c88;
}
}  // namespace

void onLibraryLoadedForNaturalPhotoDetail(HookFunction hook, const char *name, void *handle) {
    if (!armed.load(std::memory_order_relaxed) || !name || !handle) return;
    const char *basename = std::strrchr(name, '/');
    if (std::strcmp(basename ? basename + 1 : name, kLibrary) != 0) return;
    void *tmc = dlsym(handle, kTmc);
    Dl_info library{};
    if (!tmc || !dladdr(tmc, &library)) return;
    auto base = reinterpret_cast<uintptr_t>(library.dli_fbase);
    if (reinterpret_cast<uintptr_t>(tmc) != base + 0x99a4d8 || !matchesStockCalls(base)) return;
    std::call_once(installOnce, [&] {
        hookExport(hook, handle, kTmc, reinterpret_cast<void *>(process),
                   reinterpret_cast<void **>(&originalTmc), kTag);
        if (!originalTmc) return;
        hybridBase.store(base, std::memory_order_relaxed);
        hookExport(hook, handle, kGuide, reinterpret_cast<void *>(guide),
                   reinterpret_cast<void **>(&originalGuide), kTag);
        hookExport(hook, handle, kAppendInt, reinterpret_cast<void *>(appendInt),
                   reinterpret_cast<void **>(&originalAppendInt), kTag);
    });
}

void installNaturalPhotoDetail(HookFunction hook) {
    armed.store(true, std::memory_order_relaxed);
    if (void *handle = dlopen(kLibrary, RTLD_NOW | RTLD_NOLOAD)) {
        onLibraryLoadedForNaturalPhotoDetail(hook, kLibrary, handle);
        dlclose(handle);
    }
}

void setNaturalPhotoDetail(bool tele, int soften) {
    unsigned amount = soften < 0 ? 0 : soften > 100 ? 100 : static_cast<unsigned>(soften);
    requested.store((amount << 1) | (tele ? 1 : 0), std::memory_order_relaxed);
}
