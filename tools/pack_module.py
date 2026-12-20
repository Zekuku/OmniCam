#!/usr/bin/env python3
"""打包 KernelSU 模块 lafa_look.zip（第 85 轮加，取代手工 zip）。

收什么：
  根目录的 README.md / action.sh / module.prop / post-fs-data.sh / service.sh / uninstall.sh
  bin/ payload/ looks/，以及 config/current（"上次选的那张表"）

不收什么：
  config/ 下其余运行期状态（开关、pid、applied 记录、日志）——那些是这台机器上的现场，
  打进 zip 会让新装的机器一开机就带着别人的开关状态；
  meishe_lut/ 之类开机生成的 stage 目录、.DS_Store / *.swp 这类主机垃圾。

可执行位要保留：刷进 /data/adb/modules 后 KernelSU 直接执行这些脚本，权限掉了就起不来。
"""
import argparse
import hashlib
import os
import stat
import sys
import tempfile
import zipfile

SRC = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "module", "lafa_look")
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "module", "OmniCam Hydrogen.zip")

ROOT_FILES = {"README.md", "action.sh", "module.prop", "post-fs-data.sh", "service.sh", "uninstall.sh"}
ROOT_DIRS = {"bin", "payload", "looks", "webroot"}
JUNK = {".DS_Store", "Thumbs.db"}
JUNK_SUFFIX = (".swp", ".tmp", ".log", ".bak", ".orig")


def wanted(rel):
    if rel in ("config/current",):
        return True
    if rel.startswith("config/"):
        return False
    parts = rel.split("/")
    if parts[0] in ROOT_DIRS:
        return True
    return rel in ROOT_FILES


def collect(src):
    out = []
    for base, dirs, files in os.walk(src):
        dirs[:] = [d for d in dirs if d not in ("meishe_lut", "__pycache__")]
        for name in files:
            if name in JUNK or name.endswith(JUNK_SUFFIX):
                continue
            path = os.path.join(base, name)
            rel = os.path.relpath(path, src).replace(os.sep, "/")
            if wanted(rel):
                out.append((rel, path))
    return sorted(out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", default=OUT, help="打包后的 ZIP 路径")
    args = parser.parse_args()
    src = os.path.abspath(SRC)
    out = os.path.abspath(args.output)
    if not os.path.isdir(src):
        sys.exit("module dir missing: " + src)
    entries = collect(src)
    stale = [rel for rel, _ in entries
             if rel.startswith("payload/palette/") or rel.startswith("payload/ipu/")]
    if stale:
        sys.exit("调色盘链路已退役，但模块树里还有旧资源（删掉后再打包）:\n"
                 + "\n".join(stale[:20]))
    fd, tmp = tempfile.mkstemp(prefix=os.path.basename(out) + ".", suffix=".tmp", dir=os.path.dirname(out))
    try:
        with os.fdopen(fd, "w+b") as archive:
            with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as zip_handle:
                for rel, path in entries:
                    mode = os.stat(path).st_mode
                    info = zipfile.ZipInfo(rel, date_time=(2026, 1, 1, 0, 0, 0))
                    info.compress_type = zipfile.ZIP_DEFLATED
                    info.external_attr = (stat.S_IMODE(mode) | stat.S_IFREG) << 16
                    with open(path, "rb") as handle:
                        zip_handle.writestr(info, handle.read())
            size = archive.tell()
            archive.seek(0)
            checksum = hashlib.sha256()
            for block in iter(lambda: archive.read(1024 * 1024), b""):
                checksum.update(block)
            digest = checksum.hexdigest()
        os.chmod(tmp, 0o644)
        os.replace(tmp, out)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)

    print("wrote %s" % out)
    print("  entries %d, %.1f MB, sha256 %s" % (len(entries), size / 1024 / 1024, digest))
    execs = [rel for rel, _ in entries if rel.endswith(".sh")]
    print("  scripts %d (all 755? %s)" % (len(execs), "yes" if all(
        (os.stat(dict(entries)[rel]).st_mode & 0o111) for rel in execs) else "NO"))


if __name__ == "__main__":
    main()
