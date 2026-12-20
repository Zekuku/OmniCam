#!/usr/bin/env python3
"""重烘 BasicTone 的 9 张 SC32 表，只放大「饱和轴」，对比轴原样保留（第 60 轮）。

为什么：`libCombineLut.so` 的 `fuseSCLut()` 用 `/odm/etc/camera/basictone/lmt/SC32Lut0..8`
这 9 张 32³ 表做双线性插值，断点是硬编码的 {-100, 0, 100}（sat × con 的 3×3 网格）。
实测这批表本身：**饱和轴 sat=-100 → 色度 ×0.948，sat=+100 → ×1.048（整条滑杆只有 ±5%）**，
所以滑到 -88 只有 4/255，肉眼等于没变；而对比轴是「真」的（暗部 ±25%）。

做法：对每张表的每个点，把输出拆成「亮度」+「色度」，只把色度按该表的饱和轴系数缩放，
亮度（也就是原表的对比/影调曲线）**一点不动**：
    out' = gray(out) + (out - gray(out)) * k
    灰度用 out 自己的 Rec.601 亮度，保证缩放前后亮度不变。
系数（按表序，(sat,con) 为 {-100,0,+100}²）：
    SC0/1/2  (sat=-100) → k = 1/STRENGTH
    SC3/4/5  (sat=  0)  → k = 1.0（**SC4 完全不动**，默认设置下画面与现在一致）
    SC6/7/8  (sat=+100) → k = STRENGTH

重要（2026-12-14 彩虹纹修复）：k>1 时直接乘会把暗高饱和点的通道推出 [0,1]（最低 -0.53、
最高 1.53）。BasicTone 的 SC LUT 管线只接受 [0,1] 的表值，越界值会让 POP「基础」在自然饱和度
拉正时出现大片品红/彩虹色块（真机 A/B：sc_lut.sh on 复现、off 消失）。所以缩放后必须做
**保持亮度和色相的色域压缩**：沿 gray→out 的方向把色度放回 [0,1] 内，而不是逐通道硬裁剪。

表格式（实测）：393216 B = 32³ × 3 平面 × float32 LE，平面顺序 **B, G, R**
（偏移 0 = B 平面，32768 = G，65536 = R）。脚本只按点做同点缩放，不依赖 R/G/B 的展开顺序。

用法：
    tools/sc_lut_boost.py <stock_dir> <out_dir> [strength=1.6]
    stock_dir 里是 SC32Lut0..8 原表；out_dir 写出改过的同名单文件。
"""
import math
import os
import struct
import sys

N = 32
POINTS = N * N * N            # 32768
PLANE_BYTES = POINTS * 4      # 131072
SIZE = PLANE_BYTES * 3        # 393216


def read_table(path):
    data = open(path, 'rb').read()
    if len(data) != SIZE:
        raise SystemExit('%s: %d bytes, expected %d' % (path, len(data), SIZE))
    return list(struct.unpack('<%df' % (len(data) // 4), data))


def write_table(path, values):
    with open(path, 'wb') as fh:
        fh.write(struct.pack('<%df' % len(values), *values))


def scale_channel(value, gray, k):
    """Scale chroma around gray by k, then compress along the same axis to stay in [0, 1].

    The compression keeps gray (Rec.601 luma) and hue; it only limits saturation for colours
    whose boosted channel would otherwise leave the table's legal range.
    """
    delta = (value - gray) * k
    if delta > 0:
        limit = (1.0 - gray) / delta
    elif delta < 0:
        limit = -gray / delta
    else:
        limit = 1.0
    t = min(1.0, limit)
    out = gray + delta * t
    if out < 0.0:
        return 0.0
    if out > 1.0:
        return 1.0
    return out


def boost(values, k, sat_axis):
    """把色度乘 k；亮度（Rec.601）保持不变，并保证结果落在表的 [0,1] 合法范围。"""
    if k == 1.0:
        return list(values)
    out = list(values)
    for p in range(POINTS):
        ib = p
        ig = POINTS + p
        ir = 2 * POINTS + p
        b, g, r = values[ib], values[ig], values[ir]
        gray = 0.299 * r + 0.587 * g + 0.114 * b
        if not math.isfinite(gray):
            gray = 0.0
        out[ib] = scale_channel(b, gray, k)
        out[ig] = scale_channel(g, gray, k)
        out[ir] = scale_channel(r, gray, k)
    return out


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    src, dst = sys.argv[1], sys.argv[2]
    strength = float(sys.argv[3]) if len(sys.argv) > 3 else 1.6
    os.makedirs(dst, exist_ok=True)
    # (sat, con) 的 3×3 网格，按库存顺序：sat 变化最慢、con 最快（SC0..2 = sat-100）
    for i in range(9):
        sat = -100 if i < 3 else (0 if i < 6 else 100)
        k = 1.0 if sat == 0 else (1.0 / strength if sat < 0 else strength)
        path = os.path.join(src, 'SC32Lut%d' % i)
        values = read_table(path)
        out = boost(values, k, sat)
        if any(not math.isfinite(v) or v < 0.0 or v > 1.0 for v in out):
            raise SystemExit('SC%d: out of range after boost' % i)
        target = os.path.join(dst, 'SC32Lut%d' % i)
        write_table(target, out)
        print('SC%d sat=%+4d k=%.3f -> %s' % (i, sat, k, target))
    return 0


if __name__ == '__main__':
    sys.exit(main())
