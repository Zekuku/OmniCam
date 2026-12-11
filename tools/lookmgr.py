#!/usr/bin/env python3
"""Look manager：保留电脑端 bake/list；旧 root 写设备流程已停用。"""
import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
import lmt32


def bake(cube, name):
    out = ROOT / "looks" / (name + ".lmt")
    lmt32.cube_to_lmt(str(cube), str(out))
    print("baked", out)


def device_disabled():
    sys.exit("DEVICE_GUARD_DISABLED_LEGACY: 旧版会生成临时 root 脚本并批量 bind/chcon，"
             "已永久停用。请使用经审查的模块脚本和 tools/phone.sh，不恢复这个旁路。")


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    sub = ap.add_subparsers(dest="cmd", required=True)
    b = sub.add_parser("bake")
    b.add_argument("cube")
    b.add_argument("name")
    for name in ("push", "stock", "start", "stop", "shot"):
        p = sub.add_parser(name)
        if name == "push":
            p.add_argument("name")
    sub.add_parser("list")
    args = ap.parse_args()
    if args.cmd == "bake":
        bake(args.cube, args.name)
    elif args.cmd == "list":
        for path in sorted((ROOT / "looks").glob("*.lmt")):
            print(path.stem)
    else:
        device_disabled()


if __name__ == "__main__":
    main()
