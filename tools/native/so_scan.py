#!/usr/bin/env python3
"""AArch64 .so 上下文扫描：把一段函数反汇编出来，并给每个 bl 标注
「参数寄存器里现在指向哪个字符串 / 哪个全局对象」，顺带解析 PLT 到导入符号。

依赖：python3 + capstone（pip3 install --user capstone）。

用法：
    python3 tools/native/so_scan.py callmap  libAlgoProcess.so 0x322820 0x325df0
    python3 tools/native/so_scan.py line     libAlgoProcess.so 0x325830 0x325880
    python3 tools/native/so_scan.py plt      libAlgoProcess.so 0x6c9ef8
    python3 tools/native/so_scan.py refs     libAlgoProcess.so 0x322820 0x325df0 0xa6dba 0xa9e7a

说明：
  * 这些 .so 的 vaddr 与文件偏移相同（readelf 已确认）；
  * callmap 只跟踪 adrp+add / adrp+ldr / mov 的立即数传播，不做数据流求解，
    对「字符串常量作为参数」这种模式足够；
  * 字符串按 NUL 结尾截断，超过 64 字节只显示前 64。
"""
import struct
import subprocess
import sys

try:
    from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
    from capstone.arm64 import ARM64_OP_IMM, ARM64_OP_MEM, ARM64_OP_REG
except ImportError:  # pragma: no cover
    sys.exit("需要 capstone：pip3 install --user capstone")


def parse_sections(path):
    out = subprocess.run(["readelf", "-SW", path], capture_output=True, text=True).stdout
    table = {}
    for line in out.splitlines():
        if not line.strip().startswith("["):
            continue
        s = line.replace("[", " ").replace("]", " ")
        p = s.split()
        if len(p) < 6:
            continue
        try:
            table[p[1]] = (int(p[3], 16), int(p[4], 16), int(p[5], 16))
        except (ValueError, IndexError):
            continue
    return table


def parse_symbols(path):
    rows = []
    for args in (["nm", "-D", "--defined-only", path], ["nm", "--defined-only", path]):
        out = subprocess.run(args, capture_output=True, text=True).stdout
        for line in out.splitlines():
            p = line.split()
            if len(p) < 3:
                continue
            try:
                rows.append((int(p[0], 16), p[2]))
            except ValueError:
                pass
        if rows:
            break
    rows.sort()
    return rows


def name_at(rows, addr, window=0x4000):
    import bisect
    adds = [r[0] for r in rows]
    i = bisect.bisect_right(adds, addr) - 1
    if i >= 0 and addr - adds[i] < window:
        return rows[i][1]
    return None


def build_plt_map(path, data, sec):
    """PLT 桩 -> 导入符号名。桩布局：adrp x16; ldr x17,[x16,#imm]; add x16; br x17 (16B)，
    或带 BTI 的首桩。用 .rela.plt 反查 GOT 地址。"""
    got2name = {}
    if ".rela.plt" in sec and ".dynsym" in sec and ".dynstr" in sec:
        dynsym_off, _, dynsym_size = sec[".dynsym"]
        dynstr_off, _, _ = sec[".dynstr"]
        rela_off, _, rela_size = sec[".rela.plt"]

        def symname(i):
            st_name = struct.unpack_from("<I", data, dynsym_off + i * 24)[0]
            end = data.find(b"\0", dynstr_off + st_name)
            return data[dynstr_off + st_name:end].decode("latin1")

        for k in range(rela_size // 24):
            r_off, r_info, _ = struct.unpack_from("<QQq", data, rela_off + k * 24)
            got2name[r_off] = symname(r_info >> 32)

    res = {}
    if ".plt" not in sec:
        return res
    plt_off, _, plt_size = sec[".plt"]
    a = plt_off
    while a < plt_off + plt_size - 16:
        w0, w1, w2, w3 = struct.unpack_from("<IIII", data, a)
        if ((w0 & 0x9F000000) == 0x90000000 and (w1 & 0xFFC00000) == 0xF9400000
                and (w2 & 0xFFC00000) == 0x91000000 and (w3 & 0xFFFFFC1F) == 0xD61F0000):
            rd = w0 & 0x1F
            if ((w1 >> 5) & 0x1F) == rd and ((w2 >> 5) & 0x1F) == rd and (w2 & 0x1F) == rd:
                immlo, immhi = (w0 >> 29) & 3, (w0 >> 5) & 0x7FFFF
                imm = (immhi << 2) | immlo
                if imm & (1 << 20):
                    imm -= 1 << 21
                got = (a & ~0xFFF) + (imm << 12) + ((w1 >> 10) & 0xFFF) * 8
                res[a] = got2name.get(got)
            a += 16
        else:
            a += 4
    return res


def cstr(data, addr, limit=64):
    if not (0 <= addr < len(data)):
        return None
    end = data.find(b"\0", addr, addr + limit)
    if end < 0:
        end = addr + limit
    raw = data[addr:end]
    if not raw:
        return "''"
    try:
        s = raw.decode("utf-8")
    except UnicodeDecodeError:
        return None
    if not all(32 <= ord(c) < 127 for c in s):
        return None
    return '"%s"' % s


def disasm(data, sec, start, stop):
    md = Cs(CS_ARCH_ARM64, CS_MODE_ARM)
    md.detail = True
    return list(md.disasm(data[start:stop], start))


def load_range(path, sec, start, stop):
    data = open(path, "rb").read()
    return data, data[start:stop]


def cmd_plt(path, addr):
    data = open(path, "rb").read()
    sec = parse_sections(path)
    m = build_plt_map(path, data, sec)
    print(m.get(int(addr, 0), "未找到该 PLT 桩"))


def cmd_line(path, start, stop):
    data = open(path, "rb").read()
    sec = parse_sections(path)
    rows = parse_symbols(path)
    plt = build_plt_map(path, data, sec)
    start, stop = int(start, 0), int(stop, 0)
    state = {}
    for insn in disasm(data, sec, start, stop):
        extra = ""
        m, ops = insn.mnemonic, insn.operands
        if m == "adrp" and len(ops) == 2 and ops[1].type == ARM64_OP_IMM:
            state[ops[0].reg] = ops[1].imm
        elif m == "add" and len(ops) == 3 and ops[1].type == ARM64_OP_REG and ops[2].type == ARM64_OP_IMM:
            base = state.get(ops[1].reg)
            if base is not None:
                state[ops[0].reg] = base + ops[2].imm
        elif m == "mov" and len(ops) == 2 and ops[1].type == ARM64_OP_REG:
            if ops[1].reg in state:
                state[ops[0].reg] = state[ops[1].reg]
        elif m == "bl" and ops and ops[0].type == ARM64_OP_IMM:
            tgt = ops[0].imm
            nm = plt.get(tgt) or name_at(rows, tgt)
            extra = "   -> %s" % (nm or hex(tgt))
            args = []
            for r in ("x0", "x1", "x2", "x3", "x4", "x5"):
                reg = getattr(__import__("capstone.arm64", fromlist=["ARM64_REG_X0"]), "ARM64_REG_" + r.upper())
                a = state.get(reg)
                if a is None:
                    continue
                s = cstr(data, a)
                args.append("%s=%s" % (r, s if s else "0x%x" % a))
            if args:
                extra += "   [" + " ".join(args) + "]"
        print("0x%x  %-8s %-32s%s" % (insn.address, m, insn.op_str, extra))


def cmd_callmap(path, start, stop):
    """只打印 bl/cbz/cbnz/b.cond 后的调用，带参数里的字符串。"""
    data = open(path, "rb").read()
    sec = parse_sections(path)
    rows = parse_symbols(path)
    plt = build_plt_map(path, data, sec)
    start, stop = int(start, 0), int(stop, 0)
    state = {}
    for insn in disasm(data, sec, start, stop):
        m, ops = insn.mnemonic, insn.operands
        if m == "adrp" and len(ops) == 2 and ops[1].type == ARM64_OP_IMM:
            state[ops[0].reg] = ops[1].imm
        elif m == "add" and len(ops) == 3 and ops[1].type == ARM64_OP_REG and ops[2].type == ARM64_OP_IMM:
            base = state.get(ops[1].reg)
            if base is not None:
                state[ops[0].reg] = base + ops[2].imm
        elif m == "mov" and len(ops) == 2 and ops[1].type == ARM64_OP_REG and ops[1].reg in state:
            state[ops[0].reg] = state[ops[1].reg]
        elif m in ("bl", "b") and ops and ops[0].type == ARM64_OP_IMM:
            tgt = ops[0].imm
            nm = plt.get(tgt) or name_at(rows, tgt) or ("0x%x" % tgt)
            args = []
            for i, r in enumerate(("x0", "x1", "x2", "x3", "x4", "x5")):
                reg = getattr(__import__("capstone.arm64", fromlist=["ARM64_REG_X0"]), "ARM64_REG_X" + r[1:])
                a = state.get(reg)
                if a is None:
                    continue
                s = cstr(data, a)
                args.append("%s=%s" % (r, s if s else "0x%x" % a))
            print("0x%-8x %-60s%s" % (insn.address, nm, ("  [" + " ".join(args) + "]") if args else ""))


def cmd_refs(path, start, stop, *targets):
    data = open(path, "rb").read()
    sec = parse_sections(path)
    tset = {int(t, 0) for t in targets}
    start, stop = int(start, 0), int(stop, 0)
    state = {}
    for insn in disasm(data, sec, start, stop):
        m, ops = insn.mnemonic, insn.operands
        if m == "adrp" and len(ops) == 2 and ops[1].type == ARM64_OP_IMM:
            state[ops[0].reg] = ops[1].imm
        elif m == "add" and len(ops) == 3 and ops[1].type == ARM64_OP_REG and ops[2].type == ARM64_OP_IMM:
            base = state.get(ops[1].reg)
            if base is not None:
                v = base + ops[2].imm
                state[ops[0].reg] = v
                if v in tset:
                    print("0x%-8x %-8s %-28s  hits 0x%x" % (insn.address, m, insn.op_str, v))


def cmd_callers(path, pattern):
    """按符号名（子串）找调用点。内部调用都走 PLT，所以先把 PLT 桩映射成符号名。"""
    import bisect
    data = open(path, "rb").read()
    sec = parse_sections(path)
    rows = parse_symbols(path)
    plt = build_plt_map(path, data, sec)
    ta, to, ts = sec[".text"]
    adds = [r[0] for r in rows]

    def caller_of(pc):
        i = bisect.bisect_right(adds, pc) - 1
        return rows[i][1] if i >= 0 else "?"

    found = {}
    for off in range(0, ts - 3, 4):
        w = struct.unpack_from("<I", data, to + off)[0]
        if (w & 0xFC000000) != 0x94000000:  # bl
            continue
        imm = w & 0x3FFFFFF
        if imm & (1 << 25):
            imm -= 1 << 26
        pc = ta + off
        tgt = pc + imm * 4
        name = plt.get(tgt)
        if not name or pattern not in name:
            continue
        found.setdefault(name, []).append((pc, caller_of(pc)))
    for name, hits in sorted(found.items(), key=lambda kv: -len(kv[1])):
        print("== %s : %d 处" % (name, len(hits)))
        seen = set()
        for pc, fn in hits:
            if fn in seen:
                continue
            seen.add(fn)
            print("   0x%-8x in %s" % (pc, fn))


def main(argv):
    if len(argv) < 3:
        print(__doc__)
        return 1
    cmd = argv[1]
    if cmd == "plt":
        cmd_plt(argv[2], argv[3])
    elif cmd == "callers":
        cmd_callers(argv[2], argv[3])
    elif cmd == "line":
        cmd_line(argv[2], argv[3], argv[4])
    elif cmd == "callmap":
        cmd_callmap(argv[2], argv[3], argv[4])
    elif cmd == "refs":
        cmd_refs(argv[2], argv[3], argv[4], *argv[5:])
    else:
        print(__doc__)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
