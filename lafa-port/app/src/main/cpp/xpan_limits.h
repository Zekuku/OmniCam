#pragma once

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

#include "native_hooks.h"

// XPAN「放宽真 50MP 成片限制」: user-editable thresholds for the true-50MP (fType 60) path.
//
// The module app cannot write the app's SharedPreferences into the camera process, so it mirrors the
// four slider values into files/jiege/xpan_limits (written only while XPAN mode + the relax switch are
// on). patchXpanSkipHqraw() reads that file at decision-config decrypt time and rewrites exactly
// two fragments of ALGO_HYBRIDRAW_MASTER_HQRAW:
//
//   1. the XPAN entry branch: instead of AND-ing the stock plan[6] limiter booleans, AND the user's
//      currentIso / fwkLuxIdx / currentdrcGain comparisons;
//   2. plan[6] itself: XPAN uses the user values, every other capture mode keeps the stock limiter
//      predicate byte for byte (so 哈苏超清 and the other HQRAW entrants are untouched).
//
// Without a valid xpan_limits file (or with relax off) native removes XPAN's HQRAW branch at decrypt
// time, so XPAN falls through to the default 63 path.
namespace xpan_limits {

constexpr char kMode[] = "ALGO_HYBRIDRAW_MASTER_HQRAW";
constexpr char kLimitsPath[] = "/data/user/0/com.oplus.camera/files/jiege/xpan_limits";

// Keep these clamps in sync with ModuleSettings / SettingsActivity slider ranges.
constexpr int kIsoMin = 400;
constexpr int kIsoMax = 12800;
constexpr int kLuxMin = 100;
constexpr int kLuxMax = 1200;
constexpr int kNightMin = 100;
constexpr int kNightMax = 1200;
constexpr int kDrcMinTenths = 5;
constexpr int kDrcMaxTenths = 80;

struct Values {
    int iso = 1650;
    int lux = 420;
    int night = 380;
    int drcTenths = 15;
};

inline bool parseInt(const char *text, int *out) {
    char *end = nullptr;
    const long value = std::strtol(text, &end, 10);
    if (end == text || *end != '\0' || value < -2147483647L || value > 2147483647L) return false;
    *out = static_cast<int>(value);
    return true;
}

inline bool parseFloat(const char *text, double *out) {
    char *end = nullptr;
    const double value = std::strtod(text, &end);
    if (end == text || *end != '\0' || end[-1] == '.' || !std::isfinite(value)) return false;
    *out = value;
    return true;
}

// Parses the key=value file written by XpanPort. All four keys must be present; values are clamped so
// a hand-edited file cannot push the decision table outside the slider ranges.
inline bool parse(const char *text, Values *out) {
    if (text == nullptr || out == nullptr) return false;
    Values values;
    bool hasIso = false, hasLux = false, hasNight = false, hasDrc = false;
    const char *cursor = text;
    while (*cursor) {
        const char *lineEnd = std::strchr(cursor, '\n');
        const size_t length = lineEnd ? static_cast<size_t>(lineEnd - cursor) : std::strlen(cursor);
        const char *equals = static_cast<const char *>(std::memchr(cursor, '=', length));
        if (equals != nullptr && equals > cursor) {
            const size_t keyLength = static_cast<size_t>(equals - cursor);
            const size_t valueLength = length - keyLength - 1;
            char buffer[32];
            if (valueLength > 0 && valueLength < sizeof buffer) {
                std::memcpy(buffer, equals + 1, valueLength);
                buffer[valueLength] = '\0';
                if (keyLength == 3 && std::memcmp(cursor, "iso", 3) == 0) {
                    if (!parseInt(buffer, &values.iso)) return false;
                    hasIso = true;
                } else if (keyLength == 3 && std::memcmp(cursor, "lux", 3) == 0) {
                    if (!parseInt(buffer, &values.lux)) return false;
                    hasLux = true;
                } else if (keyLength == 5 && std::memcmp(cursor, "night", 5) == 0) {
                    if (!parseInt(buffer, &values.night)) return false;
                    hasNight = true;
                } else if (keyLength == 3 && std::memcmp(cursor, "drc", 3) == 0) {
                    // Written with one decimal (1.5); stored as tenths to avoid float formatting drift.
                    double drc = 0;
                    if (!parseFloat(buffer, &drc)) return false;
                    const double tenths = drc * 10.0;
                    if (tenths < 5.0 || tenths > 80.0) return false;
                    values.drcTenths = static_cast<int>(std::lround(tenths));
                    hasDrc = true;
                }
            }
        }
        if (lineEnd == nullptr) break;
        cursor = lineEnd + 1;
    }
    if (!hasIso || !hasLux || !hasNight || !hasDrc) return false;
    // The app always writes slider-range values; anything outside is a truncated/corrupt file and
    // must fall back to the stock 63 path rather than silently applying an extreme threshold.
    if (values.iso < kIsoMin || values.iso > kIsoMax) return false;
    if (values.lux < kLuxMin || values.lux > kLuxMax) return false;
    if (values.night < kNightMin || values.night > kNightMax) return false;
    if (values.drcTenths < kDrcMinTenths || values.drcTenths > kDrcMaxTenths) return false;
    *out = values;
    return true;
}

inline const char *branchFrom() {
    return "\"eq2\":[\"captureMode\",\"APS_CAPMODE_XPAN_PARALLEL\"],";
}

// The stock plan[6] predicate (inner AND group); planFrom() wraps it as the exact anchor to match.
inline std::string planInner() {
    return "{\"eq\":[\"hqRawIsoLimiter\",true],"
           "\"eq1\":[\"hqRawLuxLimiter\",true],"
           "\"or\":{\"eq\":[\"hqRawNightLuxLimiter\",true],"
           "\"eq1\":[\"hqRawDrcGainLimiter\",true]}}";
}

inline std::string planFrom() {
    return "{\"and\":" + planInner() + "}";
}

// The comparison body shared by the XPAN entry gate and plan[6]'s XPAN arm.
inline std::string userCondition(const Values &values) {
    char buffer[256];
    std::snprintf(buffer, sizeof buffer,
                  "{\"lt\":[\"currentIso\",%d],\"gt\":[\"fwkLuxIdx\",%d],"
                  "\"or\":{\"gt\":[\"fwkLuxIdx\",%d],"
                  "\"lt\":[\"currentdrcGain\",%.1f]}}",
                  values.iso, values.lux, values.night, values.drcTenths / 10.0);
    return buffer;
}

// XPAN's entry branch: captureMode == XPAN && the user's four thresholds.
inline std::string gateSpec(const Values &values) {
    return "\"and3\":{\"eq\":[\"captureMode\",\"APS_CAPMODE_XPAN_PARALLEL\"],"
           "\"and2\":" + userCondition(values) + "},";
}

// plan[6] after the edit: XPAN uses the user values, every other capture mode keeps the stock
// limiter predicate (so 哈苏超清 / 其它 HQRAW 入口的结果不受 XPAN 开关影响).
inline std::string planSpec(const Values &values) {
    // Keep the non-XPAN arm flat: and4 never appears in the lafa config, while not_eq/eq/eq1/or
    // and and2 are all in use there. The outer or has two children: XPAN (user values) and
    // everything else (stock limiter predicate).
    return "{\"or\":{\"and\":{\"eq\":[\"captureMode\",\"APS_CAPMODE_XPAN_PARALLEL\"],"
           "\"and2\":" + userCondition(values) + "},"
           "\"and3\":{\"not_eq\":[\"captureMode\",\"APS_CAPMODE_XPAN_PARALLEL\"],"
           "\"eq\":[\"hqRawIsoLimiter\",true],\"eq1\":[\"hqRawLuxLimiter\",true],"
           "\"or\":{\"eq\":[\"hqRawNightLuxLimiter\",true],"
           "\"eq1\":[\"hqRawDrcGainLimiter\",true]}}}}";
}

// Applies both edits to a copy; false means at least one anchor was missing (nothing changes).
inline bool apply(std::string &text, const Values &values) {
    std::string edited = text;
    if (!replaceInModeCondition(edited, kMode, branchFrom(), gateSpec(values))) return false;
    if (!replaceInModeBody(edited, kMode, planFrom(), planSpec(values))) return false;
    text.swap(edited);
    return true;
}

}  // namespace xpan_limits
