#!/usr/bin/env python3
"""Install the OmniCam KernelSU module zip through the guarded phone gateway.

Only a local, project-built module zip is accepted: module.prop must say
id=lafa_look and the archive must not contain absolute/traversal/symlink
entries. The zip is pushed to /data/local/tmp, verified again by sha256 on
the phone, installed with ksud to /data/adb/modules_update/lafa_look, and
the user's persistent config flags are copied into the staged update.

The phone must be rebooted separately; this tool does not reboot.

Usage: tools/phone.sh module-install <path-to-module.zip>
"""
from __future__ import annotations

import hashlib
import secrets
import stat
import subprocess
import sys
import zipfile
from pathlib import Path, PurePosixPath

ROOT = Path(__file__).resolve().parents[1]
PHONE = ROOT / "tools" / "phone.sh"
ALLOWED_ROOTS = (ROOT, ROOT.parent / "OmniCam-wt", Path("/tmp"))
REQUIRED = ("module.prop", "service.sh", "post-fs-data.sh", "uninstall.sh")


def fail(message: str, code: int = 1) -> int:
    print(f"module-install: {message}", file=sys.stderr)
    return code


def run_phone(args: list[str], *, timeout: int = 300):
    try:
        return subprocess.run(
            [str(PHONE), *args],
            capture_output=True,
            text=True,
            timeout=timeout,
        )
    except subprocess.TimeoutExpired:
        raise RuntimeError(f"手机命令超时：tools/phone.sh {' '.join(args)}")


def local_zip(raw: str) -> Path:
    source = Path(raw).expanduser()
    if source.is_symlink() or not source.is_file():
        raise ValueError(f"不是普通文件：{raw}")
    path = source.resolve()
    if not any(path == root or root in path.parents for root in ALLOWED_ROOTS):
        raise ValueError(f"只允许项目、/tmp 或 OmniCam-wt 里的 zip：{raw}")
    if path.suffix.lower() != ".zip":
        raise ValueError(f"不是 zip：{raw}")
    return path


def inspect_zip(path: Path) -> tuple[dict[str, str], str]:
    try:
        with zipfile.ZipFile(path) as archive:
            infos = archive.infolist()
            names = {info.filename for info in infos}
            for info in infos:
                name = info.filename
                if "\\" in name or name.startswith("/") or ".." in PurePosixPath(name).parts:
                    raise ValueError(f"zip 含不安全路径：{name!r}")
                if ((info.external_attr >> 16) & 0o170000) == stat.S_IFLNK:
                    raise ValueError(f"zip 含符号链接：{name!r}")
            missing = [name for name in REQUIRED if name not in names]
            if missing:
                raise ValueError("zip 缺少模块文件：" + ", ".join(missing))
            if not any(name.startswith("bin/") for name in names):
                raise ValueError("zip 缺少 bin/")
            props = archive.read("module.prop").decode("utf-8", "replace")
    except zipfile.BadZipFile:
        raise ValueError(f"不是有效的 zip：{path}")
    fields: dict[str, str] = {}
    for line in props.splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        fields[key.strip()] = value.strip()
    if fields.get("id") != "lafa_look":
        raise ValueError(f"zip 的 module.prop id 不是 lafa_look：{fields.get('id')!r}")
    if not fields.get("version"):
        raise ValueError("zip 的 module.prop 缺少 version")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    return fields, digest


def main(argv: list[str]) -> int:
    if argv and argv[0] in {"-h", "--help"}:
        print(__doc__)
        return 0
    if len(argv) != 1:
        print(__doc__)
        return 2
    try:
        path = local_zip(argv[0])
        fields, digest = inspect_zip(path)
    except ValueError as exc:
        return fail(str(exc), 2)
    print(f"module: {fields.get('name', '?')} {fields['version']} (id={fields['id']})")
    print(f"sha256: {digest}")
    token = secrets.token_hex(6)
    remote = f"/data/local/tmp/omnicam_module_update_{token}.zip"
    push = run_phone(["adb", "push", str(path), remote])
    if push.returncode != 0:
        return fail("push 失败：" + (push.stderr or push.stdout).strip())
    cleanup_remote = True
    try:
        # 外层留 120 秒余量，避免 gateway 的 300 秒超时还没返回时先杀掉 phone.sh。
        res = run_phone(["module-install-apply", remote, digest], timeout=420)
        if res.stdout:
            print(res.stdout, end="")
        if res.stderr:
            print(res.stderr, file=sys.stderr, end="")
        if res.returncode == 124:
            cleanup_remote = False
            return fail("模块安装超时；远端可能还在处理，已保留 zip，先检查手机状态再决定是否重启")
        if res.returncode != 0:
            return fail("模块安装失败；看上面的 ksud 输出（脚本会尝试撤销暂存，若提示 rollback failed 则不要重启）")
    finally:
        if cleanup_remote:
            run_phone(["adb", "shell", "rm", "-f", remote], timeout=30)
    print("已暂存到 /data/adb/modules_update/lafa_look；重启手机后生效（工具不会自动重启）。")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main(sys.argv[1:]))
    except Exception as exc:
        raise SystemExit(fail(str(exc)))
