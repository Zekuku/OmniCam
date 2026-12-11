#!/usr/bin/env python3
"""Inspect the last POP stills: MediaStore dimensions, real JPEG size, live-photo trailer.

Used by the POP Polaroid-frame round (docs/HANDOFF.md §8.9). MediaStore width/height is what the
gallery uses, so it is printed next to the decoded pixel size — the frame must show up in both.

    python3 tools/check_pop_frame.py [count]
"""
import os
import re
import device_client
import sys

OUT = "/tmp/pop_frame_check"


def adb(*args, **kwargs):
    return device_client.adb(*args, **kwargs)


def media_rows(limit):
    text = adb("shell",
               "content query --uri content://media/external/images/media "
               "--projection _id:_display_name:mime_type:width:height:_size:relative_path "
               "--sort 'date_added DESC'")
    rows = []
    for line in text.splitlines():
        if not line.startswith("Row:"):
            continue
        row = dict(re.findall(r"(\w+)=([^,]*)(?:, |$)", line))
        rows.append(row)
    return rows[:limit]


def jpeg_info(path):
    data = open(path, "rb").read()
    info = {"bytes": len(data), "magic": data[:4].hex()}
    try:
        from PIL import Image
        with Image.open(path) as im:
            info["pixels"] = im.size
            info["format"] = im.format
            exif = im.getexif()
            info["model"] = exif.get(272)
            info["software"] = exif.get(305)
    except Exception as error:  # noqa: BLE001 - diagnostics only
        info["pixels"] = f"?({error})"
    info["ftyp"] = data.find(b"ftyp")
    info["live_json"] = b"live.subVideo" in data[-4000:]
    # The primary JPEG ends at the first EOI after the primary SOS; everything after it is the
    # OPPO extension container (live video / depth / masks).
    eoi = -1
    i = 2
    while i + 4 <= len(data):
        if data[i] != 0xFF:
            break
        marker = data[i + 1]
        if marker == 0xDA:
            length = (data[i + 2] << 8) | data[i + 3]
            scan = i + 2 + length
            eoi = data.find(b"\xff\xd9", scan)
            break
        length = (data[i + 2] << 8) | data[i + 3]
        if length < 2:
            break
        i += 2 + length
    info["eoi"] = eoi
    info["trailer"] = 0 if eoi < 0 else len(data) - eoi - 2
    return info


def main():
    limit = int(sys.argv[1]) if len(sys.argv) > 1 else 3
    os.makedirs(OUT, exist_ok=True)
    for row in media_rows(limit):
        name = row.get("_display_name", "?")
        local = os.path.join(OUT, name)
        adb("pull", f"/sdcard/DCIM/Camera/{name}", local, check=True)
        info = jpeg_info(local) if os.path.exists(local) else {}
        print(f"{name}")
        print(f"  MediaStore : {row.get('width')}x{row.get('height')} {row.get('mime_type')} "
              f"{row.get('_size')} B")
        print(f"  pixels     : {info.get('pixels')} {info.get('format')} {info.get('bytes')} B "
              f"magic={info.get('magic')}")
        print(f"  trailer    : eoi={info.get('eoi')} after={info.get('trailer')} "
              f"ftyp={info.get('ftyp')} live={info.get('live_json')}")
        print(f"  exif       : model={info.get('model')} software={info.get('software')}")


if __name__ == "__main__":
    main()
