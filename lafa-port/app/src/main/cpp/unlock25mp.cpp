// Normal-photo 25MP, native half (switch and config generation: Unlock25mp.java).
//
// 25MP is not a mode: with "超清优先" on, the decision tree node ALGO_HR_REAR_50M in
// /odm/etc/camera/config/oplus_camera_preview_decision_config.json decides whether the shot is
// stored at 5888x4416 or falls back to 4096x3072. While the marker file "enabled" exists, reads of
// that path are served from the relaxed copy under files/jiege/unlock25mp, which the Java half
// regenerates from the current stock file with the user's ISO / shutter ceilings.
//
// Only this process is redirected, so nothing on /odm changes and switching off restores stock
// behaviour. The file is read when the camera algorithms initialise, so a change applies after the
// camera process restarts.
//
// Runs inside the path hooks: no libc stat/access/open here (the hooks would call back in), only
// raw syscalls.
#include <cstddef>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/syscall.h>
#include <unistd.h>

#include "native_hooks.h"

namespace {

constexpr char kOdmConfig[] = "/odm/etc/camera/config/";
constexpr char kRoot[] = "/data/user/0/com.oplus.camera/files/jiege/unlock25mp/";
constexpr char kMarker[] = "/data/user/0/com.oplus.camera/files/jiege/unlock25mp/enabled";
// The capture decision table read by libAlgoInterface through plain open(). The lafa per-lens
// configs (lafamain/lafawide/lafatele) are not redirected: there is no 25M node in them.
constexpr const char *kNames[] = {
    "oplus_camera_preview_decision_config.json",
};

bool readable(const char *path) {
    return syscall(SYS_faccessat, AT_FDCWD, path, R_OK, 0) == 0;
}

}  // namespace

const char *unlock25mpRemapPath(const char *path, char *buf, size_t n) {
    constexpr size_t prefix = sizeof(kOdmConfig) - 1;
    // Reads arrive as an absolute ODM path (measured 2026-11-30: the first decision-config read of
    // every camera process comes through openat with this path); a bare basename is accepted too.
    const bool absolute = std::strncmp(path, kOdmConfig, prefix) == 0;
    const char *name = absolute ? path + prefix : path;
    bool known = false;
    for (const char *candidate : kNames) {
        if (std::strcmp(name, candidate) == 0) {
            known = true;
            break;
        }
    }
    if (!known || !readable(kMarker)) return nullptr;
    std::snprintf(buf, n, "%s%s", kRoot, name);
    return readable(buf) ? buf : nullptr;
}
