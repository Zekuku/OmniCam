#!/usr/bin/env python3
"""S2 离线验证：200MP 成片中心裁 1/2.2187  vs  50MP 分箱后同裁再放大。

用法：
  python3 tools/6x_s2_measure.py <200MP.jpg> --outdir artifacts/6x-200mp/s2

产出：
  A_200m_crop.png   200MP 中心裁切（≈5539×7384，40.9MP 真像素）
  B_50m_sim.png     50MP 分箱→同裁→Lanczos 放大到同尺寸（模拟现有 6× 链路）
  指标打印到 stdout（lap_var / 边缘往返保留率 / 1:1 对比图）
"""
import argparse, json, os
import numpy as np
from PIL import Image

Image.MAX_IMAGE_PIXELS = None
DZ = 2.2187

def lap_var(a):
    a = a.astype(np.float64)
    lap = -4*a[1:-1,1:-1] + a[:-2,1:-1] + a[2:,1:-1] + a[1:-1,:-2] + a[1:-1,2:]
    return float(lap.var())

def retention(arr, half_w):
    im = Image.fromarray(arr)
    w,h = im.size
    small = im.resize((half_w, int(round(h*half_w/w))), Image.BOX)
    back = small.resize((w,h), Image.LANCZOS)
    full = lap_var(arr)
    after = lap_var(np.asarray(back, dtype=np.uint8))
    return full, after, after/full if full else float('nan')

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("src")
    ap.add_argument("--outdir", default="artifacts/6x-200mp/s2")
    a = ap.parse_args()
    os.makedirs(a.outdir, exist_ok=True)

    im = Image.open(a.src)
    W,H = im.size
    print(f"src {os.path.basename(a.src)} {W}x{H} orient={im.getexif().get(274)}")
    g = im.convert("L"); del im

    cw, ch = round(W/DZ), round(H/DZ)          # 5539 x 7384
    left, top = (W-cw)//2, (H-ch)//2
    A = np.asarray(g.crop((left, top, left+cw, top+ch)), dtype=np.uint8)
    print(f"A 200MP crop: {A.shape[1]}x{A.shape[0]} ({A.shape[0]*A.shape[1]/1e6:.1f}MP region)")

    # 50MP 分箱读出（长边 8192）
    sw, sh = 6144, 8192
    small = g.resize((sw, sh), Image.LANCZOS)
    cw2, ch2 = round(sw/DZ), round(sh/DZ)      # 2769 x 3692
    l2, t2 = (sw-cw2)//2, (sh-ch2)//2
    Bc = small.crop((l2, t2, l2+cw2, t2+ch2))
    B = np.asarray(Bc.resize((cw, ch), Image.LANCZOS), dtype=np.uint8)
    print(f"B 50MP crop: {cw2}x{ch2} ({cw2*ch2/1e6:.1f}MP region) -> up {cw}x{ch}")

    res = {}
    for name, arr in (("A", A), ("B", B)):
        f, aft, r = retention(arr, cw//2)
        lv = lap_var(arr)
        res[name] = dict(lap=f, lap_after_roundtrip=aft, retention=r, mean=float(arr.mean()))
        print(f"{name}: lap_var={f:.1f} roundtrip={aft:.1f} retention={r*100:.1f}% mean={arr.mean():.1f}")

    # 200MP 原图自身半边往返（sanity：真 200MP 应明显低于 50MP 放大图）
    f3, aft3, r3 = retention(np.asarray(g.resize((W//2, H//2), Image.BOX)), W//4)
    res["src"] = dict(lap_full=lap_var(np.asarray(g.resize((W//2,H//2), Image.BOX))), retention_half=r3)
    print(f"src@half: retention={r3*100:.1f}%")

    Image.fromarray(A).save(os.path.join(a.outdir, "A_200m_crop.png"))
    Image.fromarray(B).save(os.path.join(a.outdir, "B_50m_sim.png"))

    # 1:1 对比图（取中心偏上的墙面细节块，A/B 同一位置）
    box = 900
    cx, cy = cw//2, ch//2
    tileA = Image.fromarray(A).crop((cx-box//2, cy-box//2, cx+box//2, cy+box//2))
    tileB = Image.fromarray(B).crop((cx-box//2, cy-box//2, cx+box//2, cy+box//2))
    cmp = Image.new("L", (box*2+12, box), 255)
    cmp.paste(tileA, (0,0)); cmp.paste(tileB, (box+12,0))
    cmp.save(os.path.join(a.outdir, "compare_1to1.png"))
    res["outdir"] = a.outdir
    print(json.dumps(res, ensure_ascii=False, indent=1))

if __name__ == "__main__":
    main()
