#!/usr/bin/env python3
"""从 S2 的 A/B 图里自动挑纹理最强的小块，做 1:1 与 2x 像素级对比（A=200MP裁切, B=50MP模拟）。"""
import sys
import numpy as np
from PIL import Image

def lap_var(a):
    a = a.astype(np.float64)
    return float((-4*a[1:-1,1:-1] + a[:-2,1:-1] + a[2:,1:-1] + a[1:-1,:-2] + a[1:-1,2:]).var())

def main(d):
    A = Image.open(f"{d}/A_200m_crop.png").convert("L")
    B = Image.open(f"{d}/B_50m_sim.png").convert("L")
    w, h = A.size
    tile = 480
    best, bx, by = -1, 0, 0
    for y in range(tile, h - tile, tile):
        for x in range(tile, w - tile, tile):
            v = lap_var(np.asarray(A.crop((x, y, x+tile, y+tile))))
            if v > best: best, bx, by = v, x, y
    ta = A.crop((bx, by, bx+tile, by+tile)); tb = B.crop((bx, by, bx+tile, by+tile))
    out = Image.new("L", (tile*2+12, tile*2+12), 255)
    out.paste(ta, (0,0)); out.paste(tb, (tile+12,0))
    out.paste(ta.resize((tile*2, tile*2), Image.NEAREST), (0, tile+12))
    out.paste(tb.resize((tile*2, tile*2), Image.NEAREST), (tile+12, tile+12))
    p = f"{d}/compare_tile.png"
    out.save(p)
    print(f"{p} tile@({bx},{by}) lapA={best:.2f} lapB={lap_var(np.asarray(tb)):.2f}")

if __name__ == "__main__":
    main(sys.argv[1])
