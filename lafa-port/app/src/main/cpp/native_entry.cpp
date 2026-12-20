// LSPosed native module entry; hooks only camera processes (listed in assets/native_init).
#include <android/log.h>
#include <atomic>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <mutex>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <unistd.h>

#include "native_hooks.h"
#include "capture_dump.h"

bool isLafaModel() {
    static const bool lafa = [] {
        char value[PROP_VALUE_MAX] = {};
        if (__system_property_get("ro.product.model", value) > 0 && std::strcmp(value, "RMX5200") == 0) return true;
        value[0] = '\0';
        __system_property_get("ro.product.device", value);
        return std::strcmp(value, "RE6030L1") == 0;
    }();
    return lafa;
}

namespace {

// Logcat's main ring buffer is only 256 KiB on this ROM and the camera fills it within seconds, so a
// test that looks for a startup line a minute later sees nothing. Rounds 66-68 concluded from that
// "the native hook never ran" while the hook was installed all along (11-09: the patched prologue of
// MsRenderHDRTexture was still in /proc/<pid>/mem). Every probe line therefore also goes to a file
// in the camera's own data dir, which survives as long as the process does.
constexpr const char *kProbeFile = "/data/user/0/com.oplus.camera/files/jiege/native_probe.log";

struct NativeApiEntries {
    uint32_t version;
    HookFunction hook;
    int (*unhook)(void *);
};

using LibraryLoadedCallback = void (*)(const char *name, void *handle);

HookFunction installHook;
std::atomic<bool> popLightFlowEnabled{false};

void onLibraryLoaded(const char *name, void *handle) {
    if (!name) return;  // dlopen(NULL) hands back the main program
    // Round 69: every library name, so "did libmsnativefilter.so ever reach the callback" is a
    // question a log file can answer instead of a guess.
    static std::atomic<int> seen{0};
    int index = seen.fetch_add(1);
    if (index < 600) {
        char line[192];
        std::snprintf(line, sizeof line, "lib %d: %s", index, name);
        hookProbe(line);
    }
    if (isLafaModel()) {
        if (popLightFlowEnabled.load()) onLibraryLoadedForPopLightFlow(installHook, name);
        if (std::strstr(name, "libAlgoProcess.so") || std::strstr(name, "libAlgoInterface.so"))
            installPopFrontUhdr(installHook);
        onLibraryLoadedForSoftLight(installHook, name, handle);
        onLibraryLoadedForNatural(installHook, name, handle);
        onLibraryLoadedForNaturalToning(installHook, name, handle);
        onLibraryLoadedForNaturalPhotoDetail(installHook, name, handle);
        installMasterTreeProbe(installHook, name, handle);
        return;
    }
    onLibraryLoadedForCaptureDump(installHook, name, handle);
    onLibraryLoadedForNatural(installHook, name, handle);
    onLibraryLoadedForGr(installHook, name, handle);
    onLibraryLoadedForSoftLight(installHook, name, handle);
    onLibraryLoadedForLutSlots(installHook, name, handle);
}

// The library is also loaded in system_server and the gallery (release license check). Patching libc
// there races threads already inside it, so the hooks are installed only in camera processes.
bool inCameraProcess() {
    char name[128] = {};
    int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t n = read(fd, name, sizeof(name) - 1);
    close(fd);
    if (n <= 0) return false;
    static constexpr char kCamera[] = "com.oplus.camera";
    size_t len = sizeof(kCamera) - 1;
    return std::strncmp(name, kCamera, len) == 0 && (name[len] == '\0' || name[len] == ':');
}

}  // namespace

// Native-side diagnostics: logcat under the feature tag plus a file in the camera's data dir.
void hookProbe(const char *text) {
    __android_log_print(ANDROID_LOG_INFO, "MuseSoftLight", "%s", text);
    static std::mutex lock;
    static bool checked = false;
    static int written = 0;
    std::lock_guard<std::mutex> guard(lock);
    if (!checked) {
        checked = true;
        struct stat st {};
        if (stat(kProbeFile, &st) == 0 && st.st_size > 512 * 1024) unlink(kProbeFile);
    }
    if (written > 4000) return;  // per-process cap; heartbeats stay far below it
    int fd = open(kProbeFile, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (fd < 0) return;
    timespec now {};
    clock_gettime(CLOCK_MONOTONIC, &now);
    char line[512];
    int n = std::snprintf(line, sizeof line, "%d %ld.%03ld %s\n", int(getpid()), long(now.tv_sec),
                          long(now.tv_nsec / 1000000), text);
    if (n > 0) {
        size_t len = size_t(n);
        if (len >= sizeof line) len = sizeof line - 1;
        ssize_t unused = write(fd, line, len);
        (void)unused;
    }
    close(fd);
    written++;
}

void hookExport(HookFunction hook, void *handle, const char *symbol, void *replacement,
                void **backup, const char *tag) {
    void *address = dlsym(handle, symbol);
    if (!address || !hook || hook(address, replacement, backup) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, tag, "native hook failed: %s", symbol);
        char line[256];
        std::snprintf(line, sizeof line, "hook FAILED: %s", symbol);
        hookProbe(line);
        return;
    }
    char line[256];
    std::snprintf(line, sizeof line, "hook ok: %s @%p", symbol, address);
    hookProbe(line);
}

extern "C" __attribute__((visibility("default"), used))
jint JNI_OnLoad(JavaVM *, void *) {
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_NaturalMode_installPhotoDetail(JNIEnv *, jclass) {
    if (isLafaModel() && installHook) installNaturalPhotoDetail(installHook);
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_NaturalMode_setPhotoDetail(JNIEnv *, jclass, jboolean tele, jint soften) {
    if (isLafaModel() && installHook) setNaturalPhotoDetail(tele, soften);
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_NaturalMode_installToningHooks(JNIEnv *, jclass, jboolean sunset, jboolean ldr) {
    if (isLafaModel() && installHook) installNaturalToning(installHook, sunset, ldr);
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_NaturalMode_setToningOff(JNIEnv *, jclass, jboolean sunset, jboolean ldr) {
    if (isLafaModel() && installHook) setNaturalToningOff(sunset, ldr);
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_ModuleEntry_enablePopLightFlowCapture(JNIEnv *, jclass) {
    if (!isLafaModel() || !installHook) return;
    popLightFlowEnabled.store(true);
    onLibraryLoadedForPopLightFlow(installHook, nullptr);
}

extern "C" __attribute__((visibility("default"), used))
LibraryLoadedCallback native_init(const NativeApiEntries *entries) {
    char line[160];
    std::snprintf(line, sizeof line, "native_init called (camera process %d, lafa %d)",
                  int(inCameraProcess()), int(isLafaModel()));
    hookProbe(line);
    if (!inCameraProcess()) return nullptr;
    installHook = entries->hook;
    if (isLafaModel()) {
        // LAFA uses its own native features without the PMA110 hooks.
        installNaturalPathRemap(installHook);
        // libAlgoProcess may already be in memory when the module initialises (the camera touches
        // APS during Application start); the load callback would never fire for it then, and both
        // the APS config patches and the decrypt dump silently stop working. Hook it directly.
        if (void *loaded = dlopen("libAlgoProcess.so", RTLD_NOLOAD | RTLD_NOW)) {
            onLibraryLoadedForNatural(installHook, "libAlgoProcess.so", loaded);
            installPopFrontUhdr(installHook);
            installMasterTreeProbe(installHook, "libAlgoProcess.so", loaded);
            dlclose(loaded);
        }
        // Same for libAlgoInterface: the decision tree is parsed during camera start-up, so the
        // load callback can already have fired for it.
        if (void *loaded = dlopen("libAlgoInterface.so", RTLD_NOLOAD | RTLD_NOW)) {
            installPopFrontUhdr(installHook);
            onLibraryLoadedForNatural(installHook, "libAlgoInterface.so", loaded);
            installMasterTreeProbe(installHook, "libAlgoInterface.so", loaded);
            dlclose(loaded);
        }
        installCrashTrace();
        __android_log_print(ANDROID_LOG_INFO, "NativeEntry", "lafa: natural remap + soft light callbacks");
        hookProbe("lafa: natural remap + soft light callbacks");
        return onLibraryLoaded;
    }
    installPopPathRemap(installHook);
    return onLibraryLoaded;
}
