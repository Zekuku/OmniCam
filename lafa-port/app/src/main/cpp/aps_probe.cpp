#include "native_hooks.h"

#include <android/log.h>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <unistd.h>

// APS 判决探针（第 220 轮，只读、默认关）。
//
// 目标：拿到「这一拍 APS 判决时，输入里的 currentdrcGain / fwkLuxIdx / fwkDrcIso 到底是多少」。
// 做法：在 libAlgoInterface 的 ApsPreviewDecision<ver>::hqRawParameters(decisionInput_info_t&, void const*)
// 上装 inline hook（本机 8 个变体，哪个被调用就记哪个），把入参结构体的前 160 字节按十六进制
// 落进 files/jiege/aps_probe.log，然后原样调用原函数——不改任何返回值。
//
// 与第 219 轮那次失败的区别：那次挂的是 liblog 的 __android_log_print（热点 + 递归风险，直接
// 把相机打崩）；这次只挂判决函数本身，且 marker 不存在时根本不装。

namespace {

using HqRawFn = void (*)(const void *input, const void *params);

constexpr const char *kMarker = "/data/user/0/com.oplus.camera/files/jiege/aps_probe";
constexpr const char *kOut = "/data/user/0/com.oplus.camera/files/jiege/aps_probe.log";
constexpr int kMaxLines = 4000;
constexpr size_t kDump = 160;

HqRawFn gOriginal[8] = {};
int gLines = 0;

const char *kNames[8] = {
    "_ZN23ApsPreviewDecision2462415hqRawParametersERKN7android20decisionInput_info_tEPKv",
    "_ZN23ApsPreviewDecision2483115hqRawParametersERKN7android20decisionInput_info_tEPKv",
    "_ZN23ApsPreviewDecision2500115hqRawParametersERKN7android20decisionInput_info_tEPKv",
    "_ZN23ApsPreviewDecision2502115hqRawParametersERKN7android20decisionInput_info_tEPKv",
    "_ZN23ApsPreviewDecision2582115hqRawParametersERKN7android20decisionInput_info_tEPKv",
    "_ZN23ApsPreviewDecision2584115hqRawParametersERKN7android20decisionInput_info_tEPKv",
    "_ZN23ApsPreviewDecision2592615hqRawParametersERKN7android20decisionInput_info_tEPKv",
    "_ZN23ApsPreviewDecision2681115hqRawParametersERKN7android20decisionInput_info_tEPKv",
};

void hexLine(char *out, size_t size, const unsigned char *data) {
    size_t pos = 0;
    for (size_t i = 0; i < kDump && pos + 3 < size; i++) {
        pos += static_cast<size_t>(std::snprintf(out + pos, size - pos, "%02x", data[i]));
    }
    if (pos < size) out[pos] = '\0';
}

void record(int variant, const void *input, const void *params) {
    if (gLines >= kMaxLines) return;
    int fd = open(kOut, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (fd < 0) return;
    char a[kDump * 2 + 8] = {};
    char b[kDump * 2 + 8] = {};
    if (input) hexLine(a, sizeof a, static_cast<const unsigned char *>(input));
    if (params) hexLine(b, sizeof b, static_cast<const unsigned char *>(params));
    char line[1024];
    int n = std::snprintf(line, sizeof line, "v%d in=%p %s\np%d %p %s\n", variant, input, a,
                          variant, params, b);
    if (n > 0) write(fd, line, static_cast<size_t>(n));
    close(fd);
    gLines++;
}

template <int N>
void hooked(const void *input, const void *params) {
    record(N, input, params);
    if (gOriginal[N]) gOriginal[N](input, params);
}

}  // namespace

void installApsProbe(HookFunction hook, void *handle) {
    if (access(kMarker, F_OK) != 0) return;
    static bool installed = false;
    if (installed) return;
    installed = true;
    HookFunction hooks[8] = {
        reinterpret_cast<HookFunction>(&hooked<0>), reinterpret_cast<HookFunction>(&hooked<1>),
        reinterpret_cast<HookFunction>(&hooked<2>), reinterpret_cast<HookFunction>(&hooked<3>),
        reinterpret_cast<HookFunction>(&hooked<4>), reinterpret_cast<HookFunction>(&hooked<5>),
        reinterpret_cast<HookFunction>(&hooked<6>), reinterpret_cast<HookFunction>(&hooked<7>),
    };
    int ok = 0;
    for (int i = 0; i < 8; i++) {
        void *backup = nullptr;
        hookExport(hook, handle, kNames[i], reinterpret_cast<void *>(hooks[i]), &backup, "ApsProbe");
        gOriginal[i] = reinterpret_cast<HqRawFn>(backup);
        if (backup) ok++;
    }
    __android_log_print(ANDROID_LOG_INFO, "ApsProbe", "installed %d/8 variants", ok);
}
