#!/usr/bin/env python3
"""Write the identity MS-LUT used by the POP「基础」neutral-filter experiment.

Same format as the vendor tables in /odm/etc/camera/meishe_lut/polaroid_sdr.mslut:
".MS-LUT ", version 1, 17^3, flag 0 (index = r*N^2 + g*N + b), 8-bit RGB, 14,855 bytes.

    python3 artifacts/pop/base-engine/gen_identity.py [output]
"""
import struct
import sys

N = 17
OUT = "module/lafa_look/payload/pop_lut/jiege_base_neutral.bin"


def build(n: int) -> bytes:
    head = b".MS-LUT "                    # 0
    head += struct.pack("<I", 1)         # 8  version
    head += struct.pack("<I", n)         # 12 grid
    head += struct.pack("<I", 0)         # 16
    head += struct.pack("<I", 1)         # 20
    head += struct.pack("<I", 0)         # 24 flag: b fastest
    head += struct.pack("<I", 0)         # 28
    head += struct.pack("<I", 48)        # 32 domain offset
    head += struct.pack("<I", 0)         # 36
    head += struct.pack("<I", 48 + 4 * n)  # 40 header length
    head += struct.pack("<I", 0)         # 44
    assert len(head) == 48, len(head)
    domain = struct.pack("<%df" % n, *[i / (n - 1) for i in range(n)])
    body = bytearray()
    for r in range(n):
        for g in range(n):
            for b in range(n):
                body += bytes((round(255 * r / (n - 1)),
                               round(255 * g / (n - 1)),
                               round(255 * b / (n - 1))))
    return head + domain + bytes(body)


def main() -> int:
    path = sys.argv[1] if len(sys.argv) > 1 else OUT
    blob = build(N)
    with open(path, "wb") as f:
        f.write(blob)
    print(f"{path}: {len(blob)} bytes (grid {N}, flag 0)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
