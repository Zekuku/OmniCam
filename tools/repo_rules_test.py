
#!/usr/bin/env python3
"""规则即代码：把写给 AI 的硬规矩变成秒级静态检查。

覆盖 15 类可判定规则：AGENTS 体积、Skill 契约、死链、开发约定、禁改目录、
文件行数棘轮、HANDOFF 结构与精简视图、跨文档重复、LUT 冻结、受保护锚点、
大文件、build 锁、规则登记表一致性、快测入口。

用法：
  python3 tools/repo_rules_test.py                # 全量检查，失败返回 1
  python3 tools/repo_rules_test.py --json         # 机器可读
  python3 tools/repo_rules_test.py --explain      # 打印事实表（替代读文档）
  python3 tools/repo_rules_test.py --selftest     # 变异测试：证明每条检查真会红
  python3 tools/repo_rules_test.py --freeze-file-sizes
  python3 tools/repo_rules_test.py --freeze-lut
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
AGENTS_LIMIT = 8192
SKILL_LIMIT = 12 * 1024
PLAYBOOK_LIMIT = 24 * 1024
CODE_LINE_LIMIT = 1000
NEW_CODE_LINE_LIMIT = 800
VIEW_LIMIT = 24 * 1024
TRACKED_FILE_LIMIT = 2 * 1024 * 1024
RULES_DIR = Path(".agents") / "rules"
BASELINE = RULES_DIR / "file-size-baseline.json"
LARGE_BASELINE = RULES_DIR / "large-files-baseline.json"
LUT_MANIFEST = RULES_DIR / "pop-lut.sha256"
REGISTRY = RULES_DIR / "registry.json"

LIVE_DOCS = [
    "AGENTS.md",
    "docs/agent-playbook.md",
    "docs/git-guide.md",
    "docs/reference-project.md",
    "docs/lafa-features.md",
    "docs/symbols-lafa.md",
    "docs/mslut-format.md",
    "docs/lafa-port-plan.md",
    "docs/pop-mode-port-plan.md",
]

CORE_DOCS = [
    "AGENTS.md",
    "docs/agent-playbook.md",
    "docs/task-books.md",
    "docs/git-guide.md",
    "docs/reference-project.md",
    "docs/lafa-features.md",
    "docs/pop-mode-port-plan.md",
]


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def git(root: Path, *args: str) -> str:
    try:
        out = subprocess.run(["git", "-C", str(root), *args], capture_output=True,
                             text=True, timeout=20)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    return out.stdout if out.returncode == 0 else ""


def code_files(root: Path) -> list[Path]:
    patterns = [
        "lafa-port/app/src/**/*.java",
        "lafa-port/app/src/**/*.kt",
        "lafa-port/app/src/**/*.cpp",
        "lafa-port/app/src/**/*.h",
        "lafa-port/app/src/**/*.hpp",
        "lafa-port/app/src/**/*.c",
        "tools/**/*.py",
        "module/lafa_look/bin/*.sh",
    ]
    seen: set[Path] = set()
    for pattern in patterns:
        for path in root.glob(pattern):
            if not path.is_file() or "__pycache__" in path.parts:
                continue
            seen.add(path)
    return sorted(seen)


def line_count(path: Path) -> int:
    try:
        return len(read(path).splitlines())
    except UnicodeDecodeError:
        return 0


def skill_files(root: Path) -> list[Path]:
    base = root / ".agents" / "skills"
    return sorted(base.glob("*/SKILL.md")) if base.exists() else []


def parse_frontmatter(text: str) -> dict[str, str]:
    if not text.startswith("---"):
        return {}
    end = text.find("\n---", 3)
    if end < 0:
        return {}
    data: dict[str, str] = {}
    for line in text[3:end].splitlines():
        if ":" in line:
            key, value = line.split(":", 1)
            data[key.strip()] = value.strip()
    return data


def agents_text(root: Path) -> str:
    path = root / "AGENTS.md"
    return read(path) if path.exists() else ""


def check_agents_budget(root: Path) -> list[str]:
    path = root / "AGENTS.md"
    if not path.exists():
        return ["AGENTS.md 缺失"]
    problems = []
    size = path.stat().st_size
    if size > AGENTS_LIMIT:
        problems.append("AGENTS.md %d 字节 > %d" % (size, AGENTS_LIMIT))
    text = read(path)
    for need in ("按任务去哪读", "开工 60 秒", "开发约定（oil-dev）", "九、不要碰"):
        if need not in text:
            problems.append("AGENTS.md 缺少标志段落：%s" % need)
    return problems


def check_skills_contract(root: Path) -> list[str]:
    problems = []
    files = skill_files(root)
    if not files:
        return ["未找到 .agents/skills/*/SKILL.md"]
    agents = agents_text(root)
    names: set[str] = set()
    for path in files:
        text = read(path)
        meta = parse_frontmatter(text)
        name = meta.get("name", "")
        desc = meta.get("description", "")
        if name != path.parent.name:
            problems.append("%s: name=%r 与目录名 %r 不一致" % (path, name, path.parent.name))
        if len(desc) < 20:
            problems.append("%s: description 太短（%d）" % (path, len(desc)))
        if name in names:
            problems.append("Skill 名称重复：%s" % name)
        names.add(name)
        project_skill = path.parent.name.startswith("omnicam-")
        if project_skill and name and name not in agents:
            problems.append("%s: AGENTS.md 未路由到该 Skill" % name)
        size = path.stat().st_size
        limit = SKILL_LIMIT if project_skill else 16 * 1024
        if size > limit:
            problems.append("%s: %d 字节 > %d" % (path.name, size, limit))
    playbook = root / "docs" / "agent-playbook.md"
    if playbook.exists() and playbook.stat().st_size > PLAYBOOK_LIMIT:
        problems.append("agent-playbook.md %d 字节 > %d" % (playbook.stat().st_size, PLAYBOOK_LIMIT))
    return problems


LINK_RE = re.compile(r"\[[^\]]*\]\(([^)]+)\)")


def check_link_integrity(root: Path) -> list[str]:
    problems = []
    files = [root / "AGENTS.md"] + skill_files(root)
    files += [root / doc for doc in CORE_DOCS[1:]]
    for path in files:
        if not path.exists():
            problems.append("文档缺失：%s" % path)
            continue
        for match in LINK_RE.finditer(read(path)):
            target = match.group(1).strip().strip("<>").split("#")[0].strip()
            if not target or target.startswith(("http://", "https://", "mailto:")):
                continue
            if "artifacts/" in target:
                continue
            resolved = (path.parent / target).resolve()
            if not resolved.exists():
                problems.append("%s -> %s 不存在" % (path.relative_to(root), target))
    return problems


def _section(text: str, heading: str) -> str:
    start = text.find(heading)
    if start < 0:
        return ""
    nxt = re.search(r"^## ", text[start + len(heading):], re.M)
    end = start + len(heading) + nxt.start() if nxt else len(text)
    return text[start:end]


def check_dev_profile(root: Path) -> list[str]:
    text = agents_text(root)
    block = _section(text, "## 开发约定（oil-dev）")
    if not block:
        return ["AGENTS.md 未找到开发约定（oil-dev）小节"]
    problems = []
    for label in ("快测", "门禁", "高风险", "禁改", "文件上限"):
        if label not in block:
            problems.append("开发约定缺少字段：%s" % label)
    for token in re.findall(r"tools/[\w./-]+\.(?:py|sh)", block):
        if not (root / token).exists():
            problems.append("开发约定引用的脚本不存在：%s" % token)
    if "flock" not in block or "assembleDebug" not in block:
        problems.append("门禁命令缺少 flock 或 assembleDebug")
    for token in re.findall(r"(?:lafa-port|module)/[\w./-]+", block):
        if not (root / token).exists():
            problems.append("高风险路径不存在：%s" % token)
    return problems


def check_quick_tests(root: Path) -> list[str]:
    problems = []
    for rel in ("tools/device_safety_test.py", "tools/module_safety_test.py",
                "tools/repo_rules_test.py", "tools/handoff_view.py", "tools/context_audit.py",
                "tools/index_docs.py", "docs/task-books.md", "docs/commands-index.md",
                "docs/governance/context-value-report.md"):
        if not (root / rel).exists():
            problems.append("快测/视图脚本缺失：%s" % rel)
    block = _section(agents_text(root), "## 开发约定（oil-dev）")
    for rel in ("tools/device_safety_test.py", "tools/module_safety_test.py",
                "tools/repo_rules_test.py"):
        if rel not in block:
            problems.append("开发约定快测命令未包含：%s" % rel)
    return problems


def check_forbidden_untracked(root: Path) -> list[str]:
    ignored = read(root / ".gitignore") if (root / ".gitignore").exists() else ""
    untracked = ["symbols_work", "OmniCam-Opus", "OmniCam-Muse", ".trash"]
    problems = []
    for rel in untracked:
        if not any(part in ignored for part in (rel, rel.split("/")[-1])):
            problems.append(".gitignore 未声明禁跟踪目录：%s" % rel)
        tracked = git(root, "ls-files", "--", rel).strip()
        if tracked:
            problems.append("禁跟踪目录被 Git 跟踪：%s（%d 个文件）" % (rel, len(tracked.splitlines())))
    frozen = git(root, "ls-files", "--", "module/lafa_look/payload/pop_lut").strip()
    if not frozen:
        problems.append("冻结 LUT 目录未入库：module/lafa_look/payload/pop_lut")
    return problems


def _load_json(path: Path) -> dict:
    if not path.exists():
        return {}
    try:
        return json.loads(read(path))
    except json.JSONDecodeError:
        return {}


def check_file_size_ratchet(root: Path) -> list[str]:
    if not (root / BASELINE).exists():
        return ["缺少基线 %s，先运行 --freeze-file-sizes" % BASELINE]
    baseline = _load_json(root / BASELINE).get("files", {})
    problems = []
    current = {str(p.relative_to(root)): line_count(p) for p in code_files(root)}
    for rel, lines in sorted(current.items()):
        if rel in baseline:
            old = int(baseline[rel])
            allowed = max(old, CODE_LINE_LIMIT) if old <= CODE_LINE_LIMIT else old
            if lines > allowed:
                problems.append("%s 增长到 %d 行（上限 %d，基线 %d）" % (rel, lines, allowed, old))
        elif lines > NEW_CODE_LINE_LIMIT:
            problems.append("%s 新文件 %d 行 > %d" % (rel, lines, NEW_CODE_LINE_LIMIT))
    for rel, lines in baseline.items():
        if int(lines) > CODE_LINE_LIMIT and rel not in current:
            problems.append("基线文件已消失但未清理：%s" % rel)
    return problems


def check_handoff_structure(root: Path) -> list[str]:
    path = root / "docs" / "HANDOFF.md"
    if not path.exists():
        return ["docs/HANDOFF.md 缺失"]
    text = read(path)
    problems = []
    if not re.search(r"^## 0\. ", text, re.M):
        problems.append("HANDOFF 缺少 ## 0. 一句话现状")
    rounds = list(re.finditer(r"^## 第 (\d+) 轮", text, re.M))
    if len(rounds) > 30:
        problems.append("HANDOFF 末尾 %d 轮 > 30，跑 python3 tools/handoff_index.py --rotate" % len(rounds))
    if rounds:
        last = text[rounds[-1].start():]
        markers = ["任务", "结论", "现象", "根因", "改法", "验证", "设备", "下一步", "产出"]
        if sum(1 for m in markers if m in last) < 3:
            problems.append("最后一轮缺少记录要素（任务/结论/现象/根因/改法/验证/设备/下一步）")
    if not (root / "tools" / "handoff_index.py").exists():
        problems.append("HANDOFF 轮转工具缺失：tools/handoff_index.py")
    return problems


def check_stale_handoff_refs(root: Path) -> list[str]:
    handoff = root / "docs" / "HANDOFF.md"
    if not handoff.exists():
        return ["docs/HANDOFF.md 缺失"]
    sections = set(re.findall(r"^## (\d+)\.", read(handoff), re.M))
    problems = []
    for rel in LIVE_DOCS:
        path = root / rel
        if not path.exists():
            continue
        for line_no, line in enumerate(read(path).splitlines(), 1):
            if "archive" in line:
                continue
            for ref in re.findall(r"HANDOFF\s*§\s*(\d+)", line):
                if ref not in sections:
                    problems.append("%s:%d 引用不存在的 HANDOFF §%s（现存小节：%s）"
                                    % (rel, line_no, ref, ",".join(sorted(sections))))
    return problems


def check_handoff_view(root: Path) -> list[str]:
    tool = root / "tools" / "handoff_view.py"
    if not tool.exists():
        return ["缺少 tools/handoff_view.py"]
    out = subprocess.run([sys.executable, str(tool)], capture_output=True, text=True,
                         cwd=str(root), timeout=20)
    if out.returncode != 0:
        return ["handoff_view.py 运行失败：%s" % out.stderr.strip()[:200]]
    view = out.stdout
    problems = []
    if len(view.encode("utf-8")) > VIEW_LIMIT:
        problems.append("开工视图 %d 字节 > %d" % (len(view.encode("utf-8")), VIEW_LIMIT))
    if len(re.findall(r"^## 第 \d+ 轮", view, re.M)) != 2:
        problems.append("开工视图不是 2 轮")
    if "## 0. " not in view:
        problems.append("开工视图缺少 §0")
    return problems


def check_duplicate_rules(root: Path) -> list[str]:
    docs = [root / "AGENTS.md"] + skill_files(root) + [root / "docs" / "agent-playbook.md"]
    seen: dict[str, set[str]] = {}
    for path in docs:
        if not path.exists():
            continue
        for raw in read(path).splitlines():
            line = raw.strip()
            if len(line) < 24 or line.startswith(("#", "|", "-", ">", "*")):
                continue
            if line.startswith(("cd ", "python3 ", "tools/", "./", "git ")):
                continue
            seen.setdefault(line, set()).add(path.name)
    dups = sorted(line for line, names in seen.items() if len(names) > 1)
    return ["跨文档重复长句：%s" % line[:100] for line in dups]


def check_pop_lut_frozen(root: Path) -> list[str]:
    manifest = root / LUT_MANIFEST
    if not manifest.exists():
        return ["缺少 LUT 冻结清单 %s，先运行 --freeze-lut" % LUT_MANIFEST]
    problems = []
    for line in read(manifest).splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        digest, rel = line.split(None, 1)
        path = root / rel
        if not path.exists():
            problems.append("冻结文件缺失：%s" % rel)
            continue
        actual = hashlib.sha256(path.read_bytes()).hexdigest()
        if actual != digest:
            problems.append("冻结文件被改：%s" % rel)
    return problems


def check_protected_anchors(root: Path) -> list[str]:
    problems = []
    trace = root / "lafa-port/app/src/main/java/local/jiege/hook/natural/PopTrace.java"
    split = root / "lafa-port/app/src/main/java/local/jiege/hook/natural/PopPreviewSplit.java"
    for path in (trace, split):
        if not path.exists():
            problems.append("受保护锚点缺失：%s" % path.relative_to(root))
    if trace.exists() and "calculateFinalSize" not in read(trace):
        problems.append("PopTrace.java 里找不到 calculateFinalSize 锚点")
    if not any((root / "module/lafa_look/payload/pop_lut").glob("*.bin")):
        problems.append("payload/pop_lut 下没有 LUT 文件")
    return problems


def large_tracked(root: Path) -> dict[str, int]:
    out = git(root, "ls-files", "-z")
    found: dict[str, int] = {}
    for rel in out.split("\0"):
        if not rel:
            continue
        path = root / rel
        if path.is_file() and path.stat().st_size > TRACKED_FILE_LIMIT:
            found[rel] = path.stat().st_size
    return found


def check_tracked_size(root: Path) -> list[str]:
    if not (root / LARGE_BASELINE).exists():
        return ["缺少大文件基线 %s，先运行 --freeze-large-files" % LARGE_BASELINE]
    baseline = _load_json(root / LARGE_BASELINE).get("files", {})
    return ["新增 Git 大文件：%s（%d 字节 > %d）" % (rel, size, TRACKED_FILE_LIMIT)
            for rel, size in sorted(large_tracked(root).items()) if rel not in baseline]


def check_build_lock(root: Path) -> list[str]:
    problems = []
    agents = agents_text(root)
    wt = root / "tools" / "wt.sh"
    if "/tmp/omnicam_build.lock" not in agents:
        problems.append("AGENTS.md 未写 build 锁路径")
    if not wt.exists():
        problems.append("tools/wt.sh 缺失")
    elif "flock" not in read(wt) or "/tmp/omnicam_build.lock" not in read(wt):
        problems.append("wt.sh 未使用 /tmp/omnicam_build.lock 加锁")
    return problems


HOST_ENTRYPOINTS = ["CLAUDE.md", "GEMINI.md", ".cursorrules", ".windsurfrules",
                    ".github/copilot-instructions.md"]


def check_host_entrypoints(root: Path) -> list[str]:
    problems = []
    for rel in HOST_ENTRYPOINTS:
        path = root / rel
        if not path.exists():
            continue
        text = read(path).strip()
        if "@AGENTS.md" not in text[:200] or len(text.splitlines()) > 3:
            problems.append("%s 必须用单行 @AGENTS.md 引用，不要另抄一份规则" % rel)
    rules_dir = root / ".cursor" / "rules"
    if rules_dir.exists():
        files = sorted(rules_dir.glob("*.mdc")) + sorted(rules_dir.glob("*.md"))
        if files:
            problems.append(".cursor/rules 下仍有 %d 份独立规则，应并入 AGENTS.md" % len(files))
    return problems


def check_doc_indexes(root: Path) -> list[str]:
    tool = root / "tools" / "index_docs.py"
    if not tool.exists():
        return ["缺少 tools/index_docs.py"]
    out = subprocess.run([sys.executable, str(tool), "--check"], capture_output=True,
                         text=True, cwd=str(root), timeout=20)
    if out.returncode != 0:
        return [line for line in (out.stdout + out.stderr).splitlines() if line.strip()][:6]
    return []


def check_mode_table(root: Path) -> list[str]:
    tool = root / "tools" / "modes.py"
    if not tool.exists():
        return ["缺少 tools/modes.py"]
    out = subprocess.run([sys.executable, str(tool), "--json"], capture_output=True,
                         text=True, cwd=str(root), timeout=20)
    if out.returncode != 0:
        return ["modes.py 运行失败：%s" % out.stderr.strip()[:160]]
    modes = json.loads(out.stdout)
    problems = []
    if len(modes) < 20:
        problems.append("模式表只剩 %d 项" % len(modes))
    if len(set(modes.values())) != len(modes):
        problems.append("模式 ID 有重复")
    for name, mode in (("照片", 0), ("XPAN", 21), ("POP", 34), ("专业视频", 36)):
        if modes.get(name) != mode:
            problems.append("模式 %s 应为 %d，实际 %r" % (name, mode, modes.get(name)))
    return problems


def check_script_syntax(root: Path) -> list[str]:
    problems = []
    for path in sorted((root / "tools").glob("*.py")):
        try:
            compile(read(path), str(path), "exec")
        except SyntaxError as exc:
            problems.append("%s 语法错误：%s" % (path.relative_to(root), exc))
    if shutil.which("bash"):
        scripts = [root / "save.sh"] + sorted((root / "tools").glob("*.sh"))
        for path in scripts:
            if not path.exists():
                continue
            out = subprocess.run(["bash", "-n", str(path)], capture_output=True, text=True)
            if out.returncode != 0:
                problems.append("%s bash 语法错误：%s" % (path.relative_to(root), out.stderr.strip()[:160]))
    return problems


def check_registry_consistency(root: Path) -> list[str]:
    registry = _load_json(root / REGISTRY)
    rules = registry.get("rules", [])
    if not rules:
        return ["缺少规则登记表 %s" % REGISTRY]
    problems = []
    ids: set[str] = set()
    for rule in rules:
        rid = rule.get("id", "")
        if not rid or rid in ids:
            problems.append("规则 id 缺失或重复：%r" % rid)
        ids.add(rid)
        source = rule.get("source", "")
        if source and not any((root / source).exists() for source in re.split(r"[, ]+", source) if source):
            problems.append("%s: source 不存在 %r" % (rid, rule.get("source")))
        enforcement = rule.get("enforcement", "")
        if enforcement.startswith("check:"):
            if enforcement.split(":", 1)[1] not in CHECKS:
                problems.append("%s: 检查器不存在 %s" % (rid, enforcement))
        elif enforcement.startswith("test:"):
            if not (root / enforcement.split(":", 1)[1]).exists():
                problems.append("%s: 测试文件不存在 %s" % (rid, enforcement))
        elif enforcement != "prose":
            problems.append("%s: enforcement 非法 %r" % (rid, enforcement))
        if enforcement == "prose" and not rule.get("value"):
            problems.append("%s: 纯文字规则必须写 value（为什么值得上下文）" % rid)
    return problems


CHECKS = {
    "agents_budget": check_agents_budget,
    "skills_contract": check_skills_contract,
    "link_integrity": check_link_integrity,
    "dev_profile": check_dev_profile,
    "quick_tests": check_quick_tests,
    "forbidden_untracked": check_forbidden_untracked,
    "file_size_ratchet": check_file_size_ratchet,
    "handoff_structure": check_handoff_structure,
    "handoff_view": check_handoff_view,
    "stale_handoff_refs": check_stale_handoff_refs,
    "duplicate_rules": check_duplicate_rules,
    "pop_lut_frozen": check_pop_lut_frozen,
    "protected_anchors": check_protected_anchors,
    "tracked_size": check_tracked_size,
    "build_lock": check_build_lock,
    "registry_consistency": check_registry_consistency,
    "script_syntax": check_script_syntax,
    "mode_table": check_mode_table,
    "doc_indexes": check_doc_indexes,
    "host_entrypoints": check_host_entrypoints,
}


def freeze_file_sizes(root: Path) -> int:
    data = {"files": {str(p.relative_to(root)): line_count(p) for p in code_files(root)}}
    path = root / BASELINE
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
                    encoding="utf-8")
    print("froze %d files -> %s" % (len(data["files"]), path))
    return 0


def freeze_large_files(root: Path) -> int:
    data = {"files": large_tracked(root)}
    path = root / LARGE_BASELINE
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
                    encoding="utf-8")
    print("froze %d large tracked files -> %s" % (len(data["files"]), path))
    return 0


def freeze_lut(root: Path) -> int:
    lines = ["# payload/pop_lut 冻结清单（AGENTS §九）；改动必须显式重跑 --freeze-lut 并写 HANDOFF"]
    for path in sorted((root / "module/lafa_look/payload/pop_lut").glob("*")):
        if path.is_file():
            lines.append("%s  %s" % (hashlib.sha256(path.read_bytes()).hexdigest(),
                                     path.relative_to(root)))
    out = root / LUT_MANIFEST
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("froze %d LUT files -> %s" % (len(lines) - 1, out))
    return 0


def run_all(root: Path) -> tuple[dict[str, list[str]], int]:
    results = {name: fn(root) for name, fn in CHECKS.items()}
    bad = sum(1 for problems in results.values() if problems)
    return results, bad


def explain(root: Path) -> int:
    results, bad = run_all(root)
    agents = root / "AGENTS.md"
    handoff = root / "docs" / "HANDOFF.md"
    skills = skill_files(root)
    print("仓库：%s" % root)
    print("AGENTS.md：%d 字节 / 上限 %d" % (agents.stat().st_size if agents.exists() else 0, AGENTS_LIMIT))
    project = [p for p in skills if p.parent.name.startswith("omnicam-")]
    other = [p for p in skills if p not in project]
    print("Skills：%d 个；OmniCam 最大 %d / %d，其他最大 %d / %d" % (
        len(skills),
        max((p.stat().st_size for p in project), default=0), SKILL_LIMIT,
        max((p.stat().st_size for p in other), default=0), 16 * 1024))
    if handoff.exists():
        out = subprocess.run([sys.executable, str(root / "tools/handoff_view.py"), "--json"],
                             capture_output=True, text=True, cwd=str(root), timeout=20)
        info = json.loads(out.stdout) if out.returncode == 0 else {}
        print("HANDOFF：%d 字节；开工视图 %d 字节（省 %.1f%%），%d 轮" % (
            info.get("handoff_bytes", 0), info.get("view_bytes", 0),
            info.get("saved_ratio", 0) * 100, info.get("rounds_total", 0)))
    rules = _load_json(root / REGISTRY).get("rules", [])
    print("规则登记：%d 条（可执行 %d / 纯文字 %d）" % (
        len(rules),
        sum(1 for r in rules if r.get("enforcement") != "prose"),
        sum(1 for r in rules if r.get("enforcement") == "prose")))
    print("检查器：%d 个，当前红 %d 个" % (len(CHECKS), bad))
    for name, problems in results.items():
        if problems:
            print("  [红] %s: %s" % (name, problems[0]))
    print("\n常用事实：")
    block = _section(agents_text(root), "## 开发约定（oil-dev）")
    for line in block.splitlines():
        if any(k in line for k in ("快测", "门禁", "文件上限")):
            print("  " + line.strip())
    return 0


class SelfTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        (self.root / "tools").mkdir()
        (self.root / "docs").mkdir()
        (self.root / ".agents/rules").mkdir(parents=True)

    def tearDown(self) -> None:
        self.tmp.cleanup()

    def test_agents_budget_flags_oversize(self) -> None:
        (self.root / "AGENTS.md").write_text("九、不要碰\n" + "x" * 9000, encoding="utf-8")
        self.assertTrue(check_agents_budget(self.root))

    def test_skills_contract_flags_name_mismatch(self) -> None:
        skill = self.root / ".agents/skills/bad/SKILL.md"
        skill.parent.mkdir(parents=True)
        skill.write_text("---\nname: other\ndescription: 这是一个足够长的描述用于通过长度检查\n---\n", encoding="utf-8")
        (self.root / "AGENTS.md").write_text("bad other", encoding="utf-8")
        self.assertTrue(any("不一致" in p for p in check_skills_contract(self.root)))

    def test_links_flag_missing(self) -> None:
        (self.root / "AGENTS.md").write_text("[x](missing.md)\n", encoding="utf-8")
        (self.root / "docs/agent-playbook.md").write_text("", encoding="utf-8")
        (self.root / "docs/git-guide.md").write_text("", encoding="utf-8")
        (self.root / "docs/reference-project.md").write_text("", encoding="utf-8")
        (self.root / "docs/lafa-features.md").write_text("", encoding="utf-8")
        (self.root / "docs/pop-mode-port-plan.md").write_text("", encoding="utf-8")
        self.assertTrue(any("不存在" in p for p in check_link_integrity(self.root)))

    def test_file_size_flags_new_oversize(self) -> None:
        (self.root / "tools/big.py").write_text("\n" * 900, encoding="utf-8")
        (self.root / ".agents/rules/file-size-baseline.json").write_text(
            json.dumps({"files": {}}), encoding="utf-8")
        self.assertTrue(any("新文件" in p for p in check_file_size_ratchet(self.root)))

    def test_file_size_flags_baseline_growth(self) -> None:
        (self.root / "tools/big.py").write_text("\n" * 1002, encoding="utf-8")
        (self.root / ".agents/rules/file-size-baseline.json").write_text(
            json.dumps({"files": {"tools/big.py": 1001}}), encoding="utf-8")
        self.assertTrue(any("增长" in p for p in check_file_size_ratchet(self.root)))

    def test_handoff_flags_too_many_rounds(self) -> None:
        body = "\n".join("## 第 %d 轮（x）· t\n- 任务\n- 结论\n- 设备\n" % i for i in range(31))
        (self.root / "docs/HANDOFF.md").write_text("## 0. 现状\n" + body, encoding="utf-8")
        (self.root / "tools/handoff_index.py").write_text("", encoding="utf-8")
        self.assertTrue(any("30" in p for p in check_handoff_structure(self.root)))

    def test_duplicate_flags_same_line(self) -> None:
        line = "这是一条足够长的重复规则句子必须被检查出来而且长度要超过二十四个字符"
        (self.root / "AGENTS.md").write_text(line + "\n", encoding="utf-8")
        (self.root / "docs/agent-playbook.md").write_text(line + "\n", encoding="utf-8")
        self.assertTrue(check_duplicate_rules(self.root))

    def test_lut_flags_mismatch(self) -> None:
        (self.root / "module/lafa_look/payload/pop_lut").mkdir(parents=True)
        (self.root / "module/lafa_look/payload/pop_lut/a.bin").write_bytes(b"x")
        (self.root / ".agents/rules/pop-lut.sha256").write_text("0" * 64 + "  module/lafa_look/payload/pop_lut/a.bin\n", encoding="utf-8")
        self.assertTrue(any("被改" in p for p in check_pop_lut_frozen(self.root)))

    def test_registry_flags_unknown_check(self) -> None:
        (self.root / ".agents/rules/registry.json").write_text(json.dumps(
            {"rules": [{"id": "R1", "source": "AGENTS.md", "enforcement": "check:nope"}]}
        ), encoding="utf-8")
        (self.root / "AGENTS.md").write_text("x", encoding="utf-8")
        self.assertTrue(any("检查器不存在" in p for p in check_registry_consistency(self.root)))

    def test_build_lock_flags_missing(self) -> None:
        (self.root / "AGENTS.md").write_text("x", encoding="utf-8")
        (self.root / "tools/wt.sh").write_text("echo hi\n", encoding="utf-8")
        self.assertTrue(check_build_lock(self.root))


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="规则即代码检查")
    ap.add_argument("--json", action="store_true")
    ap.add_argument("--explain", action="store_true")
    ap.add_argument("--selftest", action="store_true")
    ap.add_argument("--freeze-file-sizes", action="store_true")
    ap.add_argument("--freeze-lut", action="store_true")
    ap.add_argument("--freeze-large-files", action="store_true")
    args = ap.parse_args(argv)

    if args.freeze_file_sizes:
        return freeze_file_sizes(ROOT)
    if args.freeze_lut:
        return freeze_lut(ROOT)
    if args.freeze_large_files:
        return freeze_large_files(ROOT)
    if args.selftest:
        suite = unittest.defaultTestLoader.loadTestsFromTestCase(SelfTest)
        result = unittest.TextTestRunner(verbosity=1).run(suite)
        return 0 if result.wasSuccessful() else 1
    if args.explain:
        return explain(ROOT)

    results, bad = run_all(ROOT)
    if args.json:
        print(json.dumps({"ok": bad == 0, "checks": results}, ensure_ascii=False, indent=2))
        return 0 if bad == 0 else 1
    if bad == 0:
        print("repo rules: PASS (%d checks)" % len(CHECKS))
        return 0
    print("REPO_RULES_FAILED")
    for name, problems in results.items():
        for problem in problems:
            print("  [%s] %s" % (name, problem))
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
