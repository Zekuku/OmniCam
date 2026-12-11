import struct, sys, zipfile

def parse_pool(b, off):
    typ, hsz, size = struct.unpack_from("<HHI", b, off)
    count, style_count, flags, strings_start, styles_start = struct.unpack_from("<IIIII", b, off + 8)
    utf8 = bool(flags & 0x100)
    idx = off + hsz
    offsets = struct.unpack_from("<%dI" % count, b, idx)
    base = off + strings_start
    vals = []
    for o in offsets:
        p = base + o
        try:
            if utf8:
                l1 = b[p]; p += 1
                if l1 & 0x80: p += 1
                l2 = b[p]; p += 1
                if l2 & 0x80:
                    l2 = ((l2 & 0x7f) << 8) | b[p]; p += 1
                vals.append(b[p:p + l2].decode("utf8", "replace"))
            else:
                l = struct.unpack_from("<H", b, p)[0]; p += 2
                if l & 0x8000:
                    l2 = struct.unpack_from("<H", b, p)[0]; p += 2
                    l = ((l & 0x7fff) << 16) | l2
                vals.append(b[p:p + 2 * l].decode("utf16", "replace"))
        except Exception:
            vals.append("")
    return vals, size

def walk(b, off, end, depth=0):
    out = []
    while off + 8 <= end:
        typ, hsz, size = struct.unpack_from("<HHI", b, off)
        if size < 8 or off + size > end:
            break
        if typ == 1:
            vals, _ = parse_pool(b, off)
            out.append(vals)
        elif typ == 0x0200 and depth == 0:
            out.extend(walk(b, off + hsz, off + size, depth + 1))
        off += size
    return out

def pools(path):
    b = zipfile.ZipFile(path).read("resources.arsc")
    typ, hsz, size = struct.unpack_from("<HHI", b, 0)
    return walk(b, hsz, size)

if __name__ == "__main__":
    ps = pools(sys.argv[1])
    for i, p in enumerate(ps):
        print(f"# pool {i}: {len(p)} strings")
        if "-all" in sys.argv:
            for s in p:
                print(s)
