"""Meishe filter LUT (MS-LUT) codec, for the camera's /odm/etc/camera/meishe_lut files.

Layout (little endian):
    0   ".MS-LUT "        8 bytes
    8   u32 version       1
    12  u32 grid          N (17 on this device, 32 in the 32-grid files)
    16  u32               0
    20  u32               1
    24  u32 axis flag     0: index = r*N*N + g*N + b  (b fastest)
                          1: index = b*N*N + g*N + r  (r fastest, .cube order)
    28  u32               0
    32  u32               48   (offset of the domain table)
    36  u32               0
    40  u32 header size       48 + 4*N
    44  u32               0
    48  f32 * N           domain table, 0 .. 1 in N-1 steps
    header size            u8 * N**3 * 3, R,G,B per entry

    python3 tools/mslut.py show  <file>          grid, flag, a few entries
    python3 tools/mslut.py bake  <lmt> <out> [n] [flag]   LMT (32^3 float) -> MS-LUT
    python3 tools/mslut.py cube  <file> <out>    MS-LUT -> .cube (for eyeballing)
    python3 tools/mslut.py convert <in> <out> [n] [flag]   resample any MS-LUT onto the lafa layout
"""
import os
import struct
import sys

MAGIC = b".MS-LUT "
HEADER = 48


def read(path):
    data = open(path, "rb").read()
    if data[:8] != MAGIC:
        raise ValueError(f"{path}: not an MS-LUT ({data[:8]!r})")
    version, grid, _, _, flag, _, table, _, size, _ = struct.unpack("<10I", data[8:48])
    if table != HEADER:
        raise ValueError(f"{path}: unexpected table offset {table}")
    if size != HEADER + 4 * grid:
        raise ValueError(f"{path}: header size {size} != 48 + 4*{grid}")
    body = data[size:]
    if len(body) != grid ** 3 * 3:
        raise ValueError(f"{path}: body {len(body)} != {grid}^3*3")
    return {"version": version, "grid": grid, "flag": flag, "body": body}


def index(n, flag, r, g, b):
    return (r * n * n + g * n + b) if flag == 0 else (b * n * n + g * n + r)


def entry(lut, r, g, b):
    i = index(lut["grid"], lut["flag"], r, g, b)
    return tuple(lut["body"][3 * i:3 * i + 3])


def write(path, grid, flag, rgb):
    """rgb: bytes of grid**3*3, R,G,B per entry in the order given by flag."""
    assert len(rgb) == grid ** 3 * 3, (len(rgb), grid ** 3 * 3)
    out = bytearray(MAGIC)
    out += struct.pack("<10I", 1, grid, 0, 1, flag, 0, HEADER, 0, HEADER + 4 * grid, 0)
    for i in range(grid):
        out += struct.pack("<f", i / (grid - 1))
    out += rgb
    with open(path, "wb") as f:
        f.write(out)
    return len(out)


def sample_lmt(planes, r, g, b):
    """Trilinear sample of a 32^3 float LMT (planes in R,G,B; index (b*32+g)*32+r), input 0..1."""
    n = 32
    def axis(v):
        x = max(0.0, min(1.0, v)) * (n - 1)
        lo = int(x)
        hi = min(n - 1, lo + 1)
        return lo, hi, x - lo
    rl, rh, rt = axis(r)
    gl, gh, gt = axis(g)
    bl, bh, bt = axis(b)
    out = []
    for c in range(3):
        pl = planes[c]
        def at(ri, gi, bi):
            return pl[(bi * n + gi) * n + ri]
        c00 = at(rl, gl, bl) * (1 - rt) + at(rh, gl, bl) * rt
        c01 = at(rl, gh, bl) * (1 - rt) + at(rh, gh, bl) * rt
        c10 = at(rl, gl, bh) * (1 - rt) + at(rh, gl, bh) * rt
        c11 = at(rl, gh, bh) * (1 - rt) + at(rh, gh, bh) * rt
        c0 = c00 * (1 - gt) + c01 * gt
        c1 = c10 * (1 - gt) + c11 * gt
        out.append(c0 * (1 - bt) + c1 * bt)
    return out


def lmt_to_mslut(lmt_path, out_path, grid=32, flag=1):
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import lmt32
    planes = lmt32.load_planes(lmt_path)
    body = bytearray()
    for b in range(grid):
        for g in range(grid):
            for r in range(grid):
                value = sample_lmt(planes, r / (grid - 1), g / (grid - 1), b / (grid - 1))
                body += bytes(max(0, min(255, round(v * 255))) for v in value)
    if flag == 0:
        # the writer expects entries in the file's order: reindex to b-fastest
        fixed = bytearray(len(body))
        for r in range(grid):
            for g in range(grid):
                for b in range(grid):
                    src = ((b * grid) + g) * grid + r
                    dst = index(grid, 0, r, g, b)
                    fixed[3 * dst:3 * dst + 3] = body[3 * src:3 * src + 3]
        body = fixed
    return write(out_path, grid, flag, bytes(body))


def read_any(path):
    """An MS-LUT of any producer: version and grid come from the header, the axis flag is the
    field at 24 when the version is 1 (0: b fastest, 1: r fastest); the X10 files (version 4) keep
    1176 there and are b fastest."""
    data = open(path, "rb").read()
    if data[:8] != MAGIC:
        raise ValueError(f"{path}: not an MS-LUT")
    version, grid, _, _, field, _, table, _, size, _ = struct.unpack("<10I", data[8:48])
    if table != HEADER or size != HEADER + 4 * grid:
        raise ValueError(f"{path}: unexpected header layout")
    body = data[size:]
    if len(body) != grid ** 3 * 3:
        raise ValueError(f"{path}: body {len(body)} != {grid}^3*3")
    flag = field if version == 1 and field in (0, 1) else 0
    return {"version": version, "grid": grid, "flag": flag, "body": body}


def convert(src, out, grid=17, flag=0):
    """Resample any MS-LUT onto the lafa grid/flag and write it in the version-1 layout."""
    lut = read_any(src)
    n = lut["grid"]
    body = bytearray()
    for b in range(grid):
        for g in range(grid):
            for r in range(grid):
                v = []
                for c in range(3):
                    def at(ri, gi, bi):
                        i = index(n, lut["flag"], ri, gi, bi)
                        return lut["body"][3 * i + c]
                    # trilinear
                    xr = r / (grid - 1) * (n - 1); xg = g / (grid - 1) * (n - 1); xb = b / (grid - 1) * (n - 1)
                    r0, g0, b0 = int(xr), int(xg), int(xb)
                    r1, g1, b1 = min(n - 1, r0 + 1), min(n - 1, g0 + 1), min(n - 1, b0 + 1)
                    tr, tg, tb = xr - r0, xg - g0, xb - b0
                    c00 = at(r0, g0, b0) * (1 - tr) + at(r1, g0, b0) * tr
                    c01 = at(r0, g1, b0) * (1 - tr) + at(r1, g1, b0) * tr
                    c10 = at(r0, g0, b1) * (1 - tr) + at(r1, g0, b1) * tr
                    c11 = at(r0, g1, b1) * (1 - tr) + at(r1, g1, b1) * tr
                    v.append((c00 * (1 - tg) + c01 * tg) * (1 - tb) + (c10 * (1 - tg) + c11 * tg) * tb)
                body += bytes(max(0, min(255, round(x))) for x in v)
    if flag == 0:
        # the writer expects the file's order; the loop above produced r-fastest
        fixed = bytearray(len(body))
        for r in range(grid):
            for g in range(grid):
                for b in range(grid):
                    src = ((b * grid) + g) * grid + r
                    dst = index(grid, 0, r, g, b)
                    fixed[3 * dst:3 * dst + 3] = body[3 * src:3 * src + 3]
        body = fixed
    return write(out, grid, flag, bytes(body))


def to_cube(path, out_path):
    lut = read(path)
    n = lut["grid"]
    lines = [f'TITLE "MS-LUT {os.path.basename(path)}"', f"LUT_3D_SIZE {n}", "DOMAIN_MIN 0 0 0", "DOMAIN_MAX 1 1 1"]
    for b in range(n):
        for g in range(n):
            for r in range(n):
                v = entry(lut, r, g, b)
                lines.append(" ".join(f"{x / 255:.6f}" for x in v))
    open(out_path, "w").write("\n".join(lines) + "\n")


def show(path):
    lut = read(path)
    n = lut["grid"]
    print(f"{os.path.basename(path)}: grid={n} flag={lut['flag']}")
    print("  black", entry(lut, 0, 0, 0), "white", entry(lut, n - 1, n - 1, n - 1))
    print("  red  ", entry(lut, n - 1, 0, 0), "green", entry(lut, 0, n - 1, 0), "blue", entry(lut, 0, 0, n - 1))
    print("  neutral", [entry(lut, k, k, k) for k in (0, n // 4, n // 2, 3 * n // 4, n - 1)])


if __name__ == "__main__":
    command = sys.argv[1] if len(sys.argv) > 1 else ""
    if command == "show":
        show(sys.argv[2])
    elif command == "bake":
        n = int(sys.argv[4]) if len(sys.argv) > 4 else 32
        flag = int(sys.argv[5]) if len(sys.argv) > 5 else 1
        print("wrote", lmt_to_mslut(sys.argv[2], sys.argv[3], n, flag), "bytes")
    elif command == "convert":
        n = int(sys.argv[4]) if len(sys.argv) > 4 else 17
        flag = int(sys.argv[5]) if len(sys.argv) > 5 else 0
        print("wrote", convert(sys.argv[2], sys.argv[3], n, flag), "bytes")
    elif command == "cube":
        to_cube(sys.argv[2], sys.argv[3])
        print("wrote", sys.argv[3])
    else:
        sys.exit(__doc__)
