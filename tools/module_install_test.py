#!/usr/bin/env python3
"""Host-only tests for tools/module_install.py (no phone, no ADB)."""
from __future__ import annotations

import importlib.util
import hashlib
import os
from pathlib import Path
import shlex
import shutil
import stat
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("module_install", ROOT / "tools" / "module_install.py")
module_install = importlib.util.module_from_spec(spec)
sys.modules["module_install"] = module_install
spec.loader.exec_module(module_install)

gateway_spec = importlib.util.spec_from_file_location("device_gateway", ROOT / "tools" / "device_gateway.py")
gateway = importlib.util.module_from_spec(gateway_spec)
sys.modules["device_gateway"] = gateway
gateway_spec.loader.exec_module(gateway)

PROP = "id=lafa_look\nname=Test Module\nversion=1.2.3\nversionCode=123\n"


def make_zip(path: Path, prop: str = PROP, extra: dict[str, str] | None = None,
             mode: int | None = None) -> None:
    files = {
        "module.prop": prop,
        "service.sh": "#!/bin/sh\n",
        "post-fs-data.sh": "#!/bin/sh\n",
        "uninstall.sh": "#!/bin/sh\n",
        "bin/worker.sh": "#!/bin/sh\n",
    }
    if extra:
        files.update(extra)
    with zipfile.ZipFile(path, "w") as archive:
        for name, text in files.items():
            if name == "../evil":
                info = zipfile.ZipInfo(name)
                info.external_attr = (stat.S_IFREG | 0o644) << 16
                archive.writestr(info, text)
                continue
            info = zipfile.ZipInfo(name)
            info.external_attr = ((mode or (stat.S_IFREG | 0o644))) << 16
            archive.writestr(info, text)


class ZipTest(unittest.TestCase):
    def test_good_zip(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "module.zip"
            make_zip(path)
            fields, digest = module_install.inspect_zip(path)
        self.assertEqual(fields["id"], "lafa_look")
        self.assertEqual(fields["version"], "1.2.3")
        self.assertEqual(len(digest), 64)

    def test_wrong_id(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "module.zip"
            make_zip(path, prop="id=other\nversion=1\n")
            with self.assertRaises(ValueError):
                module_install.inspect_zip(path)

    def test_missing_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "module.zip"
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("module.prop", PROP)
            with self.assertRaises(ValueError):
                module_install.inspect_zip(path)

    def test_traversal_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "module.zip"
            make_zip(path, extra={"../evil": "x"})
            with self.assertRaises(ValueError):
                module_install.inspect_zip(path)

    def test_symlink_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "module.zip"
            with zipfile.ZipFile(path, "w") as archive:
                for name, text in {"module.prop": PROP, "service.sh": "x",
                                   "post-fs-data.sh": "x", "uninstall.sh": "x",
                                   "bin/worker.sh": "x"}.items():
                    archive.writestr(name, text)
                link = zipfile.ZipInfo("link")
                link.create_system = 3
                link.external_attr = (stat.S_IFLNK | 0o777) << 16
                archive.writestr(link, "/etc/passwd")
            with self.assertRaises(ValueError):
                module_install.inspect_zip(path)

    def test_local_zip_rejects_non_zip_suffix(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "module.txt"
            path.write_text("x")
            with self.assertRaises(ValueError):
                module_install.local_zip(str(path))


class ShellTest(unittest.TestCase):
    def _tools(self, root: Path, new: Path, ksud_body: str) -> tuple[Path, Path]:
        bindir = root / "bin"
        bindir.mkdir()
        for name, body in (("pidof", "#!/bin/sh\nexit 1\n"), ("am", "#!/bin/sh\nexit 0\n")):
            (bindir / name).write_text(body)
            (bindir / name).chmod(0o755)
        (bindir / "zipinfo").write_text(
            "#!/usr/bin/env python3\n"
            "import sys, zipfile\n"
            "if sys.argv[1] == '-1':\n"
            "    print('\\n'.join(zipfile.ZipFile(sys.argv[2]).namelist()))\n")
        (bindir / "unzip").write_text(
            "#!/usr/bin/env python3\n"
            "import sys, zipfile\n"
            "if sys.argv[1] == '-p':\n"
            "    print(zipfile.ZipFile(sys.argv[2]).read(sys.argv[3]).decode(), end='')\n"
            "elif sys.argv[1] == '-t':\n"
            "    zipfile.ZipFile(sys.argv[2]).testzip()\n")
        for name in ("zipinfo", "unzip"):
            (bindir / name).chmod(0o755)
        ksud = bindir / "ksud"
        ksud.write_text(ksud_body)
        ksud.chmod(0o755)
        return bindir, ksud

    def _script(self, tmp: Path, old: Path, new: Path, bindir: Path, ksud: Path,
                zip_path: Path, digest: str) -> str:
        plan = gateway.build_module_install(
            "/data/local/tmp/omnicam_module_update_abcdef12.zip", digest)
        script = shlex.split(plan.argv[1])[2]
        return (script
                .replace("/data/local/tmp/omnicam_module_update_abcdef12.zip", str(zip_path))
                .replace("/data/local/tmp/omnicam_module_install_abcdef12", str(tmp / "backup"))
                .replace("/data/local/tmp", str(tmp))
                .replace("/data/adb/modules_update/lafa_look", str(new))
                .replace("/data/adb/modules/lafa_look", str(old))
                .replace("/system/bin/zipinfo", str(bindir / "zipinfo"))
                .replace("/system/bin/unzip", str(bindir / "unzip"))
                .replace("/data/adb/ksu/bin/ksud", str(ksud))
                .replace("/data/adb/usk/bin/ksud", str(ksud)))

    def test_success_and_ksud_failure_rollback(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            old = tmp / "old"
            new = tmp / "new"
            (old / "config").mkdir(parents=True)
            for name in ("pop", "hp", "xpan", "current", "darkfix"):
                (old / "config" / name).write_text("v")
            bindir = tmp / "bin"
            zip_path = tmp / "module.zip"
            make_zip(zip_path)
            digest = hashlib.sha256(zip_path.read_bytes()).hexdigest()
            ksud_body = (
                "#!/bin/sh\nset -e\n"
                f"mkdir -p {new}/bin\n"
                f"printf 'id=lafa_look\\nversion=test\\n' > {new}/module.prop\n"
                f"printf '#!/bin/sh\\n' > {new}/service.sh\n"
                f"printf '#!/bin/sh\\n' > {new}/bin/worker.sh\n")
            bindir, ksud = self._tools(tmp, new, ksud_body)
            env = dict(os.environ, PATH=str(bindir) + ":" + os.environ["PATH"])
            script = self._script(tmp, old, new, bindir, ksud, zip_path, digest)
            result = subprocess.run(["bash", "-c", script], capture_output=True, text=True, env=env)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual((new / "config" / "pop").read_text(), "v")
            self.assertTrue(os.access(new / "service.sh", os.X_OK))
            self.assertTrue(os.access(new / "bin" / "worker.sh", os.X_OK))
            self.assertFalse(zip_path.exists())

            # ksud fails after partially creating the staged module: it must be removed.
            shutil.rmtree(new)
            ksud.write_text(
                "#!/bin/sh\nset -e\n"
                f"mkdir -p {new}\n"
                f"printf 'id=lafa_look\\n' > {new}/module.prop\n"
                "exit 1\n")
            ksud.chmod(0o755)
            zip_path2 = tmp / "module2.zip"
            make_zip(zip_path2)
            digest2 = hashlib.sha256(zip_path2.read_bytes()).hexdigest()
            script2 = self._script(tmp, old, new, bindir, ksud, zip_path2, digest2)
            result = subprocess.run(["bash", "-c", script2], capture_output=True, text=True, env=env)
            self.assertNotEqual(result.returncode, 0)
            self.assertFalse(new.exists())
            self.assertTrue(zip_path2.exists())


if __name__ == "__main__":
    unittest.main()
