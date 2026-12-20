// Natural photo mode, native half (settings and files: NaturalMode.java).
//
//  * The stock tuning json read by the hybridraw algorithms is replaced by the edited copy the
//    settings app keeps under files/jiege/natural, when there is one.
//  * The eps of the tone transfer that puts the SDR result on the full-resolution image is taken
//    from files/jiege/natural/soften, by rewriting the two instructions that load it.
//
// Both are applied when the algorithms open the tuning json, which happens once per photo,
// before that photo's tone transfer runs.
//
// The eps instructions are found, not assumed: the function is looked up by its exported name in
// the library file, then the "mov / movk" pair that builds the stock eps is searched inside its
// body. Anything that does not match leaves the library untouched.
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <camera/NdkCameraMetadataTags.h>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <elf.h>
#include <fcntl.h>
#include <link.h>
#include <jni.h>
#include <mutex>
#include <pthread.h>
#include <string>
#include <sys/mman.h>
#include <unistd.h>
#include <vector>

#include "native_hooks.h"
#include "xpan_limits.h"

namespace {

constexpr char kTag[] = "NaturalMode";
constexpr char kRoot[] = "/data/user/0/com.oplus.camera/files/jiege/natural";
constexpr char kStockJson[] = "/odm/etc/camera/conf_tuning_params.json";

constexpr char kLibraryName[] = "libOPAlgoCamHDRTransformCamera.so";
// TmcDownTransModule::mergedGdfUpsampleAndCalOutput(...): the parameter types are left out so a
// changed signature does not matter.
constexpr char kFunctionPrefix[] = "_ZN18TmcDownTransModule29mergedGdfUpsampleAndCalOutput";

// The guided filter eps is built in a register with "mov wN,#lo16; movk wN,#hi16,lsl #16".
// Stock eps is 1.0e-7 = 0x33d6bf95.
constexpr uint32_t kStockLow = 0xbf95;
constexpr uint32_t kStockHigh = 0x33d6;
constexpr uint32_t kMovBase = 0x52800000;   // mov  wN, #imm16
constexpr uint32_t kMovkBase = 0x72a00000;  // movk wN, #imm16, lsl #16
constexpr uint32_t kRegisterMask = 0x1f;
constexpr uint32_t kImmediateMask = 0xffff << 5;
constexpr size_t kPairWindow = 16;          // instructions between the mov and the movk

struct Library {
    uintptr_t base = 0;
    std::string path;
};

struct EpsSite {
    uint32_t *mov = nullptr;
    uint32_t *movk = nullptr;
    uint32_t reg = 0;
};

Library hdrTransform;
EpsSite site;
bool siteSearched;
std::atomic<bool> softenMode{false};
std::mutex epsMutex;
char appliedEps[24] = "stock";  // for the status file
bool lastServed;                // whether the last tuning json read got the edited copy

int findLibrary(dl_phdr_info *info, size_t, void *result) {
    if (info->dlpi_name && std::strstr(info->dlpi_name, kLibraryName)) {
        auto *library = static_cast<Library *>(result);
        library->base = info->dlpi_addr;
        library->path = info->dlpi_name;
    }
    return 0;
}

bool readAt(FILE *file, uint64_t offset, void *out, size_t size) {
    return std::fseek(file, static_cast<long>(offset), SEEK_SET) == 0 && std::fread(out, 1, size, file) == size;
}

// Address range (load-bias relative) of the first dynamic symbol whose name starts with prefix.
bool findFunction(const std::string &path, const char *prefix, uint64_t &start, uint64_t &size) {
    FILE *file = std::fopen(path.c_str(), "rbe");
    if (!file) return false;
    bool found = false;
    Elf64_Ehdr header;
    std::vector<Elf64_Shdr> sections;
    if (readAt(file, 0, &header, sizeof(header)) && header.e_shnum > 0 && header.e_shentsize == sizeof(Elf64_Shdr)) {
        sections.resize(header.e_shnum);
        if (!readAt(file, header.e_shoff, sections.data(), sections.size() * sizeof(Elf64_Shdr))) sections.clear();
    }
    for (const Elf64_Shdr &dynsym : sections) {
        if (dynsym.sh_type != SHT_DYNSYM || dynsym.sh_link >= sections.size()) continue;
        const Elf64_Shdr &strtab = sections[dynsym.sh_link];
        std::vector<Elf64_Sym> symbols(dynsym.sh_size / sizeof(Elf64_Sym));
        std::vector<char> names(strtab.sh_size);
        if (!readAt(file, dynsym.sh_offset, symbols.data(), symbols.size() * sizeof(Elf64_Sym)) ||
            !readAt(file, strtab.sh_offset, names.data(), names.size())) {
            break;
        }
        const size_t prefixLength = std::strlen(prefix);
        for (const Elf64_Sym &symbol : symbols) {
            if (ELF64_ST_TYPE(symbol.st_info) != STT_FUNC || symbol.st_size == 0 || symbol.st_name >= names.size()) continue;
            if (std::strncmp(&names[symbol.st_name], prefix, prefixLength) == 0) {
                start = symbol.st_value;
                size = symbol.st_size;
                found = true;
                break;
            }
        }
        break;
    }
    std::fclose(file);
    return found;
}

// The one "mov wN,#stock lo16 ... movk wN,#stock hi16,lsl #16" pair inside the function.
bool findEpsSite(EpsSite &out) {
    uint64_t start = 0, size = 0;
    if (!findFunction(hdrTransform.path, kFunctionPrefix, start, size)) return false;
    auto *code = reinterpret_cast<uint32_t *>(hdrTransform.base + start);
    const size_t count = size / sizeof(uint32_t);
    int matches = 0;
    for (size_t i = 0; i < count; i++) {
        if ((code[i] & ~(kImmediateMask | kRegisterMask)) != kMovBase || ((code[i] >> 5) & 0xffff) != kStockLow) continue;
        const uint32_t reg = code[i] & kRegisterMask;
        for (size_t j = i + 1; j < count && j <= i + kPairWindow; j++) {
            if (code[j] == (kMovkBase | (kStockHigh << 5) | reg)) {
                out = {&code[i], &code[j], reg};
                matches++;
                break;
            }
        }
    }
    return matches == 1;
}

// eps wanted by the settings; 0 = stock.
float wantedEps() {
    if (!softenMode.load()) return 0;
    char path[128];
    std::snprintf(path, sizeof(path), "%s/soften", kRoot);
    FILE *file = std::fopen(path, "re");
    if (!file) return 0;
    float eps = 0;
    if (std::fscanf(file, "%f", &eps) != 1 || !(eps > 0 && eps < 1)) eps = 0;
    std::fclose(file);
    return eps;
}

void writeStatus();

bool locateSite() {
    if (site.mov) return true;
    if (siteSearched) return false;
    if (!hdrTransform.base) dl_iterate_phdr(findLibrary, &hdrTransform);
    if (!hdrTransform.base) return false;  // not loaded yet: search again later
    siteSearched = true;
    if (!findEpsSite(site)) {
        site = {};
        __android_log_print(ANDROID_LOG_ERROR, kTag, "eps instructions not found, library left as is");
        return false;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "eps instructions at +0x%lx / +0x%lx (w%u)",
                        static_cast<unsigned long>(reinterpret_cast<uintptr_t>(site.mov) - hdrTransform.base),
                        static_cast<unsigned long>(reinterpret_cast<uintptr_t>(site.movk) - hdrTransform.base), site.reg);
    return true;
}

void applyEps() {
    std::lock_guard<std::mutex> lock(epsMutex);
    if (!locateSite()) return;
    uint32_t wantLow = kStockLow, wantHigh = kStockHigh;
    if (float eps = wantedEps(); eps > 0) {
        uint32_t bits;
        std::memcpy(&bits, &eps, sizeof(bits));
        wantLow = bits & 0xffff;
        wantHigh = bits >> 16;
    }
    const uint32_t wantMov = kMovBase | (wantLow << 5) | site.reg;
    const uint32_t wantMovk = kMovkBase | (wantHigh << 5) | site.reg;
    if (*site.mov == wantMov && *site.movk == wantMovk) {
        writeStatus();
        return;
    }

    const uintptr_t page = reinterpret_cast<uintptr_t>(site.mov) & ~uintptr_t{4095};
    const size_t length = ((reinterpret_cast<uintptr_t>(site.movk) + 4 + 4095) & ~uintptr_t{4095}) - page;
    if (mprotect(reinterpret_cast<void *>(page), length, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "eps: mprotect failed");
        return;
    }
    *site.mov = wantMov;
    *site.movk = wantMovk;
    __builtin___clear_cache(reinterpret_cast<char *>(site.mov), reinterpret_cast<char *>(site.movk) + 4);
    mprotect(reinterpret_cast<void *>(page), length, PROT_READ | PROT_EXEC);
    std::snprintf(appliedEps, sizeof(appliedEps), "%04x:%04x", wantHigh, wantLow);
    __android_log_print(ANDROID_LOG_INFO, kTag, "eps immediates %s", appliedEps);
    writeStatus();
}

// One line describing the last tuning json read, for checking from outside (android logs of this
// process are not always visible).
void writeStatus() {
    char path[128];
    std::snprintf(path, sizeof(path), "%s/status", kRoot);
    FILE *file = std::fopen(path, "we");
    if (!file) return;
    std::fprintf(file, "tuning json: %s\neps: %s%s\n", lastServed ? "edited copy" : "stock", appliedEps,
                 site.mov ? "" : " (eps site not located)");
    std::fclose(file);
}

}  // namespace

// ---- lafa probe: find the decrypted decision config in this process's memory --------------------
//
// The ODM decision configs of this ROM are encrypted on disk. If the algorithms keep the decrypted
// text (or the rule names) around, it can be read here; every hit is written raw to
// files/jiege/natural/scan_<n>.bin with a line in scan.txt.
namespace {

constexpr const char *kScanRoot = "/data/user/0/com.oplus.camera/files/jiege/natural";
constexpr const char *kScanMarkers[] = {"\"multiAlgo\"", "\"prerequisites\"", "SINGLE_ALGO",
                                        "AI_HIGH_PIXEL", "25m_decision_condition"};

bool regionAllowed(const char *perms, const char *name, size_t size) {
    if (perms[0] != 'r' || perms[1] != 'w') return false;
    if (size < 4096 || size > (size_t(256) << 20)) return false;
    // file-backed regions are not where a parsed config lives; anonymous ones are
    return name[0] == '\0' || name[0] == '[';
}

void recordHit(int hit, const char *marker, uintptr_t start, uintptr_t end, uintptr_t at,
               size_t back, size_t forward) {
    char path[256];
    std::snprintf(path, sizeof path, "%s/scan_%d.bin", kScanRoot, hit);
    FILE *out = std::fopen(path, "wb");
    if (out) {
        std::fwrite(reinterpret_cast<const void *>(at - back), 1, back + forward, out);
        std::fclose(out);
    }
    std::snprintf(path, sizeof path, "%s/scan.txt", kScanRoot);
    FILE *index = std::fopen(path, "ab");
    if (index) {
        std::fprintf(index, "hit %d marker=%s region=%lx-%lx at=0x%lx back=%zu forward=%zu\n",
                     hit, marker, static_cast<unsigned long>(start), static_cast<unsigned long>(end),
                     static_cast<unsigned long>(at), back, forward);
        std::fclose(index);
    }
}

int scanForPlaintext() {
    FILE *maps = std::fopen("/proc/self/maps", "re");
    if (!maps) return -1;
    int hits = 0;
    char line[512];
    while (hits < 16 && std::fgets(line, sizeof line, maps)) {
        unsigned long start = 0, end = 0;
        char perms[8] = {};
        char name[256] = {};
        int fields = std::sscanf(line, "%lx-%lx %7s %*s %*s %*s %255[^\n]", &start, &end, perms, name);
        if (fields < 3) continue;
        size_t size = end - start;
        if (!regionAllowed(perms, fields >= 4 ? name : "", size)) continue;
        const char *base = reinterpret_cast<const char *>(start);
        const size_t chunk = size_t(4) << 20;
        for (size_t off = 0; off < size && hits < 16; off += chunk) {
            size_t length = std::min(chunk, size - off);
            const char *from = base + off;
            const char *to = from + length;
            for (const char *marker : kScanMarkers) {
                const char *found = std::search(from, to, marker, marker + std::strlen(marker));
                if (found == to) continue;
                uintptr_t at = reinterpret_cast<uintptr_t>(found);
                size_t back = static_cast<size_t>(std::min<uintptr_t>(4096, at - start));
                size_t forward = static_cast<size_t>(std::min<uintptr_t>(size_t(2) << 20, end - at));
                recordHit(hits++, marker, start, end, at, back, forward);
                break;
            }
        }
    }
    std::fclose(maps);
    __android_log_print(ANDROID_LOG_INFO, "NaturalMode", "plaintext scan hits: %d", hits);
    return hits;
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_local_jiege_hook_natural_NaturalMode_nativeProbeSymbols(JNIEnv *env, jclass) {
    char out[1024] = {};
    for (const char *symbol : {"json_object_from_fd", "json_object_to_json_string"}) {
        void *address = dlsym(RTLD_DEFAULT, symbol);
        Dl_info info{};
        const char *module = (address && dladdr(address, &info) && info.dli_fname) ? info.dli_fname : "(not found)";
        std::strncat(out, symbol, sizeof out - std::strlen(out) - 2);
        std::strncat(out, "=", sizeof out - std::strlen(out) - 2);
        std::strncat(out, module, sizeof out - std::strlen(out) - 2);
        std::strncat(out, "\n", sizeof out - std::strlen(out) - 2);
    }
    return env->NewStringUTF(out);
}

extern "C" JNIEXPORT jint JNICALL
Java_local_jiege_hook_natural_NaturalMode_nativeScanPlaintext(JNIEnv *, jclass) {
    return scanForPlaintext();
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_natural_NaturalMode_setSoftenMode(JNIEnv *, jclass, jboolean enabled) {
    softenMode.store(enabled == JNI_TRUE);
    applyEps();
}

// LSPosed calls this while dlopen still holds the linker lock. Run the patch after returning to
// the loader, so locateSite's dl_iterate_phdr cannot wait for that lock while another capture
// thread holds epsMutex.
void *applyEpsAfterLoad(void *) {
    applyEps();
    return nullptr;
}

// ---- lafa: the encrypted ODM configs are decrypted in place by libAlgoProcess ------------------
//
// json_object_from_fd_ex reads the whole file and calls apsDecryptBuff(&printbuf, size) before
// parsing; the decrypted JSON sits at *buf. Hooking it gives the plaintext of every protected
// config (and, later, a place to serve an edited one).
using DecryptBuff = void (*)(void **buffer, int length);
DecryptBuff originalDecryptBuff;
std::atomic<int> decryptDumps{0};

constexpr char kDumpMarker[] = "/data/user/0/com.oplus.camera/files/jiege/natural/dump";

void dumpDecrypted(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return;
    if (access(kDumpMarker, F_OK) != 0) return;
    const char *text = static_cast<const char *>(*buffer);
    size_t limit = static_cast<size_t>(length);
    size_t end = 0;
    for (size_t i = 0; i < limit; i++) {
        if (text[i] == '\0') { end = i; break; }
    }
    if (end == 0) {
        for (size_t i = limit; i > 0; i--) {
            if (text[i - 1] == '}') { end = i; break; }
        }
    }
    if (end == 0) end = std::min<size_t>(limit, 8192);
    int index = decryptDumps.fetch_add(1);
    char path[256];
    std::snprintf(path, sizeof path, "%s/dec_%d.bin", kScanRoot, index);
    FILE *data = std::fopen(path, "wb");
    if (data) {
        std::fwrite(text, 1, end, data);
        std::fclose(data);
    }
    std::snprintf(path, sizeof path, "%s/dec.txt", kScanRoot);
    FILE *meta = std::fopen(path, "ab");
    if (meta) {
        std::fprintf(meta, "dec_%d len=%d end=%zu first=%c%c\n", index, length, end,
                     limit > 0 ? text[0] : '?', limit > 1 ? text[1] : '?');
        std::fclose(meta);
    }
}

// Separate switch: the relaxed gates only matter for ALGO_REMOSAIC (the 50MP high-pixel path), not
// for the 25M upscale the 25MP switch drives, so they are not tied to it.
constexpr char kRemosaicMarker[] = "/data/user/0/com.oplus.camera/files/jiege/unlock25mp/remosaic";

// 21mm unlock: the Java half adds 0.875(21) and moves the app-side SAT handoff; this marker tells
// the APS config patch below to move the APS-side handoff to the same point.
constexpr char kUnlock21Marker[] = "/data/user/0/com.oplus.camera/files/jiege/wide21";

bool contains(const char *text, size_t length, const char *needle) {
    size_t n = std::strlen(needle);
    if (n == 0 || length < n) return false;
    return std::search(text, text + length, needle, needle + n) != text + length;
}

std::string replaceAll(std::string text, const std::string &from, const std::string &to) {
    size_t at = 0;
    while ((at = text.find(from, at)) != std::string::npos) {
        text.replace(at, from.size(), to);
        at += to.size();
    }
    return text;
}

/**
 * 25MP unlock: the decision config gates the remosaic (25MP) plan of AI_HIGH_PIXEL on three
 * comparisons, all against runtime parameters whose values are not in any editable config:
 *   "lt":  ["fwkLuxIdx", "remosaicMFNRLuxIdxThresh"]
 *   "lt1": ["currentdrcGain", "remosaicMFNRDrcThresh"]
 *   "lt2": ["currentdarkBoostGain", "remosaicMFNRdarkBoostThresh"]
 * The parameter names are replaced with literals far above any real value, which the same rule
 * language already uses ("lt": ["totalMemory", 10000]), so the gates always pass. The edited copy
 * keeps the original buffer length (padded with spaces) because the caller parses with the file size.
 */
bool relaxDecisionConfig(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return false;
    char *text = static_cast<char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    // The decrypted file is JSON followed by padding; use the text up to its root's closing brace.
    size_t end = 0;
    for (size_t i = size; i > 0; i--) {
        if (text[i - 1] == '}') { end = i; break; }
    }
    if (end == 0 || !contains(text, end, "\"remosaicMFNRLuxIdxThresh\"")) return false;
    if (access(kRemosaicMarker, F_OK) != 0) return false;
    std::string edited(text, end);
    edited = replaceAll(std::move(edited), "\"remosaicMFNRLuxIdxThresh\"", "100000");
    edited = replaceAll(std::move(edited), "\"remosaicMFNRDrcThresh\"", "100000.0");
    edited = replaceAll(std::move(edited), "\"remosaicMFNRdarkBoostThresh\"", "100000.0");
    if (edited.size() > size) return false;
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return false;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "25MP gates relaxed (%zu -> %d bytes)", edited.size(), length);
    return true;
}

bool replaceRangeBound(std::string &text, const char *tag, bool lower, const char *value) {
    size_t at = text.find(tag);
    if (at == std::string::npos) return false;
    size_t key = text.find("\"Value\"", at);
    if (key == std::string::npos) return false;
    size_t colon = text.find(':', key);
    if (colon == std::string::npos) return false;
    size_t open = text.find('"', colon);
    if (open == std::string::npos) return false;
    size_t close = text.find('"', open + 1);
    if (close == std::string::npos) return false;
    // The Value must belong to this tag, not to the next object.
    size_t next = text.find("\"VendorTag\"", at + std::strlen(tag));
    if (next != std::string::npos && next < open) return false;
    std::string current = text.substr(open + 1, close - open - 1);
    size_t comma = current.find(',');
    if (comma == std::string::npos) return false;
    std::string replaced = lower
        ? std::string(value) + current.substr(comma)
        : current.substr(0, comma + 1) + value;
    if (replaced == current) return false;
    text.replace(open + 1, close - open - 1, replaced);
    return true;
}

/**
 * 21mm unlock on the APS side: both the app and the APS decision config carry a SAT handoff of
 * 0.6..1.0 (ultra-wide) / 1.0..3.5 (main). The app-side hook in Wide21mm only changes the Java
 * reader; APS has its own copy of the encrypted config, so move its handoff to 0.875 here.
 * Only the bound that is actually out of place is replaced, and only when the marker exists.
 */
bool patchApsSatRange(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return false;
    if (access(kUnlock21Marker, F_OK) != 0) return false;
    char *text = static_cast<char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    size_t end = 0;
    for (size_t i = size; i > 0; i--) {
        if (text[i - 1] == '}') { end = i; break; }
    }
    if (end == 0 || !contains(text, end, "com.oplus.sat.main.zoom.range")) return false;
    std::string edited(text, end);
    bool main = replaceRangeBound(edited, "com.oplus.sat.main.zoom.range", true, "0.8");
    bool ultra = replaceRangeBound(edited, "com.oplus.sat.ultrawide.zoom.range", false, "0.8");
    if (!main && !ultra) return false;
    if (edited.size() > size) return false;
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return false;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "21mm SAT range patched (main=%d ultra=%d)",
                        main, ultra);
    return true;
}

// Master-mode Ultra HDR: the capture decision comes from the encrypted preview decision config. Its
// case ALGO_HYBRIDRAW_DAYTIME_2DOL is the photo mode chain (featureType 61 -> hybridraw + segment +
// basic_tone + cfr + fb_hdr_convert + rotate_mirror + upscale + hdr_transform when ultra hdr is on).
// Professional auto exposure falls into ALGO_OFFLINE_MFNR instead (logcat case_algo_name), whose
// chain has neither HDR node. While the marker exists, the 2DOL case's capture-mode list gets
// "professional" swapped in for "street_parallel" (same length after padding), so professional
// resolves to the photo case. Guarded by the marker because it also moves the preview decision.
constexpr char kMasterHdrCaseMarker[] =
    "/data/user/0/com.oplus.camera/files/jiege/master_proxdr_case";

// The decrypted decision config is ~130 KB of JSON inside a ~344 KB buffer, so the text may grow or
// shrink freely; the edited copy is padded back to the original size.
struct JsonSpan {
    size_t begin = 0;
    size_t end = 0;
    bool ok = false;
};

// The "algoResult" value of the entry that starts with "mode":"<name>",condition:.
JsonSpan algoResultSpan(const std::string &text, const char *modeName) {
    std::string head = std::string("\"mode\":\"") + modeName + "\",\"condition\":";
    size_t at = text.find(head);
    if (at == std::string::npos) return {};
    size_t value = text.find(",\"algoResult\":", at);
    if (value == std::string::npos) return {};
    size_t child = text.find(",\"childMode\":", value);
    if (child == std::string::npos) return {};
    return {value + std::strlen(",\"algoResult\":"), child, true};
}

// The quoted "childMode" value that follows the span.
std::string childModeAfter(const std::string &text, const JsonSpan &span) {
    size_t at = text.find(",\"childMode\":", span.end);
    if (at == std::string::npos) return {};
    size_t open = text.find('"', at + std::strlen(",\"childMode\":"));
    if (open == std::string::npos) return {};
    size_t close = text.find('"', open + 1);
    if (close == std::string::npos) return {};
    return text.substr(open, close - open + 1);
}

// Replaces the whole "condition" value of the entry that starts with "mode":"<name>".
bool rewriteCondition(std::string &text, const char *modeName, const char *json) {
    std::string head = std::string("\"mode\":\"") + modeName + "\",\"condition\":";
    size_t at = text.find(head);
    if (at == std::string::npos) return false;
    size_t start = at + head.size();
    size_t stop = std::string::npos;
    for (const char *marker :
         {",\"algoResult\"", ",\"singleAlgoResult\"", ",\"prerequisiteResult\"", ",\"nextMode\""}) {
        size_t p = text.find(marker, start);
        if (p != std::string::npos && (stop == std::string::npos || p < stop)) stop = p;
    }
    if (stop == std::string::npos) return false;
    text.replace(start, stop - start, json);
    return true;
}

// Master-mode Ultra HDR. The capture chain is chosen by the case the decision config picks:
// photo mode resolves to ALGO_HYBRIDRAW_DAYTIME_2DOL (featureType 61 -> hybridraw + segment +
// basic_tone + cfr [+ fb_hdr_convert + hdr_transform with ultra hdr]), professional auto exposure
// resolves to ALGO_OFFLINE_MFNR (MFNR only, no HDR node). Rewriting the *condition* of another case
// does not work (the traversal is compiled at load), but rewriting this case's result does: the
// whole "algoResult" array and the "childMode" parameter group are copied from the photo case, so
// professional keeps matching its own condition yet runs the photo pipeline.
// 11-11 evening: the photo case (2DOL) resolves to ALGO_HYBRIDRAW_NIGHT on this camera, i.e. a
// three-frame night bracket, which is wrong for a normal master shot (bad colour) and unstable (the
// HDR transform sometimes has no data -> 37 MB raw). The ROM's own master result
// (ALGO_HYBRIDRAW_MASTER_MODE: HYBRIDRAW_2EXP / RAW16 / SENSOR_2DOL) is the right shape, so the
// next experiment copies that one instead. Gate: master_case_hrmaster.
constexpr char kMasterHrMasterMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_case_hrmaster";

bool patchMasterHdrCase(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return false;
    if (access(kMasterHdrCaseMarker, F_OK) != 0) return false;
    char *text = static_cast<char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    size_t end = 0;
    for (size_t i = size; i > 0; i--) {
        if (text[i - 1] == '}') { end = i; break; }
    }
    if (end == 0) return false;
    std::string edited(text, end);
    const bool useMasterResult = access(kMasterHrMasterMarker, F_OK) == 0;
    JsonSpan src = algoResultSpan(edited, useMasterResult ? "ALGO_HYBRIDRAW_MASTER_MODE"
                                                          : "ALGO_HYBRIDRAW_DAYTIME_2DOL");
    JsonSpan dst = algoResultSpan(edited, "ALGO_OFFLINE_MFNR");
    // The source text is captured below before any edit, so its position relative to dst does not
    // matter; only the dst span and the childMode that follows it have to stay valid while editing.
    if (!src.ok || !dst.ok) return false;
    std::string algo = edited.substr(src.begin, src.end - src.begin);
    std::string child = childModeAfter(edited, src);
    if (algo.empty() || child.size() < 3) return false;
    // The childMode value sits after the algoResult, so replace it first.
    size_t cat = edited.find(",\"childMode\":", dst.end);
    size_t copen = edited.find('"', cat + std::strlen(",\"childMode\":"));
    size_t cclose = edited.find('"', copen + 1);
    if (cat == std::string::npos || copen == std::string::npos || cclose == std::string::npos) {
        return false;
    }
    std::string oldChild = edited.substr(copen, cclose - copen + 1);
    edited.replace(copen, oldChild.size(), child);
    edited.replace(dst.begin, dst.end - dst.begin, algo);
    // The HDR nodes are appended by the singleAlgo chain, not by the multiAlgo case: FB_HDR_CONVERT
    // and HDR_TRANSFROM each carry a captureMode list that leaves professional out. Force both while
    // the marker exists so the chain appends them.
    // 11-11 evening: with the app reporting "master" the decision now sees captureMode 33, and the
    // singleAlgo chain already appends BASIC_TONE for MASTER (that node lists APS_CAPMODE_MASTER but
    // not PROFESSIONAL). The earlier "master -> professional" mapping therefore lost the tone stage
    // and produced washed out photos. Marker master_case_cond keeps the mode at 33 and instead makes
    // the offline-MFNR case itself match MASTER, so the swapped hybridraw result and the tone stage
    // can coexist.
    const bool masterCase = access(
        "/data/user/0/com.oplus.camera/files/jiege/master_case_cond", F_OK) == 0;
    bool caseCond = true;
    if (masterCase) {
        caseCond = rewriteCondition(
            edited, "ALGO_OFFLINE_MFNR",
            "{\"or\":{\"eq\":[\"captureMode\",\"APS_CAPMODE_MASTER\"],"
            "\"eq1\":[\"captureMode\",\"APS_CAPMODE_PROFESSIONAL\"]}}");
    }
    const char *hdrCond = masterCase ? "{\"eq\":[\"captureMode\",\"APS_CAPMODE_MASTER\"]}"
                                     : "{\"eq\":[\"captureMode\",\"APS_CAPMODE_PROFESSIONAL\"]}";
    bool fbHdr = rewriteCondition(edited, "SINGLE_ALGO_FB_HDR_CONVERT", hdrCond);
    bool hdrTrans = rewriteCondition(edited, "SINGLE_ALGO_HDR_TRANSFROM", hdrCond);
    if (edited.size() > size) return false;
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return false;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "master HDR case: offline algoResult <- 2dol (%zu bytes), child %s -> %s, "
                        "fbHdr=%d hdrTrans=%d masterCase=%d caseCond=%d",
                        algo.size(), oldChild.c_str(), child.c_str(), fbHdr, hdrTrans,
                        masterCase ? 1 : 0, caseCond ? 1 : 0);
    return true;
}

// Master-mode Ultra HDR, bit depth: the case's request format decides the working format of the
// whole capture pipeline. The photo case asks for APS_IMAGE_FORMAT_RAW16 and every node after
// hybridraw works on P010; ALGO_OFFLINE_MFNR asks for APS_IMAGE_FORMAT_RAW10, so the HDR transform
// node refuses its input ("OCamHdrTransform.cpp: input buffer is not P010"). The two names have the
// same length, so only the case's own "algoResult" span is touched.
constexpr char kMasterFormatMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_fmt16";

bool patchMasterRequestFormat(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return false;
    if (access(kMasterFormatMarker, F_OK) != 0) return false;
    char *text = static_cast<char *>(*buffer);
    const size_t size = static_cast<size_t>(length);
    size_t end = 0;
    for (size_t i = size; i > 0; i--) {
        if (text[i - 1] == '}') { end = i; break; }
    }
    if (end == 0) return false;
    std::string edited(text, end);
    JsonSpan span = algoResultSpan(edited, "ALGO_OFFLINE_MFNR");
    if (!span.ok) return false;
    const std::string raw10 = "APS_IMAGE_FORMAT_RAW10";
    const std::string raw16 = "APS_IMAGE_FORMAT_RAW16";
    size_t at = edited.find(raw10, span.begin);
    if (at == std::string::npos || at >= span.end) return false;
    edited.replace(at, raw10.size(), raw16);
    if (edited.size() > size) return false;
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return false;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "master case request format: RAW10 -> RAW16 at %zu", at);
    return true;
}

// 11-11 evening (offline prepared): the forced master case asked for frameNum 12 and produced a flat
// field (both the base JPEG and the gain map are smooth gradients with no scene content), i.e. the
// pipeline never got real image data. Lower the frame count of the master parameter group so the
// request matches what the main camera actually delivers. Gate: master_frames.
constexpr char kMasterFramesMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_frames";

bool patchMasterFrames(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return false;
    if (access(kMasterFramesMarker, F_OK) != 0) return false;
    char *text = static_cast<char *>(*buffer);
    const size_t size = static_cast<size_t>(length);
    size_t end = 0;
    for (size_t i = size; i > 0; i--) {
        if (text[i - 1] == '}') { end = i; break; }
    }
    if (end == 0) return false;
    std::string edited(text, end);
    const char *nodes[] = {"ALGO_PARAM_HYBRIDRAW_MASTER_MODE", "ALGO_PARAM_HYBRIDRAW_DAYTIME_2DOL"};
    int patched = 0;
    for (const char *node : nodes) {
        std::string head = std::string("\"mode\":\"") + node + "\"";
        size_t at = edited.find(head);
        if (at == std::string::npos) continue;
        size_t key = edited.find("\"multiFrameCnt\":", at);
        size_t next = edited.find("\"mode\":\"", at + head.size());
        if (key == std::string::npos || (next != std::string::npos && key > next)) continue;
        size_t colon = key + std::strlen("\"multiFrameCnt\":");
        while (colon < edited.size() && edited[colon] == ' ') colon++;
        size_t valueEnd = colon;
        while (valueEnd < edited.size() && (std::isdigit(static_cast<unsigned char>(edited[valueEnd])) ||
                                            edited[valueEnd] == '-')) {
            valueEnd++;
        }
        if (valueEnd == colon) continue;
        edited.replace(colon, valueEnd - colon, "4");
        patched++;
    }
    if (patched == 0) return false;
    if (edited.size() > size) return false;
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return false;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "master frames: %d param group(s) -> multiFrameCnt 4", patched);
    return true;
}

// Master-mode Ultra HDR, step 2 (2026-11-12): on the SAT master chain the singleAlgo decision
// already appends HDR_TRANSFROM (84) but not FB_HDR_CONVERT (87), because the launch decision
// config never lists APS_CAPMODE_MASTER/PROFESSIONAL in 87's condition — lafa, X10 and 1+15 are
// all the same here. While marker master_hdr87 exists, rewrite only that one condition to add
// MASTER; nothing else (photo/portrait paths keep their original list).
constexpr char kMasterFbHdrMarker[] =
    "/data/user/0/com.oplus.camera/files/jiege/master_hdr87";

constexpr char kFbHdrConditionWithMaster[] =
    "{\"and\":{\"or\":{\"eq\":[\"captureMode\",\"APS_CAPMODE_REAR_NORMAL\"],"
    "\"eq1\":[\"captureMode\",\"APS_CAPMODE_REAR_BOKEH\"],"
    "\"eq2\":[\"captureMode\",\"APS_CAPMODE_FRONT_NORMAL\"],"
    "\"eq3\":[\"captureMode\",\"APS_CAPMODE_FRONT_BOKEH\"],"
    "\"eq4\":[\"captureMode\",\"APS_CAPMODE_FRONT_NIGHT\"],"
    "\"eq5\":[\"captureMode\",\"APS_CAPMODE_REAR_NIGHT\"],"
    "\"eq6\":[\"captureMode\",\"APS_CAPMODE_STREET_PARALLEL\"],"
    "\"eq7\":[\"captureMode\",\"APS_CAPMODE_GRMODE\"],"
    "\"eq8\":[\"captureMode\",\"APS_CAPMODE_AISCENERY\"],"
    "\"eq9\":[\"captureMode\",\"APS_CAPMODE_AI_HIGH_PIXEL\"],"
    "\"eq10\":[\"captureMode\",\"APS_CAPMODE_MASTER\"]},"
    "\"not\":{\"and\":{\"eq\":[\"featureType\",\"APS_FEATURE_HYBRIDRAW_QUADBAYER\"],"
    "\"eq1\":[\"captureMode\",\"APS_CAPMODE_REAR_NORMAL\"]}},"
    "\"eq\":[\"paramsHolder->ultra_hdr_enable\",true]}}";

bool patchMasterFbHdr(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return false;
    if (access(kMasterFbHdrMarker, F_OK) != 0) return false;
    char *text = static_cast<char *>(*buffer);
    const size_t size = static_cast<size_t>(length);
    size_t end = 0;
    for (size_t i = size; i > 0; i--) {
        if (text[i - 1] == '}') { end = i; break; }
    }
    if (end == 0) return false;
    std::string edited(text, end);
    if (!rewriteCondition(edited, "SINGLE_ALGO_FB_HDR_CONVERT",
                          kFbHdrConditionWithMaster)) {
        return false;
    }
    if (edited.size() > size) return false;
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return false;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "master HDR: FB_HDR_CONVERT condition + MASTER (%zu -> %zu bytes)",
                        end, edited.size());
    return true;
}

constexpr char kXpanMfnrMarker[] = "/data/user/0/com.oplus.camera/files/jiege/xpan_offline_mfnr";

// replaceInModeCondition lives in decision_cond.cpp (shared with hasselblad_tags.cpp).

// XPAN white-haze fix: OCamHybridRawV3 outputs P010 without IPE GAMMAY/HDR2SDR on single-camera
// lafa (camera 2/3). Route APS_CAPMODE_XPAN_PARALLEL away from HybridRaw/HDRTransform/BasicTone
// onto ALGO_OFFLINE_MFNR (RAW10, 6-frame MFNR -> crisp SDR) under marker xpan_raw_mfnr.
bool patchXpanOfflineMfnr(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return false;
    if (access(kXpanMfnrMarker, F_OK) != 0) return false;
    char *text = static_cast<char *>(*buffer);
    const size_t size = static_cast<size_t>(length);
    size_t end = 0;
    for (size_t i = size; i > 0; i--) {
        if (text[i - 1] == '}') { end = i; break; }
    }
    if (end == 0 || !contains(text, end, "\"mode\":\"ALGO_OFFLINE_MFNR\"")) return false;
    std::string edited(text, end);
    bool skipHybrid = replaceInModeCondition(edited, "PREREQUISITES_HYBRIDRAW",
                                             "\"APS_CAPMODE_XPAN_PARALLEL\"", "\"APS_CAPMODE_NONE\"");
    bool addOffline = replaceInModeCondition(
        edited, "ALGO_OFFLINE_MFNR",
        "\"eq\":[\"captureMode\",\"APS_CAPMODE_ID_PHOTO\"]",
        "\"eq\":[\"captureMode\",\"APS_CAPMODE_ID_PHOTO\"],"
        "\"eq3\":[\"captureMode\",\"APS_CAPMODE_XPAN_PARALLEL\"]");
    bool skipHdrPar = replaceInModeCondition(edited, "SINGLE_ALGO_HDR_TRANSFROM",
                                             "\"APS_CAPMODE_XPAN_PARALLEL\"", "\"APS_CAPMODE_NONE\"");
    bool skipHdrLeg = replaceInModeCondition(edited, "SINGLE_ALGO_HDR_TRANSFROM",
                                             "\"APS_CAPMODE_XPAN\"", "\"APS_CAPMODE_NONE\"");
    bool skipTone = replaceInModeCondition(edited, "SINGLE_ALGO_BASIC_TONE",
                                           "\"APS_CAPMODE_XPAN_PARALLEL\"", "\"APS_CAPMODE_NONE\"");
    if (!skipHybrid || !addOffline) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
                            "xpan MFNR patch incomplete: skipHybrid=%d addOffline=%d",
                            skipHybrid, addOffline);
        return false;
    }
    if (edited.size() > size) return false;
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return false;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "xpan MFNR patched: skipHybrid=%d addOffline=%d skipHdr=%d/%d skipTone=%d (%zu -> %zu bytes)",
                        skipHybrid, addOffline, skipHdrPar, skipHdrLeg, skipTone, end, edited.size());
    return true;
}

constexpr char kXpanRawCaseMarker[] = "/data/user/0/com.oplus.camera/files/jiege/xpan_raw_case";
constexpr char kXpanRaw16ProbeMarker[] =
    "/data/user/0/com.oplus.camera/files/jiege/xpan_raw16_probe";
constexpr char kXpanCompareHpMarker[] =
    "/data/user/0/com.oplus.camera/files/jiege/xpan_raw16_compare_hp";
constexpr int kApsAiHighPixelCaptureMode = 28;

// On lafa APS can decrypt the decision config before XPAN enters its session.
// Default: remove XPAN's HQRAW branch at decrypt time, so XPAN falls through to the binning node
// (fType 63). The only user switch is "放宽真 50MP": while it is on, XpanPort writes
// files/jiege/xpan_limits with the four thresholds and this function lets XPAN enter HQRAW under
// those comparisons (see xpan_limits.h). No limits file -> stock 63 behaviour, byte for byte.
// The settings app writes the four user thresholds here only while the switch is on.
bool readXpanLimits(xpan_limits::Values *values) {
    FILE *file = std::fopen(xpan_limits::kLimitsPath, "r");
    if (file == nullptr) return false;
    char text[512];
    const size_t got = std::fread(text, 1, sizeof text - 1, file);
    std::fclose(file);
    text[got] = '\0';
    return xpan_limits::parse(text, values);
}

// The unstaged ODM config includes whitespace between JSON tokens.
void compactDecisionJson(std::string &text) {
    bool quoted = false;
    bool escaped = false;
    size_t write = 0;
    for (const char c : text) {
        if (!quoted && (c == ' ' || c == '\n' || c == '\r' || c == '\t')) continue;
        text[write++] = c;
        if (escaped) {
            escaped = false;
        } else if (quoted && c == '\\') {
            escaped = true;
        } else if (c == '"') {
            quoted = !quoted;
        }
    }
    text.resize(write);
}

bool patchXpanSkipHqraw(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return false;
    const bool lafa = isLafaModel();
    if (!lafa && access(kXpanRawCaseMarker, F_OK) != 0) return false;
    char *text = static_cast<char *>(*buffer);
    const size_t size = static_cast<size_t>(length);
    size_t end = 0;
    for (size_t i = size; i > 0; i--) {
        if (text[i - 1] == '}') { end = i; break; }
    }
    constexpr char kHqrawMode[] = "ALGO_HYBRIDRAW_MASTER_HQRAW";
    if (end == 0 || !contains(text, end, "\"ALGO_HYBRIDRAW_MASTER_HQRAW\"")) return false;
    std::string edited(text, end);
    // lafa 上永远先压紧：ODM 原文是多行（锚点会跨行），设备上是 App 重序列化过的紧凑副本。
    // 压紧腾出的空间给用户阈值编辑（+365 B）；放不下就退回“删 XPAN 分支”（默认 63）。
    if (lafa) compactDecisionJson(edited);
    const char *reason = "XPAN removed";
    bool changed = false;
    if (lafa) {
        xpan_limits::Values limits;
        if (readXpanLimits(&limits)) {
            std::string userLimits = edited;
            if (xpan_limits::apply(userLimits, limits) && userLimits.size() <= size) {
                edited.swap(userLimits);
                changed = true;
                reason = "user thresholds";
                __android_log_print(ANDROID_LOG_INFO, kTag,
                                    "xpan limits: iso=%d lux=%d night=%d drc=%.1f (%zu -> %zu bytes)",
                                    limits.iso, limits.lux, limits.night,
                                    limits.drcTenths / 10.0, end, edited.size());
            } else {
                static std::atomic<int> relaxMissed{0};
                if (relaxMissed.fetch_add(1) < 4) {
                    hookProbe("xpan limits: anchor missing or no room, falling back to 63");
                }
            }
        } else if (access(xpan_limits::kLimitsPath, F_OK) == 0) {
            // File present but unreadable/incomplete: make that distinct from "switch off" in logs.
            static std::atomic<int> invalidLimits{0};
            if (invalidLimits.fetch_add(1) < 4) {
                hookProbe("xpan limits: invalid marker, using 63");
            }
        }
        if (!changed) {
            changed = replaceInModeCondition(edited, kHqrawMode, xpan_limits::branchFrom(), "");
        }
    } else {
        changed = replaceInModeCondition(edited, kHqrawMode, "\"APS_CAPMODE_XPAN_PARALLEL\"",
                                         "\"APS_CAPMODE_NONE\"");
    }
    if (!changed) {
        static std::atomic<int> missed{0};
        if (missed.fetch_add(1) < 4) hookProbe("xpan skip HQRAW: XPAN branch anchor missing");
        return false;
    }
    if (edited.size() > size) {
        static std::atomic<int> noRoom{0};
        if (noRoom.fetch_add(1) < 4) hookProbe("xpan HQRAW patch no room");
        return false;
    }
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return false;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "xpan HQRAW patched (%s): %zu -> %zu bytes",
                        reason, end, edited.size());
    return true;
}

// TEMP (XPAN fType 60 排查): does the decrypt hook actually see the APS decision config, and does
// that config still carry the HQRAW node / the XPAN capture mode? File-based because this HAL's
// __android_log_print output does not reach logcat on this device. Remove with the rest of the probe.
static std::atomic<int> gDecryptProbeCount{0};

void hookDecryptBuff(void **buffer, int length) {
    if (!originalDecryptBuff) return;
    originalDecryptBuff(buffer, length);
    if (buffer && *buffer && length > 0) {
        const int n = gDecryptProbeCount.fetch_add(1);
        if (n < 16) {
            const char *t = static_cast<const char *>(*buffer);
            char probe[192];
            std::snprintf(probe, sizeof probe, "decrypt#%d len=%d multiAlgo=%d hqraw=%d xpanpar=%d xpanraw=%d",
                          n, length,
                          contains(t, static_cast<size_t>(length), "\"multiAlgo\"") ? 1 : 0,
                          contains(t, static_cast<size_t>(length), "ALGO_HYBRIDRAW_MASTER_HQRAW") ? 1 : 0,
                          contains(t, static_cast<size_t>(length), "APS_CAPMODE_XPAN_PARALLEL") ? 1 : 0,
                          contains(t, static_cast<size_t>(length), "APS_CAPMODE_XPAN") ? 1 : 0);
            hookProbe(probe);
        }
    }
    // 每个补丁都 malloc 一块新缓冲再替换 *buffer，约定是「只分配、不释放，调用方持有」。
    // 调用链（libAlgoProcess 的 json_object_from_fd_ex）只在最后 printbuf_free 一次，释放的是
    // **最后交回的那一块**，所以中间每替换一次就漏一块（REA 证据：apsDecryptBuff 0x7b71a4 只写
    // 不回收入口块；json_object_from_fd_ex 0x7b69e8 尾部 printbuf_free(pb)）。这里只回收我们
    // 自己 malloc 的上一块，把「n 次替换漏 n 块」压到「最多漏原厂一块」。
    //
    // 三条不能碰：入口块可能是别的调用方的栈/静态缓冲；原厂 decode 出来的块所有权在这一层之外，
    // 保守不 free；最后一块必须留给调用方 free，提前释放就是双重释放。
    void *owned = nullptr;
    auto apply = [&](auto patch) {  // 有的补丁返回 void、有的返回 bool（是否改动），签名不统一
        void *before = *buffer;
        patch(buffer, length);
        if (*buffer == before) return;
        if (before == owned) std::free(before);
        owned = *buffer;
    };
    apply(relaxDecisionConfig);
    apply(injectHasselbladTags);
    apply(patchApsBracket);
    apply(patchApsEvList);
    apply(patchApsHqrawLive);
    apply(patchApsHqrawForce);
    apply(patchApsHqrawWideZoom);
    apply(patchApsTele54Binning);
    apply(patchApsSatRange);
    apply(patchMasterHdrCase);
    apply(patchMasterFbHdr);
    apply(patchMasterRequestFormat);
    apply(patchMasterFrames);
    apply(patchXpanOfflineMfnr);
    apply(patchXpanSkipHqraw);
    if (decryptDumps.load() < 16) dumpDecrypted(buffer, length);
}

// ---- master capture as photo mode: the decision engine's own mode mapping -----------------------
//
// Every condition of the decision tree compares captureMode against APS_CAPMODE_* values, and the
// HDR nodes (singleAlgo FB_HDR_CONVERT / HDR_TRANSFROM) are only appended for the photo modes. The
// tree is compiled at load, so editing the json text has no effect; the mode value itself can still
// be redirected here. libAlgoInterface imports android::getAPSCapMode(string, int) from
// libAlgoProcess, so answering "common" for "professional" makes the whole tree treat a master
// capture as a normal photo capture. Gate: files/jiege/master_photo_case.
constexpr char kPhotoCaseMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_photo_case";

using GetCapModeFn = int (*)(const std::string &, int);
GetCapModeFn originalGetCapMode = nullptr;
std::atomic<bool> photoCaseLogged{false};

// 11-11: the app can now report the master mode as "master" (capmode 33) so the session is set up
// with 10-bit P010 surfaces, but the decision config of this ROM has no master case. Mapping the
// *decision's* view back to "professional" keeps the app-side master pipeline while letting the
// existing master case swap (master_proxdr_case) pick the photo 2DOL result. Gate: master_case_pro.
constexpr char kMasterCaseProMarker[] = "/data/user/0/com.oplus.camera/files/jiege/master_case_pro";
std::atomic<bool> masterCaseProLogged{false};

int hookedGetCapMode(const std::string &modeName, int cameraId) {
    int value = originalGetCapMode ? originalGetCapMode(modeName, cameraId) : 0;
    if (modeName == "master" && access(kMasterCaseProMarker, F_OK) == 0) {
        int professional = originalGetCapMode ? originalGetCapMode("professional", cameraId) : value;
        if (!masterCaseProLogged.exchange(true)) {
            __android_log_print(ANDROID_LOG_INFO, kTag,
                                "master case as professional: master=%d -> professional=%d (camera %d)",
                                value, professional, cameraId);
        }
        return professional;
    }
    if (access(kPhotoCaseMarker, F_OK) != 0) return value;
    // 11-11: the master mode can now be reported to APS as "master" (the app's ApsDataConvert does
    // that once isSupportMasterModeV1 answers true), so the redirect has to cover both names.
    if (modeName != "professional" && modeName != "master") return value;
    int common = originalGetCapMode ? originalGetCapMode("common", cameraId) : value;
    if (!photoCaseLogged.exchange(true)) {
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "master photo case: %s=%d -> common=%d (camera %d)",
                            modeName.c_str(), value, common, cameraId);
    }
    return common;
}

bool patchInsn32(uintptr_t site, uint32_t expected, uint32_t patched, const char *label,
                   const char *verb = "PATCHED") {
    auto *insn = reinterpret_cast<uint32_t *>(site);
    char msg[192];
    if (*insn != expected) {
        std::snprintf(msg, sizeof msg, "%s SKIP at %p: got 0x%08x != 0x%08x",
                      label, insn, *insn, expected);
        hookProbe(msg);
        __android_log_print(ANDROID_LOG_INFO, kTag, "%s", msg);
        return false;
    }
    long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) pageSize = 4096;
    uintptr_t pageStart = site & ~static_cast<uintptr_t>(pageSize - 1);
    if (mprotect(reinterpret_cast<void *>(pageStart), static_cast<size_t>(pageSize),
                 PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        std::snprintf(msg, sizeof msg, "%s mprotect RWX FAILED at %p", label, insn);
        hookProbe(msg);
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s", msg);
        return false;
    }
    *insn = patched;
    __builtin___clear_cache(reinterpret_cast<char *>(site), reinterpret_cast<char *>(site + 4));
    mprotect(reinterpret_cast<void *>(pageStart), static_cast<size_t>(pageSize),
             PROT_READ | PROT_EXEC);
    std::snprintf(msg, sizeof msg, "%s %s at %p: 0x%08x -> 0x%08x",
                  label, verb, insn, expected, *insn);
    hookProbe(msg);
    __android_log_print(ANDROID_LOG_INFO, kTag, "%s", msg);
    return true;
}

// ---- XPAN HDR-transform instruction patches: only while XPAN is the active mode ----------------
//
// These 9 sites in libAlgoInterface.so change how the HDR / hybrid-RAW nodes treat the XPAN cap
// mode. They are process-global: once written, a normal photo in the same process also runs the
// XPAN branch, which skips the HDR->SDR conversion (CVTM / lightUp 0) and writes a linear frame —
// the 0.9x "dark photo" signature (hdrStat 1 / lightUp 0 / cvtm -1).
//
// Round 268: they are no longer applied when the library loads. Java (XpanHdrGate) calls
// nativeSetXpan(true) when the camera switches into XPAN and nativeSetXpan(false) when it leaves,
// so outside XPAN the bytes are stock. See docs/xpan-hdr-patch-scope-handoff.md.

struct XpanHdrSite {
    const char *symbol;
    uintptr_t offset;
    uint32_t original;
    uint32_t patched;
    const char *label;
};

// Offsets are relative to the dlsym()'d function. They follow camera 7.006.424
// (RMX5200_17.0.2.300, libAlgoInterface.so sha256 4c05e556...); the 7.006.120 build had
// hybridRawGetMetadataV3 +0x8088, doBasicToneProcessV1 +0x2f0c / +0x5988, everything else the
// same. A layout drift is recovered by the unique-word scan in locateXpanHdrSite().
static const XpanHdrSite kXpanHdrSites[] = {
    {"_ZN7android20hdrTransformRegisterEPNS_15AlgoProcessDataE", 0xd9c,
     0xd2c008cb, 0xd2c0084b, "xpan hdrTransformRegister(odtOnly)"},
    {"_ZN7android22hdrTransformProcessSrcEPNS_15AlgoProcessDataE", 0x18d4,
     0xd280202b, 0xd280002b, "xpan hdrTransformProcessSrc(d8Mask)"},
    {"_ZN7android22hdrTransformProcessSrcEPNS_15AlgoProcessDataE", 0x1934,
     0x1a9f3529, 0x52800029, "xpan hdrTransformProcessSrc(GammaEnable)"},
    {"_ZN7android24hdrTransformProcessFinalEPNS_15AlgoProcessDataE", 0x1b7c,
     0xd2c008cb, 0xd2c0084b, "xpan hdrTransformProcessFinal(GammaEnable)"},
    {"_ZN7android22hdrTransformRefProcessEPNS_15AlgoProcessDataE", 0x1c5c,
     0x7100093f, 0x7100053f, "xpan hdrTransformRefProcess(GammaEnable)"},
    {"_ZN7android24hybridRawProcessStageOneEPNS_15AlgoProcessDataE", 0x164,
     0xf2c004c9, 0xf2c00449, "xpan hybridRawProcessStageOne(nonProf)"},
    {"_ZN7android22hybridRawGetMetadataV3EPNS_15AlgoProcessDataEiP17HybridRawMetadata", 0x8118,
     0xf2c004cb, 0xf2c0044b, "xpan hybridRawGetMetadataV3(nonProf)"},
    {"_ZN7android20doBasicToneProcessV1EPNS_15OCamBasicToneV1EPNS_15AlgoProcessDataEiRKNSt3__16vectorINS4_12basic_stringIcNS4_11char_traitsIcEENS4_9allocatorIcEEEENS9_ISB_EEEEi",
     0x3028, 0xf2c00cc9, 0xf2c00c49, "xpan doBasicToneProcessV1(emCamMode)"},
    {"_ZN7android20doBasicToneProcessV1EPNS_15OCamBasicToneV1EPNS_15AlgoProcessDataEiRKNSt3__16vectorINS4_12basic_stringIcNS4_11char_traitsIcEENS4_9allocatorIcEEEENS9_ISB_EEEEi",
     0x4ad0, 0x72b18009, 0x72b08009, "xpan doBasicToneProcessV1(algo84)"},
};

static constexpr size_t kXpanHdrSiteCount = sizeof(kXpanHdrSites) / sizeof(kXpanHdrSites[0]);

static std::mutex gXpanHdrLock;
static void *gXpanHdrHandle = nullptr;
static bool gXpanHdrApplied = false;
static bool gXpanHdrSiteApplied[kXpanHdrSiteCount] = {};
// Address each site was actually patched at (0 = never patched). Kept per site because an OTA can
// move the instruction inside its function, so restoring has to use the address that was written.
static uintptr_t gXpanHdrSiteAt[kXpanHdrSiteCount] = {};
static std::atomic<bool> gXpanHdrWanted{false};

// The exported symbol sizes in this library are unreliable (hdrTransformRefProcess reports 308 bytes
// for a function whose patched instruction sits at +0x1c5c), so the fallback below looks in a small
// window around the recorded offset instead of trusting a symbol extent. 8 KB either way covers every
// drift seen so far (7.006.424 moved two sites by 0x90 / 0x11c and one by -0xeb8).
constexpr uintptr_t kXpanHdrScanRadius = 0x2000;

// Exact instruction word at the recorded offset, or — after a layout change — the single identical
// word within the scan window. More than one hit means the position cannot be told apart, and the
// site is left alone rather than patched at a guess.
static bool locateXpanHdrSite(uintptr_t nominal, uint32_t original, uintptr_t *found) {
    if (*reinterpret_cast<const uint32_t *>(nominal) == original) {
        *found = nominal;
        return true;
    }
    uintptr_t hit = 0;
    for (uintptr_t at = nominal - kXpanHdrScanRadius; at <= nominal + kXpanHdrScanRadius; at += 4) {
        if (*reinterpret_cast<const uint32_t *>(at) != original) continue;
        if (hit != 0) return false;
        hit = at;
    }
    if (hit == 0) return false;
    *found = hit;
    return true;
}

// TEMPORARY BISECT PROBE (remove once the XPAN colour bug is settled): a hex bitmask in
// files/jiege/xpan_hdr_mask narrows which of the 9 sites are applied, so the sites can be bisected
// without a rebuild (bit0 = hdrTransformRegister(odtOnly) … bit8 = doBasicToneProcessV1(algo84)).
// No file -> every site, i.e. the shipping behaviour.
constexpr char kXpanHdrMaskMarker[] = "/data/user/0/com.oplus.camera/files/jiege/xpan_hdr_mask";

static unsigned xpanHdrMask() {
    int fd = open(kXpanHdrMaskMarker, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0xffffffffu;
    char buf[16] = {0};
    ssize_t n = read(fd, buf, sizeof buf - 1);
    close(fd);
    if (n <= 0) return 0xffffffffu;
    return static_cast<unsigned>(strtoul(buf, nullptr, 16));
}

// Applies (or removes) the sites the mask selects. Caller holds gXpanHdrLock.
static void applyXpanHdrSitesLocked(bool apply) {
    if (!gXpanHdrHandle) return;
    if (apply == gXpanHdrApplied) return;
    const unsigned mask = xpanHdrMask();
    for (size_t index = 0; index < kXpanHdrSiteCount; ++index) {
        const XpanHdrSite &site = kXpanHdrSites[index];
        void *fn = dlsym(gXpanHdrHandle, site.symbol);
        if (!fn) {
            __android_log_print(ANDROID_LOG_WARN, kTag, "%s symbol not found", site.label);
            continue;
        }
        const uintptr_t nominal = reinterpret_cast<uintptr_t>(fn) + site.offset;
        const bool want = apply && ((mask >> index) & 1u) != 0;
        if (want && !gXpanHdrSiteApplied[index]) {
            uintptr_t at = 0;
            if (!locateXpanHdrSite(nominal, site.original, &at)) {
                // Log the mismatch exactly like before (the word found at the recorded offset), so an
                // unpatched site stays visible in native_probe.log.
                patchInsn32(nominal, site.original, site.patched, site.label, "PATCHED");
                continue;
            }
            gXpanHdrSiteApplied[index] = patchInsn32(at, site.original, site.patched, site.label, "PATCHED");
            if (!gXpanHdrSiteApplied[index]) continue;
            gXpanHdrSiteAt[index] = at;
            if (at != nominal) {
                char moved[160];
                std::snprintf(moved, sizeof moved, "%s moved +0x%zx -> +0x%zx", site.label,
                              static_cast<size_t>(site.offset),
                              static_cast<size_t>(at - reinterpret_cast<uintptr_t>(fn)));
                hookProbe(moved);
                __android_log_print(ANDROID_LOG_INFO, kTag, "%s", moved);
            }
        } else if (!want && gXpanHdrSiteApplied[index]) {
            const uintptr_t at = gXpanHdrSiteAt[index] ? gXpanHdrSiteAt[index] : nominal;
            patchInsn32(at, site.patched, site.original, site.label, "RESTORED");
            gXpanHdrSiteApplied[index] = false;
            gXpanHdrSiteAt[index] = 0;
        }
    }
    gXpanHdrApplied = apply;
    char msg[128];
    std::snprintf(msg, sizeof msg, "xpan hdr transform patches %s (mask=0x%03x)",
                  apply ? "on" : "off", mask);
    hookProbe(msg);
    __android_log_print(ANDROID_LOG_INFO, kTag, "%s", msg);
}

// Called when libAlgoInterface is loaded: remember the handle and catch up with the current mode.
void installXpanHdrTransform(void *handle) {
    if (!handle) return;
    gXpanHdrHandle = handle;
    if (gXpanHdrWanted.load()) {
        std::lock_guard<std::mutex> guard(gXpanHdrLock);
        applyXpanHdrSitesLocked(true);
    }
}

// Called from XpanHdrGate on every camera mode change (true = XPAN is now the active mode).
void setXpanHdrTransform(bool on) {
    gXpanHdrWanted = on;
    std::lock_guard<std::mutex> guard(gXpanHdrLock);
    applyXpanHdrSitesLocked(on);
}

extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_xpan_XpanHdrGate_nativeSetXpan(JNIEnv *, jclass, jboolean on) {
    setXpanHdrTransform(on == JNI_TRUE);
}

std::atomic<uintptr_t> gAlgoInterfaceBase{0};

// 7.006.424 (RMX5200_17.0.2.300) re-laid out libAlgoInterface's .bss. Measured by mapping the
// adrp/add references of hybridRawProcessStageOneRawAlign between the two builds: the face-mask
// slot went .bss+0x20adb0 -> +0x20afa0, the sky-mask slot +0x20ae58 -> +0x20b048 (the pair keeps
// its exact 0xA8 spacing), and hybridRawProcessStageOne shifts the globals it shares with the old
// build the same way. NOTE: the shift is NOT one global constant for the whole image - the
// .bss+0x209e** band moved by +0x7F0 - so a new slot must be re-derived, not assumed.
//
// Keeping the 7.006.120 numbers on 7.006.424 allocated the two remap tables into unrelated globals,
// so capMode 34 kept handing Stage1PostProcCl NULL mask handles and the camera died inside
// HwImageBuffer::getStride() (SIGSEGV fault 0x18, thread g_n0, latched 1024x768 = the mask size).
// A plain photo taken earlier in the same session used to hide this, because the stock photo path
// allocates the real static tables and XPAN simply reused them - hence "only crashes sometimes".
constexpr uintptr_t kAlgoBssShift424 = 0x1f0;
// The .bss start moved as well (120: 0x4b96160, 424: 0x4b7e970), so the +0x1F0 has to be applied
// to the .bss-RELATIVE offset, never to the file vaddr. Getting this wrong still lands inside .bss
// (so the write appears to work) but hits an unrelated global - that is exactly how the
// light_up_coeff fallback missed its slot and hybridRawProcessStageOne died in the float-join
// helper with a NULL array (fault 0x0, thread CapThread).
constexpr uintptr_t kAlgoBssVaddr120 = 0x4b96160;
constexpr uintptr_t kAlgoBssVaddr424 = 0x4b7e970;
constexpr uintptr_t kAlgoRawAlignVaddr120 = 0x1fd11d8;
constexpr uintptr_t kAlgoRawAlignVaddr424 = 0x1f7b470;
// Written once by the library-load callback, read from capture threads: keep them atomic so the
// publication is well defined rather than relying on dlopen ordering.
std::atomic<uintptr_t> gAlgoInterfaceBssShift{0};
std::atomic<uintptr_t> gAlgoInterfaceBssVaddr{0};
std::atomic<bool> gAlgoInterfaceGlobalsKnown{false};

// .bss-relative offsets (7.006.120 numbering), each checked against the 7.006.424 build:
//   face/sky - hybridRawProcessStageOneRawAlign references bss+0x20adb0 / bss+0x20ae58 in 120 and
//              bss+0x20afa0 / bss+0x20b048 in 424; the pair keeps its exact 0xA8 spacing
//   lightUp  - hybridRawProcessStageOne loads [0x4d8bac0] (= bss+0x20d150 = 0x20cf60 + 0x1F0)
//              right before the light_up_coeff wrapper call
constexpr uintptr_t kBssFaceMask = 0x20adb0;
constexpr uintptr_t kBssSkyMask = 0x20ae58;
constexpr uintptr_t kBssLightUp = 0x20cf60;
constexpr uintptr_t kBssApsBlack = 0x20d15c;
constexpr uintptr_t kBssApplyBlack = 0x211180;
// Probe-only slot (7.006.120 file vaddr 0x4da3200) holding the HybridRaw output descriptor pointer.
constexpr uintptr_t kBssHybridRawOut = 0x20d0a0;

/** .bss-relative offset (7.006.120 numbering) -> address in the running image.
 *  Null when the loaded build is one we have no offsets for, so callers do nothing instead of
 *  writing into an unrelated global. */
static void *algoGlobal(uintptr_t bssOffset120) {
    const uintptr_t base = gAlgoInterfaceBase.load(std::memory_order_relaxed);
    if (!base || !gAlgoInterfaceGlobalsKnown.load(std::memory_order_relaxed)) return nullptr;
    return reinterpret_cast<void *>(base +
                                    gAlgoInterfaceBssVaddr.load(std::memory_order_relaxed) +
                                    bssOffset120 +
                                    gAlgoInterfaceBssShift.load(std::memory_order_relaxed));
}

using HybridRawGetMetaV3Fn = int (*)(void *, int, void *);
HybridRawGetMetaV3Fn originalHybridRawGetMetaV3 = nullptr;
using XpanGetApsMetadataFn = int (*)(void *, int, void **, size_t *);
XpanGetApsMetadataFn xpanGetApsMetadata = nullptr;

void logXpanSensorCalibration(const void *algoData, int index);

int hookedHybridRawGetMetaV3(void *algoData, int index, void *meta) {
    int ret = originalHybridRawGetMetaV3 ? originalHybridRawGetMetaV3(algoData, index, meta) : 0;
    if (ret == 0 && algoData && meta && index >= 0 && index < 16 && xpanGetApsMetadata &&
        access(kXpanRaw16ProbeMarker, F_OK) == 0) {
        int32_t captureMode = 0;
        std::memcpy(&captureMode, static_cast<const char *>(algoData) + 0x18, sizeof(captureMode));
        if (captureMode == 34 ||
            (captureMode == kApsAiHighPixelCaptureMode && access(kXpanCompareHpMarker, F_OK) == 0)) {
            logXpanSensorCalibration(algoData, index);
        }
    }
    if (meta && access(kXpanRawCaseMarker, F_OK) == 0) {
        if (ret == 0 && algoData &&
            *reinterpret_cast<const int32_t *>(static_cast<const char *>(algoData) + 0x18) == 34 &&
            access(kXpanRaw16ProbeMarker, F_OK) == 0) {
            static std::atomic<unsigned> logged{0};
            if (logged.fetch_add(1, std::memory_order_relaxed) < 24) {
                const char *metadata = static_cast<const char *>(meta);
                float wb[2], matrix[9];
                std::memcpy(wb, metadata + 0x74, sizeof(wb));
                std::memcpy(matrix, metadata + 0x13c, sizeof(matrix));
                char line[256];
                std::snprintf(line, sizeof(line),
                              "xpan-raw16 metadata frame=%d wb=%.4f,%.4f "
                              "ccm=%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f",
                              index, wb[0], wb[1],
                              matrix[0], matrix[1], matrix[2], matrix[3], matrix[4],
                              matrix[5], matrix[6], matrix[7], matrix[8]);
                hookProbe(line);

                int32_t engineFlag = 0;
                float engineBlack[4]{};
                std::memcpy(&engineFlag, metadata + 0x1c, sizeof(engineFlag));
                std::memcpy(engineBlack, metadata + 0x12c, sizeof(engineBlack));
                float halBlack[4]{};
                if (void *apsBlack = algoGlobal(kBssApsBlack)) {
                    // APS copies the four dynamic black-level values here when present.
                    std::memcpy(halBlack, apsBlack, sizeof(halBlack));
                }
                std::snprintf(line, sizeof(line),
                              "xpan-raw-black frame=%d aps=%.2f,%.2f,%.2f,%.2f flag=%d "
                              "engine=%.2f,%.2f,%.2f,%.2f",
                              index, halBlack[0], halBlack[1], halBlack[2], halBlack[3],
                              engineFlag, engineBlack[0], engineBlack[1], engineBlack[2], engineBlack[3]);
                hookProbe(line);
            }
        }
        int32_t *gammaY = reinterpret_cast<int32_t *>(static_cast<char *>(meta) + 0xa170);
        bool wasZero = (gammaY[1] == 0 && gammaY[128] == 0 && gammaY[256] == 0);
        if (wasZero) {
            constexpr double kA = 0.17883277;
            constexpr double kB = 0.28466892;
            constexpr double kC = 0.55991073;
            for (int i = 0; i <= 256; ++i) {
                double l = static_cast<double>(i) / 256.0;
                double v = (l <= 1.0 / 12.0) ? std::sqrt(3.0 * l) : (kA * std::log(12.0 * l - kB) + kC);
                int val = static_cast<int>(std::lround(v * 4095.0));
                if (val < 0) val = 0;
                if (val > 4095) val = 4095;
                gammaY[i] = val;
            }
        }
    }
    return ret;
}

using HybridRawGetInitTypeV3Fn = int (*)(void *);
HybridRawGetInitTypeV3Fn originalHybridRawGetInitTypeV3 = nullptr;

int hookedHybridRawGetInitTypeV3(void *algoData) {
    if (algoData && access(kXpanRawCaseMarker, F_OK) == 0) {
        int32_t *capPtr = reinterpret_cast<int32_t *>(static_cast<char *>(algoData) + 0x18);
        if (*capPtr == 34) {
            *capPtr = 0;
            int ret = originalHybridRawGetInitTypeV3 ? originalHybridRawGetInitTypeV3(algoData) : 1;
            *capPtr = 34;
            return ret;
        }
    }
    return originalHybridRawGetInitTypeV3 ? originalHybridRawGetInitTypeV3(algoData) : 0;
}

using HybridRawGetCaptureModeV3Fn = int (*)(void *);
HybridRawGetCaptureModeV3Fn originalHybridRawGetCaptureModeV3 = nullptr;

int hookedHybridRawGetCaptureModeV3(void *algoData) {
    if (algoData && access(kXpanRawCaseMarker, F_OK) == 0) {
        int32_t *capPtr = reinterpret_cast<int32_t *>(static_cast<char *>(algoData) + 0x18);
        if (*capPtr == 34) {
            *capPtr = 0;
            int ret = originalHybridRawGetCaptureModeV3 ? originalHybridRawGetCaptureModeV3(algoData) : 1;
            *capPtr = 34;
            return ret;
        }
    }
    return originalHybridRawGetCaptureModeV3 ? originalHybridRawGetCaptureModeV3(algoData) : 0;
}

using GetOcamSegmentNodeFn = void *(*)(void *, const void *);
GetOcamSegmentNodeFn originalGetOcamSegmentNode = nullptr;
using OplusSegmentRegisterFn = int (*)(void *);
OplusSegmentRegisterFn originalOplusSegmentRegister = nullptr;
using OplusSegmentGetInfoFn = int (*)(void *);
OplusSegmentGetInfoFn originalOplusSegmentGetInfo = nullptr;
using OplusSegmentProcessFn = int (*)(void *);
OplusSegmentProcessFn originalOplusSegmentProcess = nullptr;
using HybridRawStageOneFn = int (*)(void *);
HybridRawStageOneFn originalHybridRawStageOne = nullptr;

thread_local bool gSegNodeMissing = false;

void *hookedGetOcamSegmentNode(void *mgr, const void *algoData) {
    void *node = originalGetOcamSegmentNode ? originalGetOcamSegmentNode(mgr, algoData) : nullptr;
    gSegNodeMissing = (node == nullptr);
    return node;
}

int hookedOplusSegmentGetInfo(void *info) {
    gSegNodeMissing = false;
    int ret = originalOplusSegmentGetInfo ? originalOplusSegmentGetInfo(info) : -1;
    if (gSegNodeMissing && info && access(kXpanRawCaseMarker, F_OK) == 0 &&
        originalOplusSegmentRegister) {
        void *algoData = *reinterpret_cast<void *const *>(static_cast<const char *>(info) + 0x20);
        if (algoData) {
            int32_t capMode =
                *reinterpret_cast<const int32_t *>(static_cast<const char *>(algoData) + 0x18);
            if (capMode == 34) {
                originalOplusSegmentRegister(algoData);
                gSegNodeMissing = false;
                ret = originalOplusSegmentGetInfo ? originalOplusSegmentGetInfo(info) : ret;
            }
        }
    }
    return ret;
}

using HybridRawStageOneRawAlignFn = int (*)(void *);
HybridRawStageOneRawAlignFn originalHybridRawStageOneRawAlign = nullptr;
using HybridRawInitRemapTableFn = int (*)(void **, int, int, int, bool);
HybridRawInitRemapTableFn originalHybridRawInitRemapTable = nullptr;

// The remap tables are lazily created from two different threads: the StageOne hook runs on the
// algo thread (g_n0) and the Stage1PostProcCl hook on a CapThread. Serialize the check-and-allocate
// so a cold XPAN capture can never allocate twice (leaking one table and publishing a torn pointer).
static std::mutex gRemapTableLock;

/** Returns the 1024x768 remap table in `slot`, creating it first when empty. `created` reports
 *  whether this call is the one that allocated it. Null when the layout or the symbol is unknown.
 *  Runs on whichever thread reaches the capture path first; the vendor init must not re-enter any
 *  hook that calls this (it does not today, and the mutex is deliberately not recursive). */
static void *ensureRemapTable(void **slot, bool *created) {
    if (created) *created = false;
    if (!slot) return nullptr;
    std::lock_guard<std::mutex> guard(gRemapTableLock);
    if (!*slot && originalHybridRawInitRemapTable) {
        originalHybridRawInitRemapTable(slot, 1024, 768, 1, true);
        if (created && *slot) *created = true;
    }
    return *slot;
}

using CropResizeTwoStepFn = int (*)(void *, void *, void *, void *, float, float, float, float, float,
                                    const void *, const void *, const void *, bool, bool, int);
CropResizeTwoStepFn originalCropResizeTwoStep = nullptr;

int hookedCropResizeTwoStep(void *self, void *inBuf, void *outBuf, void *inParams,
                              float f0, float f1, float f2, float f3, float f4,
                              const void *hdrRect, const void *hdrSize1, const void *hdrSize2,
                              bool b1, bool b2, int i) {
    if (b1 && inParams && access(kXpanRawCaseMarker, F_OK) == 0) {
        const char *p = static_cast<const char *>(inParams);
        static const size_t kOffsets[] = {0x128, 0x1d0, 0x908, 0x918, 0x920, 0x928};
        for (size_t off : kOffsets) {
            if (*reinterpret_cast<void *const *>(p + off) == nullptr) {
                b1 = false;
                break;
            }
        }
    }
    return originalCropResizeTwoStep
               ? originalCropResizeTwoStep(self, inBuf, outBuf, inParams, f0, f1, f2, f3, f4,
                                           hdrRect, hdrSize1, hdrSize2, b1, b2, i)
               : -1;
}

// Temporary diagnostic for the lafa HybridRaw build d91e5eff5454. Its Image
// header carries the actual format and geometry seen by the algorithm.
thread_local bool gXpanRaw16Probe = false;

struct XpanRaw16ProbeScope {
    explicit XpanRaw16ProbeScope(int capMode)
        : previous(gXpanRaw16Probe) {
        const bool xpanOrHpControl = capMode == 34 ||
            (capMode == kApsAiHighPixelCaptureMode && access(kXpanCompareHpMarker, F_OK) == 0);
        gXpanRaw16Probe = xpanOrHpControl && access(kXpanRaw16ProbeMarker, F_OK) == 0;
    }
    ~XpanRaw16ProbeScope() { gXpanRaw16Probe = previous; }
    bool previous;
};

struct HybridRawImageGeometry {
    int32_t format;
    int32_t width;
    int32_t height;
    int32_t stride;
    int32_t scanline;
};

// Probe the host mappings the camera still owns at the synchronous call sites below.
struct XpanColorPlanes {
    uintptr_t y;
    uintptr_t uv;
    int width;
    int height;
    int strideY;
    int strideUV;
};

class XpanReadableMemory {
public:
    XpanReadableMemory() {
        FILE *maps = std::fopen("/proc/self/maps", "re");
        if (!maps) return;
        char line[1024];
        while (std::fgets(line, sizeof(line), maps)) {
            unsigned long begin, end;
            char permission;
            if (std::sscanf(line, "%lx-%lx %c", &begin, &end, &permission) == 3 && permission == 'r') {
                ranges.push_back({begin, end});
            }
        }
        std::fclose(maps);
    }

    template <typename T>
    bool read(uintptr_t address, T &value) const {
        constexpr uintptr_t kUntaggedAddress = 0x00ffffffffffffff;
        address &= kUntaggedAddress;
        const auto match = std::lower_bound(ranges.begin(), ranges.end(), address,
                                            [](const Range &range, uintptr_t addr) {
                                                return range.end <= addr;
                                            });
        if (match == ranges.end() || match->begin > address || match->end - address < sizeof(value)) {
            return false;
        }
        std::memcpy(&value, reinterpret_cast<const void *>(address), sizeof(value));
        return true;
    }

private:
    struct Range {
        uintptr_t begin;
        uintptr_t end;
    };
    std::vector<Range> ranges;
};

void logXpanSensorCalibration(const void *algoData, int index) {
    const XpanReadableMemory memory;
    uintptr_t metadata = 0;
    // Same camera_metadata pointer used by the stock hybridRawGetMetadataV3.
    if (!memory.read(reinterpret_cast<uintptr_t>(algoData) + 0xff8 + index * sizeof(uintptr_t),
                     metadata) || !metadata) return;
    auto *source = reinterpret_cast<void *>(metadata);
    // IDs and int32 types from this lafa build's vendor-tag table.
    constexpr struct {
        uint32_t id;
        const char *name;
    } kTags[] = {
        {0x804d0000, "offset"}, {0x804d0001, "offsetBpp"},
        {0x804d0002, "longOffset"}, {0x804d0003, "shortOffset"},
        {0x804d0006, "shortB"}, {0x804d0007, "shortG"}, {0x804d0008, "shortR"},
        {0x804d0009, "longB"}, {0x804d000a, "longG"}, {0x804d000b, "longR"},
        {0x80cb0002, "qtiModeIndex"}, {0x80cb000e, "qtiDynamicModeSwitch"},
        {0x8119003e, "oplusOperationMode"}, {0x81190179, "oplusRequestedModeList"},
        {0x81190178, "oplusMode"}, {0x8119017a, "oplusModeListResult"},
        {0x81190186, "oplusRawValidBits"},
    };
    char line[176];
    unsigned blackTags = 0;
    unsigned modeTags = 0;
    for (const auto &tag : kTags) {
        void *value = nullptr;
        size_t count = 0;
        if (xpanGetApsMetadata(source, static_cast<int>(tag.id), &value, &count) != 0 ||
            !value || count == 0) continue;
        int32_t words[4]{};
        const auto address = reinterpret_cast<uintptr_t>(value);
        bool readable = true;
        for (size_t i = 0; i < std::min(count, size_t{4}); ++i) {
            if (!memory.read(address + i * sizeof(int32_t), words[i])) {
                readable = false;
                break;
            }
        }
        if (!readable) continue;
        std::snprintf(line, sizeof(line), "xpan-sensor frame=%d %s count=%zu words=%d,%d,%d,%d",
                      index, tag.name, count, words[0], words[1], words[2], words[3]);
        hookProbe(line);
        if (tag.id <= 0x804d000b) {
            ++blackTags;
        } else {
            ++modeTags;
        }
    }
    void *tuningMode = nullptr;
    size_t tuningBytes = 0;
    const int tuningStatus = xpanGetApsMetadata(
        source, static_cast<int>(0x80930000u), &tuningMode, &tuningBytes);
    uint32_t tuningHash = 2166136261u;
    bool hashed = tuningStatus == 0 && tuningMode && tuningBytes > 0 && tuningBytes <= 256;
    for (size_t i = 0; hashed && i < tuningBytes; ++i) {
        uint8_t byte = 0;
        hashed = memory.read(reinterpret_cast<uintptr_t>(tuningMode) + i, byte);
        tuningHash = (tuningHash ^ byte) * 16777619u;
    }
    std::snprintf(line, sizeof(line),
                  "xpan-sensor frame=%d blackTags=%u modeTags=%u tuningBytes=%zu tuningHash=%08x",
                  index, blackTags, modeTags, tuningBytes, hashed ? tuningHash : 0);
    hookProbe(line);

    auto readTag = [&](uint32_t tag, size_t expectedCount, auto &result) {
        void *value = nullptr;
        size_t count = 0;
        return xpanGetApsMetadata(source, static_cast<int>(tag), &value, &count) == 0 &&
            value && count == expectedCount && memory.read(reinterpret_cast<uintptr_t>(value), result);
    };
    float dynamicBlack[4]{};
    int32_t dynamicWhite = 0;
    int32_t applyDynamicBlack = -1;
    uint8_t binning = 0;
    int64_t timestamp = 0;
    const bool haveBlack = readTag(ACAMERA_SENSOR_DYNAMIC_BLACK_LEVEL, 4, dynamicBlack);
    const bool haveWhite = readTag(ACAMERA_SENSOR_DYNAMIC_WHITE_LEVEL, 1, dynamicWhite);
    const bool haveBinning = readTag(ACAMERA_SENSOR_RAW_BINNING_FACTOR_USED, 1, binning);
    readTag(ACAMERA_SENSOR_TIMESTAMP, 1, timestamp);
    uint8_t onlineBpc = 0;
    const bool haveOnlineBpc = readTag(0x811901c9, 1, onlineBpc);
    // Same lafa APS flag tested by hybridRawSetProcessParamV3 before copying the four floats.
    if (void *applyBlack = algoGlobal(kBssApplyBlack)) {
        memory.read(reinterpret_cast<uintptr_t>(applyBlack), applyDynamicBlack);
    }
    std::snprintf(line, sizeof(line),
                  "xpan-sensor-cal frame=%d time=%lld black=%d:%.4f,%.4f,%.4f,%.4f white=%d:%d "
                  "binning=%d:%u applyBlack=%d onlineBpc=%d:%u",
                  index, static_cast<long long>(timestamp), haveBlack,
                  dynamicBlack[0], dynamicBlack[1], dynamicBlack[2], dynamicBlack[3],
                  haveWhite, dynamicWhite, haveBinning, static_cast<unsigned>(binning), applyDynamicBlack,
                  haveOnlineBpc, static_cast<unsigned>(onlineBpc));
    hookProbe(line);
}

void logXpanColor(const XpanReadableMemory &memory, const char *stage, const XpanColorPlanes &planes) {
    const auto &[y, uv, width, height, strideY, strideUV] = planes;
    char line[200];
    std::snprintf(line, sizeof(line),
                  "xpan-color %s %dx%d stride=%d/%d mapped=%d/%d",
                  stage, width, height, strideY, strideUV, y != 0, uv != 0);
    hookProbe(line);
    if (!y || !uv || width < 32 || height < 32 || width > 10000 || height > 10000 ||
        strideY < 2 * width || strideUV < 2 * width || strideY > 32768 || strideUV > 32768) {
        return;
    }

    // Each tile covers the same normalized part of the image. Keep raw words so
    // the analysis can distinguish high-bit from low-bit 10-bit packing.
    for (int tileY = 0; tileY < 3; ++tileY) {
        for (int tileX = 0; tileX < 3; ++tileX) {
            unsigned count = 0;
            unsigned ySum = 0, c0Sum = 0, c1Sum = 0;
            unsigned lowBits = 0, highBits = 0;
            for (int row = 1; row <= 5; ++row) {
                int py = (height * (tileY * 6 + row) / 18) & ~1;
                for (int col = 1; col <= 5; ++col) {
                    int px = (width * (tileX * 6 + col) / 18) & ~1;
                    uint16_t luma = 0, chroma[2]{};
                    if (memory.read(y + py * strideY + 2 * px, luma) &&
                        memory.read(uv + py / 2 * strideUV + 2 * px, chroma)) {
                        ySum += luma;
                        c0Sum += chroma[0];
                        c1Sum += chroma[1];
                        lowBits |= (luma | chroma[0] | chroma[1]) & 63;
                        highBits |= (luma | chroma[0] | chroma[1]) >> 10;
                        ++count;
                    }
                }
            }
            std::snprintf(line, sizeof(line),
                          "xpan-color %s tile=%d,%d n=%u Y=%u C0=%u C1=%u low=%u high=%u",
                          stage, tileX, tileY, count, ySum, c0Sum, c1Sum, lowBits, highBits);
            hookProbe(line);
        }
    }
}

using CopyZslMetaFn = int (*)(void *, int);
CopyZslMetaFn originalCopyZslMeta = nullptr;

int hookedXpanCopyZslMeta(void *algoData, int bracketMode) {
    // The stock StageOne P010 dump uses this descriptor just before calling
    // copyZSLMetaData on the production path (libAlgoInterface EC79188D).
    if (gXpanRaw16Probe && gAlgoInterfaceBase.load(std::memory_order_relaxed) &&
        // 0x1fef670 is a 7.006.120 *code* vaddr; on a newer build this probe simply never fires.
        reinterpret_cast<uintptr_t>(__builtin_return_address(0)) ==
            gAlgoInterfaceBase.load(std::memory_order_relaxed) + 0x1fef670) {
        const XpanReadableMemory memory;
        uintptr_t hybridRaw = 0;
        void *descriptorSlot = algoGlobal(kBssHybridRawOut);
        if (descriptorSlot && memory.read(reinterpret_cast<uintptr_t>(descriptorSlot), hybridRaw) &&
            hybridRaw) {
            const uintptr_t descriptor = hybridRaw + 0x500;
            XpanColorPlanes planes{};
            memory.read(descriptor + 0x18, planes.y);
            memory.read(descriptor + 0x48, planes.uv);
            memory.read(descriptor + 0x04, planes.width);
            memory.read(descriptor + 0x08, planes.height);
            memory.read(descriptor + 0x24, planes.strideY);
            memory.read(descriptor + 0x54, planes.strideUV);
            logXpanColor(memory, "hybridraw-out", planes);
        } else {
            hookProbe("xpan-color hybridraw-out descriptor unavailable");
        }
    }
    return originalCopyZslMeta(algoData, bracketMode);
}

using BasicToneV1Fn = int (*)(void *, void *, int, const void *, int);
BasicToneV1Fn originalXpanBasicToneV1 = nullptr;

int hookedXpanBasicToneV1(void *tone, void *data, int mode, const void *paths, int flags) {
    const int capMode = data ? *reinterpret_cast<const int32_t *>(static_cast<const char *>(data) + 0x18) : -1;
    XpanRaw16ProbeScope probe(capMode);
    if (gXpanRaw16Probe) hookProbe("xpan-color BasicTone APS");
    return originalXpanBasicToneV1(tone, data, mode, paths, flags);
}

void logXpanBasicToneImage(const XpanReadableMemory &memory, const char *stage, const void *image) {
    const auto address = reinterpret_cast<uintptr_t>(image);
    HybridRawImageGeometry geometry{};
    if (!image || !memory.read(address + 0x1c, geometry)) return;
    if (geometry.format != 9 && geometry.format != 10) {
        char line[100];
        std::snprintf(line, sizeof(line), "xpan-color %s unsupported format=%d", stage, geometry.format);
        hookProbe(line);
        return;
    }
    XpanColorPlanes planes{0, 0, geometry.width, geometry.height, geometry.stride, 0};
    memory.read(address + 0x38, planes.y);
    memory.read(address + 0x58, planes.uv);
    memory.read(address + 0x48, planes.strideUV);
    logXpanColor(memory, stage, planes);
}

template <int Backend>
struct XpanBasicToneProbe {
    using ProcessFn = int (*)(void *, const void *const *, void *, void *, void *);
    static inline ProcessFn original = nullptr;

    static int call(void *self, const void *const *input, void *output, void *params, void *buffers) {
        if (!gXpanRaw16Probe) return original(self, input, output, params, buffers);
        {
            const XpanReadableMemory memory;
            const void *firstImage = nullptr;
            if (memory.read(reinterpret_cast<uintptr_t>(input), firstImage)) {
                logXpanBasicToneImage(memory, "basictone-in", firstImage);
            }
        }
        const int result = original(self, input, output, params, buffers);
        if (!result) {
            const XpanReadableMemory memory;
            logXpanBasicToneImage(memory, "basictone-out", output);
        }
        return result;
    }

    static void install(HookFunction hook, void *handle) {
        if (!original) {
            hookExport(hook, handle, "_Z12processImagePvP10InputImageP5ImageS_S_",
                       reinterpret_cast<void *>(call), reinterpret_cast<void **>(&original), kTag);
        }
    }
};

void logXpanRawPixels(uintptr_t data, const HybridRawImageGeometry &image, int frame) {
    constexpr int kMaxPatch = 32;
    constexpr int kQuadPatch = 16;
    constexpr unsigned kQuadPhaseSamples = kQuadPatch * kQuadPatch / 4;
    const bool quadBayer = image.format == 31;
    const int patch = quadBayer ? kQuadPatch : kMaxPatch;
    const int grid = quadBayer ? 3 : 9;
    // Match the GPU probe's coordinates and 16x16 sensor footprint for Case 68.
    const int inset = quadBayer ? 0 : patch / 2;
    if (!data || (image.format != 11 && image.format != 31) ||
        image.width < 256 || image.height < 256 || image.width > 10000 ||
        image.height > 10000 || image.stride < 2 * image.width || image.stride > 32768 ||
        image.scanline < image.height) return;

    const XpanReadableMemory memory;
    unsigned frameBits = 0;
    unsigned lsb[6]{};
    unsigned sampled = 0;
    char line[320];
    for (int gy = 0; gy < grid; ++gy) {
        const int py = ((image.height * (gy + 1) / (grid + 1)) - inset) & ~3;
        for (int gx = 0; gx < grid; ++gx) {
            const int px = ((image.width * (gx + 1) / (grid + 1)) - inset) & ~3;
            unsigned sums[16]{};
            uint16_t quadWords[4][kQuadPhaseSamples]{};
            unsigned quadCounts[4]{};
            unsigned minWord = 65535, maxWord = 0;
            int rows = 0;
            for (int y = 0; y < patch; ++y) {
                uint16_t pixels[kMaxPatch];
                if (!memory.read(data + (py + y) * image.stride + px * 2, pixels)) break;
                for (int x = 0; x < patch; ++x) {
                    const unsigned word = pixels[x];
                    sums[(y % 4) * 4 + x % 4] += word;
                    if (quadBayer) {
                        const unsigned phase = ((y % 4) / 2) * 2 + (x % 4) / 2;
                        quadWords[phase][quadCounts[phase]++] = pixels[x];
                    }
                    minWord = std::min(minWord, word);
                    maxWord = std::max(maxWord, word);
                    frameBits |= word;
                    for (int bit = 0; bit < 6; ++bit) lsb[bit] += (word >> bit) & 1;
                }
                ++rows;
            }
            sampled += rows * patch;
            if (rows != patch) continue;
            const int count = (patch / 4) * (patch / 4);
            std::snprintf(line, sizeof(line),
                          "xpan-raw-patch slot=%d grid=%d,%d min=%u max=%u phases="
                          "%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,"
                          "%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f",
                          frame, gx, gy, minWord, maxWord,
                          double(sums[0])/count, double(sums[1])/count, double(sums[2])/count, double(sums[3])/count,
                          double(sums[4])/count, double(sums[5])/count, double(sums[6])/count, double(sums[7])/count,
                          double(sums[8])/count, double(sums[9])/count, double(sums[10])/count, double(sums[11])/count,
                          double(sums[12])/count, double(sums[13])/count, double(sums[14])/count, double(sums[15])/count);
            hookProbe(line);
            if (quadBayer) {
                for (auto &phase : quadWords) std::sort(phase, phase + kQuadPhaseSamples);
                constexpr unsigned kLow = (kQuadPhaseSamples - 1) / 10;
                constexpr unsigned kMid = (kQuadPhaseSamples - 1) / 2;
                constexpr unsigned kHigh = (kQuadPhaseSamples - 1) * 9 / 10;
                std::snprintf(line, sizeof(line),
                              "xpan-raw-quantiles slot=%d grid=%d,%d p10=%u,%u,%u,%u "
                              "p50=%u,%u,%u,%u p90=%u,%u,%u,%u",
                              frame, gx, gy,
                              unsigned(quadWords[0][kLow]), unsigned(quadWords[1][kLow]),
                              unsigned(quadWords[2][kLow]), unsigned(quadWords[3][kLow]),
                              unsigned(quadWords[0][kMid]), unsigned(quadWords[1][kMid]),
                              unsigned(quadWords[2][kMid]), unsigned(quadWords[3][kMid]),
                              unsigned(quadWords[0][kHigh]), unsigned(quadWords[1][kHigh]),
                              unsigned(quadWords[2][kHigh]), unsigned(quadWords[3][kHigh]));
                hookProbe(line);
            }
        }
    }
    std::snprintf(line, sizeof(line),
                  "xpan-raw-packing slot=%d fmt=%d sampled=%u or=%04x set-counts=%u,%u,%u,%u,%u,%u",
                  frame, image.format, sampled, frameBits, lsb[0], lsb[1], lsb[2], lsb[3], lsb[4], lsb[5]);
    hookProbe(line);
}

std::atomic<uintptr_t> gXpanHybridContext{0};
constexpr unsigned kXpanEv0PatchLimit = 24;
std::atomic<unsigned> gXpanEv0PatchCount{kXpanEv0PatchLimit};

using XpanHdrTmcFn = void (*)(void *, void *, void *, void *, void *, void *);
XpanHdrTmcFn originalXpanHdrTmc = nullptr;

using XpanClEngineFn = const void *(*)();
using XpanClReadBufferFn = int (*)(const void *, uintptr_t, uintptr_t, unsigned, size_t, size_t,
                                    void *, unsigned, const void *, void *);
using XpanClReadImageFn = int (*)(const void *, uintptr_t, uintptr_t, unsigned, const size_t *,
                                   const size_t *, size_t, size_t, void *, unsigned, const void *, void *);
XpanClEngineFn xpanClEngine = nullptr;
XpanClReadBufferFn xpanClReadBuffer = nullptr;
XpanClReadImageFn xpanClReadImage = nullptr;

void logXpanRgbBuffer(const XpanReadableMemory &memory, uintptr_t buffer, const char *stage,
                      const char *family = "tmc") {
    if (!buffer) return;

    uint32_t type = 0, memoryType = 0;
    uint64_t width = 0, height = 0;
    uintptr_t storage = 0, data = 0;
    if (!memory.read(buffer, memoryType) || !memory.read(buffer + 0x04, type) ||
        !memory.read(buffer + 0x10, width) || !memory.read(buffer + 0x18, height) ||
        !memory.read(buffer + 0x20, storage) || !storage) return;
    memory.read(storage + 0x10, data);

    const unsigned channels = (type & 3) + 1;
    const unsigned element = (type >> 4) & 15;
    char line[176];
    std::snprintf(line, sizeof(line), "xpan-%s %s type=0x%x %llux%llu mapped=%d memType=%u",
                  family, stage, type, (unsigned long long) width, (unsigned long long) height,
                  data != 0, memoryType);
    hookProbe(line);
    if ((element != 2 && element != 4) || width < 16 || height < 16 ||
        width > 16384 || height > 16384) return;
    if (std::strcmp(family, "ev0") == 0 && (type != 0x2a || memoryType != 1)) return;

    uintptr_t clApi = 0, clQueue = 0, clMem = 0;
    if (!data) {
        if (!xpanClEngine || !xpanClReadBuffer || !xpanClReadImage ||
            (memoryType != 1 && memoryType != 2) ||
            !memory.read(storage + 0x08, clMem) || !clMem) return;
        // The stock copyBufferToCpu/copyImageToCpu use this engine and queue.
        const auto engine = reinterpret_cast<uintptr_t>(xpanClEngine());
        if (!memory.read(engine + 0x38, clApi) || !clApi ||
            !memory.read(engine + 0x50, clQueue) || !clQueue) return;
    }

    const size_t stride = width * channels * element;
    for (unsigned y = 1; y <= 3; ++y) {
        for (unsigned x = 1; x <= 3; ++x) {
            uint32_t words[4]{};
            // Read just one pixel per position. Blocking reads keep the local
            // destination alive and synchronize with prior commands on the stock queue.
            const size_t px = width * x / 4, py = height * y / 4;
            const size_t offset = py * stride + px * channels * element;
            uint8_t pixel[32]{};
            int status = 0;
            if (data) {
                if (!memory.read(data + offset, pixel)) continue;
            } else if (memoryType == 1) {
                status = xpanClReadBuffer(reinterpret_cast<const void *>(clApi), clQueue, clMem,
                                          1, offset, channels * element, pixel, 0, nullptr, nullptr);
            } else {
                const size_t origin[]{px, py, 0};
                const size_t region[]{1, 1, 1};
                status = xpanClReadImage(reinterpret_cast<const void *>(clApi), clQueue, clMem,
                                         1, origin, region, 0, 0, pixel, 0, nullptr, nullptr);
            }
            if (status != 0) {
                std::snprintf(line, sizeof(line), "xpan-%s %s GPU read status=%d", family, stage, status);
                hookProbe(line);
                return;
            }
            for (unsigned c = 0; c < channels; ++c) {
                std::memcpy(&words[c], pixel + c * element, element);
            }
            std::snprintf(line, sizeof(line),
                          "xpan-%s %s tile=%u,%u raw=%08x,%08x,%08x,%08x",
                          family, stage, x, y, words[0], words[1], words[2], words[3]);
            hookProbe(line);
        }
    }
}

using XpanEv0PatchFn = int (*)(void *, int, int, void *);
XpanEv0PatchFn originalXpanEv0Patch = nullptr;

int hookedXpanEv0Patch(void *self, int a, int b, void *task) {
    if (task && gXpanEv0PatchCount.load(std::memory_order_relaxed) < kXpanEv0PatchLimit) {
        const XpanReadableMemory memory;
        const auto address = reinterpret_cast<uintptr_t>(task);
        uintptr_t casePtr = 0, context = 0, buffer = 0;
        int32_t fusionMode = -1;
        int32_t patch[2]{}, output[2]{};
        // GPUHDRFusionPatchProcOp::execute forwards these task fields to hdrFusionPatchProc.
        if (memory.read(address + 0x38, casePtr) && casePtr &&
            memory.read(casePtr + 0x10, context) && context &&
            context == gXpanHybridContext.load(std::memory_order_acquire) &&
            memory.read(casePtr + 0x1c0, fusionMode) && fusionMode == 0 &&
            memory.read(address + 0x40, buffer) && buffer &&
            memory.read(address + 0x6c, patch) && memory.read(address + 0x84, output)) {
            const unsigned sample = gXpanEv0PatchCount.fetch_add(1, std::memory_order_relaxed);
            if (sample < kXpanEv0PatchLimit) {
                float scale = 0;
                memory.read(casePtr + 0x30, scale);
                char stage[96];
                std::snprintf(stage, sizeof(stage), "id=%u p=%d,%d q=%d,%d scale=%.4g",
                              sample, patch[0], patch[1], output[0], output[1], scale);
                logXpanRgbBuffer(memory, buffer, stage, "ev0");
            }
        }
    }
    return originalXpanEv0Patch(self, a, b, task);
}

using XpanEv0InferenceFn = void (*)(void *);
XpanEv0InferenceFn originalXpanEv0Inference = nullptr;

using XpanCase68ProcessFn = int (*)(void *, const void *, const void *, void *);
XpanCase68ProcessFn originalXpanCase68Process = nullptr;

int hookedXpanCase68Process(void *self, const void *images, const void *metadata, void *outputs) {
    const auto expected = gXpanHybridContext.load(std::memory_order_acquire);
    if (self && images && expected && access(kXpanRaw16ProbeMarker, F_OK) == 0 &&
        (gXpanHdrWanted.load() || access(kXpanCompareHpMarker, F_OK) == 0)) {
        const XpanReadableMemory memory;
        const auto instance = reinterpret_cast<uintptr_t>(self);
        const auto vector = reinterpret_cast<uintptr_t>(images);
        uintptr_t context = 0, data = 0, first = 0, end = 0;
        int32_t reference = -1, size[2]{};
        // The stock converter indexes this vector through the EV0 frame map.
        // The later GPU reference index alone does not establish the host slot.
        if (memory.read(instance + 0x10, context) && context == expected &&
            memory.read(instance + 0x4c, reference) && reference >= 0 &&
            memory.read(instance + 0x70, size) && size[0] == 8192 && size[1] == 6144 &&
            memory.read(vector, first) && first && memory.read(vector + sizeof(first), end) &&
            end > first && (end - first) % sizeof(uintptr_t) == 0 &&
            (end - first) / sizeof(uintptr_t) <= 4) {
            gXpanEv0PatchCount.store(0, std::memory_order_relaxed);
            const size_t count = (end - first) / sizeof(uintptr_t);
            int32_t converterModes[2]{};
            memory.read(instance + 0x58, converterModes);
            uintptr_t mapStart = 0, mapEnd = 0;
            int32_t frameMap[4]{-1, -1, -1, -1};
            if (memory.read(context + 0x648, mapStart) && mapStart &&
                memory.read(context + 0x650, mapEnd) && mapEnd > mapStart &&
                (mapEnd - mapStart) % sizeof(int32_t) == 0) {
                const size_t mapCount = std::min((mapEnd - mapStart) / sizeof(int32_t), count);
                for (size_t frame = 0; frame < mapCount; ++frame) {
                    memory.read(mapStart + frame * sizeof(int32_t), frameMap[frame]);
                }
            }
            char line[150];
            std::snprintf(line, sizeof(line),
                          "xpan-host frames=%zu caseRef=%d size=%dx%d modes=%d,%d map=%d,%d,%d,%d",
                          count, reference, size[0], size[1], converterModes[0], converterModes[1],
                          frameMap[0], frameMap[1], frameMap[2], frameMap[3]);
            hookProbe(line);
            for (size_t frame = 0; frame < count; ++frame) {
                if (!memory.read(first + frame * sizeof(data), data) || !data) continue;
                std::snprintf(line, sizeof(line), "xpan-host plane slot=%zu", frame);
                hookProbe(line);
                logXpanRawPixels(data, {31, size[0], size[1], size[0] * 2, size[1]}, static_cast<int>(frame));
            }
        }
    }
    return originalXpanCase68Process(self, images, metadata, outputs);
}

void logXpanReferenceRaw(const XpanReadableMemory &memory, uintptr_t context, int32_t reference) {
    uintptr_t slots = 0, image = 0, storage = 0, clMem = 0;
    uint32_t type = 0, memoryType = 0;
    uint64_t width = 0, height = 0;
    if (!xpanClEngine || !xpanClReadBuffer ||
        !memory.read(context + 0x1e0, slots) || !slots ||
        !memory.read(slots + reference * sizeof(uintptr_t), image) || !image ||
        !memory.read(image, memoryType) || !memory.read(image + 0x04, type) ||
        !memory.read(image + 0x10, width) || !memory.read(image + 0x18, height) ||
        !memory.read(image + 0x20, storage) || !storage ||
        !memory.read(storage + 0x08, clMem) || !clMem) return;

    char line[220];
    std::snprintf(line, sizeof(line), "xpan-ref raw slot=%d type=0x%x memType=%u size=%llux%llu",
                  reference, type, memoryType, (unsigned long long) width, (unsigned long long) height);
    hookProbe(line);
    // Case 68 packs RAW16 into four lanes at one quarter the sensor height.
    if (memoryType != 1 || type != 0x23 || width != 8192 || height != 1536) return;

    const auto engine = reinterpret_cast<uintptr_t>(xpanClEngine());
    uintptr_t clApi = 0, clQueue = 0;
    if (!memory.read(engine + 0x38, clApi) || !clApi ||
        !memory.read(engine + 0x50, clQueue) || !clQueue) return;

    constexpr uint64_t kWidth = 16;
    constexpr uint64_t kRows = 4;
    constexpr unsigned kLanes = 4;
    for (unsigned y = 1; y <= 3; ++y) {
        for (unsigned x = 1; x <= 3; ++x) {
            const uint64_t py = height * y / 4;
            const uint64_t px = (width * x / 4) & ~uint64_t{3};
            unsigned sums[4][kLanes]{};
            for (unsigned row = 0; row < kRows; ++row) {
                uint16_t pixels[kWidth][kLanes]{};
                const size_t offset = ((py + row) * width + px) * sizeof(pixels[0]);
                const int status = xpanClReadBuffer(reinterpret_cast<const void *>(clApi), clQueue, clMem,
                                                    1, offset, sizeof(pixels), pixels, 0, nullptr, nullptr);
                if (status != 0) {
                    std::snprintf(line, sizeof(line), "xpan-ref raw GPU read status=%d", status);
                    hookProbe(line);
                    return;
                }
                for (unsigned col = 0; col < kWidth; ++col)
                    for (unsigned lane = 0; lane < kLanes; ++lane)
                        sums[col % 4][lane] += pixels[col][lane];
            }
            for (unsigned col = 0; col < 4; ++col) {
                const auto &lane = sums[col];
                std::snprintf(line, sizeof(line), "xpan-ref raw tile=%u,%u col=%u lanes=%u,%u,%u,%u",
                              x, y, col, lane[0], lane[1], lane[2], lane[3]);
                hookProbe(line);
            }
        }
    }
}

void hookedXpanEv0Inference(void *self) {
    const auto expected = gXpanHybridContext.load(std::memory_order_acquire);
    if (self && expected && access(kXpanRaw16ProbeMarker, F_OK) == 0 &&
        (gXpanHdrWanted.load() || access(kXpanCompareHpMarker, F_OK) == 0)) {
        const XpanReadableMemory memory;
        const auto instance = reinterpret_cast<uintptr_t>(self);
        uintptr_t context = 0, first = 0, end = 0;
        int32_t reference = -1;
        constexpr size_t kMetadataSize = 0xd100;
        if (memory.read(instance + 0x10, context) && context == expected &&
            memory.read(instance + 0x4c, reference) &&
            memory.read(context + 0x1f8, first) && first &&
            memory.read(context + 0x200, end) && end >= first &&
            (end - first) % kMetadataSize == 0) {
            const size_t frameCount = (end - first) / kMetadataSize;
            if (frameCount <= 16 && reference >= 0 && static_cast<size_t>(reference) < frameCount) {
                for (size_t i = 0; i < frameCount; ++i) {
                    const uintptr_t meta = first + i * kMetadataSize;
                    float wb[2]{}, exposure[4]{};
                    if (!memory.read(meta + 0x74, wb) || !memory.read(meta + 0x80, exposure)) continue;
                    char line[220];
                    std::snprintf(line, sizeof(line),
                                  "xpan-ref meta frame=%zu ref=%d wb=%.4f,%.4f analog=%.4f "
                                  "digital=%.4f iso=%.1f ms=%.3f",
                                  i, reference, wb[0], wb[1],
                                  exposure[0], exposure[1], exposure[2], exposure[3]);
                    hookProbe(line);
                }
                const uintptr_t selected = first + reference * kMetadataSize;
                int32_t modelFrame[4]{};
                if (memory.read(first + 0x28, modelFrame[0]) &&
                    memory.read(first + 0x30, modelFrame[1]) &&
                    memory.read(first + 0x1c, modelFrame[2]) &&
                    memory.read(first + 0x40, modelFrame[3])) {
                    char line[160];
                    std::snprintf(line, sizeof(line),
                                  "xpan-ref modelFrame0 capture=%d sensor=%d blackFlag=%d gainOrder=%d",
                                  modelFrame[0], modelFrame[1], modelFrame[2], modelFrame[3]);
                    hookProbe(line);
                }
                int32_t blackFlag = 0;
                float black[4]{};
                if (memory.read(selected + 0x1c, blackFlag) && memory.read(selected + 0x12c, black)) {
                    char line[176];
                    std::snprintf(line, sizeof(line),
                                  "xpan-ref black flag=%d values=%.4f,%.4f,%.4f,%.4f",
                                  blackFlag, black[0], black[1], black[2], black[3]);
                    hookProbe(line);
                }
                logXpanReferenceRaw(memory, context, reference);
            }
        }
    }
    originalXpanEv0Inference(self);
}

void hookedXpanHdrTmc(void *self, void *a, void *b, void *c, void *d, void *e) {
    // hdrTMC runs on a workflow thread. Match the context recorded by decideCase
    // on the calling thread and check XPAN is still active.
    const auto expected = gXpanHybridContext.load(std::memory_order_acquire);
    if (!self || !expected || access(kXpanRaw16ProbeMarker, F_OK) != 0 ||
        (!gXpanHdrWanted.load() && access(kXpanCompareHpMarker, F_OK) != 0)) {
        originalXpanHdrTmc(self, a, b, c, d, e);
        return;
    }

    const auto instance = reinterpret_cast<uintptr_t>(self);
    const XpanReadableMemory inputMemory;
    uintptr_t context = 0, referenceBase = 0, input = 0;
    int32_t index = -1;
    if (!inputMemory.read(instance + 0x10, context) || context != expected) {
        originalXpanHdrTmc(self, a, b, c, d, e);
        return;
    }
    if (inputMemory.read(instance + 0x4c, index) && index >= 0 && index < 16 &&
        inputMemory.read(context + 0x1f8, referenceBase) && referenceBase) {
        const auto metadata = referenceBase + index * 0xd100;
        // Compare exactly the input codes the stock noise-model and ISP paths use.
        int32_t fusionMode = 0, contextReference = -1, shortReference = -1;
        int32_t captureCode = 0, sensorCode = 0, blackFlag = 0;
        uint8_t useUnitWhiteBalance = 0, ispFlag = 0, useUnitGain = 0;
        float black[4]{}, sensorGain[2]{};
        if (inputMemory.read(instance + 0x1c0, fusionMode) &&
            inputMemory.read(context + 0x3cc, contextReference) &&
            inputMemory.read(context + 0x3d0, shortReference) &&
            inputMemory.read(context + 0x770, useUnitWhiteBalance) &&
            inputMemory.read(context + 0x7f4, ispFlag) &&
            inputMemory.read(context + 0x8b0, useUnitGain) &&
            inputMemory.read(metadata + 0x28, captureCode) &&
            inputMemory.read(metadata + 0x30, sensorCode) &&
            inputMemory.read(metadata + 0x1c, blackFlag) &&
            inputMemory.read(metadata + 0x12c, black) &&
            inputMemory.read(metadata + 0x84, sensorGain[0]) &&
            inputMemory.read(metadata + 0x90, sensorGain[1])) {
            char line[252];
            std::snprintf(line, sizeof(line),
                          "xpan-isp ref=%d contextRef=%d shortRef=%d fusion=%d capture=%d sensor=%d "
                          "blackFlag=%d black=%.4f,%.4f,%.4f,%.4f digital=%.4f gain90=%.4f "
                          "flags770_7f4_8b0=%u,%u,%u",
                          index, contextReference, shortReference, fusionMode, captureCode, sensorCode,
                          blackFlag, black[0], black[1], black[2], black[3], sensorGain[0], sensorGain[1],
                          useUnitWhiteBalance, ispFlag, useUnitGain);
            hookProbe(line);
        }
        float wb[2]{}, ccm[9]{};
        int32_t gammaMid = 0;
        if (inputMemory.read(metadata + 0x74, wb) && inputMemory.read(metadata + 0x13c, ccm)) {
            inputMemory.read(metadata + 0xa170 + 128 * sizeof(int32_t), gammaMid);
            char line[240];
            std::snprintf(line, sizeof(line),
                          "xpan-tmc ref=%d wb=%.4f,%.4f gammaMid=%d "
                          "ccm=%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f",
                          index, wb[0], wb[1], gammaMid,
                          ccm[0], ccm[1], ccm[2], ccm[3], ccm[4], ccm[5],
                          ccm[6], ccm[7], ccm[8]);
            hookProbe(line);
        }
        // hdrFusionLoadData uses +0x50 instead of the main reference only when +0x164 is 6.
        int32_t lensIndex = index, lensSelector = 0;
        const bool haveLensIndex = inputMemory.read(instance + 0x164, lensSelector) &&
            (lensSelector != 6 || inputMemory.read(instance + 0x50, lensIndex)) &&
            lensIndex >= 0 && lensIndex < 16;
        int32_t lensWidth = 0, lensHeight = 0;
        const auto lensMetadata = haveLensIndex ? referenceBase + lensIndex * 0xd100 : 0;
        if (lensMetadata && inputMemory.read(lensMetadata + 0x50, lensWidth) &&
            inputMemory.read(lensMetadata + 0x54, lensHeight) &&
            lensWidth > 0 && lensHeight > 0 && lensWidth <= 1024 && lensHeight <= 1024 &&
            lensWidth * lensHeight <= 1024) {
            const int count = lensWidth * lensHeight;
            char source[100];
            std::snprintf(source, sizeof(source), "xpan-tmc lsc source=%d ref=%d selector=%d",
                          lensIndex, index, lensSelector);
            hookProbe(source);
            for (unsigned channel = 0; channel < 4; ++channel) {
                const auto base = lensMetadata + 0x160 + channel * 0x1000;
                constexpr int kEntriesPerLine = 24;
                for (int start = 0; start < count; start += kEntriesPerLine) {
                    char line[320];
                    int used = std::snprintf(line, sizeof(line),
                        "xpan-tmc lsc %dx%d c=%u start=%d bits=",
                        lensWidth, lensHeight, channel, start);
                    const int limit = std::min(start + kEntriesPerLine, count);
                    for (int i = start; i < limit; ++i) {
                        uint32_t bits = 0;
                        if (!inputMemory.read(base + i * sizeof(bits), bits)) {
                            std::snprintf(line + used, sizeof(line) - used, "%s?",
                                          i == start ? "" : ",");
                            break;
                        }
                        used += std::snprintf(line + used, sizeof(line) - used, "%s%08x",
                                              i == start ? "" : ",", bits);
                    }
                    hookProbe(line);
                }
            }
        }
    }
    if (inputMemory.read(instance + 0x248, input)) logXpanRgbBuffer(inputMemory, input, "in");
    originalXpanHdrTmc(self, a, b, c, d, e);
    const XpanReadableMemory outputMemory;
    uintptr_t output = 0;
    if (outputMemory.read(instance + 0x250, output)) logXpanRgbBuffer(outputMemory, output, "out");
}

using XpanDecideCaseFn = int (*)(void *, const void *, const void *, void *);
XpanDecideCaseFn originalXpanDecideCase = nullptr;

int hookedXpanDecideCase(void *self, const void *metadata, const void *exposures, void *params) {
    const int result = originalXpanDecideCase(self, metadata, exposures, params);
    if (gXpanRaw16Probe && metadata && params) {
        gXpanEv0PatchCount.store(kXpanEv0PatchLimit, std::memory_order_relaxed);
        gXpanHybridContext.store(reinterpret_cast<uintptr_t>(self) + 8, std::memory_order_release);
        const auto *meta = static_cast<const char *>(metadata);
        const auto *input = static_cast<const char *>(params);
        int32_t luxIndex, inputMode, sensorMode, captureMode, cameraMode, remap, frames;
        std::memcpy(&luxIndex, meta + 0x10, sizeof(luxIndex));
        std::memcpy(&inputMode, meta + 0x18, sizeof(inputMode));
        std::memcpy(&sensorMode, meta + 0x1c, sizeof(sensorMode));
        std::memcpy(&captureMode, meta + 0x28, sizeof(captureMode));
        std::memcpy(&cameraMode, meta + 0x30, sizeof(cameraMode));
        std::memcpy(&remap, input + 0x1d90, sizeof(remap));
        std::memcpy(&frames, static_cast<const char *>(self) + 0x6cc, sizeof(frames));
        int32_t ev12 = -1, ev24 = -1;
        if (exposures) {
            const auto *exposureData = static_cast<const char *>(exposures);
            std::memcpy(&ev12, exposureData + 0x14, sizeof(ev12));
            std::memcpy(&ev24, exposureData + 0x18, sizeof(ev24));
        }
        char line[220];
        std::snprintf(line, sizeof(line),
                      "xpan-case selected=%d input=%d sensor=%d capture=%d camera=%d lux=%d "
                      "remap=%d minFrames=%d ev12=%d ev24=%d",
                      result, inputMode, sensorMode, captureMode, cameraMode, luxIndex, remap, frames, ev12, ev24);
        hookProbe(line);
    }
    return result;
}

using HybridRawProcessFn = int (*)(void *, void *, void *, void *, void *);

HybridRawProcessFn originalXpanCoreStage1 = nullptr;

int hookedXpanCoreStage1(void *self, void *input, void *output, void *params, void *buffers) {
    const int result = originalXpanCoreStage1(self, input, output, params, buffers);
    if (gXpanRaw16Probe && self) {
        int32_t selected;
        std::memcpy(&selected, static_cast<const char *>(self) + 0x2274, sizeof(selected));
        char line[96];
        std::snprintf(line, sizeof(line), "xpan-case stage1 result=%d final=%d", result, selected);
        hookProbe(line);
    }
    return result;
}

template <bool Pro50M>
struct XpanRaw16InputProbe {
    static inline HybridRawProcessFn original = nullptr;

    static int call(void *self, void *input, void *output, void *params, void *buffers) {
        if (gXpanRaw16Probe && input && params) {
            int32_t frameCount = 0;
            int32_t stage = 0;
            std::memcpy(&frameCount, params, sizeof(frameCount));
            std::memcpy(&stage, static_cast<char *>(params) + 0x0c, sizeof(stage));
            if (frameCount > 0 && (stage == 1 || stage == 4)) {
                const XpanReadableMemory memory;
                const auto slots = reinterpret_cast<uintptr_t>(input);
                static std::atomic<unsigned> logged{0};
                uintptr_t descriptor = 0, buffer = 0;
                HybridRawImageGeometry geometry{};
                if (memory.read(slots, descriptor) && descriptor &&
                    memory.read(descriptor + 0x1c, geometry) &&
                    (geometry.format == 11 || geometry.format == 31) &&
                    geometry.width >= 256 && geometry.width <= 10000 &&
                    geometry.height >= 256 && geometry.height <= 10000 &&
                    geometry.stride >= 2 * geometry.width && geometry.stride <= 32768 &&
                    geometry.scanline >= geometry.height &&
                    memory.read(descriptor + 0x38, buffer) && buffer &&
                    logged.fetch_add(1, std::memory_order_relaxed) < 24) {
                    char line[180];
                    std::snprintf(line, sizeof(line),
                                  "xpan-raw16 engine=%s stage=%d frames=%d fmt=%d "
                                  "size=%dx%d stride=%d scanline=%d slot=0",
                                  Pro50M ? "Pro50M" : "HybridRaw", stage, frameCount,
                                  geometry.format, geometry.width, geometry.height, geometry.stride,
                                  geometry.scanline);
                    hookProbe(line);
                    logXpanRawPixels(buffer, geometry, 0);
                }
            }
        }
        return original(self, input, output, params, buffers);
    }
};

// Stage1PostProcCl::process(CLBuffer const& in, CLBuffer& out, void* faceMask, void* skyMask,
//                         HdrSize const&, HdrSize const&)
// Installed for every capture but only acts inside XPAN: it hands the remap tables to the callee
// when the stock caller passes NULL, which is the XPAN cold-session crash (see the note inside).
using Stage1PostProcClProcessFn = int (*)(void *, const void *, void *, void *, void *,
                                          const void *, const void *);
Stage1PostProcClProcessFn originalStage1PostProcClProcess = nullptr;

int hookedStage1PostProcClProcess(void *self, const void *inBuf, void *outBuf, void *faceMask,
                                  void *skyMask, const void *inSize, const void *outSize) {
    // The XPAN capture case (capMode 34) reaches Stage1PostProcCl before the stock code has
    // allocated the face/sky remap tables, and the caller then hands NULL for both. Wrapping a
    // NULL handle into a CLBuffer makes HwImageBuffer::create return null and the immediately
    // following ->getStride() is the SIGSEGV at 0x18 (thread g_n0, x2/x3 = 1024x768). Passing the
    // tables here is exactly what a preceding normal photo used to do by leaving its static
    // tables behind, which is why XPAN only crashed on a cold session.
    if (access(kXpanRawCaseMarker, F_OK) == 0) {
        bool substitutedFace = false;
        bool substitutedSky = false;
        const bool faceMissing = faceMask == nullptr;
        const bool skyMissing = skyMask == nullptr;
        if (faceMissing) {
            faceMask = ensureRemapTable(reinterpret_cast<void **>(algoGlobal(kBssFaceMask)), nullptr);
            substitutedFace = faceMask != nullptr;
        }
        if (skyMissing) {
            skyMask = ensureRemapTable(reinterpret_cast<void **>(algoGlobal(kBssSkyMask)), nullptr);
            substitutedSky = skyMask != nullptr;
        }
        // Only when the caller really handed us nothing: that is the abnormal case worth a log,
        // and it stays cheap because a healthy capture substitutes neither argument.
        static std::atomic<int> logged{0};
        if ((faceMissing || skyMissing) && logged.fetch_add(1, std::memory_order_relaxed) < 8) {
            char line[224];
            std::snprintf(line, sizeof line,
                          "xpan stage1pp null mask: supplied face=%d sky=%d (missing face=%d sky=%d)",
                          substitutedFace ? 1 : 0, substitutedSky ? 1 : 0, faceMissing ? 1 : 0,
                          skyMissing ? 1 : 0);
            hookProbe(line);
            if ((faceMissing && !faceMask) || (skyMissing && !skyMask)) {
                // Nothing to substitute: unknown .bss layout or the init symbol did not resolve.
                // The capture is heading for the 0x18 SIGSEGV again, so leave a breadcrumb.
                hookProbe("xpan stage1pp substitute unavailable: layout or init symbol missing");
            }
        }
    }
    if (!originalStage1PostProcClProcess) {
        // hookExport only installs after resolving the original, so this should be unreachable;
        // say so once instead of silently returning a stage-1 failure for every capture.
        static std::atomic<bool> warned{false};
        if (!warned.exchange(true, std::memory_order_relaxed)) {
            hookProbe("xpan stage1pp hook has no original to call");
        }
        return -1;
    }
    return originalStage1PostProcClProcess(self, inBuf, outBuf, faceMask, skyMask, inSize, outSize);
}

int hookedHybridRawStageOneRawAlign(void *algoData) {
    int ret;
    {
        int32_t capMode =
            algoData ? *reinterpret_cast<const int32_t *>(static_cast<const char *>(algoData) + 0x18) : -1;
        XpanRaw16ProbeScope probe(capMode);
        ret = originalHybridRawStageOneRawAlign ? originalHybridRawStageOneRawAlign(algoData) : -1;
    }
    int32_t capMode =
        algoData ? *reinterpret_cast<const int32_t *>(static_cast<const char *>(algoData) + 0x18) : -1;
    if (capMode == 34 && access(kXpanRawCaseMarker, F_OK) == 0 && ret == 0 &&
        originalHybridRawInitRemapTable) {
        // capMode 34 returns from hybridRawProcessProfStageOneRawAlign before the stock code
        // allocates these two tables, so XPAN fills them for the vendor's own readers. This alone
        // does NOT fix the Stage1PostProcCl crash: the caller copies the tables out of inParams
        // before StageOne runs, so it still passes NULL. The argument substitution in
        // hookedStage1PostProcClProcess is what actually stops the SIGSEGV - keep both.
        bool createdFace = false;
        bool createdSky = false;
        void *face = ensureRemapTable(reinterpret_cast<void **>(algoGlobal(kBssFaceMask)),
                                      &createdFace);
        void *sky = ensureRemapTable(reinterpret_cast<void **>(algoGlobal(kBssSkyMask)),
                                     &createdSky);
        // Log only the cold case, and only while the raw16 probe marker is present: a healthy
        // session finds the tables already there and stays quiet.
        if ((createdFace || createdSky) && face && sky &&
            access(kXpanRaw16ProbeMarker, F_OK) == 0) {
            char line[208];
            std::snprintf(line, sizeof line,
                          "xpan mask tables created: capMode=%d face=%p sky=%p base=%p shift=%#zx",
                          capMode, face, sky,
                          reinterpret_cast<void *>(gAlgoInterfaceBase.load(
                              std::memory_order_relaxed)),
                          static_cast<size_t>(gAlgoInterfaceBssShift.load()));
            hookProbe(line);
        }
    }
    return ret;
}

int hookedHybridRawStageOne(void *algoData) {
    const int32_t capMode =
        algoData ? *reinterpret_cast<const int32_t *>(static_cast<const char *>(algoData) + 0x18) : -1;
    if (algoData && access(kXpanRawCaseMarker, F_OK) == 0) {
        if (capMode == 34) {
            if (originalOplusSegmentProcess) {
                void *segRes =
                    *reinterpret_cast<void *const *>(static_cast<const char *>(algoData) + 0x8678);
                if (!segRes) {
                    originalOplusSegmentProcess(algoData);
                }
            }
            if (float **lightUpCoeffPtr = reinterpret_cast<float **>(algoGlobal(kBssLightUp))) {
                static float kFallbackLightUpCoeff[5] = {0.0f, 0.0f, 0.0f, 0.0f, 0.0f};
                if (!*lightUpCoeffPtr) {
                    // StageOne ends with setArray("light_up_coeff", *this, 5); a null array aborts.
                    *lightUpCoeffPtr = kFallbackLightUpCoeff;
                }
            }
        }
    }
    XpanRaw16ProbeScope probe(capMode);
    return originalHybridRawStageOne ? originalHybridRawStageOne(algoData) : -1;
}

void onLibraryLoadedForNatural(HookFunction hook, const char *name, void *handle) {
    if (!name) return;
    if (std::strstr(name, "libBasicTonePhoto") && access(kXpanRaw16ProbeMarker, F_OK) == 0) {
        if (std::strstr(name, "libBasicTonePhotoX9.so")) XpanBasicToneProbe<9>::install(hook, handle);
        if (std::strstr(name, "libBasicTonePhotoX10.so")) XpanBasicToneProbe<10>::install(hook, handle);
        if (std::strstr(name, "libBasicTonePhoto.so") &&
            !dlsym(handle, "getAlgoAPI")) XpanBasicToneProbe<0>::install(hook, handle);
    }
    if (std::strstr(name, "libOPAlgoCamHybridRaw.so")) {
        if (access(kXpanRaw16ProbeMarker, F_OK) == 0) {
            if (!originalXpanHdrTmc) {
                xpanClEngine = reinterpret_cast<XpanClEngineFn>(
                    dlsym(handle, "_ZN9framework3ocl8CLEngine11getInstanceEv"));
                xpanClReadBuffer = reinterpret_cast<XpanClReadBufferFn>(
                    dlsym(handle, "_ZN9framework3ocl5CLApi17enqueueReadBufferEP17_cl_command_queueP7_cl_memjmmPvjPKP9_cl_eventPS8_"));
                xpanClReadImage = reinterpret_cast<XpanClReadImageFn>(
                    dlsym(handle, "_ZN9framework3ocl5CLApi16enqueueReadImageEP17_cl_command_queueP7_cl_memjPKmS7_mmPvjPKP9_cl_eventPSA_"));
                hookExport(hook, handle, "_ZN4Case6hdrTMCEPvS0_S0_S0_S0_",
                           reinterpret_cast<void *>(hookedXpanHdrTmc),
                           reinterpret_cast<void **>(&originalXpanHdrTmc), kTag);
            }
            if (!originalXpanEv0Inference) {
                hookExport(hook, handle, "_ZN19MainHighPixelCase6814ev0MFInferenceEv",
                           reinterpret_cast<void *>(hookedXpanEv0Inference),
                           reinterpret_cast<void **>(&originalXpanEv0Inference), kTag);
            }
            if (!originalXpanEv0Patch && isLafaModel()) {
                hookExport(hook, handle, "_ZN23GPUHDRFusionPatchProcOp7executeEiiP12WorkflowTask",
                           reinterpret_cast<void *>(hookedXpanEv0Patch),
                           reinterpret_cast<void **>(&originalXpanEv0Patch), kTag);
            }
            if (!originalXpanCase68Process) {
                hookExport(hook, handle, "_ZN19MainHighPixelCase687processERNSt6__ndk16vectorIPtNS0_9allocatorIS2_EEEERNS1_I17HybridRawMetadataNS3_IS7_EEEERNS1_IPvNS3_ISB_EEEE",
                           reinterpret_cast<void *>(hookedXpanCase68Process),
                           reinterpret_cast<void **>(&originalXpanCase68Process), kTag);
            }
            if (!originalXpanDecideCase) {
                hookExport(hook, handle, "_ZN13HybridRawImpl10decideCaseER17HybridRawMetadataR19ExposureAlignParamsP28HybridRawProcess_InputParams",
                           reinterpret_cast<void *>(hookedXpanDecideCase),
                           reinterpret_cast<void **>(&originalXpanDecideCase), kTag);
            }
            if (!originalXpanCoreStage1) {
                hookExport(hook, handle, "_ZN13HybridRawImpl17processCoreStage1EP10InputImageP5ImagePvS4_",
                           reinterpret_cast<void *>(hookedXpanCoreStage1),
                           reinterpret_cast<void **>(&originalXpanCoreStage1), kTag);
            }
            if (!XpanRaw16InputProbe<false>::original) {
                hookExport(hook, handle, "_ZN13HybridRawImpl7processEP10InputImageP5ImagePvS4_",
                           reinterpret_cast<void *>(XpanRaw16InputProbe<false>::call),
                           reinterpret_cast<void **>(&XpanRaw16InputProbe<false>::original), kTag);
            }
            if (!XpanRaw16InputProbe<true>::original) {
                hookExport(hook, handle, "_ZN19HybridRawImplPro50M7processEP10InputImageP5ImagePvS4_",
                           reinterpret_cast<void *>(XpanRaw16InputProbe<true>::call),
                           reinterpret_cast<void **>(&XpanRaw16InputProbe<true>::original), kTag);
            }
        }
        if (!originalCropResizeTwoStep) {
            hookExport(hook, handle,
                       "_ZN19HybridRawImplStage217cropResizeTwoStepEPN9framework3ocl8CLBufferES3_P28HybridRawProcess_InputParamsfffffRK7HdrRectRK7HdrSizeSB_bbi",
                       reinterpret_cast<void *>(hookedCropResizeTwoStep),
                       reinterpret_cast<void **>(&originalCropResizeTwoStep), kTag);
        }
        if (!originalStage1PostProcClProcess) {
            hookExport(hook, handle,
                       "_ZN16Stage1PostProcCl7processERKN9framework3ocl8CLBufferERS2_PvS6_RK7HdrSizeS9_",
                       reinterpret_cast<void *>(hookedStage1PostProcClProcess),
                       reinterpret_cast<void **>(&originalStage1PostProcClProcess), kTag);
        }
    }
    // The 2DOL capture case (the photo pipeline with the HDR nodes) is gated on
    // sTurboRawNightLimiter, an exported byte of libAlgoInterface. While the marker exists the gate
    // is opened so the decision engine can pick that case for a master capture.
    if (std::strstr(name, "libAlgoInterface.so")) {
        installApsProbe(hook, handle);
        installXpanHdrTransform(handle);
        installPopSdrBasicTonePatch(handle);
        if (access(kXpanRaw16ProbeMarker, F_OK) == 0) {
            if (!originalCopyZslMeta) {
                hookExport(hook, handle, "_ZN7android15copyZSLMetaDataEPNS_15AlgoProcessDataEi",
                           reinterpret_cast<void *>(hookedXpanCopyZslMeta),
                           reinterpret_cast<void **>(&originalCopyZslMeta), kTag);
            }
            if (!originalXpanBasicToneV1) {
                hookExport(hook, handle,
                           "_ZN7android20doBasicToneProcessV1EPNS_15OCamBasicToneV1EPNS_15AlgoProcessDataEiRKNSt3__16vectorINS4_12basic_stringIcNS4_11char_traitsIcEENS4_9allocatorIcEEEENS9_ISB_EEEEi",
                           reinterpret_cast<void *>(hookedXpanBasicToneV1),
                           reinterpret_cast<void **>(&originalXpanBasicToneV1), kTag);
            }
        }
        if (!originalHybridRawGetMetaV3) {
            hookExport(hook, handle,
                       "_ZN7android22hybridRawGetMetadataV3EPNS_15AlgoProcessDataEiP17HybridRawMetadata",
                       reinterpret_cast<void *>(hookedHybridRawGetMetaV3),
                       reinterpret_cast<void **>(&originalHybridRawGetMetaV3), kTag);
        }
        if (!originalHybridRawGetInitTypeV3) {
            hookExport(hook, handle,
                       "_ZN7android22hybridrawGetInitTypeV3EPNS_15AlgoProcessDataE",
                       reinterpret_cast<void *>(hookedHybridRawGetInitTypeV3),
                       reinterpret_cast<void **>(&originalHybridRawGetInitTypeV3), kTag);
        }
        if (!originalHybridRawGetCaptureModeV3) {
            hookExport(hook, handle,
                       "_ZN7android25hybridrawGetCaptureModeV3EPNS_15AlgoProcessDataE",
                       reinterpret_cast<void *>(hookedHybridRawGetCaptureModeV3),
                       reinterpret_cast<void **>(&originalHybridRawGetCaptureModeV3), kTag);
        }
        if (!originalGetOcamSegmentNode) {
            hookExport(hook, handle,
                       "_ZN7android23OcamOplusSegmentManager18getOcamSegmentNodeEPKNS_15AlgoProcessDataE",
                       reinterpret_cast<void *>(hookedGetOcamSegmentNode),
                       reinterpret_cast<void **>(&originalGetOcamSegmentNode), kTag);
        }
        if (!originalOplusSegmentRegister) {
            originalOplusSegmentRegister = reinterpret_cast<OplusSegmentRegisterFn>(
                dlsym(handle, "_ZN7android20oplusSegmentRegisterEPNS_15AlgoProcessDataE"));
        }
        if (!originalOplusSegmentGetInfo) {
            hookExport(hook, handle,
                       "_ZN7android23oplusSegmentGetInfoFuncEPNS_12AlgoInfoDataE",
                       reinterpret_cast<void *>(hookedOplusSegmentGetInfo),
                       reinterpret_cast<void **>(&originalOplusSegmentGetInfo), kTag);
        }
        if (!originalOplusSegmentProcess) {
            originalOplusSegmentProcess = reinterpret_cast<OplusSegmentProcessFn>(
                dlsym(handle, "_ZN7android19oplusSegmentProcessEPNS_15AlgoProcessDataE"));
        }
        if (!originalHybridRawStageOne) {
            hookExport(hook, handle,
                       "_ZN7android24hybridRawProcessStageOneEPNS_15AlgoProcessDataE",
                       reinterpret_cast<void *>(hookedHybridRawStageOne),
                       reinterpret_cast<void **>(&originalHybridRawStageOne), kTag);
        }
        if (!gAlgoInterfaceBase.load(std::memory_order_relaxed)) {
            // The globals are addressed as base + .bss vaddr + offset, so the base has to be the
            // module's load bias: dli_fbase gives it directly. Subtracting a hard-coded symbol vaddr
            // (7.006.120: 0x1fd11d8) is the old scheme and breaks as soon as the ROM moves that
            // symbol. The .bss vaddr and the per-forward global shift are picked below from the
            // RawAlign vaddr, so an unknown build touches no global at all.
            void *sym = dlsym(handle, "_ZN7android32hybridRawProcessStageOneRawAlignEPNS_15AlgoProcessDataE");
            Dl_info info{};
            if (sym && dladdr(sym, &info) && info.dli_fbase) {
                const uintptr_t base = reinterpret_cast<uintptr_t>(info.dli_fbase);
                gAlgoInterfaceBase.store(base, std::memory_order_relaxed);
                const uintptr_t rawAlign = reinterpret_cast<uintptr_t>(sym) - base;
                // Pick the .bss layout from the RawAlign vaddr instead of assuming one build: a
                // future ROM update must not silently write the mask tables into unrelated globals.
                if (rawAlign == kAlgoRawAlignVaddr424) {
                    gAlgoInterfaceBssVaddr.store(kAlgoBssVaddr424, std::memory_order_relaxed);
                    gAlgoInterfaceBssShift.store(kAlgoBssShift424, std::memory_order_relaxed);
                    gAlgoInterfaceGlobalsKnown.store(true, std::memory_order_relaxed);
                } else if (rawAlign == kAlgoRawAlignVaddr120) {
                    gAlgoInterfaceBssVaddr.store(kAlgoBssVaddr120, std::memory_order_relaxed);
                    gAlgoInterfaceBssShift.store(0, std::memory_order_relaxed);
                    gAlgoInterfaceGlobalsKnown.store(true, std::memory_order_relaxed);
                } else {
                    gAlgoInterfaceBssVaddr.store(0, std::memory_order_relaxed);
                    gAlgoInterfaceBssShift.store(0, std::memory_order_relaxed);
                    gAlgoInterfaceGlobalsKnown.store(false, std::memory_order_relaxed);
                }
                const bool known = gAlgoInterfaceGlobalsKnown.load(std::memory_order_relaxed);
                __android_log_print(known ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, kTag,
                                    "algo interface base %p, RawAlign vaddr 0x%zx, bss shift %#zx%s",
                                    reinterpret_cast<void *>(base), rawAlign,
                                    static_cast<size_t>(gAlgoInterfaceBssShift.load()),
                                    known ? "" : " (UNKNOWN layout, globals untouched)");
            } else if (sym) {
                // Keep the base for the code-vaddr probes, but never pretend to know the .bss layout:
                // guessing it here is exactly the bug this round removed (the base would be 0x55d68
                // low on 7.006.424 and every global write would land in unrelated memory).
                gAlgoInterfaceBase.store(reinterpret_cast<uintptr_t>(sym) - kAlgoRawAlignVaddr120,
                                         std::memory_order_relaxed);
                gAlgoInterfaceBssVaddr.store(0, std::memory_order_relaxed);
                gAlgoInterfaceBssShift.store(0, std::memory_order_relaxed);
                gAlgoInterfaceGlobalsKnown.store(false, std::memory_order_relaxed);
                __android_log_print(ANDROID_LOG_WARN, kTag,
                                    "algo interface base from 7.006.120 constant, dladdr failed; "
                                    ".bss layout unknown, globals disabled");
            }
        }
        if (!originalHybridRawStageOneRawAlign) {
            hookExport(hook, handle,
                       "_ZN7android32hybridRawProcessStageOneRawAlignEPNS_15AlgoProcessDataE",
                       reinterpret_cast<void *>(hookedHybridRawStageOneRawAlign),
                       reinterpret_cast<void **>(&originalHybridRawStageOneRawAlign), kTag);
        }
        if (!originalHybridRawInitRemapTable) {
            originalHybridRawInitRemapTable = reinterpret_cast<HybridRawInitRemapTableFn>(
                dlsym(handle, "_ZN7android27hybridrawInitRemapTableInfoERP14RemapTableInfoiiib"));
        }
        if (access(kPhotoCaseMarker, F_OK) == 0) {
            void *flag = dlsym(handle, "sTurboRawNightLimiter");
            if (flag) {
                unsigned char old = *static_cast<unsigned char *>(flag);
                *static_cast<unsigned char *>(flag) = 1;
                __android_log_print(ANDROID_LOG_INFO, kTag,
                                    "turboRawNightLimiter: %u -> 1 at %p", old, flag);
            } else {
                __android_log_print(ANDROID_LOG_ERROR, kTag, "sTurboRawNightLimiter not found");
            }
        }
    }
    if (std::strstr(name, "libAlgoProcess.so")) {
        if (!xpanGetApsMetadata && isLafaModel() && access(kXpanRaw16ProbeMarker, F_OK) == 0) {
            xpanGetApsMetadata = reinterpret_cast<XpanGetApsMetadataFn>(
                dlsym(handle, "_ZN7android11APSMetadata11getMetadataEP15camera_metadataiPPvPm"));
        }
        hookExport(hook, handle, "apsDecryptBuff", reinterpret_cast<void *>(hookDecryptBuff),
                   reinterpret_cast<void **>(&originalDecryptBuff), kTag);
        __android_log_print(ANDROID_LOG_INFO, kTag, "apsDecryptBuff hook installed");
        hookExport(hook, handle,
                   "_ZN7android13getAPSCapModeERKNSt3__112basic_stringIcNS0_11char_traitsIcEENS0_9"
                   "allocatorIcEEEEi",
                   reinterpret_cast<void *>(hookedGetCapMode),
                   reinterpret_cast<void **>(&originalGetCapMode), kTag);
        installWide21Probe(hook, handle);
    }
    if (!std::strstr(name, kLibraryName)) return;
    pthread_t worker;
    if (pthread_create(&worker, nullptr, applyEpsAfterLoad, nullptr) == 0) {
        pthread_detach(worker);
    } else {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "eps patch worker could not start");
    }
}

const char *naturalRemapPath(const char *path, char *buf, size_t n) {
    if (std::strcmp(path, kStockJson) != 0) return nullptr;
    applyEps();
    std::snprintf(buf, n, "%s/conf_tuning_params.json", kRoot);
    lastServed = access(buf, R_OK) == 0;
    writeStatus();
    return lastServed ? buf : nullptr;
}
