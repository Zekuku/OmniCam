"""Bake display-referred (Rec.709) looks from PhotonCamera engine math.

The LMT slot receives an already-rendered sRGB image, so each engine is applied as a
re-render: display-linear -> scene (neutral inverse of the engine's own grey response)
-> engine render -> display-linear -> sRGB code.
"""
import os, sys
from pathlib import Path
import numpy as np

ROOT = Path(__file__).resolve().parents[1]
MUSE = ROOT / 'OmniCam-Muse'
sys.path.insert(0, str(MUSE / 'tools'))
sys.path.insert(0, str(MUSE / 'tools' / 'mastercolor'))
os.environ.setdefault('MUSE_REFS', '/tmp/muse_refs')

N = 32
P3_TO_XYZ = np.array([[0.4865709, 0.2656677, 0.1982173],
                      [0.2289746, 0.6917385, 0.0792869],
                      [0.0000000, 0.0451134, 1.0439444]])
XYZ_TO_P3 = np.linalg.inv(P3_TO_XYZ)
SRGB_TO_XYZ = np.array([[0.4124564, 0.3575761, 0.1804375],
                        [0.2126729, 0.7151522, 0.0721750],
                        [0.0193339, 0.1191920, 0.9503041]])
XYZ_TO_SRGB = np.linalg.inv(SRGB_TO_XYZ)

def srgb_decode(x):
    x = np.clip(x, 0, 1)
    return np.where(x <= 0.04045, x / 12.92, ((x + 0.055) / 1.055) ** 2.4)

def srgb_encode(x):
    x = np.clip(x, 0, 1)
    return np.where(x <= 0.0031308, x * 12.92, 1.055 * x ** (1 / 2.4) - 0.055)

def srgb_to_p3(lin_srgb):
    return lin_srgb @ (XYZ_TO_P3 @ SRGB_TO_XYZ).T

def p3_to_srgb(lin_p3):
    return lin_p3 @ (XYZ_TO_SRGB @ P3_TO_XYZ).T

def neutral_inverse(render_neutral, lo=1e-5, hi=4.0, n=512):
    """display-linear value x -> scene value s with render_neutral(s) == x."""
    s = np.geomspace(lo, hi, n)
    y = np.array([render_neutral(v) for v in s])
    order = np.argsort(y)
    return lambda x: np.interp(x, y[order], s[order])

def grey_gain(render_neutral, target=0.18):
    """Scale factor k with render_neutral(0.18*k) == target (bisection in log space)."""
    lo, hi = 1e-3, 100.0
    for _ in range(60):
        k = (lo * hi) ** 0.5
        lo, hi = (k, hi) if render_neutral(0.18 * k) < target else (lo, k)
    return (lo * hi) ** 0.5

def bake_from_render(render_p3, name):
    """render_p3: display-linear P3 -> display-linear P3. Writes 32^3 LMT planes."""
    axis = np.linspace(0, 1, N)
    b, g, r = np.meshgrid(axis, axis, axis, indexing='ij')
    nodes = np.stack([r, g, b], -1)
    lin_srgb = srgb_decode(nodes)
    p3 = srgb_to_p3(lin_srgb)
    out_p3 = render_p3(p3.reshape(-1, 3)).reshape(N, N, N, 3)
    out = srgb_encode(np.clip(p3_to_srgb(out_p3), 0, 1))
    # planes [c][(b*N+g)*N+r]
    planes = [out[..., c].reshape(-1) for c in range(3)]
    import lmt32
    lmt32.save_planes([p.astype(np.float64).tolist() for p in planes], ROOT / 'looks' / f'{name}.lmt')
    print('baked', name)

def hncs(cct=5550):
    import hncs_engine as H
    eng = H.Engine(cct)
    k = grey_gain(lambda v: float(eng.render(np.array([[v, v, v]]))[0, 1]))
    def render(p3):
        return eng.render(np.clip(p3, 0, None) * k)
    return render

if __name__ == '__main__':
    mode = sys.argv[1]
    if mode == 'hncs':
        bake_from_render(hncs(), sys.argv[2])

def leica_m9(cct=5550):
    import firmware_engines as F, looks as L
    raw = Path('/tmp/PhotonCamera/app/src/main/assets/leica/m9/PROCESS/LUTS.bin').read_bytes()
    assert len(raw) == 427744
    cm = np.stack([np.frombuffer(raw, '<i2', 9, 0xcd0 + s * 20 + 2) / 10000 for s in range(2)]).reshape(2, 3, 3)
    matrices = np.frombuffer(raw, '<i2', 18, 0xb44 + 2 * 36).astype(np.int64).reshape(2, 3, 3)
    curve = np.frombuffer(raw, 'u1', 2048, 0xcf8 + 2 * 2048).astype(float) / 255
    p = dict(cm=cm, matrices=matrices, curve=curve)
    def render_prophoto(pp):
        return F.render(10, p, pp, cct)
    k = grey_gain(lambda v: float(render_prophoto(np.array([[v, v, v]]))[0, 1]))
    def render(p3_display):
        # display-linear P3 -> ProPhoto scene, re-render, back to display-linear P3
        lin_srgb = p3_to_srgb(p3_display)
        pp = lin_srgb @ (np.linalg.inv(L.PROPHOTO_TO_XYZ) @ L.cat(L.D65, L.D50) @ L.SRGB_TO_XYZ).T
        return render_prophoto(np.clip(pp, 0, None) * k)
    return render
