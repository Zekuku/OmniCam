// POP P010 still transform (F4).
//
// The still arrives as P010 (10-bit luma/chroma in 16-bit words) in YUV 4:2:0: one luma sample per
// pixel, one U/V pair per 2x2 block. The loop therefore works on a *row pair*: both luma rows of a
// block are written, the chroma pair is written once per block.
//
// Before this split (F4) the loop walked only even rows and wrote every block twice into the same
// even row: odd rows kept their original luma while even rows got the transform applied twice. The
// four-zero early return hid it, because M3 never took a non-zero still.
//
// The maths is kept here, free of JNI/GL/logging, so tools/pop_still_test.py can compile and check
// it on the host.
//
// Contract: the image must have an even height and an even width (readP010Still masks both with
// ~1, the producer is P010 4:2:0). adjustAll walks row pairs 0/1, 2/3, ... so an odd height would
// leave the last row untouched; that state is unreachable from the device path.
//
// Image is expected to provide: w, h, kr, kb, yScale, cScale, yOff (members) and
//   uint16_t get(const uint16_t *) const;
//   void put(uint16_t *, uint16_t) const;
//   uint16_t *row(int) const;
//   uint16_t *u(int x, int r) const;
//   uint16_t *v(int x, int r) const;
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>

namespace pop_still {

inline uint16_t clampCode(float v) { return uint16_t(std::lround(std::clamp(v, 0.0f, 1023.0f))); }

struct Values {
    float sat = 0.0f;
    float light = 0.0f;
    float tone = 0.0f;
    float temp = 0.0f;
};

/** One 2x2 block row, i.e. luma rows y and y+1 plus the U/V sample they share. */
template <class Image>
void adjustRowPair(Image &img, const Values &v, int y) {
    const float sat = v.sat, light = v.light, tone = v.tone, temp = v.temp;
    const float kr = img.kr, kb = img.kb, kg = 1.0f - kr - kb;
    const float yOff = img.yOff;
    const int w = img.w;
    uint16_t *rowU = img.u(0, y / 2);
    uint16_t *rowV = img.v(0, y / 2);
    const float cScale = img.cScale;
    for (int x = 0; x < w; x += 2) {
        const int cx = x / 2;
        const float uCode = float(img.get(&rowU[2 * cx]));
        const float vCode = float(img.get(&rowV[2 * cx]));
        const float cb = (uCode - 512.0f) / cScale;
        const float cr = (vCode - 512.0f) / cScale;
        float sumU = 0.0f, sumV = 0.0f;
        for (int j = 0; j < 2; j++) {
            uint16_t *rowY = img.row(y + j);
            for (int i = 0; i < 2; i++) {
                const int px = x + i;
                const float yy = (float(img.get(&rowY[px])) - yOff) / img.yScale;
                float r = yy + 2.0f * (1.0f - kr) * cr;
                float b = yy + 2.0f * (1.0f - kb) * cb;
                float g = (yy - kr * r - kb * b) / kg;
                // same four functions as kAdjustFragment
                r *= 1.0f + 0.45f * light;
                g *= 1.0f + 0.45f * light;
                b *= 1.0f + 0.45f * light;
                const float c = 1.0f + 0.22f * light;
                r = (r - 0.5f) * c + 0.5f;
                g = (g - 0.5f) * c + 0.5f;
                b = (b - 0.5f) * c + 0.5f;
                r *= 1.0f + 0.20f * temp;
                b *= 1.0f - 0.20f * temp;
                r *= 1.0f + 0.12f * tone;
                b *= 1.0f + 0.12f * tone;
                g *= 1.0f - 0.10f * tone;
                const float luma = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                const float spread = std::max(std::max(r, g), b) - std::min(std::min(r, g), b);
                const float vib = sat * (1.0f - std::clamp(spread * 1.6f, 0.0f, 1.0f));
                const float mix = 1.0f + 1.2f * vib;
                r = luma + (r - luma) * mix;
                g = luma + (g - luma) * mix;
                b = luma + (b - luma) * mix;
                r = std::clamp(r, 0.0f, 1.0f);
                g = std::clamp(g, 0.0f, 1.0f);
                b = std::clamp(b, 0.0f, 1.0f);
                const float y2 = kr * r + kg * g + kb * b;
                img.put(&rowY[px], clampCode(y2 * img.yScale + yOff));
                sumU += (b - y2) / (2.0f * (1.0f - kb));
                sumV += (r - y2) / (2.0f * (1.0f - kr));
            }
        }
        img.put(&rowU[2 * cx], clampCode((sumU * 0.25f) * cScale + 512.0f));
        img.put(&rowV[2 * cx], clampCode((sumV * 0.25f) * cScale + 512.0f));
    }
}

/** Thread `threadIndex` owns row pairs threadIndex, +threads, +2*threads, ... : every row pair of
 *  the frame is visited exactly once. */
template <class Image>
void adjustAll(Image &img, const Values &v, int threadIndex, int threads) {
    const int h = img.h;
    for (int y = threadIndex * 2; y + 1 < h; y += threads * 2) adjustRowPair(img, v, y);
}

}  // namespace pop_still
