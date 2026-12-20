#include <android/log.h>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <link.h>
#include <string>

#include "native_hooks.h"

namespace {

constexpr char kTag[] = "PopLightFlowCapture";
constexpr char kAlgoInterface[] = "libAlgoInterface.so";
constexpr char kAlgoProcess[] = "libAlgoProcess.so";
constexpr char kMeishe[] = "libmsnativefilter.so";

// APS v1 omits the three values written by setMesheFilterParam in APS v2. The
// offsets below apply only to the audited RMX5200 APS and Meishe 17.0.1.200 ABI.
constexpr size_t kApsParamsHolder = 0x8110;
constexpr size_t kFilterPath = 0x8;
constexpr size_t kEffectEnabled = 0x2f0;
constexpr size_t kEffectRatio = 0x2f8;
constexpr size_t kEffectTimeStep = 0x300;
constexpr char kEnable[] = "LightFlow Enable";
constexpr char kTimeStep[] = "LightFlow Time Step";
constexpr char kRatio[] = "LightFlow Ratio";
// APS v1 bypasses libAlgoInterface's v2 fish-eye setup just like LightFlow. The
// fish-eye renderer is already patched in libmsnativefilter; only the two APS v2
// setter calls are missing on this route.
constexpr char kFishEnable[] = "Fish Eye Enable";
constexpr char kFishLayerName[] = "Fish Eye Layer File Path";
constexpr char kFishLayerPath[] = "/odm/etc/camera/meishe_lut/fisheyelayer.rgba.bin";
// APS v1 also bypasses the v2 Soft Focus setters. Without them the capture gets
// the neutral filter node but no desharpen (Soft Focus) fields.
constexpr size_t kEffectSoftEnabled = 0xa4;
constexpr size_t kEffectSoftThresh = 0xac;
constexpr char kSoftEnable[] = "Soft Focus Enable";
constexpr char kSoftThresh[] = "Soft Focus Thresh";

using Process = int (*)(void *, int);
using GetStep = float (*)(void *, const std::string &, float);
using GetBool = bool (*)(void *, const std::string &, bool);
using GetScale = std::string (*)(void *);
using SetBool = void (*)(void *, const char *, bool);
using SetFloat = void (*)(void *, const char *, float);
using SetString = void (*)(void *, const char *, const char *);
using DoHost = int (*)(void *, void *, const void *, unsigned, const void *, const void *, int);
using DoHdrHost = int (*)(void *, void *, const void *, unsigned, const void *, const void *, const void *, int);

Process originalProcess;
DoHost originalHost;
DoHdrHost originalHdrHost;
GetStep getStep;
GetBool getBool;
GetScale getScale;
SetBool setBool;
SetFloat setFloat;
SetString setString;
std::atomic<bool> installStarted{false};
std::atomic<bool> ready{false};
thread_local void *captureData = nullptr;

const char *fileName(const char *path) {
    const char *slash = std::strrchr(path, '/');
    return slash ? slash + 1 : path;
}

template <class T>
T read(const void *object, size_t offset) {
    T value;
    std::memcpy(&value, static_cast<const char *>(object) + offset, sizeof(value));
    return value;
}

bool isGlow(const void *params) {
    if (!params) return false;
    // The Meishe path is an arm64 libc++ string, with its inline bytes at +1.
    const auto *path = static_cast<const char *>(params) + kFilterPath;
    const char *text = (read<uint8_t>(path, 0) & 1) ? read<const char *>(path, 16) : path + 1;
    return text && std::strcmp(fileName(text), "glow_sdr_gen_0_1.bin") == 0;
}

bool copyRatio(const void *effect, char (&ratio)[16]) {
    // Meishe stores the ratio as CNvString backed by Qt 5 QArrayData (UTF-16).
    const void *data = read<const void *>(effect, kEffectRatio);
    if (!data) return false;
    const int size = read<int>(data, 4);
    if (size < 0 || size >= static_cast<int>(sizeof(ratio))) return false;
    const auto *text = static_cast<const char *>(data) + read<intptr_t>(data, 16);
    for (int i = 0; i < size; ++i) {
        const auto character = read<uint16_t>(text, sizeof(uint16_t) * i);
        if (character == 0 || character > 127) return false;
        ratio[i] = static_cast<char>(character);
    }
    ratio[size] = '\0';
    return true;
}

class ScopedLightFlow {
public:
    ScopedLightFlow(void *candidate, const void *params) {
        if (!captureData || !candidate || !isGlow(params)
                || read<uint8_t>(candidate, kEffectEnabled)) return;
        auto *metadata = read<void *>(captureData, kApsParamsHolder);
        if (!metadata || !copyRatio(candidate, previousRatio)) return;
        try {
            const float timeStep = getStep(metadata, "retro_filter_lightflow_time_step", 1.0f);
            const std::string ratio = getScale(metadata);
            if (!std::isfinite(timeStep) || timeStep < 0 || ratio.empty()
                    || ratio.size() >= sizeof(previousRatio)) return;
            previousStep = read<float>(candidate, kEffectTimeStep);
            effect = candidate;
            setFloat(effect, kTimeStep, timeStep);
            setString(effect, kRatio, ratio.c_str());
            setBool(effect, kEnable, true);
        } catch (...) {
            restore();
        }
    }

    ~ScopedLightFlow() { restore(); }

private:
    void restore() {
        if (!effect) return;
        setBool(effect, kEnable, false);
        setFloat(effect, kTimeStep, previousStep);
        setString(effect, kRatio, previousRatio);
        effect = nullptr;
    }

    void *effect = nullptr;
    float previousStep = 0;
    char previousRatio[16]{};
};

class ScopedFishEye {
public:
    explicit ScopedFishEye(void *candidate) {
        if (!captureData || !candidate) return;
        auto *metadata = read<void *>(captureData, kApsParamsHolder);
        if (!metadata) return;
        try {
            const bool on = getBool(metadata, "retro_fish_eye_enable", false);
            if (!on) return;
            setString(candidate, kFishLayerName, kFishLayerPath);
            setBool(candidate, kFishEnable, true);
            effect = candidate;
        } catch (...) {
            restore();
        }
    }

    ~ScopedFishEye() { restore(); }

private:
    void restore() {
        if (!effect) return;
        setBool(effect, kFishEnable, false);
        effect = nullptr;
    }

    void *effect = nullptr;
};

class ScopedSoftFocus {
public:
    explicit ScopedSoftFocus(void *candidate) {
        if (!captureData || !candidate) return;
        auto *metadata = read<void *>(captureData, kApsParamsHolder);
        if (!metadata) return;
        try {
            const float intensity = getStep(metadata, "retro_filter_intensity", 0.0f);
            if (!std::isfinite(intensity) || std::fabs(intensity) <= 1e-5f) return;
            previousEnabled = read<uint8_t>(candidate, kEffectSoftEnabled) != 0;
            previousThresh = read<float>(candidate, kEffectSoftThresh);
            effect = candidate;
            // Mirror setMesheFilterParam v2: threshold is intensity / 100.
            setBool(effect, kSoftEnable, true);
            setFloat(effect, kSoftThresh, intensity / 100.0f);
        } catch (...) {
            restore();
        }
    }

    ~ScopedSoftFocus() { restore(); }

private:
    void restore() {
        if (!effect) return;
        setBool(effect, kSoftEnable, previousEnabled);
        setFloat(effect, kSoftThresh, previousThresh);
        effect = nullptr;
    }

    void *effect = nullptr;
    bool previousEnabled = false;
    float previousThresh = 0;
};

int process(void *data, int mode) {
    struct RestoreCapture {
        void *previous = captureData;
        ~RestoreCapture() { captureData = previous; }
    } scope;
    captureData = ready.load(std::memory_order_acquire) ? data : nullptr;
    return originalProcess(data, mode);
}

int renderHost(void *core, void *effect, const void *in, unsigned count, const void *out,
               const void *params, int flags) {
    const ScopedLightFlow flow(effect, params);
    const ScopedFishEye fish(effect);
    const ScopedSoftFocus soft(effect);
    return originalHost(core, effect, in, count, out, params, flags);
}

int renderHdrHost(void *core, void *effect, const void *in, unsigned count, const void *out,
                  const void *params, const void *hdr, int flags) {
    const ScopedLightFlow flow(effect, params);
    const ScopedFishEye fish(effect);
    const ScopedSoftFocus soft(effect);
    return originalHdrHost(core, effect, in, count, out, params, hdr, flags);
}

template <size_t N>
bool matchesBuildId(const dl_phdr_info &image, const char (&id)[N]) {
    for (int i = 0; i < image.dlpi_phnum; ++i) {
        const auto &header = image.dlpi_phdr[i];
        if (header.p_type != PT_NOTE) continue;
        auto *note = reinterpret_cast<const char *>(image.dlpi_addr + header.p_vaddr);
        size_t remaining = header.p_filesz;
        while (remaining >= sizeof(ElfW(Nhdr))) {
            const auto fields = read<ElfW(Nhdr)>(note, 0);
            const size_t nameSize = (static_cast<size_t>(fields.n_namesz) + 3) & ~size_t{3};
            const size_t descSize = (static_cast<size_t>(fields.n_descsz) + 3) & ~size_t{3};
            const size_t entrySize = sizeof(fields) + nameSize + descSize;
            if (entrySize > remaining) break;
            const auto *name = note + sizeof(fields);
            const auto *desc = name + nameSize;
            if (fields.n_type == NT_GNU_BUILD_ID && fields.n_namesz == 4
                    && fields.n_descsz == N - 1 && std::memcmp(name, "GNU", 4) == 0
                    && std::memcmp(desc, id, N - 1) == 0) return true;
            note += entrySize;
            remaining -= entrySize;
        }
    }
    return false;
}

struct Libraries {
    uintptr_t apsInterface = 0;
    uintptr_t apsProcess = 0;
    uintptr_t meishe = 0;
};

int findLibraries(dl_phdr_info *image, size_t, void *context) {
    if (!image->dlpi_name) return 0;
    const char *name = fileName(image->dlpi_name);
    auto &libraries = *static_cast<Libraries *>(context);
    if (std::strcmp(name, kAlgoInterface) == 0 && matchesBuildId(*image,
            "\xa4\xdc\x36\x86\xe5\xda\x9c\x0b\xb8\x9b\x8f\x3b\xea\x57\x50\xaf")) {
        libraries.apsInterface = image->dlpi_addr;
    }
    if (std::strcmp(name, kAlgoProcess) == 0 && matchesBuildId(*image,
            "\x60\xc7\x58\x62\xe8\xe4\x80\xce\xc8\x2e\x36\x2b\x44\x99\x10\x34")) {
        libraries.apsProcess = image->dlpi_addr;
    }
    if (std::strcmp(name, kMeishe) == 0 && matchesBuildId(*image,
            "\x16\xce\xe9\xaf\x61\x64\x61\x2a\xc1\xc1\x39\xbc\x3a\xb9\x95\xf4\x57\x6e\xaa\x97")) {
        libraries.meishe = image->dlpi_addr;
    }
    return 0;
}

template <class Fn>
bool installAt(HookFunction hook, uintptr_t address, const char *name, Fn replacement, Fn &original) {
    const int result = hook(reinterpret_cast<void *>(address), reinterpret_cast<void *>(replacement),
                            reinterpret_cast<void **>(&original));
    if (result != 0) __android_log_print(ANDROID_LOG_ERROR, kTag, "%s hook failed (%d)", name, result);
    return result == 0;
}

}  // namespace

void onLibraryLoadedForPopLightFlow(HookFunction hook, const char *name) {
    if (!hook || installStarted.load()) return;
    if (name) {
        const char *library = fileName(name);
        if (std::strcmp(library, kAlgoInterface) != 0 && std::strcmp(library, kAlgoProcess) != 0
                && std::strcmp(library, kMeishe) != 0) return;
    }
    Libraries libraries;
    dl_iterate_phdr(findLibraries, &libraries);
    if (!libraries.apsInterface || !libraries.apsProcess || !libraries.meishe
            || installStarted.exchange(true)) return;

    getStep = reinterpret_cast<GetStep>(libraries.apsInterface + 0x154b394);
    getBool = reinterpret_cast<GetBool>(libraries.apsInterface + 0x15415a0);
    // Use the provider entry point, since the import PLT stub is not a BTI call target.
    getScale = reinterpret_cast<GetScale>(libraries.apsProcess + 0x295eec);
    setBool = reinterpret_cast<SetBool>(libraries.meishe + 0x761900);
    setFloat = reinterpret_cast<SetFloat>(libraries.meishe + 0x760a90);
    setString = reinterpret_cast<SetString>(libraries.meishe + 0x762264);

    const bool installed = installAt(hook, libraries.meishe + 0x75efe4, "MsDoRenderHostBuffer", renderHost, originalHost)
            && installAt(hook, libraries.meishe + 0x75fdf4, "MsDoRenderHDRHostBuffer", renderHdrHost, originalHdrHost)
            && installAt(hook, libraries.apsInterface + 0x1a5cf2c, "doFilterProcess", process, originalProcess);
    ready.store(installed, std::memory_order_release);
    if (installed) __android_log_print(ANDROID_LOG_INFO, kTag, "APS v1 LightFlow parameters enabled");
}
