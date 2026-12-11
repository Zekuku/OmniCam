#include "native_hooks.h"

#include <cstddef>
#include <string>

// Decision-config helper, shared by natural_mode.cpp and hasselblad_tags.cpp.
//
// Replaces one literal inside the `condition` object of the decision node named `modeName`, and
// nowhere else: the search stops at the node's own `,"algoResult"` / `,"singleAlgoResult"` /
// `,"prerequisiteResult"` / `,"nextMode"`. The same literal (e.g. a lux/iso bound) appears in many
// other nodes of the file, so an unscoped replace would move unrelated modes.
bool replaceInModeCondition(std::string &text, const char *modeName, const std::string &from,
                            const std::string &to) {
    std::string head = std::string("\"mode\":\"") + modeName + "\",\"condition\":";
    size_t at = text.find(head);
    if (at == std::string::npos) return false;
    size_t stop = std::string::npos;
    for (const char *marker :
         {",\"algoResult\"", ",\"singleAlgoResult\"", ",\"prerequisiteResult\"", ",\"nextMode\""}) {
        size_t p = text.find(marker, at + head.size());
        if (p != std::string::npos && (stop == std::string::npos || p < stop)) stop = p;
    }
    if (stop == std::string::npos) return false;
    size_t pos = text.find(from, at + head.size());
    if (pos == std::string::npos || pos + from.size() > stop) return false;
    text.replace(pos, from.size(), to);
    return true;
}

// Same scoping, but replaces the numeric value that follows a key prefix instead of a fixed literal:
// the served config is JSON re-serialised by the app (see Unlock25mp), which prints 4.0 as "4" while
// the ODM file says "4.0000". The value ends at the closing ']' of the comparison array.
bool replaceValueInModeCondition(std::string &text, const char *modeName, const std::string &prefix,
                                 const char *value) {
    std::string head = std::string("\"mode\":\"") + modeName + "\",\"condition\":";
    size_t at = text.find(head);
    if (at == std::string::npos) return false;
    size_t stop = std::string::npos;
    for (const char *marker :
         {",\"algoResult\"", ",\"singleAlgoResult\"", ",\"prerequisiteResult\"", ",\"nextMode\""}) {
        size_t p = text.find(marker, at + head.size());
        if (p != std::string::npos && (stop == std::string::npos || p < stop)) stop = p;
    }
    if (stop == std::string::npos) return false;
    size_t pos = text.find(prefix, at + head.size());
    if (pos == std::string::npos || pos + prefix.size() > stop) return false;
    size_t begin = pos + prefix.size();
    size_t end = text.find(']', begin);
    if (end == std::string::npos || end > stop || end <= begin) return false;
    if (text.compare(begin, end - begin, value) == 0) return false;
    text.replace(begin, end - begin, value);
    return true;
}
namespace {

// 整个节点对象的范围：从 "mode":"<name>" 到下一个 "mode":"（或文件末尾）。
// replaceInModeCondition 只扫到 ",\"algoResult\" 就停，所以改不到 plan[].planCondition；
// 哈苏超清 2×/6× 的 QBC 计划需要同时改节点条件里的 zoomRatio 窗口和 plan[0].planCondition
// 的上界（第 229 轮的坑：只放节点条件，2× 仍会掉进 plan[1] 的 4X izoom，亮场直接 SIGTRAP）。
bool modeNodeRange(const std::string &text, const char *modeName, size_t &begin, size_t &end) {
    const std::string head = std::string("\"mode\":\"") + modeName + "\"";
    const size_t at = text.find(head);
    if (at == std::string::npos) return false;
    const size_t next = text.find("\"mode\":\"", at + head.size());
    begin = at;
    end = (next == std::string::npos) ? text.size() : next;
    return end > begin;
}

}  // namespace

// 与 replaceInModeCondition 相同的替换，但收口在整个节点对象内（condition + 所有 plan）。
// 节点名的引号让 "ALGO_HYBRIDRAW_MASTER_HQRAW" 不会匹配到 "ALGO_HYBRIDRAW_MASTER_HQRAW_200M"。
bool replaceInModeNode(std::string &text, const char *modeName, const std::string &from,
                       const std::string &to) {
    size_t begin = 0;
    size_t end = 0;
    if (!modeNodeRange(text, modeName, begin, end)) return false;
    size_t pos = text.find(from, begin);
    if (pos == std::string::npos || pos + from.size() > end) return false;
    text.replace(pos, from.size(), to);
    return true;
}

// 同上，但按「键前缀 + 数字」替换：设备上被服务的那份是 App 重新序列化的紧凑副本（1.6），
// ODM 原文件是 1.600000。值以比较数组的 ']' 收口。
bool replaceValueInModeNode(std::string &text, const char *modeName, const std::string &prefix,
                            const char *value) {
    size_t begin = 0;
    size_t end = 0;
    if (!modeNodeRange(text, modeName, begin, end)) return false;
    size_t pos = text.find(prefix, begin);
    if (pos == std::string::npos || pos + prefix.size() > end) return false;
    size_t valueBegin = pos + prefix.size();
    size_t valueEnd = text.find(']', valueBegin);
    if (valueEnd == std::string::npos || valueEnd > end || valueEnd <= valueBegin) return false;
    if (text.compare(valueBegin, valueEnd - valueBegin, value) == 0) return false;
    text.replace(valueBegin, valueEnd - valueBegin, value);
    return true;
}

// 在节点范围内把「第 nth 个 prefix 后面那个数字」换掉，且只有当现值以 expectPrefix 开头时才动手。
// 用来区分 plan[0]/plan[1] 的 zoomRatio 界：ODM 原文件写 1.600000、App 重新序列化后写 1.6，
// 按「1.6 前缀」匹配两种形态，避免固定字面量在真机上静默失效（第 294 轮的坑）。
bool replaceNthValueInModeNode(std::string &text, const char *modeName, const std::string &prefix,
                               int nth, const std::string &expectPrefix, const char *value) {
    size_t begin = 0;
    size_t end = 0;
    if (!modeNodeRange(text, modeName, begin, end)) return false;
    size_t pos = begin;
    int seen = 0;
    while (true) {
        pos = text.find(prefix, pos);
        if (pos == std::string::npos || pos + prefix.size() > end) return false;
        if (seen == nth) break;
        seen++;
        pos += prefix.size();
    }
    size_t valueBegin = pos + prefix.size();
    size_t valueEnd = text.find(']', valueBegin);
    if (valueEnd == std::string::npos || valueEnd > end || valueEnd <= valueBegin) return false;
    const std::string current = text.substr(valueBegin, valueEnd - valueBegin);
    if (current.rfind(expectPrefix, 0) != 0) return false;
    if (current == value) return false;
    text.replace(valueBegin, valueEnd - valueBegin, value);
    return true;
}

// Same node scoping as replaceInModeCondition, but the search covers the node body (condition and
// algoResult) instead of stopping at ,"algoResult": this is what rewrites a single plan's
// planResult. Both anchors are node-local, so the same literal in another mode is untouched.
bool replaceInModeBody(std::string &text, const char *modeName, const std::string &from,
                       const std::string &to) {
    std::string head = std::string("\"mode\":\"") + modeName + "\"";
    size_t at = text.find(head);
    if (at == std::string::npos) return false;
    size_t stop = text.size();
    for (const char *marker : {",\"nextMode\"", ",\"childMode\""}) {
        size_t p = text.find(marker, at + head.size());
        if (p != std::string::npos && p < stop) stop = p;
    }
    size_t pos = text.find(from, at + head.size());
    if (pos == std::string::npos || pos + from.size() > stop) return false;
    text.replace(pos, from.size(), to);
    return true;
}
