
#!/usr/bin/env python3
"""给两类大文档做机器可查的索引：任务书、常用命令。

背景：docs/ 下 60+ 份任务书共 900+ KB，docs/commands.md 232 KB；
它们不是规则，整读只会烧上下文。索引让 Agent 先看目录，再按需打开一份。

用法：
  python3 tools/index_docs.py --write
  python3 tools/index_docs.py --check
"""
from __future__ import annotations

import argparse
import re
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TASK_INDEX = ROOT / "docs" / "task-books.md"
CMD_INDEX = ROOT / "docs" / "commands-index.md"

ACTIVE = {
    "pop-48h-execution-plan.md",
    "pop-m4-prompt.md",
    "pop-m41b-shutter-prompt.md",
    "pop-m42-prompt.md",
    "pop-m42-rainbow-prompt.md",
    "pop-m4-2-to-4-7-prompt.md",
    "pop-m4-final-closure-prompt.md",
    "pop-m5-execution-prompt.md",
    "pop-m48-prompt.md",
    "pop-m43-desharpen.md",
    "pop-sdr-still-tone-takeover.md",
    "quick-ev-ruler-prompt.md",
}
REFERENCE = {
    "pop-mode-port-plan.md",
    "lafa-port-plan.md",
    "master-x10-pro-max-replica-plan.md",
}
TASK_RE = re.compile(r"(prompt|task|plan|handoff)", re.I)


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="ignore")


def git_date(path: Path) -> str:
    out = subprocess.run(["git", "-C", str(ROOT), "log", "-1", "--format=%cs", "--",
                          str(path.relative_to(ROOT))], capture_output=True, text=True)
    if out.stdout.strip():
        return out.stdout.strip()
    try:
        return time.strftime("%Y-%m-%d", time.localtime(path.stat().st_mtime))
    except OSError:
        return "?"


def title_of(path: Path) -> str:
    for line in read(path).splitlines():
        if line.startswith("# "):
            return line[2:].strip()
    return path.stem


def task_rows() -> list:
    docs = sorted((ROOT / "docs").glob("*.md"))
    prompt_docs = sorted((ROOT / "docs" / "prompts").glob("*.md"))
    books = [p for p in docs if TASK_RE.search(p.name)
             and not p.name.startswith("HANDOFF")
             and p.name not in ("task-books.md", "commands-index.md")]
    books += prompt_docs
    texts = {p: read(p) for p in docs + prompt_docs
             if p.name not in ("task-books.md", "commands-index.md")}
    rows = []
    for path in books:
        name = path.name
        link = path.relative_to(ROOT / "docs").as_posix()
        status = "active" if name in ACTIVE else ("reference" if name in REFERENCE else "archived")
        refs = sum(text.count(name) for other, text in texts.items() if other != path)
        rows.append({"path": "docs/" + link, "name": name, "link": link,
                     "date": git_date(path), "bytes": path.stat().st_size,
                     "status": status, "refs": refs, "title": title_of(path)})
    order = {"active": 0, "reference": 1, "archived": 2}
    rows.sort(key=lambda r: (order[r["status"]], r["date"], r["name"]))
    return rows


def task_markdown(rows: list) -> str:
    lines = ["# 任务书索引（自动生成）", "",
             "> 由 python3 tools/index_docs.py --write 生成；**不要整份任务书读**，先查本表再按需打开。",
             "> 状态：active=当前在做；reference=架构/计划参考；archived=已完成或停止，只作证据。", "",
             "- 共 {0} 份、{1:,} 字节；active {2}、reference {3}、archived {4}。".format(
                 len(rows), sum(r["bytes"] for r in rows),
                 sum(1 for r in rows if r["status"] == "active"),
                 sum(1 for r in rows if r["status"] == "reference"),
                 sum(1 for r in rows if r["status"] == "archived")), "",
             "| 状态 | 日期 | 文件 | 大小 | 被引用 | 标题 |",
             "|---|---|---|---|---|---|"]
    for r in rows:
        lines.append("| {0} | {1} | [{2}]({3}) | {4:,} | {5} | {6} |".format(
            r["status"], r["date"], r["name"], r["link"], r["bytes"], r["refs"],
            r["title"].replace("|", "/")))
    return "\n".join(lines) + "\n"


def command_rows() -> list:
    path = ROOT / "docs" / "commands.md"
    rows = []
    for no, line in enumerate(read(path).splitlines(), 1):
        if line.startswith("# ") and not line.startswith("#   "):
            text = line[2:].strip()
            if text.startswith("OmniCam 常用命令"):
                continue
            rows.append((no, text))
    return rows


def command_markdown(rows: list) -> str:
    lines = ["# 常用命令索引（自动生成）", "",
             "> docs/commands.md 共 232 KB，**只按索引跳读或 grep，不要整篇读**。",
             "> 跳读示例：sed -n 39,45p docs/commands.md。", "",
             "| 行号 | 小节 |", "|---|---|"]
    for no, text in rows:
        lines.append("| {0} | {1} |".format(no, text.replace("|", "/")))
    return "\n".join(lines) + "\n"


def build() -> tuple:
    return task_markdown(task_rows()), command_markdown(command_rows())


def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--write", action="store_true")
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args(argv)
    task_md, cmd_md = build()
    if args.write:
        TASK_INDEX.write_text(task_md, encoding="utf-8")
        CMD_INDEX.write_text(cmd_md, encoding="utf-8")
        print("wrote {0} ({1} bytes), {2} ({3} bytes)".format(
            TASK_INDEX, len(task_md.encode()), CMD_INDEX, len(cmd_md.encode())))
        return 0
    if args.check:
        problems = []
        for path, expected in ((TASK_INDEX, task_md), (CMD_INDEX, cmd_md)):
            if not path.exists():
                problems.append("索引缺失：%s" % path.relative_to(ROOT))
            elif read(path) != expected:
                problems.append("索引过期：%s（重跑 tools/index_docs.py --write）" % path.relative_to(ROOT))
        if problems:
            print("DOC_INDEX_FAILED")
            for problem in problems:
                print("  " + problem)
            return 1
        print("doc indexes: PASS")
        return 0
    sys.stdout.write(task_md + "\n" + cmd_md)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
