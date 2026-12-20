// RMX5200 photo toning. Use the vendor's own skip conditions for sunset saturation and LDR.
#include <atomic>
#include <cstring>
#include <dlfcn.h>
#include <mutex>

#include "native_hooks.h"

namespace {
constexpr char kTag[] = "NaturalToning";
constexpr char kLibrary[] = "libOPAlgoCamHybridRaw.so";
constexpr char kClassifier[] =
    "_ZN18TmcSunsetDetection11CheckSunsetERKN9framework3ocl8CLBufferERS2_iiR17HybridRawMetadataifPhS8_RfRbS9_";
constexpr char kGetProperty[] = "_ZN12DumpSwitches11dumpGetPropEPKc";
constexpr char kSunsetProperty[] = "persist.camera.hybridraw.SunsetEnhance";
constexpr char kLdrProperty[] = "persist.camera.hybridraw.LDR";
constexpr unsigned kSunset = 1;
constexpr unsigned kLdr = 2;

using CheckSunset = int (*)(void *, const void *, void *, int, int, void *, int, float,
                            unsigned char *, unsigned char *, float &, bool &, float &);
using GetProperty = bool (*)(void *, const char *);
CheckSunset originalCheckSunset;
GetProperty originalGetProperty;
std::atomic<unsigned> armed{0};
std::atomic<unsigned> requested{0};
std::atomic<bool> classifierInstalled{false};
std::atomic<bool> propertyInstalled{false};
std::once_flag installOnce;

bool sunsetOff() {
    return (requested.load(std::memory_order_relaxed) & kSunset) != 0
        && classifierInstalled.load(std::memory_order_acquire)
        && propertyInstalled.load(std::memory_order_acquire);
}

int checkSunset(void *self, const void *source, void *output, int width, int height,
                void *metadata, int mode, float ratio, unsigned char *mask, unsigned char *curve,
                float &score, bool &isSunset, float &maxValue) {
    int result = originalCheckSunset(self, source, output, width, height, metadata, mode, ratio,
                                     mask, curve, score, isSunset, maxValue);
    if (result == 0 && sunsetOff()) isSunset = false;
    return result;
}

bool getProperty(void *self, const char *name) {
    // CvTmcMain keeps its main tone mapping and skips only the corresponding extra pass.
    if (sunsetOff() && name && std::strcmp(name, kSunsetProperty) == 0) return true;
    if ((requested.load(std::memory_order_relaxed) & kLdr) != 0
            && name && std::strcmp(name, kLdrProperty) == 0) return true;
    return originalGetProperty(self, name);
}
}  // namespace

void onLibraryLoadedForNaturalToning(HookFunction hook, const char *name, void *handle) {
    unsigned options = armed.load(std::memory_order_relaxed);
    if (options == 0 || !name || !handle) return;
    const char *basename = std::strrchr(name, '/');
    if (std::strcmp(basename ? basename + 1 : name, kLibrary) != 0) return;
    if (!dlsym(handle, kGetProperty)) return;
    bool classifierAvailable = (options & kSunset) != 0 && dlsym(handle, kClassifier);
    if (!classifierAvailable && (options & kLdr) == 0) return;
    std::call_once(installOnce, [&] {
        if (classifierAvailable) {
            hookExport(hook, handle, kClassifier, reinterpret_cast<void *>(checkSunset),
                       reinterpret_cast<void **>(&originalCheckSunset), kTag);
            classifierInstalled.store(originalCheckSunset != nullptr, std::memory_order_release);
        }
        hookExport(hook, handle, kGetProperty, reinterpret_cast<void *>(getProperty),
                   reinterpret_cast<void **>(&originalGetProperty), kTag);
        propertyInstalled.store(originalGetProperty != nullptr, std::memory_order_release);
    });
}

void installNaturalToning(HookFunction hook, bool sunset, bool ldr) {
    armed.store((sunset ? kSunset : 0) | (ldr ? kLdr : 0), std::memory_order_relaxed);
    // The camera can load HybridRaw before the Java side has read the setting.
    if (void *handle = dlopen(kLibrary, RTLD_NOW | RTLD_NOLOAD)) {
        onLibraryLoadedForNaturalToning(hook, kLibrary, handle);
        dlclose(handle);
    }
}

void setNaturalToningOff(bool sunset, bool ldr) {
    requested.store((sunset ? kSunset : 0) | (ldr ? kLdr : 0), std::memory_order_relaxed);
}
