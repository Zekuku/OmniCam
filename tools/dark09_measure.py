#!/usr/bin/env python3
"""0.9x 暗片度量：一条命令给出每张 HEIC 的尺寸 / EXIF / 平均亮度 / MakerNote 关键字段。

为什么：HEIC 没有 Exif MakerNote 标签，必须直接搜字节 "fType"。
亮度用解码后的灰度均值（与第 263/265 轮口径一致）。

用法：
  python3 tools/dark09_measure.py --dir /tmp/shots
  python3 tools/dark09_measure.py a.heic b.heic
"""
import argparse
import glob
import json
import os
import sys

import numpy as np
import pillow_heif
from PIL import Image

pillow_heif.register_heif_opener()

EXIF_TAGS = {
    0x829A: "expTime",
    0x829D: "fnumber",
    0x8827: "iso",
    0x920A: "focal",
    0xA405: "focal35",
    0xA404: "dz",
    0xA402: "exposureProgram",
    0x9204: "ev",
}
WANT_MN = ("fType", "bkMode", "hdrStat", "lightUp", "cvtm", "hdrFusion",
           "iso", "algo", "nightMode", "aisState", "filter", "asdOut", "clsOut")


def exif_of(im):
    ex = im.getexif()
    out = {}
    for tag, name in EXIF_TAGS.items():
        v = ex.get(tag)
        if v is None:
            try:
                v = ex.get_ifd(0x8769).get(tag)
            except Exception:
                v = None
        if v is not None:
            try:
                out[name] = float(v)
            except Exception:
                out[name] = v
    return out


def makernote(path):
    data = open(path, "rb").read()
    i = data.find(b'"fType"')
    if i < 0:
        return None
    start = data.rfind(b"{", max(0, i - 2000), i)
    end = data.find(b"}", i)
    if start < 0 or end < 0:
        return None
    try:
        return json.loads(data[start:end + 1].decode("utf-8", "replace"))
    except Exception:
        return None


def luma(path):
    im = Image.open(path).convert("L")
    a = np.asarray(im, dtype=np.float32)
    return float(a.mean()), float(np.percentile(a, 50))


def one(path):
    im = Image.open(path)
    mn = makernote(path) or {}
    mean, p50 = luma(path)
    return {
        "file": os.path.basename(path),
        "size": "%dx%d" % im.size,
        "mean": round(mean, 1),
        "p50": p50,
        "exif": exif_of(im),
        "mn": {k: mn.get(k) for k in WANT_MN if k in mn},
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("files", nargs="*")
    ap.add_argument("--dir")
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args()
    files = list(a.files)
    if a.dir:
        files += sorted(glob.glob(os.path.join(a.dir, "*.heic")) +
                        glob.glob(os.path.join(a.dir, "*.HEIC")) +
                        glob.glob(os.path.join(a.dir, "*.jpg")))
    if not files:
        sys.exit("no files")
    recs = [one(f) for f in files]
    if a.json:
        print(json.dumps(recs, ensure_ascii=False, indent=1))
        return
    print("%-30s %-11s %7s %5s %-6s %-5s %-7s %-7s %-4s %-8s" % (
        "file", "size", "mean", "p50", "fType", "bk", "hdrStat", "lightUp",
        "cvtm", "hdrFusion"))
    for r in recs:
        mn = r["mn"]
        print("%-30s %-11s %7.1f %5d %-6s %-5s %-7s %-7s %-4s %-8s" % (
            r["file"], r["size"], r["mean"], r["p50"], mn.get("fType"),
            mn.get("bkMode"), mn.get("hdrStat"), mn.get("lightUp"),
            mn.get("cvtm"), mn.get("hdrFusion")))
    print()
    for r in recs:
        e = r["exif"]
        print("%-30s iso=%-7s t=%-10s f=%-5s focal=%-5s focal35=%-6s dz=%-7s" % (
            r["file"], e.get("iso"), e.get("expTime"), e.get("fnumber"),
            e.get("focal"), e.get("focal35"), e.get("dz")))


if __name__ == "__main__":
    main()
