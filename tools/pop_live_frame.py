#!/usr/bin/env python3
"""Extract the video track of an OPPO live photo (JPEG with an appended MP4) to a frame.

  tools/pop_live_frame.py IMG.jpg -o /tmp/live.png [--at 0.2]

The camera writes the still first and the live-photo clip after it, so the MP4 starts at the
"ftyp" box that follows the JPEG's EOI (or at the file's first ftyp when the muxer put it up
front). ffmpeg comes from imageio-ffmpeg, which is installed for the user.
"""
import argparse
import os
import struct
import subprocess
import sys


def find_moov_based_offset(data: bytes) -> int:
    """First 'ftyp' whose box size and next box look sane."""
    offset = 0
    while True:
        index = data.find(b"ftyp", offset)
        if index < 0:
            return -1
        start = index - 4
        if start >= 0:
            size = struct.unpack(">I", data[start:index])[0]
            if 8 <= size <= 256 and start + size + 8 <= len(data):
                return start
        offset = index + 4


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("photo")
    parser.add_argument("-o", "--output", default="/tmp/live_frame.png")
    parser.add_argument("--at", type=float, default=0.2, help="seconds into the clip")
    parser.add_argument("--keep-mp4", default="")
    args = parser.parse_args()

    with open(args.photo, "rb") as handle:
        data = handle.read()
    offset = find_moov_based_offset(data)
    if offset < 0:
        print("no appended MP4 found", file=sys.stderr)
        return 1
    clip = data[offset:]
    mp4 = args.keep_mp4 or os.path.splitext(args.output)[0] + ".mp4"
    with open(mp4, "wb") as handle:
        handle.write(clip)
    try:
        import imageio_ffmpeg
        ffmpeg = imageio_ffmpeg.get_ffmpeg_exe()
    except Exception:
        ffmpeg = "ffmpeg"
    result = subprocess.run(
        [ffmpeg, "-y", "-loglevel", "error", "-ss", str(args.at), "-i", mp4,
         "-frames:v", "1", args.output],
        capture_output=True, text=True)
    if result.returncode != 0:
        print(result.stderr.strip(), file=sys.stderr)
        return 1
    print(f"mp4 {len(clip)} B at {offset} -> {args.output}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
