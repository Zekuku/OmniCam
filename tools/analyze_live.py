#!/usr/bin/env python3
"""Measure a live photo: MotionPhoto track, cover watermark band, and clip FOV vs cover.

Usage: python3 tools/analyze_live.py IMG.jpg [--outdir DIR] [--json]
Outputs JSON with cover size, band, video size/rotation, and the affine (scale+shift)
that maps the cover scene onto the first video frame.
"""
import argparse, json, os, struct, subprocess, sys, tempfile
import numpy as np

def find_mp4(b):
    i = b.rfind(b"ftyp")
    if i < 4:
        return None
    start = i - 4
    # top-level box size must match the bytes left
    size = struct.unpack(">I", b[start:start+4])[0]
    if size <= 8 or start + size > len(b) + 1:
        # some muxers pad; still return from start
        pass
    return start, b[start:]

def boxes(d, off, end):
    out = []
    while off + 8 <= end:
        sz, typ = struct.unpack(">I4s", d[off:off+8])
        typ = typ.decode("latin1")
        if sz == 0:
            sz = end - off
        if sz < 8 or off + sz > end:
            break
        out.append((typ, off, sz))
        off += sz
    return out

def children(d, off, sz):
    return boxes(d, off + 8, off + sz)

CONTAINERS = {"moov", "trak", "mdia", "minf", "stbl", "edts", "dinf"}

def walk(d, off, end, path=""):
    res = []
    for typ, o, s in boxes(d, off, end):
        res.append((path + "/" + typ, o, s))
        if typ in CONTAINERS:
            res += walk(d, o + 8, o + s, path + "/" + typ)
    return res

def parse_tkhd(d, o, s):
    body = d[o+8:o+s]
    ver = body[0]
    if ver == 0:
        pos = 4 + 4 + 4 + 4 + 4 + 4  # verflags,creation,mod,track,reserved,duration
    else:
        pos = 4 + 8 + 8 + 4 + 4 + 8
    # reserved 8, layer 2, alt 2, volume 2, reserved 2
    pos += 8 + 2 + 2 + 2 + 2
    matrix = struct.unpack(">9i", body[pos:pos+36])
    w, h = struct.unpack(">II", body[pos+36:pos+44])
    return {"version": ver, "matrix": [m / 65536.0 for m in matrix],
            "width": round(w / 65536.0, 1), "height": round(h / 65536.0, 1)}

def rotation_degrees(matrix):
    # 2x2 part at indices 0,1,3,4
    a, b, c, d = matrix[0], matrix[1], matrix[3], matrix[4]
    import math
    ang = math.degrees(math.atan2(b, a))
    return round(ang, 2)

def first_frame(mp4_path, out_png):
    import imageio_ffmpeg
    ff = imageio_ffmpeg.get_ffmpeg_exe()
    subprocess.run([ff, "-y", "-loglevel", "error", "-i", mp4_path, "-frames:v", "1",
                    "-ss", "0.2", out_png], check=False)
    if not os.path.exists(out_png):
        subprocess.run([ff, "-y", "-loglevel", "error", "-i", mp4_path, "-frames:v", "1",
                        out_png], check=False)

def band_of(cover):
    import cv2
    g = cv2.cvtColor(cover, cv2.COLOR_BGR2GRAY)
    h, w = g.shape
    rows = (g > 235).mean(axis=1)
    # scan from bottom for contiguous near-white rows that span most of the width
    y = h - 1
    while y >= 0 and rows[y] > 0.55:
        y -= 1
    band = h - 1 - y
    if band < 4:
        return {"height_px": 0, "fraction": 0.0, "full_width": False}
    band_px = g[y+1:h]
    white_cols = (band_px > 235).mean(axis=0)
    return {"height_px": int(band), "fraction": round(band / h, 4),
            "top_y": int(y+1), "white_row_mean": round(float(rows[y+1:h].mean()), 3),
            "full_width": bool(white_cols.mean() > 0.97),
            "col_white_frac": round(float(white_cols.mean()), 4)}

def align(cover_scene, frame):
    import cv2
    # cover_scene and frame are BGR; align scene (template source) to frame
    ch, cw = cover_scene.shape[:2]
    fh, fw = frame.shape[:2]
    # work at fixed height 720 for speed
    scale = 720.0 / ch
    a = cv2.resize(cover_scene, (int(cw * scale), 720), interpolation=cv2.INTER_AREA)
    b = cv2.resize(frame, (int(fw * 720.0 / fh), 720), interpolation=cv2.INTER_AREA)
    ga = cv2.cvtColor(a, cv2.COLOR_BGR2GRAY).astype(np.float32) / 255.0
    gb = cv2.cvtColor(b, cv2.COLOR_BGR2GRAY).astype(np.float32) / 255.0
    warp = np.eye(2, 3, dtype=np.float32)
    try:
        criteria = (cv2.TERM_CRITERIA_EPS | cv2.TERM_CRITERIA_COUNT, 200, 1e-6)
        cc, warp = cv2.findTransformECC(gb, ga, warp, cv2.MOTION_AFFINE, criteria, None, 5)
    except cv2.error as e:
        return {"error": str(e)}
    sx, sy = float(warp[0, 0]), float(warp[1, 1])
    tx, ty = float(warp[0, 2]), float(warp[1, 2])
    # warp maps frame coords -> cover coords (at 720-high scale of each)
    return {"ecc": round(float(cc), 4), "scale_x": round(sx, 4), "scale_y": round(sy, 4),
            "shear": [round(float(warp[0, 1]), 5), round(float(warp[1, 0]), 5)],
            "shift": [round(tx, 2), round(ty, 2)],
            "cover_work": [int(cw * scale), 720], "frame_work": [int(fw * 720.0 / fh), 720]}

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("jpeg")
    ap.add_argument("--outdir", default=None)
    args = ap.parse_args()
    import cv2
    outdir = args.outdir or os.path.dirname(os.path.abspath(args.jpeg))
    os.makedirs(outdir, exist_ok=True)
    base = os.path.splitext(os.path.basename(args.jpeg))[0]
    b = open(args.jpeg, "rb").read()
    res = {"jpeg": args.jpeg, "bytes": len(b), "motionphoto": b.count(b"MotionPhoto")}
    cover = cv2.imread(args.jpeg)
    if cover is None:
        print(json.dumps({"error": "cannot read jpeg"})); return 1
    res["cover"] = {"w": int(cover.shape[1]), "h": int(cover.shape[0])}
    res["band"] = band_of(cover)
    mp4 = find_mp4(b)
    if not mp4:
        res["video"] = None
        print(json.dumps(res, indent=1)); return 0
    start, data = mp4
    mp4p = os.path.join(outdir, base + ".mp4")
    open(mp4p, "wb").write(data)
    res["mp4"] = {"offset": start, "bytes": len(data)}
    tks = []
    for path, o, s in walk(data, 0, len(data)):
        if path.endswith("/tkhd"):
            tks.append(parse_tkhd(data, o, s))
    res["tracks"] = tks
    if tks:
        res["track"] = tks[0]
        res["rotation_deg"] = rotation_degrees(tks[0]["matrix"])
    png = os.path.join(outdir, base + "-frame.png")
    first_frame(mp4p, png)
    if os.path.exists(png):
        fr = cv2.imread(png)
        res["frame"] = {"w": int(fr.shape[1]), "h": int(fr.shape[0]), "png": png}
        # build cover scene: strip band, rotate so its long edge is horizontal
        bandh = res["band"]["height_px"]
        scene = cover[:cover.shape[0] - bandh, :] if bandh else cover
        cv2.imwrite(os.path.join(outdir, base + "-scene.png"), scene)
        res["scene"] = {"w": int(scene.shape[1]), "h": int(scene.shape[0])}
        # only compare when aspects are close
        if abs(scene.shape[1] / scene.shape[0] - fr.shape[1] / fr.shape[0]) < 0.06:
            res["align"] = align(scene, fr)
        else:
            res["align"] = {"skipped": "aspect mismatch",
                            "scene_ar": round(scene.shape[1] / scene.shape[0], 4),
                            "frame_ar": round(fr.shape[1] / fr.shape[0], 4)}
    print(json.dumps(res, indent=1))
    return 0

if __name__ == "__main__":
    sys.exit(main())
