
#!/usr/bin/env python3
"""相机模式 ID 表单源（2026-11-28 GT8 Pro / lafa 逐个上机核对 preview_talkback）。

只做查表，不启动相机：启动要走 tools/phone.sh（需要相机租约）。
用法：
  python3 tools/modes.py --list
  python3 tools/modes.py 照片
  python3 tools/modes.py --json
"""
from __future__ import annotations

import argparse
import json
import sys

MODES = {
    "照片": 0, "夜景": 1, "人像": 2, "全景": 3, "大师": 4,
    "视频": 6, "延时摄影": 7, "慢动作": 8, "超级文本": 11, "证件照": 14,
    "多景录像": 15, "星空": 18, "XPAN": 21, "哈苏超清": 24, "长曝光": 27,
    "移轴": 28, "风光": 30, "美食": 31, "理光GR": 32, "POP": 34,
    "专业视频": 36,
}


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="相机模式 ID 查表")
    ap.add_argument("name", nargs="?", help="模式名")
    ap.add_argument("--list", action="store_true")
    ap.add_argument("--json", action="store_true")
    args = ap.parse_args(argv)
    if args.json:
        print(json.dumps(MODES, ensure_ascii=False, indent=2, sort_keys=True))
        return 0
    if args.list or not args.name:
        for name, mode in sorted(MODES.items(), key=lambda kv: kv[1]):
            print("%-6s %2d" % (name, mode))
        return 0
    if args.name not in MODES:
        print("未知模式：%s（用 --list 查）" % args.name, file=sys.stderr)
        return 2
    print(MODES[args.name])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
