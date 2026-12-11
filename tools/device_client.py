#!/usr/bin/env python3
"""Python 工具的统一手机客户端：只经 phone.sh/device_gateway，不直接查找 ADB。"""
from __future__ import annotations

import os
import shlex
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PHONE = os.path.join(ROOT, "tools", "phone.sh")


def _argv(args) -> list[str]:
    if len(args) == 1 and isinstance(args[0], str):
        try:
            return shlex.split(args[0], posix=True)
        except ValueError as exc:
            # 引号不完整时不能退化成整串参数：报清楚再拒绝，避免误发远端命令。
            raise RuntimeError(f"手机命令引号不完整：{exc}") from exc
    return [str(x) for x in args]


def adb(*args, timeout=30, check=False) -> str:
    argv = _argv(args)
    try:
        p = subprocess.run([PHONE, "adb", *argv], capture_output=True, text=True,
                           timeout=timeout, shell=False)
    except subprocess.TimeoutExpired:
        raise RuntimeError("手机命令超时（%ss）：%s" % (timeout, " ".join(argv)))
    out = ((p.stdout or "") + (p.stderr or "")).replace("\r\n", "\n").replace("\r", "\n")
    if check and p.returncode != 0:
        raise RuntimeError("手机命令失败（%d）：%s\n%s" % (p.returncode, " ".join(argv), out.strip()))
    return out


def adb_bytes(*args, timeout=60) -> bytes:
    argv = _argv(args)
    p = subprocess.run([PHONE, "adb", *argv], capture_output=True, timeout=timeout, shell=False)
    if p.returncode != 0:
        raise RuntimeError("手机二进制读取失败（%d）：%s" % (
            p.returncode, (p.stderr or b"").decode("utf-8", "replace").strip()))
    return p.stdout or b""
