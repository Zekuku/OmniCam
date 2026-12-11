#!/usr/bin/env python3
"""Rebuild the 64^3 master preview tables so the factory colour survives lafa's preview domain.

Why
---
`/odm/etc/camera/basictone/lmt/LMTLut0..5` are the master look: an S curve (neutral axis) plus a
saturation boost. They were authored for the *capture* domain, but lafa's master preview is a
display-encoded 8-bit surface, so feeding them raw blows the viewfinder out (+45 % luma, clipping
from 0.75 up).

What the factory table is designed for (measured, `artifacts/master-gamma/`):
    grey in -> out   0.13->0.066  0.25->0.226  0.38->0.592  0.51->0.827  0.76->0.997
Read as display values that is a hard S curve with a 2.7-2.9 mid slope. Read as *linear* values
(decode the display preview by gamma 2.2, run the table, encode back) it becomes
    0.13->0.096  0.25->0.177  0.38->0.280  0.51->0.450  0.63->0.764  0.76->0.945
i.e. a gentler S curve whose average tone matches the still (0.518 vs 0.500), which is what the
preview should show.

So: T'(x) = enc( T( dec(x) ) ), dec/enc = gamma. Applied per channel to the whole cube, so the
table's chroma character (its saturation boost and hue shifts) is carried over intact.

Usage
-----
    python3 tools/bake_master_domain.py <stock.lmt> <out.lmt> [gamma] [--blend K]

gamma  2.2 = sRGB-ish display (default), 2.4 = BT.1886, 1.0 = no domain change (stock)
--blend K  0..1, how much of the baked S curve to keep in the *luma* direction only (default 1.0)
"""
import sys
import numpy as np

N = 64
AX = np.arange(N) / (N - 1.0)


def load(p):
    return np.fromfile(p, dtype='<f4').reshape(3, N, N, N).transpose(0, 3, 2, 1).astype(np.float64)


def save(p, t):
    t.transpose(0, 3, 2, 1).astype('<f4').tofile(p)


def warp(table, gamma):
    """enc(T(dec(x))) on the full 3D cube (per-channel decode / encode, trilinear lookup)."""
    # decode the lattice positions
    coords = np.clip(AX, 0, 1) ** gamma              # display value -> the table's (linear) domain
    idx = coords * (N - 1)
    i0 = np.clip(np.floor(idx).astype(int), 0, N - 2)
    f = (idx - i0)[:, None, None]

    out = np.empty_like(table)
    for c in range(3):
        plane = table[c]
        # sample along the red axis first, then green, then blue (separable trilinear)
        a = plane[i0, :, :] * (1 - f) + plane[i0 + 1, :, :] * f        # (N,64,64) over r
        g0 = i0[:, None] * 0                                            # placeholder
        # green axis
        gg0 = i0[None, :, None]
        gf = f[None, :, :] if False else (idx - i0)[None, :, None]
        b1 = a[:, gg0, np.arange(N)[None, None, :]].squeeze() if False else None
        # do it the simple way: loop over g, vectorised over r and b
        tmp = np.empty((N, N, N))
        for g in range(N):
            gi = idx[g]
            g0i = int(np.clip(np.floor(gi), 0, N - 2)); gfr = gi - g0i
            tmp[:, g, :] = a[:, g0i, :] * (1 - gfr) + a[:, g0i + 1, :] * gfr
        res = np.empty((N, N, N))
        for b in range(N):
            bi = idx[b]
            b0i = int(np.clip(np.floor(bi), 0, N - 2)); bfr = bi - b0i
            res[:, :, b] = tmp[:, :, b0i] * (1 - bfr) + tmp[:, :, b0i + 1] * bfr
        out[c] = res
    return np.clip(out, 0, 1) ** (1.0 / gamma)       # back to display


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    blend = 1.0
    for a in sys.argv[1:]:
        if a.startswith('--blend'):
            blend = float(a.split('=')[1]) if '=' in a else 1.0
            args = [x for x in args if not x.startswith('--')]
    src, dst = args[0], args[1]
    gamma = float(args[2]) if len(args) > 2 else 2.2

    table = load(src)
    out = warp(table, gamma) if gamma != 1.0 else table.copy()

    if blend < 1.0:
        # keep only part of the S curve's luma change; leave chroma as baked
        LUMA = np.array([0.2126, 0.7152, 0.0722])
        grid = np.stack(np.meshgrid(AX, AX, AX, indexing='ij'), axis=-1)
        Yo = out.transpose(1, 2, 3, 0) @ LUMA
        Yb = grid @ LUMA * (out.transpose(1, 2, 3, 0) @ LUMA).mean() / max(grid @ LUMA.mean(), 1e-9)
        Yt = (1 - blend) * (grid @ LUMA) + blend * Yo
        scale = Yt / np.clip(Yo, 1e-4, 1)
        o = out.transpose(1, 2, 3, 0) * scale[..., None]
        out = np.clip(o, 0, 1).transpose(3, 0, 1, 2)

    # white stays white
    w = float(out[:, N - 1, N - 1, N - 1].mean())
    if w > 1e-6:
        out = np.clip(out / w, 0, 1)

    save(dst, out)
    idx = np.arange(N)
    print(f'{src} -> {dst}  gamma={gamma} blend={blend}')
    print('  grey  in -> out:',
          ' '.join(f'{AX[i]:.2f}->{out[0, i, i, i]:.3f}' for i in (8, 16, 24, 32, 40, 48, 56, 63)))
    for nm, (r, g, b) in {'orange': (0.60, 0.25, 0.20), 'skin': (0.65, 0.45, 0.38),
                          'blue': (0.20, 0.30, 0.60), 'green': (0.20, 0.45, 0.20),
                          'grey50': (0.50, 0.50, 0.50)}.items():
        ri, gi, bi = round(r * 63), round(g * 63), round(b * 63)
        s, o = table[:, ri, gi, bi], out[:, ri, gi, bi]
        f = lambda v: (v.max() - v.min()) / max(v.max(), 1e-9)
        print(f'  {nm:7s} stock {s.round(3)} sat {f(s):.2f}  ->  {o.round(3)} sat {f(o):.2f}')


if __name__ == '__main__':
    main()
