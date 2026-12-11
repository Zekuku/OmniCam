#!/usr/bin/env python3
"""tools/uiflow.py — 一次调用跑完一串界面操作，省掉"每步一次模型往返"。

为什么有它：tools/ui.py 一次只干一件事（dump / tap），模型每做一步就要回一轮。
真实瓶颈不是 adb 慢，是"模型往返 + 每步都重新 dump"。
uiflow 把一串步骤塞进一个进程：只在需要时 dump，失败自动带现场诊断。

读界面仍然走 uiautomator（不截图、不 OCR）；坐标来自 bounds 中点，不靠猜。

子命令：
  fg                                前台包名（约 0.2s，最便宜的探针）
  snapshot [--json] [--limit N]     当前界面控件表（约 2.3s）
  wait <query> [--gone] [--timeout N] [--interval S]
  pkg <关键字>                       应用名/包名关键字 → 完整包名
  run --steps "..." [--dry-run] [--timeout N] [--steps-file F]
  type <文本> [--enter]              输入文本（仅 ASCII；中文改用点进菜单，或交 Zeku 手输）

步骤语法（用 ; 或换行分隔）：
  wait:<query>            等它出现（默认 15s，超时中止）
  waitgone:<query>        等它消失
  tap:<query>             唯一匹配才点（多匹配/没匹配都中止，并打印候选）
  tapx:<x>,<y>            直接点坐标（只在刚 dump 过、确认过坐标时用）
  longtap:<query>         长按 800ms
  swipe:<x1>,<y1>,<x2>,<y2>[,<ms>]
  key:<back|home|enter|...>
  sleep:<秒>
  text:<ASCII>            input text（空格自动转 %s）
  shot:<本地路径>         截图（走 phone.sh shot，自动借还租约）
  assert:<query>          断言存在（不等）
  assertpkg:<包名>        断言前台包名

退出码：0 全成功；2 查询歧义/未命中；3 等待超时；4 adb 失败。
只读的子命令（fg/snapshot/wait/pkg）不需要租约；tap/swipe/key/shot 走 phone.sh，规则照旧。

示例：
  tools/uiflow.py fg
  tools/uiflow.py run --steps "tap:设置;wait:网络与互联网;shot:artifacts/x.png;key:back"
  tools/uiflow.py run --steps "tap:更多;wait:专业;tap:专业" --dry-run
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ui  # noqa: E402  复用 ui.py 的 adb/dump/解析（单一真源）

ROOT = ui.ROOT
PHONE = ui.PHONE
CAMERA = ui.CAMERA


# ---------- 基础 ----------

def crawl(compressed=False):
    """取一次界面：返回 (root, 全部有 bounds 的节点)。"""
    xml = ui.dump_xml(compressed=compressed)
    try:
        root = ET.fromstring(xml)
    except ET.ParseError as e:
        sys.exit("XML 解析失败：%s" % e)
    flat = []
    ui.walk(root, out=flat)
    return root, [r for r in flat if r["bounds"]]


def matches(rows, q):
    ql = q.lower()
    return [r for r in rows if ql in (r["text"] + " " + r["desc"] + " " + r["id"]).lower()]


def describe(r):
    b = r["bounds"]
    lab = " ".join(x for x in (r["text"], r["desc"], r["id"]) if x)
    return "%-20s [%d,%d][%d,%d] %s" % (r["cls"][:20], b[0], b[1], b[2], b[3], lab[:60])


def fg_package():
    # 注意：这条链路上 grep -m1 会触发 "Broken pipe"（toybox grep 提前退出），所以不带 -m1
    for cmd, marker in (("dumpsys window", "mCurrentFocus"),
                        ("dumpsys activity activities", "topResumedActivity")):
        out = ui.adb("shell", cmd, timeout=20)
        out = "\n".join(line for line in out.splitlines() if marker in line)
        m = re.search(r"\b([a-z][a-z0-9_]*(?:\.[a-z0-9_]+)+)/", out)
        if m:
            return m.group(1)
    return ""


def resolve_unique(rows, q, allow_ambiguous=False):
    """唯一匹配 → 可点祖先；否则打印候选并返回 None。"""
    hits = [r for r in matches(rows, q) if ui.is_meaningful(r)]
    if not hits:
        hits = matches(rows, q)  # 退而求其次
    if not hits:
        return None, "no-match"
    if len(hits) > 1:
        if allow_ambiguous:
            return hits[0], "ambiguous-first"
        return None, "ambiguous"
    return ui.clickable_target(hits[0]), "ok"


def parse_ints(arg, count, name):
    """把 "1,2,3" 解析成至少 count 个整数；写错就返回 None，别抛 traceback。"""
    try:
        nums = [int(v) for v in arg.replace(" ", "").split(",") if v]
    except ValueError:
        return None
    return nums if len(nums) >= count else None


def print_candidates(rows, q, limit=6):
    for r in [x for x in matches(rows, q) if ui.is_meaningful(x)][:limit]:
        print("      - " + describe(r), file=sys.stderr)


# ---------- 动作 ----------

def do_tap(rows, q):
    target, why = resolve_unique(rows, q)
    if target is None:
        print("      %s：%r" % ("没找到" if why == "no-match" else "匹配到多个，不敢点", q), file=sys.stderr)
        print_candidates(rows, q)
        return False, why
    if not target.get("center"):
        print("      %r 没有可用坐标（界面还在动？）" % q, file=sys.stderr)
        return False, "no-bounds"
    x, y = target["center"]
    ui.adb("shell", "input", "tap", str(x), str(y), timeout=30, check=True)
    return True, "(%d,%d)" % (x, y)


def do_wait(q, gone=False, timeout=15.0, interval=0.4):
    t_end = time.time() + timeout
    last = ""
    while True:
        rows = crawl()[1]
        hit = bool([r for r in matches(rows, q) if ui.is_meaningful(r)] or matches(rows, q))
        if hit != gone:
            return True, "gone" if gone else "found"
        last = "在" if hit else "不在"
        if time.time() >= t_end:
            print("      超时 %.0fs：%r 始终%s" % (timeout, q, last), file=sys.stderr)
            print_candidates(rows, q)
            return False, "timeout"
        time.sleep(interval)


# ---------- 子命令 ----------

def cmd_fg(_args):
    pkg = fg_package()
    print(pkg or "?")
    return 0 if pkg else 4


def cmd_snapshot(args):
    root, rows = crawl(compressed=args.compressed)
    rows = [r for r in rows if args.all or ui.is_meaningful(r)]
    if args.grep:
        q = args.grep.lower()
        rows = [r for r in rows if q in (r["text"] + " " + r["desc"] + " " + r["id"]).lower()]
    if args.json:
        print(json.dumps([{k: v for k, v in r.items() if k not in ("parent", "children")}
                          for r in rows[: args.limit]], ensure_ascii=False))
        return 0
    print("rotation=%s  节点 %d" % (root.attrib.get("rotation", "?"), len(rows)))
    for r in rows[: args.limit]:
        x, y = r["center"]
        print("(%4d,%4d)  %s%s" % (x, y, describe(r), "  [click]" if r["clickable"] else ""))
    if len(rows) > args.limit:
        print("... 还有 %d 个（--limit 调整）" % (len(rows) - args.limit))
    return 0


def cmd_wait(args):
    ok, why = do_wait(args.query, gone=args.gone, timeout=args.timeout, interval=args.interval)
    print("%s %r %s" % ("✓" if ok else "✗", args.query, why))
    return 0 if ok else (3 if why == "timeout" else 2)


def cmd_pkg(args):
    kw = args.keyword.lower()
    out = ui.adb("shell", "pm list packages", timeout=30)
    allpkgs = [ln.split(":", 1)[1].strip() for ln in out.splitlines() if ln.startswith("package:")]
    exact = [p for p in allpkgs if p.lower() == kw]
    fuzzy = [p for p in allpkgs if kw in p.lower()]
    hits = exact or fuzzy
    if not hits:
        print("没找到包含 %r 的包" % args.keyword, file=sys.stderr)
        return 2
    for p in hits[:20]:
        print(p)
    if len(hits) > 1:
        print("（%d 个匹配，用更长的关键字收窄）" % len(hits), file=sys.stderr)
    return 0


def cmd_type(args):
    text = args.text
    if any(ord(c) > 127 for c in text):
        print("input text 只能输 ASCII，中文输不进去。\n"
              "  这个项目的界面操作基本不需要打字：优先改成「点进菜单」。\n"
              "  真要输中文：让 Zeku 手动输一次（AGENTS.md §7.2）。", file=sys.stderr)
        return 2
    ui.adb("shell", "input", "text", text.replace(" ", "%s"), timeout=30, check=True)
    if args.enter:
        ui.adb("shell", "input", "keyevent", "66", timeout=20, check=True)
    print("✓ 输入 %r" % text)
    return 0


def run_steps(steps, timeout=15.0, dry_run=False, interval=0.4):
    trace = []
    rows = None
    for idx, raw in enumerate(steps, 1):
        raw = raw.strip()
        if not raw:
            continue
        name, _, arg = raw.partition(":")
        name, arg = name.strip().lower(), arg.strip()
        t0 = time.time()
        ok, detail = True, ""

        if name == "tap":
            rows = rows or crawl()[1]
            ok, detail = (True, "dry-run") if dry_run else do_tap(rows, arg)
            rows = None  # 点完界面可能变，下次重新取
        elif name == "tapx":
            nums = parse_ints(arg, 2, "tapx")
            if nums is None:
                ok, detail = False, "tapx 需要 x,y 两个整数"
            else:
                x, y = nums[:2]
                if dry_run:
                    detail = "dry-run"
                else:
                    ui.adb("shell", "input", "tap", str(x), str(y), timeout=30, check=True)
                    detail = "(%d,%d)" % (x, y)
            rows = None
        elif name == "longtap":
            rows = rows or crawl()[1]
            target, why = resolve_unique(rows, arg)
            if target is None:
                print_candidates(rows, arg)
                ok, detail = False, why
            elif not target.get("center"):
                ok, detail = False, "no-bounds"
            else:
                x, y = target["center"]
                if dry_run:
                    detail = "dry-run"
                else:
                    ui.adb("shell", "input", "swipe", str(x), str(y), str(x), str(y), "800", timeout=30, check=True)
                    detail = "(%d,%d) 800ms" % (x, y)
            rows = None
        elif name == "swipe":
            nums = parse_ints(arg, 4, "swipe")
            if nums is None:
                ok, detail = False, "swipe 需要 x1,y1,x2,y2[,ms]"
            else:
                x1, y1, x2, y2 = nums[:4]
                ms = nums[4] if len(nums) > 4 else 300
                if dry_run:
                    detail = "dry-run"
                else:
                    ui.adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms), timeout=30, check=True)
                    detail = "%d,%d→%d,%d %dms" % (x1, y1, x2, y2, ms)
            rows = None
        elif name == "key":
            k = arg.lower()
            code = {"back": "4", "home": "3", "enter": "66", "menu": "82",
                    "appswitch": "187", "power": "26", "volumeup": "24", "volumedown": "25"}.get(k, k)
            if dry_run:
                detail = "dry-run"
            else:
                ui.adb("shell", "input", "keyevent", code, timeout=20, check=True)
                detail = k
            rows = None
        elif name == "sleep":
            try:
                s = max(0.0, float(arg or 1))
            except ValueError:
                ok, detail = False, "sleep 需要秒数"
            else:
                if not dry_run:
                    time.sleep(s)
                detail = "%ss" % s
        elif name == "text":
            if dry_run:
                detail = "dry-run"
            else:
                if any(ord(c) > 127 for c in arg):
                    ok, detail = False, "非 ASCII 不可输：改成点进菜单，或交 Zeku 手输"
                else:
                    ui.adb("shell", "input", "text", arg.replace(" ", "%s"), timeout=30, check=True)
                    detail = repr(arg)
        elif name == "shot":
            if dry_run:
                detail = "dry-run"
            else:
                subprocess.run([PHONE, "shot", arg, "--purpose", "uiflow 取证"],
                               cwd=ROOT, capture_output=True, text=True, timeout=120)
                detail = arg
        elif name == "wait":
            ok, detail = do_wait(arg, timeout=timeout, interval=interval)
            rows = None
        elif name == "waitgone":
            ok, detail = do_wait(arg, gone=True, timeout=timeout, interval=interval)
            rows = None
        elif name == "assert":
            rows = rows or crawl()[1]
            ok = bool([r for r in matches(rows, arg) if ui.is_meaningful(r)] or matches(rows, arg))
            detail = "在" if ok else "不在"
            if not ok:
                print_candidates(rows, arg)
        elif name == "assertpkg":
            cur = fg_package()
            ok = cur == arg
            detail = cur or "?"
        else:
            ok, detail = False, "未知步骤 %r" % name

        ms = int((time.time() - t0) * 1000)
        trace.append((idx, raw, ok, detail, ms))
        print("%s %2d) %-28s %5dms  %s" % ("✓" if ok else "✗", idx, raw[:28], ms, detail))
        if not ok:
            sys.stdout.flush()  # 先让 trace 落屏，再打诊断，避免 stderr 抢在 stdout 前面
            print("—— 第 %d 步失败，下面是失败时的界面（前 12 个有名字的控件）——" % idx, file=sys.stderr)
            try:
                _, rr = crawl()
                for r in [x for x in rr if ui.is_meaningful(x)][:12]:
                    print("      " + describe(r), file=sys.stderr)
            except SystemExit:
                print("      （取不到界面）", file=sys.stderr)
            return 2 if detail in ("ambiguous", "no-match") else (3 if detail == "timeout" else 4)
    ok_n = sum(1 for t in trace if t[2])
    print("—— %d/%d 步成功，总 %.1fs ——" % (ok_n, len(trace), sum(t[4] for t in trace) / 1000.0))
    return 0 if ok_n == len(trace) else 4


def cmd_run(args):
    if args.steps_file:
        with open(args.steps_file, encoding="utf-8") as fh:
            raw = fh.read()
    else:
        raw = args.steps or ""
    steps = [s for s in re.split(r"[\n;]+", raw) if s.strip()]
    if not steps:
        print("没有步骤：--steps \"tap:设置;wait:网络\" 或 --steps-file flow.txt", file=sys.stderr)
        return 2
    return run_steps(steps, timeout=args.timeout, dry_run=args.dry_run, interval=args.interval)


def main():
    ap = argparse.ArgumentParser(description="一次调用跑完一串界面操作（uiautomator + adb input）",
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("fg", help="前台包名（最便宜的探针）")
    p.set_defaults(func=cmd_fg)

    p = sub.add_parser("snapshot", help="当前界面控件表")
    p.add_argument("--json", action="store_true")
    p.add_argument("--all", action="store_true")
    p.add_argument("--grep", "-g")
    p.add_argument("--limit", type=int, default=40)
    p.add_argument("--compressed", action="store_true")
    p.set_defaults(func=cmd_snapshot)

    p = sub.add_parser("wait", help="等控件出现/消失")
    p.add_argument("query")
    p.add_argument("--gone", action="store_true")
    p.add_argument("--timeout", type=float, default=15)
    p.add_argument("--interval", type=float, default=0.4)
    p.set_defaults(func=cmd_wait)

    p = sub.add_parser("pkg", help="包名关键字 → 完整包名")
    p.add_argument("keyword")
    p.set_defaults(func=cmd_pkg)

    p = sub.add_parser("type", help="输入文本")
    p.add_argument("text")
    p.add_argument("--enter", action="store_true")
    p.set_defaults(func=cmd_type)

    p = sub.add_parser("run", help="批量执行步骤")
    p.add_argument("--steps")
    p.add_argument("--steps-file")
    p.add_argument("--timeout", type=float, default=15)
    p.add_argument("--interval", type=float, default=0.4)
    p.add_argument("--dry-run", action="store_true")
    p.set_defaults(func=cmd_run)

    args = ap.parse_args()
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
