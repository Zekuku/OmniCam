// Master mode Ultra HDR: read the native decision result, and (marker) append the two HDR nodes to
// the algorithm list the capture pipeline is about to build.
//
// What the reverse engineering established (artifacts/master-mode-reverse/master-mode.md §3.9):
//  * decisionResult_info_t keeps the algorithm names as a std::vector<std::string> at +0x8: both
//    ApsPreviewDecision::debugApsAlgoFlag(result&) and
//    ApsPreviewDecisionTree::updateArrParamByMap(SingleAlgoLevel const&, ..., result&, ...) write
//    that vector there (0x18-byte elements, libc++ string layout).
//  * ApsPreviewDecisionTree::setResultInfoToJsonObject serialises it as /resultParams/apsAlgoFlag,
//    which is what the app logs as "NaturalMode: decision ... algos=[...]".
//  * APSCaptureManager::doProcessImages(vector<params_key_value_t> const&, vector<image_info_t> const&,
//    vector<string> const& algos, slogan_info_v&, bool) prints "found algo: 87: [...]" and builds
//    the capture pipeline from that list.
//  * professional resolves to ALGO_OFFLINE_MFNR, and the singleAlgo chain never appends
//    SINGLE_ALGO_FB_HDR_CONVERT (87) / SINGLE_ALGO_HDR_TRANSFROM (84) for it, so the saved JPEG has
//    no gain map.
//
// Everything here is marker gated: without files/jiege/master_tree the hooks only read and log.
#include <android/log.h>
#include <atomic>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <string>
#include <unistd.h>
#include <vector>

#include "native_hooks.h"

namespace {

constexpr char kTag[] = "MasterTree";
constexpr char kInjectMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_tree";

constexpr const char *kLibInterface = "libAlgoInterface.so";
constexpr const char *kLibProcess = "libAlgoProcess.so";

// decisionResult_info_t: std::vector<std::string> at +0x8 (element size 0x18).
constexpr size_t kAlgoVector = 0x8;
constexpr size_t kStringSize = 0x18;

// params_key_value_t is a pair of std::string (48 bytes; measured: first element is
// {"capture_algo_list", <120-byte string>}), so the capture params can be edited here.
// Measured: with either of these the capture is written as 37,748,959 B of raw data instead of a
// JPEG (the app's final bitmap / hardware JPEG step fails), and the HDR node still sees a non-P010
// buffer. Kept for the next round, off by default.
constexpr char kTenBitMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_10bit";
constexpr char kUhdrParamMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_uhdrparam";
constexpr char kUhdrParamKey[] = "com.oplus.mfnr.10bit.uhdr.support";

struct Param {
    std::string key;
    std::string value;
};

// Sets (or adds) one param; returns true when the value changed.
bool setParam(std::vector<Param> &params, const char *key, const char *value) {
    for (Param &param : params) {
        if (param.key == key) {
            if (param.value == value) return false;
            param.value = value;
            return true;
        }
    }
    params.push_back(Param{key, value});
    return true;
}

constexpr char kFbHdrConvert[] = "aps_algo_fb_hdr_convert";    // 87
constexpr char kHdrTransform[] = "aps_algo_hdr_transform";     // 84
constexpr char kMfnr[] = "aps_algo_mfnr";                      // 74, the professional case

void logLine(const char *fmt, ...) {
    char line[1024];
    va_list args;
    va_start(args, fmt);
    std::vsnprintf(line, sizeof line, fmt, args);
    va_end(args);
    hookProbe(line);
}

// ---- the result struct's string vector -----------------------------------------------------------

size_t vectorCount(const void *vec) {
    if (!vec) return 0;
    const char *begin = *reinterpret_cast<const char *const *>(vec);
    const char *end = *(reinterpret_cast<const char *const *>(vec) + 1);
    if (!begin || !end || end < begin) return 0;
    const size_t bytes = size_t(end - begin);
    if (bytes % kStringSize != 0) return 0;  // not a vector of strings
    return bytes / kStringSize;
}

bool stringAt(const void *slot, char *out, size_t cap) {
    const unsigned char *p = static_cast<const unsigned char *>(slot);
    const char *data = nullptr;
    size_t len = 0;
    if (p[0] & 1) {  // libc++ long form: {data, size, cap}
        len = *reinterpret_cast<const size_t *>(p + 8);
        data = *reinterpret_cast<const char *const *>(p + 16);
        if (!data || len >= 512) return false;
    } else {
        len = size_t(p[0] >> 1);
        data = reinterpret_cast<const char *>(p + 1);
    }
    if (len >= cap) len = cap - 1;
    std::memcpy(out, data, len);
    out[len] = '\0';
    return true;
}

// Length of a libc++ std::string without copying it.
size_t stringLen(const void *slot) {
    const unsigned char *p = static_cast<const unsigned char *>(slot);
    if (!p) return 0;
    if (p[0] & 1) return *reinterpret_cast<const size_t *>(p + 8);
    return size_t(p[0] >> 1);
}

std::string algoList(const void *result) {
    if (!result) return std::string();
    const void *vec = static_cast<const char *>(result) + kAlgoVector;
    const size_t count = vectorCount(vec);
    if (count == 0) return std::string();
    if (count > 64) return std::string("(not a string vector)");
    const char *begin = *reinterpret_cast<const char *const *>(vec);
    std::string out;
    for (size_t i = 0; i < count; i++) {
        char name[64];
        if (!stringAt(begin + i * kStringSize, name, sizeof name)) return out + "<?>";
        if (i) out += ' ';
        out += name;
    }
    return out;
}

// The std::string key ApsPreviewDecisionTree::updateArrParamByMap uses to look the level up.
bool levelName(const void *level, char *out, size_t cap) {
    if (!level) return false;
    return stringAt(static_cast<const char *>(level) + 0x80, out, cap);
}

// ---- ApsPreviewDecisionTree::debugParams (the vendor's own debug override) -----------------------
//
// Called once per decision with the algorithm list already filled by the singleAlgo chain (measured:
// in=[aps_algo_mfnr aps_algo_cfr aps_algo_rotate_mirror aps_algo_upscale] for professional). The
// vendor's own body only rewrites that list from persist.vendor.camera.debugParam.apsAlgoFlag when
// its debug gate is on; here the two HDR nodes are inserted instead, for the master chain only, so
// photo / video / POP lists are untouched.

using DebugParamsFn = void (*)(void *, const void *, void *, const void *);
DebugParamsFn originalDebugParams;
std::atomic<int> debugParamsCalls{0};

bool hasName(const std::vector<std::string> &names, const char *name) {
    for (const std::string &entry : names) {
        if (entry == name) return true;
    }
    return false;
}

// True for the professional capture chain: the MFNR case, without the two HDR nodes.
bool masterChain(const std::vector<std::string> &names) {
    return hasName(names, kMfnr) && !hasName(names, kFbHdrConvert) && !hasName(names, kHdrTransform);
}

std::string joinNames(const std::vector<std::string> &names) {
    std::string out;
    for (size_t i = 0; i < names.size(); i++) {
        if (i) out += ' ';
        out += names[i];
    }
    return out;
}

std::vector<std::string> *algoVector(void *result) {
    if (!result) return nullptr;
    return reinterpret_cast<std::vector<std::string> *>(static_cast<char *>(result) + kAlgoVector);
}

// Photo chain is hybridraw -> oplus_segment -> basic_tone -> cfr -> 87 -> rotate -> upscale -> 84.
// The HDR transform's extension data carries ccmData + gamma tables, which BasicTone computes; the
// master chain has no basic_tone at all. Marker master_tree_bt adds it for the experiment.
constexpr char kBasicToneMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_tree_bt";
// Marker master_bt_only: the same basic_tone insertion WITHOUT the two HDR nodes (87/84). The HDR
// pair is what turned the master capture into 37 MB of raw data, so the tone layer has to be tested
// on its own. Read per decision, so the marker can be created/deleted without restarting the camera.
constexpr char kBasicToneOnlyMarker[] =
    "/data/user/0/com.oplus.camera/files/jiege/master_bt_only";

// Adds basic_tone right after mfnr: on the photo chain it sits between the RAW-producing node and
// cfr, and mfnr is the master chain's head, so +1 after it is the equivalent slot.
bool insertBasicTone(std::vector<std::string> &names) {
    if (hasName(names, "aps_algo_basic_tone")) return false;
    size_t after = 0;
    for (size_t i = 0; i < names.size(); i++) {
        if (names[i] == kMfnr) {
            after = i + 1;
            break;
        }
    }
    names.insert(names.begin() + long(after), std::string("aps_algo_basic_tone"));
    return true;
}
constexpr char kSegmentMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_tree_seg";
constexpr char kPhotoChainMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_tree_photo";

// Same order as the photo case: 87 right after cfr, 84 last.
void insertHdrNodes(std::vector<std::string> &names) {
    size_t at = names.size();
    for (size_t i = 0; i < names.size(); i++) {
        if (names[i] == "aps_algo_cfr") {
            at = i + 1;
            break;
        }
        if (names[i] == "aps_algo_rotate_mirror" && at == names.size()) at = i;
    }
    names.insert(names.begin() + long(at), std::string(kFbHdrConvert));
    names.push_back(std::string(kHdrTransform));
    if (access(kPhotoChainMarker, F_OK) == 0) {
        // Discriminator: run the exact photo-mode chain on the master capture and see whether the
        // extension data appears (i.e. whether one of hybridraw / segment / basic_tone produces it).
        static const char *kPhotoChain[] = {
            "aps_algo_hybridraw", "aps_algo_oplus_segment", "aps_algo_basic_tone", "aps_algo_cfr",
            "aps_algo_fb_hdr_convert", "aps_algo_rotate_mirror", "aps_algo_upscale",
            "aps_algo_hdr_transform"};
        names.assign(std::begin(kPhotoChain), std::end(kPhotoChain));
        return;
    }
    if (access(kBasicToneMarker, F_OK) == 0) {
        // Photo order is <head node> -> oplus_segment -> basic_tone -> cfr -> ...; for the master
        // chain the head is mfnr, so basic_tone belongs right after it (not at the very front, where
        // it would get RAW input).
        size_t after = 0;
        for (size_t i = 0; i < names.size(); i++) {
            if (names[i] == kMfnr) {
                after = i + 1;
                break;
            }
        }
        if (!hasName(names, "aps_algo_basic_tone")) {
            names.insert(names.begin() + long(after), std::string("aps_algo_basic_tone"));
        }
        if (access(kSegmentMarker, F_OK) == 0 && !hasName(names, "aps_algo_oplus_segment")) {
            names.insert(names.begin() + long(after), std::string("aps_algo_oplus_segment"));
        }
    }
}

// Compact word dump of decisionResult_info_t, once per distinct algorithm list: every non-zero
// 32-bit field as "off=val", so two decisions (master vs photo) can be diffed offline.
std::mutex dumpLock;
std::string lastDumpKey;

void dumpResultWords(void *result) {
    if (!result) return;
    std::string key = algoList(result);
    {
        std::lock_guard<std::mutex> guard(dumpLock);
        if (key == lastDumpKey) return;
        lastDumpKey = key;
    }
    const unsigned char *base = static_cast<const unsigned char *>(result);
    char line[900];
    int used = 0;
    used += std::snprintf(line + used, sizeof line - size_t(used), "result words [%s]:", key.c_str());
    for (size_t off = 0; off < 0x340; off += 4) {
        uint32_t value = 0;
        std::memcpy(&value, base + off, 4);
        if (value == 0) continue;
        if (used > int(sizeof line) - 24) {
            logLine("%s", line);
            used = std::snprintf(line, sizeof line, "result words cont:");
        }
        used += std::snprintf(line + used, sizeof line - size_t(used), " %zx=%x", off, value);
    }
    logLine("%s", line);
}

void hookedDebugParams(void *self, const void *input, void *result, const void *tag) {
    const int n = debugParamsCalls.fetch_add(1);
    const bool loud = n < 4;
    if (loud) logLine("debugParams #%d in=[%s]", n, algoList(result).c_str());
    if (originalDebugParams) originalDebugParams(self, input, result, tag);
    std::vector<std::string> *names = algoVector(result);
    if (names && masterChain(*names)) {
        if (access(kBasicToneOnlyMarker, F_OK) == 0) {
            if (insertBasicTone(*names)) {
                logLine("debugParams #%d master chain +basic_tone -> [%s]", n,
                    joinNames(*names).c_str());
            }
        } else if (access(kInjectMarker, F_OK) == 0) {
            insertHdrNodes(*names);
            // The decision runs per preview frame, so only the first few injections are logged.
            if (loud || n % 300 == 0) {
                logLine("debugParams #%d master chain -> [%s]", n, joinNames(*names).c_str());
            }
        }
    }
    if (loud) logLine("debugParams #%d out=[%s]", n, algoList(result).c_str());
    if (n == 0) dumpResultWords(result);
}

// ---- ApsPreviewDecisionTree::setResultInfoToJsonObject: the whole decision result, readable ------
//
// The same JSON is handed to the app (it carries /resultParams/apsAlgoFlag). Dumping it shows every
// field the capture pipeline is built from, so the master and the photo result can be diffed.

using SetResultJsonFn = void (*)(void *, const void *, void *);
SetResultJsonFn originalSetResultJson;
std::mutex jsonLock;
std::string lastJson;

void hookedSetResultJson(void *self, const void *result, void *json) {
    if (originalSetResultJson) originalSetResultJson(self, result, json);
    if (!json) return;
    using ToString = const char *(*)(void *);
    static ToString toString = reinterpret_cast<ToString>(dlsym(RTLD_DEFAULT, "json_object_to_json_string"));
    if (!toString) return;
    const char *text = toString(json);
    if (!text) return;
    std::string dump(text, std::min<size_t>(std::strlen(text), 1800));
    std::lock_guard<std::mutex> guard(jsonLock);
    if (dump == lastJson) return;
    lastJson = dump;
    logLine("result json: %s", dump.c_str());
}

// ---- ApsPreviewDecisionTree::updateArrParamByMap(SingleAlgoLevel const&, ...) --------------------
// This is where a singleAlgo node appends its algorithm name to the result vector.

using UpdateArrFn = void (*)(void *, const void *, const void *, void *, const void *);
UpdateArrFn originalUpdateArr;

std::mutex seenLock;
std::string seenKeys[128];
int seenCount = 0;

void hookedUpdateArr(void *self, const void *level, const void *input, void *result, const void *tag) {
    const size_t before = vectorCount(static_cast<const char *>(result) + kAlgoVector);
    if (originalUpdateArr) originalUpdateArr(self, level, input, result, tag);
    const size_t after = vectorCount(static_cast<const char *>(result) + kAlgoVector);
    if (after == before) return;
    char name[64] = {};
    levelName(level, name, sizeof name);
    std::string key = std::string(name) + " -> " + algoList(result);
    std::lock_guard<std::mutex> guard(seenLock);
    for (int i = 0; i < seenCount; i++) {
        if (seenKeys[i] == key) return;
    }
    if (seenCount < 128) seenKeys[seenCount++] = key;
    logLine("singleAlgo %s: %zu -> %zu [%s]", name[0] ? name : "?", before, after, algoList(result).c_str());
}

// ---- ApsPreviewDecisionTree::traverseRunAlgo (final decision for this frame) ---------------------

using TraverseFn = void (*)(void *, const void *, void *, const void *, void *);
TraverseFn originalTraverse;
std::mutex traverseLock;
std::string lastTraverse;

void hookedTraverse(void *self, const void *input, void *result, const void *tag, void *node) {
    if (originalTraverse) originalTraverse(self, input, result, tag, node);
    std::string list = algoList(result);
    std::lock_guard<std::mutex> guard(traverseLock);
    if (list == lastTraverse) return;
    lastTraverse = list;
    logLine("traverseRunAlgo done [%s]", list.c_str());
}

// ---- ApsAlgoTraversal::findResult -----------------------------------------------------------------

using FindResultFn = void (*)(void *, void *, const void *);
FindResultFn originalFindResult;
std::atomic<int> findResultCalls{0};

void hookedFindResult(void *self, void *result, const void *type) {
    if (originalFindResult) originalFindResult(self, result, type);
    const int n = findResultCalls.fetch_add(1);
    if (n >= 2 || !result) return;
    logLine("findResult done [%s]", algoList(result).c_str());
}

// ---- APSCaptureManager::overrideDecisionAlgos (the vendor's own list override) -------------------

using OverrideFn = void (*)(void *, std::vector<std::string> &, bool);
OverrideFn originalOverride;

void hookedOverride(void *self, std::vector<std::string> &names, bool flag) {
    static std::atomic<int> calls{0};
    const int n = calls.fetch_add(1);
    if (n < 4) logLine("overrideDecisionAlgos #%d in=[%s] flag=%d", n, joinNames(names).c_str(), int(flag));
    if (originalOverride) originalOverride(self, names, flag);
    if (n < 4) logLine("overrideDecisionAlgos #%d out=[%s]", n, joinNames(names).c_str());
}

// ---- APSCaptureManager::doProcessImages: the last mile -------------------------------------------

using DoProcessFn = int (*)(void *, const void *, const void *, const void *, const void *, bool);
DoProcessFn originalDoProcess;

int hookedDoProcess(void *self, const void *params, const void *images, const void *algos,
                    const void *slogan, bool flag) {
    auto *names = const_cast<std::vector<std::string> *>(static_cast<const std::vector<std::string> *>(algos));
    static std::atomic<int> calls{0};
    const int n = calls.fetch_add(1);
    std::string before = names ? joinNames(*names) : std::string("(null)");
    bool injected = false;
    if (names && access(kInjectMarker, F_OK) == 0 && masterChain(*names)) {
        names->push_back(kFbHdrConvert);
        names->push_back(kHdrTransform);
        injected = true;
    }
    if (params) {
        auto *list = reinterpret_cast<std::vector<Param> *>(const_cast<void *>(params));
        bool changed = false;
        if (access(kTenBitMarker, F_OK) == 0 && setParam(*list, "10bits_enable", "1")) {
            logLine("doProcessImages #%d 10bits_enable -> 1", n);
            changed = true;
        }
        if (access(kUhdrParamMarker, F_OK) == 0 && setParam(*list, kUhdrParamKey, "1")) {
            logLine("doProcessImages #%d %s -> 1", n, kUhdrParamKey);
            changed = true;
        }
        (void)changed;
    }
    if (n < 8 || injected) {
        logLine("doProcessImages #%d algos=[%s]%s", n, before.c_str(), injected ? " +injected 87 84" : "");
        if (injected) logLine("doProcessImages #%d now=[%s]", n, joinNames(*names).c_str());
    }
    if (!originalDoProcess) return 0;
    return originalDoProcess(self, params, images, algos, slogan, flag);
}

// ---- android::isUhdr10BitEnable(AlgoProcessData*) ------------------------------------------------
//
// libAlgoProcess 0x2953e8. It is the gate that makes the offline MFNR pipeline 10 bit (P010):
//   * reads com.oplus.mfnr.10bit.uhdr.support (and two sibling keys) from the params holder at
//     AlgoProcessData+0x8110;
//   * then tests captureMode (AlgoProcessData+0x18) against a bitmask 0x10000033, i.e. it answers
//     true only for captureMode {0,1,4,5,28}. professional is 7, so it answers false and the master
//     capture stays 8 bit, which is why the HDR transform node refuses its input.
// The wrapper logs what it sees and, while files/jiege/master_uhdr10 exists, answers true for
// captureMode 7 so the master pipeline asks for the 10-bit path.

constexpr char kUhdr10Marker[] = "/data/user/0/com.oplus.camera/files/jiege/master_uhdr10";
constexpr size_t kCapModeOffset = 0x18;

using IsUhdr10BitFn = bool (*)(void *);
IsUhdr10BitFn originalIsUhdr10Bit;
std::mutex uhdrLock;
std::string lastUhdr;

bool hookedIsUhdr10Bit(void *data) {
    const bool original = originalIsUhdr10Bit ? originalIsUhdr10Bit(data) : false;
    int capMode = -1;
    if (data) std::memcpy(&capMode, static_cast<const char *>(data) + kCapModeOffset, 4);
    const bool force = access(kUhdr10Marker, F_OK) == 0 && capMode == 7;
    std::string key = std::to_string(capMode) + ":" + (original ? "1" : "0") + (force ? "!" : "");
    {
        std::lock_guard<std::mutex> guard(uhdrLock);
        if (key != lastUhdr) {
            lastUhdr = key;
            logLine("isUhdr10BitEnable capMode=%d -> %d%s", capMode, int(original), force ? " (forced 1)" : "");
        }
    }
    return force ? true : original;
}

// ---- android::hdrTransformProcessFinal(AlgoProcessData*) ------------------------------------------
//
// libAlgoInterface 0x28a2760. It is the function that builds the JPEG extension payload
// (hdrgm curve / ccm / gamma tables); when it leaves that pointer empty the caller logs
// "AlgoInterface.cpp:2099 setExtenderFile() hdrTransformData is NULL" and the saved file has no
// gain map. Probe only: entry/exit, so it is clear whether it runs at all for a master capture.

using HdrFinalFn = void (*)(void *);
HdrFinalFn originalHdrFinal;
std::atomic<int> hdrFinalCalls{0};

void hookedHdrFinal(void *data) {
    const int n = hdrFinalCalls.fetch_add(1);
    if (n < 6) logLine("hdrTransformProcessFinal #%d enter data=%p", n, data);
    if (originalHdrFinal) originalHdrFinal(data);
    if (n < 6) logLine("hdrTransformProcessFinal #%d done", n);
}

// ---- buildKey(prefix, name, type): who builds the "hdrTransformData" param key ---------------------
//
// The params holder is keyed by a composite: buildKey(<algo name>, <param>, <type>). The HDR
// transform result is stored under buildKey(..., "hdrTransformData", "_BYTE_BASIC_ARRAY_") and
// read back by AlgoInterface::setExtenderFile. Logging every build of that key (plus the caller's
// module and offset) shows whether anything ever *stores* it for a master capture.

using BuildKeyFn = void (*)(void *, const void *, const void *, const void *);
BuildKeyFn originalBuildKey;
std::atomic<int> buildKeyCalls{0};
std::mutex buildKeyLock;
int buildKeyHits = 0;

void hookedBuildKey(void *out, const void *prefix, const void *name, const void *type) {
    const int n = buildKeyCalls.fetch_add(1);
    char nameText[96] = {};
    char prefixText[96] = {};
    char typeText[64] = {};
    const bool ok = stringAt(name, nameText, sizeof nameText);
    if (ok && std::strcmp(nameText, "hdrTransformData") == 0) {
        stringAt(prefix, prefixText, sizeof prefixText);
        stringAt(type, typeText, sizeof typeText);
        void *caller = __builtin_return_address(0);
        Dl_info info{};
        unsigned long offset = 0;
        const char *module = "?";
        if (caller && dladdr(caller, &info)) {
            module = info.dli_fname ? info.dli_fname : "?";
            offset = static_cast<unsigned long>(reinterpret_cast<uintptr_t>(caller) -
                                                reinterpret_cast<uintptr_t>(info.dli_fbase));
        }
        std::lock_guard<std::mutex> guard(buildKeyLock);
        if (buildKeyHits < 12) {
            buildKeyHits++;
            logLine("buildKey hdrTransformData prefix=%s type=%s caller=%s+0x%lx",
                    prefixText, typeText, module, offset);
        }
    } else if (n < 3) {
        stringAt(prefix, prefixText, sizeof prefixText);
        logLine("buildKey sample prefix=%s name=%s", prefixText, nameText);
    }
    if (originalBuildKey) originalBuildKey(out, prefix, name, type);
}

// ---- IPUManager::mapHdrTransformKeys / resolveHdrTransformJniCopy --------------------------------
//
// libAlgoProcess 0x1ae9f8 / 0x1a4640. The first one is the only place whose name says it maps the
// HDR transform result into the params holder (the key AlgoInterface::setExtenderFile reads back as
// "hdrTransformData"). If it never runs for a master capture, that is where the data is lost.

using MapHdrKeysFn = void (*)(void *, void *, void *);
MapHdrKeysFn originalMapHdrKeys;
std::atomic<int> mapHdrKeysCalls{0};

void hookedMapHdrKeys(void *self, void *a, void *b) {
    const int n = mapHdrKeysCalls.fetch_add(1);
    if (n < 8) logLine("mapHdrTransformKeys #%d called", n);
    if (originalMapHdrKeys) originalMapHdrKeys(self, a, b);
    if (n < 8) logLine("mapHdrTransformKeys #%d done", n);
}

using ResolveJniFn = void (*)(void *, void *, void *, void *);
ResolveJniFn originalResolveJni;
std::atomic<int> resolveJniCalls{0};

void hookedResolveJni(void *self, void *a, void *b, void *c) {
    const int n = resolveJniCalls.fetch_add(1);
    if (n < 8) logLine("resolveHdrTransformJniCopy #%d called", n);
    if (originalResolveJni) originalResolveJni(self, a, b, c);
}

// ---- AlgoInterface::setExtenderFile(callback_data_t*, AlgoProcessData*) ---------------------------
//
// Decisive question: is this even *called* for a photo-mode capture, or only for a master one? The
// error line only appears when it runs and finds nothing.

using SetExtenderFn = long (*)(void *, void *, void *);
SetExtenderFn originalSetExtender;
std::atomic<int> setExtenderCalls{0};

long hookedSetExtender(void *self, void *callbackData, void *processData) {
    const int n = setExtenderCalls.fetch_add(1);
    int capMode = -1;
    if (processData) std::memcpy(&capMode, static_cast<const char *>(processData) + 0x18, 4);
    if (n < 6) logLine("setExtenderFile #%d capMode=%d", n, capMode);
    long result = originalSetExtender ? originalSetExtender(self, callbackData, processData) : 0;
    if (n < 6) logLine("setExtenderFile #%d done", n);
    return result;
}

// ---- APSParamsHolderImpl::set(string, string) ----------------------------------------------------
//
// The params holder behind AlgoProcessData+0x8110. Both strings are passed by value (invisible
// reference), so the wrapper sees pointers to the caller's copies. Logging every key that mentions
// "hdr" answers the open question directly: does anything ever *write* hdrTransformData for a master
// capture, and if so which caller does it.

using ParamsSetFn = void (*)(void *, const void *, const void *);
ParamsSetFn originalParamsSet;
std::atomic<int> paramsSetCalls{0};
std::mutex paramsSetLock;
std::string paramsSetSeen[64];
int paramsSetSeenCount = 0;

void hookedParamsSet(void *self, const void *key, const void *value) {
    const int n = paramsSetCalls.fetch_add(1);
    char keyText[128] = {};
    if (stringAt(key, keyText, sizeof keyText)) {
        const bool interesting = std::strstr(keyText, "hdr") || std::strstr(keyText, "Hdr") ||
                                 std::strstr(keyText, "HDR");
        if (interesting || n < 3) {
            std::string line = std::string(keyText) + " (" + std::to_string(n) + ")";
            std::lock_guard<std::mutex> guard(paramsSetLock);
            bool dup = false;
            for (int i = 0; i < paramsSetSeenCount; i++) {
                if (paramsSetSeen[i] == line) dup = true;
            }
            if (!dup && paramsSetSeenCount < 64) {
                paramsSetSeen[paramsSetSeenCount++] = line;
                logLine("params set: %s len=%zu", keyText, stringLen(value));
            }
        }
    }
    if (originalParamsSet) originalParamsSet(self, key, value);
}

// ---- IPUManager entry points ---------------------------------------------------------------------
//
// IPUManager is the image-processing-unit wrapper in libAlgoProcess; mapHdrTransformKeys lives inside
// it. These probes only answer "does the IPU path run for this capture at all".

using IpuFn = void (*)(void *, void *);
IpuFn originalIpuProcess;
IpuFn originalIpuInit;
std::atomic<int> ipuProcessCalls{0};
std::atomic<int> ipuInitCalls{0};

void hookedIpuProcess(void *self, void *holder) {
    const int n = ipuProcessCalls.fetch_add(1);
    if (n < 6) logLine("IPUManager::processImages #%d", n);
    if (originalIpuProcess) originalIpuProcess(self, holder);
}

void hookedIpuInit(void *self, void *holder) {
    const int n = ipuInitCalls.fetch_add(1);
    if (n < 6) logLine("IPUManager::init #%d", n);
    if (originalIpuInit) originalIpuInit(self, holder);
}

// ---- install -------------------------------------------------------------------------------------

}  // namespace

// Photo mode broke (its still came out as a 1280x960 raw buffer, "hw_jpeg_aidl.cpp jpeg encode
// fail") while the diagnostic hooks below were installed; with only debugParams installed photo
// mode is intact (2.05 MB JPEG with MPF + hdrgm + GainMapMin). The bisect stopped there, so the
// extra hooks stay behind files/jiege/master_tree_debug for diagnostics only.
constexpr char kDebugMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_tree_debug";

void installDiagnostics(HookFunction hook, void *handle) {
    hookExport(hook, handle,
               "_ZN22ApsPreviewDecisionTree19updateArrParamByMapERK15SingleAlgoLevelRKN7android20dec"
               "isionInput_info_tER21decisionResult_info_tPKv",
               reinterpret_cast<void *>(hookedUpdateArr),
               reinterpret_cast<void **>(&originalUpdateArr), kTag);
    hookExport(hook, handle,
               "_ZN22ApsPreviewDecisionTree15traverseRunAlgoERKN7android20decisionInput_info_tER21de"
               "cisionResult_info_tPKvP23PreviewDecisionJsonNode",
               reinterpret_cast<void *>(hookedTraverse),
               reinterpret_cast<void **>(&originalTraverse), kTag);
    hookExport(hook, handle,
               "_ZN16ApsAlgoTraversal10findResultER14DecisionResultRK22APSPreviewDecisionType",
               reinterpret_cast<void *>(hookedFindResult),
               reinterpret_cast<void **>(&originalFindResult), kTag);
}

void installMasterTreeProbe(HookFunction hook, const char *name, void *handle) {
    if (!name || !handle) return;
    // 2026-11-12 续四十二：整组探针默认不装。普通照片模式在装了这一组之后会把 P010 当裸数据落盘
    // （37,748,736 / 37,748,959 B、没有 JPEG 头、"hw_jpeg_aidl.cpp jpeg encode fail"），
    // 关掉 no_native 后连拍 3 张全部正常（2.0-2.8 MB 合法 JPEG，等 4 分钟也没被覆写）。
    // 需要诊断时建 files/jiege/master_tree_debug 再重启相机。
    // master_bt_only 是更窄的入口：只装 debugParams 一个钩子（大师链 + basic_tone），
    // 不带那组会打坏照片模式的诊断钩子。
    const bool debug = access(kDebugMarker, F_OK) == 0;
    if (!debug && access(kBasicToneOnlyMarker, F_OK) != 0) return;
    if (std::strstr(name, kLibInterface)) {
        hookExport(hook, handle,
                   "_ZN22ApsPreviewDecisionTree11debugParamsERKN7android20decisionInput_info_tER21decision"
                   "Result_info_tPKv",
                   reinterpret_cast<void *>(hookedDebugParams),
                   reinterpret_cast<void **>(&originalDebugParams), kTag);
        if (debug) {
            installDiagnostics(hook, handle);
            hookExport(hook, handle, "_ZN7android24hdrTransformProcessFinalEPNS_15AlgoProcessDataE",
                       reinterpret_cast<void *>(hookedHdrFinal),
                       reinterpret_cast<void **>(&originalHdrFinal), kTag);
        }
        logLine("master tree probe: libAlgoInterface hooked (debug=%d)", int(debug));
        return;
    }
    if (!debug) return;
    if (std::strstr(name, kLibProcess) && access(kDebugMarker, F_OK) == 0) {
        hookExport(hook, handle, "_ZN7android17isUhdr10BitEnableEPNS_15AlgoProcessDataE",
                   reinterpret_cast<void *>(hookedIsUhdr10Bit),
                   reinterpret_cast<void **>(&originalIsUhdr10Bit), kTag);
        hookExport(hook, handle,
                   "_ZN7android19APSParamsHolderImpl3setENSt3__112basic_stringIcNS1_11char_traitsIcEENS1_"
                   "9allocatorIcEEEES7_",
                   reinterpret_cast<void *>(hookedParamsSet),
                   reinterpret_cast<void **>(&originalParamsSet), kTag);
        hookExport(hook, handle,
                   "_ZN7android13AlgoInterface15setExtenderFileEP15callback_data_tPNS_15AlgoProcessDataE",
                   reinterpret_cast<void *>(hookedSetExtender),
                   reinterpret_cast<void **>(&originalSetExtender), kTag);
        hookExport(hook, handle,
                   "_ZN10IPUManager13processImagesENSt3__110shared_ptrIN7android15APSParamsHolderEEE",
                   reinterpret_cast<void *>(hookedIpuProcess),
                   reinterpret_cast<void **>(&originalIpuProcess), kTag);
        hookExport(hook, handle,
                   "_ZN10IPUManager4initENSt3__110shared_ptrIN7android15APSParamsHolderEEE",
                   reinterpret_cast<void *>(hookedIpuInit),
                   reinterpret_cast<void **>(&originalIpuInit), kTag);
        hookExport(hook, handle,
                   "_ZN10IPUManager19mapHdrTransformKeysENSt3__110shared_ptrIN7android15APSParamsHolderEEE",
                   reinterpret_cast<void *>(hookedMapHdrKeys),
                   reinterpret_cast<void **>(&originalMapHdrKeys), kTag);
        hookExport(hook, handle,
                   "_ZN10IPUManager26resolveHdrTransformJniCopyENSt3__110shared_ptrIN7android15APSParams"
                   "HolderEEERPvRi",
                   reinterpret_cast<void *>(hookedResolveJni),
                   reinterpret_cast<void **>(&originalResolveJni), kTag);
        // buildKey is imported through the PLT, so dlsym cannot see it; the resolved address sits
        // in the library's GOT slot 0x6de500.
        static bool buildKeyHooked = false;
        if (!buildKeyHooked) {
            buildKeyHooked = true;
            void *anchor = dlsym(handle, "_ZN7android17isUhdr10BitEnableEPNS_15AlgoProcessDataE");
            Dl_info info{};
            if (anchor && dladdr(anchor, &info) && info.dli_fbase) {
                auto **slot = reinterpret_cast<void **>(
                    static_cast<char *>(info.dli_fbase) + 0x6de500);
                if (*slot && hook(*slot, reinterpret_cast<void *>(hookedBuildKey),
                                  reinterpret_cast<void **>(&originalBuildKey)) == 0) {
                    logLine("hook ok: buildKey @%p (via GOT)", *slot);
                } else {
                    logLine("hook FAILED: buildKey via GOT %p", *slot);
                }
            } else {
                logLine("hook FAILED: buildKey anchor");
            }
        }
    }
    if (std::strstr(name, kLibProcess) && access(kDebugMarker, F_OK) == 0) {
        hookExport(hook, handle,
                   "_ZN17APSCaptureManager21overrideDecisionAlgosERNSt3__16vectorINS0_12basic_stringIcNS0_11"
                   "char_traitsIcEENS0_9allocatorIcEEEENS5_IS7_EEEEb",
                   reinterpret_cast<void *>(hookedOverride),
                   reinterpret_cast<void **>(&originalOverride), kTag);
        hookExport(hook, handle,
                   "_ZN17APSCaptureManager15doProcessImagesERKNSt3__16vectorI18params_key_value_tNS0_9alloc"
                   "atorIS2_EEEERKNS1_I12image_info_tNS3_IS8_EEEERKNS1_INS0_12basic_stringIcNS0_11char_"
                   "traitsIcEENS3_IcEEEENS3_ISH_EEEER13slogan_info_vb",
                   reinterpret_cast<void *>(hookedDoProcess),
                   reinterpret_cast<void **>(&originalDoProcess), kTag);
        logLine("master tree probe: libAlgoProcess hooked");
    }
}
