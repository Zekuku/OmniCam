#!/usr/bin/env python3
"""OmniCam 电脑端设备网关：默认拒绝，结构化校验后才允许接触 ADB。

--check 只输出最终执行计划，绝不启动进程；--execute 显式执行且不重试。
camera=true 的操作在执行前必须持有 phone.sh 的相机前台租约（owner + expires
由本模块直接读取 /tmp/omnicam_phone.lease 校验）；这能挡住直接绕过 phone.sh
调用本脚本的误用。它不是针对同一用户的权限边界：用户本身可以改租约文件，
所以真正的设备写入仍受操作白名单与参数校验限制。

relabel-file 只接受下面列出的精确文件，不接受任何目录前缀。电脑端无法校验
远端符号链接，因此设备侧使用 chcon -h 禁止解引用；没有远端 stat/lstat 承诺。
测试使用显式注入 runner，生产只查找受控 ADB；全局超时保持 60 秒。
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path, PurePosixPath
import re
import shlex
import shutil
import subprocess
import sys
import time
from dataclasses import dataclass

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_ADB = "/mnt/c/Windows/system32/adb.exe"
CAMERA = "com.oplus.camera"
GALLERY = "com.coloros.gallery3d"
VENDOR_CONTEXT = "u:object_r:vendor_configs_file:s0"
# 路径字符集：Android 的 /data/app/~~<base64>== 目录名带 ~ 和 =，且 base64 变体可能带 - 与 _。
# ~ 不会触发穿越（穿越由 remote_path 里对 . .. 空片段与 // 的检查单独拦掉）。
SAFE_REMOTE = re.compile(r"^/[A-Za-z0-9._+@=,/~-]+$")
PACKAGE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+$")
CONTROL = re.compile(r"^(?:;+|&+|\|+|>>?|<|\d*>>?.*)$")
LOCAL_ROOTS = (ROOT, ROOT.parent / "OmniCam-wt", Path("/tmp"))
MODULE_ROOT = "/data/adb/modules/lafa_look/bin"
GUARD_SCRIPT = "/data/adb/modules/lafa_guard/bin/guard.sh"
GUARD_TAG = re.compile(r"[A-Za-z0-9._-]{1,64}")
GUARD_READ = {"check", "status"}
GUARD_WRITE = {"fix", "early", "deep"}
GUARD_TAGGED = {"backup", "restore"}
# KernelSU / Magisk 的 su 不在 adb shell 的 PATH 里；只认这两个固定路径。
SU_PATHS = {"su", "/data/adb/ksu/bin/su", "/data/adb/usk/bin/su", "/data/adb/magisk/su"}

# 执行超时：装机、推送和拉取天然比只读命令慢（36 MB APK 在本机要 1 分多钟），
# 只对这三类放宽；其它一律 60 秒，超时不重试。
DEFAULT_TIMEOUT = 60
OPERATION_TIMEOUT = {"install-apk": 300, "bounded-push": 300, "read": 300}

# relabel-file 的完整单文件清单。只允许这些经审查的精确路径；新增条目必须
# 单独审查，禁止改回目录前缀。/data/local/tmp 与任意 /sdcard 路径一律拒绝。
RELABEL_FILES = frozenset({
    # 调色盘 LMT 的合法测试样本（审查问题 M1 明确要求保留）。
    "/data/adb/lafa_palette/basictone/lmt/Photo/Sensor0/LMTLut0",
    # 模块脚本实际 bind/chcon 的源文件，逐文件列出。
    "/data/adb/modules/lafa_look/payload/master/master64_luma.lmt",
    "/data/adb/modules/lafa_look/payload/master_sat/camera_unit_config",
    "/data/adb/modules/lafa_look/payload/master_sat/camera_unit_feature_config.protobuf",
    "/data/adb/modules/lafa_look/payload/hp/camera_unit_feature_config.protobuf",
    "/data/adb/modules/lafa_look/payload/xpan/camera_unit_config",
    *[f"/data/adb/modules/lafa_look/payload/sc_lut/SC32Lut{i}" for i in range(9)],
})
CAMERA_FILES_ROOT = "/data/user/0/com.oplus.camera/files"

MODULE_SCRIPTS = {
    "status.sh": False,
    "enable.sh": True,
    "apply.sh": True,
    "master_lmt.sh": True,
    "master_sat.sh": True,
    "master_x10.sh": True,
    "palette.sh": True,
    "pop.sh": True,
    "mslut.sh": True,
    "xpan.sh": True,
    "wide21.sh": True,
    "gr_lmt.sh": True,
    "sc_lut.sh": True,
    "hp.sh": True,
    "master_color.sh": True,
    "lifecycle.sh": True,
}


class Denied(ValueError):
    """请求不满足白名单；任何未知情况都按拒绝处理。"""


@dataclass(frozen=True)
class Plan:
    operation: str
    argv: tuple[str, ...]
    camera: bool = False

    def public(self) -> dict[str, object]:
        return {"ok": True, "operation": self.operation, "camera": self.camera,
                "argv": list(self.argv)}


def deny(message: str) -> None:
    raise Denied(message)


def clean_token(value: str) -> str:
    if not value or value in {".", ".."} or "\x00" in value or "\n" in value or "\r" in value:
        deny("空参数、相对路径片段或控制字符")
    if chr(96) in value or "$(" in value or ("$" + "{") in value:
        deny("命令替换或变量展开")
    if CONTROL.match(value):
        deny("管道、重定向、后台或命令串联")
    return value


def remote_path(value: str) -> str:
    clean_token(value)
    if not SAFE_REMOTE.fullmatch(value) or not value.startswith("/") or value.endswith("/"):
        deny(f"设备路径不是规范的绝对文件路径：{value!r}")
    parts = PurePosixPath(value).parts
    if any(part in {"", ".", ".."} for part in parts) or "//" in value:
        deny(f"设备路径含穿越或空片段：{value!r}")
    return value


def remote_under(value: str, roots: tuple[str, ...]) -> str:
    value = remote_path(value)
    for root in roots:
        prefix = root if root.endswith("/") else root + "/"
        if value.startswith(prefix) and len(value) > len(prefix):
            return value
    deny(f"设备路径不在白名单内：{value}")


def temporary_remote(value: str) -> str:
    value = remote_under(value, ("/data/local/tmp", "/sdcard"))
    if value.startswith("/sdcard/") and not PurePosixPath(value).name.startswith(("omnicam_", "ui_")):
        deny("/sdcard 只允许 OmniCam/UI 临时文件，不能碰相册等用户文件")
    return value


def local_path(value: str, *, must_exist: bool) -> Path:
    clean_token(value)
    path = Path(value).expanduser().resolve()
    if must_exist and (not path.is_file() or path.is_symlink()):
        deny(f"本地输入必须是普通文件且不能是符号链接：{value}")
    if not any(path == root or root in path.parents for root in LOCAL_ROOTS):
        deny(f"本地路径超出项目、OmniCam-wt 或 /tmp：{value}")
    return path


def shell_join(argv: list[str]) -> str:
    return shlex.join(argv)


def adb_binary() -> str:
    if Path(DEFAULT_ADB).is_file():
        return DEFAULT_ADB
    found = shutil.which("adb")
    if not found:
        deny("找不到受网关控制的 ADB；不尝试其他设备通道")
    return found


def remote_plan(remote: list[str], *, exec_out: bool = False) -> Plan:
    if not remote:
        deny("shell 后没有命令")
    remote = [clean_token(x) for x in remote]
    camera = False
    root = False
    mount_ns = False
    su_path = "su"
    if remote[0] in SU_PATHS:
        su_path = remote[0]
        root = True
        remote.pop(0)
        if remote[:1] == ["-M"]:
            mount_ns = True
            remote.pop(0)
        if remote[:1] == ["0"]:
            remote.pop(0)
        if remote[:1] != ["-c"] or len(remote) < 2:
            deny("root 只允许 -c 形式，禁止交互 shell")
        remote.pop(0)
        if len(remote) == 1:
            try:
                remote = shlex.split(remote[0], posix=True)
            except ValueError as exc:
                deny(f"root 命令引号不完整：{exc}")
        remote = [clean_token(x) for x in remote]
    if not remote:
        deny("root 后没有命令")

    command, args = remote[0], remote[1:]
    operation = ("root-read" if root else "read")
    read_only = {"cat", "ls", "stat", "md5sum", "sha256sum", "wc", "head", "tail",
                 "du", "df", "ps", "pidof", "getprop", "getenforce", "grep",
                 "id", "which"}
    if command in read_only:
        pass
    elif command == "mount":
        if args:
            deny("mount 只允许无参数读取挂载表；挂载必须走固定模块脚本")
    elif command == "logcat":
        value_flags = {"-v", "-b", "-t", "-T", "--pid", "--regex"}
        plain_flags = {"-d", "-g", "-q", "-s", "-S"}
        i = 0
        while i < len(args):
            item = args[i]
            if item in value_flags:
                i += 2
                continue
            if item in plain_flags or not item.startswith("-"):
                i += 1
                continue
            deny("logcat 只允许明确的只读选项；清空、写文件和改缓冲区被拒绝")
    elif command == "dumpsys":
        if not args or args[0] not in {"window", "activity", "media.camera", "package", "display",
                                      "meminfo", "SurfaceFlinger"}:
            deny("dumpsys 服务不在只读白名单")
    elif command == "pm":
        if len(args) >= 2 and args[:2] == ["list", "packages"]:
            pass
        elif len(args) == 2 and args[0] in {"path", "dump"} and PACKAGE.fullmatch(args[1]):
            pass
        else:
            deny("pm 只允许 list packages、path、dump")
    elif command == "settings":
        if len(args) != 3 or args[0] != "get" or args[1] not in {"system", "secure", "global"}:
            deny("settings 只允许 get")
    elif command == "content":
        if not args or args[0] != "query":
            deny("content 只允许 query")
    elif command == "rm":
        if len(args) == 2 and args[0] == "-f":
            temporary_remote(args[1])
        else:
            deny("rm 只允许 -f 删除一个临时文件；递归删除没有入口")
        operation = "bounded-delete"
    elif command == "mkdir":
        if len(args) == 2 and args[0] == "-p":
            remote_under(args[1], ("/data/local/tmp",))
        else:
            deny("mkdir 只允许在 /data/local/tmp 下创建一个明确目录")
        operation = "bounded-mkdir"
    elif command == "screencap":
        if args not in (["-p"], []):
            if len(args) == 2 and args[0] == "-p":
                temporary_remote(args[1])
            else:
                deny("screencap 参数不在白名单")
    elif command == "uiautomator":
        if len(args) in {2, 3} and args[0] == "dump":
            temporary_remote(args[-1])
            if len(args) == 3 and args[1] != "--compressed":
                deny("uiautomator 只支持 dump [--compressed] 精确文件")
        else:
            deny("uiautomator 只支持 dump 到精确临时文件")
    elif command == "input":
        camera = True
        operation = "camera-ui"
        if not args:
            deny("input 缺少动作")
        action, values = args[0], args[1:]
        expected = {"tap": 2, "swipe": 5, "keyevent": 1, "text": 1}
        if action not in expected or len(values) != expected[action]:
            deny("input 动作或参数数量不在白名单")
        if action in {"tap", "swipe"}:
            if not all(re.fullmatch(r"\d{1,6}", x) for x in values):
                deny("input 坐标和时长必须是数字")
            if action == "swipe" and int(values[-1]) > 60000:
                deny("input swipe 时长超过 60 秒")
        elif action == "keyevent" and not re.fullmatch(r"[A-Za-z0-9_]+", values[0]):
            deny("input keyevent 键名非法")
        elif action == "text" and (len(values[0]) > 256 or not values[0].isascii()):
            deny("input text 仅允许不超过 256 字节的 ASCII")
    elif command == "am":
        camera = True
        operation = "camera-app"
        if len(args) == 2 and args[0] == "force-stop" and args[1] in {CAMERA, GALLERY}:
            pass
        elif args and args[0] == "start":
            rest = args[1:]
            if len(rest) not in {2, 4}:
                deny("am start 只允许一个 -n，可选一个 -a")
            pairs = list(zip(rest[::2], rest[1::2]))
            keys = [key for key, _ in pairs]
            if keys.count("-n") != 1 or any(key not in {"-n", "-a"} for key in keys):
                deny("am start 选项重复或不在白名单")
            values = dict(pairs)
            if values["-n"] not in {f"{CAMERA}/.Camera", f"{CAMERA}/.CameraActivity"}:
                deny("am start 只允许打开原厂相机")
            if "-a" in values and values["-a"] != "android.media.action.STILL_IMAGE_CAMERA":
                deny("am start action 不在白名单")
        else:
            deny("am 只允许启停原厂相机/相册")
    elif command == "monkey":
        camera = True
        operation = "camera-app"
        if len(args) != 5 or args[0] != "-p" or args[1] not in {CAMERA, GALLERY} or args[2:] != [
                "-c", "android.intent.category.LAUNCHER", "1"]:
            deny("monkey 只允许启动一次原厂相机/相册")
    elif command == "sh":
        if len(args) < 1:
            deny("root sh 需要脚本路径")
        script = args[0]
        rest = args[1:]
        if script.startswith(MODULE_ROOT + "/"):
            name = script[len(MODULE_ROOT) + 1:]
            if name not in MODULE_SCRIPTS:
                deny("模块脚本不在白名单；restore/uninstall/临时脚本被禁止")
            if len(rest) > 5 or any(not re.fullmatch(r"[A-Za-z0-9_+.-]{1,64}", x) for x in rest):
                deny("模块脚本参数只能是少量字面动作，不能传路径或 shell 片段")
            operation = "module-read" if not MODULE_SCRIPTS[name] else "module-apply"
            camera = MODULE_SCRIPTS[name]
        elif script == GUARD_SCRIPT:
            if not rest:
                deny("guard.sh 需要子命令")
            action, extra = rest[0], rest[1:]
            if action in GUARD_READ and not extra:
                operation, camera = "module-read", False
            elif action in GUARD_WRITE and not extra:
                operation, camera = "module-apply", True
            elif action in GUARD_TAGGED and len(extra) == 1 and GUARD_TAG.fullmatch(extra[0]):
                operation = "module-apply"
                camera = action == "restore"
            else:
                deny("guard.sh 只允许 check/status/fix/early/deep，或 backup/restore <标签>")
        else:
            deny("root sh 只允许固定模块脚本")
    else:
        deny(f"命令不在白名单：{command}；chcon/restorecon 必须走单文件专用操作")

    quoted = shell_join([command, *args])
    if root:
        su = su_path + " " + ("-M " if mount_ns else "") + "-c " + shlex.quote(quoted)
        final = ["exec-out" if exec_out else "shell", su]
    else:
        final = ["exec-out" if exec_out else "shell", quoted]
    return Plan(operation, tuple(final), camera)


def build_adb(args: list[str]) -> Plan:
    if not args:
        deny("adb 后没有参数")
    args = [clean_token(x) for x in args]
    command, rest = args[0], args[1:]
    if command in {"devices", "version", "get-state", "get-serialno", "get-devpath"}:
        if command == "devices" and rest in ([], ["-l"]):
            return Plan("read", tuple(args))
        if command != "devices" and not rest:
            return Plan("read", tuple(args))
        deny("只读 ADB 命令参数超出白名单")
    if command == "logcat":
        return remote_plan([command, *rest])
    if command in {"shell", "exec-out"}:
        if len(rest) == 1:
            try:
                remote = shlex.split(rest[0], posix=True)
            except ValueError as exc:
                deny(f"shell 引号不完整：{exc}")
        else:
            remote = rest
        return remote_plan(remote, exec_out=command == "exec-out")
    if command == "install":
        if len(rest) == 2 and rest[0] == "-r":
            apk = local_path(rest[1], must_exist=True)
            if apk.suffix.lower() != ".apk":
                deny("install 只接受 .apk")
            return Plan("install-apk", ("install", "-r", str(apk)), True)
        deny("install 只允许 install -r <项目内 APK>")
    if command == "push":
        if len(rest) != 2:
            deny("push 只允许一个本地文件到一个临时目标")
        src = local_path(rest[0], must_exist=True)
        dst = remote_under(rest[1], ("/data/local/tmp",))
        return Plan("bounded-push", ("push", str(src), dst))
    if command == "pull":
        if len(rest) != 2:
            deny("pull 只允许一个设备文件到一个本地目标")
        src = remote_path(rest[0])
        dst = local_path(rest[1], must_exist=False)
        return Plan("read", ("pull", src, str(dst)))
    deny(f"ADB 顶层命令被拒绝：{command}；reboot/uninstall/root/fastboot 等没有入口")


def lease_path() -> Path:
    return Path(os.environ.get("OMNICAM_LEASE", "/tmp/omnicam_phone.lease"))


def lease_owner() -> str:
    """与 phone.sh owner_id() 对齐；显式 owner 由 phone.sh 只传给子进程。"""
    for key in ("DSH_SESSION_ID", "OMNICAM_OWNER", "OMNICAM_LEASE_OWNER"):
        # OMNICAM_LEASE_OWNER 兜底对齐手动 shell：gateway 子进程的 PPID 与 phone.sh 不同。
        value = os.environ.get(key)
        if value:
            return value
    return f"manual-{os.getuid()}-{os.getppid()}"


def require_camera_lease() -> None:
    """camera 操作必须持有当前 owner 且未过期的租约，缺失即拒绝。"""
    path = lease_path()
    if path.is_symlink() or not path.is_file():
        deny("没有相机前台租约：先用 tools/phone.sh acquire --purpose \"...\"")
    try:
        text = path.read_text(encoding="utf-8")
    except OSError as exc:
        deny(f"租约文件不可读：{exc}")
    fields: dict[str, str] = {}
    for line in text.splitlines():
        key, sep, value = line.partition("=")
        if sep and key:
            fields[key] = value
    owner = fields.get("owner", "")
    expires_text = fields.get("expires", "")
    if not owner or not re.fullmatch(r"\d+", expires_text):
        deny("租约文件格式无效：缺少 owner/expires；请重新 acquire")
    expires = int(expires_text)
    if expires <= int(time.time()):
        deny(f"相机前台租约已过期（expires={expires}）；请重新 acquire")
    current = lease_owner()
    if owner != current:
        deny(f"相机前台租约属于其他窗口（owner={owner}，当前={current}）；不要抢")


def build_relabel(path: str, profile: str) -> Plan:
    if profile != "vendor-bind":
        deny("未知标签配置；只允许预定义 vendor-bind")
    path = remote_path(path)
    if path not in RELABEL_FILES:
        deny(f"路径不在单文件 relabel 清单内：{path}")
    # -h：禁止解引用符号链接。电脑端无法远端 lstat，只能限定精确字面路径。
    remote = ["chcon", "-h", VENDOR_CONTEXT, path]
    return Plan("single-file-relabel", ("shell", "su -c " + shlex.quote(shell_join(remote))))


def build_restore(path: str) -> Plan:
    path = remote_under(path, (CAMERA_FILES_ROOT,))
    remote = ["restorecon", path]
    return Plan("single-file-restore", ("shell", "su -c " + shlex.quote(shell_join(remote))))


def parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description=__doc__)
    mode = p.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true", help="只校验并打印计划，绝不启动 ADB")
    mode.add_argument("--execute", action="store_true", help="校验后执行一次，不重试")
    sub = p.add_subparsers(dest="kind", required=True)
    adb = sub.add_parser("adb")
    adb.add_argument("args", nargs=argparse.REMAINDER)
    relabel = sub.add_parser("relabel-file")
    relabel.add_argument("path")
    relabel.add_argument("profile", choices=["vendor-bind"])
    restore = sub.add_parser("restore-file")
    restore.add_argument("path")
    return p


def main() -> int:
    try:
        ns, extras = parser().parse_known_args()
        if extras:
            deny("未知参数不进入白名单：" + shlex.join(extras))
        if ns.kind == "adb":
            inner = build_adb(ns.args)
            plan = Plan(inner.operation, ("adb", *inner.argv), inner.camera)
        elif ns.kind == "relabel-file":
            inner = build_relabel(ns.path, ns.profile)
            plan = Plan(inner.operation, ("adb", *inner.argv), True)
        else:
            inner = build_restore(ns.path)
            plan = Plan(inner.operation, ("adb", *inner.argv), True)
        if ns.check:
            print(json.dumps(plan.public(), ensure_ascii=False))
            return 0
        if plan.camera:
            require_camera_lease()
        argv = (adb_binary(), *plan.argv[1:])
        limit = OPERATION_TIMEOUT.get(plan.operation, DEFAULT_TIMEOUT)
        completed = subprocess.run(argv, shell=False, timeout=limit, check=False)
        return completed.returncode
    except Denied as exc:
        print(f"DEVICE_GUARD_DENIED: {exc}", file=sys.stderr)
        return 126
    except subprocess.TimeoutExpired as exc:
        print(f"DEVICE_GUARD_TIMEOUT: 命令超过 {int(exc.timeout or DEFAULT_TIMEOUT)} 秒；不自动重试",
              file=sys.stderr)
        return 124


if __name__ == "__main__":
    raise SystemExit(main())
