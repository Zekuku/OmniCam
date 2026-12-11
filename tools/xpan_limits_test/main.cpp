// Offline check of the XPAN「放宽真 50MP」edit (no device needed).
// Compiles the real decision_cond.cpp + xpan_limits.h and runs the same edit on the real lafa
// decision config for two threshold sets (relaxed 6400 / stock defaults), then verify.py checks that
// only the two intended fragments moved and that the decision outcomes match the design.
#include <cstdio>
#include <string>

#include "native_hooks.h"
#include "xpan_limits.h"

static std::string readAll(const char *path) {
    std::string out;
    FILE *file = std::fopen(path, "rb");
    if (file == nullptr) return out;
    char buffer[65536];
    size_t got;
    while ((got = std::fread(buffer, 1, sizeof buffer, file)) > 0) out.append(buffer, got);
    std::fclose(file);
    return out;
}

static void compact(std::string &text) {
    bool quoted = false, escaped = false;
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

static bool writeFile(const char *path, const std::string &text) {
    FILE *file = std::fopen(path, "wb");
    if (file == nullptr) return false;
    std::fwrite(text.data(), 1, text.size(), file);
    std::fclose(file);
    return true;
}

int main(int argc, char **argv) {
    if (argc < 4) {
        std::fprintf(stderr, "usage: %s <decision-config.plain> <relaxed.out> <defaults.out>\n",
                     argv[0]);
        return 2;
    }
    std::string text = readAll(argv[1]);
    if (text.empty()) {
        std::fprintf(stderr, "cannot read %s\n", argv[1]);
        return 2;
    }
    const size_t bufferSize = text.size();  // native sees the original (ODM multi-line) length
    compact(text);
    const size_t compactSize = text.size();

    xpan_limits::Values relaxedValues;
    if (!xpan_limits::parse("iso=6400\nlux=300\nnight=300\ndrc=2.0\n", &relaxedValues)) {
        std::fprintf(stderr, "parse failed\n");
        return 1;
    }
    xpan_limits::Values stockValues;
    if (!xpan_limits::parse("iso=1650\nlux=420\nnight=380\ndrc=1.5\n", &stockValues)) {
        std::fprintf(stderr, "parse failed\n");
        return 1;
    }

    // Reject malformed / incomplete files instead of silently applying clamped garbage.
    const char *badInputs[] = {
        "iso=6400\nlux=300\nnight=300\n",           // missing drc
        "iso=abc\nlux=300\nnight=300\ndrc=2.0\n",   // non-numeric ISO
        "iso=6400\nlux=300\nnight=300\ndrc=nan\n",  // non-finite drc
        "iso=6400\nlux=300\nnight=300\ndrc=2.0x\n", // trailing garbage
        "iso=6400\nlux=300\nnight=300\ndrc=1.\n",   // truncated decimal
    };
    for (const char *bad : badInputs) {
        xpan_limits::Values rejected;
        if (xpan_limits::parse(bad, &rejected)) {
            std::fprintf(stderr, "parse accepted invalid input: %s", bad);
            return 1;
        }
    }
    // Out-of-slider values are corrupt input, not silently clamped.
    xpan_limits::Values clamped;
    if (xpan_limits::parse("iso=1\nlux=99999\nnight=0\ndrc=99\n", &clamped)) {
        std::fprintf(stderr, "parse accepted out-of-range values\n");
        return 1;
    }
    xpan_limits::Values bounds;
    if (!xpan_limits::parse("iso=400\nlux=1200\nnight=100\ndrc=0.5\n", &bounds)
            || bounds.iso != 400 || bounds.lux != 1200 || bounds.night != 100
            || bounds.drcTenths != 5) {
        std::fprintf(stderr, "boundary parse failed\n");
        return 1;
    }

    std::string relaxed = text;
    const bool applied = xpan_limits::apply(relaxed, relaxedValues);
    std::string second = relaxed;
    const bool again = xpan_limits::apply(second, relaxedValues);
    std::string defaults = text;
    const bool defaultsApplied = xpan_limits::apply(defaults, stockValues);
    if (!writeFile(argv[2], relaxed) || !writeFile(argv[3], defaults)) return 2;
    std::printf("relaxed: iso=%d lux=%d night=%d drc=%.1f applied=%d again=%d "
                "compact %zu->%zu (+%ld), buffer %zu\n",
                relaxedValues.iso, relaxedValues.lux, relaxedValues.night,
                relaxedValues.drcTenths / 10.0, applied ? 1 : 0, again ? 1 : 0,
                compactSize, relaxed.size(),
                static_cast<long>(relaxed.size()) - static_cast<long>(compactSize), bufferSize);
    std::printf("defaults: applied=%d compact %zu->%zu (+%ld), buffer %zu\n",
                defaultsApplied ? 1 : 0, compactSize, defaults.size(),
                static_cast<long>(defaults.size()) - static_cast<long>(compactSize), bufferSize);
    const bool fits = relaxed.size() <= bufferSize && defaults.size() <= bufferSize;
    if (!fits) std::fprintf(stderr, "edited config exceeds the native buffer\n");
    return (applied && !again && defaultsApplied && fits) ? 0 : 1;
}
