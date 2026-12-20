#!/usr/bin/env python3
"""Exercise module maintenance with host-only fixtures and fake Android commands."""

import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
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


class PopSafetyTest(unittest.TestCase):
    """POP 关/恢复流程（M1）：静态约束 + 主机 stub 行为测试，绝不连手机。"""

    MODULE = ROOT / "module/lafa_look"

    def setUp(self):
        fixture = tempfile.TemporaryDirectory(prefix="omnicam-pop-test-")
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.bin = self.root / "module/bin"
        self.config = self.root / "module/config"
        self.cam = self.root / "cam"
        self.stubs = self.root / "stubs"
        for path in (self.bin, self.config, self.cam / "databases", self.stubs):
            path.mkdir(parents=True)
        self.mountinfo = self.root / "mountinfo"
        self.calls = self.root / "calls"
        self.applied = self.config / "pop_applied"
        self.detail = self.config / "pop_detail"
        self.addCleanup(self._stop_logs)
        (self.stubs / "am").write_text("#!/bin/sh\nexec echo \"am $*\" >> \"$CALLS\"\n".replace("exec ", ""))
        (self.stubs / "pidof").write_text("#!/bin/sh\n[ -f \"$PIDOF_FILE\" ] && cat \"$PIDOF_FILE\" && exit 0\nexit 1\n")
        (self.stubs / "umount").write_text(
            "#!/bin/sh\n"
            "echo \"umount $*\" >> \"$CALLS\"\n"
            "t=$1\n[ \"$t\" = -l ] && t=$2\n"
            "case \"${UMOUNT_FAIL:-}\" in *\"$t\"*) exit 1;; esac\n"
            "awk -v t=\"$t\" '$5 != t' \"$MOUNTINFO\" > \"$MOUNTINFO.tmp\" && mv \"$MOUNTINFO.tmp\" \"$MOUNTINFO\"\n"
        )
        for name in ("am", "pidof", "umount"):
            (self.stubs / name).chmod(0o755)
        for name in ("hp.sh", "apply.sh", "master_sat.sh", "sc_lut.sh", "master_x10.sh"):
            helper = self.bin / name
            helper.write_text("#!/bin/sh\necho \"" + name + " $*\" >> \"$CALLS\"\nexit 0\n")
            helper.chmod(0o755)

    def _stop_logs(self):
        pass

    def env(self, **extra):
        merged = dict(os.environ)
        merged["PATH"] = str(self.stubs) + ":" + merged.get("PATH", "/usr/bin:/bin")
        merged.update(CALLS=str(self.calls), MOUNTINFO=str(self.mountinfo),
                      OMNICAM_MODDIR=str(self.root / "module"),
                      OMNICAM_CAMERA_DATA=str(self.cam),
                      OMNICAM_MOUNTINFO=str(self.mountinfo))
        merged.update(extra)
        return merged

    def run_pop(self, script, *args, **extra):
        return subprocess.run(["/bin/sh", str(self.MODULE / "bin" / script), *args],
                              env=self.env(**extra), cwd=str(self.root),
                              text=True, capture_output=True, timeout=20)

    def test_scripts_parse_and_never_recursive_relabel(self):
        for name in ("pop_on.sh", "pop_off.sh", "toggle-pop.sh"):
            path = self.MODULE / "bin" / name
            self.assertEqual(subprocess.run(["/bin/sh", "-n", str(path)]).returncode, 0, name)
            text = path.read_text()
            self.assertNotIn("chcon -R", text, name)
            self.assertNotIn("restorecon -R", text, name)
            self.assertNotIn("mode_data.db*", text, name)

    def test_expected_flag_and_receipt_ownership(self):
        on = (self.MODULE / "bin/pop_on.sh").read_text()
        off = (self.MODULE / "bin/pop_off.sh").read_text()
        toggle = (self.MODULE / "bin/toggle-pop.sh").read_text()
        for text in (on, off):
            # 只允许读 flag，不允许写/删：期望态归 App 与 toggle-pop.sh。
            self.assertNotIn('echo on > "$MODDIR/config/pop"', text)
            self.assertNotIn('rm -f "$MODDIR/config/pop"', text)
            self.assertNotIn('echo on > "$FLAG"', text)
        self.assertIn('echo on > "$FLAG"', toggle)
        self.assertIn('rm -f "$FLAG"', toggle)
        self.assertIn("failed-off", off)
        self.assertIn("failed-on", on)
        self.assertIn("pop_detail", off)
        self.assertIn("$DB-wal", off)
        self.assertIn("$DB-shm", off)
        self.assertIn("$DB-journal", off)

    def _mounts(self, lines):
        self.mountinfo.write_text("\n".join(lines) + "\n")

    def _mount_line(self, target, root):
        return f"42 34 254:42 {root} {target} rw,noatime - f2fs /dev/block/dm-42 rw"

    def _with_row(self):
        db = self.cam / "databases/mode_data.db"
        db.write_text("mode rows: retroCamera normal")
        return db

    def test_off_backs_up_then_drops_and_reports_off(self):
        db = self._with_row()
        self._mounts([
            self._mount_line("/odm/etc/camera/config/camera_unit_config", "/adb/pop/camera_unit_config"),
            self._mount_line("/odm/etc/camera/config/camera_unit_feature_config.protobuf", "/adb/pop/camera_unit_feature_config.protobuf"),
            self._mount_line("/odm/etc/camera/basictone", "/adb/pop/basictone"),
            self._mount_line("/odm/etc/camera/filters_lut", "/adb/pop/filters_lut"),
        ])
        result = self.run_pop("pop_off.sh", "--locked")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.applied.read_text().strip(), "off")
        self.assertFalse(self.detail.exists())
        self.assertFalse(db.exists())
        backups = list((self.config / "backup").glob("mode_data.db.*"))
        self.assertEqual(len(backups), 1)
        self.assertIn("retroCamera", backups[0].read_text())
        self.assertEqual(self.mountinfo.read_text().count("/odm/etc/camera/"), 0)
        self.assertIn("umount", self.calls.read_text())

    def test_off_keeps_library_when_backup_fails(self):
        db = self._with_row()
        (self.config / "backup").write_text("not a directory")
        self._mounts([self._mount_line("/odm/etc/camera/basictone", "/adb/pop/basictone")])
        result = self.run_pop("pop_off.sh", "--locked")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.applied.read_text().strip(), "failed-off")
        self.assertIn("backup", self.detail.read_text())
        self.assertTrue(db.exists())
        self.assertIn("/odm/etc/camera/basictone", self.mountinfo.read_text())

    def test_off_reports_failed_when_layer_stays(self):
        self._with_row()
        self._mounts([self._mount_line("/odm/etc/camera/basictone", "/adb/pop/basictone")])
        result = self.run_pop("pop_off.sh", "--locked", UMOUNT_FAIL="/odm/etc/camera/basictone")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.applied.read_text().strip(), "failed-off")
        self.assertIn("layers left", self.detail.read_text())
        # 顺序约束：模式行先被处理，坏入口不会因为撤层失败而留下
        self.assertFalse((self.cam / "databases/mode_data.db").exists())

    def test_off_is_idempotent_and_verify_only_does_not_touch_layers(self):
        self._mounts([])
        first = self.run_pop("pop_off.sh", "--locked")
        self.assertEqual(first.returncode, 0, first.stderr)
        self.assertEqual(self.applied.read_text().strip(), "off")
        second = self.run_pop("pop_off.sh", "--locked")
        self.assertEqual(second.returncode, 0, second.stderr)

    def test_on_reports_failed_when_pop_sh_fails(self):
        (self.bin / "pop.sh").write_text("#!/bin/sh\necho boom >&2\nexit 1\n")
        (self.bin / "pop.sh").chmod(0o755)
        self._mounts([])
        result = self.run_pop("pop_on.sh", "--locked")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.applied.read_text().strip(), "failed-on")
        self.assertIn("pop.sh failed", self.detail.read_text())

    def test_on_reports_failed_when_layers_do_not_verify(self):
        (self.bin / "pop.sh").write_text("#!/bin/sh\nexit 0\n")
        (self.bin / "pop.sh").chmod(0o755)
        self._mounts([])
        result = self.run_pop("pop_on.sh", "--locked")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.applied.read_text().strip(), "failed-on")
        self.assertIn("layer verify", self.detail.read_text())
        self.assertIn("--layers-only --locked", (self.MODULE / "bin/pop_on.sh").read_text())

    def test_status_reports_all_three_sources(self):
        self._mounts([])
        self.applied.write_text("failed-off\n")
        self.detail.write_text("off: verification failed\n")
        result = self.run_pop("toggle-pop.sh", "status")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("POP expected=off", result.stdout)
        self.assertIn("applied=failed-off", result.stdout)
        self.assertIn("mode_row=no", result.stdout)
        self.assertIn("off: verification failed", result.stdout)
    def test_pop_sh_four_binds_are_fatal(self):
        """S11：四层任何一层 bind 失败都必须 fail-fast，不能继续去动模式库。"""
        text = (self.MODULE / "bin/pop.sh").read_text()
        for target in ('/odm/etc/camera/config/camera_unit_config ', 'camera_unit_feature_config.protobuf ', 
                       '/odm/etc/camera/basictone ', '/odm/etc/camera/filters_lut '):
            lines = [l for l in text.splitlines() if "mount --bind" in l and target in l]
            self.assertEqual(len(lines), 1, target)
            self.assertIn("exit 1", lines[0], target)


# ---------------------------------------------------------------------------------------------
# POP M1.1 —— failure-first regression tests (docs/pop-m11-handoff-prompt.md)
#
# Host only. The production scripts are copied into a temporary module and every absolute path
# they mention is rewritten under that temporary root before the copy runs. The fake commands
# (mount/umount/am/pidof/chcon/restorecon/cp/dd/rm) log every call and refuse an absolute path
# outside the root, so a fixture bug surfaces as a test failure instead of touching the host.
# A test whose docstring says "预期 FAIL" is asserting a documented, still-unfixed gap: M1.2 turns
# the script/state-machine ones green, M2 turns the symbol ones green. See
# artifacts/pop-port/round1-m11/.
# ---------------------------------------------------------------------------------------------
class PopM11RegressionTest(unittest.TestCase):
    """POP M1.1：补 M1 剩余安全缺口的 host-only 回归，预期红=缺陷证据，不是 fixture 故障。"""

    MODULE = ROOT / "module/lafa_look"
    POP_DIR = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
    SYMBOLS = ROOT / "lafa-port/app/src/main/assets/symbols.json"
    LITERAL = re.compile(r'(?:findClass|findAndHookMethod)\(\s*"([^"]+)"')
    # The obfuscated class names the POP hooks still hardcode (M2.3/M2.4/M2.6 re-locate them).
    # nf.o2 left with M2.2 (the panel is found by fingerprint now), so it is not listed here.
    # 只减不增：co.l(M2.4)、hg.b/zf.u(M2.3)、eb.s/xq.f0$d(M2.6) 依次清零；空集不等于关检查，实扫仍须为 0。
    EXPECTED_CLASS_LITERALS = set()
    # Class literals with a documented symbol landing. symbols.json stores structural fingerprints,
    # not class names, so a literal cannot be looked up there; M2.4 fills this registry once the
    # re-located classes have a spec entry, and the test then stops requiring default-off.
    SYMBOL_LANDING = set()
    # M2.5 plan B: the required Shutter.* ids are read from PopShutterGeometry.java itself, so an id
    # added there later cannot silently skip this oracle.

    # ---- fixture ---------------------------------------------------------------------------

    def setUp(self):
        fixture = tempfile.TemporaryDirectory(prefix="omnicam-m11-")
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.module = self.root / "module"
        self.bin = self.module / "bin"
        self.config = self.module / "config"
        self.pop = self.root / "pop"
        self.odm = self.root / "odm/etc/camera"
        self.camera = self.root / "camera"
        self.stubs = self.root / "stubs"
        self.mountinfo = self.root / "mountinfo"
        self.calls = self.root / "calls"
        self.violations = self.root / "outside-root"
        for path in (self.bin, self.config, self.pop, self.stubs,
                     self.odm / "config", self.odm / "basictone/setting", self.odm / "basictone/lmt",
                     self.odm / "filters_lut", self.root / "odm/lib64",
                     self.camera / "databases", self.camera / "files"):
            path.mkdir(parents=True, exist_ok=True)
        # The stock trees pop.sh copies from (read-only in production).
        (self.odm / "filters_lut/preview.cube").write_text("stock cube\n")
        (self.odm / "basictone/setting/SimTool_Master.ini").write_text("stock LMT=1\n")
        (self.odm / "basictone/lmt/LMTLut0").write_text("stock lmt\n")
        self.mountinfo.write_text("")
        self.calls.write_text("")
        self.violations.write_text("")
        self._install_stubs()
        # Recovery-chain helpers recorded, never run.
        for name in ("hp.sh", "apply.sh", "master_sat.sh", "sc_lut.sh", "master_x10.sh", "master_lmt.sh"):
            helper = self.bin / name
            helper.write_text('#!/bin/sh\necho "' + name + ' $*" >> "$CALLS"\nexit 0\n')
            helper.chmod(0o755)

    def tearDown(self):
        destination = os.environ.get("OMNICAM_M11_LOG")
        if not destination:
            return
        with open(destination, "a", encoding="utf-8") as out:
            out.write("\n=== " + self.id() + " ===\n")
            out.write("-- calls --\n" + self.calls.read_text())
            out.write("-- mountinfo --\n" + self.mountinfo.read_text())
            if self.violations.read_text():
                out.write("-- OUTSIDE ROOT --\n" + self.violations.read_text())

    def _install_stubs(self):
        stubs = {
            "am": '#!/bin/sh\necho "am $*" >> "$CALLS"\nexit 0\n',
            "pidof": "#!/bin/sh\nexit 1\n",
            "chcon": '#!/bin/sh\necho "chcon $*" >> "$CALLS"\nexit 0\n',
            "restorecon": '#!/bin/sh\necho "restorecon $*" >> "$CALLS"\nexit 0\n',
            "mount": """#!/bin/sh
echo "mount $*" >> "$CALLS"
[ "$#" -ge 3 ] || exit 0
[ "$1" = "--bind" ] || exit 0
for a in "$2" "$3"; do
  case "$a" in
    /*) case "$a" in "$OMNI_ROOT"/*) ;; *) echo "mount outside root: $a" >> "$VIOLATIONS"; exit 9 ;; esac ;;
  esac
done
case " ${MOUNT_FAIL:-} " in
  *" $3 "*) exit 1 ;;
esac
# Mirror the bind: verify_on reads .built / the placeholder cube through the mount point.
if [ -d "$2" ]; then /bin/cp -a "$2"/. "$3"/ 2>/dev/null; else /bin/cp -f "$2" "$3" 2>/dev/null; fi
printf '42 34 254:42 %s %s rw,noatime - f2fs /dev/block/dm-42 rw\\n' "$2" "$3" >> "$MOUNTINFO"
exit 0
""",
            "umount": """#!/bin/sh
echo "umount $*" >> "$CALLS"
t=$1
[ "$t" = "-l" ] && t=$2
if [ -n "${UMOUNT_BUSY:-}" ]; then
  case " $UMOUNT_BUSY " in
    *" $t "*) [ "$1" = "-l" ] || exit 1 ;;
  esac
fi
case " ${UMOUNT_FAIL:-} " in
  *" $t "*) exit 1 ;;
esac
awk -v t="$t" '$5 != t' "$MOUNTINFO" > "$MOUNTINFO.tmp" && mv "$MOUNTINFO.tmp" "$MOUNTINFO"
exit 0
""",
            "cp": """#!/bin/sh
echo "cp $*" >> "$CALLS"
for a in "$@"; do
  case "$a" in
    /*) case "$a" in "$OMNI_ROOT"/*) ;; *) echo "cp outside root: $a" >> "$VIOLATIONS"; exit 9 ;; esac ;;
  esac
done
exec /bin/cp "$@"
""",
            "dd": """#!/bin/sh
echo "dd $*" >> "$CALLS"
for a in "$@"; do
  case "$a" in
    of=*) p=${a#of=}; case "$p" in "$OMNI_ROOT"/*) ;; *) echo "dd outside root: $a" >> "$VIOLATIONS"; exit 9 ;; esac ;;
    if=*) p=${a#if=}; case "$p" in "$OMNI_ROOT"/*) ;; *) echo "dd outside root: $a" >> "$VIOLATIONS"; exit 9 ;; esac ;;
  esac
done
exec /bin/dd "$@"
""",
            "rm": """#!/bin/sh
echo "rm $*" >> "$CALLS"
for a in "$@"; do
  case "$a" in
    /*) case "$a" in "$OMNI_ROOT"/*) ;; *) echo "rm outside root: $a" >> "$VIOLATIONS"; exit 9 ;; esac ;;
  esac
done
exec /bin/rm "$@"
""",
        }
        for name, body in stubs.items():
            path = self.stubs / name
            path.write_text(body)
            path.chmod(0o755)

    def env(self, **extra):
        merged = dict(os.environ)
        merged["PATH"] = str(self.stubs) + ":" + merged.get("PATH", "/usr/bin:/bin")
        merged.update(
            CALLS=str(self.calls), MOUNTINFO=str(self.mountinfo),
            VIOLATIONS=str(self.violations), OMNI_ROOT=str(self.root),
            OMNICAM_MODDIR=str(self.module), OMNICAM_CAMERA_DATA=str(self.camera),
            OMNICAM_MOUNTINFO=str(self.mountinfo),
        )
        merged.update(extra)
        return merged

    # Read-only or interpreter paths a staged script may still mention.
    ALLOWED_ABSOLUTE = {"/system/bin/sh", "/dev/null", "/proc/self/mountinfo"}
    # Real device roots a staged copy must never point at; a fragment such as "/filters_lut_extra/"
    # (the tail of "$SEED"/filters_lut_extra) is not one of these and is ignored.
    FORBIDDEN_ROOTS = ("/odm", "/data", "/proc", "/sys", "/vendor", "/product", "/system",
                       "/oem", "/mnt", "/storage", "/sdcard")
    ABSOLUTE = re.compile("(?:^|[\\s\"'=<>(])(/[A-Za-z0-9_./+-]+)")

    def stage(self, name):
        """Copy one production script under the temporary root and rewrite its absolute paths."""
        text = (self.MODULE / "bin" / name).read_text()
        for old, new in (
            ("/odm/etc/camera/", str(self.odm) + "/"),
            ("/odm/lib64/", str(self.root / "odm/lib64") + "/"),
            ("/data/user/0/com.oplus.camera", str(self.camera)),
            ("/data/adb/modules/lafa_look", str(self.module)),
            ("/data/adb/pop", str(self.pop)),
        ):
            text = text.replace(old, new)
        code = "\n".join(line for _, line in self.code_lines(text))
        leftover = sorted({
            path for path in (match.group(1) for match in self.ABSOLUTE.finditer(code))
            if path not in self.ALLOWED_ABSOLUTE
            and not path.startswith(str(self.root) + "/")
            and any(path == root or path.startswith(root + "/") for root in self.FORBIDDEN_ROOTS)
        })
        self.assertEqual(leftover, [],
                         name + " 改写后仍残留临时根之外的绝对路径（fixture 会碰真实路径）: "
                         + ", ".join(leftover))
        path = self.bin / name
        path.write_text(text)
        path.chmod(0o755)
        parsed = subprocess.run(["/bin/sh", "-n", str(path)], text=True, capture_output=True)
        self.assertEqual(parsed.returncode, 0, name + " 改写后 sh -n 失败: " + parsed.stderr)
        return path

    def run_staged(self, name, *args, **extra):
        return subprocess.run(["/bin/sh", str(self.bin / name), *args], env=self.env(**extra),
                              cwd=str(self.root), text=True, capture_output=True, timeout=60)

    def install_seed(self):
        seed = self.module / "payload/pop_seed"
        (seed / "setting_Retro").mkdir(parents=True)
        (seed / "filters_lut_extra").mkdir()
        (seed / "camera_unit_config").write_text("unit\n")
        (seed / "camera_unit_feature_config.protobuf").write_text("feature\n")
        (seed / "setting_Retro/SimTool_Master.ini").write_text("LMT=0\n")
        (seed / "filters_lut_extra/bt709_srgb_to_p3_srgb_3dlut_light.cube").write_text("cube\n")
        self.seed_meishe_bind()

    def seed_meishe_bind(self):
        """M1.2-C.9: the camera-visible meishe_lut mirrors $MODDIR/meishe_lut and shows in mountinfo.

        pop.sh only writes the bind source and then proves the rewrite through the mounted path, so
        the fixture makes the target a symlink to the staging dir and pre-seeds the bind line.
        """
        target = self.odm / "meishe_lut"
        merge = self.module / "meishe_lut"
        merge.mkdir(parents=True, exist_ok=True)
        if target.is_symlink() or target.exists():
            target.unlink() if target.is_symlink() or target.is_file() else shutil.rmtree(target)
        target.symlink_to(merge)
        self.mountinfo.write_text(
            self.mountinfo.read_text()
            + "43 34 254:42 %s %s rw,noatime - f2fs /dev/block/dm-42 rw\n" % (merge, target))

    def four_targets(self):
        return [str(self.odm / "config/camera_unit_config"),
                str(self.odm / "config/camera_unit_feature_config.protobuf"),
                str(self.odm / "basictone"),
                str(self.odm / "filters_lut")]

    def layer_targets(self):
        # Only the four POP layers: the meishe_lut bind is pre-seeded by seed_meishe_bind (M1.2-C.9).
        four = set(self.four_targets())
        return [fields[4] for fields in
                (line.split() for line in self.mountinfo.read_text().splitlines())
                if len(fields) >= 5 and fields[4] in four]

    def add_mode_row(self):
        db = self.camera / "databases/mode_data.db"
        db.write_text("mode rows: retroCamera normal")
        return db

    def reset_runtime(self):
        """Clear per-run state so one test can exercise several failure layers in place."""
        self.mountinfo.write_text("")
        self.calls.write_text("")
        self.violations.write_text("")
        self.seed_meishe_bind()
        for name in ("pop_applied", "pop_detail"):
            path = self.config / name
            if path.exists():
                path.unlink()
        backup = self.config / "backup"
        if backup.is_dir():
            shutil.rmtree(backup)
        elif backup.exists():
            backup.unlink()
        db = self.camera / "databases/mode_data.db"
        if db.exists():
            db.unlink()

    def applied(self):
        path = self.config / "pop_applied"
        return path.read_text().strip() if path.exists() else None

    def detail(self):
        path = self.config / "pop_detail"
        return path.read_text().strip() if path.exists() else ""

    def assert_isolated(self, note=""):
        """No fake command was ever pointed outside the temporary root."""
        self.assertEqual(self.violations.read_text().strip(), "",
                         "fixture 指向了临时根之外的路径: " + self.violations.read_text() + note)
        outside = []
        for line in self.calls.read_text().splitlines():
            for token in line.split():
                if token.startswith(("of=", "if=")):
                    token = token.split("=", 1)[1]
                if token.startswith("/") and not (token == str(self.root) or token.startswith(str(self.root) + "/")):
                    outside.append(line)
                    break
        self.assertEqual(outside, [], "fake 命令记录了临时根之外的绝对路径: " + "\n".join(outside))

    # ---- static source helpers -------------------------------------------------------------

    @staticmethod
    def strip_comment(line):
        quote = ""
        for index, char in enumerate(line):
            if quote:
                if char == quote:
                    quote = ""
            elif char in "\"'":
                quote = char
            elif char == "#" and (index == 0 or line[index - 1] in " \t"):
                return line[:index].rstrip()
        return line

    @classmethod
    def code_lines(cls, text):
        lines = []
        for number, raw in enumerate(text.splitlines(), 1):
            line = cls.strip_comment(raw.strip())
            if line and not line.startswith("#"):
                lines.append((number, line))
        return lines

    @staticmethod
    def odm_variables(lines):
        roots = {}
        for _, line in lines:
            match = re.match(r'^([A-Za-z_][A-Za-z0-9_]*)=(["\']?)(/[^\s;"\']*)', line)
            if match and match.group(3).startswith("/odm"):
                roots[match.group(1)] = match.group(3)
            loop = re.match(r'^for\s+([A-Za-z_]\w*)\s+in\s+"?\$([A-Za-z_]\w*)"?/', line)
            if loop and loop.group(2) in roots:
                roots[loop.group(1)] = roots[loop.group(2)]
        return roots

    @staticmethod
    def odm_derived(target, roots):
        if target.startswith("/odm"):
            return True
        match = re.match(r'^\$\{?([A-Za-z_]\w*)\}?(/|$)', target)
        return bool(match and match.group(1) in roots)

    @staticmethod
    def write_commands(line):
        tokens = line.replace('"', "").replace("'", "").split()
        found = []
        for index, token in enumerate(tokens):
            rest = [t for t in tokens[index + 1:] if not t.startswith("-") and ">" not in t]
            if token in ("cp", "mv", "install") and rest:
                found.append((token, [rest[-1]]))
            elif token == "rm":
                found.append((token, rest))
            elif token == "dd":
                found.append(("dd", [t.split("=", 1)[1] for t in rest if t.startswith("of=")]))
        return found

    def default_off(self, path):
        """True when install() returns early unless an opt-in marker exists."""
        text = path.read_text()
        cut = text.find("findClass(")
        head = text if cut < 0 else text[:cut]
        return bool(re.search(r'if \(!\s*[A-Za-z_][\w]*\.exists\(\)\)\s*\{[^}]*return', head))

    def pop_class_literals(self):
        found = {}
        for path in sorted(self.POP_DIR.glob("*.java")):
            for name in self.LITERAL.findall(path.read_text()):
                if name.split(".")[0] in {"com", "android", "java", "javax", "local", "de", "org"}:
                    continue
                found.setdefault(name, set()).add(path.name)
        return found

    # ---- 4.1 静态契约：预期 FAIL（M1.2 / M2 修）-------------------------------------------

    def test_restore_app_flags_includes_pop_mode(self):
        """预期 FAIL：restore_app_flags() 缺 pop_mode:pop → 重刷后 App 显示开、模块实际关。M1.2 修。"""
        service = (self.MODULE / "service.sh").read_text()
        start = service.index("restore_app_flags() {")
        body = service[start:service.index("\n}\n", start)]
        self.assertIn("restore_app_flags\n", service, "开机没有调用 restore_app_flags")
        self.assertIn(
            "pop_mode:pop", body,
            "restore_app_flags() 只按 xpan/hp 恢复，没有 pop_mode:pop：重刷模块后 App 里的 POP 开关"
            "显示开着、模块实际是关的（第 262 轮同类事故）。M1.2 修。")

    def test_pop_sh_has_no_recursive_relabel(self):
        """预期 FAIL：pop.sh 仍用 chcon -R / restorecon -R 整树改标签。M1.2 修。"""
        bad = []
        for number, line in self.code_lines((self.MODULE / "bin" / "pop.sh").read_text()):
            if "chcon -R" in line or "restorecon -R" in line:
                bad.append("line %d: %s" % (number, line))
        self.assertEqual(
            bad, [],
            "pop.sh 仍然整树改 SELinux 标签（禁止递归，只允许 tools/phone.sh relabel-file 的单文件 "
            "chcon -h 链）。违规：\n" + "\n".join(bad))

    def test_pop_sh_never_writes_unowned_odm_paths(self):
        """预期 FAIL：pop.sh 直接向 /odm 派生的 $SEEN 路径 cp/dd/rm。M1.2 修。"""
        lines = self.code_lines((self.MODULE / "bin" / "pop.sh").read_text())
        roots = self.odm_variables(lines)
        bad = []
        for number, line in lines:
            for command, targets in self.write_commands(line):
                for target in targets:
                    if self.odm_derived(target, roots):
                        bad.append("line %d: %s -> %s" % (number, command, target))
        self.assertEqual(
            bad, [],
            "pop.sh 向 /odm 派生的路径写数据（只允许以 /odm 为源做只读复制；写入必须落在模块或相机"
            "私有目录）。违规：\n" + "\n".join(bad))

    def test_obsolete_pop_classes_have_symbol_or_explicit_safe_disable(self):
        """M2 收尾：POP 目录不得再写死任何混淆类名，实扫必须为空集（M2.3/M2.4/M2.6 已全部清零）。"""
        literals = self.pop_class_literals()
        self.assertEqual(set(literals), self.EXPECTED_CLASS_LITERALS,
                         "写死的混淆类名集合变了，先核对 M2.4 清单再改这个 oracle")
        unsafe = []
        for name, files in sorted(literals.items()):
            if name in self.SYMBOL_LANDING:
                continue
            for file in sorted(files):
                if not self.default_off(self.POP_DIR / file):
                    unsafe.append("%s 写死在 %s 里，且不是缺省不装" % (name, file))
        self.assertEqual(
            unsafe, [],
            "旧混淆类名既没有在 SYMBOL_LANDING 登记的落点（M2.4 落地后填写；symbols.json 是结构指纹，"
            "不能按类名反查），也没有缺省不装（marker 存在才装）：\n" + "\n".join(unsafe))

    def test_pop_shutter_geometry_has_complete_symbols_or_safe_disable(self):
        """M2.5 方案 B：8 个结构符号都有落点，且先查 marker+全符号再 hook；缺一就显式降级。"""
        java = (self.POP_DIR / "PopShutterGeometry.java").read_text()
        camera = json.loads(self.SYMBOLS.read_text(encoding="utf-8"))["camera"]
        required = re.findall(r'"(Shutter\.[A-Za-z]+)"', java.split("REQUIRED = {")[1].split("};")[0])
        self.assertEqual(len(required), 8, "REQUIRED 清单变了，先核对 M2.5")
        missing = [key for key in required if key not in camera]
        self.assertEqual(missing, [], "symbols.json 缺 M2.5 结构符号：%s" % missing)
        sys.path.insert(0, str(ROOT / "tools"))
        import spec_lafa
        self.assertEqual([key for key in required if key not in spec_lafa.EXPECT], [],
                         "spec_lafa.EXPECT 缺 M2.5 落点")
        # marker 默认关：只 stat，不创建；模块脚本也不碰它
        self.assertIn("/data/user/0/com.oplus.camera/files/jiege/pop_shutter_geometry", java)
        self.assertTrue("MARKER.exists()" in java and "createNewFile" not in java)
        for script in (ROOT / "module/lafa_look/bin").glob("*.sh"): self.assertNotIn("pop_shutter_geometry", script.read_text(errors="ignore"), script.name)
        # 全符号检查先于任何 hook
        self.assertLess(java.index("symbols.has(REQUIRED)"), java.index("findAndHookMethod"))
        # 不写死旧字段名，也不按混淆类名找类
        self.assertEqual([old for old in ("b3", "t4", "H4", "j1", "s3", "k1") if '"%s"' % old in java], [], "不得写死旧字段名")
        self.assertTrue('String CLASS = "com.oplus.camera.control.MainShutterButton"' in java and "findClass(" not in java)
        # 符号卫生：无混淆 name（onDraw 例外）、无 ownerOf、@ 不悬空
        for key in required:
            definition = camera[key]
            self.assertNotIn("ownerOf", definition, key)
            if key != "Shutter.draw":
                self.assertNotIn("name", definition, key + " 不得写混淆 name")
            for value in definition.values():
                for item in (value if isinstance(value, list) else [value]):
                    if isinstance(item, str) and item.startswith("@"):
                        self.assertIn(item[1:], camera, key + " 引用了未定义的 " + item)
        # ModuleEntry 的调用在 popHooks() 内、installResources 之后
        entry = (ROOT / "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java").read_text()
        call = "PopPort.installShutterGeometry(classLoader)"
        block = entry[entry.index("if (popHooks()) {"):]
        self.assertIn(call, block[:block.index("\n                }")])
        self.assertLess(entry.index("PopPort.installResources(classLoader)"), entry.index(call))

    def test_pop_settings_write_error_is_visible(self):
        """M4.8：POP 不再由 App 直接写/删 config/pop；专用路径走 toggle-pop.sh，回执确认后才写偏好。"""
        # The POP switch moved into the 拍摄 tab file when the UI was split; check every UI source.
        ui_dir = ROOT / "lafa-port/app/src/main/kotlin/local/jiege/ui"
        activity = "\n".join(path.read_text() for path in sorted(ui_dir.glob("*.kt")))
        store = (ROOT / "lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsStore.kt").read_text()
        self.assertNotIn("writeModuleFlag", activity, "M1.2 的直接写 flag helper 应已删除")
        self.assertNotIn("syncPopModuleFlag", activity, "M1.2 的死代码 helper 应已删除")
        self.assertIn("store.changePopMode(want)", activity)
        self.assertIn("toggle-pop.sh", store, "POP 只能经 toggle-pop.sh 迁移")
        self.assertIn("if (ok) commitPopPreference(enabled)", store,
                      "必须等回执确认成功后才写 pop_mode 偏好")
        self.assertIn("state.flag && state.applied == \"on\" && state.armed", store,
                      "on 成功的判据必须同时包含 flag / pop_applied=on / enable 标记")
        self.assertIn("!state.flag && state.applied == \"off\" && !state.armed", store,
                      "off 成功的判据必须同时包含 flag 消失 / pop_applied=off / enable 消失")

    # ---- 4.2 行为契约：预期 PASS ----------------------------------------------------------

    def test_pop_sh_missing_seed_fails_closed(self):
        """预期 PASS：缺 seed 时 pop.sh 非零退出，不 bind、不碰模式库、不写成功回执。"""
        self.stage("pop.sh")
        db = self.add_mode_row()
        original = db.read_text()
        result = self.run_staged("pop.sh")
        self.assertNotEqual(result.returncode, 0, "缺 seed 时 pop.sh 必须非零退出")
        self.assertIn("configs missing", result.stdout + result.stderr)
        self.assertNotIn("mount --bind", self.calls.read_text(), "缺 seed 时不允许 bind 任何层")
        self.assertEqual(db.read_text(), original, "缺 seed 时不允许改模式库")
        self.assertFalse(any(str(db) in line for line in self.calls.read_text().splitlines()),
                         "缺 seed 时不允许触碰模式库路径")
        self.assertIsNone(self.applied(), "缺 seed 时不允许写成功回执")
        self.assert_isolated()

    def test_pop_sh_third_bind_failure_stops_before_recovery_hooks(self):
        """预期 PASS：第 3 层 bind 失败即停，恢复钩子与模式库都没被调用（S11 fail-fast）。"""
        self.install_seed()
        self.stage("pop.sh")
        db = self.add_mode_row()
        original = db.read_text()
        result = self.run_staged("pop.sh", MOUNT_FAIL=str(self.odm / "basictone"))
        self.assertNotEqual(result.returncode, 0, "bind 失败必须非零退出")
        self.assertIn("basictone bind failed", result.stdout + result.stderr)
        calls = self.calls.read_text()
        binds = [line for line in calls.splitlines() if line.startswith("mount --bind")]
        self.assertEqual(len(binds), 3, "应尝试三层（前两层成功、第三层失败）：\n" + "\n".join(binds))
        self.assertEqual(sorted(self.layer_targets()), sorted(self.four_targets()[:2]),
                         "第 3 层失败前只应挂上前两层")
        for helper in ("hp.sh", "master_sat.sh", "sc_lut.sh", "master_lmt.sh"):
            self.assertNotIn(helper + " ", calls, "fail-fast 必须在恢复钩子之前：" + helper)
        self.assertEqual(db.read_text(), original, "pop.sh 失败时不允许改模式库")
        self.assertFalse(any(str(db) in line for line in calls.splitlines()),
                         "fail-fast 必须在模式库步骤之前")
        self.assertIsNone(self.applied(), "pop.sh 不写回执")
        self.assert_isolated()

    def test_pop_off_lazy_unmounts_busy_layer(self):
        """预期 PASS：EBUSY 时懒卸载，最终四层全撤、回执 off、库先备份再删。"""
        self.stage("pop_off.sh")
        db = self.add_mode_row()
        for target in self.four_targets():
            source = str(self.pop / Path(target).name)
            self.mountinfo.write_text(self.mountinfo.read_text() +
                                      "42 34 254:42 %s %s rw,noatime - f2fs /dev/block/dm-42 rw\n"
                                      % (source, target))
        result = self.run_staged("pop_off.sh", "--locked", UMOUNT_BUSY=str(self.odm / "basictone"))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("lazy unmount", result.stderr)
        self.assertEqual(self.layer_targets(), [], "EBUSY 后四层必须全部撤掉")
        self.assertEqual(self.applied(), "off")
        self.assertFalse(db.exists())
        backups = list((self.config / "backup").glob("mode_data.db.*"))
        self.assertEqual(len(backups), 1)
        self.assertIn("retroCamera", backups[0].read_text())
        self.assert_isolated()

    def test_pop_on_backup_failure_keeps_library_and_reports_failed(self):
        """预期 PASS：模式库备份失败 → failed-on、库原样保留、已挂的层被撤（按设计不删无备份的库）。"""
        self.install_seed()
        for name in ("pop.sh", "pop_on.sh", "pop_off.sh"):
            self.stage(name)
        db = self.add_mode_row()
        (self.config / "backup").write_text("not a directory")
        result = self.run_staged("pop_on.sh", "--locked")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.applied(), "failed-on")
        self.assertIn("mode_db backup", self.detail())
        self.assertTrue(db.exists(), "备份失败时不允许删模式库")
        self.assertIn("retroCamera", db.read_text())
        self.assertEqual(self.layer_targets(), [], "失败后已挂的层必须撤掉")
        self.assert_isolated()

    def test_pop_on_partial_mount_failure_never_leaves_visible_pop_entry(self):
        """预期 PASS：已有 retroCamera 行 + 任一 bind 层失败 → failed-on、行与层都清掉，不留坏入口。"""
        self.install_seed()
        for name in ("pop.sh", "pop_on.sh", "pop_off.sh"):
            self.stage(name)
        # Every single bind failure, not just the fourth: fail-fast means only the first failure
        # matters, so one failing layer per run covers the combinations.
        for layer in range(1, 5):
            with self.subTest(fail_layer=layer):
                self.reset_runtime()
                db = self.add_mode_row()
                result = self.run_staged("pop_on.sh", "--locked",
                                         MOUNT_FAIL=self.four_targets()[layer - 1])
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(self.applied(), "failed-on")
                self.assertIn("pop.sh failed", self.detail())
                self.assertEqual(self.layer_targets(), [], "失败恢复必须撤掉全部四层")
                self.assertFalse(db.exists(), "失败后不允许留下 retroCamera 行（否则相机里是坏 POP 入口）")
                backups = list((self.config / "backup").glob("mode_data.db.*"))
                self.assertGreaterEqual(len(backups), 1, "删库前必须先备份")
                self.assertTrue(any("retroCamera" in path.read_text() for path in backups))
                self.assert_isolated()

    def test_pop_on_off_on_converges_without_duplicate_layers(self):
        """预期 PASS：on/off/on 后四层各一份、回执一致、没有无条件 applied 回写。

        直接跑 pop_on.sh/pop_off.sh（迁移层）；期望 flag 只由 App/toggle-pop.sh 写这一点由
        test_pop_applied_only_written_by_pop_on_off 与 test_pop_transitions_share_one_lock 静态覆盖。
        hp/master_sat/sc_lut/master_x10 用 no-op 桩，所以这里只验证 pop.sh 自己的四层与回执，
        不验证 master_x10 之后的重挂（那属于 M1.2 的真实链路测试）。
        """
        self.install_seed()
        for name in ("pop.sh", "pop_on.sh", "pop_off.sh"):
            self.stage(name)
        self.add_mode_row()
        first = self.run_staged("pop_on.sh", "--locked")
        self.assertEqual(first.returncode, 0, first.stderr)
        self.assertEqual(self.applied(), "on")
        self.assertEqual(sorted(self.layer_targets()), sorted(self.four_targets()))
        second = self.run_staged("pop_off.sh", "--locked")
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertEqual(self.applied(), "off")
        self.assertEqual(self.layer_targets(), [])
        third = self.run_staged("pop_on.sh", "--locked")
        self.assertEqual(third.returncode, 0, third.stderr)
        targets = self.layer_targets()
        self.assertEqual(sorted(targets), sorted(self.four_targets()), "on/off/on 后四层必须各一份")
        for target in self.four_targets():
            self.assertEqual(targets.count(target), 1, target + " 重复挂载")
        binds = [line for line in self.calls.read_text().splitlines() if line.startswith("mount --bind")]
        self.assertEqual(len(binds), 8, "两次 on 各 mount 4 层，不应有重复 bind：\n" + "\n".join(binds))
        self.assertEqual(self.applied(), "on")
        self.assert_isolated()

    # ---- 4.3 状态机契约：预期 PASS --------------------------------------------------------

    def test_pop_gate_read_failure_is_fail_closed(self):
        """预期 PASS：两个调用点只问 PopGate，读失败=不装，no_pop marker 优先。"""
        hook = ROOT / "lafa-port/app/src/main/java/local/jiege/hook"
        entry = (hook / "ModuleEntry.java").read_text()
        body = re.search(r"private static boolean popHooks\(\) \{(.*?)\n    \}", entry, re.S)
        self.assertIsNotNone(body, "ModuleEntry.popHooks 找不到了")
        self.assertRegex(body.group(1).strip(), r"^return PopGate\.enabled\(\);$",
                         "popHooks() 必须只问 PopGate，不能自己读设置")
        natural = (hook / "natural/NaturalMode.java").read_text()
        self.assertIn("PopGate.enabled()", natural)
        self.assertNotIn("ModuleSettings.POP_MODE", natural)
        gate = (hook / "pop/PopGate.java").read_text()
        self.assertLess(gate.index("MARKER.exists()"), gate.index("Settings.get("),
                        "no_pop marker 必须在读设置之前判定")
        self.assertRegex(gate, r"catch \(Throwable error\) \{[^}]*enabled = Boolean\.FALSE;")
        for path in sorted(hook.rglob("*.java")):
            if path.name == "PopGate.java":
                continue
            self.assertNotIn("ModuleSettings.POP_MODE", path.read_text(),
                             str(path) + " 绕过 PopGate 直接读 POP 设置")

    def test_pop_applied_only_written_by_pop_on_off(self):
        """预期 PASS：pop_applied 只由 pop_on/off 写；daemon 只读，失败态靠 failed-* 退避。"""
        writers = set()
        for path in sorted(self.MODULE.rglob("*.sh")):
            for _, line in self.code_lines(path.read_text()):
                if re.search(r">>?\s*\"?[^\"\s]*pop_applied", line):
                    writers.add(path.name)
        self.assertEqual(writers, {"pop_on.sh", "pop_off.sh"},
                         "pop_applied 的写者只能是 pop_on/off，实际: %s" % sorted(writers))
        service = (self.MODULE / "service.sh").read_text()
        self.assertNotRegex(service, r">\s*\"[^\"]*pop_applied", "service.sh 不得回写 pop_applied")
        on = "\n".join(line for _, line in self.code_lines((self.MODULE / "bin/pop_on.sh").read_text()))
        off = "\n".join(line for _, line in self.code_lines((self.MODULE / "bin/pop_off.sh").read_text()))
        # 注释里也写着 failed-on/off（脚本头说明），必须断言真正的重定向写回执。
        self.assertRegex(on, r'echo\s+"?failed-on"?\s*>\s*"\$MODDIR/config/pop_applied"',
                         "pop_on.sh 失败时必须写 failed-on 回执")
        self.assertRegex(off, r'echo\s+"?failed-off"?\s*>\s*"\$MODDIR/config/pop_applied"',
                         "pop_off.sh 失败时必须写 failed-off 回执")

    def test_pop_transitions_share_one_lock(self):
        """M4.8：toggle 先持模块锁再改 flag，子脚本走 --locked；daemon/pop_on/off 共用同一把锁。"""
        on = (self.MODULE / "bin/pop_on.sh").read_text()
        off = (self.MODULE / "bin/pop_off.sh").read_text()
        toggle = (self.MODULE / "bin/toggle-pop.sh").read_text()
        service = (self.MODULE / "service.sh").read_text()
        for name, text in (("pop_on.sh", on), ("pop_off.sh", off)):
            self.assertIn('. "$MODDIR/bin/lifecycle.sh"', text, name + " 必须共用 lifecycle.sh 的锁")
            self.assertIn("lock_module || fail", text, name)
            self.assertIn('if [ "$LOCKED" = 0 ]', text, name + " 必须支持 --locked 防递归加锁")
        self.assertIn("lock_module || exit 1", service, "daemon 必须持同一把模块锁")
        self.assertIn('pop_on.sh" --locked', service, "daemon 持锁调用 pop_on 必须 --locked")
        self.assertIn('pop_off.sh" --locked', service, "daemon 持锁调用 pop_off 必须 --locked")
        # M4.8：toggle 自己在改 flag 之前拿锁，子脚本 --locked 不递归加锁。
        self.assertIn('. "$MODDIR/bin/lifecycle.sh"', toggle, "toggle 必须复用 lifecycle.sh 的锁")
        self.assertIn("lock_module ||", toggle, "toggle 必须在改 flag 前拿模块锁")
        self.assertIn('sh "$MODDIR/bin/pop_on.sh" --locked', toggle, "toggle 持锁调用 pop_on 必须 --locked")
        self.assertIn('sh "$MODDIR/bin/pop_off.sh" --locked', toggle, "toggle 持锁调用 pop_off 必须 --locked")
        self.assertLess(toggle.index("lock_or_exit"), toggle.index('echo on > "$FLAG"'),
                        "必须先拿锁再写期望 flag，否则守护进程可能重复迁移")
        status = toggle[toggle.index("  status)"):]
        self.assertNotIn("lock_or_exit", status, "status 只读，不得拿锁")
        lock = (self.MODULE / "bin/lifecycle.sh").read_text()
        self.assertIn("config/lifecycle.lock", lock, "所有入口必须共用同一把锁文件")


if __name__ == "__main__":
    unittest.main()
