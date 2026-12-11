#!/usr/bin/env python3
"""Minimal Android OTA payload.bin reader (no external deps).

Usage:
  payload_tool.py list  <payload.bin>
  payload_tool.py extract <payload.bin> <partition> <out.img> [--offset N] [--length N]

Works directly on a payload.bin that lives *inside* a .zip too: pass the zip
path and the tool finds the stored `payload.bin` member automatically.
"""
import sys, os, struct, lzma, bz2, zipfile

MAGIC = b"CrAU"

# ---------- tiny protobuf wire parser ----------
def read_varint(buf, i):
    r = 0; s = 0
    while True:
        b = buf[i]; i += 1
        r |= (b & 0x7F) << s
        if not b & 0x80:
            return r, i
        s += 7

def pb_fields(buf):
    """yield (field_number, wire_type, value) with value=bytes/int"""
    i = 0; n = len(buf)
    while i < n:
        key, i = read_varint(buf, i)
        f, wt = key >> 3, key & 7
        if wt == 0:
            v, i = read_varint(buf, i)
        elif wt == 1:
            v = buf[i:i+8]; i += 8
        elif wt == 2:
            ln, i = read_varint(buf, i); v = buf[i:i+ln]; i += ln
        elif wt == 5:
            v = buf[i:i+4]; i += 4
        else:
            raise ValueError("bad wire type %d at %d" % (wt, i))
        yield f, wt, v

def pb_get(buf, num, wt=2):
    return [v for f, w, v in pb_fields(buf) if f == num and w == wt]

def s(b):
    return b.decode("utf-8", "replace")

OP_TYPE = {0:"REPLACE",1:"REPLACE_BZ",2:"MOVE",3:"BSDIFF",4:"SOURCE_COPY",
           5:"SOURCE_BSDIFF",6:"ZERO",7:"DISCARD",8:"REPLACE_XZ",9:"PUFFDIFF",
           10:"BROTLI_BSDIFF",11:"ZUCCHINI",12:"LZ4DIFF_BSDIFF",13:"LZ4DIFF_PUFFDIFF"}

class Payload:
    def __init__(self, path, member=None):
        self.fh = open(path, "rb")
        self.path = path
        if member is None and zipfile.is_zipfile(path):
            z = zipfile.ZipFile(path)
            names = [n for n in z.namelist() if n.endswith("payload.bin")]
            if not names:
                raise SystemExit("no payload.bin in zip")
            member = names[0]
        if member:
            z = zipfile.ZipFile(path)
            info = z.getinfo(member)
            # stored entry -> data starts right after local header
            self.fh.seek(info.header_offset)
            lh = self.fh.read(30)
            nlen = struct.unpack("<H", lh[26:28])[0]
            elen = struct.unpack("<H", lh[28:30])[0]
            self.base = info.header_offset + 30 + nlen + elen
            self.fh.seek(self.base)
        else:
            self.base = 0
        hdr = self.fh.read(24)
        if hdr[:4] != MAGIC:
            raise SystemExit("not a payload (magic=%r)" % hdr[:4])
        ver, msize = struct.unpack(">QQ", hdr[4:20])
        self.version = ver
        self.sigsize = 0
        if ver >= 2:
            self.sigsize = struct.unpack(">I", hdr[20:24])[0]
            self.fh.seek(self.base + 24)
        else:
            self.fh.seek(self.base + 20)
        self.manifest = self.fh.read(msize)
        self.data_start = self.base + (24 if ver >= 2 else 20) + msize + self.sigsize
        self.block_size = 4096
        bs = pb_get(self.manifest, 3, 0)
        if bs:
            self.block_size = bs[0]
        self.partitions = []
        for raw in pb_get(self.manifest, 13):
            self.partitions.append(self._parse_part(raw))

    def _parse_part(self, raw):
        p = {"name": None, "size": None, "fs": None, "ops": [], "version": None}
        for f, wt, v in pb_fields(raw):
            if f == 1 and wt == 2: p["name"] = s(v)
            elif f == 4 and wt == 2: p["fs"] = s(v)
            elif f == 17 and wt == 2: p["version"] = s(v)
            elif f in (7, 8) and wt == 2:
                # this OTA's proto rev: 7 = new_partition_info / 8 = operations
                nums = {ff for ff, _w, _v in pb_fields(v)}
                if 6 in nums:          # InstallOperation always carries dst_extents
                    p["ops"].append(self._parse_op(v))
                else:
                    sz = pb_get(v, 1, 0)
                    if sz: p["size"] = sz[0]
        return p

    def _parse_op(self, raw):
        o = {"type": 0, "data_offset": 0, "data_length": 0, "dst": [], "dst_length": 0}
        for f, wt, v in pb_fields(raw):
            if f == 1 and wt == 0: o["type"] = v
            elif f == 2 and wt == 0: o["data_offset"] = v
            elif f == 3 and wt == 0: o["data_length"] = v
            elif f == 7 and wt == 0: o["dst_length"] = v
            elif f == 6 and wt == 2:
                sb_ = pb_get(v, 1, 0); nb = pb_get(v, 2, 0)
                o["dst"].append((sb_[0] if sb_ else 0, nb[0] if nb else 0))
        return o

    def summary(self):
        out = []
        for p in self.partitions:
            ops = len(p["ops"])
            types = sorted({OP_TYPE.get(o["type"], str(o["type"])) for o in p["ops"]})
            out.append((p["name"], p["size"], p["fs"], ops, ",".join(types)))
        return out

    def extract(self, name, out_path):
        part = next((p for p in self.partitions if p["name"] == name), None)
        if part is None:
            raise SystemExit("no partition %r; have: %s" % (name, [p["name"] for p in self.partitions]))
        total = part["size"] or sum(o["dst_length"] for o in part["ops"])
        fh = self.fh
        written = 0
        sink = open(out_path, "wb")
        try:
            sink.truncate(total)
            for idx, o in enumerate(part["ops"]):
                t = o["type"]
                pos = self.data_start + o["data_offset"]
                fh.seek(pos)
                blob = fh.read(o["data_length"]) if o["data_length"] else b""
                if t == 0:
                    data = blob
                elif t == 8:
                    data = lzma.decompress(blob)
                elif t == 1:
                    data = bz2.decompress(blob)
                elif t == 6:
                    data = b"\x00" * (o["dst_length"] or
                                      sum(nb for _, nb in o["dst"]) * self.block_size)
                elif t == 7:
                    continue
                else:
                    raise SystemExit("unsupported op %s (incremental OTA?)" % OP_TYPE.get(t, t))
                off = 0
                for sb_, nb in o["dst"]:
                    ln = nb * self.block_size
                    chunk = data[off:off+ln]
                    sink.seek(sb_ * self.block_size)
                    sink.write(chunk)
                    off += ln
                    written += len(chunk)
                if (idx + 1) % 200 == 0:
                    sys.stderr.write("\r  %s: %d/%d ops, %.2f/%.2f GB"
                                     % (name, idx+1, len(part["ops"]), written/1e9, total/1e9))
                    sys.stderr.flush()
        finally:
            sink.close()
        sys.stderr.write("\r  %s: done, %.2f GB written          \n" % (name, written/1e9))
        return out_path

def main():
    if len(sys.argv) < 3:
        print(__doc__); return 1
    cmd = sys.argv[1]
    pl = Payload(sys.argv[2])
    if cmd == "list":
        print("payload version %d, block %d, data_start %d" % (pl.version, pl.block_size, pl.data_start))
        print("%-24s %14s %-8s %6s  %s" % ("name", "size", "fs", "ops", "op types"))
        for name, size, fs, ops, types in pl.summary():
            print("%-24s %14s %-8s %6d  %s" % (name, f"{size:,}" if size else "?", fs, ops, types))
        return 0
    if cmd == "extract":
        if len(sys.argv) < 4:
            print("need partition name"); return 1
        out = sys.argv[4] if len(sys.argv) > 4 else "/tmp/%s.img" % sys.argv[3]
        pl.extract(sys.argv[3], out)
        print(out)
        return 0
    print("unknown cmd"); return 1

if __name__ == "__main__":
    sys.exit(main())
