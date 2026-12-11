"""lafa BasicTone LMT codec.

File layout (393216 bytes):
  plane c in R,G,B: 32*32*32 float32 little-endian
  index = (b*32 + g)*32 + r        (r innermost, b outermost)
  value = output channel c for input grid (r,g,b), nominal 0..1
"""
import struct, sys

N = 32
P = N * N * N

def load_planes(path):
    data = open(path, 'rb').read()
    assert len(data) == P * 3 * 4, (path, len(data))
    vals = struct.unpack('<%df' % (P * 3), data)
    return [vals[0:P], vals[P:2*P], vals[2*P:3*P]]

def save_planes(planes, path):
    assert len(planes) == 3
    with open(path, 'wb') as f:
        for pl in planes:
            f.write(struct.pack('<%df' % P, *pl))

def idx(r, g, b):
    # planes are [b][g][r]: b outermost, r innermost (same order as .cube)
    return (b * N + g) * N + r

def identity():
    planes = []
    for c in range(3):
        pl = [0.0] * P
        for g in range(N):
            for b in range(N):
                for r in range(N):
                    pl[idx(r, g, b)] = (r, g, b)[c] / (N - 1)
        planes.append(pl)
    return planes

def parse_cube(path):
    size = None
    vals = []
    for line in open(path, 'r', errors='ignore'):
        s = line.strip()
        if not s or s.startswith('#') or s.startswith('TITLE'):
            continue
        if s.upper().startswith('LUT_3D_SIZE'):
            size = int(s.split()[-1]); continue
        if s.upper().startswith('DOMAIN_MIN') or s.upper().startswith('DOMAIN_MAX'):
            continue
        parts = s.split()
        if len(parts) == 3:
            vals.append((float(parts[0]), float(parts[1]), float(parts[2])))
    assert size and len(vals) == size ** 3, (len(vals), size)
    return size, vals

def cube_to_lmt(cube_path, out_path, size_out=N):
    """Resample a .cube (R fastest) onto the LMT 32^3 grid (r fastest)."""
    n, vals = parse_cube(cube_path)
    def at(r, g, b):
        # .cube lists red fastest: index = (b*n + g)*n + r
        return vals[((b * n + g) * n + r)]
    def lerp(a, c, t):
        return tuple(a[i] + (c[i] - a[i]) * t for i in range(3))
    planes = [[0.0] * P for _ in range(3)]
    m = size_out - 1
    for gi in range(size_out):
        for bi in range(size_out):
            for ri in range(size_out):
                fr = ri / m * (n - 1); fg = gi / m * (n - 1); fb = bi / m * (n - 1)
                r0 = min(int(fr), n - 2); g0 = min(int(fg), n - 2); b0 = min(int(fb), n - 2)
                tr = fr - r0; tg = fg - g0; tb = fb - b0
                c00 = lerp(at(r0, g0, b0), at(r0 + 1, g0, b0), tr)
                c10 = lerp(at(r0, g0 + 1, b0), at(r0 + 1, g0 + 1, b0), tr)
                c01 = lerp(at(r0, g0, b0 + 1), at(r0 + 1, g0, b0 + 1), tr)
                c11 = lerp(at(r0, g0 + 1, b0 + 1), at(r0 + 1, g0 + 1, b0 + 1), tr)
                c0 = lerp(c00, c10, tg); c1 = lerp(c01, c11, tg)
                out = lerp(c0, c1, tb)
                i = idx(ri, gi, bi)
                for c in range(3):
                    planes[c][i] = min(max(out[c], 0.0), 1.0)
    save_planes(planes, out_path)
    return out_path

if __name__ == '__main__':
    cmd = sys.argv[1]
    if cmd == 'identity':
        save_planes(identity(), sys.argv[2]); print('wrote', sys.argv[2])
    elif cmd == 'cube':
        cube_to_lmt(sys.argv[2], sys.argv[3]); print('baked', sys.argv[2], '->', sys.argv[3])
