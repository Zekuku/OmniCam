// Runs the real hasselblad_tags.cpp decision-config patches on the PC and writes each result out
// for verify.py. access() is redirected to a fake marker table via -Daccess=hpTestAccess.
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <set>
#include <string>
#include <vector>

#include "native_hooks.h"

namespace {

std::set<std::string> gMarkers;
std::string gGatesPath;
std::string gGateContent;

bool readFile(const char *path, std::vector<char> &out) {
    FILE *f = std::fopen(path, "rb");
    if (!f) return false;
    std::fseek(f, 0, SEEK_END);
    long size = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    out.resize(static_cast<size_t>(size));
    size_t got = std::fread(out.data(), 1, out.size(), f);
    std::fclose(f);
    return got == out.size();
}

void writeFile(const std::string &path, const char *data, size_t size) {
    FILE *f = std::fopen(path.c_str(), "wb");
    if (!f) {
        std::fprintf(stderr, "cannot write %s\n", path.c_str());
        std::exit(2);
    }
    std::fwrite(data, 1, size, f);
    std::fclose(f);
}

/** Each case: fresh copy of the input, a marker set, then one or two patches. The patch allocates a
 *  replacement buffer whose original must be freed afterwards. */
struct Result {
    std::string data;
    bool swapped = false;
};

Result run(const std::vector<char> &input, std::initializer_list<const char *> markers,
           bool live, bool force, bool forceTwice, bool zoom = false, bool binning = false) {
    gMarkers.clear();
    for (const char *m : markers) gMarkers.insert(m);
    // 自定义门槛：每例先写/删 hp_gates（路径由 -DHP_GATES_PATH 指到临时目录）。
    if (gGateContent.empty()) {
        std::remove(gGatesPath.c_str());
    } else {
        writeFile(gGatesPath, gGateContent.data(), gGateContent.size());
    }

    auto *buffer = static_cast<char *>(std::malloc(input.size() + 1));
    std::memcpy(buffer, input.data(), input.size());
    buffer[input.size()] = '\0';
    const size_t size = input.size();
    void *ptr = buffer;
    Result result;

    if (live) patchApsHqrawLive(&ptr, static_cast<int>(size));
    if (force) patchApsHqrawForce(&ptr, static_cast<int>(size));
    if (forceTwice) patchApsHqrawForce(&ptr, static_cast<int>(size));
    if (zoom) patchApsHqrawWideZoom(&ptr, static_cast<int>(size));
    if (zoom) patchApsHqrawWideZoom(&ptr, static_cast<int>(size));  // always twice: idempotency
    if (binning) patchApsTele54Binning(&ptr, static_cast<int>(size));
    result.swapped = ptr != static_cast<void *>(buffer);
    // The patched buffer is padded to the original length; read exactly that many bytes.
    result.data.assign(static_cast<const char *>(ptr), size);
    if (result.swapped) std::free(ptr);
    std::free(buffer);
    return result;
}

}  // namespace

extern "C" int hpTestAccess(const char *path, int) {
    return gMarkers.count(path) ? 0 : -1;
}

int main(int argc, char **argv) {
    if (argc < 5) {
        std::fprintf(stderr, "usage: %s <decision-config> <other-config> <outdir> <gates-file>\n", argv[0]);
        return 2;
    }
    gGatesPath = argv[4];
    std::vector<char> decision;
    std::vector<char> other;
    if (!readFile(argv[1], decision) || !readFile(argv[2], other)) {
        std::fprintf(stderr, "cannot read inputs\n");
        return 2;
    }
    const std::string outDir = argv[3];
    const char *hp = "/data/user/0/com.oplus.camera/files/jiege/hasselblad_hp";
    const char *force = "/data/user/0/com.oplus.camera/files/jiege/hp_force_hqraw";
    const char *lux = "/data/user/0/com.oplus.camera/files/jiege/hp_force_hqraw_lux";
    const char *live = "/data/user/0/com.oplus.camera/files/jiege/hp_aps_nohqraw";
    const char *qbc2x = "/data/user/0/com.oplus.camera/files/jiege/hp_qbc_2x";
    const char *qbc6x = "/data/user/0/com.oplus.camera/files/jiege/hp_qbc_6x";
    const char *tele60 = "/data/user/0/com.oplus.camera/files/jiege/hp_tele60";
    const char *plan1off = "/data/user/0/com.oplus.camera/files/jiege/hp_plan1_off";
    const char *tele54bin = "/data/user/0/com.oplus.camera/files/jiege/hp_tele54_binning";
    const char *plan1qbc = "/data/user/0/com.oplus.camera/files/jiege/hp_plan1_qbc";

    struct Case {
        const char *name;
        const std::vector<char> *input;
        std::initializer_list<const char *> markers;
        bool livePatch;
        bool forcePatch;
        bool twice;
        // 06+：2×/6× 真像素（QBC 裁切）。zoomPatch 会连跑两次，顺便验幂等。
        bool zoomPatch = false;
        // 11+：5.4× 走 fType 60（第 310 轮）。binning 表示同时跑分箱回退补丁。
        bool binningPatch = false;
        // 15+：自定义门槛（第 311 轮）。内容写进 hp_gates；nullptr = 不写（或删掉）。
        const char *gates = nullptr;
    };
    // The marker is created by HasselbladHighPixel only while 哈苏超清 + 强制真 50MP are both on, so
    // the native patch needs no second gate (the hasselblad_hp file is only an experiment override).
    // 第 222 轮起 lux/ISO 与 drcGain 同属「强制真 50MP」一个 marker，不再有第二级开关。
    (void)lux;
    const Case cases[] = {
        {"01_no_marker", &decision, {}, false, true, false},
        {"02_force", &decision, {force}, false, true, false},
        {"03_live_and_force", &decision, {force, live}, true, true, false},
        {"04_force_twice", &decision, {force}, false, true, true},
        {"05_other_config", &other, {force}, true, true, false},
        {"06_force_qbc2x", &decision, {force, qbc2x}, false, true, false, true},
        {"07_force_qbc6x", &decision, {force, qbc6x}, false, true, false, true},
        {"08_qbc2x_only", &decision, {qbc2x}, false, true, false, true},
        {"09_live_force_qbc2x", &decision, {force, live, qbc2x}, true, true, false, true},
        {"10_other_qbc2x", &other, {force, qbc2x}, false, true, false, true},
        {"11_force_tele60", &decision, {force, tele60}, false, true, false, true},
        {"12_force_tele60_plan1off", &decision, {force, tele60, plan1off}, false, true, false, true},
        // hp_tele60 必须压过 hp_tele54_binning：否则 1.8 会被 or1954 排除、永远出不了 60。
        {"13_tele60_beats_binning", &decision, {force, tele60, tele54bin}, false, true, false, true, true},
        {"14_force_tele60_plan1qbc", &decision, {force, tele60, plan1qbc}, false, true, false, true},
        // 第 311 轮：hp_gates 存在 = 自定义门槛。五个值都改成非默认，方便逐项断言。
        {"15_custom_gates", &decision, {force, gGatesPath.c_str()}, false, true, false, false, false,
         "gain=8.0\nlux_main=1200\niso_main=8000\nlux_tele=1500\niso_tele=9000\n"},
        // 自定义门槛把 plan[0] 抬到 2.05 后，5.4× 的 1.8 会先命中 plan[0]，分箱回退必须让路。
        {"16_custom_beats_binning", &decision, {force, gGatesPath.c_str(), tele54bin}, false, true,
         false, false, true, "gain=8.0\nlux_main=1200\niso_main=8000\nlux_tele=1500\niso_tele=9000\n"},
        // 重复套用是 no-op。
        {"17_custom_twice", &decision, {force, gGatesPath.c_str()}, false, true, true, false, false,
         "gain=8.0\nlux_main=1200\niso_main=8000\nlux_tele=1500\niso_tele=9000\n"},
        // 只有 hp_gates、没有 force -> 一个字节都不动（native 仍然只认 hp_force_hqraw）。
        {"18_custom_no_force", &decision, {gGatesPath.c_str()}, false, true, false, false, false,
         "gain=8.0\nlux_main=1200\niso_main=8000\nlux_tele=1500\niso_tele=9000\n"},
        // 文件坏掉/值非法 -> 门槛回到全放开默认值，但窗口仍是自定义的 2.05。
        {"19_custom_malformed", &decision, {force, gGatesPath.c_str()}, false, true, false, false,
         false, "gain=abc\nlux_main=-5\nunknown=1\n"},
        // 20：自定义门槛优先于 2× 实验 marker（否则窗口会被 hp_qbc_2x 改成 2.4，放进 2× 坏路）。
        {"20_custom_beats_qbc2x", &decision, {force, qbc2x, gGatesPath.c_str()}, false, true, false,
         true, false, "gain=8.0\nlux_main=1200\niso_main=8000\nlux_tele=1500\niso_tele=9000\n"},
    };
    for (const Case &c : cases) {
        gGateContent = c.gates ? c.gates : "";
        Result r = run(*c.input, c.markers, c.livePatch, c.forcePatch, c.twice, c.zoomPatch,
                       c.binningPatch);
        writeFile(outDir + "/" + c.name + ".bin", r.data.data(), r.data.size());
        std::printf("case %-22s swapped=%d bytes=%zu\n", c.name, r.swapped ? 1 : 0, r.data.size());
    }
    return 0;
}
