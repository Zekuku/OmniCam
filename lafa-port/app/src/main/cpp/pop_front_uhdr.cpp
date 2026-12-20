#include <android/log.h>
#include <atomic>
#include <charconv>
#include <cstdint>
#include <cstring>
#include <link.h>
#include <string>
#include <utility>
#include <vector>

#include "native_hooks.h"
#include "pop_front_uhdr_graph.h"

namespace {

constexpr char kTag[] = "PopFrontUhdr";
constexpr size_t kParamsOffset = 0x8110;
constexpr uintptr_t kCallerReturn = 0x6706bc;
constexpr uintptr_t kIpeImplOffset = 0x65c9b8;
constexpr uintptr_t kGetIpeFormatOffset = 0x27da3c;
constexpr uintptr_t kGetIpeFormatReturn = 0x66eb40;
constexpr uintptr_t kFrontPipelinesOffset = 0x22c57a0;
constexpr uintptr_t kBasicToneProcessOffset = 0x1fe1110;
constexpr uintptr_t kGetLmtParamsOffset = 0x1fdf974;
constexpr char kOrderedHdr[] = "omnicam_front_pop_hdr_after_ipe";
// OfflineCameraClient maps this vendor P010 ID to HAL format 0x36.
constexpr uint32_t kVendorP010 = 0x7fa30c0a;

struct OfflineBufferInfos {
    uint32_t inputFormat;
    uint32_t inputWidth;
    uint32_t inputHeight;
    uint32_t inputInfo[2];
    uint32_t outputFormat;
    uint32_t outputWidth;
    uint32_t outputHeight;
    uint32_t outputInfo[2];
};
static_assert(sizeof(OfflineBufferInfos) == 40);
static_assert(offsetof(OfflineBufferInfos, outputHeight) == 0x1c);

using ProcessIpe = int (*)(void *, OfflineBufferInfos);
using GetParam = std::string (*)(void *, std::string);
using SetParam = void (*)(void *, std::string, std::string);
using GetIpeFormat = int (*)(void *, const std::string &, int);
using UpdatePipelines = int (*)(void *, void *, void *, int &);
using BasicToneProcess = int (*)(void *, void *, int, const std::vector<std::string> &, int);
using GetLmtParams = void (*)(void *, void *, int);
ProcessIpe originalProcess;
GetParam getParam;
SetParam setParam;
GetIpeFormat originalGetIpeFormat;
UpdatePipelines originalUpdatePipelines;
BasicToneProcess originalBasicToneProcess;
GetLmtParams originalGetLmtParams;
const void *paramsVtable;
uintptr_t algoBase;
std::atomic<bool> installed{false};
std::atomic<bool> formatReady{false};
std::atomic<bool> graphInstalled{false};
std::atomic<bool> fullLmtReady{false};
thread_local void *fullLmtData;

void *requestParams(void *data) {
    if (!data) return nullptr;
    void *params = nullptr;
    std::memcpy(&params, static_cast<const char *>(data) + kParamsOffset, sizeof(params));
    if (!params) return nullptr;
    const void *vtable = nullptr;
    std::memcpy(&vtable, params, sizeof(vtable));
    return vtable == paramsVtable ? params : nullptr;
}

bool frontPopUhdr(void *params) {
    if (!params) return false;
    try {
        return getParam(params, "retro_camera_mode") == "true" &&
               getParam(params, "logic_camera_id") == "1" &&
               getParam(params, "ultra_hdr_enable") == "1" &&
               getParam(params, "crop_width") == "4096" &&
               getParam(params, "crop_height") == "3072";
    } catch (...) {
        return false;
    }
}

bool orderedHdr(void *params) {
    try {
        return params && getParam(params, kOrderedHdr) == "1";
    } catch (...) {
        return false;
    }
}

bool adjustedPalette(void *params) {
    constexpr const char *keys[] = {"master_mode_cold_warm", "master_mode_cyan_magenta",
                                    "master_mode_saturation", "master_mode_contrast"};
    try {
        bool adjusted = false;
        for (const char *key : keys) {
            const auto value = getParam(params, key);
            if (value.empty()) continue;
            int axis = 0;
            const auto end = value.data() + value.size();
            const auto parsed = std::from_chars(value.data(), end, axis);
            if (parsed.ec != std::errc{} || parsed.ptr != end || axis < -100 || axis > 100) return false;
            adjusted |= axis != 0;
        }
        return adjusted;
    } catch (...) {
        return false;
    }
}

void getLmtParams(void *values, void *data, int stage) {
    originalGetLmtParams(values, data, stage);
    if (stage != 0 || !values || !data || fullLmtData != data) return;

    // Keep APS's LMT parameters and color-space flags. For the added full-size
    // step, enable tuning only if APS parsed a valid non-neutral slider value.
    auto *bytes = static_cast<uint8_t *>(values);
    int32_t axes[4];
    std::memcpy(axes, bytes + 0x1c, sizeof axes);
    bool adjusted = false;
    for (const int axis : axes) {
        if (axis < -100 || axis > 100) return;
        adjusted |= axis != 0;
    }
    if (adjusted) bytes[0x41] = 1;
}

int basicToneProcess(void *tone, void *data, int stage, const std::vector<std::string> &steps, int flags) {
    if (fullLmtReady.load() && stage == 0 && steps.size() == 1 && steps.front() == "odt") {
        auto *params = requestParams(data);
        if (orderedHdr(params) && adjustedPalette(params)) {
            // Use the vendor's normal LMT-before-ODT ordering on the full frame.
            const std::vector<std::string> withLmt{"lmt", "odt"};
            struct RestoreData {
                void *previous;
                ~RestoreData() { fullLmtData = previous; }
            } restore{std::exchange(fullLmtData, data)};
            return originalBasicToneProcess(tone, data, stage, withLmt, flags);
        }
    }
    return originalBasicToneProcess(tone, data, stage, steps, flags);
}

bool p010(uint32_t format) { return format == 0x36 || format == kVendorP010; }

int getIpeFormat(void *params, const std::string &key, int inputFormat) {
    const auto caller = reinterpret_cast<uintptr_t>(
        __builtin_extract_return_addr(__builtin_return_address(0)));
    if (caller == algoBase + kGetIpeFormatReturn && key == "ipe_output_buffer_format" &&
        p010(inputFormat) && orderedHdr(params)) {
        // The following vendor HDR stage requires P010. Keep the input's native
        // format and let APS allocate, configure and post-convert its own buffer.
        return inputFormat;
    }
    return originalGetIpeFormat(params, key, inputFormat);
}

int updatePipelines(void *decision, void *data, void *entries, int &count) {
    const int result = originalUpdatePipelines(decision, data, entries, count);
    if (result != 0) return result;
    auto *params = requestParams(data);
    if (!frontPopUhdr(params)) return result;
    try {
        const auto live = getParam(params, "livephoto_enable");
        if (!live.empty() && live != "0" && live != "false") return result;
        const auto plan = pop_front_uhdr::PipelineGraph(entries, count).orderHdrLast();
        if (plan) {
            setParam(params, kOrderedHdr, "1");
            plan.apply();
        }
    } catch (...) {
        // Keep the original graph when a request cannot be updated.
    }
    return result;
}

int processIpe(void *data, OfflineBufferInfos info) {
    const auto caller = reinterpret_cast<uintptr_t>(
        __builtin_extract_return_addr(__builtin_return_address(0)));
    if (data && caller == algoBase + kCallerReturn &&
        info.inputWidth == 3072 && info.inputHeight == 4096 &&
        info.outputWidth == 3072 && info.outputHeight == 2304 &&
        frontPopUhdr(requestParams(data))) {
        // This descriptor is private to the current call. APS consumes the same
        // output dimensions for allocation and offline stream configuration.
        if (p010(info.inputFormat) &&
            (info.outputFormat == 0x11 || info.outputFormat == 0x23 ||
             (p010(info.outputFormat) && orderedHdr(requestParams(data))))) {
            info.outputHeight = info.inputHeight;
        } else {
            __android_log_print(ANDROID_LOG_WARN, kTag, "SKIP offline formats %x -> %x",
                                info.inputFormat, info.outputFormat);
        }
    }
    return originalProcess(data, info);
}

// APS is loaded in the camera namespace. The load callback handle need
// not support symbol lookup from this module.
struct ApsImage {
    const char *name;
    const char *buildId;
    uintptr_t base = 0;
};

int findAps424(dl_phdr_info *image, size_t, void *result) {
    auto &target = *static_cast<ApsImage *>(result);
    if (!image->dlpi_name) return 0;
    const char *slash = std::strrchr(image->dlpi_name, '/');
    if (std::strcmp(slash ? slash + 1 : image->dlpi_name, target.name) != 0) return 0;
    for (int i = 0; i < image->dlpi_phnum; ++i) {
        const auto &header = image->dlpi_phdr[i];
        if (header.p_type != PT_NOTE) continue;
        auto *note = reinterpret_cast<const char *>(image->dlpi_addr + header.p_vaddr);
        size_t remaining = header.p_filesz;
        while (remaining >= sizeof(ElfW(Nhdr))) {
            ElfW(Nhdr) fields;
            std::memcpy(&fields, note, sizeof(fields));
            const size_t nameSize = (size_t(fields.n_namesz) + 3) & ~size_t{3};
            const size_t descSize = (size_t(fields.n_descsz) + 3) & ~size_t{3};
            const size_t entrySize = sizeof(fields) + nameSize + descSize;
            if (entrySize > remaining) break;
            const char *name = note + sizeof(fields);
            if (fields.n_type == NT_GNU_BUILD_ID && fields.n_namesz == 4 &&
                fields.n_descsz == 16 && std::memcmp(name, "GNU", 4) == 0 &&
                std::memcmp(name + nameSize, target.buildId, 16) == 0) {
                target.base = image->dlpi_addr;
                return 1;
            }
            note += entrySize;
            remaining -= entrySize;
        }
    }
    return 0;
}

void installProcessHooks(HookFunction hook) {
    if (installed.load()) return;
    ApsImage process{"libAlgoProcess.so",
                     "\x60\xc7\x58\x62\xe8\xe4\x80\xce\xc8\x2e\x36\x2b\x44\x99\x10\x34"};
    dl_iterate_phdr(findAps424, &process);
    const auto base = process.base;
    if (!base || installed.exchange(true)) return;
    const auto word = [base](uintptr_t offset) {
        uint32_t value;
        std::memcpy(&value, reinterpret_cast<const void *>(base + offset), sizeof(value));
        return value;
    };
    if (word(kIpeImplOffset) != 0xd503233f || word(0x6706b4) != 0x291323ea ||
        word(0x6706b8) != 0x9401b3ba || word(0x65e164) != 0x29436b79) {
        hookProbe("PopFrontUhdr: SKIP offline geometry instruction mismatch");
        return;
    }
    algoBase = base;
    paramsVtable = reinterpret_cast<const void *>(base + 0x6e20b8 + 2 * sizeof(void *));
    getParam = reinterpret_cast<GetParam>(base + 0x2213e0);
    setParam = reinterpret_cast<SetParam>(base + 0x22131c);
    if (hook(reinterpret_cast<void *>(base + kIpeImplOffset), reinterpret_cast<void *>(processIpe),
             reinterpret_cast<void **>(&originalProcess)) == 0) {
        hookProbe("PopFrontUhdr: offline geometry hook installed");
    } else {
        hookProbe("PopFrontUhdr: SKIP offline geometry hook failed");
        return;
    }
    if (word(kGetIpeFormatOffset) == 0xd503233f && word(kGetIpeFormatReturn - 4) == 0x97f03bc0 &&
        hook(reinterpret_cast<void *>(base + kGetIpeFormatOffset),
             reinterpret_cast<void *>(getIpeFormat), reinterpret_cast<void **>(&originalGetIpeFormat)) == 0) {
        formatReady.store(true);
    } else {
        hookProbe("PopFrontUhdr: SKIP IPE format reader");
    }
}

}  // namespace

void installPopFrontUhdr(HookFunction hook) {
    if (!hook) return;
    installProcessHooks(hook);
    if (!formatReady.load() || graphInstalled.load()) return;
    ApsImage interface{"libAlgoInterface.so",
                       "\xa4\xdc\x36\x86\xe5\xda\x9c\x0b\xb8\x9b\x8f\x3b\xea\x57\x50\xaf"};
    dl_iterate_phdr(findAps424, &interface);
    if (!interface.base || graphInstalled.exchange(true)) return;
    uint32_t instruction;
    std::memcpy(&instruction, reinterpret_cast<const void *>(interface.base + kFrontPipelinesOffset),
                sizeof(instruction));
    if (instruction != 0xd503233f ||
        hook(reinterpret_cast<void *>(interface.base + kFrontPipelinesOffset),
             reinterpret_cast<void *>(updatePipelines), reinterpret_cast<void **>(&originalUpdatePipelines)) != 0) {
        hookProbe("PopFrontUhdr: SKIP front graph hook");
    } else {
        hookProbe("PopFrontUhdr: front graph hook installed");
        uint32_t processEntry;
        uint32_t lmtEntry;
        std::memcpy(&processEntry, reinterpret_cast<const void *>(interface.base + kBasicToneProcessOffset),
                    sizeof(processEntry));
        std::memcpy(&lmtEntry, reinterpret_cast<const void *>(interface.base + kGetLmtParamsOffset), sizeof(lmtEntry));
        if (processEntry == 0xd503233f && lmtEntry == 0xd503233f &&
            hook(reinterpret_cast<void *>(interface.base + kGetLmtParamsOffset),
                 reinterpret_cast<void *>(getLmtParams), reinterpret_cast<void **>(&originalGetLmtParams)) == 0 &&
            hook(reinterpret_cast<void *>(interface.base + kBasicToneProcessOffset),
                 reinterpret_cast<void *>(basicToneProcess),
                 reinterpret_cast<void **>(&originalBasicToneProcess)) == 0) {
            fullLmtReady.store(true);
        } else {
            hookProbe("PopFrontUhdr: SKIP full-size LMT hooks");
        }
    }
}
