#!/usr/bin/env python3
"""tools/ui.py — 一条命令拿到手机当前界面的控件清单和坐标（uiautomator dump）。

为什么不用截图：截图 + 视觉/OCR 又慢又贵，还只能猜坐标。
uiautomator dump 直接给 text / content-desc / resource-id / bounds，
取 bounds 的中点就是可以 input tap 的坐标。

用法：
  tools/ui.py                       # 列出可点控件 + 中心坐标（约 2 秒）
  tools/ui.py --grep 快门            # 关键字过滤（text/desc/id，忽略大小写）
  tools/ui.py --clickable           # 只看能点的
  tools/ui.py --tap 快门             # 唯一匹配才点它（要持相机租约，走 phone.sh）
  tools/ui.py --json                # 机器可读
  tools/ui.py --save artifacts/x.xml # 顺手留一份 XML 当证据

只读：dump 本身不改手机状态。--tap 的点击走 tools/phone.sh adb，租约规则照旧。
"""
import argparse
import json
import os
import re
import sys
import time
import xml.etree.ElementTree as ET

import device_client as device

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PHONE = os.path.join(ROOT, "tools", "phone.sh")
CAMERA = os.environ.get("OMNICAM_CAMERA", "com.oplus.camera")


def adb(*args, timeout=30, check=False):
    """只经统一客户端；危险命令在接触 ADB 前由网关拒绝。"""
    try:
        return device.adb(*args, timeout=timeout, check=check)
    except RuntimeError as exc:
        sys.exit(str(exc))


def dump_xml(compressed=False, retries=3, remote=None):
    # 一条 adb 往返做完 dump + cat + 删：实测 5.2s → 2.3s（adb.exe 过 WSL 时每次往返都要几百毫秒）
    remote = remote or "/sdcard/omnicam_ui_%d.xml" % os.getpid()
    last = ""
    xml = ""
    try:
        for attempt in range(retries):
            adb("shell", "rm", "-f", remote, timeout=20)
            dump_args = ["shell", "uiautomator", "dump"]
            if compressed:
                dump_args.append("--compressed")
            adb(*dump_args, remote, timeout=40)
            xml = adb("shell", "cat", remote, timeout=40)
            adb("shell", "rm", "-f", remote, timeout=20)
            if "<?xml" in xml:
                break
            last = xml.strip()[:200]
            # 界面还在动（动画/预览刷新）时会报 could not get idle state：等一下重试
            time.sleep(0.6 * (attempt + 1))
    finally:
        # 超时/异常/重试耗尽都不能把 /sdcard 临时 XML 留在手机上。
        try:
            device.adb("shell", "rm", "-f", remote, timeout=20)
        except (RuntimeError, OSError):
            pass
    if "<?xml" not in xml:
        sys.exit(
            "取不到界面 XML（%s）。常见原因：\n"
            "  - 界面动画没停（等预览稳定再试，或加 --compressed）\n"
            "  - 屏幕锁着/黑屏（先解锁）\n"
            "  - 无障碍服务被占用（过几秒重试）" % (last or "空输出")
        )
    return xml


def parse_bounds(s):
    nums = re.findall(r"-?\d+", s or "")
    if len(nums) < 4:
        return None
    x1, y1, x2, y2 = (int(v) for v in nums[:4])
    if x2 <= x1 or y2 <= y1:
        return None
    return [x1, y1, x2, y2]


def walk(node, depth=0, parent=None, out=None):
    out = out if out is not None else []
    attrs = node.attrib
    b = parse_bounds(attrs.get("bounds", ""))
    rec = {
        "depth": depth,
        "cls": (attrs.get("class") or "").rsplit(".", 1)[-1] or attrs.get("class", ""),
        "text": attrs.get("text", ""),
        "desc": attrs.get("content-desc", ""),
        "id": (attrs.get("resource-id") or "").split("/")[-1],
        "pkg": attrs.get("package", ""),
        "clickable": attrs.get("clickable") == "true",
        "scrollable": attrs.get("scrollable") == "true",
        "checkable": attrs.get("checkable") == "true",
        "checked": attrs.get("checked") == "true",
        "selected": attrs.get("selected") == "true",
        "enabled": attrs.get("enabled") == "true",
        "bounds": b,
        "parent": parent,
    }
    if b:
        rec["center"] = [(b[0] + b[2]) // 2, (b[1] + b[3]) // 2]
    out.append(rec)  # 先父后子，读起来就是界面的层级顺序
    rec["children"] = [walk(c, depth + 1, rec, out) for c in node]
    return rec


def is_meaningful(r):
    if r["text"] or r["desc"] or r["id"]:
        return True
    return r["clickable"] or r["scrollable"] or r["checkable"] or r["selected"] or r["checked"]


def label_of(r):
    bits = []
    if r["desc"]:
        bits.append("desc=%s" % r["desc"])
    if r["text"]:
        bits.append("text=%s" % r["text"])
    return "  ".join(bits)


def flags_of(r):
    f = []
    if r["clickable"]:
        f.append("click")
    if r["scrollable"]:
        f.append("scroll")
    if r["checked"]:
        f.append("checked")
    if r["selected"]:
        f.append("selected")
    if not r["enabled"]:
        f.append("disabled")
    return ("[" + ",".join(f) + "]") if f else ""


def clickable_target(r):
    """匹配到的节点未必 clickable（文字在可点容器里），往上找第一个能点且带坐标的。

    可点容器在 uiautomator 里常见 [0,0][0,0]（bounds 无效时 parse_bounds 返回 None），
    直接取它的 center 会 KeyError 把整步流程打断；这种祖先跳过，继续往上找。
    """
    cur = r
    while cur is not None:
        if cur["clickable"] and cur.get("center"):
            return cur
        cur = cur.get("parent")
    return r if r.get("center") else None


def main():
    ap = argparse.ArgumentParser(
        description="用 uiautomator dump 取当前界面控件与坐标（比截图 OCR 快）",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="示例：tools/ui.py --grep 快门 ; tools/ui.py --clickable ; tools/ui.py --tap 设置",
    )
    ap.add_argument("--grep", "-g", help="按 text/content-desc/resource-id 过滤（不区分大小写）")
    ap.add_argument("--clickable", "-c", action="store_true", help="只看可点控件")
    ap.add_argument("--all", "-a", action="store_true", help="连没有名字的容器也列出来")
    ap.add_argument("--json", action="store_true", help="输出 JSON")
    ap.add_argument("--limit", type=int, default=80, help="最多打印多少行（默认 80）")
    ap.add_argument("--compressed", action="store_true", help="dump --compressed（更小，可能少节点）")
    ap.add_argument("--save", help="把原始 XML 存到本地路径（当证据用）")
    ap.add_argument("--tap", metavar="QUERY", help="唯一匹配就点它的中心（要持相机租约）")
    ap.add_argument("--timeout", type=int, default=40, help="单条 adb 超时秒数")
    args = ap.parse_args()

    t0 = time.time()
    xml = dump_xml(compressed=args.compressed)
    try:
        root = ET.fromstring(xml)
    except ET.ParseError as e:
        sys.exit("XML 解析失败：%s" % e)

    if args.save:
        os.makedirs(os.path.dirname(os.path.abspath(args.save)) or ".", exist_ok=True)
        with open(args.save, "w", encoding="utf-8") as fh:
            fh.write(xml)
        print("XML 已存：%s" % args.save)

    flat = []
    walk(root, out=flat)
    # 去重：同一 id/desc/text/bounds 的重复节点只留一个
    seen, uniq = set(), []
    for r in flat:
        key = (r["id"], r["text"], r["desc"], tuple(r["bounds"] or []))
        if key in seen:
            continue
        seen.add(key)
        uniq.append(r)

    rows = [r for r in uniq if (args.all or is_meaningful(r))]
    if args.clickable:
        rows = [r for r in rows if r["clickable"]]
    if args.grep:
        p = args.grep.lower()
        rows = [r for r in rows if p in (r["text"] + " " + r["desc"] + " " + r["id"]).lower()]
    rows = [r for r in rows if r["bounds"] is not None]

    if args.tap:
        q = args.tap.lower()
        hits = [r for r in (uniq if args.all else [x for x in uniq if is_meaningful(x)])
                if q in (r["text"] + " " + r["desc"] + " " + r["id"]).lower() and r["bounds"]]
        if not hits:
            sys.exit("没有匹配 %r 的控件；先 tools/ui.py --grep %s 看看有什么" % (args.tap, args.tap))
        if len(hits) > 1:
            print("匹配到 %d 个，不点（避免点错）：" % len(hits))
            for i, r in enumerate(hits):
                b = r["bounds"]
                print("  %d) %-18s [%d,%d][%d,%d]  %s  %s"
                      % (i + 1, r["cls"], b[0], b[1], b[2], b[3], r["id"], label_of(r)))
            print("换一个更唯一的关键字，或直接用 tools/phone.sh adb shell input tap X Y")
            sys.exit(2)
        target = clickable_target(hits[0])
        if target is None:
            sys.exit("匹配到的控件没有可用坐标（界面还在动？再试一次，或换关键字）")
        x, y = target["center"]
        print("点按 %s %s 中心 (%d,%d)（来自 %r）" % (target["cls"], target["bounds"], x, y, args.tap))
        out = adb("shell", "input", "tap", str(x), str(y), timeout=args.timeout, check=True)
        if out.strip():
            print(out.strip())
        return 0

    if args.json:
        print(json.dumps([{k: v for k, v in r.items() if k not in ("parent", "children")} for r in rows],
                         ensure_ascii=False, indent=1))
        return 0

    pkgs = sorted({r["pkg"] for r in uniq if r["pkg"]})
    screen = max((r["bounds"] for r in uniq if r["bounds"]),
                 key=lambda b: (b[2] - b[0]) * (b[3] - b[1]), default=None)
    size = "%dx%d" % (screen[2] - screen[0], screen[3] - screen[1]) if screen else "?"
    print("package=%s  rotation=%s  屏幕=%s  节点 %d/%d  用时 %.1fs"
          % (",".join(pkgs) or "?", root.attrib.get("rotation", "?"), size, len(rows), len(uniq), time.time() - t0))
    if pkgs and CAMERA not in pkgs and not args.all:
        print("提示：当前前台不是 %s（dump 到的是别的界面），确认相机是否在前台。" % CAMERA)

    shown = rows[: args.limit]
    base = min((r["depth"] for r in shown), default=0)  # 缩进按层级差，顶层不缩进
    print("%3s  %-24s %-13s %-22s %-30s %s" % ("#", "class", "center", "bounds", "resource-id", "text/desc & flags"))
    for i, r in enumerate(shown):
        ind = "  " * max(0, min(r["depth"] - base, 5))
        x, y = r["center"]
        print("%3d  %-24s (%4d,%4d)  %-22s %-30s %s %s"
              % (i, ind + r["cls"][:22], x, y,
                 "[%d,%d][%d,%d]" % tuple(r["bounds"]),
                 r["id"][:30], label_of(r), flags_of(r)))
    if not shown:
        print("没有匹配的控件（去掉 --grep/--clickable 看看全部；或加 --all）")
    if len(rows) > len(shown):
        print("... 还有 %d 个节点没显示（--limit 调整）" % (len(rows) - len(shown)))
    if shown:
        print("\n点按：tools/ui.py --tap \"<唯一关键字>\"  或  tools/phone.sh adb shell input tap X Y")
    return 0


if __name__ == "__main__":
    sys.exit(main())
