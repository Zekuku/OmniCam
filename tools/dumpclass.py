#!/usr/bin/env python3
"""从 symbols_work/cam_txt 的 baksmali 文本 dump 里摘出某个类的字段与方法清单。

用法:
    tools/dumpclass.py 'Lig/h;'            # 类描述符
    tools/dumpclass.py 'ig.h'              # 也接受点号
    tools/dumpclass.py 'Lig/h;' -v         # 连同方法参数名/ins 信息一起打印 smali 首行
    tools/dumpclass.py 'Lig/h;' -c g       # 只看方法名含 g 的方法体

只读，不修改任何文件。
"""
import os
import re
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "symbols_work", "cam_txt")
CLASS_RE = re.compile(r"^Class #(\d+)\s+-\s*$")
NAME_RE = re.compile(r"^\s+name\s+: '(.*)'$")
TYPE_RE = re.compile(r"^\s+type\s+: '(.*)'$")
DESC_RE = re.compile(r"^\s+Class descriptor\s+: '(.*)'$")
SECTION_RE = re.compile(r"^  (Static fields|Instance fields|Direct methods|Virtual methods)\s+-")


def find_block(desc):
    """返回 (file, start_line, end_line)。"""
    for name in sorted(os.listdir(ROOT), key=lambda n: (len(n), n)):
        path = os.path.join(ROOT, name)
        if not os.path.isfile(path):
            continue
        with open(path, "r", encoding="utf-8", errors="replace") as fh:
            lines = fh.readlines()
        cur = None
        for i, line in enumerate(lines):
            m = CLASS_RE.match(line)
            if m:
                cur = i
                continue
            m = DESC_RE.match(line)
            if m and cur is not None:
                if m.group(1) == desc:
                    end = len(lines)
                    for j in range(i, len(lines)):
                        if CLASS_RE.match(lines[j]):
                            end = j
                            break
                    return path, cur, end
                cur = None
    return None


def main():
    args = [a for a in sys.argv[1:]]
    verbose = "-v" in args
    args = [a for a in args if a != "-v"]
    if not args:
        print(__doc__)
        return 1
    desc = args[0]
    if not desc.startswith("L"):
        desc = "L" + desc.replace(".", "/") + ";"
    found = find_block(desc)
    if not found:
        print("not found: " + desc, file=sys.stderr)
        return 2
    path, start, end = found
    with open(path, "r", encoding="utf-8", errors="replace") as fh:
        lines = fh.readlines()[start:end]
    print("// %s  (file=%s, lines %d-%d)" % (desc, os.path.basename(path), start + 1, end))
    section = None
    cur = None
    for idx, line in enumerate(lines):
        m = SECTION_RE.match(line)
        if m:
            section = m.group(1)
            print("\n## " + section)
            continue
        m = NAME_RE.match(line)
        if m:
            cur = m.group(1)
            continue
        m = TYPE_RE.match(line)
        if m and cur is not None:
            kind = "field" if section and "fields" in section else "method"
            print(("  %s %s : %s" % (kind, cur, m.group(1))))
            cur = None
    return 0


if __name__ == "__main__":
    sys.exit(main())
