#!/usr/bin/env python3
"""Host-side test for the POP P010 still transform (M4 F4).

Compiles lafa-port/app/src/main/cpp/pop_adjust_still.h with the host g++ and checks, on a synthetic
P010 frame:

  * every luma row is transformed (the F4 bug left odd rows untouched),
  * every pixel is transformed exactly once (the F4 bug applied each block twice),
  * the U/V pair is written once per 2x2 block, as the mean of the four pixel chromas,
  * splitting the row pairs across threads gives the same frame as one thread,

and, statically, that pop_adjust.cpp drives the loop through pop_still::adjustAll instead of the old
single-row loop.

Expected values are recomputed here in Python from the documented shader maths, so the C++ side is
not compared against itself.

Run: python3 tools/pop_still_test.py
"""
from __future__ import annotations

import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CPP_DIR = ROOT / "lafa-port/app/src/main/cpp"
HEADER = CPP_DIR / "pop_adjust_still.h"
ADJUST_CPP = CPP_DIR / "pop_adjust.cpp"

W, H = 8, 6
KR, KB = 0.2627, 0.0593
KG = 1.0 - KR - KB
# Limited-range P010: Y 64..940, chroma centred on 512 (the shape the camera hands us).
Y_SCALE, C_SCALE, Y_OFF = 876.0, 896.0, 64.0

MAIN_CPP = r"""
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <vector>
#include "pop_adjust_still.h"

struct Frame {
    std::vector<uint16_t> y, uv;
    int w = 0, h = 0, strideY = 0, strideUV = 0;
    float kr = 0.2627f, kb = 0.0593f;
    float yScale = 876.0f, cScale = 896.0f;
    float yOff = 64.0f;

    uint16_t get(const uint16_t *p) const { return uint16_t(*p & 0x3ff); }
    void put(uint16_t *p, uint16_t code) const { *p = code; }
    uint16_t *row(int r) const { return const_cast<uint16_t *>(y.data()) + size_t(r) * size_t(w); }
    // u()/v() mirror the device descriptor: one U word then one V word per 2x2 block.
    uint16_t *u(int x, int r) const {
        return const_cast<uint16_t *>(uv.data()) + size_t(r) * size_t(w) + size_t(x) * 2;
    }
    uint16_t *v(int x, int r) const { return u(x, r) + 1; }
};

static Frame make_frame(int w, int h) {
    Frame f;
    f.w = w;
    f.h = h;
    f.strideY = w * 2;
    f.strideUV = w * 2;
    f.y.assign(size_t(w) * size_t(h), 0);
    f.uv.assign(size_t(w) * size_t(h / 2), 0);
    for (int r = 0; r < h; r++)
        for (int c = 0; c < w; c++)
            f.y[size_t(r) * size_t(w) + size_t(c)] = uint16_t(120 + r * 23 + c * 7);
    for (int r = 0; r < h / 2; r++)
        for (int c = 0; c < w / 2; c++) {
            uint16_t *u = const_cast<uint16_t *>(f.uv.data()) + size_t(r) * size_t(w) + size_t(c) * 2;
            u[0] = uint16_t(520 + r * 5 + c * 3);   // U
            u[1] = uint16_t(498 + r * 4 + c * 2);   // V
        }
    return f;
}

static void dump(const Frame &f, const char *path) {
    FILE *fp = std::fopen(path, "w");
    for (size_t i = 0; i < f.y.size(); i++) std::fprintf(fp, "%u ", unsigned(f.y[i]));
    std::fprintf(fp, "\n");
    for (size_t i = 0; i < f.uv.size(); i++) std::fprintf(fp, "%u ", unsigned(f.uv[i]));
    std::fprintf(fp, "\n");
    std::fclose(fp);
}

static void configure(Frame &f, int full) {
    f.yScale = full ? 1023.0f : 876.0f;
    f.cScale = full ? 1023.0f : 896.0f;
    f.yOff = full ? 0.0f : 64.0f;
}

int main(int argc, char **argv) {
    if (argc < 9) return 2;
    int full = std::atoi(argv[8]);
    pop_still::Values v;
    v.sat = float(std::atof(argv[1]));
    v.light = float(std::atof(argv[2]));
    v.tone = float(std::atof(argv[3]));
    v.temp = float(std::atof(argv[4]));
    int threads = std::atoi(argv[5]);

    Frame one = make_frame(8, 6);
    configure(one, full);
    pop_still::adjustAll(one, v, 0, 1);
    dump(one, argv[6]);

    Frame multi = make_frame(8, 6);
    configure(multi, full);
    for (int t = 0; t < threads; t++) pop_still::adjustAll(multi, v, t, threads);
    dump(multi, argv[7]);
    return 0;
}
"""


def clamp01(x):
    return 0.0 if x < 0.0 else (1.0 if x > 1.0 else x)


def reference(y_codes, uv_codes, sat, light, tone, temp, y_scale, c_scale, y_off):
    """Independent Python copy of the shader maths, applied once per pixel."""
    out_y = [0] * (W * H)
    out_uv = [0] * (W * (H // 2))
    for by in range(H // 2):
        for bx in range(W // 2):
            base = by * W + bx * 2
            cb = (uv_codes[base] - 512.0) / c_scale
            cr = (uv_codes[base + 1] - 512.0) / c_scale
            sum_u = sum_v = 0.0
            for j in range(2):
                for i in range(2):
                    row = by * 2 + j
                    col = bx * 2 + i
                    yy = (y_codes[row * W + col] - y_off) / y_scale
                    r = yy + 2.0 * (1.0 - KR) * cr
                    b = yy + 2.0 * (1.0 - KB) * cb
                    g = (yy - KR * r - KB * b) / KG
                    r *= 1.0 + 0.45 * light
                    g *= 1.0 + 0.45 * light
                    b *= 1.0 + 0.45 * light
                    c = 1.0 + 0.22 * light
                    r = (r - 0.5) * c + 0.5
                    g = (g - 0.5) * c + 0.5
                    b = (b - 0.5) * c + 0.5
                    r *= 1.0 + 0.20 * temp
                    b *= 1.0 - 0.20 * temp
                    r *= 1.0 + 0.12 * tone
                    b *= 1.0 + 0.12 * tone
                    g *= 1.0 - 0.10 * tone
                    luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
                    spread = max(r, g, b) - min(r, g, b)
                    vib = sat * (1.0 - min(max(spread * 1.6, 0.0), 1.0))
                    mix = 1.0 + 1.2 * vib
                    r = luma + (r - luma) * mix
                    g = luma + (g - luma) * mix
                    b = luma + (b - luma) * mix
                    r, g, b = clamp01(r), clamp01(g), clamp01(b)
                    y2 = KR * r + KG * g + KB * b
                    out_y[row * W + col] = int(round(y2 * y_scale + y_off))
                    sum_u += (b - y2) / (2.0 * (1.0 - KB))
                    sum_v += (r - y2) / (2.0 * (1.0 - KR))
            out_uv[base] = int(round(sum_u * 0.25 * c_scale + 512.0))
            out_uv[base + 1] = int(round(sum_v * 0.25 * c_scale + 512.0))
    return out_y, out_uv


def input_frame():
    y = [120 + r * 23 + c * 7 for r in range(H) for c in range(W)]
    uv = [0] * (W * (H // 2))
    for by in range(H // 2):
        for bx in range(W // 2):
            base = by * W + bx * 2
            uv[base] = 520 + by * 5 + bx * 3
            uv[base + 1] = 498 + by * 4 + bx * 2
    return y, uv


def parse(path):
    parts = Path(path).read_text().split("\n")
    return [int(x) for x in parts[0].split()], [int(x) for x in parts[1].split()]


def main() -> int:
    if not HEADER.is_file():
        print("FAIL: missing", HEADER)
        return 1
    cpp_text = ADJUST_CPP.read_text(encoding="utf-8")
    if "pop_still::adjustAll" not in cpp_text:
        print("FAIL: pop_adjust.cpp does not drive the loop through pop_still::adjustAll")
        return 1
    if "uint16_t *rowY = img.row(y);" in cpp_text:
        print("FAIL: pop_adjust.cpp still writes a single luma row (F4 regression)")
        return 1

    failures = []
    y_in, uv_in = input_frame()
    with tempfile.TemporaryDirectory() as tmp_str:
        tmp = Path(tmp_str)
        src = tmp / "main.cpp"
        src.write_text(MAIN_CPP, encoding="utf-8")
        binp = tmp / "pop_still_test"
        build = subprocess.run(
            ["g++", "-std=c++17", "-O1", "-I", str(CPP_DIR), str(src), "-o", str(binp)],
            capture_output=True, text=True)
        if build.returncode != 0:
            print("FAIL: compile error")
            print(build.stderr[:4000])
            return 1

        cases = [  # sat, light, tone, temp
            (0.0, 0.0, 0.0, 1.0),
            (0.0, 0.0, 0.0, -1.0),
            (0.0, 1.0, 0.0, 0.0),
            (0.0, 0.0, 1.0, 0.0),
            (1.0, 0.0, 0.0, 0.0),
            (0.0, 0.0, 0.0, 0.6),
        ]
        ranges = [("limited", 876.0, 896.0, 64.0, 0), ("full", 1023.0, 1023.0, 0.0, 1)]
        for range_name, y_scale, c_scale, y_off, full in ranges:
          for idx, (sat, light, tone, temp) in enumerate(cases):
            label = "%s sat=%g light=%g tone=%g temp=%g" % (range_name, sat, light, tone, temp)
            out1 = tmp / ("one-%s-%d.txt" % (range_name, idx))
            out2 = tmp / ("multi-%s-%d.txt" % (range_name, idx))
            run = subprocess.run(
                [str(binp), str(sat), str(light), str(tone), str(temp), "3", str(out1), str(out2),
                 str(full)], capture_output=True, text=True)
            if run.returncode != 0:
                failures.append("%s: run failed rc=%d %s" % (label, run.returncode, run.stderr[:300]))
                continue
            got_y, got_uv = parse(out1)
            multi_y, multi_uv = parse(out2)
            exp_y, exp_uv = reference(y_in, uv_in, sat, light, tone, temp, y_scale, c_scale, y_off)
            for row in range(H):
                if all(got_y[row * W + c] == y_in[row * W + c] for c in range(W)):
                    failures.append("%s: luma row %d untouched (skipped row)" % (label, row))
            for i in range(W * H):
                if abs(got_y[i] - exp_y[i]) > 1:
                    failures.append("%s: Y[row %d, col %d] %d != %d"
                                    % (label, i // W, i % W, got_y[i], exp_y[i]))
            for base in range(W * (H // 2)):
                if abs(got_uv[base] - exp_uv[base]) > 1:
                    failures.append("%s: UV[%s] %d != %d"
                                    % (label, "U" if base % 2 == 0 else "V", got_uv[base], exp_uv[base]))
            if got_y != multi_y or got_uv != multi_uv:
                failures.append("%s: threaded result differs from single thread" % label)

    if failures:
        print("FAIL")
        for line in failures[:20]:
            print("  ", line)
        return 1
    print("PASS: pop_still row-pair transform covers every row, applies each pixel once, "
          "and is thread-split invariant")
    return 0


if __name__ == "__main__":
    sys.exit(main())
