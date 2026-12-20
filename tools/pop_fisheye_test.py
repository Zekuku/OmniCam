#!/usr/bin/env python3
"""Host-only tests for the M5 fish-eye layer staging and packaging."""

import importlib.util
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
MODULE = ROOT / "module/lafa_look"
MSLUT = MODULE / "bin/mslut.sh"
LAYER_REL = "payload/fisheye/fisheyelayer.rgba.bin"


class FishEyeLayerStagingTest(unittest.TestCase):
    def setUp(self):
        fixture = tempfile.TemporaryDirectory(prefix="omnicam-fisheye-")
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.module = self.root / "module"
        self.odm = self.root / "odm/etc/camera"
        (self.module / "bin").mkdir(parents=True)
        (self.module / "payload/fisheye").mkdir(parents=True)
        (self.odm / "meishe_lut").mkdir(parents=True)
        self.stubs = self.root / "stubs"
        self.stubs.mkdir()
        self.calls = self.root / "calls"
        self.mountinfo = self.root / "mountinfo"
        self.mountinfo.write_text("")
        self._stub("chcon", "#!/bin/sh\necho \"chcon $*\" >> \"$CALLS\"\nexit 0\n")
        self._stub("umount", "#!/bin/sh\necho \"umount $*\" >> \"$CALLS\"\nexit 0\n")
        self._stub("mount", (
            "#!/bin/sh\n"
            "echo \"mount $*\" >> \"$CALLS\"\n"
            "[ \"$1\" = \"--bind\" ] || exit 1\n"
            "cp -a \"$2\"/. \"$3\"/ 2>/dev/null || exit 1\n"
            "exit 0\n"
        ))
        # Only /odm/etc/camera is rewritten; MODDIR is derived from the copied script path.
        text = MSLUT.read_text().replace("/odm/etc/camera/", str(self.odm) + "/")
        self.script = self.module / "bin/mslut.sh"
        self.script.write_text(text)
        self.script.chmod(0o755)
        self.env = dict(os.environ)
        self.env["PATH"] = str(self.stubs) + ":" + self.env.get("PATH", "/usr/bin:/bin")
        self.env["CALLS"] = str(self.calls)
        self.env["OMNICAM_MOUNTINFO"] = str(self.mountinfo)

    def _stub(self, name, body):
        path = self.stubs / name
        path.write_text(body)
        path.chmod(0o755)

    def run_mslut(self):
        return subprocess.run(["/bin/sh", str(self.script)], env=self.env,
                              cwd=str(self.root), text=True, capture_output=True, timeout=30)

    def put_layer_parts(self, data):
        base = self.module / LAYER_REL
        cut = len(data) // 2
        (Path(str(base) + ".part0")).write_bytes(data[:cut])
        (Path(str(base) + ".part1")).write_bytes(data[cut:])

    def test_layer_is_staged_and_bound(self):
        stock = self.odm / "meishe_lut"
        (stock / "stock_lut.bin").write_text("stock\n")
        self.put_layer_parts(b"layer-data")
        result = self.run_mslut()
        self.assertEqual(result.returncode, 0, result.stderr)
        merge = self.module / "meishe_lut"
        self.assertEqual((merge / "fisheyelayer.rgba.bin").read_bytes(), b"layer-data")
        self.assertEqual((stock / "fisheyelayer.rgba.bin").read_bytes(), b"layer-data")
        self.assertEqual((stock / "stock_lut.bin").read_text(), "stock\n")
        calls = self.calls.read_text()
        self.assertIn("mount --bind %s %s" % (merge, stock), calls)
        self.assertNotIn("chcon -R", calls)
        for line in calls.splitlines():
            if line.startswith("chcon "):
                self.assertIn(str(merge), line)

    def test_existing_stock_layer_is_not_overwritten(self):
        stock = self.odm / "meishe_lut"
        (stock / "fisheyelayer.rgba.bin").write_bytes(b"stock-layer")
        self.put_layer_parts(b"payload-layer")
        result = self.run_mslut()
        self.assertEqual(result.returncode, 0, result.stderr)
        merge = self.module / "meishe_lut"
        self.assertEqual((merge / "fisheyelayer.rgba.bin").read_bytes(), b"stock-layer")
        self.assertEqual((stock / "fisheyelayer.rgba.bin").read_bytes(), b"stock-layer")

    def test_stock_layer_appearing_later_replaces_payload(self):
        stock = self.odm / "meishe_lut"
        self.put_layer_parts(b"payload-layer")
        self.assertEqual(self.run_mslut().returncode, 0)
        merge = self.module / "meishe_lut"
        self.assertEqual((merge / "fisheyelayer.rgba.bin").read_bytes(), b"payload-layer")
        self.assertTrue((merge / ".fisheye_payload").exists())

        for path in stock.glob("*"):
            path.unlink()
        (stock / "fisheyelayer.rgba.bin").write_bytes(b"stock-new")
        result = self.run_mslut()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((merge / "fisheyelayer.rgba.bin").read_bytes(), b"stock-new")
        self.assertFalse((merge / ".fisheye_payload").exists())

    def test_rollback_removes_payload_layer_when_bound(self):
        self.put_layer_parts(b"payload-layer")
        self.assertEqual(self.run_mslut().returncode, 0)
        merge = self.module / "meishe_lut"
        stock = self.odm / "meishe_lut"
        self.assertTrue((merge / "fisheyelayer.rgba.bin").exists())
        self.mountinfo.write_text(
            "100 1 0:1 %s %s rw - tmpfs tmpfs rw\n" % (merge, stock))
        for suffix in (".part0", ".part1"):
            (self.module / (LAYER_REL + suffix)).unlink()
        result = self.run_mslut()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse((merge / "fisheyelayer.rgba.bin").exists())
        self.assertFalse((merge / ".fisheye_payload").exists())

    def test_bound_stock_layer_is_not_replaced_by_payload(self):
        self.put_layer_parts(b"payload-layer")
        stock = self.odm / "meishe_lut"
        (stock / "fisheyelayer.rgba.bin").write_bytes(b"stock-layer")
        self.assertEqual(self.run_mslut().returncode, 0)
        merge = self.module / "meishe_lut"
        self.assertEqual((merge / "fisheyelayer.rgba.bin").read_bytes(), b"stock-layer")
        self.assertFalse((merge / ".fisheye_payload").exists())
        self.mountinfo.write_text(
            "100 1 0:1 %s %s rw - tmpfs tmpfs rw\n" % (merge, stock))
        result = self.run_mslut()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((merge / "fisheyelayer.rgba.bin").read_bytes(), b"stock-layer")
        self.assertFalse((merge / ".fisheye_payload").exists())

    def test_partial_payload_keeps_previous_layer(self):
        self.put_layer_parts(b"payload-layer")
        self.assertEqual(self.run_mslut().returncode, 0)
        merge = self.module / "meishe_lut"
        for path in (self.odm / "meishe_lut").glob("*"):
            path.unlink()
        (self.module / (LAYER_REL + ".part1")).unlink()
        result = self.run_mslut()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((merge / "fisheyelayer.rgba.bin").read_bytes(), b"payload-layer")
        self.assertTrue((merge / ".fisheye_payload").exists())

    def test_pack_module_collects_layer(self):
        spec = importlib.util.spec_from_file_location("pack_module", ROOT / "tools/pack_module.py")
        pack = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(pack)
        rels = dict(pack.collect(str(MODULE)))
        parts = [LAYER_REL + ".part0", LAYER_REL + ".part1"]
        for part in parts:
            self.assertIn(part, rels, "pack_module 必须把鱼眼层的分片打包进模块 zip")
        joined = b"".join(Path(rels[part]).read_bytes() for part in parts)
        self.assertEqual(len(joined), 2239488)
        self.assertEqual(hashlib.md5(joined).hexdigest(), "ada8460bfdc9e442902c90319215d698")
        self.assertEqual(hashlib.sha256(joined).hexdigest(),
                         "7a7fc1ec7dff0df389ed2869683b37b6d6bc3dc6a53a838102f7dba242aa241b")


class FishEyeHookSourceTest(unittest.TestCase):
    def test_hook_is_mode_limited_manual_only_and_asset_guarded(self):
        source = (ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop/PopFishEye.java").read_text()
        for needle in (
                'MODE = "pa.s0"',
                'MODE_IS_RETRO = "F"',
                'AUTO_OPEN = "wm.q1"',
                'AUTO_OPEN_METHOD = "tg"',
                '7a7fc1ec7dff0df389ed2869683b37b6d6bc3dc6a53a838102f7dba242aa241b',
                '9850a76f3d78f4fbd8a0a17ac348d688d7907094eba776f02ed918ddf0ea07ab',
                'Boolean.TRUE.equals(AUTO_OPENING.get())',
                'param.setResult(Boolean.FALSE)'):
            self.assertIn(needle, source)

    def test_hook_is_registered_in_camera_entry(self):
        entry = (ROOT / "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java").read_text()
        self.assertIn("PopFishEye.installCamera(classLoader)", entry)

    def test_capture_handoff_is_wired(self):
        base = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
        capture = (base / "PopFishEyeCapture.java").read_text()
        for needle in ("setRetroFishEyeOpen", "TexturePreviewRequest",
                       "KEY_RETRO_FISH_EYE_ENABLE", "createMetaItemInfo",
                       "mCaptureMode", "setParameter"):
            self.assertIn(needle, capture)
        self.assertIn("PopFishEyeCapture.install(classLoader)",
                      (base / "PopFishEye.java").read_text())

    def test_capture_base_filter_is_opened_for_fish_eye(self):
        base = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
        capture = (base / "PopFishEyeCapture.java").read_text()
        for needle in ("updateCameraRequestTag", "mRetroFilterFishEyeEnable",
                       "mFilterType", "PopBaseFilterPlan.NEUTRAL", "mbFilterOpen"):
            self.assertIn(needle, capture)

    def test_v1_soft_focus_is_forwarded(self):
        source = (ROOT / "lafa-port/app/src/main/cpp/pop_lightflow_capture.cpp").read_text()
        for needle in ("ScopedSoftFocus", "retro_filter_intensity",
                       "Soft Focus Enable", "Soft Focus Thresh",
                       "kEffectSoftEnabled", "kEffectSoftThresh"):
            self.assertIn(needle, source)
        self.assertEqual(source.count("const ScopedSoftFocus soft(effect)"), 2)


if __name__ == "__main__":
    unittest.main()
