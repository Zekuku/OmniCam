#!/usr/bin/env python3
"""Device check for HANDOFF §8.1: install the debug build and confirm the camera and gallery
resolve every symbol (Symbols.install logs one "resolved, missing" line per app process).

  python3 tools/verify_symbols.py                install, then check camera and gallery
  python3 tools/verify_symbols.py --no-install   only check (app already installed)
  python3 tools/verify_symbols.py --timeout 300  give DexKit's first search more time

Exit code 0 only when every checked section reports 0 missing.
"""
import argparse
import os
import re
import sys
import time

import device_client

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APK = os.path.join(ROOT, "lafa-port", "app", "build", "outputs", "apk", "debug", "app-debug.apk")
SECTION = re.compile(r"Symbols: (camera|gallery): (\d+) resolved, (\d+) missing")
APPS = [("camera", "com.oplus.camera", 312), ("gallery", "com.coloros.gallery3d", 31)]


def adb(args, check=True):
    try:
        return device_client.adb(args, check=check)
    except RuntimeError as exc:
        if check:
            sys.exit(str(exc))
        return str(exc)


def log_path():
    out = adb("shell \"su -c 'ls -t /data/adb/lspd/log'\"")
    names = [x for x in out.split() if x.startswith("modules_") and x.endswith(".log")]
    if not names:
        sys.exit("no LSPosed module log: is LSPosed installed and the module enabled?")
    return "/data/adb/lspd/log/" + names[0]


def log_count(path):
    """Number of lines already in the log, so only the new lines of this run are read."""
    out = adb(f"shell \"su -c 'wc -l {path}'\"", check=False)
    digits = re.findall(r"\d+", out)
    return int(digits[0]) if digits else 0


def log_lines(path, start=0):
    """Log lines from index `start` on; the log is root-only, so read it with su."""
    if start <= 0:
        out = adb(f"shell \"su -c 'cat {path}'\"", check=False)
        return out.splitlines()
    out = adb(f"shell \"su -c 'tail -n +{start + 1} {path}'\"", check=False)
    return out.splitlines()


def check(section, package, spec_keys, path, start, timeout):
    print(f"\n== {section}: launching {package}")
    adb(f"shell am force-stop {package}")
    adb(f"shell monkey -p {package} -c android.intent.category.LAUNCHER 1", check=False)
    deadline = time.time() + timeout
    seen = start
    while time.time() < deadline:
        lines = log_lines(path, seen)
        seen += len(lines)
        for line in lines:
            match = SECTION.search(line)
            if not match or match.group(1) != section:
                continue
            resolved, missing = int(match.group(2)), int(match.group(3))
            print(f"   {resolved} resolved, {missing} missing (spec has {spec_keys} symbols)")
            for entry in lines:
                if "  missing " in entry:
                    print("   " + entry.split("Symbols:")[-1].strip())
            ok = missing == 0
            print("   " + ("OK" if ok else "FAIL"))
            return ok
        time.sleep(2)
    print(f"   TIMEOUT after {timeout}s: no Symbols line for {section} in {path}")
    print("   hints: is the module enabled in LSPosed with this app in scope? does the log hold"
          " other lines of this process?")
    return False


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--no-install", action="store_true")
    parser.add_argument("--timeout", type=int, default=240)
    args = parser.parse_args()

    devices = [line.split()[1] for line in adb("devices").splitlines()
               if len(line.split()) >= 2 and line.split()[1] == "device"]
    if not devices:
        sys.exit("no device available through the guarded gateway")
    if not args.no_install:
        if not os.path.isfile(APK):
            sys.exit(f"missing {APK}: run gradlew :app:assembleDebug first")
        print(f"installing {os.path.relpath(APK, ROOT)}")
        out = adb(f"install -r {APK}")
        if "Success" not in out:
            sys.exit(f"install failed: {out}")

    path = log_path()
    print(f"log: {path}")
    start = log_count(path)
    failures = [section for section, package, keys in APPS
                if not check(section, package, keys, path, start, args.timeout)]
    print("\n" + ("ALL SECTIONS CLEAN" if not failures else "FAILED: " + ", ".join(failures)))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
