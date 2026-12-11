#!/usr/bin/env python3
"""Compose POP filter LUTs so the still cover matches the preview / live frame.

Why: the POP (retroCamera) preview gets its filter from
``MeisheFilterSDK.initRetroParams`` (camera dex), which rewrites
``SMsEffectParam.lutFilePath`` to a comma-separated *chain*:

    polaroid_sdr.mslut          -> Polaroid_normal.bin,Polaroid_flash.bin
    ccd_promist_neutral.bin     -> ccd_normal_warm.bin,ccd_normal_cold.bin,
                                   ccd_flash_warm.bin,ccd_flash_cold.bin
    glow_sdr_gen_0_1.bin        -> glow_sdr_gen_0_1_normal.bin

The still-capture thread does **not** run that mapping: it opens the raw filter
type as a single file.  For Inst that file did not even exist (the shutter
failed); for CCD/Glow it exists but holds only the first link of the chain, so
the cover comes out less filtered than the preview.  Baking the chain into the
single file the still opens makes both paths identical.

The strip below (``tools/mslut.py`` format, v1, 17^3, flag 0) is verified
against the deployed Inst LUT: composing Polaroid_normal -> Polaroid_flash
reproduces md5 e9cd1c90236dc33970711f94310ad932 byte for byte.

Usage:
    python3 tools/pop_lut_chain.py compose OUT.bin IN1.bin IN2.bin ...
    python3 tools/pop_lut_chain.py verify DEPLOYED.bin IN1.bin IN2.bin ...
"""
import struct
import sys
import hashlib


def read(path):
    data = open(path, "rb").read()
    if data[:8] != b".MS-LUT ":
        sys.exit(f"{path}: not an MS-LUT file")
    grid = struct.unpack_from("<I", data, 12)[0]
    flag = struct.unpack_from("<I", data, 24)[0]
    off = 48 + 4 * grid
    body = data[off:off + grid ** 3 * 3]
    if len(body) != grid ** 3 * 3:
        sys.exit(f"{path}: truncated body (grid {grid}, {len(body)} B)")
    return grid, flag, body


def index(grid, flag, r, g, b):
    # v1 flag 0: b fastest; flag 1: r fastest
    return (r * grid + g) * grid + b if flag == 0 else (b * grid + g) * grid + r


def sample(grid, flag, body, r, g, b):
    """Trilinear sample at continuous grid coordinates."""
    def at(ri, gi, bi):
        o = index(grid, flag, ri, gi, bi) * 3
        return body[o], body[o + 1], body[o + 2]

    r = max(0.0, min(r, grid - 1.0))
    g = max(0.0, min(g, grid - 1.0))
    b = max(0.0, min(b, grid - 1.0))
    r0, g0, b0 = int(r), int(g), int(b)
    fr, fg, fb = r - r0, g - g0, b - b0
    out = [0.0, 0.0, 0.0]
    for dr in (0, 1):
        wr = fr if dr else 1.0 - fr
        for dg in (0, 1):
            wg = fg if dg else 1.0 - fg
            for db in (0, 1):
                wb = fb if db else 1.0 - fb
                c = at(min(r0 + dr, grid - 1), min(g0 + dg, grid - 1), min(b0 + db, grid - 1))
                w = wr * wg * wb
                for i in range(3):
                    out[i] += c[i] * w
    return out


def compose(paths):
    luts = [read(p) for p in paths]
    grid = luts[0][0]
    if any(l[0] != grid for l in luts):
        sys.exit("compose: input grids differ")
    body = bytearray()
    for r in range(grid):
        for g in range(grid):
            for b in range(grid):
                v = [r * 255.0 / (grid - 1), g * 255.0 / (grid - 1), b * 255.0 / (grid - 1)]
                for (lg, lf, lb) in luts:
                    v = list(sample(lg, lf, lb,
                                    v[0] / 255.0 * (lg - 1),
                                    v[1] / 255.0 * (lg - 1),
                                    v[2] / 255.0 * (lg - 1)))
                body += bytes(max(0, min(255, round(c))) for c in v)
    return grid, body


def write(path, grid, body):
    if grid != 17:
        sys.exit("write: only 17^3 output is supported (same as the stock POP LUTs)")
    hdr = bytearray(48 + 4 * grid)
    hdr[0:8] = b".MS-LUT "
    struct.pack_into("<I", hdr, 8, 1)             # version 1 (lafa meicam rejects v3/v4)
    struct.pack_into("<I", hdr, 12, grid)
    struct.pack_into("<I", hdr, 16, 0)
    struct.pack_into("<I", hdr, 20, 1)
    struct.pack_into("<I", hdr, 24, 0)            # axis flag 0: b fastest
    struct.pack_into("<I", hdr, 28, 0)
    struct.pack_into("<I", hdr, 32, 48)           # domain table
    struct.pack_into("<I", hdr, 36, 0)
    struct.pack_into("<I", hdr, 40, 48 + 4 * grid)
    struct.pack_into("<I", hdr, 44, 0)
    for i in range(grid):
        struct.pack_into("<f", hdr, 48 + 4 * i, i / (grid - 1))
    open(path, "wb").write(bytes(hdr) + bytes(body))


def main():
    if len(sys.argv) < 4 or sys.argv[1] not in ("compose", "verify"):
        sys.exit(__doc__)
    cmd, out, inputs = sys.argv[1], sys.argv[2], sys.argv[3:]
    grid, body = compose(inputs)
    if cmd == "compose":
        write(out, grid, body)
        print(f"wrote {out}: {grid}^3, md5 {hashlib.md5(open(out, 'rb').read()).hexdigest()}")
    else:
        data = open(out, "rb").read()
        want = data[48 + 4 * grid:48 + 4 * grid + grid ** 3 * 3]
        diff = sum(1 for a, b in zip(body, want) if a != b)
        print(f"{'MATCH' if diff == 0 else 'DIFF'}: {out} vs chain {' -> '.join(inputs)} ({diff} bytes differ)")
        sys.exit(0 if diff == 0 else 1)


if __name__ == "__main__":
    main()
