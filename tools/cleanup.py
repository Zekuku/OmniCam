#!/usr/bin/env python3
"""OmniCam 工作区 / 设备临时产物清理。

默认 dry-run：只列出候选，不动任何文件。
--apply：把候选移到 .trash/<时间戳>/ ，7 天内可捞回（不是 rm）。
        但 .trash 里已经超过保留期（默认 7 天）的文件直接删除——否则每次
        清理只是把旧回收站搬进新回收站，磁盘占用永远不降。
--device：额外打印手机 /data/local/tmp 的建议清理命令（只打印，不执行）。

设计原则：
1. 证据优先——HANDOFF.md / artifacts 里的 .md 引用过的文件名一律跳过。
2. 素材不碰——ROM、原厂 APK、大 so 单独白名单。
3. 可回滚——本轮清出的文件只移动到 .trash；只有 7 天保留期已过的回收站内容才真删。
"""

import argparse
import re
import shutil
import subprocess
import sys
from datetime import datetime
from pathlib import Path

import device_client

ROOT = Path(__file__).resolve().parent.parent
ARTIFACTS = ROOT / "artifacts"
HANDOFF = ROOT / "docs" / "HANDOFF.md"
TRASH = ROOT / ".trash"

# 第一档：真脚手架。默认清理范围（截图 / 日志 / 测试素材 / 反编译中间件）
EPHEMERAL = {
    ".png", ".jpg", ".jpeg", ".heic", ".webp", ".bmp",
    ".mp4", ".mov", ".mkv", ".dng", ".raw",
    ".log",
    ".dex", ".class", ".flat", ".len", ".o", ".obj",
}

# 第二档：素材。重新获取成本高（原厂 APK / 大 so / ROM 镜像），
# 只有显式 --materials 才列入候选，避免误删。
MATERIALS = {
    ".apk", ".so", ".bin", ".img", ".tgz", ".zip", ".aar", ".jar",
}

# 知识载体：永远不删（与 .gitignore 的放行规则保持一致）
NEVER_DELETE_EXT = {
    ".md", ".sh", ".py", ".java", ".kt", ".cpp", ".c", ".h", ".hpp",
    ".json", ".xml", ".txt", ".lmt", ".cube", ".csv", ".gradle",
    ".yml", ".yaml", ".toml", ".properties", ".gitignore",
}

# 目录白名单：整个目录跳过
# 注意 "worktrees"：git 工作树可能注册在 artifacts 内部
# （如 artifacts/gr-all-cameras/worktrees/gr-lenses），删了会毁掉那条分支。
PROTECTED_DIRS = {
    ".git", ".trash", "symbols_work", "OmniCam-Muse", "docs", "tools",
    "module", "looks", "node_modules", "__pycache__", "worktrees",
}

# 可重新生成的编译产物目录
BUILD_DIRS = [
    ROOT / "lafa-port" / "build",
    ROOT / "lafa-port" / ".gradle",
    ROOT / "lafa-port" / "app" / "build",
    ROOT / "lafa-port" / "app" / ".cxx",
]


def human(n: int) -> str:
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if n < 1024 or unit == "TB":
            return f"{n:.1f}{unit}" if unit != "B" else f"{n}B"
        n /= 1024
    return f"{n:.1f}TB"


def load_handoff_refs() -> set[str]:
    """HANDOFF 里出现过的文件名，视为被引用的证据。"""
    if not HANDOFF.exists():
        return set()
    text = HANDOFF.read_text(encoding="utf-8", errors="replace")
    # 抓形如 xxx/yyy.ext 或 yyy.ext 的片段
    found = set(re.findall(r"[\w\-.]+\.[A-Za-z0-9]{1,6}", text))
    return {f.lower() for f in found}


def git_worktree_paths() -> list[Path]:
    """git worktree list 注册的路径（可能落在 artifacts 内部，必须跳过）。"""
    try:
        out = subprocess.run(["git", "-C", str(ROOT), "worktree", "list", "--porcelain"],
                             capture_output=True, text=True, timeout=30)
    except Exception:
        return []
    paths = []
    for line in out.stdout.splitlines():
        if not line.startswith("worktree "):
            continue
        p = Path(line.split(" ", 1)[1].strip())
        # 主工作树就是仓库根，不能算“受保护路径”，否则全仓库都跳过
        if p.resolve() != ROOT.resolve():
            paths.append(p)
    return paths


WORKTREES = git_worktree_paths()


def protected(path: Path, refs: set[str]) -> str | None:
    """返回保护原因；None 表示可清理。"""
    if any(part in PROTECTED_DIRS for part in path.parts):
        return "受保护目录"
    for wt in WORKTREES:
        try:
            path.relative_to(wt)
            return "git 工作树"
        except ValueError:
            continue
    if path.suffix.lower() in NEVER_DELETE_EXT:
        return "知识载体"
    name = path.name.lower()
    rel = path.relative_to(ROOT).as_posix().lower()
    if rel in refs or name in refs:
        return "HANDOFF 引用"
    return None


def scan_artifacts(refs: set[str], with_materials: bool = False):
    """返回 (可删列表, 受保护统计)。"""
    deletable, kept = [], {}
    targets = EPHEMERAL | MATERIALS if with_materials else EPHEMERAL
    if not ARTIFACTS.exists():
        return deletable, kept
    for path in ARTIFACTS.rglob("*"):
        if not path.is_file():
            continue
        if path.suffix.lower() not in targets:
            continue
        reason = protected(path, refs)
        if reason:
            kept[reason] = kept.get(reason, 0) + path.stat().st_size
            continue
        deletable.append(path)
    return deletable, kept


def scan_build_dirs():
    out = []
    for d in BUILD_DIRS:
        if not d.exists():
            continue
        for path in d.rglob("*"):
            if path.is_file():
                out.append(path)
    return out


def scan_trash(keep_days: int = 7):
    """超过保留期的旧回收站。"""
    out = []
    if not TRASH.exists():
        return out
    cutoff = datetime.now().timestamp() - keep_days * 86400
    for path in TRASH.rglob("*"):
        if path.is_file() and path.stat().st_mtime < cutoff:
            out.append(path)
    return out


def summarize(items, title: str):
    if not items:
        print(f"  {title}: 无")
        return 0
    total = sum(p.stat().st_size for p in items)
    print(f"  {title}: {len(items)} 个文件, {human(total)}")
    biggest = sorted(items, key=lambda p: p.stat().st_size, reverse=True)[:5]
    for p in biggest:
        try:
            rel = p.relative_to(ROOT)
        except ValueError:
            rel = p
        print(f"      {human(p.stat().st_size):>8}  {rel}")
    return total


def device_hint():
    print()
    print("== 手机 /data/local/tmp（只打印，不执行） ==")
    try:
        out = device_client.adb("shell", "du", "-sh", "/data/local/tmp", timeout=30)
        print("  当前占用:", out.strip() or "读取失败")
    except Exception as exc:
        print("  读取失败:", exc)
    print("  清理步骤见 docs/agent-playbook.md §5.1（保留名单 + 命令模板）")


def main() -> int:
    ap = argparse.ArgumentParser(description="工作区中间产物清理（默认 dry-run）")
    ap.add_argument("--apply", action="store_true", help="真的移动文件到 .trash/")
    ap.add_argument("--device", action="store_true", help="同时打印手机临时目录状态")
    ap.add_argument("--materials", action="store_true",
                    help="把素材类（原厂 APK / 大 so / ROM 镜像）也列入候选，慎用")
    ap.add_argument("--trash-days", type=int, default=7, help="回收站保留天数，默认 7")
    args = ap.parse_args()

    refs = load_handoff_refs()
    print(f"HANDOFF 引用登记: {len(refs)} 个文件名")
    print(f"git 工作树保护: {len(WORKTREES)} 个路径")
    print()

    scope = "脚手架 + 素材" if args.materials else "仅脚手架"
    print(f"== artifacts/ 一次性产物（{scope}） ==")
    artifacts_items, kept = scan_artifacts(refs, with_materials=args.materials)
    freed = summarize(artifacts_items, "可清理")
    if kept:
        print("  受保护（跳过）:")
        for reason, size in sorted(kept.items(), key=lambda kv: -kv[1]):
            print(f"      {human(size):>8}  {reason}")

    print()
    print("== 编译产物（可重新生成） ==")
    freed += summarize(scan_build_dirs(), "可清理")

    print()
    print("== .trash 过期项 ==")
    freed += summarize(scan_trash(args.trash_days), f"超过 {args.trash_days} 天的")

    print()
    print(f"合计可释放: {human(freed)}")

    if args.device:
        device_hint()

    if not args.apply:
        print()
        print("这是 dry-run。确认无误后执行：python3 tools/cleanup.py --apply")
        return 0

    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    dest_root = TRASH / stamp
    moved = 0
    for path in artifacts_items + scan_build_dirs():
        try:
            rel = path.relative_to(ROOT)
        except ValueError:
            continue
        dest = dest_root / rel
        try:
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(path), str(dest))
            moved += 1
        except OSError as exc:
            # 单个文件失败不能中断整轮清理，否则后面的回收站过期项也不会删。
            print("跳过 %s：%s" % (rel, exc), file=sys.stderr)

    # 保留期已过的回收站内容真删，否则旧回收站只是被搬进新回收站，空间不回收。
    expired = scan_trash(args.trash_days)
    deleted = deleted_bytes = 0
    for path in expired:
        try:
            size = path.stat().st_size
            path.unlink()
            deleted += 1
            deleted_bytes += size
        except OSError:
            continue
    for directory in sorted((p for p in TRASH.rglob("*") if p.is_dir()),
                            key=lambda p: len(p.parts), reverse=True):
        if directory == dest_root:
            continue
        try:
            directory.rmdir()
        except OSError:
            pass

    print()
    print(f"已移动 {moved} 个文件到 {dest_root}")
    print(f"已永久删除过期回收站 {deleted} 个文件（{human(deleted_bytes)}）")
    print(f"回收站保留期 {args.trash_days} 天；捞回: mv {dest_root}/<相对路径> <原位置>")
    return 0


if __name__ == "__main__":
    sys.exit(main())
