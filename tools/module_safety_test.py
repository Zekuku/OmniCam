#!/usr/bin/env python3
"""Exercise module maintenance with host-only fixtures and fake Android commands."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]


class ModuleSafetyTest(unittest.TestCase):
    def setUp(self):
        fixture = tempfile.TemporaryDirectory(prefix="omnicam-module-test-")
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.env = dict(os.environ)

    def run_script(self, script, *args, **env):
        return subprocess.run(
            ["/bin/sh", script, *args], env={**self.env, **env}, cwd=self.root,
            text=True, capture_output=True, timeout=15,
        )

    def test_guard_snapshot_and_recovery_status(self):
        first = self.root / "first"
        second = self.root / "second"
        first.mkdir()
        second.mkdir()
        guard = self.root / "guard"
        script = self.root / "guard.sh"
        source = (ROOT / "module/lafa_guard/bin/guard.sh").read_text()
        source = source.replace("GUARD=/data/adb/lafa_guard", f"GUARD={guard}")
        source = source.replace('L1="/data/system', f'# L1="/data/system')
        source = source.replace('L2="/data/system', f'# L2="/data/system')
        source = source.replace("0:[1-7]", f"{os.getuid()}:[1-7]")
        stubs = r'''
L1="$FIRST $SECOND"
L2="$FIRST"
ls() {
  [ "$1" = -Zd ] || return 2
  [ "$2" != "$SECOND" ] || [ "${FAIL_BACKUP:-0}" = 0 ] || return 1
  printf 'u:object_r:%s:s0 %s\n' "${LABEL:-system_data_file}" "$2"
}
chcon() {
  printf '%s\n' "$*" >> "$CHCON_CALLS"
  [ "$3" != "$FIRST" ] || [ "${FAIL_RESTORE:-0}" = 0 ]
}
restorecon() {
  printf '%s\n' "$*" >> "$RESTORECON_CALLS"
  case "$*" in
    '-n -v '*)
      [ "${FAIL_CHECK:-0}" = 0 ] || { echo 'mock read failed' >&2; return 1; }
      [ "${DRIFT:-0}" = 0 ] || echo "SELinux: Relabeling $* from old to new." >&2
      ;;
    *) return 3 ;;
  esac
}
timeout() { shift; "$@"; }
'''
        script.write_text(source.replace('case "$1" in\n  early)', stubs + '\ncase "$1" in\n  early)'))
        calls = self.root / "chcon-calls"
        reads = self.root / "restorecon-calls"
        self.env.update(FIRST=str(first), SECOND=str(second), CHCON_CALLS=str(calls), RESTORECON_CALLS=str(reads))

        self.assertEqual(self.run_script(script, "backup", "one").returncode, 0)
        labels = guard / "snapshots/one/labels.txt"
        original = labels.read_text()
        self.assertEqual(len(original.splitlines()), 2)
        failed = self.run_script(script, "backup", "one", LABEL="new_type", FAIL_BACKUP="1")
        self.assertNotEqual(failed.returncode, 0)
        self.assertEqual(labels.read_text(), original)
        self.assertEqual(list(labels.parent.glob(".labels.*")), [])

        restored = self.run_script(script, "restore", "one", FAIL_RESTORE="1")
        self.assertNotEqual(restored.returncode, 0)
        self.assertIn(str(first), restored.stderr)
        self.assertEqual(calls.read_text().splitlines(), [f"-h {entry}" for entry in original.splitlines()])
        labels.write_text(original + "u:object_r:system_data_file:s0 /outside-list\n")
        calls.unlink()
        self.assertNotEqual(self.run_script(script, "restore", "one").returncode, 0)
        self.assertFalse(calls.exists())

        deep = self.run_script(script, "deep", DRIFT="1")
        self.assertEqual(deep.returncode, 0, deep.stderr)
        self.assertIn("labels differ (1)", (guard / "guard.log").read_text())
        self.assertEqual(reads.read_text().splitlines(), [f"-n -v -R -F -D {first}"])
        check = self.run_script(script, "check", FAIL_CHECK="1")
        self.assertNotEqual(check.returncode, 0)
        self.assertIn("ERROR", check.stdout)

    def test_logs_migration_worker_and_reused_tombstone(self):
        module = self.root / "module"
        bin_dir = module / "bin"
        bin_dir.mkdir(parents=True)
        (module / "config").mkdir()
        shutil.copyfile(ROOT / "module/lafa_look/bin/rotate_logs.awk", bin_dir / "rotate_logs.awk")
        logs = self.root / "logs"
        logs.mkdir(mode=0o755)
        (logs / "legacy.log").write_text("past logs")
        sources = self.root / "tombstones"
        sources.mkdir()
        tombstone = sources / "tombstone_00"
        tombstone.write_text("camera\nfirst crash\n")
        os.utime(tombstone, (1000, 1000))
        script = bin_dir / "logs.sh"
        source = (ROOT / "module/lafa_look/bin/logs.sh").read_text()
        source = source.replace("DIR=/data/adb/lafa_logs", f"DIR={logs}")
        source = source.replace("/system/bin/sh", "/bin/sh").replace("/data/tombstones", str(sources))
        source = source.replace("= 0:700", f"= {os.getuid()}:700")
        source = source.replace("/sdcard/DCIM/Camera", str(self.root / "pictures"))
        stubs = r'''
getprop() { :; }
dumpsys() { :; }
dmesg() { :; }
logcat() {
  printf 'CameraService mock camera entry\n'
  sleep 60
}
'''
        script.write_text(source.replace('# Serialize rotation', stubs + '\n# Serialize rotation'))
        self.addCleanup(self.run_script, script, "stop")

        self.assertEqual(self.run_script(script, "status").stdout.splitlines()[:2], ["stopped", "capture=enabled"])
        started = self.run_script(script, "start")
        self.assertEqual(started.returncode, 0, started.stderr)
        self.assertEqual(self.run_script(script, "status").stdout.splitlines()[:2], ["recording", "capture=enabled"])
        archive = next(self.root.glob("logs.previous.*"))
        self.assertEqual((archive / "logs/legacy.log").read_text(), "past logs")
        self.assertEqual(archive.stat().st_mode & 0o777, 0o700)
        self.assertEqual(logs.stat().st_mode & 0o777, 0o700)

        captured = logs / "tombstones/tombstone_00"
        self.assertEqual(captured.read_text(), "camera\nfirst crash\n")
        self.assertEqual(captured.stat().st_mode & 0o777, 0o600)
        tombstone.write_text("camera\nsecond crash\n")
        os.utime(tombstone, (2000, 2000))
        self.assertEqual(self.run_script(script, "grab").returncode, 0)
        self.assertEqual(captured.read_text(), "camera\nsecond crash\n")

        worker = int((logs / ".worker.pid").read_text().split()[0])
        self.assertEqual(self.run_script(script, "disable").returncode, 0)
        self.assertEqual(self.run_script(script, "status").stdout.splitlines()[:2], ["stopped", "capture=disabled"])
        self.assertFalse((logs / ".worker.pid").exists())
        cmdline = Path(f"/proc/{worker}/cmdline")
        self.assertNotIn(b"logs.sh", cmdline.read_bytes() if cmdline.exists() else b"")


if __name__ == "__main__":
    unittest.main()
