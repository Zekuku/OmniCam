#include "native_hooks.h"

#include <algorithm>
#include <android/log.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <unistd.h>

// 哈苏超清（OP Camera PRO 同款）：往 APS vendor tag 配置里追加 13 条 tag。
//
// lafa 的 /odm/etc/camera/config/oplus_camera_aps_config 是加密的（01 01 开头），
// libAlgoProcess.so 的 apsDecryptBuff 在 json 解析前把它解成明文：
//   {"file_version":15.001,"file_data":[{"VendorTag":...,"Type":...,"Count":...,"Value":...}, ...]}
// 本文件在解密后的缓冲区里追加 OP Camera PRO 3.3.20 的那组 tag（见
// artifacts/live-quality/opcam-reverse.md §1.2），其中
// com.oplus.high.livephoto.back.previewsize=4096x3072 会被高像素模式的 um.s.Q2() 读走，
// 会话预览流因此从 1920×1440 变成 4096×3072。
//
// 缓冲区长度是文件大小，不能变长；所以先去掉 JSON 里字符串外的空白（能省十几 KB），
// 再在 file_data 的 ']' 前插入条目，最后补空格到原长度（与 unlock25mp 的做法一致）。

namespace {

constexpr const char *kTag = "HasselbladHP";
constexpr const char *kMarker = "/data/user/0/com.oplus.camera/files/jiege/hasselblad_hp";

const char *kEntries =
    ",{\"VendorTag\":\"com.oplus.camera.hasselblad.super.definition.support\",\"Type\":\"Byte\",\"Count\":\"1\",\"Value\":\"1\"}"
    ",{\"VendorTag\":\"com.oplus.high_pixel.global.ev.support\",\"Type\":\"Byte\",\"Count\":\"1\",\"Value\":\"1\"}"
    ",{\"VendorTag\":\"com.oplus.high.livephoto.picturesize\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"8192x6144\"}"
    ",{\"VendorTag\":\"com.oplus.down.scale.custom.imagesizes\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"4096x3072x4096x2304x4096x1880x3072x3072\"}"
    ",{\"VendorTag\":\"com.oplus.front.down.scale.custom.imagesizes\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"3280x2464x3280x1848x3280x1490x2464x2464\"}"
    ",{\"VendorTag\":\"com.oplus.camera.hasslblad.livephoto.capture.interval\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"1000\"}"
    ",{\"VendorTag\":\"com.oplus.support.highpixel.gesture_shutter\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"1\"}"
    ",{\"VendorTag\":\"com.oplus.high.livephoto.back.previewsize\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"4096x3072\"}"
    ",{\"VendorTag\":\"com.oplus.camera.highpixel.livephoto.video.max.duration\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"3000\"}"
    ",{\"VendorTag\":\"com.oplus.camera.livephoto.pts.use.timestamp\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"1\"}"
    ",{\"VendorTag\":\"com.oplus.camera.high.pixel.mode.4k.live.support\",\"Type\":\"Byte\",\"Count\":\"1\",\"Value\":\"1\"}"
    ",{\"VendorTag\":\"com.oplus.camera.4klive.kill.app.list\",\"Type\":\"String\",\"Count\":\"1\",\"Value\":\"com.oplus.games\"}"
    ",{\"VendorTag\":\"com.oplus.camera.livephoto.sub.video.height\",\"Type\":\"Byte\",\"Count\":\"1\",\"Value\":\"1440\"}"
    ",{\"VendorTag\":\"com.oplus.camera.livephoto.audio.sample.rate\",\"Type\":\"Int32\",\"Count\":\"1\",\"Value\":\"16000\"}";

constexpr const char *kPreviewKey = "com.oplus.high.livephoto.back.previewsize";

// 黑封面：亮场景的 APS 计划 ALGO_HYBRIDRAW_DAYTIME 用 ZSL 包围（APS_BRACKET_TR_ZSL_PSL_STATIC），
// 暗场景的 ALGO_HYBRIDRAW_NIGHT 用非 ZSL（APS_BRACKET_TR_PSL_STATIC）。把前者改成后者做验证。
constexpr const char *kZslMarker = "/data/user/0/com.oplus.camera/files/jiege/hp_aps_nonzl";
constexpr const char *kEvMarker = "/data/user/0/com.oplus.camera/files/jiege/hp_aps_ev";
// 50MP + 实况：亮场景 APS 会选 ALGO_HYBRIDRAW_MASTER_HQRAW，它里面的 QBC 计划输出 12MP
// stage-one，而管线按 8192x6144 取，结果整张全零（黑封面）。实况开着时让这条计划不成立，
// 回退到分箱计划 + 放大（也就是暗场景那条能出图的路线）。
constexpr const char *kHqrawMarker = "/data/user/0/com.oplus.camera/files/jiege/hp_aps_nohqraw";
// 强制真 50MP（第 217 轮）：HQRAW 节点的 drcGain 门槛在亮场/高反差场景不成立，节点被关掉，
// 决策退回「分箱 + aps_algo_upscale」，成片 fType 63（假 50MP）。这里把门槛抬到实际达不到的值，
// 并同时把生效范围钉死在主摄 1×（含 0.9×）和长焦光学 2.7× 上——2×（zoomRatio 2.2857）、
// 3×（3.0）、6×（6.0）的 zoomRatio 都落在窗口外，行为与现在完全一致。
// 第二级 marker（hp_force_hqraw_lux）再放 lux / drcIso 两道门限，留给下一轮上机时逐条验。
constexpr const char *kForceHqrawMarker = "/data/user/0/com.oplus.camera/files/jiege/hp_force_hqraw";
// 自定义门槛（第 311 轮）：五个滑块的值由 Java 侧写进 hp_gates，每行 "key=value"；native 读不到
// 模块设置，只能走文件。文件存在 = 用户开了「自定义门槛」，数值取代下面那组固定值；不存在就
// 保持「强制真 50MP」原来的 999.0 / 99999 / 999999 与 1.6 / 1.05 窗口。文件由
// HasselbladHighPixel 在相机启动时写，先写 .tmp 再改名，避免读到半截内容。
// 测试用：tools/hqraw_patch_test 用 -DHP_GATES_PATH=... 把文件指到临时目录；真机就是下面这条。
#ifndef HP_GATES_PATH
#define HP_GATES_PATH "/data/user/0/com.oplus.camera/files/jiege/hp_gates"
#endif
constexpr const char *kGatesMarker = HP_GATES_PATH;

struct HqrawGates {
    /** 文件存在 = 用户开了「自定义门槛」。 */
    bool custom = false;
    /** currentdrcGain 上限（= drc_gain，float）。 */
    std::string gain = "999.0";
    /** 主摄（logicCameraId 2）的 fwkLuxIdx / fwkDrcIso 上限。 */
    std::string luxMain = "99999";
    std::string isoMain = "999999";
    /** 长焦（logicCameraId 4）的 fwkLuxIdx / fwkDrcIso 上限。 */
    std::string luxTele = "99999";
    std::string isoTele = "999999";
};

/** 自定义门槛打开时主摄/长焦的 zoomRatio 窗口。
 *  实测（2026-12-05 14:44）：1.7× 档给 APS 的 zoomRatio 是 **2.0**（轮盘原生 2× 槽），请求侧的
 *  1.75 只是拍照 tag；5.4× 是 1.8。2× 是 2.2857、6× 是 2.2187（QBC 读出坏图/分箱）。
 *  所以窗口取 2.05：装下 1.7×（2.0）与 5.4×（1.8），仍把 2×（2.2857）和 6×（2.2187）挡在外面。 */
constexpr const char *kCustomZoomWindow = "2.05";
// 哈苏超清 2×/6× 真像素（第 294 轮）：2× 的请求倍率是主摄 2.2857，被上面 force 补丁的 lt6<1.6
// 挡在 HQRAW 节点外，只能掉进 plan[1] 的 4X izoom（亮场 HAL SIGTRAP，第 217 轮）。这里把主摄/长焦
// 的 zoomRatio 窗口和 plan[0] 的上界一起抬到 2.4，让 2×（2.2857）和 6×（2.2187）都落进 plan[0]。
// 物理上限先记住：48mm = 2.2857× 裁切，50.3MP 只有 9.63MP 真实像素落在画面里；成片可能被补到
// 6144×9216，但细节只来自那 9.6MP。两个 marker 默认都不存在。
constexpr const char *kQbc2xMarker = "/data/user/0/com.oplus.camera/files/jiege/hp_qbc_2x";
constexpr const char *kQbc6xMarker = "/data/user/0/com.oplus.camera/files/jiege/hp_qbc_6x";
// 第 310 轮实验：5.4×（长焦相对 1.8）改走 HQRAW plan[0] QBC（fType 60），不再绕到分箱。
//   hp_tele60     把 hp_qbc_6x 的「长焦窗口 + plan[0] 上界」补丁打开，并让 hp_tele54_binning 失效；
//   hp_plan1_off  额外把 plan[1]（1.6–2.7 的 4X izoom，实测 94/35 全白）的下界抬到 1.85，
//                 让 1.8 这一档只剩 plan[0]。单变量：只开 hp_tele60 时用来观察「谁赢了」。
constexpr const char *kTele60Marker = "/data/user/0/com.oplus.camera/files/jiege/hp_tele60";
constexpr const char *kPlan1OffMarker = "/data/user/0/com.oplus.camera/files/jiege/hp_plan1_off";
//   hp_plan1_qbc  另一条单变量：plan[1] 在 1.8 实测会赢（第 295 轮），那就把这个胜者的结果换成
//                 QBC/IZOOM_QBC（与 plan[0] 同款），看 HAL 在 1.8 裁切下能不能真的出 remosaic。
constexpr const char *kPlan1QbcMarker = "/data/user/0/com.oplus.camera/files/jiege/hp_plan1_qbc";
constexpr const char *kHqrawDecisionMode = "ALGO_HYBRIDRAW_MASTER_HQRAW";
constexpr const char *kHqrawMode = "ALGO_PARAM_HYBRIDRAW_MASTER_HQRAW";
constexpr const char *kDaytimeMode = "\"mode\":\"ALGO_HYBRIDRAW_DAYTIME\"";
constexpr const char *kZslBracket = "\"bracketMode\":\"APS_BRACKET_TR_ZSL_PSL_STATIC\"";
constexpr const char *kPlainBracket = "\"bracketMode\":\"APS_BRACKET_TR_PSL_STATIC\"";

bool contains(const char *text, size_t length, const char *needle) {
    size_t n = std::strlen(needle);
    if (n == 0 || length < n) return false;
    return std::search(text, text + length, needle, needle + n) != text + length;
}

/** JSON 里的空白（字符串外）全部去掉；解析结果不变，只省空间。 */
std::string compactJson(const char *text, size_t length) {
    std::string out;
    out.reserve(length);
    bool inString = false;
    bool escaped = false;
    for (size_t i = 0; i < length; i++) {
        char c = text[i];
        if (inString) {
            out.push_back(c);
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '"') {
                inString = false;
            }
            continue;
        }
        if (c == '"') {
            inString = true;
            out.push_back(c);
        } else if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
            continue;
        } else {
            out.push_back(c);
        }
    }
    return out;
}

/** 去首尾空白（含换行），供 hp_gates 的 key/value 用。 */
std::string trimAscii(const char *begin, const char *end) {
    while (begin < end && (*begin == ' ' || *begin == '\t' || *begin == '\r' || *begin == '\n')) begin++;
    while (end > begin && (end[-1] == ' ' || end[-1] == '\t' || end[-1] == '\r' || end[-1] == '\n')) end--;
    return std::string(begin, static_cast<size_t>(end - begin));
}

/**
 * 读 hp_gates。格式：每行 {@code key=value}，键是 gain / lux_main / iso_main / lux_tele / iso_tele。
 * 值会重新格式化（float 一位小数、整数十进制），不做字符串透传——避免文件里出现非 JSON 数字。
 * 文件不存在、读不出来、或某个键缺失时，对应门槛保持「全放开」的默认值。
 */
HqrawGates readHqrawGates() {
    HqrawGates gates;
    if (access(kGatesMarker, F_OK) != 0) return gates;
    FILE *file = ::fopen(kGatesMarker, "r");
    if (!file) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "HQRAW gates: unreadable, use fixed defaults");
        return gates;
    }
    gates.custom = true;
    char line[160];
    while (std::fgets(line, sizeof(line), file)) {
        char *eq = std::strchr(line, '=');
        if (!eq) continue;
        const std::string key = trimAscii(line, eq);
        const std::string value = trimAscii(eq + 1, line + std::strlen(line));
        char *end = nullptr;
        if (key == "gain") {
            const double number = std::strtod(value.c_str(), &end);
            if (end != value.c_str() && number > 0.0 && number <= 10000.0) {
                char text[32];
                std::snprintf(text, sizeof(text), "%.1f", number);
                gates.gain = text;
            }
        } else if (key == "lux_main" || key == "iso_main" || key == "lux_tele" || key == "iso_tele") {
            const long number = std::strtol(value.c_str(), &end, 10);
            if (end != value.c_str() && number >= 0 && number <= 9999999L) {
                char text[32];
                std::snprintf(text, sizeof(text), "%ld", number);
                if (key == "lux_main") gates.luxMain = text;
                else if (key == "iso_main") gates.isoMain = text;
                else if (key == "lux_tele") gates.luxTele = text;
                else gates.isoTele = text;
            }
        }
    }
    std::fclose(file);
    return gates;
}

}  // namespace

/** 把 ALGO_HYBRIDRAW_DAYTIME 的 ZSL 包围改成非 ZSL（只改这一条计划的默认值）。 */
void patchApsBracket(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return;
    if (access(kZslMarker, F_OK) != 0) return;
    const char *text = static_cast<const char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    // 所有 ZSL 包围都改成非 ZSL：亮场景下 ZSL 包围和 4K 实况叠在一起时静止图输出全零（黑封面）。
    // ZSL 只影响快门响应，不影响成片；先换长的（PSL），再换短的。
    static const char *kFrom[] = {
        "APS_BRACKET_TR_ZSL_PSL_STATIC",
        "APS_BRACKET_TR_ZSL_STATIC",
    };
    const char *kTo = "APS_BRACKET_TR_PSL_STATIC";
    size_t toLen = std::strlen(kTo);
    std::string merged(text, size);
    int changed = 0;
    for (const char *from : kFrom) {
        size_t fromLen = std::strlen(from);
        size_t at = merged.find(from);
        while (at != std::string::npos) {
            merged.replace(at, fromLen, kTo);
            changed++;
            at = merged.find(from, at + toLen);
        }
    }
    if (changed == 0) return;
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return;
    std::memset(copy, ' ', size);
    std::memcpy(copy, merged.data(), merged.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "APS ZSL -> non-ZSL x%d", changed);
}

void patchApsEvList(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return;
    if (access(kEvMarker, F_OK) != 0) return;
    const char *text = static_cast<const char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    static const char *kModes[] = {
        "\"mode\":\"ALGO_PARAM_HR_REAR_50M\"",
        "\"mode\":\"ALGO_PARAM_HYBRIDRAW_MASTER_HQRAW\"",
    };
    const char *nextKey = "\"mode\":\"";
    size_t nextLen = std::strlen(nextKey);
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return;
    // The stock block is exactly `length` bytes and has no terminator: copying size + 1 read one
    // byte past it (and past the page when it ended on a boundary).
    std::memcpy(copy, text, size);
    copy[size] = ' ';
    int changed = 0;
    for (const char *modeKey : kModes) {
        size_t modeLen = std::strlen(modeKey);
        const char *mode = std::search(text, text + size, modeKey, modeKey + modeLen);
        if (mode >= text + size) continue;
        size_t start = static_cast<size_t>(mode - text);
        const char *next = std::search(text + start + modeLen, text + size, nextKey, nextKey + nextLen);
        size_t end = (next < text + size) ? static_cast<size_t>(next - text) : size;
        for (size_t pos = start; pos + 3 <= end; ) {
            const char *hit = std::search(copy + pos, copy + end, "-18", "-18" + 3);
            if (hit >= copy + end) break;
            size_t at = static_cast<size_t>(hit - copy);
            copy[at] = '0'; copy[at + 1] = ' '; copy[at + 2] = ' ';
            changed++;
            pos = at + 3;
        }
    }
    if (changed == 0) { std::free(copy); return; }
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "APS HQRAW/50M EV -18 -> 0 x%d", changed);
}

/**
 * 50MP + 4K 实况的黑封面：决策配置里 ALGO_HYBRIDRAW_MASTER_HQRAW 的 condition 不含
 * livephoto_enable；亮场景下它被选中，里面的 QBC 计划输出 4096x3072（stage-one），
 * 而整条管线按请求的 8192x6144 取数，最终静止图全零。
 *
 * 修法：往它 condition 的 and 里补一条 eq（livephoto_enable == false）。实况关时行为不变
 * （HQRAW 照常，50MP QBC 仍是真 remosaic）；实况开时这条计划不成立，APS 回退到分箱计划，
 * 再由 aps_algo_upscale 放大到 8192x6144（与暗场景那条能出图的路线一致）。
 *
 * 只在决策配置（含 "multiAlgo"）上动手；JSON 压紧后重排，尾部补空格保持原长度。
 */
void patchApsHqrawLive(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return;
    if (access(kHqrawMarker, F_OK) != 0) return;
    const char *text = static_cast<const char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    if (!contains(text, size, "\"multiAlgo\"") || !contains(text, size, kHqrawDecisionMode)) return;

    std::string compacted = compactJson(text, size);
    if (compacted.find("\"eq1115\"") != std::string::npos) return;  // already patched
    std::string anchor = std::string("\"mode\":\"") + kHqrawDecisionMode
        + "\",\"condition\":{\"and\":{";
    size_t at = compacted.find(anchor);
    if (at == std::string::npos) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "HQRAW condition anchor missing");
        return;
    }
    // 条件对象的键名只按前缀解析（eq\\d* / lt\\d* / or），所以用带数字的 eq1115。
    static const char *kInsert = "\"eq1115\":[\"paramsHolder->livephoto_enable\",false],";
    std::string merged;
    merged.reserve(compacted.size() + 64);
    merged.append(compacted, 0, at + anchor.size());
    merged.append(kInsert);
    merged.append(compacted, at + anchor.size(), std::string::npos);
    if (merged.size() > size) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "HQRAW gate no room: %zu > %zu", merged.size(), size);
        return;
    }
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return;
    std::memset(copy, ' ', size);
    std::memcpy(copy, merged.data(), merged.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "HQRAW gated on live=false (compact %zu -> %zu, buffer %d)",
                        compacted.size(), merged.size(), length);
}

/**
 * 强制真 50MP：HQRAW 节点（fType 60 / bkMode 35 的来源）的条件里，除 captureMode 外还有三道门槛：
 *   lt  currentdrcGain < 4.0000          <- 亮场/高反差场景会越过，节点不成立 -> fType 63
 *   elt fwkLuxIdx    <= 300 / 320
 *   lt  fwkDrcIso    <  2000 / 3200
 * 本轮只放第一道（一次只动一个数），lux/iso 留给第二级 marker。
 *
 * 范围：只改 ALGO_HYBRIDRAW_MASTER_HQRAW 自己的 condition（replaceInModeCondition 收口），
 * 并在其中两个 logicCameraId 分支上各加一条 zoomRatio 窗口，把影响面钉在 G1 的两个焦段：
 * 注意 zoomRatio 是「相对当前摄像头的数码变焦」，不是 App 上的倍数（第 217 轮 A/B 实测：
 * 长焦 2.7× 那一档报 1.0，6× 报 2.2187，2× 报 2.2857——与 EXIF 的 DigitalZoomRatio 一致）。
 *   主摄分支（logicCameraId 2）：zoomRatio < 1.6       -> 1×/0.9×/小捏合；2× 的 2.2857 被排除
 *   长焦分支（logicCameraId 4）：zoomRatio < 1.05      -> 2.7×（原生 1.0）；3× 1.11、6× 2.2187 被排除
 * 主摄这条同时挡掉了 2× 落进 plan[1]（4X_IZOOM_QBC_QUARTER_FOV）那条坏路：实测补丁关时点 2×
 * 相机底座进程直接 SIGTRAP（libcamxtintlessalgo + OFEIQModule），补丁开时 2× 正常出图。
 * 窗口外的焦段照旧走原来的判断（HQRAW 不成立 -> 分箱 + 放大），行为与打补丁前一致。
 *
 * 和 patchApsHqrawLive 的关系：实况开着时那条 eq1115 仍然要求 livephoto_enable == false，
 * 所以「放宽真 50MP 成片限制」只在实况关闭时生效——这是第 43 轮修黑封面时就定下的。
 *
 * 第 311 轮「自定义门槛」：hp_gates 存在时，上面的固定值换成用户给的五个数（gain / lux_main /
 * iso_main / lux_tele / iso_tele），并把主摄/长焦窗口从 1.6/1.05 抬到 2.05、plan[0] 上界也抬到 2.05，
 * 让 1.7×（APS 倍率 2.0）跟随主摄、5.4×（APS 倍率 1.8）跟随长焦。文件不存在时行为与之前完全一致。
 * plan[0] 改不到时退回 1.6/1.05，绝不把 1.7/5.4 放进 plan[1] 的 4X izoom 坏路。
 */
void patchApsHqrawForce(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return;
    // 只看 marker：它由 HasselbladHighPixel 在「哈苏超清 + 放宽真 50MP 成片限制」同时成立时才建，
    // 关掉任一项就删。「哈苏超清」本身是 App 的 SharedPreferences，native 读不到；而
    // files/jiege/hasselblad_hp 只是实验用的强制开关（没有任何代码写它），不能拿它当闸门。
    if (access(kForceHqrawMarker, F_OK) != 0) return;
    const char *text = static_cast<const char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    if (!contains(text, size, "\"multiAlgo\"") || !contains(text, size, kHqrawDecisionMode)) return;

    std::string edited = compactJson(text, size);
    if (edited.find("\"lt6\":[\"zoomRatio\",") != std::string::npos) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "HQRAW force: already has lt6/lt7, skip");
        return;
    }
    const HqrawGates gates = readHqrawGates();
    // plan[0] 先处理：自定义窗口只有在 plan[0] 能改到时才算可用；改不到就退回 1.6/1.05，
    // 否则节点窗口放到 2.05 而 plan[0] 仍是 1.6，1.7/5.4 会掉进 plan[1] 的 4X izoom（坏路）。
    constexpr const char *kPlan0Prefix =
        "\"gt\":[\"zoomRatio\",0.999999],\"lt\":[\"zoomRatio\",";
    bool plan0Ready = false;
    if (gates.custom) {
        const std::string already = std::string(kPlan0Prefix) + kCustomZoomWindow + "]";
        if (edited.find(already) != std::string::npos) {
            plan0Ready = true;
        } else if (edited.find(kPlan0Prefix) != std::string::npos) {
            plan0Ready = replaceValueInModeNode(edited, kHqrawDecisionMode, kPlan0Prefix,
                                                kCustomZoomWindow);
        }
        if (!plan0Ready) {
            __android_log_print(ANDROID_LOG_WARN, kTag,
                "HQRAW custom: plan[0] window not found, keep 1.6/1.05");
        }
    }
    const char *mainZoom = plan0Ready ? kCustomZoomWindow : "1.6";
    const char *teleZoom = plan0Ready ? kCustomZoomWindow : "1.05";
    int steps = 0;
    // 门槛值按「键前缀 + 数字」替换：设备上真正被喂进来的那份是 App 重新序列化的 JSON（Unlock25mp
    // 的副本），4.0000 会被写成 4；ODM 原文件则是 4.0000。两种形态都要能命中。
    if (replaceValueInModeCondition(edited, kHqrawDecisionMode, "\"lt\":[\"currentdrcGain\",",
                                    gates.gain.c_str())) {
        steps++;
    }
    if (replaceInModeCondition(
            edited, kHqrawDecisionMode, "\"and2\":{\"eq\":[\"logicCameraId\",2],",
            std::string("\"and2\":{\"eq\":[\"logicCameraId\",2],\"lt6\":[\"zoomRatio\",") + mainZoom
                + "],")) {
        steps++;
    }
    if (replaceInModeCondition(
            edited, kHqrawDecisionMode, "\"and\":{\"eq\":[\"logicCameraId\",4],",
            std::string("\"and\":{\"eq\":[\"logicCameraId\",4],\"lt7\":[\"zoomRatio\",") + teleZoom
                + "],")) {
        steps++;
    }
    // 第 222 轮实测：同一个暗场，放开这两道门槛后 fType 从 63 变 60（ISO 5936→6205、保留率
    // 62.5%→18.2%），说明暗场掉 63 完全由它们造成。Zeku 决定保留，并挂在同一个「强制真 50MP」
    // 开关下（不再单独 marker）。lt/elt 的比较值放大即放宽，与原值语义方向无关。
    if (replaceInModeCondition(edited, kHqrawDecisionMode, "\"elt\":[\"fwkLuxIdx\",300]",
                               ("\"elt\":[\"fwkLuxIdx\"," + gates.luxMain + "]").c_str())) {
        steps++;
    }
    if (replaceInModeCondition(edited, kHqrawDecisionMode, "\"lt\":[\"fwkDrcIso\",2000]",
                               ("\"lt\":[\"fwkDrcIso\"," + gates.isoMain + "]").c_str())) {
        steps++;
    }
    if (replaceInModeCondition(edited, kHqrawDecisionMode, "\"elt\":[\"fwkLuxIdx\",320]",
                               ("\"elt\":[\"fwkLuxIdx\"," + gates.luxTele + "]").c_str())) {
        steps++;
    }
    if (replaceInModeCondition(edited, kHqrawDecisionMode, "\"lt\":[\"fwkDrcIso\",3200]",
                               ("\"lt\":[\"fwkDrcIso\"," + gates.isoTele + "]").c_str())) {
        steps++;
    }
    if (steps == 0) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "HQRAW force: no gate matched");
        return;
    }
    if (edited.size() > size) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "HQRAW force no room: %zu > %zu", edited.size(),
                            size);
        return;
    }
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "HQRAW forced: %d gate(s) custom=%d gain=%s luxMain=%s isoMain=%s "
                        "luxTele=%s isoTele=%s zoom=%s/%s plan0=%d (%zu -> %zu, buffer %d)",
                        steps, gates.custom ? 1 : 0, gates.gain.c_str(), gates.luxMain.c_str(),
                        gates.isoMain.c_str(), gates.luxTele.c_str(), gates.isoTele.c_str(),
                        mainZoom, teleZoom, plan0Ready ? 1 : 0, size, edited.size(), length);
}

/**
 * 哈苏超清 2×/6× 真像素：让 2×（主摄 2.2857）和 6×（长焦 2.2187）走 HQRAW 的 plan[0] QBC 采集，
 * 再按请求的数码变焦裁到 48mm / 144mm。
 *
 * 必须改两处（第 229 轮的坑）：
 *   1. 节点 condition 的 zoomRatio 窗口——只是入场券，force 补丁留的 lt6<1.6 / lt7<1.05 把 2×/6× 挡在外面；
 *   2. plan[0].planCondition 的 0.999999 < zoomRatio < 1.6——不改这里，2× 会掉进 plan[1]
 *      （4X_IZOOM_QBC_QUARTER_FOV），亮场 HAL 直接 SIGTRAP。replaceInModeCondition 只扫到
 *      ",\"algoResult\" 就停，所以这里用节点级 helper。
 *
 * 两个 marker 分开：hp_qbc_2x 只放主摄窗口，hp_qbc_6x 只放长焦窗口；plan[0] 上界是两条共用的
 * （plan 条件不看 logicCameraId，靠节点条件按摄像头分流）。两者都要求 hp_force_hqraw 先插好 lt6/lt7。
 */
void patchApsHqrawWideZoom(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return;
    const bool wide = access(kQbc2xMarker, F_OK) == 0;
    const bool tele = access(kQbc6xMarker, F_OK) == 0 || access(kTele60Marker, F_OK) == 0;
    if (!wide && !tele) return;
    if (access(kForceHqrawMarker, F_OK) != 0) return;
    // 自定义门槛的 2.05 窗口优先：实验 marker（hp_qbc_2x / hp_tele60）不应把它改成 2.4，
    // 否则 2×（2.2857）也会被放进来，走 QBC 坏图。
    if (access(kGatesMarker, F_OK) == 0) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "HQRAW wide zoom: custom gates active, skip");
        return;
    }
    const char *text = static_cast<const char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    if (!contains(text, size, "\"multiAlgo\"") || !contains(text, size, kHqrawDecisionMode)) return;

    std::string edited = compactJson(text, size);
    if (edited.find("\"gt\":[\"zoomRatio\",0.999999],\"lt\":[\"zoomRatio\",2.4]") != std::string::npos) {
        return;  // already patched
    }
    const bool wideWindow = wide && replaceValueInModeCondition(
        edited, kHqrawDecisionMode, "\"lt6\":[\"zoomRatio\",", "2.4");
    const bool teleWindow = tele && replaceValueInModeCondition(
        edited, kHqrawDecisionMode, "\"lt7\":[\"zoomRatio\",", "2.4");
    const bool planWindow = (wideWindow || teleWindow) && replaceValueInModeNode(
        edited, kHqrawDecisionMode, "\"gt\":[\"zoomRatio\",0.999999],\"lt\":[\"zoomRatio\",", "2.4");
    // 长焦 1.8 与 plan[1] 的 1.6–2.7 重叠。第 295 轮 16:34 实测 plan[1] 赢了、出 94/35 全白，
    // 所以这一档要么让 plan[0] 真正先命中，要么把 plan[1] 的下界抬出去。后者用独立 marker。
    const bool plan1Off = tele && planWindow && access(kPlan1OffMarker, F_OK) == 0
        && replaceNthValueInModeNode(edited, kHqrawDecisionMode, "\"gt\":[\"zoomRatio\",", 1,
                                     "1.6", "1.85");
    // 让 plan[1]（1.6–2.7 的 4X izoom 计划）直接产出 QBC / IZOOM_QBC：这条分支在 1.8 上实测会赢，
    // 换结果比抢顺序更可控。节点内这两个枚举各只出现一次（plan[1] 自己），所以节点级替换是安全的。
    const bool plan1Qbc = tele && planWindow && access(kPlan1QbcMarker, F_OK) == 0
        && replaceInModeNode(edited, kHqrawDecisionMode,
                             "APS_FEATURE_HYBRIDRAW_IZOOM_4X4_QBC_QUARTER_FOV",
                             "APS_FEATURE_HYBRIDRAW_QUADBAYER")
        && replaceInModeNode(edited, kHqrawDecisionMode,
                             "APS_SENSOR_MODE_4X_IZOOM_QBC", "APS_SENSOR_MODE_IZOOM_QBC");
    if (!wideWindow && !teleWindow && !planWindow) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "HQRAW wide zoom: no window matched");
        return;
    }
    if (edited.size() > size) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "HQRAW wide zoom no room: %zu > %zu", edited.size(),
                            size);
        return;
    }
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "HQRAW QBC zoom: main=%d tele=%d plan0=%d plan1off=%d plan1qbc=%d "
                        "(zoom window -> 2.4, %zu -> %zu, buffer %d)",
                        wideWindow ? 1 : 0, teleWindow ? 1 : 0, planWindow ? 1 : 0,
                        plan1Off ? 1 : 0, plan1Qbc ? 1 : 0, size, edited.size(), length);
}

// Keep the stock fallback chain when the 5.4× long-tele stop requests 1.8×.
// The marker is mirrored from the module switches (哈苏超清 + 焦段拓展) by HasselbladHighPixel;
// native code cannot read the module settings, and without this gate the 1.8× request lands in
// HQRAW (94/35) and the photo comes back all white.
void patchApsTele54Binning(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return;
    if (access("/data/user/0/com.oplus.camera/files/jiege/hp_tele54_binning", F_OK) != 0) return;
    // 第 310 轮实验：hp_tele60 要把相对 1.8 留在这条 HQRAW 链路上，所以它优先于分箱回退。
    if (access(kTele60Marker, F_OK) == 0) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "tele 5.4: binning fallback skipped (hp_tele60)");
        return;
    }
    // 自定义门槛同样把长焦窗口与 plan[0] 上界抬到 2.05，5.4× 的 1.8 会先命中 plan[0]（fType 60），
    // 不需要这条「1.8 一律踢出 HQRAW」的分箱回退——它是给没抬窗口的老行为兜底的。
    if (access(kGatesMarker, F_OK) == 0 && access(kForceHqrawMarker, F_OK) == 0) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "tele 5.4: binning fallback skipped (custom gates)");
        return;
    }
    const auto *text = static_cast<const char *>(*buffer);
    const auto size = static_cast<size_t>(length);
    if (!contains(text, size, "\"multiAlgo\"") || !contains(text, size, kHqrawDecisionMode)) return;

    std::string edited = compactJson(text, size);
    constexpr auto anchor = "\"and\":{\"eq\":[\"logicCameraId\",4],";
    constexpr auto replacement =
        "\"and\":{\"eq\":[\"logicCameraId\",4],"
        "\"or1954\":{\"not_eq\":[\"captureMode\",\"APS_CAPMODE_AI_HIGH_PIXEL\"],"
        "\"lt\":[\"zoomRatio\",1.7999],\"gt\":[\"zoomRatio\",1.8001]},";
    if (edited.find("\"or1954\"") != std::string::npos) return;
    if (!replaceInModeCondition(edited, kHqrawDecisionMode, anchor, replacement) || edited.size() > size) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "tele 5.4: HQRAW gate not applied");
        return;
    }
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return;
    std::memset(copy, ' ', size);
    std::memcpy(copy, edited.data(), edited.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag, "tele 5.4: gated HQRAW for tele HP at 1.8");
}

void injectHasselbladTags(void **buffer, int length) {
    if (!buffer || !*buffer || length <= 0) return;
    if (access(kMarker, F_OK) != 0) return;
    const char *text = static_cast<const char *>(*buffer);
    size_t size = static_cast<size_t>(length);
    if (!contains(text, size, "\"file_data\"") || !contains(text, size, "\"VendorTag\"")) return;
    if (contains(text, size, kPreviewKey)) return;

    std::string compacted = compactJson(text, size);
    size_t close = compacted.rfind(']');
    if (close == std::string::npos) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "no file_data array end");
        return;
    }
    std::string merged;
    merged.reserve(compacted.size() + std::strlen(kEntries) + 2);
    merged.append(compacted, 0, close);
    merged.append(kEntries);
    merged.append(compacted, close, std::string::npos);
    if (merged.size() > size) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "no room: %zu > %zu", merged.size(), size);
        return;
    }
    auto *copy = static_cast<char *>(std::malloc(size + 1));
    if (!copy) return;
    std::memset(copy, ' ', size);
    std::memcpy(copy, merged.data(), merged.size());
    copy[size] = '\0';
    *buffer = copy;
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "vendor tags injected (compact %zu, json %zu, buffer %d)", compacted.size(),
                        merged.size(), length);
}
