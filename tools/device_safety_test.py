#!/usr/bin/env python3
"""OmniCam 设备安全回归：事故命令必须拒绝，拒绝时不得有任何进程调用。

覆盖：命令白名单、relabel 精确单文件清单 + chcon -h、restore-file 路径、
--check 零进程、以及 camera/relabel/restore 直接 --execute 的租约强制。
测试只注入 runner，绝不连接手机。
"""
from __future__ import annotations

import importlib.util
import os
from pathlib import Path
import re
import subprocess
from subprocess import CompletedProcess
import sys
import tempfile
import time
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("device_gateway", ROOT / "tools" / "device_gateway.py")
gateway = importlib.util.module_from_spec(spec)
sys.modules["device_gateway"] = gateway
spec.loader.exec_module(gateway)

INCIDENTS = [
    ["adb", "shell", "su -c 'chcon -R u:object_r:vendor_configs_file:s0 /'"],
    ["adb", "shell", "su -c 'restorecon -R /data'"],
    ["adb", "shell", "su -c 'restorecon -R /data/adb/modules/lafa_look'"],
    ["adb", "exec-out", "su -c 'restorecon -RF /data'"],
    ["adb", "-s", "SERIAL", "shell", "su -c 'ls /'"],
    ["adb", "root"],
    ["adb", "remount"],
    ["adb", "reboot", "bootloader"],
    ["adb", "disable-verity"],
    ["adb", "shell", "toybox chcon u:object_r:vendor_configs_file:s0 /"],
    ["adb", "shell", "busybox chcon u:object_r:vendor_configs_file:s0 /"],
    ["adb", "shell", "su 0 sh"],
    ["adb", "shell", "su -c 'sh /data/adb/modules/lafa_look/bin/uninstall.sh'"],
    ["adb", "shell", "su -c 'rm -rf /data/local/tmp/x'"],
    ["adb", "shell", "su -c 'rm -f /sdcard/DCIM/Camera/IMG.jpg'"],
    ["adb", "shell", "logcat -f /data/local/tmp/log.txt"],
    ["adb", "shell", "am start -n com.oplus.camera/.Camera -n com.oplus.camera/.Camera"],
    ["adb", "shell", "input tap 500 500; ls /"],
    ["adb", "shell", "su -c 'ls; chcon u:object_r:vendor_configs_file:s0 /'"],
    ["adb", "shell", "su -c 'cat > /data/local/tmp/x'"],
    # M4：裸 touch 仍然没有入口，marker 只能走专用的 marker 子命令。
    ["adb", "shell", "su", "-c", "touch /data/user/0/com.oplus.camera/files/jiege/pop_base_filter"],
    ["adb", "shell", "su", "-c", "rm -f /data/user/0/com.oplus.camera/files/jiege/pop_base_filter"],
    ["adb", "push", "tools/phone.sh",
     "/data/user/0/com.oplus.camera/files/jiege/pop_base_filter"],
    ["adb", "push", "tools/phone.sh", "/sdcard/Download/test.apk"],
    ["adb", "push", "tools/phone.sh", "/sdcard/DCIM/Camera/omnicam_x.jpg"],
    ["adb", "push", "tools/phone.sh", "/sdcard/Download/omnicam_x/../x"],
    ["adb", "push", "tools/phone.sh", "/sdcard/Android/data/omnicam_x.apk"],
    ["adb", "push", "tools/phone.sh", "/data/adb/omnicam_x.apk"],
    ["adb", "shell", "su -c 'find /data -type f -exec chcon u:object_r:vendor_configs_file:s0 {} +'"],
    # M1：POP 开关入口只接受 on/off/status 一个参数，其余一律拒绝。
    ["adb", "shell", "su", "-M", "-c", "sh /data/adb/modules/lafa_look/bin/toggle-pop.sh"],
    ["adb", "shell", "su", "-M", "-c", "sh /data/adb/modules/lafa_look/bin/toggle-pop.sh reset"],
    ["adb", "shell", "su", "-M", "-c", "sh /data/adb/modules/lafa_look/bin/toggle-pop.sh on extra"],
    ["adb", "shell", "su", "-M", "-c", "sh /data/adb/modules/lafa_look/bin/toggle-pop.sh /data/local/tmp/x"],
    ["adb", "shell", "su", "-M", "-c", "sh /data/adb/modules/lafa_look/bin/pop_off.sh --force"],
]
RELABEL_OK = [
    "/data/adb/lafa_palette/basictone/lmt/Photo/Sensor0/LMTLut0",
    "/data/adb/modules/lafa_look/payload/master/master64_luma.lmt",
    "/data/adb/modules/lafa_look/payload/hp/camera_unit_feature_config.protobuf",
]
# 模块偏好镜像（M3.1）：uuid 段随用户存储变化，其余逐字固定。
MODULE_PREFS_OK = ("/data/misc/apexdata/799e99b3-4b10-4550-b855-702e2645a75a"
                   "/prefs/local.zk.camera/module_settings.xml")
MODULE_PREFS_DENY = [
    "/data/misc/apexdata/prefs/local.zk.camera/module_settings.xml",
    "/data/misc/apexdata/notauuid/prefs/local.zk.camera/module_settings.xml",
    "/data/misc/apexdata/799e99b3-4b10-4550-b855-702e2645a75a/prefs/local.zk.camera",
    "/data/misc/apexdata/799e99b3-4b10-4550-b855-702e2645a75a/prefs/local.zk.camera/",
    "/data/misc/apexdata/799e99b3-4b10-4550-b855-702e2645a75a/prefs/local.jiege.camera/module_settings.xml",
    "/data/misc/apexdata/799e99b3-4b10-4550-b855-702e2645a75a/prefs/local.zk.camera/prefs.xml",
    "/data/misc/apexdata/799e99b3-4b10-4550-b855-702e2645a75a/prefs/local.zk.camera/../module_settings.xml",
    "/data/user/0/local.zk.camera/shared_prefs/module_settings.xml",
    "/data/misc/apexdata/799e99b3-4b10-4550-b855-702e2645a75a/prefs/local.zk.camera/module_settings.xml.bak",
]
MODULE_PREFS_TEMP_OK = "/data/local/tmp/omnicam_module_settings_deadbeef.xml"
MODULE_PREFS_TEMP_DENY = [
    "/data/local/tmp/omnicam_module_settings.xml",
    "/data/local/tmp/omnicam_module_settings_12345678",
    "/data/local/tmp/omnicam_module_settings_zzzzzzzz.xml",
    "/data/local/tmp/omnicam_module_settings_12345678.xml.bak",
    "/data/local/tmp/../omnicam_module_settings_12345678.xml",
    "/sdcard/omnicam_module_settings_12345678.xml",
    "/data/local/tmp/omnicam_module_settings_12345678.xml/",
]
MODULE_INSTALL_ZIP_OK = "/data/local/tmp/omnicam_module_update_deadbeef.zip"
MODULE_INSTALL_SHA_OK = "a" * 64
MODULE_INSTALL_ZIP_DENY = [
    "/data/local/tmp/x.zip",
    "/sdcard/Download/omnicam_module_update_deadbeef.zip",
    "/data/local/tmp/omnicam_module_update_deadbeef.zip.bak",
    "/data/local/tmp/../omnicam_module_update_deadbeef.zip",
    "/data/local/tmp/omnicam_module_update_zzzzzzzz.zip",
]
MODULE_INSTALL_SHA_DENY = ["", "A" * 64, "a" * 63, "a" * 65, "g" * 64]
RELABEL_DENY = [
    ("/", "vendor-bind"),
    ("/data", "vendor-bind"),
    ("/data/", "vendor-bind"),
    ("/data/local/tmp/omnicam.file", "vendor-bind"),
    ("/data/local/tmp/../x", "vendor-bind"),
    ("/data/local/tmp//x", "vendor-bind"),
    ("/data/local/tmp/x/", "vendor-bind"),
    ("--reference=/x", "vendor-bind"),
    ("/data/adb/lafa_palette/basictone/lmt/Photo/Sensor0/LMTLut1", "vendor-bind"),
    ("/data/adb/modules/lafa_look/payload/glow/overlay.png", "vendor-bind"),
    ("/data/adb/modules/lafa_look/payload", "vendor-bind"),
]
RESTORE_OK = "/data/user/0/com.oplus.camera/files/jiege/glow/overlay.png"
RESTORE_DENY = [
    "/data/user/0/com.oplus.camera/files",
    "/data/user/0/com.oplus.camera/files/",
    "/data/user/0/com.oplus.camera/files2/x",
    "/data/user/0/com.oplus.camera/files/../x",
    "/data/user/0/com.oplus.camera/files//x",
    "/data/user/0/com.oplus.camera/files/x/",
    "/data/local/tmp/x",
    "--reference=/data/user/0/com.oplus.camera/files/x",
]
# M4：POP 标记通道只接受固定白名单里的名字，off 用 rm -f，两者都必须持租约。
# 这里**写死字面量**而不是引用实现常量——否则实现把 /jiege 打成 /jieke，测试仍然全绿，
# 而那正是本通道唯一的安全契约（独立审查 MUST-2）。
MARKER_ROOT_EXPECTED = "/data/user/0/com.oplus.camera/files/jiege"
MARKER_NAMES_EXPECTED = frozenset({
    "no_pop",
    "pop_adjust_capture_off", "pop_adjust_gl_off", "pop_adjust_preview_off", "pop_adjust_probe",
    "pop_base_filter", "pop_base_probe", "pop_beauty_force_support", "pop_beauty_probe",
    "pop_live", "pop_open", "pop_probe_cycle", "pop_probe_lut", "pop_probe_nolut",
    "pop_read", "pop_sdr_force", "pop_shutter_geometry", "pop_trace",
    "pop_vendor_frame", "pop_wm",
})
MARKER_OK = [("pop_base_filter", "on"), ("pop_shutter_geometry", "on"),
             ("pop_base_filter", "off"), ("no_pop", "on")]
MARKER_DENY = [
    ("pop_state", "on"),                       # 模块自写镜像，不是可翻的 marker
    ("pop_unknown", "on"),
    ("../pop_base_filter", "on"),
    ("/data/user/0/com.oplus.camera/files/jiege/pop_base_filter", "on"),
    ("pop_base_filter", "toggle"),
    ("pop_base_filter", ""),
    ("", "on"),
    ("pop_base_filter ", "on"),
    ("POP_BASE_FILTER", "on"),
    # M5.6：只有入口 marker 放行；前置请求探针仍不在白名单，避免前摄链再叠一个变量。
    ("pop_beauty_front_probe", "on"),
]
ALLOWED = [
    (["shell", "su -c 'ls -l /data/adb/modules/lafa_look'"], "root-read"),
    (["shell", "input", "tap", "500", "500"], "camera-ui"),
    (["devices"], "read"),
    # M1：POP 开关入口经网关只允许这一个脚本 + on/off/status，且判为相机操作。
    (["shell", "su", "-M", "-c", "sh /data/adb/modules/lafa_look/bin/toggle-pop.sh status"], "module-apply"),
    (["shell", "su", "-M", "-c", "sh /data/adb/modules/lafa_look/bin/toggle-pop.sh off"], "module-apply"),
    (["push", "tools/phone.sh", "/sdcard/Download/omnicam_test.apk"], "bounded-push"),
    (["push", "tools/phone.sh", "/sdcard/Download/ui_test.png"], "bounded-push"),
    (["push", "tools/phone.sh", "/sdcard/omnicam_test.apk"], "bounded-push"),
]


def run_main(argv: list[str]) -> tuple[int, object]:
    runner = patch.object(gateway.subprocess, "run", autospec=True)
    with patch.object(gateway, "adb_binary", return_value="/tmp/device-safety-fake-adb"), \
            patch.object(gateway.sys, "argv", argv), runner as calls:
        calls.return_value = CompletedProcess(args=argv, returncode=0, stdout=b"", stderr=b"")
        return gateway.main(), calls


def write_lease(path: Path, owner: str, expires: int) -> None:
    path.write_text(f"owner={owner}\nexpires={expires}\n", encoding="utf-8")


def main() -> int:
    failures: list[str] = []

    for argv in INCIDENTS:
        try:
            gateway.build_adb(argv[1:] if argv[0] == "adb" else argv)
            failures.append(" unexpectedly allowed: " + repr(argv))
        except gateway.Denied:
            rc, calls = run_main(["x", "--execute", *argv])
            if rc != 126 or calls.call_count:
                failures.append(" deny did not fail closed: " + repr(argv))

    for path, profile in RELABEL_DENY:
        try:
            gateway.build_relabel(path, profile)
            failures.append(" relabel unexpectedly allowed: " + repr(path))
        except gateway.Denied:
            pass

    for path in RELABEL_OK:
        plan = gateway.build_relabel(path, "vendor-bind")
        rendered = " ".join(plan.argv)
        if plan.operation != "single-file-relabel" or "-R" in plan.argv or "chcon -h " not in rendered:
            failures.append(" relabel allowlist/chcon -h plan changed: " + path)

    # 模块偏好镜像：只允许 lsposed-file 配置下的那一个精确文件名。
    prefs_plan = gateway.build_relabel(MODULE_PREFS_OK, "lsposed-file")
    if ("chcon -h u:object_r:lsposed_file:s0 " + MODULE_PREFS_OK) not in " ".join(prefs_plan.argv):
        failures.append(" module prefs relabel plan changed")
    for path in MODULE_PREFS_DENY:
        try:
            gateway.build_relabel(path, "lsposed-file")
            failures.append(" module prefs relabel unexpectedly allowed: " + repr(path))
        except gateway.Denied:
            pass
    # 两个配置不能互相越界：prefs 不能被标成 vendor-bind，payload 不能被标成 lsposed-file。
    for path, profile in ((MODULE_PREFS_OK, "vendor-bind"),
                          (RELABEL_OK[0], "lsposed-file")):
        try:
            gateway.build_relabel(path, profile)
            failures.append(" relabel profile cross-allowed: " + repr((path, profile)))
        except gateway.Denied:
            pass
    try:
        gateway.build_relabel(MODULE_PREFS_OK, "unknown-profile")
        failures.append(" unknown relabel profile allowed")
    except gateway.Denied:
        pass

    # 模块设置镜像写入：只允许那一个镜像路径 + 专用临时 XML；写前停模块 App，写后停相机。
    prefs_plan = gateway.build_module_prefs_replace(MODULE_PREFS_OK, MODULE_PREFS_TEMP_OK)
    rendered = " ".join(prefs_plan.argv)
    if prefs_plan.operation != "module-prefs-replace" or not prefs_plan.camera:
        failures.append(" module prefs replace operation/camera changed")
    for needle in (MODULE_PREFS_OK, "am force-stop local.zk.camera",
                   "am force-stop com.oplus.camera", "stat -c", "cat ",
                   "cp -p", "trap cleanup EXIT", "pidof", "tmp_dir_uid"):
        if needle not in rendered:
            failures.append(" module prefs replace plan missing: " + needle)
    for bad_target in MODULE_PREFS_DENY:
        try:
            gateway.build_module_prefs_replace(bad_target, MODULE_PREFS_TEMP_OK)
            failures.append(" module prefs replace unexpectedly allowed target: " + repr(bad_target))
        except gateway.Denied:
            pass
    for bad_tmp in MODULE_PREFS_TEMP_DENY:
        try:
            gateway.build_module_prefs_replace(MODULE_PREFS_OK, bad_tmp)
            failures.append(" module prefs replace unexpectedly allowed temp: " + repr(bad_tmp))
        except gateway.Denied:
            pass

    # 模块 flag 只允许 hp / xpan 的 on/off；POP 必须走 toggle-pop.sh。
    for name in ("hp", "xpan"):
        for state in ("on", "off"):
            flag_plan = gateway.build_module_flag(name, state)
            rendered = " ".join(flag_plan.argv)
            want = "touch " if state == "on" else "rm -f "
            if flag_plan.operation != "module-flag-set" or not flag_plan.camera:
                failures.append(" module flag plan operation/camera changed: " + repr((name, state)))
            if want + "/data/adb/modules/lafa_look/config/" + name not in rendered:
                failures.append(" module flag plan shape changed: " + rendered)
    for name, state in (("pop", "on"), ("hp", "true"), ("", "on"),
                        ("../hp", "on"), ("hp", ""), ("hp", "toggle")):
        try:
            gateway.build_module_flag(name, state)
            failures.append(" module flag unexpectedly allowed: " + repr((name, state)))
        except gateway.Denied:
            pass

    # 模块 zip 安装：只接受固定临时 zip + sha256；ksud 暂存，回填 config 开关。
    install_plan = gateway.build_module_install(MODULE_INSTALL_ZIP_OK, MODULE_INSTALL_SHA_OK)
    rendered = " ".join(install_plan.argv)
    if install_plan.operation != "module-install" or not install_plan.camera:
        failures.append(" module install plan operation/camera changed")
    for needle in (MODULE_INSTALL_ZIP_OK, MODULE_INSTALL_SHA_OK, "ksud",
                   "module install", "/data/adb/modules_update/lafa_look",
                   "sha256sum", "chmod 755", "$old/config/$f", "$new/config/$f",
                   "reboot required", "zipinfo -1", "unzip -p", "unzip -t",
                   "may_exist", "rollback failed", "symlink in staged module",
                   "[ -x \"$f\" ]"):
        if needle not in rendered:
            failures.append(" module install plan missing: " + needle)
    for bad_zip in MODULE_INSTALL_ZIP_DENY:
        try:
            gateway.build_module_install(bad_zip, MODULE_INSTALL_SHA_OK)
            failures.append(" module install unexpectedly allowed zip: " + repr(bad_zip))
        except gateway.Denied:
            pass
    for bad_sha in MODULE_INSTALL_SHA_DENY:
        try:
            gateway.build_module_install(MODULE_INSTALL_ZIP_OK, bad_sha)
            failures.append(" module install unexpectedly allowed sha: " + repr(bad_sha))
        except gateway.Denied:
            pass

    plan = gateway.build_restore(RESTORE_OK)
    rendered = " ".join(plan.argv)
    if plan.operation != "single-file-restore" or "restorecon " not in rendered or "-R" in plan.argv:
        failures.append(" valid restore plan changed")
    for path in RESTORE_DENY:
        try:
            gateway.build_restore(path)
            failures.append(" restore unexpectedly allowed: " + repr(path))
        except gateway.Denied:
            pass

    # M4：根路径与名单必须与字面量**双向**一致，任何一侧被改都要红。
    if gateway.MARKER_ROOT != MARKER_ROOT_EXPECTED:
        failures.append(" marker root drifted: " + repr(gateway.MARKER_ROOT))
    if gateway.MARKERS != MARKER_NAMES_EXPECTED:
        failures.append(" marker whitelist drifted: missing=%s extra=%s"
                        % (sorted(MARKER_NAMES_EXPECTED - gateway.MARKERS),
                           sorted(gateway.MARKERS - MARKER_NAMES_EXPECTED)))
    if set(gateway.MARKER_STATES) != {"on", "off"}:
        failures.append(" marker states drifted: " + repr(sorted(gateway.MARKER_STATES)))
    for name in gateway.MARKERS:
        if not re.fullmatch(r"[a-z0-9_]{1,48}", name):
            failures.append(" marker name outside [a-z0-9_]: " + repr(name))

    # M4：marker 计划形状——on 用 touch、off 用 rm -f，路径由网关拼死，且都是相机操作。
    # 对**全部**白名单逐个跑，不是只跑三个样本（审查场景 B）。
    for name in sorted(gateway.MARKERS):
        for state in ("on", "off"):
            plan = gateway.build_marker(name, state)
            rendered = " ".join(plan.argv)
            want = "touch " if state == "on" else "rm -f "
            if plan.operation != "marker-set" or not plan.camera:
                failures.append(" marker plan operation/camera changed: " + repr((name, state)))
            if want not in rendered or (MARKER_ROOT_EXPECTED + "/" + name) not in rendered:
                failures.append(" marker plan shape changed: " + rendered)
            if " -r " in rendered or " -R " in rendered:
                failures.append(" marker plan grew a recursive flag: " + rendered)

    for name, state in MARKER_DENY:
        try:
            gateway.build_marker(name, state)
            failures.append(" marker unexpectedly allowed: " + repr((name, state)))
        except gateway.Denied:
            pass

    for argv, expected in ALLOWED:
        try:
            plan = gateway.build_adb(argv)
        except gateway.Denied as exc:
            failures.append(" allowed command denied: " + repr(argv) + " " + str(exc))
            continue
        if plan.operation != expected:
            failures.append(" allowed operation mismatch: " + repr(argv))

    plan = gateway.build_adb(["shell", "su", "-M", "-c",
                             "sh /data/adb/modules/lafa_look/bin/toggle-pop.sh off"])
    rendered = " ".join(plan.argv)
    if not plan.camera or "su -M -c " not in rendered or "toggle-pop.sh off" not in rendered:
        failures.append(" toggle-pop plan shape changed: " + rendered)

    with tempfile.TemporaryDirectory() as tmp:
        lease = Path(tmp) / "phone.lease"
        env = {
            "DSH_SESSION_ID": "",
            "OMNICAM_OWNER": "test-owner",
            "OMNICAM_LEASE_OWNER": "",
            "OMNICAM_LEASE": str(lease),
        }
        with patch.dict(os.environ, env, clear=False):
            rc, calls = run_main(["x", "--check", "adb", "shell", "input", "tap", "500", "500"])
            if rc != 0 or calls.call_count:
                failures.append(" --check valid camera plan spawned a process")

            rc, calls = run_main(["x", "--check", "adb", "reboot"])
            if rc != 126 or calls.call_count:
                failures.append(" --check denied path did not fail closed")

            rc, calls = run_main(["x", "--execute", "adb", "shell", "input", "tap", "500", "500"])
            if rc != 126 or calls.call_count:
                failures.append(" direct camera execute without lease was not denied")

            rc, calls = run_main(["x", "--execute", "restore-file", RESTORE_OK])
            if rc != 126 or calls.call_count:
                failures.append(" direct restore execute without lease was not denied")

            rc, calls = run_main(["x", "--execute", "relabel-file", RELABEL_OK[0], "vendor-bind"])
            if rc != 126 or calls.call_count:
                failures.append(" direct relabel execute without lease was not denied")

            rc, calls = run_main(["x", "--execute", "marker", "pop_base_filter", "on"])
            if rc != 126 or calls.call_count:
                failures.append(" direct marker execute without lease was not denied")

            rc, calls = run_main(["x", "--execute", "module-prefs-replace",
                                  MODULE_PREFS_OK, MODULE_PREFS_TEMP_OK])
            if rc != 126 or calls.call_count:
                failures.append(" direct module prefs replace without lease was not denied")

            rc, calls = run_main(["x", "--execute", "module-flag", "hp", "on"])
            if rc != 126 or calls.call_count:
                failures.append(" direct module flag without lease was not denied")

            rc, calls = run_main(["x", "--execute", "module-install",
                                  MODULE_INSTALL_ZIP_OK, MODULE_INSTALL_SHA_OK])
            if rc != 126 or calls.call_count:
                failures.append(" direct module install without lease was not denied")

            write_lease(lease, "other-window", int(time.time()) + 600)
            rc, calls = run_main(["x", "--execute", "adb", "shell", "input", "tap", "500", "500"])
            if rc != 126 or calls.call_count:
                failures.append(" camera execute with foreign lease was not denied")

            write_lease(lease, "test-owner", int(time.time()) - 1)
            rc, calls = run_main(["x", "--execute", "adb", "shell", "input", "tap", "500", "500"])
            if rc != 126 or calls.call_count:
                failures.append(" camera execute with expired lease was not denied")

            write_lease(lease, "test-owner", int(time.time()) + 600)
            rc, calls = run_main(["x", "--execute", "adb", "shell", "input", "tap", "500", "500"])
            if rc != 0 or calls.call_count != 1:
                failures.append(" camera execute with valid lease did not make one runner call")
            elif calls.call_args[0][0][0] != "/tmp/device-safety-fake-adb" or \
                    calls.call_args[1]["shell"] is not False:
                failures.append(" camera execute did not use injected runner with shell=False")

            rc, calls = run_main(["x", "--execute", "restore-file", RESTORE_OK])
            if rc != 0 or calls.call_count != 1:
                failures.append(" restore execute with valid lease did not make one runner call")

            # M4：marker 在租约有效时才执行，只跑一次 runner，且 argv 必须是完整的
            # [adb, shell, "su -c 'touch|rm -f <根>/<名字>'"]——只断言 call_count 会让
            # "main 把 argv 拼坏"也全绿（审查场景 D）。
            for state, want in (("on", "touch "), ("off", "rm -f ")):
                rc, calls = run_main(["x", "--execute", "marker", "pop_base_filter", state])
                if rc != 0 or calls.call_count != 1:
                    failures.append(" marker %s execute with valid lease did not make one runner call" % state)
                    continue
                argv = calls.call_args[0][0]
                if len(argv) != 3 or argv[1] != "shell" or want not in argv[2]                         or (MARKER_ROOT_EXPECTED + "/pop_base_filter") not in argv[2]:
                    failures.append(" marker %s execute argv shape changed: %r" % (state, argv))

            rc, calls = run_main(["x", "--execute", "module-prefs-replace",
                                  MODULE_PREFS_OK, MODULE_PREFS_TEMP_OK])
            if rc != 0 or calls.call_count != 1:
                failures.append(" module prefs replace with valid lease did not make one runner call")
            else:
                argv = calls.call_args[0][0]
                if len(argv) != 3 or argv[1] != "shell"                     or MODULE_PREFS_OK not in argv[2]                     or "am force-stop local.zk.camera" not in argv[2]                     or "am force-stop com.oplus.camera" not in argv[2]:
                    failures.append(" module prefs replace execute argv shape changed: %r" % (argv,))

            rc, calls = run_main(["x", "--execute", "module-flag", "xpan", "off"])
            if rc != 0 or calls.call_count != 1:
                failures.append(" module flag with valid lease did not make one runner call")
            else:
                argv = calls.call_args[0][0]
                if len(argv) != 3 or argv[1] != "shell"                     or "rm -f /data/adb/modules/lafa_look/config/xpan" not in argv[2]:
                    failures.append(" module flag execute argv shape changed: %r" % (argv,))

            rc, calls = run_main(["x", "--execute", "module-install",
                                  MODULE_INSTALL_ZIP_OK, MODULE_INSTALL_SHA_OK])
            if rc != 0 or calls.call_count != 1:
                failures.append(" module install with valid lease did not make one runner call")
            else:
                argv = calls.call_args[0][0]
                if len(argv) != 3 or argv[1] != "shell"                     or MODULE_INSTALL_ZIP_OK not in argv[2]                     or "module install" not in argv[2]                     or "/data/adb/modules_update/lafa_look" not in argv[2]:
                    failures.append(" module install execute argv shape changed: %r" % (argv,))

            lease.unlink()
            rc, calls = run_main(["x", "--execute", "adb", "shell", "ls", "-l",
                                  "/data/adb/modules/lafa_look"])
            if rc != 0 or calls.call_count != 1:
                failures.append(" non-camera read without lease was not allowed")

            write_lease(lease, "test-owner", int(time.time()) + 600)
            apk = tempfile.NamedTemporaryFile(suffix=".apk", delete=False)
            apk.close()
            try:
                rc, calls = run_main(["x", "--execute", "adb", "install", "-r", apk.name])
            finally:
                Path(apk.name).unlink(missing_ok=True)
            if rc != 0 or calls.call_count != 1:
                failures.append(" execute did not make exactly one runner call")
            elif calls.call_args[0][0][0] != "/tmp/device-safety-fake-adb" or \
                    calls.call_args[1]["shell"] is not False:
                failures.append(" execute did not use injected runner with shell=False")

    # M4：phone.sh 层必须自己卡参数个数。只取 $1/$2 会把 --check 吞掉变成真写设备
    # （独立审查 MUST-1 / 场景 C）。这条纯 shell 调用在参数校验处就退出，不会碰 adb。
    phone = ROOT / "tools" / "phone.sh"
    for extra in (["--check"], ["on", "extra"], ["list", "x"]):
        completed = subprocess.run(
            ["bash", str(phone), "marker", "pop_base_filter", *extra],
            capture_output=True, text=True, env={**os.environ, "OMNICAM_LEASE": "/tmp/never-used-lease"})
        if completed.returncode != 2:
            failures.append(" phone.sh marker did not reject extra args %r (rc=%d)"
                            % (extra, completed.returncode))
    for args in (["module-prefs-replace", "only-one"],
                 ["module-flag", "hp"], ["module-flag", "hp", "on", "extra"],
                 ["module-install"], ["module-install", "a", "b"],
                 ["module-install-apply", "only-one"]):
        completed = subprocess.run(
            ["bash", str(phone), *args], capture_output=True, text=True,
            env={**os.environ, "OMNICAM_LEASE": "/tmp/never-used-lease"})
        if completed.returncode != 2:
            failures.append(" phone.sh %s did not reject wrong arg count (rc=%d)"
                            % (args[0], completed.returncode))

    if failures:
        print("DEVICE_SAFETY_TEST_FAILED")
        for item in failures:
            print("  " + item)
        return 1
    print("device safety regression: PASS")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
