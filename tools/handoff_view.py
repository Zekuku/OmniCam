
#!/usr/bin/env python3
"""HANDOFF 精简视图：只输出开工需要的 [文件头 + §0 最新 N 条 + 末尾 M 轮]。

背景：docs/HANDOFF.md 的 §0 已经膨胀成按轮次倒序的现状流水账（>100 KB）。
直接读 §0 等于把整本变更日志灌进上下文。本工具把它压成一份可执行的视图，
全量历史仍在文件里，用 --all 或 grep 取。

用法：
  python3 tools/handoff_view.py                 # 头部 + 最新 3 条现状 + 末 2 轮
  python3 tools/handoff_view.py --status 5 --rounds 2
  python3 tools/handoff_view.py --all           # 原样输出全文（慎用）
  python3 tools/handoff_view.py --check         # 体检：视图 <= 24 KB 且含 2 轮
  python3 tools/handoff_view.py --json          # 机器可读尺寸/计数
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
HANDOFF = ROOT / "docs" / "HANDOFF.md"
ROUND_RE = re.compile(r"^## 第 (\d+) 轮", re.M)
VIEW_LIMIT = 24 * 1024


def load() -> str:
    if not HANDOFF.exists():
        raise SystemExit("找不到 docs/HANDOFF.md")
    return HANDOFF.read_text(encoding="utf-8")


def split(text: str) -> tuple[str, str, list[tuple[int, int, str]]]:
    """返回 (preamble, status_section, [(start, end, heading)])。"""
    m = re.search(r"^## 0\. ", text, re.M)
    if not m:
        return "", text, []
    preamble = text[: m.start()]
    first_round = ROUND_RE.search(text, m.end())
    status_end = first_round.start() if first_round else len(text)
    status = text[m.start():status_end]
    rounds = []
    matches = list(ROUND_RE.finditer(text))
    for i, rm in enumerate(matches):
        end = matches[i + 1].start() if i + 1 < len(matches) else len(text)
        rounds.append((rm.start(), end, text[rm.start():end].strip()))
    return preamble, status, rounds


def status_bullets(status: str) -> list[str]:
    lines = status.splitlines()
    heads = [i for i, ln in enumerate(lines) if ln.startswith("- **")]
    if not heads:
        return [status.strip()] if status.strip() else []
    bullets = []
    for i, start in enumerate(heads):
        end = heads[i + 1] if i + 1 < len(heads) else len(lines)
        block = "\n".join(lines[start:end]).strip()
        if block:
            bullets.append(block)
    return bullets


def render(status_n: int, rounds_n: int, everything: bool) -> str:
    text = load()
    if everything:
        return text
    preamble, status, rounds = split(text)
    bullets = status_bullets(status)
    selected = bullets[:status_n]
    tail = [r[2] for r in rounds[-rounds_n:]] if rounds_n > 0 else []
    omitted_status = max(0, len(bullets) - len(selected))
    omitted_rounds = max(0, len(rounds) - len(tail))
    parts = [preamble.rstrip(), "", "## 0. 一句话现状（摘录）", ""]
    parts.extend(selected)
    if omitted_status:
        parts.append("")
        parts.append(
            "> 省略 %d 条更早的 §0 现状条目（全量：python3 tools/handoff_view.py --all，"
            "或 grep docs/HANDOFF.md）。" % omitted_status
        )
    if tail:
        parts.extend(["", "---", ""])
        parts.append("## 最近 %d 轮" % len(tail))
        parts.append("")
        for block in tail:
            parts.append(block)
            parts.append("")
    if omitted_rounds:
        parts.append("> 另有 %d 轮更早记录在 docs/HANDOFF.md；轮次索引见 docs/HANDOFF-index.md。" % omitted_rounds)
    return "\n".join(parts).rstrip() + "\n"


def stats(text: str, view: str) -> dict:
    preamble, status, rounds = split(text)
    return {
        "handoff_bytes": len(text.encode("utf-8")),
        "view_bytes": len(view.encode("utf-8")),
        "status_bytes": len(status.encode("utf-8")),
        "rounds_total": len(rounds),
        "rounds_in_view": len(re.findall(r"^## 第 \d+ 轮", view, re.M)),
        "bullets_total": len(status_bullets(status)),
        "saved_ratio": round(1 - len(view.encode("utf-8")) / max(1, len(text.encode("utf-8"))), 3),
    }


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="HANDOFF 精简视图")
    ap.add_argument("--status", type=int, default=3, help="§0 保留最新几条（默认 3）")
    ap.add_argument("--rounds", type=int, default=2, help="末尾保留几轮（默认 2）")
    ap.add_argument("--all", action="store_true", help="输出全文")
    ap.add_argument("--json", action="store_true", help="只输出尺寸统计")
    ap.add_argument("--check", action="store_true", help="体检模式：超限返回 1")
    args = ap.parse_args(argv)

    text = load()
    view = render(max(0, args.status), max(0, args.rounds), args.all)
    info = stats(text, view)
    if args.json:
        print(json.dumps(info, ensure_ascii=False, indent=2))
        return 0
    if args.check:
        problems = []
        if info["view_bytes"] > VIEW_LIMIT:
            problems.append("视图 %d 字节 > %d" % (info["view_bytes"], VIEW_LIMIT))
        if info["rounds_in_view"] != 2:
            problems.append("视图轮数 %d != 2" % info["rounds_in_view"])
        if problems:
            print("HANDOFF_VIEW_FAILED")
            for p in problems:
                print("  " + p)
            return 1
        print("handoff view: PASS (%d -> %d bytes, %.1f%% saved)"
              % (info["handoff_bytes"], info["view_bytes"], info["saved_ratio"] * 100))
        return 0
    sys.stdout.write(view)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
