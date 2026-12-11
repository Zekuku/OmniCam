#!/usr/bin/env python3
"""打包 KernelSU 模块 lafa_look.zip（第 85 轮加，取代手工 zip）。

收什么：
  根目录的 README.md / action.sh / module.prop / post-fs-data.sh / service.sh / uninstall.sh
  bin/ payload/ looks/ 与 Muse 大师色彩数据，以及 config/current（"上次选的那张表"）

不收什么：
  config/ 下其余运行期状态（开关、pid、applied 记录、日志）——那些是这台机器上的现场，
  打进 zip 会让新装的机器一开机就带着别人的开关状态；
  meishe_lut/ 之类开机生成的 stage 目录、.DS_Store / *.swp 这类主机垃圾。

可执行位要保留：刷进 /data/adb/modules 后 KernelSU 直接执行这些脚本，权限掉了就起不来。
"""
import hashlib
import io
import os
import stat
import sys
import tempfile
import zipfile

SRC = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "module", "lafa_look")
MASTER_COLOR = os.path.join(os.path.dirname(SRC), "..", "OmniCam-Muse", "module", "payload", "master_color")
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "module", "OmniCam Hydrogen.zip")

# The gallery's palette editor loads the X10 camera unit SDK (a jar with one classes.dex) from
# the gallery's private dir. The palette chain already carries that dex for the camera, so the
# jar is built from it at pack time instead of keeping a second 5.2 MB copy in the tree.
PALETTE_DEX = "payload/palette/ipu/x10_palette_sdk.dex"
IPU_JAR = "payload/ipu/com.oplus.camera.unit.sdk.jar"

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
    for filename in ("hncs_engine.bin", "scene.bin", "looks/basic_standard.bin"):
        if not os.path.isfile(os.path.join(MASTER_COLOR, filename)):
            sys.exit("Muse 大师色彩资源缺失: " + os.path.join(MASTER_COLOR, filename))
    for base, _, files in os.walk(MASTER_COLOR):
        for name in files:
            if name in JUNK or name.endswith(JUNK_SUFFIX):
                continue
            path = os.path.join(base, name)
            rel = os.path.relpath(path, MASTER_COLOR).replace(os.sep, "/")
            out.append(("payload/master_color/" + rel, path))
    return sorted(out)


def ipu_jar(dex_path):
    """ZipInfo/bytes for the SDK jar the gallery hook loads: a jar holding one classes.dex."""
    with open(dex_path, "rb") as handle:
        dex = handle.read()
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as jar:
        dex_info = zipfile.ZipInfo("classes.dex", date_time=(2026, 1, 1, 0, 0, 0))
        dex_info.compress_type = zipfile.ZIP_DEFLATED
        dex_info.external_attr = (0o644 | stat.S_IFREG) << 16
        jar.writestr(dex_info, dex)
    info = zipfile.ZipInfo(IPU_JAR, date_time=(2026, 1, 1, 0, 0, 0))
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = (0o644 | stat.S_IFREG) << 16
    return info, buffer.getvalue()


def main():
    src = os.path.abspath(SRC)
    out = os.path.abspath(OUT)
    if not os.path.isdir(src):
        sys.exit("module dir missing: " + src)
    manifest = os.path.join(src, "bin", "palette-files.txt")
    if not os.path.isfile(manifest):
        sys.exit("调色盘资源清单缺失: " + manifest)
    with open(manifest, encoding="utf-8") as handle:
        palette_files = handle.read().splitlines()
    if not palette_files:
        sys.exit("调色盘资源清单为空: " + manifest)
    entries = collect(src)
    entry_paths = dict(entries)
    missing = [
        name for name in palette_files
        if (rel := "payload/palette/" + name) not in entry_paths
        or os.path.getsize(entry_paths[rel]) == 0
    ]
    if missing:
        sys.exit("调色盘资源缺失或为空，请补齐 module/lafa_look/payload/palette 后重新打包:\n"
                 + "\n".join(missing))
    ipu_dex = os.path.join(src, PALETTE_DEX)
    if not os.path.isfile(ipu_dex) or os.path.getsize(ipu_dex) == 0:
        sys.exit("相册调色盘 SDK 来源缺失: " + ipu_dex)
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
                info, payload = ipu_jar(ipu_dex)
                zip_handle.writestr(info, payload)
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
    print("  ipu jar %s (%.1f MB, from %s)" % (
        IPU_JAR, os.path.getsize(ipu_dex) / 1024 / 1024, PALETTE_DEX))


if __name__ == "__main__":
    main()
