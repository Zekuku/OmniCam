
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "docs" / "HANDOFF.md"
ARC = ROOT / "docs" / "HANDOFF-archive.md"
INDEX = ROOT / "docs" / "HANDOFF-index.md"
BT = chr(96)

ROUND_RE = re.compile(r"^(#{2,3})\s+第\s*(\d+)\s*轮")
DATE_RE = re.compile(r"[（(]\s*(?:20\d{2}-)?(\d{2})-(\d{2})")
TAG_RE = re.compile(r"^[（(]([^）)]{1,24})[）)]\s*[：:·—-]\s*")
LEAD = "）) \t：:·—-"


def _clean(t):
    t = re.sub(r"^[（(]([^）)]{1,24})[）)]\s*[：:]\s*", r"\1 · ", t)
    return re.sub(r"^[" + LEAD + r"]+", "", t).strip().replace("**", "")


def _topic(rest):
    dm = DATE_RE.search(rest)
    if dm:
        open_at = dm.start()
        close = rest.find("）", open_at)
        if close == -1:
            close = rest.find(")", open_at)
        after = rest[close + 1:] if close != -1 else rest[dm.end():]
        if after.strip(LEAD):
            return _clean(after)
        return _clean(rest[:open_at])
    m = TAG_RE.match(rest)
    if m:
        return m.group(1).strip() + " · " + _clean(rest[m.end():])
    return _clean(rest)


def parse_rounds(text):
    """同号取最优：优先二级标题、优先带日期、优先靠前。返回 {轮次: (日期, 主题)}"""
    best = {}
    for order, line in enumerate(text.split(chr(10))):
        m = ROUND_RE.match(line)
        if not m:
            continue
        level, num = len(m.group(1)), int(m.group(2))
        rest = line[m.end():]
        dm = DATE_RE.search(rest)
        date = "%s-%s" % (dm.group(1), dm.group(2)) if dm else ""
        key = (level, 0 if dm else 1, order)
        if num not in best or key < best[num][0]:
            best[num] = (key, date, _topic(rest))
    return {n: (v[1], v[2]) for n, v in best.items()}


SEC_RE = re.compile(r"^##\s+(\d+)\.\s")


def parse_misc(text):
    out = []
    for line in text.split(chr(10)):
        if not line.startswith("## "):
            continue
        if ROUND_RE.match(line) or SEC_RE.match(line):
            continue
        title = line[3:].strip()
        if title.startswith("归档："):
            continue
        out.append(title)
    return out


def build_index():
    main_text = MAIN.read_text(encoding="utf-8")
    arc_text = ARC.read_text(encoding="utf-8")
    rounds = {}
    for src, text in (("archive", arc_text), ("HANDOFF", main_text)):
        for num, (date, topic) in parse_rounds(text).items():
            if num not in rounds or src == "HANDOFF" or (date and not rounds[num][0]):
                rounds[num] = (date, topic, src)

    lines = [
        "# HANDOFF 轮次索引",
        "",
        "> 由 " + BT + "python3 tools/handoff_index.py" + BT + " 自动生成，不要手改。",
        "> 位置：HANDOFF = 主文件（最近 30 轮全文）；archive = HANDOFF-archive.md（历史全文）。",
        "> 找某一轮：" + BT + 'grep -n "^## 第 233 轮" docs/HANDOFF*.md' + BT + "。",
        "",
        "共 " + str(len(rounds)) + " 轮。",
        "",
        "| 轮次 | 日期 | 一句话 | 位置 |",
        "|---:|---|---|---|",
    ]
    for num in sorted(rounds):
        date, topic, src = rounds[num]
        topic = topic.replace("|", "\\|")
        if len(topic) > 70:
            topic = topic[:70] + "…"
        lines.append("| %d | %s | %s | %s |" % (num, date or "—", topic, src))

    misc = parse_misc(arc_text) + parse_misc(main_text)
    if misc:
        lines += ["", "## 非轮次条目（维护 / 任务书 / 专项）", ""]
        for t in misc:
            lines.append("- " + t)

    INDEX.write_text(chr(10).join(lines) + chr(10), encoding="utf-8")
    return len(rounds), len(misc)


def rotate(keep):
    text = MAIN.read_text(encoding="utf-8")
    lines = text.split(chr(10))
    heads = [i for i, l in enumerate(lines) if l.startswith("## 第 ") and ROUND_RE.match(l)]
    if len(heads) <= keep:
        return 0
    cut = len(heads) - keep
    start, end = heads[0], heads[cut]
    block = lines[start:end]
    while block and not block[-1].strip():
        block.pop()
    rest = lines[:start] + lines[end:]
    MAIN.write_text(chr(10).join(rest).rstrip(chr(10)) + chr(10), encoding="utf-8")
    arc = ARC.read_text(encoding="utf-8").rstrip(chr(10))
    ARC.write_text(arc + chr(10) * 2 + chr(10).join(block).strip(chr(10)) + chr(10), encoding="utf-8")
    return cut


def main():
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--rotate", action="store_true")
    ap.add_argument("--keep", type=int, default=30)
    args = ap.parse_args()
    moved = rotate(args.keep) if args.rotate else 0
    n, m = build_index()
    if moved:
        print("搬走 %d 轮 → %s" % (moved, ARC.name))
    print("索引已生成：%s（%d 轮 + %d 条非轮次条目）" % (INDEX.name, n, m))


if __name__ == "__main__":
    main()
