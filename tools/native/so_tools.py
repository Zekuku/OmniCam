#!/usr/bin/env python3
"""AArch64 .so 小工具：段表、字符串引用、反汇编、PLT 符号解析。

依赖：python3 + numpy + capstone（pip install --user capstone numpy），以及 binutils 的 readelf。
用法（路径都相对本仓库）：

    python3 tools/native/so_tools.py sections  libAlgoInterface.so
    python3 tools/native/so_tools.py strings   libAlgoInterface.so aps_algo_ | grep -i hdr
    python3 tools/native/so_tools.py xref      libAlgoInterface.so 0x13c984 aps_algo_hdr_transform
    python3 tools/native/so_tools.py dis       libAlgoInterface.so 0x21c2380 0x21c2500
    python3 tools/native/so_tools.py pltmap    libAlgoInterface.so | head

说明：
  * 这些 .so 的 vaddr 与文件偏移相同（readelf 确认），所以照抄偏移即可；
  * xref 只找 adrp+add 的字符串引用，够定位“谁用了这个字符串”；
  * dis 会顺带把 bl/b 目标标注成最近的导出符号名。
"""
import subprocess
import sys

try:
    import numpy as np
except ImportError:  # pragma: no cover
    sys.exit("需要 numpy：pip3 install --user numpy")
try:
    from capstone import Cs, CS_ARCH_ARM64, CS_MODE_ARM
    from capstone.arm64 import ARM64_OP_IMM
except ImportError:  # pragma: no cover
    sys.exit("需要 capstone：pip3 install --user capstone")


def sections(path):
    out = subprocess.run(["readelf", "-SW", path], capture_output=True, text=True).stdout
    table = {}
    for line in out.splitlines():
        parts = line.split()
        if len(parts) < 7 or not parts[0].startswith("["):
            continue
        try:
            name = parts[1]
            addr = int(parts[3], 16)
            off = int(parts[4], 16)
            size = int(parts[5], 16)
        except (ValueError, IndexError):
            continue
        table[name] = (addr, off, size)
    return table


def syms(path):
    out = subprocess.run(["nm", "-D", "--defined-only", path], capture_output=True, text=True).stdout
    rows = []
    for line in out.splitlines():
        p = line.split()
        if len(p) < 3:
            continue
        try:
            rows.append((int(p[0], 16), p[2]))
        except ValueError:
            pass
    rows.sort()
    return rows


def name_at(rows, addr, window=0x8000):
    import bisect
    adds = [r[0] for r in rows]
    i = bisect.bisect_right(adds, addr) - 1
    if i >= 0 and addr - adds[i] < window:
        return rows[i][1]
    return None


def cmd_sections(path):
    for name, (addr, off, size) in sorted(sections(path).items()):
        print("%-20s vaddr=0x%-8x off=0x%-8x size=0x%x" % (name, addr, off, size))


def cmd_strings(path, pattern):
    data = open(path, "rb").read()
    import re
    for m in re.finditer(rb"[\x20-\x7e]{4,}", data):
        s = m.group(0).decode()
        if pattern in s:
            print("0x%-8x %s" % (m.start(), s))


def cmd_xref(path, target, label=""):
    sec = sections(path)
    text_addr, text_off, text_size = sec[".text"]
    data = np.fromfile(path, dtype=np.uint8)
    seg = data[text_off:text_off + text_size]
    w = seg[: len(seg) // 4 * 4].view("<u4")
    adrp = np.nonzero((w & np.uint32(0x9F000000)) == np.uint32(0x90000000))[0]
    target = int(target, 0) if isinstance(target, str) else target
    hits = set()
    for i in adrp:
        i = int(i)
        x = int(w[i])
        rd = x & 0x1F
        immlo = (x >> 29) & 3
        immhi = (x >> 5) & 0x7FFFF
        imm = (immhi << 2) | immlo
        if imm & (1 << 20):
            imm -= 1 << 21
        pc = text_addr + i * 4
        state = {rd: (pc & ~0xFFF) + (imm << 12)}
        for j in range(i + 1, min(i + 14, len(w))):
            y = int(w[j])
            if (y & 0x9F000000) == 0x90000000:
                _rd = y & 0x1F
                _lo = (y >> 29) & 3
                _hi = (y >> 5) & 0x7FFFF
                _im = (_hi << 2) | _lo
                if _im & (1 << 20):
                    _im -= 1 << 21
                state[_rd] = ((text_addr + j * 4) & ~0xFFF) + (_im << 12)
                continue
            if (y & 0x7F000000) == 0x11000000 and ((y >> 22) & 1) == 0:
                rn = (y >> 5) & 0x1F
                rd2 = y & 0x1F
                imm12 = (y >> 10) & 0xFFF
                if rn in state:
                    addr = state[rn] + imm12
                    state[rd2] = addr
                    if addr == target:
                        hits.add(text_addr + j * 4)
    rows = syms(path)
    print("# %s -> %d 处引用" % (label or hex(target), len(hits)))
    for pc in sorted(hits):
        print("  0x%-8x  %s" % (pc, name_at(rows, pc) or "?"))


def cmd_dis(path, start, stop):
    sec = sections(path)
    text_addr, text_off, _ = sec[".text"]
    start, stop = int(start, 0), int(stop, 0)
    code = open(path, "rb").read()[start:stop]
    rows = syms(path)
    md = Cs(CS_ARCH_ARM64, CS_MODE_ARM)
    md.detail = True
    for insn in md.disasm(code, start):
        extra = ""
        if insn.mnemonic in ("bl", "b") and insn.operands and insn.operands[0].type == ARM64_OP_IMM:
            tgt = insn.operands[0].imm
            name = name_at(rows, tgt)
            extra = "   -> %s" % (name or hex(tgt))
        print("0x%x  %-8s %s%s" % (insn.address, insn.mnemonic, insn.op_str, extra))


def cmd_pltmap(path):
    sec = sections(path)
    for n in (".dynsym", ".dynstr", ".rela.plt", ".plt"):
        if n not in sec:
            sys.exit("缺少段 %s" % n)
    data = open(path, "rb").read()
    dynsym_off, _, dynsym_size = sec[".dynsym"]
    dynstr_off, _, _ = sec[".dynstr"]
    rela_off, _, rela_size = sec[".rela.plt"]
    plt_off, _, plt_size = sec[".plt"]

    def symname(idx):
        import struct
        st_name = struct.unpack_from("<I", data, dynsym_off + idx * 24)[0]
        end = data.find(b"\0", dynstr_off + st_name)
        return data[dynstr_off + st_name:end].decode("latin1")

    import struct
    got2name = {}
    for k in range(rela_size // 24):
        r_offset, r_info, _ = struct.unpack_from("<QQq", data, rela_off + k * 24)
        got2name[r_offset] = symname(r_info >> 32)
    found = 0
    for a in range(plt_off, plt_off + plt_size - 12, 4):
        w0, w1, w2, w3 = struct.unpack_from("<IIII", data, a)
        if (w0 & 0x9F000000) != 0x90000000 or (w1 & 0xFFC00000) != 0xF9400000:
            continue
        if (w2 & 0x7F000000) != 0x11000000 or w3 != 0xD61F0220:
            continue
        rd = w0 & 0x1F
        if ((w1 >> 5) & 0x1F) != rd or ((w2 >> 5) & 0x1F) != rd or (w2 & 0x1F) != rd:
            continue
        immlo = (w0 >> 29) & 3
        immhi = (w0 >> 5) & 0x7FFFF
        imm = (immhi << 2) | immlo
        if imm & (1 << 20):
            imm -= 1 << 21
        got = (a & ~0xFFF) + (imm << 12) + ((w1 >> 10) & 0xFFF) * 8
        if got in got2name:
            print("0x%-8x %s" % (a, got2name[got]))
            found += 1
    print("# %d 个 PLT 桩" % found, file=sys.stderr)


def main(argv):
    if len(argv) < 3:
        print(__doc__)
        return 1
    cmd, path = argv[1], argv[2]
    if cmd == "sections":
        cmd_sections(path)
    elif cmd == "strings":
        cmd_strings(path, argv[3] if len(argv) > 3 else "")
    elif cmd == "xref":
        cmd_xref(path, argv[3], argv[4] if len(argv) > 4 else "")
    elif cmd == "dis":
        cmd_dis(path, argv[3], argv[4])
    elif cmd == "pltmap":
        cmd_pltmap(path)
    else:
        print(__doc__)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
