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
    ["adb", "shell", "su -c 'find /data -type f -exec chcon u:object_r:vendor_configs_file:s0 {} +'"],
]
RELABEL_OK = [
    "/data/adb/lafa_palette/basictone/lmt/Photo/Sensor0/LMTLut0",
    "/data/adb/modules/lafa_look/payload/master/master64_luma.lmt",
    "/data/adb/modules/lafa_look/payload/hp/camera_unit_feature_config.protobuf",
]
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
ALLOWED = [
    (["shell", "su -c 'ls -l /data/adb/modules/lafa_look'"], "root-read"),
    (["shell", "input", "tap", "500", "500"], "camera-ui"),
    (["devices"], "read"),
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

    for argv, expected in ALLOWED:
        try:
            plan = gateway.build_adb(argv)
        except gateway.Denied as exc:
            failures.append(" allowed command denied: " + repr(argv) + " " + str(exc))
            continue
        if plan.operation != expected:
            failures.append(" allowed operation mismatch: " + repr(argv))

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

    if failures:
        print("DEVICE_SAFETY_TEST_FAILED")
        for item in failures:
            print("  " + item)
        return 1
    print("device safety regression: PASS")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
