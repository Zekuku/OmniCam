#!/usr/bin/env python3
"""逐格比对「取景器」与「成片」在同一张色卡上的颜色（特征点 + 透视变换定位）。

参考图：/mnt/c/Users/Zeku/Desktop/pop_color_chart.png
    4 列 x 4 行纯色块，块间有深色间隙；下面一条 30 级灰阶。
    白  黑  中灰 红
    绿  蓝  黄   青
    品红 橙 紫   深蓝
    （第 4 行 黄绿/青绿/棕/钢蓝 + 灰阶条只用来自检，不参与打分）

做法：ORB/SIFT 找特征点 -> 单应矩阵 -> 把参考图里每格中心的坐标
     映射到手机画面上 -> 取小方块平均色。透视、距离、角度都不影响。

用法：
  python3 tools/chart_compare.py --preview pv.png --still IMG.jpg
  python3 tools/chart_compare.py --preview pv.png --still IMG.jpg --debug out.png
"""
import argparse, io, json, struct
import numpy as np
import cv2
from PIL import Image, ImageCms

REF = '/mnt/c/Users/Zeku/Desktop/pop_color_chart.png'
NAMES = [['白', '黑', '中灰', '红'],
         ['绿', '蓝', '黄', '青'],
         ['品红', '橙', '紫', '深蓝']]
# 参考图里每格的像素区间（实测：行 7/262/277/532/547/802/817/919，列 7/472/487/952/967/1432/1447/1912）
ROW_BOX = [(7, 262), (277, 532), (547, 802)]
COL_BOX = [(7, 472), (487, 952), (967, 1432), (1447, 1912)]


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
        i += 2 + struct.unpack('>H', d[i + 2:i + 4])[0]
    return d


def to_srgb(im):
    icc = im.info.get('icc_profile')
    if not icc:
        return im.convert('RGB')
    return ImageCms.profileToProfile(im.convert('RGB'),
                                     ImageCms.ImageCmsProfile(io.BytesIO(icc)),
                                     ImageCms.createProfile('sRGB'), outputMode='RGB')


def load(path, still=False):
    if still:
        im = to_srgb(Image.open(io.BytesIO(jpeg_main(path))))
    else:
        im = to_srgb(Image.open(path))
    return cv2.cvtColor(np.asarray(im), cv2.COLOR_RGB2BGR).astype(np.uint8)


def sample(H, img, pt):
    x, y = pt
    r = 14
    x0, x1 = int(max(0, x - r)), int(min(img.shape[1], x + r))
    y0, y1 = int(max(0, y - r)), int(min(img.shape[0], y + r))
    if x1 - x0 < 3 or y1 - y0 < 3:
        return None
    blk = img[y0:y1, x0:x1].reshape(-1, 3).astype(np.float32)
    return blk.mean(axis=0)[::-1]          # BGR -> RGB


def read_chart(H, img, nrow=3):
    out = np.zeros((nrow, 4, 3), np.float32)
    for r in range(nrow):
        y0, y1 = ROW_BOX[r]
        for c in range(4):
            x0, x1 = COL_BOX[c]
            cx, cy = (x0 + x1) / 2.0, (y0 + y1) / 2.0
            pts = np.float32([[[cx, cy]]])
            m = cv2.perspectiveTransform(pts, H)[0][0]
            v = sample(H, img, (float(m[0]), float(m[1])))
            if v is None:
                return None
            out[r, c] = v
    return out


def _match(ref_gray, img, scale, ratio):
    im = cv2.resize(img, None, fx=scale, fy=scale) if scale != 1.0 else img
    gi = cv2.cvtColor(im, cv2.COLOR_BGR2GRAY)
    sift = cv2.SIFT_create(nfeatures=8000, contrastThreshold=0.008, edgeThreshold=12)
    k1, d1 = sift.detectAndCompute(ref_gray, None)
    k2, d2 = sift.detectAndCompute(gi, None)
    if d1 is None or d2 is None:
        return None, 0
    knn = cv2.BFMatcher(cv2.NORM_L2).knnMatch(d1, d2, k=2)
    good = [m for m, n in knn if m.distance < ratio * n.distance]
    if len(good) < 8:
        return None, 0
    src = np.float32([k1[m.queryIdx].pt for m in good]).reshape(-1, 1, 2)
    dst = np.float32([k2[m.trainIdx].pt for m in good]).reshape(-1, 1, 2)
    H, mask = cv2.findHomography(src, dst, cv2.RANSAC, 5.0)
    if H is None:
        return None, 0
    s = float(scale)
    H[0] /= s; H[1] /= s
    return H, int(mask.sum())


def _sane(A):
    """采样结果像不像一张色卡：白块亮、黑块暗、灰块居中，且彩色块之间差别明显。"""
    if A is None:
        return False
    Y = A @ np.array([.2126, .7152, .0722])
    white, black, grey = Y[0][0], Y[0][1], Y[0][2]
    if not (white > 90 and black < 70 and white - black > 40):
        return False
    if not (black - 6 < grey < white + 6):
        return False
    colors = A[1:3].reshape(-1, 3)
    if float(np.std(colors, axis=0).mean()) < 25:   # 彩色块之间要有足够差异
        return False
    return True


def find_homography(ref, img):
    ref_gray = cv2.cvtColor(ref, cv2.COLOR_BGR2GRAY)
    best = None
    for scale in (1.0, 0.7, 0.6, 0.5, 0.4, 0.3, 0.2, 0.15):
        for ratio in (0.75, 0.85):
            H, inl = _match(ref_gray, img, scale, ratio)
            if H is None or inl < 10:
                continue
            if not _sane(read_chart(H, img)):
                continue
            if best is None or inl > best[1]:
                best = (H, inl, f'{scale}/{ratio}')
    return best if best else (None, 0, None)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--preview', required=True)
    ap.add_argument('--still', required=True)
    ap.add_argument('--debug')
    ap.add_argument('--dump-json')
    args = ap.parse_args()

    ref = load(REF)
    pv = load(args.preview)
    st = load(args.still, still=True)

    Hp, ip, mp = find_homography(ref, pv)
    Hs, is_, ms = find_homography(ref, st)
    if Hp is None:
        print('取景器里没找到色卡（特征点不足）——请让色卡占画面更大一些'); return
    if Hs is None:
        print('成片里没找到色卡'); return
    print(f'定位成功：取景器内点 {ip}（{mp}），成片内点 {is_}（{ms}）')

    A = read_chart(Hp, pv)
    B = read_chart(Hs, st)
    if A is None or B is None:
        print('采样失败'); return

    print()
    print('格位    取景器            成片              Δ亮度%   ΔE')
    des, rels = [], []
    for r in range(3):
        for c in range(4):
            a, b = A[r][c], B[r][c]
            Ya = a @ np.array([.2126, .7152, .0722]); Yb = b @ np.array([.2126, .7152, .0722])
            dY = (Ya - Yb) / max(Yb, 1.0) * 100
            de = float(np.sqrt(((a - b) ** 2).sum()))
            des.append(de); rels.append(abs(dY))
            print(f'{NAMES[r][c]:4s}  ({a[0]:3.0f},{a[1]:3.0f},{a[2]:3.0f})    '
                  f'({b[0]:3.0f},{b[1]:3.0f},{b[2]:3.0f})    {dY:+6.1f}  {de:5.1f}')
    des = np.array(des)
    print()
    print(f'平均 |Δ亮度| {np.mean(rels):.1f}%    ΔE 均值 {des.mean():.1f}  最大 {des.max():.1f}')
    w_a, w_b = A[0][0], B[0][0]
    print(f'白块 G/R 取景器 {w_a[1]/max(w_a[0],1):.3f} 成片 {w_b[1]/max(w_b[0],1):.3f} | '
          f'B/R 取景器 {w_a[2]/max(w_a[0],1):.3f} 成片 {w_b[2]/max(w_b[0],1):.3f}')
    # 饱和度对比（用 9 个彩色格）
    def sats(M):
        px = M[1:3].reshape(-1, 3)
        return float(np.mean((px.max(axis=1) - px.min(axis=1)) / np.maximum(px.max(axis=1), 1)))
    print(f'彩色块平均饱和度：取景器 {sats(A):.3f}  成片 {sats(B):.3f}')

    if args.dump_json:
        json.dump({'preview': A.tolist(), 'still': B.tolist()}, open(args.dump_json, 'w'), indent=1)
    if args.debug:
        vis = pv.copy()
        for r in range(3):
            for c in range(4):
                y0, y1 = ROW_BOX[r]; x0, x1 = COL_BOX[c]
                pts = np.float32([[[(x0+x1)/2, (y0+y1)/2]]])
                m = cv2.perspectiveTransform(pts, Hp)[0][0]
                cv2.circle(vis, (int(m[0]), int(m[1])), 16, (0, 0, 255), 2)
        cv2.imwrite(args.debug, vis)
        print('debug ->', args.debug)


if __name__ == '__main__':
    main()
