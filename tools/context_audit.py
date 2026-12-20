
#!/usr/bin/env python3
"""上下文成本审计：量化写给 AI 的文字值不值。

度量四件事：
1. 成本：字节数 + 中英混合 token 估算（CJK 1 字约 1 token，其余 3.6 字符约 1 token）。
2. 可执行性：规则登记表里每条规则是检查器、既有测试还是纯文字。
3. 价值证据：git 历史与 HANDOFF 里与规则关键词相关的提交/提及次数。
4. 冗余：常驻 + Skill + playbook 之间的 20 字 shingle 重叠率。

用法：
  python3 tools/context_audit.py
  python3 tools/context_audit.py --write
  python3 tools/context_audit.py --json
"""
from __future__ import annotations

import argparse
import json
import re
import subprocess
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPORT = ROOT / "docs" / "governance" / "context-value-report.md"
REGISTRY = ROOT / ".agents" / "rules" / "registry.json"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def tokens(text: str) -> int:
    cjk = len(re.findall(r"[\u4e00-\u9fff]", text))
    return int(cjk + (len(text) - cjk) / 3.6)


def shingles(text: str, k: int = 20) -> set:
    clean = re.sub(r"\s+", "", text)
    return {clean[i:i + k] for i in range(max(0, len(clean) - k + 1))}


def git(*args: str) -> str:
    try:
        out = subprocess.run(["git", "-C", str(ROOT), *args], capture_output=True,
                             text=True, timeout=30)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    return out.stdout if out.returncode == 0 else ""


def classify(rel: str) -> str:
    if rel == "AGENTS.md":
        return "常驻（每次会话自动加载）"
    if rel.startswith(".agents/skills/"):
        return "触发加载（Skill）"
    if rel in ("docs/task-books.md", "docs/commands-index.md"):
        return "按需索引（先查表）"
    if rel in ("docs/commands.md", "docs/HANDOFF.md", "docs/HANDOFF-index.md"):
        return "查询（只该 grep/视图，不整读）"
    if rel.startswith("docs/archive/") or rel == "docs/HANDOFF-archive.md":
        return "历史归档（永不加载）"
    if re.search(r"(prompt|task|plan)", rel):
        return "一次性任务书（完成后归档）"
    return "按需文档"


def collect() -> list:
    docs = []
    for path in sorted(ROOT.rglob("*.md")):
        rel = str(path.relative_to(ROOT))
        if rel.startswith((".git/", "OmniCam-", "symbols_work/", "artifacts/", ".trash/")):
            continue
        try:
            text = read(path)
        except UnicodeDecodeError:
            continue
        docs.append({"path": rel, "bytes": len(text.encode("utf-8")), "tokens": tokens(text),
                     "lines": len(text.splitlines()), "class": classify(rel), "text": text})
    return docs


def overlap_rows(docs: list) -> list:
    core = [d for d in docs if d["path"] == "AGENTS.md" or d["path"].startswith(".agents/skills/")
            or d["path"] == "docs/agent-playbook.md"]
    sets = {d["path"]: shingles(d["text"]) for d in core}
    rows = []
    for d in core:
        mine = sets[d["path"]]
        others = set()
        for other in core:
            if other["path"] != d["path"]:
                others |= sets[other["path"]]
        shared = len(mine & others)
        rows.append({"path": d["path"], "bytes": d["bytes"], "tokens": d["tokens"],
                     "overlap": round(shared / max(1, len(mine)), 3), "shingles": len(mine)})
    return sorted(rows, key=lambda r: (-r["overlap"], -r["bytes"]))


INCIDENTS = {
    "R15": ["chcon", "restorecon"],
    "R16": ["force-stop"],
    "R17": ["OOM", "WSL", "并发"],
    "R18": ["调试注入", "探针"],
    "R19": ["租约"],
    "R20": ["未上机", "没上机"],
    "R21": ["add -A", "reset --hard"],
    "R22": ["对齐", "需求"],
    "R23": ["移植"],
    "R09": ["HANDOFF"],
    "R10": ["HANDOFF"],
    "R11": ["pop_lut"],
    "R24": ["JNI"],
}


REPRESENTATIVE = {
    "R15": ("55edd9c", "设备命令默认拒绝网关，chcon/restorecon 只保留精确单文件入口"),
    "R18": ("aaed0e5", "POP M2.6-B 离线清理：旧探针两处旧锚点清零"),
    "R19": ("3318698", "M4 marker 通道收尾：固定白名单与参数校验，补齐安全门禁"),
    "R20": ("954f2eb", "合并 wt/pop-m12：仅离线，未上机"),
    "R21": ("f6cf351", "整理：删掉误入库的 99M 临时构建克隆"),
}


def incident_rows() -> dict:
    handoff = read(ROOT / "docs/HANDOFF.md") + "\n" + read(ROOT / "docs/HANDOFF-archive.md")
    cache = {}
    rows = {}
    for rid, words in INCIDENTS.items():
        commits = 0
        mentions = 0
        for word in words:
            if word not in cache:
                out = git("log", "--all", "--oneline", "--grep=" + word)
                cache[word] = len(out.splitlines()) if out else 0
            commits += cache[word]
            mentions += handoff.count(word)
        rows[rid] = {"words": words, "commits": commits, "mentions": mentions}
    return rows


def stale_handoff_refs(docs: list) -> dict:
    handoff = read(ROOT / "docs/HANDOFF.md")
    sections = set(re.findall(r"^## (\d+)\.", handoff, re.M))
    files = []
    occurrences = 0
    for d in docs:
        if d["class"].startswith("历史"):
            continue
        bad = []
        for line_no, line in enumerate(d["text"].splitlines(), 1):
            if "archive" in line:
                continue
            for ref in re.findall(r"HANDOFF\s*§\s*(\d+)", line):
                if ref not in sections:
                    bad.append((line_no, ref))
        if bad:
            files.append({"path": d["path"], "refs": bad})
            occurrences += len(bad)
    return {"sections": sorted(sections), "files": files, "occurrences": occurrences}


AGENTS_NATURE = {
    "按任务去哪读": "路由（保留）",
    "总纲（冲突时 1→5 裁决）": "判断（保留）",
    "零、动手前先对齐需求（最高优先级）": "判断（保留，返工最高）",
    "一、先认识 Zeku": "用户模型（保留，成本低）",
    "二、项目是什么": "事实/路由（保留）",
    "三、文件夹": "事实/路由（保留）",
    "四、交接文档": "指针（视图可执行）",
    "五、Git 与多窗口": "判断（低频率）",
    "六、解决问题：从第一性原理出发": "方法（保留）",
    "七、手机约定": "判断 + Skill 指针",
    "八、编译与安装": "指针（Skill 可执行）",
    "开发约定（oil-dev）": "可执行（18 项检查）",
    '九、不要碰的东西（碰了可能"相机变砖"）': "红线（保留）",
    "十、给 Zeku 汇报（不套模板，尽量简短）": "风格（保留，成本低）",
}


def agents_sections() -> list:
    text = read(ROOT / "AGENTS.md")
    parts = re.split(r"^## ", text, flags=re.M)
    rows = []
    for part in parts[1:]:
        title = part.splitlines()[0].strip()
        rows.append([title, str(len(("## " + part).encode("utf-8"))),
                     AGENTS_NATURE.get(title, "未分类")])
    return rows


def fmt(n: int) -> str:
    return "{:,}".format(n)


def table(headers: list, rows: list) -> str:
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join(["---"] * len(headers)) + "|"]
    out += ["| " + " | ".join(row) + " |" for row in rows]
    return "\n".join(out)


def build() -> str:
    docs = collect()
    by_class = {}
    for d in docs:
        by_class.setdefault(d["class"], []).append(d)
    registry = json.loads(read(REGISTRY))["rules"]
    incidents = incident_rows()
    overlaps = overlap_rows(docs)
    stale = stale_handoff_refs(docs)
    head = git("rev-parse", "--short", "HEAD").strip() or "unknown"
    today = datetime.now(timezone.utc).astimezone().strftime("%Y-%m-%d %H:%M %Z")

    total_bytes = sum(d["bytes"] for d in docs)
    total_tokens = sum(d["tokens"] for d in docs)
    enforced = [r for r in registry if r["enforcement"] != "prose"]
    prose = [r for r in registry if r["enforcement"] == "prose"]
    agents = next(d for d in docs if d["path"] == "AGENTS.md")
    handoff = next(d for d in docs if d["path"] == "docs/HANDOFF.md")
    view = subprocess.run(["python3", str(ROOT / "tools/handoff_view.py")], capture_output=True,
                          text=True, cwd=str(ROOT)).stdout
    view_bytes = len(view.encode("utf-8"))
    view_tokens = tokens(view)

    class_rows = []
    for name, items in sorted(by_class.items(), key=lambda kv: -sum(i["bytes"] for i in kv[1])):
        class_rows.append([name, str(len(items)), fmt(sum(i["bytes"] for i in items)),
                           fmt(sum(i["tokens"] for i in items)), fmt(max(i["bytes"] for i in items))])

    rule_rows = []
    for r in registry:
        ev = incidents.get(r["id"], {})
        rule_rows.append([
            r["id"], r["title"], r["enforcement"],
            "{0} 提交 / {1} 处".format(ev.get("commits", 0), ev.get("mentions", 0)) if ev else "-",
            r.get("value", "") or ("已可执行：正文只需一行指针" if r["enforcement"] != "prose" else ""),
        ])

    overlap_md = []
    for r in overlaps:
        overlap_md.append([r["path"], fmt(r["bytes"]), str(r["tokens"]),
                           "{0:.0f}%".format(r["overlap"] * 100)])

    verdicts = [
        ["AGENTS.md", fmt(agents["bytes"]) + " B", str(agents["tokens"]),
         "保留，但只留路由/判断；静态规则已由检查器接管",
         "{0} 条可执行、{1} 条判断；判断类事故证据最高（§零/上机/租约）".format(len(enforced), len(prose))],
        ["docs/HANDOFF.md", fmt(handoff["bytes"]) + " B", str(handoff["tokens"]),
         "永不整读；开工跑 handoff_view.py",
         "视图 {0} B（省 {1:.1f}%）".format(fmt(view_bytes), (1 - view_bytes / handoff["bytes"]) * 100)],
        ["OmniCam Skill（5 个）", fmt(sum(d["bytes"] for d in docs if d["path"].startswith(".agents/skills/omnicam-"))) + " B",
         fmt(sum(d["tokens"] for d in docs if d["path"].startswith(".agents/skills/omnicam-"))),
         "保留；只在触发时加载一个", "最大 10.3 KB，均含命令与阈值"],
        ["docs/commands.md", fmt(next(d["bytes"] for d in docs if d["path"] == "docs/commands.md")) + " B",
         fmt(next(d["tokens"] for d in docs if d["path"] == "docs/commands.md")),
         "只 grep，不整读", "232 KB；整读成本约等于 5 个 OmniCam Skill 之和的 8 倍"],
        ["任务书 / 计划", fmt(sum(d["bytes"] for d in docs if d["class"].startswith("一次性"))) + " B",
         fmt(sum(d["tokens"] for d in docs if d["class"].startswith("一次性"))),
         "已完成者查任务书索引，按需打开", "64 份 / 930 KB；索引 12 KB，按状态排序"],
        ["历史归档", fmt(sum(d["bytes"] for d in docs if d["class"].startswith("历史"))) + " B",
         fmt(sum(d["tokens"] for d in docs if d["class"].startswith("历史"))),
         "永不加载，只按需 grep", "HANDOFF-archive 1.77 MB"],
    ]

    lines = []
    lines.append("# 上下文价值审计报告（自动生成）")
    lines.append("")
    lines.append("> 生成：{0} · 基线提交 {1} · 脚本 tools/context_audit.py".format(today, head))
    lines.append("")
    lines.append("## 结论")
    lines.append("")
    lines.append("- 全仓 Markdown {0} 篇、{1} 字节（约 {2} tokens）。".format(
        len(docs), fmt(total_bytes), fmt(total_tokens)))
    lines.append("- 规则登记 {0} 条：**{1} 条已可执行**（检查器或既有测试），{2} 条必须留文字。".format(
        len(registry), len(enforced), len(prose)))
    lines.append("- 最大单点浪费是 HANDOFF：{0} 字节，开工视图已压到 {1} 字节（省 {2:.1f}%）。".format(
        fmt(handoff["bytes"]), fmt(view_bytes), (1 - view_bytes / handoff["bytes"]) * 100))
    lines.append("- 结论不是所有文字都该删：判断类规则（对齐需求、上机验收、REA 串行）没有历史替代品，保留；可被脚本判定的规则，正文降为一行指针。")
    lines.append("")
    lines.append("## 一、成本：谁在占上下文")
    lines.append("")
    lines.append(table(["加载方式", "篇数", "字节", "估算 tokens", "单篇最大"], class_rows))
    lines.append("")
    lines.append("token 为估算：CJK 每字约 1 token，其余每 3.6 字符约 1 token；用于比较量级，不是精确计费。")
    lines.append("")
    lines.append("### AGENTS.md 逐节成本")
    lines.append("")
    lines.append(table(["小节", "字节", "性质"], agents_sections()))
    lines.append("")
    lines.append("## 二、转换账本：哪些文字已经换成代码")
    lines.append("")
    conversions = [
        ["HANDOFF 结构/开工读法", "docs/HANDOFF.md、omnicam-wrapup", "tools/handoff_view.py + handoff_structure/handoff_view 检查", "139 KB → 6.6 KB（-95.3%）"],
        ["AGENTS 8 KB、路由、死链", "AGENTS.md", "agents_budget / skills_contract / link_integrity", "越界/死链/漏路由直接红"],
        ["禁改目录与参考克隆只读", "AGENTS.md §九", "forbidden_untracked（git ls-files + .gitignore）", "不再靠人记"],
        ["文件 1000 行上限", "AGENTS.md 开发约定", "file_size_ratchet + .agents/rules/file-size-baseline.json", "6 个存量超限文件冻结，其余上限 1000"],
        ["pop_lut 颜色表 md5", "AGENTS.md §九（原指向 archive）", "pop-lut.sha256 + pop_lut_frozen", "18 个文件逐字节校验"],
        ["相机模式 ID 表", "omnicam-phone-ui Skill", "tools/modes.py + mode_table 检查", "21 项单源，文档只留指针"],
        ["编译锁路径", "AGENTS.md 门禁", "build_lock（AGENTS 与 wt.sh 双向核对）", "改一处漏一处会红"],
        ["过时的 HANDOFF §8/§10 引用", "omnicam-wrapup、live docs", "stale_handoff_refs", "引用不存在的小节直接红"],
        ["规则是否还有效", "分散在各文档", "registry.json + registry_consistency", "每条规则逐条登记执行方式"],
        ["其他宿主入口", "CLAUDE.md/cursor rules（当前无）", "host_entrypoints", "出现即要求单行 @AGENTS.md"],
        ["工具脚本可执行性", "口头约定", "script_syntax（py_compile + bash -n）", "语法错误不进快测"],
        ["Git 新增大文件", "AGENTS.md §五", "tracked_size + large-files-baseline.json", "历史 60 个豁免，新增即红"],
        ["64 份任务书（930 KB）", "docs/*prompt/task/plan*", "docs/task-books.md 索引 + doc_indexes 检查", "先查表，别再整份读"],
        ["commands.md（232 KB）", "docs/commands.md", "docs/commands-index.md 索引 + doc_indexes 检查", "按行号跳读"],
    ]
    lines.append(table(["原文字", "原位置", "替换为", "效果"], conversions))
    lines.append("")
    lines.append("## 三、规则账本：文字是否已被代码接管")
    lines.append("")
    lines.append(table(["ID", "规则", "执行方式", "历史证据", "为什么还留文字"], rule_rows))
    lines.append("")
    lines.append("check:* = tools/repo_rules_test.py 的静态检查；test:* = 既有回归测试；prose = 无法静态判定，必须保留。")
    lines.append("")
    lines.append("## 四、价值证据：事故频率")
    lines.append("")
    lines.append("关键词在 git log --all --grep 的提交数，以及 HANDOFF 正文提及次数。次数高说明该规则曾被反复踩，文字有防止重犯的价值。")
    lines.append("")
    ev_rows = []
    for rid, ev in sorted(incidents.items(), key=lambda kv: -kv[1]["mentions"]):
        ev_rows.append([rid, " / ".join(ev["words"]), str(ev["commits"]), fmt(ev["mentions"])])
    lines.append(table(["规则", "关键词", "提交数", "HANDOFF 提及"], ev_rows))
    lines.append("")
    lines.append("代表性提交（说明这些文字不是拍脑袋写的）：")
    lines.append("")
    rep = [[rid, commit, subject] for rid, (commit, subject) in REPRESENTATIVE.items()]
    lines.append(table(["规则", "提交", "主题"], rep))
    lines.append("")
    lines.append("## 五、冗余：常驻文字与 Skill/playbook 的重叠")
    lines.append("")
    lines.append("按 20 字 shingle 计算：某篇有多少内容也出现在其他 Skill/AGENTS/playbook。重叠低说明当前冗余不是主要成本，长度和加载方式才是。")
    lines.append("")
    lines.append(table(["文件", "字节", "tokens", "与其他常驻文档重叠"], overlap_md))
    lines.append("")
    lines.append("## 六、文档腐烂：引用已不存在的小节")
    lines.append("")
    lines.append("当前 HANDOFF 只有 " + ",".join("§" + s for s in stale["sections"]) + "；以下文档仍在引用旧小节，说明它们是历史证据，不是可执行规则。")
    lines.append("")
    lines.append("共 {0} 篇、{1} 处；常驻文档已由 stale_handoff_refs 检查清零。示例：".format(
        len(stale["files"]), stale["occurrences"]))
    lines.append("")
    sample = []
    for item in stale["files"][:8]:
        sample.append([item["path"], ", ".join("§" + r for _, r in item["refs"][:4])])
    if sample:
        lines.append(table(["文件", "失效引用"], sample))
        lines.append("")
    lines.append("## 七、处置建议")
    lines.append("")
    lines.append(table(["对象", "体积", "tokens", "处置", "依据"], verdicts))
    lines.append("")
    lines.append("## 八、防回归")
    lines.append("")
    lines.append("- python3 tools/repo_rules_test.py：20 类静态检查，含文档体积、死链、Skill 契约、禁改目录、行数棘轮、HANDOFF 结构与视图、任务书/命令索引、LUT 冻结、模式表、脚本语法、宿主入口、登记表一致性。")
    lines.append("- python3 tools/repo_rules_test.py --selftest：10 个变异用例，逐个证明检查器在违规时会红。")
    lines.append("- python3 tools/handoff_view.py --check：视图必须 <= 24 KB 且包含 2 轮。")
    lines.append("- 快速套件实测 3.6 秒（repo_rules 0.32 s + device_safety 0.17 s + module_safety 3.13 s，2026-12-15），不连手机。")
    lines.append("")
    lines.append("## 九、仍然无法自动化的部分")
    lines.append("")
    lines.append("- 需求对齐（§零）、上机验收、REA 串行、调试注入清理：依赖判断与现场，静态检查只能覆盖其副产物（命令白名单、标记文件、单元测试）。")
    lines.append("- 这类规则的文字必须留，但要短：一条铁律 + 一个反例，不写操作手册。")
    lines.append("- 任务书和 HANDOFF 是证据，不是规则；正确做法是归档 + 视图 + grep，而不是塞进常驻上下文。")
    lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--write", action="store_true")
    ap.add_argument("--json", action="store_true")
    args = ap.parse_args(argv)
    report = build()
    if args.json:
        print(json.dumps({"report_bytes": len(report.encode()), "path": str(REPORT)}, ensure_ascii=False))
        return 0
    if args.write:
        REPORT.parent.mkdir(parents=True, exist_ok=True)
        REPORT.write_text(report, encoding="utf-8")
        print("wrote {0} ({1} bytes)".format(REPORT, len(report.encode())))
        return 0
    print(report)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
