"""Apply a 32^3 LMT (BasicTone layout) to an image, for offline preview."""
import sys
from PIL import Image
sys.path.insert(0, __file__.rsplit('/',1)[0])
import lmt32

def apply(img, planes):
    img = img.convert('RGB'); px = img.load(); w, h = img.size
    P = 32
    def at(r, g, b, c):
        return planes[c][(b * P + g) * P + r]
    for y in range(h):
        for x in range(w):
            R, G, B = px[x, y]
            fr = R / 255 * (P - 1); fg = G / 255 * (P - 1); fb = B / 255 * (P - 1)
            r0 = min(int(fr), P - 2); g0 = min(int(fg), P - 2); b0 = min(int(fb), P - 2)
            tr = fr - r0; tg = fg - g0; tb = fb - b0
            out = []
            for c in range(3):
                def mix(a, b, t): return a + (b - a) * t
                c00 = mix(at(r0, g0, b0, c), at(r0 + 1, g0, b0, c), tr)
                c10 = mix(at(r0, g0 + 1, b0, c), at(r0 + 1, g0 + 1, b0, c), tr)
                c01 = mix(at(r0, g0, b0 + 1, c), at(r0 + 1, g0, b0 + 1, c), tr)
                c11 = mix(at(r0, g0 + 1, b0 + 1, c), at(r0 + 1, g0 + 1, b0 + 1, c), tr)
                v = mix(mix(c00, c10, tg), mix(c01, c11, tg), tb)
                out.append(max(0, min(255, int(v * 255 + 0.5))))
            px[x, y] = tuple(out)
    return img

if __name__ == '__main__':
    src, lmt, dst = sys.argv[1], sys.argv[2], sys.argv[3]
    im = Image.open(src); im.thumbnail((900, 900))
    apply(im, lmt32.load_planes(lmt)).save(dst)
    print('wrote', dst)
