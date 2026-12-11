"""Re-bake the 64^3 master LMT for the lafa preview domain.

Why:
  The stock `/odm/etc/camera/basictone/lmt/LMTLut0..5` tables are applied to the
  *preview* texture as-is (measured: they change the viewfinder by +45 % luma but
  leave the capture untouched).  Their neutral axis is a per-channel S-curve with
  slope up to 3.5 and a clip above 0.75, so on an already display-encoded preview
  a mid-grey wall lands at 0.67 instead of 0.41 -> white veil.

What this tool does:
  T'(x) = cinv(T(x))          (optionally blended with identity by `k`)
  where cinv is the inverse of the table's own neutral (grey axis) curve.
  Result: the grey axis is exactly identity (exposure no longer lifted), while the
  table's per-channel deviations - its saturation / colour character - survive.

Usage:
  python3 tools/bake_master64.py <stock.lmt> <out.lmt> [k] [gain]
    k     0..1  how much of the stock look to keep (default 1.0)
    gain        final gain on the code axis (default 1.0)
    gamma       final power on the code axis, out = gain * out**gamma (default 1.0)
"""
import numpy as np
import sys

N = 64
P = N * N * N


def load(path, n=N):
    data = np.fromfile(path, dtype='<f4')
    if data.size != n * n * n * 3:
        raise SystemExit(f'{path}: unexpected size {data.size}')
    return data.reshape(3, n, n, n)          # [c][b][g][r]


def save(path, table):
    table.astype('<f4').tofile(path)


def grey_curve(table):
    """Neutral axis c(v) = output of (v,v,v); all three planes agree on it."""
    axis = np.arange(N) / (N - 1.0)
    idx = np.arange(N)
    return axis, table[0, idx, idx, idx].astype(np.float64)


def invert(axis, curve):
    """Monotone inverse, with the clipped tail (curve==1.0) mapped to 1.0."""
    ys, xs = [], []
    last = -1.0
    for i in range(N):
        y = float(curve[i])
        # the stock table clips (>=0.999) from x~0.8 on; that tail carries no
        # information, and inverting it would dim pure white to ~0.8. Drop it and
        # anchor white at white instead.
        if y >= 0.999:
            break
        if y > last + 1e-6:
            ys.append(y)
            xs.append(float(axis[i]))
            last = y
    # ensure (0,0) and (1,1)
    if ys[0] > 0:
        ys.insert(0, 0.0)
        xs.insert(0, 0.0)
    ys.append(1.0)
    xs.append(1.0)
    ys = np.asarray(ys)
    xs = np.asarray(xs)
    return lambda y: np.interp(y, ys, xs)


def main():
    src, dst = sys.argv[1], sys.argv[2]
    k = float(sys.argv[3]) if len(sys.argv) > 3 else 1.0
    gain = float(sys.argv[4]) if len(sys.argv) > 4 else 1.0
    gamma = float(sys.argv[5]) if len(sys.argv) > 5 else 1.0

    table = load(src).astype(np.float64)
    axis, curve = grey_curve(table)
    cinv = invert(axis, curve)

    grid = np.arange(N) / (N - 1.0)
    out = np.empty_like(table)
    for c in range(3):
        out[c] = cinv(table[c])

    # blend with identity, then optional gain on the neutral axis
    if k < 1.0:
        ident = np.empty_like(table)
        for c in range(3):
            ident[c] = np.broadcast_to(grid[None, None, :], (N, N, N)) if c == 0 else \
                np.broadcast_to(grid[None, :, None], (N, N, N)) if c == 1 else \
                np.broadcast_to(grid[:, None, None], (N, N, N))
        out = (1.0 - k) * ident + k * out
    if gain != 1.0 or gamma != 1.0:
        out = np.clip(gain * np.power(np.clip(out, 0.0, 1.0), gamma), 0.0, 1.0)

    save(dst, out)

    # report
    diag = [int(round(v * (N - 1))) for v in (0.1, 0.25, 0.41, 0.5, 0.75, 0.9)]
    print(f'{src} -> {dst}  k={k} gain={gain} gamma={gamma}')
    print('  in     stock   baked')
    for i in diag:
        v = axis[i]
        print(f'  {v:.2f}   {curve[i]:.3f}   {out[0, i, i, i]:.3f}')
    print('  headroom: max baked value %.3f, clip count %d'
          % (out.max(), int((out >= 0.999).sum())))


if __name__ == '__main__':
    main()
