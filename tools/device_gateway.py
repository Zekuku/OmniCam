#!/usr/bin/env python3
"""OmniCam 电脑端设备网关：默认拒绝，结构化校验后才允许接触 ADB。

--check 只输出最终执行计划，绝不启动进程；--execute 显式执行且不重试。
camera=true 的操作在执行前必须持有 phone.sh 的相机前台租约（owner + expires
由本模块直接读取 /tmp/omnicam_phone.lease 校验）；这能挡住直接绕过 phone.sh
调用本脚本的误用。它不是针对同一用户的权限边界：用户本身可以改租约文件，
所以真正的设备写入仍受操作白名单与参数校验限制。

relabel-file 只接受下面列出的精确文件，不接受任何目录前缀。电脑端无法校验
远端符号链接，因此设备侧使用 chcon -h 禁止解引用；没有远端 stat/lstat 承诺。
marker 只接受 M4 登记过的固定名字（MARKERS），路径由本模块拼死，on/off 都按相机
写操作要求租约；它是 POP 各子阶段"翻一个 marker 文件"的唯一合规入口。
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
# 模块 App 的偏好镜像（M3.1）：LSPosed 的 XSharedPreferences 要求这个文件的标签是
# lsposed_file，否则被 hook 的进程读不到、所有开关回落默认值。只允许这一个文件名。
LSPOSED_CONTEXT = "u:object_r:lsposed_file:s0"
MODULE_PREFS = re.compile(
    r"/data/misc/apexdata/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
    r"/prefs/local\.zk\.camera/module_settings\.xml")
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
OPERATION_TIMEOUT = {"install-apk": 300, "bounded-push": 300, "read": 300, "module-install": 300}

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
# POP 标记（marker）通道（M4）：各子阶段的"唯一变量"都是 jiege/ 下某个 marker 文件的
# 存在与否。此前没有任何合规创建入口——touch 不在只读白名单、push 只能落 /data/local/tmp、
# restore-file 只跑 restorecon 不建文件，于是 M4 的 marker 实验全部被堵死。
# 这里只放行下面这份固定清单：名字必须逐字命中，路径由本模块拼死，调用方不能传路径片段；
# on = touch、off = rm -f，两者都算相机写操作（必须持租约）。
MARKER_ROOT = CAMERA_FILES_ROOT + "/jiege"
MARKERS = frozenset({
    # ---- 功能开关（改行为）----------------------------------------------------------
    "pop_shutter_geometry",    # M4.1b 快门几何修复（默认关）
    "pop_base_filter",         # M4.2-P1 给「基础」注入 identity LUT（默认关）
    "pop_adjust_gl_off",       # M4.2-P2 关四滑块 GL pass（默认开）
    "pop_adjust_capture_off",  # M4.3 关成片 capture key 写入（默认开）
    "pop_adjust_preview_off",  # 关厂商表回放；注意 ModuleEntry 里该安装行已注释，翻转它今天无效
    "pop_sdr_force",           # M4.6 强制 SDR（绕过设置）
    # ---- 只读诊断探针（不改行为，只加日志）--------------------------------------------
    "pop_adjust_probe",        # 面板四滑块回调
    "pop_base_probe",          # 基础 look 的 GL trace
    "pop_beauty_probe",        # M4.5 复古美颜只读探针
    # M5.6 复古美颜入口实验（改行为，默认关）：只在 PopBeautyProbe 的存在性判断里用，
    # 翻开会给 retroCamera 补六个原厂美颜支持位答案；关掉即回到零支持位。
    "pop_beauty_force_support",
    "pop_trace",               # POP 链路总开关（下面 9 个都以它为父目录）
    "pop_read",                # LUT 读取
    "pop_open",                # 文件打开
    "pop_probe_nolut",         # 未命中 LUT
    "pop_probe_lut",           # 命中 LUT
    "pop_probe_cycle",         # 一帧内重复应用
    "pop_live",                # 实况编码
    "pop_wm",                  # 水印
    "pop_vendor_frame",        # 厂商帧
    # ---- 紧急总杀：存在即让 PopGate 对全部 POP hook 答 false；只在下一次装机/重开时生效，
    #      翻完必须紧跟 tools/phone.sh force-stop，否则已经跑起来的相机不受影响。
    "no_pop",
})
MARKER_STATES = {"on": True, "off": False}

MODULE_SCRIPTS = {
    "status.sh": False,
    "enable.sh": True,
    "apply.sh": True,
    "master_lmt.sh": True,
    "master_sat.sh": True,
    "master_x10.sh": True,
    "pop.sh": True,
    "mslut.sh": True,
    "xpan.sh": True,
    "wide21.sh": True,
    "gr_lmt.sh": True,
    "sc_lut.sh": True,
    "hp.sh": True,
    "lifecycle.sh": True,
    # M1：POP 总开关的唯一手工入口；参数只允许 on/off/status（见 remote_plan）。
    "toggle-pop.sh": True,
}

# 模块 App 设置镜像写入（不打开设置页）：只允许写已经登记的那一份镜像，
# 源文件只能是本模块专用的 /data/local/tmp 临时 XML。写前停模块 App 进程，
# 写后保持原 inode 的 owner/mode（cat 覆盖，不新建文件），最后停相机。
MODULE_APP = "local.zk.camera"
MODULE_CONFIG_ROOT = "/data/adb/modules/lafa_look/config"
MODULE_FLAGS = frozenset({"hp", "xpan"})
MODULE_PREFS_TEMP = re.compile(r"/data/local/tmp/omnicam_module_settings_[0-9a-f]{8,32}\.xml")
MODULE_INSTALL_ZIP = re.compile(r"/data/local/tmp/omnicam_module_update_([0-9a-f]{8,32})\.zip")
SHA256_HEX = re.compile(r"[0-9a-f]{64}")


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


def push_remote(value: str) -> str:
    """push 的落点：临时目录，或用户能在文件管理器里直接找到的 Downloads。

    adb push 以 shell 身份运行，本来就写不了 /data/adb、/system；限制的
    目的只是不误覆盖用户文件。这里仍保留 omnicam_/ui_ 前缀，并只开放
    Downloads（或内部存储根目录下同名文件），不进相册、DCIM、Android/data。
    """
    value = remote_path(value)
    if value.startswith("/data/local/tmp/"):
        return value
    in_download = value.startswith("/sdcard/Download/")
    root_file = value.startswith("/sdcard/") and "/" not in value[len("/sdcard/"):]
    if (in_download or root_file) and PurePosixPath(value).name.startswith(("omnicam_", "ui_")):
        return value
    deny("push 只允许 /data/local/tmp 或 /sdcard/Download 下 omnicam_/ui_ 前缀文件；相册/DCIM/其他目录拒绝")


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
            if name == "toggle-pop.sh" and (len(rest) != 1 or rest[0] not in {"on", "off", "status"}):
                deny("toggle-pop.sh 只允许 on|off|status 一个参数")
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
        dst = push_remote(rest[1])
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
    if profile == "vendor-bind":
        context = VENDOR_CONTEXT
        path = remote_path(path)
        if path not in RELABEL_FILES:
            deny(f"路径不在单文件 relabel 清单内：{path}")
    elif profile == "lsposed-file":
        context = LSPOSED_CONTEXT
        path = remote_path(path)
        if not MODULE_PREFS.fullmatch(path):
            deny(f"路径不是模块偏好镜像：{path}")
    else:
        deny("未知标签配置；只允许预定义 vendor-bind / lsposed-file")
    # -h：禁止解引用符号链接。电脑端无法远端 lstat，只能限定精确字面路径。
    remote = ["chcon", "-h", context, path]
    return Plan("single-file-relabel", ("shell", "su -c " + shlex.quote(shell_join(remote))))


def build_marker(name: str, state: str) -> Plan:
    """POP 标记开/关。名字必须逐字命中 MARKERS，路径不接受调用方提供。"""
    if name not in MARKERS:
        deny(f"marker 不在白名单：{name!r}；只接受 M4 登记过的固定名字")
    if state not in MARKER_STATES:
        deny("marker 只允许 on 或 off")
    # remote_path 再校验一次"规范绝对路径"：MARKER_ROOT 若被写出尾斜杠/双斜杠会在这里被拒，
    # 而不是把畸形路径悄悄发到设备上（与 build_relabel/build_restore 同一不变量）。
    path = remote_path(f"{MARKER_ROOT}/{name}")
    remote = ["touch", path] if MARKER_STATES[state] else ["rm", "-f", path]
    return Plan("marker-set", ("shell", "su -c " + shlex.quote(shell_join(remote))), True)


def build_restore(path: str) -> Plan:
    path = remote_under(path, (CAMERA_FILES_ROOT,))
    remote = ["restorecon", path]
    return Plan("single-file-restore", ("shell", "su -c " + shlex.quote(shell_join(remote))))


def build_module_prefs_replace(target: str, temporary: str) -> Plan:
    """把已经生成好的模块设置 XML 原位写回镜像，并停模块 App 与相机。"""
    target = remote_path(target)
    if not MODULE_PREFS.fullmatch(target):
        deny(f"设置写入只允许模块偏好镜像：{target}")
    temporary = remote_path(temporary)
    if not MODULE_PREFS_TEMP.fullmatch(temporary):
        deny("设置临时文件只允许 /data/local/tmp/omnicam_module_settings_<hex>.xml")
    script = "\n".join([
        "set -e",
        f"target={shlex.quote(target)}",
        f"tmp={shlex.quote(temporary)}",
        "backup=\"$target.omnicam.bak\"",
        "cleanup() { rm -f \"$backup\"; }",
        "trap cleanup EXIT",
        "[ -f \"$target\" ] && [ ! -L \"$target\" ] || exit 2",
        "[ -f \"$tmp\" ] && [ ! -L \"$tmp\" ] || exit 2",
        "tmp_uid=$(stat -c '%u' \"$tmp\" 2>/dev/null) || exit 2",
        "tmp_dir_uid=$(stat -c '%u' /data/local/tmp 2>/dev/null) || exit 2",
        "[ -n \"$tmp_uid\" ] && [ \"$tmp_uid\" = \"$tmp_dir_uid\" ] || exit 2",
        "before=$(stat -c '%i:%u:%g:%a' \"$target\" 2>/dev/null) || exit 2",
        "[ -n \"$before\" ] || exit 2",
        "rm -f \"$backup\"",
        "cp -p \"$target\" \"$backup\" || exit 2",
        f"if pidof {MODULE_APP} >/dev/null 2>&1; then am force-stop {MODULE_APP} >/dev/null 2>&1; fi",
        "if ! cat \"$tmp\" > \"$target\"; then cat \"$backup\" > \"$target\" || true; exit 1; fi",
        "after=$(stat -c '%i:%u:%g:%a' \"$target\" 2>/dev/null) || exit 2",
        "if [ \"$before\" != \"$after\" ]; then cat \"$backup\" > \"$target\" || true; exit 3; fi",
        f"if pidof {CAMERA} >/dev/null 2>&1; then am force-stop {CAMERA} >/dev/null 2>&1; fi",
    ])
    return Plan("module-prefs-replace", ("shell", "su -c " + shlex.quote(script)), True)


def build_module_flag(name: str, state: str) -> Plan:
    """hp / xpan 的模块 config 开关；POP 走 toggle-pop.sh，不在这里。"""
    if name not in MODULE_FLAGS:
        deny(f"模块开关不在白名单：{name!r}；只接受 hp、xpan")
    if state not in MARKER_STATES:
        deny("模块开关只允许 on 或 off")
    path = remote_path(f"{MODULE_CONFIG_ROOT}/{name}")
    remote = ["touch", path] if MARKER_STATES[state] else ["rm", "-f", path]
    return Plan("module-flag-set", ("shell", "su -c " + shlex.quote(shell_join(remote))), True)


def build_module_install(zip_path: str, digest: str) -> Plan:
    """用 ksud 把项目模块 zip 暂存到 modules_update；config 开关先备份再回填。"""
    zip_path = remote_path(zip_path)
    match = MODULE_INSTALL_ZIP.fullmatch(zip_path)
    if not match:
        deny("模块安装只允许 /data/local/tmp/omnicam_module_update_<hex>.zip")
    if not SHA256_HEX.fullmatch(digest):
        deny("模块安装需要 64 位十六进制 sha256")
    backup = f"/data/local/tmp/omnicam_module_install_{match.group(1)}"
    flags = ("current pop hp xpan wide21 darkfix logs_off sc_lut_off daemon_stop "
             "enable_next_boot master_x10_off pop_frame palette_on palette_off")
    script = "\n".join([
        "set -e",
        f"zip={shlex.quote(zip_path)}",
        f"backup={shlex.quote(backup)}",
        f"want={digest}",
        "old=/data/adb/modules/lafa_look",
        "new=/data/adb/modules_update/lafa_look",
        f"flags=\"{flags}\"",
        "may_exist=0",
        "ok=0",
        "cleanup() {",
        "  st=$?",
        "  rm -rf \"$backup\"",
        "  if [ \"$may_exist\" = 1 ] && [ \"$ok\" != 1 ]; then",
        "    if ! rm -rf \"$new\"; then",
        "      echo 'module-install: rollback failed; staged update remains; DO NOT REBOOT' >&2",
        "    fi",
        "  fi",
        "  exit $st",
        "}",
        "trap cleanup EXIT",
        "[ -f \"$zip\" ] && [ ! -L \"$zip\" ] || exit 2",
        "uid=$(stat -c '%u' \"$zip\" 2>/dev/null) || exit 2",
        "diruid=$(stat -c '%u' /data/local/tmp 2>/dev/null) || exit 2",
        "[ -n \"$uid\" ] && [ \"$uid\" = \"$diruid\" ] || exit 2",
        "got=$(sha256sum \"$zip\" 2>/dev/null) || exit 3",
        "set -- $got",
        "[ \"$1\" = \"$want\" ] || exit 3",
        "rm -rf \"$backup\"",
        "mkdir -p \"$backup\" || exit 2",
        "if [ -d \"$old/config\" ]; then",
        "  for f in $flags; do",
        "    if [ -f \"$old/config/$f\" ]; then cp -p \"$old/config/$f\" \"$backup/$f\" || exit 2; fi",
        "  done",
        "fi",
        "if [ -e \"$new\" ]; then echo 'module-install: pending update already exists' >&2; exit 7; fi",
        "names=$(/system/bin/zipinfo -1 \"$zip\" 2>/dev/null) || exit 5",
        "prop=$(/system/bin/unzip -p \"$zip\" module.prop 2>/dev/null) || exit 5",
        "printf '%s\\n' \"$prop\" | grep -q '^id=lafa_look$' || exit 5",
        "for f in module.prop service.sh post-fs-data.sh uninstall.sh; do",
        "  printf '%s\\n' \"$names\" | grep -q \"^$f$\" || exit 5",
        "done",
        "printf '%s\\n' \"$names\" | grep -q '^bin/' || exit 5",
        "if printf '%s\\n' \"$names\" | grep -Eq '(^/|(^|/)\\.\\.(/|$))'; then exit 5; fi",
        "if printf '%s\\n' \"$names\" | grep -q '\\\\'; then exit 5; fi",
        "/system/bin/unzip -t \"$zip\" >/dev/null 2>&1 || exit 5",
        "if pidof com.oplus.camera >/dev/null 2>&1; then am force-stop com.oplus.camera >/dev/null 2>&1; fi",
        "ksud=/data/adb/ksu/bin/ksud",
        "if [ ! -x \"$ksud\" ]; then ksud=/data/adb/usk/bin/ksud; fi",
        "if [ ! -x \"$ksud\" ]; then ksud=$(command -v ksud 2>/dev/null) || true; fi",
        "[ -n \"$ksud\" ] && [ -x \"$ksud\" ] || exit 4",
        "may_exist=1",
        "\"$ksud\" module install \"$zip\"",
        "[ -f \"$new/module.prop\" ] || exit 5",
        "grep -q '^id=lafa_look$' \"$new/module.prop\" || exit 5",
        "if [ -n \"$(find \"$new\" -type l 2>/dev/null)\" ]; then echo 'module-install: symlink in staged module' >&2; exit 5; fi",
        "mkdir -p \"$new/config\" || exit 2",
        "for f in $flags; do",
        "  if [ -f \"$backup/$f\" ]; then cp -p \"$backup/$f\" \"$new/config/$f\" || exit 6; fi",
        "done",
        "for f in \"$new\"/*.sh \"$new\"/bin/*.sh; do",
        "  if [ -e \"$f\" ]; then",
        "    chmod 755 \"$f\" || exit 6",
        "    [ -x \"$f\" ] || exit 6",
        "  fi",
        "done",
        "ok=1",
        "rm -f \"$zip\" || true",
        "echo 'module staged at /data/adb/modules_update/lafa_look; reboot required'",
    ])
    return Plan("module-install", ("shell", "su -c " + shlex.quote(script)), True)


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
    relabel.add_argument("profile", choices=["vendor-bind", "lsposed-file"])
    restore = sub.add_parser("restore-file")
    restore.add_argument("path")
    marker = sub.add_parser("marker")
    marker.add_argument("name")
    marker.add_argument("state", choices=["on", "off"])
    prefs = sub.add_parser("module-prefs-replace")
    prefs.add_argument("target")
    prefs.add_argument("temporary")
    flag = sub.add_parser("module-flag")
    flag.add_argument("name")
    flag.add_argument("state", choices=["on", "off"])
    install = sub.add_parser("module-install")
    install.add_argument("zip_path")
    install.add_argument("sha256")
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
        elif ns.kind == "marker":
            inner = build_marker(ns.name, ns.state)
            plan = Plan(inner.operation, ("adb", *inner.argv), inner.camera)
        elif ns.kind == "restore-file":
            inner = build_restore(ns.path)
            plan = Plan(inner.operation, ("adb", *inner.argv), True)
        elif ns.kind == "module-prefs-replace":
            inner = build_module_prefs_replace(ns.target, ns.temporary)
            plan = Plan(inner.operation, ("adb", *inner.argv), inner.camera)
        elif ns.kind == "module-flag":
            inner = build_module_flag(ns.name, ns.state)
            plan = Plan(inner.operation, ("adb", *inner.argv), inner.camera)
        elif ns.kind == "module-install":
            inner = build_module_install(ns.zip_path, ns.sha256)
            plan = Plan(inner.operation, ("adb", *inner.argv), inner.camera)
        else:
            # 兜底必须显式拒绝：新增子命令忘了写 elif 时，不能静默跑成 restorecon。
            deny(f"未知子命令：{ns.kind}")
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
