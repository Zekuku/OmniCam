#pragma once

#include <array>
#include <cstring>
#include <string_view>

namespace pop_front_uhdr {

// ProcPipelineC on APS 424. The native constructor reads 100 dependency names.
constexpr size_t kNameSize = 64;
constexpr size_t kNodeSize = 0x20ac;
constexpr size_t kDependencyOffset = 0x688;
constexpr size_t kDependencyCount = 100;
constexpr int kMaxNodes = 96;

struct OrderedGraph {
    char *hdrDependency = nullptr;
    char *jpegDependency = nullptr;

    explicit operator bool() const { return hdrDependency != nullptr; }

    void apply() const {
        std::memcpy(hdrDependency, "offlineIPEProc", sizeof("offlineIPEProc"));
        if (jpegDependency) {
            std::memcpy(jpegDependency, "hdrTransformUninit", sizeof("hdrTransformUninit"));
        }
    }
};

inline std::string_view name(const char *slot) {
    const auto *end = static_cast<const char *>(std::memchr(slot, '\0', kNameSize));
    return end ? std::string_view(slot, end - slot) : std::string_view(slot, kNameSize);
}

class PipelineGraph {
public:
    PipelineGraph(void *entries, int count) : entries_(static_cast<char *>(entries)), count_(count) {}

    OrderedGraph orderHdrLast() const {
        if (!entries_ || count_ < 1 || count_ > kMaxNodes) return {};
        for (int i = 0; i < count_; ++i) {
            const auto key = name(entries_ + i * kNodeSize);
            if (key.empty() || key.size() == kNameSize || find(key) != i) return {};
        }
        const int tone = find("basictoneProc");
        const int ipe = find("offlineIPEProc");
        const int hdr = find("hdrTransformProc");
        const int hdrEnd = find("hdrTransformUninit");
        const int jpeg = find("postprocess");
        if (tone < 0 || ipe < 0 || hdr < 0 || hdrEnd < 0 || jpeg < 0 ||
            !dependsOn(ipe, tone) || !dependsOn(hdrEnd, hdr) ||
            dependsOn(ipe, hdr) || dependsOn(ipe, jpeg) ||
            dependsOn(hdrEnd, jpeg) || dependsOn(hdr, ipe)) return {};

        char *hdrSlot = emptyDependency(hdr);
        if (!hdrSlot) return {};
        if (dependsOn(jpeg, hdrEnd)) return {hdrSlot, nullptr};
        char *jpegSlot = emptyDependency(jpeg);
        return jpegSlot ? OrderedGraph{hdrSlot, jpegSlot} : OrderedGraph{};
    }

private:
    int find(std::string_view key) const {
        int found = -1;
        for (int i = 0; i < count_; ++i) {
            if (name(entries_ + i * kNodeSize) == key) {
                if (found >= 0) return -1;
                found = i;
            }
        }
        return found;
    }

    char *dependency(int index, size_t slot) const {
        return entries_ + index * kNodeSize + kDependencyOffset + slot * kNameSize;
    }

    char *emptyDependency(int index) const {
        for (size_t slot = 0; slot < kDependencyCount; ++slot) {
            char *entry = dependency(index, slot);
            if (entry[0] == '\0') return entry;
        }
        return nullptr;
    }

    bool dependsOn(int from, int target) const {
        std::array<bool, kMaxNodes> visited{};
        std::array<int, kMaxNodes> pending{};
        size_t size = 0;
        pending[size++] = from;
        visited[from] = true;
        while (size) {
            const int index = pending[--size];
            for (size_t slot = 0; slot < kDependencyCount; ++slot) {
                const auto key = name(dependency(index, slot));
                if (key.empty()) continue;
                const int next = find(key);
                if (next == target) return true;
                if (next >= 0 && !visited[next]) {
                    visited[next] = true;
                    pending[size++] = next;
                }
            }
        }
        return false;
    }

    char *entries_;
    int count_;
};

}  // namespace pop_front_uhdr
