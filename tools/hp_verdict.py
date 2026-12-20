#!/usr/bin/env python3
"""哈苏超清 50MP 真假判定：一条命令给出 fType + 边缘能量保留率 + 黑片/死白检查。

判定规则（docs/hasselblad-50mp-task.md §1.1，第 216 轮实测）：
  fType 60 / bkMode 35 / algo 不含 45  -> 真 remosaic（HQRAW/QBC 计划）
  fType 63 / bkMode 28 / algo 含 45    -> 12.5MP 分箱 + aps_algo_upscale（假 50MP）
  边缘往返保留率（6144→3072→6144）：真 12.6% / 19.4%，假 63.2% / 67.6%
  **只看尺寸不算数**：两条路都会写 6144×8192。

用法：
  python3 tools/hp_verdict.py a1.jpg b1.jpg
  python3 tools/hp_verdict.py --dir artifacts/25mp-decision/tmp
  python3 tools/hp_verdict.py --dir /tmp/shots --pull     # 先 adb pull 相册里最新的 N 张

退出码：0 = 全部有结论；1 = 有文件读不出来。
"""
import argparse
import glob
import json
import os
import device_client
import sys

import numpy as np
from PIL import Image

MAKERNOTE = 37500
# 与 native 侧一致的 marker 含义，打印用
TRUTH = {
    ("60", "35"): "真 remosaic（HQRAW/QBC）",
    ("63", "28"): "假（分箱 + aps_algo_upscale）",
    ("77", "28"): "25MP 放大图",
}


def exif_fields(path):
    """焦距 / 等效焦距 / 数码变焦（任务书里用来区分 21mm、2.7×、2×、6×）。"""
    ex = Image.open(path).getexif()
    sub = ex.get_ifd(0x8769) if hasattr(ex, "get_ifd") else {}
    out = {}
    for tag, name in ((0x920A, "focal"), (0xA405, "focal35"), (0xA404, "dz")):
        value = ex.get(tag)
        if value is None:
            value = sub.get(tag)
        if value is not None:
            out[name] = value
    return out


def maker(path):
    im = Image.open(path)
    exif = im._getexif() or {}
    raw = exif.get(MAKERNOTE, b"")
    text = raw.decode("utf-8", "replace").lstrip("ASCII").lstrip("\x00")
    try:
        data = json.loads(text[text.find("{"):])
    except Exception:  # noqa: BLE001 - MakerNote 是相机写的，容错优先
        return {}, im.size
    return data, im.size


def lap_var(a):
    a = a.astype(np.float64)
    lap = -4 * a[1:-1, 1:-1] + a[:-2, 1:-1] + a[2:, 1:-1] + a[1:-1, :-2] + a[1:-1, 2:]
    return float(lap.var())


def edge_retention(path, target_w):
    im = Image.open(path).convert("L")
    w, h = im.size
    a = np.asarray(im, dtype=np.float32)
    full = lap_var(a)
    small = im.resize((target_w, int(round(h * target_w / w))), Image.BOX)
    back = small.resize((w, h), Image.LANCZOS)
    after = lap_var(np.asarray(back, dtype=np.float32))
    return full, after, (after / full if full else float("nan"))


def _num(value):
    if value is None:
        return "?"
    if isinstance(value, (int, float)):
        return ("%.2f" % value).rstrip("0").rstrip(".")
    return str(value)


def photo_mean(path):
    im = Image.open(path).convert("L")
    im.thumbnail((1024, 1024), Image.BOX)
    a = np.asarray(im, dtype=np.float32)
    return float(a.mean()), float(a.max())


def verdict(f_type, bk_mode, mean, retention, algo):
    if mean < 1.0:
        return "全黑（mean %.2f）——立即停手，见任务书 §5" % mean
    if mean > 250:
        return "整片死白（mean %.2f）——立即停手" % mean
    label = TRUTH.get((f_type, bk_mode))
    if f_type == "60":
        extra = "" if retention is None else "，往返保留 %.1f%%（真图应 <25%%）" % (retention * 100)
        if retention is not None and retention > 0.45:
            return "fType 60 但往返保留偏高（%.1f%%）——先查是否真的 remosaic" % (retention * 100)
        return "真 50MP" + extra
    if f_type == "63":
        return (label or "fType 63") + ("" if retention is None else "，往返保留 %.1f%%" % (retention * 100))
    return label or ("fType %s / bkMode %s" % (f_type, bk_mode))


def pull_latest(n, out_dir):
    text = device_client.adb("shell", "ls", "-t", "/sdcard/DCIM/Camera")
    names = [name for name in text.split() if name.lower().endswith((".jpg", ".jpeg"))][:n]
    os.makedirs(out_dir, exist_ok=True)
    pulled = []
    for name in names:
        local = os.path.join(out_dir, name)
        device_client.adb("pull", "/sdcard/DCIM/Camera/" + name, local, check=True)
        if os.path.exists(local):
            pulled.append(local)
    return pulled


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("files", nargs="*")
    ap.add_argument("--dir", help="扫这个目录下的 jpg/png")
    ap.add_argument("--pull", action="store_true", help="先从手机相册拉最新的图")
    ap.add_argument("--pull-count", type=int, default=4)
    ap.add_argument("--pull-dir", default="/tmp/hp_shots")
    args = ap.parse_args()

    files = list(args.files)
    if args.dir:
        files += sorted(glob.glob(os.path.join(args.dir, "*.jpg")))
        files += sorted(glob.glob(os.path.join(args.dir, "*.png")))
    if args.pull:
        files += pull_latest(args.pull_count, args.pull_dir)
    if not files:
        ap.error("没有输入文件")

    problems = 0
    print("%-34s %-11s %5s %4s %6s %5s %6s %7s %8s  %s" %
          ("file", "size", "fType", "bk", "ISO", "mm", "eqmm", "DZ", "mean", "判定"))
    for path in files:
        try:
            data, size = maker(path)
            mean, peak = photo_mean(path)
        except Exception as exc:  # noqa: BLE001
            print("%-34s 读不出来：%s" % (os.path.basename(path)[:34], exc))
            problems += 1
            continue
        # POP (retroCamera) MakerNote uses the short keys fT / bM / iO / cA.
        f_type = str(data.get("fType", data.get("fT", "?")))
        bk_mode = str(data.get("bkMode", data.get("bM", "?")))
        iso = str(data.get("iso", data.get("iO", "?")))
        exif = exif_fields(path)
        dz = exif.get("dz", "?")
        dz = ("%.4f" % dz).rstrip("0").rstrip(".") if isinstance(dz, float) else str(dz)
        algo = data.get("algo")
        if algo is None:
            chain = data.get("cA")
            algo = ",".join(chain) if isinstance(chain, list) else (chain or "")
        algo = str(algo)
        retention = None
        if size[0] == 6144 and size[1] == 8192:
            try:
                _, _, retention = edge_retention(path, 3072)
            except Exception:  # noqa: BLE001
                retention = None
        print("%-34s %-11s %5s %4s %6s %5s %6s %7s %8.1f  %s" %
              (os.path.basename(path)[:34], "%dx%d" % size, f_type, bk_mode, iso,
               _num(exif.get("focal")), _num(exif.get("focal35")), dz, mean,
               verdict(f_type, bk_mode, mean, retention, algo)))
        if retention is not None:
            print("%36s algo=%s  往返保留=%.1f%%  peak=%.0f" % ("", algo, retention * 100, peak))
        else:
            print("%36s algo=%s  peak=%.0f" % ("", algo, peak))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
