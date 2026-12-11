#!/usr/bin/env python3
"""Fit a 64^3 master preview table from measured (preview, still) pairs.

The master still is the reference: it carries the factory colour.  The preview runs the same
shoot through a different chain (identity table = no extra transform), and the measurement says
the preview lands ~3 % brighter and noticeably less saturated than the still.  This tool turns
that measured gap into a 64^3 table so the viewfinder shows what the photo will look like.

Model (smooth, so it generalises past the calibration scene):
    Y'  = Y * g(Y)            luma curve, fit from binned medians
    out = Y' + (in - Y) * s(Y) chroma scale, per-channel offsets kept (hue preserved)

Usage:
  python3 tools/fit_master_preview.py --pairs a.png:a.jpg b.png:b.jpg -o out.lmt
  python3 tools/fit_master_preview.py --pairs ... --report-only
"""
import argparse, io, json, struct
import numpy as np
from PIL import Image, ImageCms

# preview content box on the 3136x1440 screenshot, and the UI masks inside it
CROP = (440, 0, 2360, 1440)
LUMA = np.array([0.2126, 0.7152, 0.0722])


def jpeg_main(path):
    d = open(path, 'rb').read()
    i = 2
    while i < len(d) - 1:
        m = d[i + 1]
        if m == 0xD9:
            return d[:i + 2]
        if m == 0xDA:
            j = i + 2 + struct.unpack('>H', d[i + 2:i + 4])[0]
            while j < len(d) - 1:
                if d[j] == 0xFF and d[j + 1] == 0xD9:
                    return d[:j + 2]
                j += 1
            return d
        ln = struct.unpack('>H', d[i + 2:i + 4])[0]
        i += 2 + ln
    return d


def to_srgb(img):
    icc = img.info.get('icc_profile')
    if not icc:
        return img.convert('RGB')
    srgb = ImageCms.createProfile('sRGB')
    return ImageCms.profileToProfile(img.convert('RGB'),
                                     ImageCms.ImageCmsProfile(io.BytesIO(icc)),
                                     srgb, outputMode='RGB')


def load_preview(path, scale=4):
    im = to_srgb(Image.open(path)).crop(CROP)
    im = im.resize((CROP[2] - CROP[0], CROP[3] - CROP[1]), Image.LANCZOS)
    return np.asarray(im).astype(np.float32) / 255.0


def load_still(path, size=(1920, 1440)):
    im = Image.open(io.BytesIO(jpeg_main(path)))
    im = to_srgb(im).resize(size, Image.LANCZOS)
    return np.asarray(im).astype(np.float32) / 255.0


def mask(h=1440, w=1920):
    m = np.ones((h, w), bool)
    m[:, 1730:] = False          # right control column
    m[1290:, :300] = False       # bottom-left EV readout
    m[:120, :520] = False        # top-left status
    return m


def pair_stats(pv, st, bins=32):
    m = mask()
    Yp = pv @ LUMA
    Ys = st @ LUMA
    Cp = pv - Yp[..., None]
    Cs = st - Ys[..., None]
    edges = np.linspace(0, 1, bins + 1)
    rows = []
    for b in range(bins):
        sel = m & (Yp >= edges[b]) & (Yp < edges[b + 1])
        n = int(sel.sum())
        if n < 2000:
            continue
        yp, ys = Yp[sel], Ys[sel]
        # chroma magnitude = mean absolute offset from grey
        cp = np.abs(Cp[sel]).mean()
        cs = np.abs(Cs[sel]).mean()
        rows.append(dict(lo=float(edges[b]), hi=float(edges[b + 1]), y=float(yp.mean()),
                         gain=float(ys.mean() / max(yp.mean(), 1e-6)),
                         sat=float(cs / max(cp, 1e-6)), n=n))
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--pairs', nargs='+', required=True, help='preview.png:still.jpg')
    ap.add_argument('-o', '--out')
    ap.add_argument('--report-only', action='store_true')
    args = ap.parse_args()

    allrows = []
    for spec in args.pairs:
        pv_path, st_path = spec.split(':')
        pv, st = load_preview(pv_path), load_still(st_path)
        rows = pair_stats(pv, st)
        print(f'== {pv_path.split("/")[-1]} vs {st_path.split("/")[-1]}')
        print('   luma  gain  sat   n')
        for r in rows:
            print(f'   {r["y"]:.3f} {r["gain"]:.3f} {r["sat"]:.3f} {r["n"]}')
        allrows.append(rows)

    ys, gs, ss = [], [], []
    for rows in allrows:
        for r in rows:
            if r['y'] < 0.05:
                continue
            ys.append(r['y']); gs.append(r['gain']); ss.append(r['sat'])
    ys, gs, ss = map(np.asarray, (ys, gs, ss))
    order = np.argsort(ys)
    ys, gs, ss = ys[order], gs[order], ss[order]
    # smooth with a 3-point kernel, then extend to [0,1] by holding the ends
    def smooth(v):
        if len(v) < 3:
            return v
        k = np.array([0.25, 0.5, 0.25])
        return np.convolve(v, k, mode='same') / np.convolve(np.ones_like(v), k, mode='same')
    gs, ss = smooth(gs), smooth(ss)
    print('\n== fitted model (luma -> gain, sat)')
    for y, g, s in zip(ys, gs, ss):
        print(f'   {y:.3f} -> x{g:.3f}  sat x{s:.3f}')

    if args.report_only or not args.out:
        json.dump({'y': ys.tolist(), 'gain': gs.tolist(), 'sat': ss.tolist()},
                  open('/tmp/fit_master_preview.json', 'w'), indent=1)
        print('\nmodel -> /tmp/fit_master_preview.json')
        return

    # build the 64^3 table
    N = 64
    ax = np.arange(N) / (N - 1.0)
    grid = np.stack(np.meshgrid(ax, ax, ax, indexing='ij'), axis=-1)   # [r][g][b][3]
    Y = grid @ LUMA
    Yc = np.clip(Y, 1e-4, 1.0)
    g = np.interp(Yc, ys, gs, left=gs[0], right=gs[-1])
    s = np.interp(Yc, ys, ss, left=ss[0], right=ss[-1])
    Yp = Y * g
    out = Yp[..., None] + (grid - Y[..., None]) * s[..., None]
    out = np.clip(out, 0.0, 1.0)
    table = out.transpose(3, 0, 1, 2)      # [ch][r][g][b]
    raw = table.transpose(0, 3, 2, 1).astype('<f4')   # [ch][b][g][r] on disk
    raw.tofile(args.out)
    print(f'\nwrote {args.out}  {raw.nbytes} B')
    print('  grey axis:', ' '.join(f'{ax[i]:.2f}->{table[0, i, i, i]:.3f}'
                                   for i in (8, 16, 24, 32, 48, 63)))
    print('  orange   :', table[:, 38, 16, 13].round(3))
    print('  skin     :', table[:, 41, 28, 24].round(3))


if __name__ == '__main__':
    main()
