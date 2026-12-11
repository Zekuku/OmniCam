"""Map resource names -> default-locale string values from resources.arsc."""
import struct, sys, zipfile, re


def read_pool(b, off):
    typ, hsz, size = struct.unpack_from("<HHI", b, off)
    count, style_count, flags, strings_start, styles_start = struct.unpack_from("<IIIII", b, off + 8)
    utf8 = bool(flags & 0x100)
    idx = off + hsz
    offsets = struct.unpack_from("<%dI" % count, b, idx)
    base = off + strings_start
    vals = []
    for o in offsets:
        p = base + o
        if utf8:
            l1 = b[p]; p += 1
            if l1 & 0x80:
                p += 1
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
    return vals


def entries(path):
    data = zipfile.ZipFile(path).read("resources.arsc")
    typ, hsz, size = struct.unpack_from("<HHI", data, 0)
    off = hsz
    pkgs = {}
    while off + 8 <= size:
        ctyp, chsz, csize = struct.unpack_from("<HHI", data, off)
        if csize < 8 or off + csize > size:
            break
        if ctyp == 0x0200:
            pkg_name = data[off + 12:off + 12 + 256].decode("utf16", "replace").split("\x00")[0]
            type_strings = struct.unpack_from("<I", data, off + 268)[0]
            key_strings = struct.unpack_from("<I", data, off + 276)[0]
            val_pool = read_pool(data, off + type_strings)
            key_pool = read_pool(data, off + key_strings)
            res = {}
            c = off + chsz
            while c + 8 <= off + csize:
                t2, h2, s2 = struct.unpack_from("<HHI", data, c)
                if s2 < 8 or c + s2 > off + csize:
                    break
                if t2 == 0x0202:
                    type_id = data[c + 8]
                    entry_count = struct.unpack_from("<I", data, c + 12)[0]
                    entries_start = struct.unpack_from("<I", data, c + 16)[0]
                    cfg_size = struct.unpack_from("<I", data, c + 20)[0]
                    cfg = data[c + 20:c + 20 + cfg_size]
                    if not (len(cfg) >= 12 and cfg[8:12] == b"\x00\x00\x00\x00"):
                        c += s2
                        continue
                    idx_off = c + h2
                    base = c + entries_start
                    for i in range(entry_count):
                        eo = struct.unpack_from("<I", data, idx_off + 4 * i)[0]
                        if eo == 0xFFFFFFFF:
                            continue
                        ep = base + eo
                        esize, eflags = struct.unpack_from("<HH", data, ep)
                        if eflags & 0x0001:
                            continue
                        if eflags & 0x0008:
                            key_idx = esize
                            vtype = eflags >> 8
                            vdata = struct.unpack_from("<I", data, ep + 4)[0]
                        else:
                            key_idx = struct.unpack_from("<I", data, ep + 4)[0]
                            vtype = data[ep + 11]
                            vdata = struct.unpack_from("<I", data, ep + 12)[0]
                        if vtype != 0x03:
                            continue
                        kname = key_pool[key_idx] if key_idx < len(key_pool) else "?"
                        val = val_pool[vdata] if vdata < len(val_pool) else ""
                        res[(type_id, kname)] = val
                c += s2
            pkgs[pkg_name] = res
        off += csize
    return pkgs


if __name__ == "__main__":
    pkgs = entries(sys.argv[1])
    rx = re.compile(sys.argv[2]) if len(sys.argv) > 2 else None
    for name, res in pkgs.items():
        print("# package", name, "entries", len(res))
        for (tid, kname), val in sorted(res.items(), key=lambda kv: kv[0][1]):
            if rx is None or rx.search(kname):
                print("%s = %r" % (kname, val))
