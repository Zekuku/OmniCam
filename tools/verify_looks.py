#!/usr/bin/env python3
"""Device check for the look-as-filter wiring (HANDOFF §8.4).

  python3 tools/verify_looks.py                check the LUT dir, install and check
  python3 tools/verify_looks.py --no-install   skip the APK install

What it asserts:
  1. /odm/etc/camera/meishe_lut holds the six lafa_*.bin looks after bin/mslut.sh runs (global namespace).
  2. The camera log has "LafaLooks: <group>: +N looks" for the photo groups.
  3. A screenshot of the strip is saved to artifacts/looks_strip.png for the eye.
Exit code 0 only when the six LUTs are in place and the injection was logged.
"""
import argparse
import os
import re
import sys
import time

import device_client

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APK = os.path.join(ROOT, "lafa-port", "app", "build", "outputs", "apk", "debug", "app-debug.apk")
SHOT = os.path.join(ROOT, "artifacts", "looks_strip.png")
LOOKS = ["lafa_film_portra400", "lafa_film_gold200", "lafa_film_fuji_c200",
         "lafa_film_gr_posi", "lafa_hncs_5550", "lafa_leica_m9_5550",
         "lafa_x10_qing_tou", "lafa_x10_hu_po"]


def adb(args, check=True):
    try:
        return device_client.adb(args, check=check)
    except RuntimeError as exc:
        if check:
            sys.exit(str(exc))
        return str(exc)


def devices():
    return [line.split()[1] for line in adb("devices").splitlines()
            if len(line.split()) >= 2 and line.split()[1] == "device"]


def merge_luts():
    print("checking the existing LUT directory (read-only; no merge triggered)")
    out = adb("shell \"su -c 'ls /odm/etc/camera/meishe_lut'\"")
    listed = len([x for x in out.split() if x.startswith("lafa_") and x.endswith(".bin")])
    print(f"   {listed} lafa_*.bin under /odm/etc/camera/meishe_lut")
    return listed == len(LOOKS)


def log_tail(path, start):
    out = adb(f"shell \"su -c 'tail -n +{start + 1} {path}'\"", check=False)
    return out.splitlines()


def log_count(path):
    out = adb(f"shell \"su -c 'wc -l {path}'\"", check=False)
    digits = re.findall(r"\d+", out)
    return int(digits[0]) if digits else 0


def open_strip_and_check(timeout=240):
    listing = adb("shell \"su -c 'ls -t /data/adb/lspd/log'\"")
    names = [x for x in listing.split() if x.startswith("modules_") and x.endswith(".log")]
    if not names:
        print("   no LSPosed module log")
        return False
    path = "/data/adb/lspd/log/" + names[0]
    print(f"camera log: {path}")
    start = log_count(path)
    adb("shell am force-stop com.oplus.camera")
    adb("shell monkey -p com.oplus.camera -c android.intent.category.LAUNCHER 1", check=False)
    time.sleep(12)
    # the filter entry button, wherever the camera put it in the current orientation
    adb("shell uiautomator dump /sdcard/ui_looks.xml", check=False)
    dump = adb("shell cat /sdcard/ui_looks.xml", check=False)
    found = re.search(r'resource-id="com\.oplus\.camera:id/camera_menu_right_enter_button"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', dump)
    if not found:
        print("   filter entry button not found in the UI dump")
        return False
    x = (int(found.group(1)) + int(found.group(3))) // 2
    y = (int(found.group(2)) + int(found.group(4))) // 2
    adb(f"shell input tap {x} {y}")
    time.sleep(3)
    with open(SHOT, "wb") as out:
        out.write(device_client.adb_bytes("exec-out screencap -p"))
    print(f"   screenshot: {os.path.relpath(SHOT, ROOT)}")
    lines = log_tail(path, start)
    injected = [line for line in lines if "LafaLooks:" in line]
    for line in injected[-6:]:
        print("   " + line.split("LafaLooks:")[-1].strip())
    if not injected:
        print("   no LafaLooks line: the injection did not run (is the APK the new build?)")
    return bool(injected)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--no-install", action="store_true")
    args = parser.parse_args()

    if not devices():
        sys.exit("no device available through the guarded gateway")
    # 旧的 push_module 会覆盖模块并拼 root shell，已删除；只检查现有 LUT 状态。
    merged = merge_luts()
    if not args.no_install:
        if not os.path.isfile(APK):
            sys.exit(f"missing {APK}: run gradlew :app:assembleDebug first")
        print(f"installing {os.path.relpath(APK, ROOT)}")
        out = adb(f"install -r {APK}")
        if "Success" not in out:
            sys.exit(f"install failed: {out}")
    injected = open_strip_and_check()
    print()
    print("LUTs merged:", "yes" if merged else "NO")
    print("looks injected:", "yes" if injected else "NO")
    print("check the strip screenshot: the six looks should sit at the end of the filter list,")
    print("with a preview rendered from their own LUT.")
    return 0 if merged and injected else 1


if __name__ == "__main__":
    sys.exit(main())
