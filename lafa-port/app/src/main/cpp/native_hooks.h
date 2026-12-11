#pragma once

#include <array>
#include <cstddef>
#include <string>
#include "master_core.h"

// Inline-hook function handed to native modules by LSPosed.
using HookFunction = int (*)(void *target, void *replacement, void **backup);

bool isLafaModel();

// Debug probe: appends one line to the camera's files dir (lafa native hook checks).
void hookProbe(const char *text);

// Installs a hook on an exported symbol and logs a miss under the given tag.
void hookExport(HookFunction hook, void *handle, const char *symbol, void *replacement,
                void **backup, const char *tag);

// POP port: redirect POP retro settings and Meishe LUT reads to the app-private copies.
void installPopPathRemap(HookFunction hook);
// lafa: the same libc hooks, serving only the natural photo mode's tuning json.
void installNaturalPathRemap(HookFunction hook);

// APS decision probe (aps_probe.cpp): with marker files/jiege/aps_probe, the 8
// ApsPreviewDecision<ver>::hqRawParameters entries dump their input structs to a file. Read-only.
void installApsProbe(HookFunction hook, void *handle);

// Natural photo mode (natural_mode.cpp): the edited tuning json and the softening, both per photo.
void onLibraryLoadedForNatural(HookFunction hook, const char *name, void *handle);
// Returns the path to open instead of the tuning json, or null for every other path.
const char *naturalRemapPath(const char *path, char *buf, size_t n);

// 哈苏超清（hasselblad_tags.cpp）：APS vendor tag 配置解密后追加 OP Camera PRO 的那组 tag。
void injectHasselbladTags(void **buffer, int length);
// 黑封面：把亮场景 APS 计划的 ZSL 包围改成非 ZSL。
void patchApsBracket(void **buffer, int length);
// 黑封面：把 HQRAW 参数计划的 4 帧包围里 -18 那帧改成 0。
void patchApsEvList(void **buffer, int length);
// 50MP 实况黑封面：实况开着时让 HQRAW 计划不成立，回退到分箱 + 放大。
void patchApsHqrawLive(void **buffer, int length);
// 强制真 50MP：放宽 HQRAW 节点的 drcGain 门槛，并把生效范围钉在主摄 1× 与长焦光学 2.7×。
// 第 311 轮起，files/jiege/hp_gates 存在时改用用户给的自定义门槛（1.7× 跟主摄、5.4× 跟长焦）。
void patchApsHqrawForce(void **buffer, int length);
// 哈苏超清 2×/6× 真像素：把 HQRAW 节点的 zoomRatio 窗口与 plan[0].planCondition 的上界一起抬到 2.4，
// 让 2×/6× 走 50MP QBC 采集再裁切（物理上限：主摄 48mm ≈ 9.6MP 真实像素）。
void patchApsHqrawWideZoom(void **buffer, int length);
void patchApsTele54Binning(void **buffer, int length);

// Decision-config helper (decision_cond.cpp): replace one literal inside the condition object of the
// decision node named modeName, without touching the same literal in any other node.
bool replaceInModeCondition(std::string &text, const char *modeName, const std::string &from,
                            const std::string &to);
// Same scoping, but replaces the number that follows keyPrefix (the served config prints 4.0 as "4").
bool replaceValueInModeCondition(std::string &text, const char *modeName, const std::string &prefix,
                                 const char *value);
// Same node scoping, but over the whole node body (condition + algoResult), so one plan's result can
// be rewritten. The search stops at the node's own ,"nextMode" / ,"childMode".
bool replaceInModeBody(std::string &text, const char *modeName, const std::string &from,
                       const std::string &to);

// Same two helpers, but scoped to the whole node object (condition + every plan), which is the only
// way to reach plan[].planCondition.
bool replaceInModeNode(std::string &text, const char *modeName, const std::string &from,
                       const std::string &to);
bool replaceValueInModeNode(std::string &text, const char *modeName, const std::string &prefix,
                            const char *value);
// Same scoping, but replaces the number after the nth occurrence of prefix, and only when the
// current value starts with expectPrefix (the ODM file says 1.600000, the served copy says 1.6).
bool replaceNthValueInModeNode(std::string &text, const char *modeName, const std::string &prefix,
                               int nth, const std::string &expectPrefix, const char *value);

// Normal-mode 25MP unlock (unlock25mp.cpp): serves the relaxed config copies while the switch is on.
const char *unlock25mpRemapPath(const char *path, char *buf, size_t n);

// Soft light replacement (soft_light.cpp): called for every library the camera process loads.
void onLibraryLoadedForSoftLight(HookFunction hook, const char *name, void *handle);

// 21mm probe (wide21_probe.cpp): logs the APS crop helpers while files/jiege/wide21e exists.
void installWide21Probe(HookFunction hook, void *handle);

// Master Ultra HDR (master_tree_probe.cpp): reads the native decision result and, while
// files/jiege/master_tree exists, appends the two HDR nodes to a professional capture's algo list.
void installMasterTreeProbe(HookFunction hook, const char *name, void *handle);

// Crash backtrace (crash_trace.cpp): while files/jiege/crash_trace exists, a late SIGSEGV/SIGABRT
// handler writes the faulting thread's call stack to files/jiege/crash_trace.log and then chains to
// the handler it replaced, so the process still dies exactly as before. Diagnostics only.
void installCrashTrace();

// POP 流光's light leak (pop_glow.cpp): composited onto the Meishe render output on both paths.
void popGlowTexture(unsigned texture, int width, int height);
void popGlowHostBuffer(const void *info);
// POP adjust panel drawn by us on the preview texture (pop_adjust.cpp): light/temp/tone/vibrance.
void popAdjustTexture(unsigned int texture, int width, int height, int internalFormat = 0, bool base = false);
// The same look on the still's host P010 buffer (the still never goes through MsRenderHDRTexture).
void popAdjustHostBuffer(const void *info);
void popGlowHardwareBuffer(void *buffer);

// GR port: called for every library the camera process loads.
void onLibraryLoadedForGr(HookFunction hook, const char *name, void *handle);
// True while BasicTone processes a master capture (set by the GR port's processCore hook).
bool basicToneMasterFrame();

// Master LUT slots (master_lut_slots.cpp): called for every library the camera process loads.
void onLibraryLoadedForLutSlots(HookFunction hook, const char *name, void *handle);

// Master colour (master_color.cpp).
extern void *gAlgoInterfaceHandle;  // libAlgoInterface handle (its deps include libcamera_metadata)
struct MasterColorCapture {
    int cct = 0;
    std::array<float, 9> ccm{};
    std::string cameraId;    // physical camera of the frame
    std::string lens;        // its scene front stage profile
    std::array<float, 4> param{NAN, NAN, NAN, NAN};  // look parameters (mastercolor::Key::param)
    int luxIndex = -1;
    bool luxBlend = false;
    std::string look = "hncs";
    float exposureEv = 0;
    float toneWeight = 1;    // blend mode weights 0..1; 1 / 1 = replacement
    float colourWeight = 1;
    std::array<float, 3> density{1, 1, 1};
};
// Master colour selected in the module UI: false = stock master LMT, else look = hncs / lumix_* / film_*,
// with the exposure compensation (EV) on top of the engine's default exposure and, in blend mode, how much of
// the look replaces the stock tone and colour (0..1, 1 / 1 = plain replacement).
bool masterColorLook(std::string &look, float &exposureEv, float &toneWeight, float &colourWeight, std::array<float, 3> &density, std::array<float, 4> &param);
bool masterColorCaptureInfo(void *frame, int cctFromParams, MasterColorCapture &out);
std::string masterColorCaptureDir(const MasterColorCapture &capture, int width, int height);
void masterColorPreparePath(const char *path);
const char *masterColorRemapPath(const char *path, char *buf, size_t n);
