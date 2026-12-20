#!/usr/bin/env python3
"""POP M1.3 host tests: pure readiness core, manifest, state mirror, scope (host only).

Contract (docs/pop-m13-handoff-prompt.md section 7):
  * PopReadinessCore.java is compiled with javac and driven by a temporary harness; no Android SDK,
    no device, no repository script execution beyond the state-mirror fixture.
  * The manifest must be reproducible from the payload and both copies byte-identical.
  * pop_state.sh is the only writer of files/jiege/pop_state; pop_on/off keep their receipts.
  * Scope: git status only touches the files this task allows; UnmountedGuard stays byte-identical.

Run: python3 tools/pop_m13_test.py
"""
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODULE = ROOT / "module/lafa_look"
POP = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
CORE = POP / "PopReadinessCore.java"
READINESS = POP / "PopReadiness.java"
GATE = POP / "PopGate.java"
SETTINGS = ROOT / "lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsActivity.kt"
UI_DIR = SETTINGS.parent


def ui_text() -> str:
    """All settings-UI Kotlin sources (tabs move between files across rounds)."""
    return "\n".join(path.read_text(encoding="utf-8") for path in sorted(UI_DIR.glob("*.kt")))


def pop_block() -> str:
    """The POP switch's own source, wherever the 拍摄 tab currently lives."""
    for path in sorted(UI_DIR.glob("*.kt")):
        text = path.read_text(encoding="utf-8")
        start = text.find('item(key = "pop")')
        if start < 0:
            continue
        end = text.find('item(key = "video")', start)
        return text[start:end if end > 0 else len(text)]
    raise AssertionError('找不到 POP 卡片（item(key = "pop")）')
APK_MANIFEST = ROOT / "lafa-port/app/src/main/assets/pop_manifest.json"
ROOT_MANIFEST = MODULE / "payload/pop_manifest.json"
MANIFEST_TOOL = ROOT / "tools/pop_manifest.py"
UNMOUNTED_GUARD = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/guard/UnmountedGuard.java"
UNMOUNTED_GUARD_SHA = "8323a42c3b4b41ddf610ef0e348bea87b7cd21149b9e43d1b6b14803f71f1a40"

LUT_SIZE = 14855
ALLOWED = {
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadinessCore.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadiness.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopGate.java",
    "lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsActivity.kt",
    "lafa-port/app/src/main/assets/pop_manifest.json",
    "module/lafa_look/payload/pop_manifest.json",
    "module/lafa_look/bin/pop_state.sh",
    "module/lafa_look/bin/pop_on.sh",
    "module/lafa_look/bin/pop_off.sh",
    "module/lafa_look/service.sh",
    "tools/pop_manifest.py",
    "tools/pop_m13_test.py",
    # --- 后续阶段（M2.x）自己的产物；每一阶段合并时把自己的文件加进来 ---
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustSymbols.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustLive.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustNative.java",
    "tools/pop_m22_test.py",
    # M2.1：capture request 写入口
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustCapture.java",
    "tools/pop_m21_test.py",
    # M4.8：开放 POP 总开关（专用 toggle-pop.sh 路径 + 回执显示 + 偏好对齐）
    "lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsStore.kt",
    "lafa-port/app/src/main/kotlin/local/jiege/ui/Diagnostics.kt",
    "lafa-port/app/build.gradle.kts",
    "module/lafa_look/bin/toggle-pop.sh",
    "module/lafa_look/module.prop",
    "tools/module_safety_test.py",
    "tools/pop_m12_test.py",
    "tools/pop_m13_test.py",
    "tools/pop_m48_test.py",
    "docs/lafa-features.md",
}
ALLOWED_PREFIXES = ("artifacts/pop-port/round4-m13/", "artifacts/pop-port/round5-m2x/",
                    "artifacts/pop-port/round11-m48/")
ALLOWED_DOCS = {"docs/HANDOFF.md", "docs/HANDOFF-archive.md", "docs/HANDOFF-index.md"}


def scenario_lines():
    """Build the harness spec: baseline is a fully-ready snapshot."""
    lines = []
    add = lines.append

    add("scenario ready")
    add("scenario expected-off")
    add("expected off")
    add("applied off")
    add("scenario expected-off-stale")
    add("expected off")
    add("applied on")
    add("scenario applied-off")
    add("applied off")
    add("scenario failed-on")
    add("applied failed-on")
    add("detail on: pop.sh failed")
    add("scenario failed-off")
    add("applied failed-off")
    add("detail off: layers left")
    add("scenario failed-no-detail")
    add("applied failed-on")
    add("detail")
    add("scenario applied-missing")
    add("applied -")
    add("scenario applied-bogus")
    add("applied half-on")
    add("scenario mirror-missing")
    add("mirror missing")
    add("scenario mirror-unparsed")
    add("mirror unparsed")
    add("scenario expected-empty")
    add("expected -")
    add("scenario off-success-empty-detail")
    add("expected off")
    add("applied off")
    add("detail")
    add("scenario pop-seed-source")
    add("unit /adb/modules/lafa_look/payload/pop_seed/camera_unit_config retro readable")
    add("scenario f2-xpan")
    add("unit /adb/modules/lafa_look/payload/xpan/camera_unit_config retro readable")
    add("feature /adb/modules/lafa_look/payload/xpan/camera_unit_feature_config.protobuf retro readable")
    add("scenario f2-master-sat")
    add("unit /adb/modules/lafa_look/payload/master_sat/camera_unit_config retro readable")
    add("feature /adb/modules/lafa_look/payload/master_sat/camera_unit_feature_config.protobuf retro readable")
    add("scenario stock-superseded")
    add("unit /adb/modules/lafa_look/payload/master_x10/stock/camera_unit_config noretro readable")
    add("scenario factory-superseded")
    add("unit - noretro readable")
    add("scenario unit-content-missing")
    add("unit /adb/modules/lafa_look/payload/xpan/camera_unit_config noretro readable")
    add("scenario feature-content-missing")
    add("feature /adb/modules/lafa_look/payload/master_sat/camera_unit_feature_config.protobuf noretro readable")
    add("scenario unit-unreadable")
    add("unit /adb/modules/lafa_look/payload/xpan/camera_unit_config retro unreadable")
    add("scenario feature-unreadable")
    add("feature /adb/modules/lafa_look/payload/master_sat/camera_unit_feature_config.protobuf retro unreadable")
    add("scenario basictone-missing")
    add("basic -")
    add("scenario basictone-wrong")
    add("basic /data/adb/pop/basictone2")
    add("scenario filters-missing")
    add("filters -")
    add("scenario filters-wrong")
    add("filters /odm/etc/camera/filters_lut")
    add("scenario meishe-missing")
    add("meishe -")
    add("scenario meishe-wrong")
    add("meishe /odm/etc/camera/meishe_lut")
    add("scenario symbols")
    add("symbols no")
    add("scenario mountinfo")
    add("mountinfo unreadable")
    add("scenario manifest-missing")
    add("manifest missing version-ok fields-ok")
    add("scenario manifest-malformed")
    add("manifest malformed version-ok fields-ok")
    add("scenario manifest-version")
    add("manifest present version-bad fields-ok")
    add("scenario manifest-fields")
    add("manifest present version-ok fields-bad")
    for name, directive in (
        ("asset-missing", "asset missing.bin lut 1 0 0 14855 - - 1 1 0"),
        ("asset-empty", "asset empty.bin lut 1 1 0 14855 - - 1 1 0"),
        ("asset-size", "asset size.bin lut 1 1 14854 14855 - - 1 1 0"),
        ("asset-hash", "asset hash.bin lut 1 1 14855 14855 aa bb 1 1 0"),
        ("lut-version", "asset version.bin lut 1 1 14855 14855 - - 1 3 0"),
        ("lut-flag", "asset flag.bin lut 1 1 14855 14855 - - 1 1 1"),
        ("cube-missing", "asset other.cube cube 1 0 0 4096 - - 0 -1 -1"),
        ("ini-missing", "asset other.ini ini 1 0 0 64 - - 0 -1 -1"),
        ("ui-missing", "asset other.webp ui 1 0 0 256 - - 0 -1 -1"),
    ):
        add("scenario " + name)
        add(directive)
    add("scenario optional-missing")
    add("asset optional.bin lut 0 0 0 14855 - - 1 1 0")
    add("scenario no-required-assets")
    add("clear-assets")
    return "\n".join(lines) + "\n"


HARNESS_JAVA = r"""
import local.jiege.hook.pop.PopReadinessCore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class PopHarness {
    public static void main(String[] args) throws Exception {
        List<String> lines = Files.readAllLines(Paths.get(args[0]), StandardCharsets.UTF_8);
        String name = null;
        PopReadinessCore.Snapshot snapshot = null;
        List<String> out = new ArrayList<String>();
        for (int i = 0; i <= lines.size(); i++) {
            String line = i < lines.size() ? lines.get(i) : "scenario __end__";
            if (line.startsWith("scenario ")) {
                if (snapshot != null) emit(name, snapshot, out);
                name = line.substring(9).trim();
                snapshot = baseline();
            } else if (snapshot != null && !line.trim().isEmpty()) {
                apply(snapshot, line);
            }
        }
        for (String text : out) System.out.println(text);
    }

    private static void emit(String name, PopReadinessCore.Snapshot snapshot, List<String> out) {
        PopReadinessCore.Result result = PopReadinessCore.check(snapshot);
        out.add("RESULT\t" + name + "\t" + result.ready + "\t" + result.reason);
        for (Map.Entry<String, String> entry : result.diagnostics.entrySet()) {
            out.add("DIAG\t" + name + "\t" + entry.getKey() + "\t" + entry.getValue());
        }
    }

    private static PopReadinessCore.Snapshot baseline() {
        PopReadinessCore.Snapshot s = new PopReadinessCore.Snapshot();
        s.stateMirrorPresent = true;
        s.stateMirrorParsed = true;
        s.expected = "on";
        s.applied = "on";
        s.detail = "";
        s.symbolsReady = true;
        s.mountInfoReadable = true;
        s.basictoneSource = "/data/adb/pop/basictone";
        s.filtersLutSource = "/data/adb/pop/filters_lut";
        s.meisheSource = "/data/adb/modules/lafa_look/meishe_lut";
        s.unitSource = "/adb/modules/lafa_look/payload/xpan/camera_unit_config";
        s.featureSource = "/adb/modules/lafa_look/payload/master_sat/camera_unit_feature_config.protobuf";
        s.unitReadable = true;
        s.featureReadable = true;
        s.unitHasRetroMode = true;
        s.unitHasRetroCase = true;
        s.featureHasRetroMode = true;
        s.manifestPresent = true;
        s.manifestParsed = true;
        s.manifestVersionSupported = true;
        s.manifestFieldsComplete = true;
        s.manifestVersion = "1";
        s.assets.add(asset("lut-portra400-master", "lut",
            "/odm/etc/camera/meishe_lut/portra400_master.bin",
            true, 14855, 14855, "aa", "aa", true));
        s.assets.add(asset("cube-test", "cube",
            "/odm/etc/camera/filters_lut/test.cube", true, 4096, 4096, "-", "-", false));
        s.assets.add(asset("ini-test", "ini",
            "/odm/etc/camera/basictone/setting_Retro/SimTool_Master.ini",
            true, 128, 128, "-", "-", false));
        s.assets.add(asset("ui-test", "ui",
            "/data/user/0/com.oplus.camera/files/pop_port/apk_resources/img/test.webp",
            true, 2048, 2048, "-", "-", false));
        return s;
    }

    private static PopReadinessCore.Asset asset(String id, String kind, String target,
            boolean required, long size, long expectedSize, String expectedSha, String actualSha,
            boolean lut17) {
        PopReadinessCore.Asset asset = new PopReadinessCore.Asset();
        asset.id = id;
        asset.kind = kind;
        asset.target = target;
        asset.required = required;
        asset.exists = true;
        asset.size = size;
        asset.expectedSize = expectedSize;
        asset.expectedSha256 = value(expectedSha);
        asset.actualSha256 = value(actualSha);
        asset.lut17 = lut17;
        asset.lutVersion = lut17 ? 1 : -1;
        asset.lutFlag = lut17 ? 0 : -1;
        return asset;
    }

    private static void apply(PopReadinessCore.Snapshot s, String line) {
        String[] p = line.split(" ");
        String key = p[0];
        if ("expected".equals(key)) {
            s.expected = value(p[1]);
        } else if ("applied".equals(key)) {
            s.applied = value(p[1]);
        } else if ("detail".equals(key)) {
            s.detail = line.length() > 7 ? line.substring(7) : "";
        } else if ("mirror".equals(key)) {
            s.stateMirrorPresent = !"missing".equals(p[1]);
            s.stateMirrorParsed = "present".equals(p[1]);
        } else if ("symbols".equals(key)) {
            s.symbolsReady = "yes".equals(p[1]);
        } else if ("mountinfo".equals(key)) {
            s.mountInfoReadable = "readable".equals(p[1]);
        } else if ("basic".equals(key)) {
            s.basictoneSource = value(p[1]);
        } else if ("filters".equals(key)) {
            s.filtersLutSource = value(p[1]);
        } else if ("meishe".equals(key)) {
            s.meisheSource = value(p[1]);
        } else if ("unit".equals(key)) {
            s.unitSource = value(p[1]);
            s.unitHasRetroMode = "retro".equals(p[2]);
            s.unitHasRetroCase = "retro".equals(p[2]);
            s.unitReadable = "readable".equals(p[3]);
        } else if ("feature".equals(key)) {
            s.featureSource = value(p[1]);
            s.featureHasRetroMode = "retro".equals(p[2]);
            s.featureReadable = "readable".equals(p[3]);
        } else if ("manifest".equals(key)) {
            s.manifestPresent = !"missing".equals(p[1]);
            s.manifestParsed = !"malformed".equals(p[1]);
            s.manifestVersionSupported = !"version-bad".equals(p[2]);
            s.manifestFieldsComplete = !"fields-bad".equals(p[3]);
            s.manifestVersion = s.manifestVersionSupported ? "1" : "2";
        } else if ("clear-assets".equals(key)) {
            s.assets.clear();
        } else if ("asset".equals(key)) {
            PopReadinessCore.Asset asset = new PopReadinessCore.Asset();
            asset.id = p[1];
            asset.kind = p[2];
            asset.target = "/dm/" + p[1];
            asset.required = "1".equals(p[3]);
            asset.exists = "1".equals(p[4]);
            asset.size = Long.parseLong(p[5]);
            asset.expectedSize = Long.parseLong(p[6]);
            asset.expectedSha256 = value(p[7]);
            asset.actualSha256 = value(p[8]);
            asset.lut17 = "1".equals(p[9]);
            asset.lutVersion = Long.parseLong(p[10]);
            asset.lutFlag = Long.parseLong(p[11]);
            s.assets.add(asset);
        } else {
            throw new IllegalArgumentException("unknown directive: " + line);
        }
    }

    private static String value(String text) {
        return "-".equals(text) ? null : text;
    }
}
"""


def tool(name):
    candidates = []
    if os.environ.get("JAVA_HOME"):
        candidates.append(Path(os.environ["JAVA_HOME"]) / "bin" / name)
    candidates += [Path.home() / "tools/jdk17/bin" / name, Path.home() / ".local/bin" / name]
    for candidate in candidates:
        if candidate.is_file():
            return str(candidate)
    return shutil.which(name)


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


class CoreTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp(prefix="omnicam-m13-core-"))
        classes = cls.tmp / "classes"
        classes.mkdir()
        harness = cls.tmp / "PopHarness.java"
        harness.write_text(HARNESS_JAVA, encoding="utf-8")
        spec = cls.tmp / "spec.txt"
        spec.write_text(scenario_lines(), encoding="utf-8")
        javac, java = tool("javac"), tool("java")
        if not javac or not java:
            raise unittest.SkipTest("javac/java not found")
        compiled = subprocess.run(
            [javac, "-d", str(classes), str(CORE), str(harness)],
            capture_output=True, text=True,
        )
        if compiled.returncode != 0:
            raise AssertionError("javac failed:\n" + compiled.stdout + compiled.stderr)
        run = subprocess.run(
            [java, "-cp", str(classes), "PopHarness", str(spec)],
            capture_output=True, text=True,
        )
        if run.returncode != 0:
            raise AssertionError("harness failed:\n" + run.stdout + run.stderr)
        cls.results = {}
        cls.diags = {}
        for line in run.stdout.splitlines():
            parts = line.split("\t")
            if parts[0] == "RESULT" and len(parts) == 4:
                cls.results[parts[1]] = (parts[2] == "true", parts[3])
            elif parts[0] == "DIAG" and len(parts) == 4:
                cls.diags.setdefault(parts[1], {})[parts[2]] = parts[3]

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def check(self, name, ready, reason):
        self.assertIn(name, self.results, "scenario missing: " + name)
        actual = self.results[name]
        self.assertEqual(actual, (ready, reason), name + " -> " + repr(actual))

    def test_receipt_contract(self):
        for name, ready, reason in (
            ("expected-off", False, "expected-off"),
            ("expected-off-stale", False, "expected-off-stale-on"),
            ("applied-off", False, "applied-off"),
            ("failed-on", False, "failed-on"),
            ("failed-off", False, "failed-off"),
            ("failed-no-detail", False, "receipt-unknown"),
            ("applied-missing", False, "receipt-unknown"),
            ("applied-bogus", False, "receipt-unknown"),
            ("expected-empty", False, "receipt-unknown"),
            ("mirror-missing", False, "state-mirror-missing"),
            ("mirror-unparsed", False, "state-mirror-unreadable"),
        ):
            self.check(name, ready, reason)

    def test_success_with_empty_detail_is_not_receipt_unknown(self):
        self.check("ready", True, "ready")
        self.check("off-success-empty-detail", False, "expected-off")
        self.assertEqual(self.diags["ready"].get("detail"), "")

    def test_f2_final_content_not_source(self):
        self.check("pop-seed-source", True, "ready")
        self.check("f2-xpan", True, "ready")
        self.check("f2-master-sat", True, "ready")
        self.assertEqual(self.diags["f2-xpan"]["unit-source-kind"], "xpan")
        self.assertEqual(self.diags["f2-master-sat"]["unit-source-kind"], "master_sat")

    def test_stock_overwrite_has_its_own_reason(self):
        self.check("stock-superseded", False, "unit-superseded-by-stock")
        self.check("factory-superseded", False, "unit-superseded-by-stock")
        self.assertEqual(self.diags["factory-superseded"]["unit-source-kind"], "factory")

    def test_content_missing_retro_fails(self):
        self.check("unit-content-missing", False, "unit-content-missing-retro")
        self.check("feature-content-missing", False, "feature-content-missing-retro")

    def test_shared_layers_unreadable(self):
        self.check("unit-unreadable", False, "unit-unreadable")
        self.check("feature-unreadable", False, "feature-unreadable")

    def test_pop_layers_must_be_pop_staging(self):
        self.check("basictone-missing", False, "basictone-layer-missing")
        self.check("basictone-wrong", False, "basictone-source-unexpected")
        self.check("filters-missing", False, "filters-lut-layer-missing")
        self.check("filters-wrong", False, "filters-lut-source-unexpected")
        self.check("meishe-missing", False, "meishe-lut-layer-missing")
        self.check("meishe-wrong", False, "meishe-lut-source-unexpected")

    def test_symbols_and_mountinfo(self):
        self.check("symbols", False, "symbols-unavailable")
        self.check("mountinfo", False, "mountinfo-unreadable")

    def test_manifest_states(self):
        self.check("manifest-missing", False, "manifest-missing")
        self.check("manifest-malformed", False, "manifest-malformed")
        self.check("manifest-version", False, "manifest-version-unsupported")
        self.check("manifest-fields", False, "manifest-field-missing")
        self.check("no-required-assets", False, "manifest-field-missing")

    def test_asset_contract(self):
        self.check("asset-missing", False, "asset-missing:missing.bin")
        self.check("asset-empty", False, "asset-empty:empty.bin")
        self.check("asset-size", False, "asset-size-mismatch:size.bin")
        self.check("asset-hash", False, "asset-hash-mismatch:hash.bin")
        self.check("lut-version", False, "lut-header-mismatch:version.bin")
        self.check("lut-flag", False, "lut-header-mismatch:flag.bin")
        self.check("cube-missing", False, "asset-missing:other.cube")
        self.check("ini-missing", False, "asset-missing:other.ini")
        self.check("ui-missing", False, "asset-missing:other.webp")
        self.check("optional-missing", True, "ready")


class ManifestTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.manifest = json.loads(APK_MANIFEST.read_text(encoding="utf-8"))
        cls.entries = cls.manifest["files"]
        cls.by_target = {entry["target"]: entry for entry in cls.entries}

    def test_tool_check_passes(self):
        result = subprocess.run(
            [sys.executable, str(MANIFEST_TOOL), "--check"],
            capture_output=True, text=True,
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("pop_manifest: OK", result.stdout)

    def test_copies_are_byte_identical(self):
        self.assertEqual(APK_MANIFEST.read_bytes(), ROOT_MANIFEST.read_bytes())

    def test_five_filters_are_required(self):
        self.assertEqual(
            self.manifest["required_filters"],
            ["inst", "ccd", "glow", "portra400", "positive"],
        )
        for name in ("Polaroid_normal.bin", "Polaroid_flash.bin", "polaroid_sdr.mslut",
                     "ccd_promist_neutral.bin", "glow_sdr_gen_0_1.bin",
                     "portra400_sdr_gen_a_1.bin", "positive_sdr_gen_a_1.bin"):
            entry = self.by_target.get("/odm/etc/camera/meishe_lut/" + name)
            self.assertIsNotNone(entry, name)
            self.assertTrue(entry["required"], name)

    def test_stock_merges_are_lut17_without_host_hash(self):
        stock = [entry for entry in self.entries if entry["source"] == "stock-merge"]
        self.assertEqual(len(stock), 10)
        for entry in stock:
            self.assertTrue(entry["required"])
            self.assertTrue(entry["lut17"])
            self.assertEqual(entry["size"], LUT_SIZE)
            self.assertIsNone(entry["path"])
            self.assertIsNone(entry["sha256"])
            self.assertTrue(entry["target"].startswith("/odm/etc/camera/meishe_lut/"))

    def test_payload_entries_match_files(self):
        for entry in self.entries:
            if entry["source"] != "payload":
                continue
            path = MODULE / entry["path"]
            self.assertTrue(path.is_file(), entry["path"])
            self.assertEqual(entry["size"], path.stat().st_size, entry["path"])
            self.assertEqual(entry["sha256"], sha256(path), entry["path"])
            if entry["lut17"]:
                data = path.read_bytes()
                self.assertEqual(len(data), LUT_SIZE)
                self.assertEqual(data[:8], b".MS-LUT ")
                self.assertEqual(struct.unpack_from("<I", data, 8)[0], 1)
                self.assertEqual(struct.unpack_from("<I", data, 24)[0], 0)

    def test_required_set_complete(self):
        required = {entry["target"] for entry in self.entries if entry["required"]}
        for name in ("bt709_srgb_to_p3_srgb_3dlut_light.cube",
                     "bt2020_hlg_to_p3_srgb_3dlut_light.cube",
                     "bt709_srgb_to_bt2020_hlg_3dlut_light.cube",
                     "p3_srgb_to_bt2020_hlg_3dlut_light.cube"):
            self.assertIn("/odm/etc/camera/filters_lut/" + name, required)
        self.assertIn("/odm/etc/camera/basictone/setting_Retro/SimTool_Master.ini", required)
        for rel in ("json/retro_mode_title_selected_anim.json",
                    "json/filter_retro_selected_bg_anim.json",
                    "img/retro_ui_bg.webp",
                    "img/retro_guide_filter_ccd_cold.webp",
                    "img/retro_guide_filter_polaroid.webp",
                    "img/retro_guide_filter_glow.webp"):
            self.assertIn(
                "/data/user/0/com.oplus.camera/files/pop_port/apk_resources/" + rel, required)

    def test_all_payload_luts_are_listed(self):
        listed = {entry["target"].rsplit("/", 1)[-1]
                  for entry in self.entries if entry["kind"] == "lut"}
        payload = {path.name for path in (MODULE / "payload/pop_lut").iterdir() if path.is_file()}
        self.assertTrue(payload.issubset(listed), sorted(payload - listed))

    def test_required_count_matches_files_and_guards_truncation(self):
        required = sum(1 for entry in self.entries if entry["required"])
        self.assertEqual(self.manifest["required_count"], required)
        self.assertGreater(required, 0)
        readiness = READINESS.read_text(encoding="utf-8")
        self.assertIn("required_count", readiness)
        self.assertIn("declaredRequired == required", readiness)

    def test_targets_match_the_staging_scripts(self):
        pop = (MODULE / "bin/pop.sh").read_text(encoding="utf-8")
        mslut = (MODULE / "bin/mslut.sh").read_text(encoding="utf-8")
        self.assertIn('UI_DEST="$APP/files/pop_port/apk_resources"', pop)
        self.assertRegex(pop, r'mount --bind "\$BASIC"\s+/odm/etc/camera/basictone')
        self.assertRegex(pop, r'mount --bind "\$FLUT"\s+/odm/etc/camera/filters_lut')
        self.assertIn("MS_DIR=/odm/etc/camera/meishe_lut", mslut)

    def test_head_and_vendor_recorded(self):
        head = self.manifest["head"]
        self.assertRegex(head, r"^[0-9a-f]{40}$")
        self.assertTrue(self.manifest["vendor_source"])
        ancestor = subprocess.run(
            ["git", "merge-base", "--is-ancestor", head, "HEAD"],
            cwd=ROOT, capture_output=True,
        )
        self.assertEqual(ancestor.returncode, 0, "recorded head is not an ancestor")


class MirrorTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="omnicam-m13-mirror-"))
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.module = self.tmp / "module"
        (self.module / "bin").mkdir(parents=True)
        (self.module / "config").mkdir()
        shutil.copy2(MODULE / "bin/pop_state.sh", self.module / "bin/pop_state.sh")
        self.cam = self.tmp / "camera"
        self.state = self.cam / "files/jiege/pop_state"

    def run_mirror(self, pop, applied, detail=None):
        if pop:
            (self.module / "config/pop").write_text("on\n")
        else:
            (self.module / "config/pop").unlink(missing_ok=True)
        if applied is None:
            (self.module / "config/pop_applied").unlink(missing_ok=True)
        else:
            (self.module / "config/pop_applied").write_text(applied + "\n")
        if detail is None:
            (self.module / "config/pop_detail").unlink(missing_ok=True)
        else:
            (self.module / "config/pop_detail").write_text(detail + "\n")
        env = dict(os.environ)
        env["OMNICAM_MODDIR"] = str(self.module)
        env["OMNICAM_CAMERA_DATA"] = str(self.cam)
        result = subprocess.run(["sh", str(self.module / "bin/pop_state.sh")],
                                env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        pairs = {}
        for line in self.state.read_text(encoding="utf-8").splitlines():
            key, _, value = line.partition("=")
            pairs[key] = value
        return pairs

    def test_off_mirror(self):
        pairs = self.run_mirror(False, "off")
        self.assertEqual(pairs, {"expected": "off", "applied": "off", "detail": ""})

    def test_on_mirror(self):
        pairs = self.run_mirror(True, "on")
        self.assertEqual(pairs, {"expected": "on", "applied": "on", "detail": ""})

    def test_failed_detail_preserved(self):
        pairs = self.run_mirror(True, "failed-on", "on: layer verify: feature")
        self.assertEqual(pairs["expected"], "on")
        self.assertEqual(pairs["applied"], "failed-on")
        self.assertEqual(pairs["detail"], "on: layer verify: feature")

    def test_mirror_is_atomic_and_readable(self):
        self.run_mirror(True, "on")
        mode = self.state.stat().st_mode & 0o777
        self.assertEqual(mode, 0o644, oct(mode))
        leftovers = list(self.state.parent.glob("pop_state.*"))
        self.assertEqual(leftovers, [])

    def test_only_pop_state_sh_writes_the_mirror(self):
        writers = set()
        for path in sorted(MODULE.rglob("*.sh")):
            for line in path.read_text(encoding="utf-8").splitlines():
                if line.lstrip().startswith("#"):
                    continue
                if re.search(r">>?\s*\"?[^\s\"]*pop_state", line):
                    writers.add(path.name)
        self.assertIn(writers, (set(), {"pop_state.sh"}),
                      "only pop_state.sh may redirect into the mirror: " + repr(writers))
        text = (MODULE / "bin/pop_state.sh").read_text(encoding="utf-8")
        self.assertIn('OUT=$DIR/pop_state', text)
        self.assertIn('mv -f "$tmp" "$OUT"', text)


class ScriptTest(unittest.TestCase):
    def code(self, path):
        return "\n".join(
            line for line in path.read_text(encoding="utf-8").splitlines()
            if not line.lstrip().startswith("#"))

    def test_shell_syntax(self):
        env = dict(os.environ)
        env["JAVA_HOME"] = env.get("JAVA_HOME", "")
        for name in ("pop_state.sh", "pop_on.sh", "pop_off.sh", "lifecycle.sh"):
            result = subprocess.run(["sh", "-n", str(MODULE / "bin" / name)],
                                    capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, name + ": " + result.stderr)
        result = subprocess.run(["sh", "-n", str(MODULE / "service.sh")],
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_pop_on_off_call_the_mirror_after_the_receipt(self):
        call = r'\[ -x "\$MODDIR/bin/pop_state\.sh" \] && sh "\$MODDIR/bin/pop_state\.sh" >/dev/null 2>&1'
        on = self.code(MODULE / "bin/pop_on.sh")
        off = self.code(MODULE / "bin/pop_off.sh")
        self.assertRegex(on, call)
        self.assertRegex(off, call)
        self.assertRegex(
            on, r'(?s)echo "failed-on" > "\$MODDIR/config/pop_applied".*?sync_state.*?exit 1')
        self.assertRegex(
            on, r'(?s)echo on > "\$MODDIR/config/pop_applied".*?rm -f "\$MODDIR/config/pop_detail"'
                r'.*?sync_state.*?exit 0')
        self.assertRegex(
            off, r'(?s)echo "failed-off" > "\$MODDIR/config/pop_applied".*?sync_state.*?exit 1')
        self.assertRegex(
            off, r'(?s)echo off > "\$MODDIR/config/pop_applied".*?rm -f "\$MODDIR/config/pop_detail"'
                 r'.*?sync_state.*?exit 0')

    def test_service_syncs_after_boot_recheck(self):
        service = self.code(MODULE / "service.sh")
        verify = service.index('sh "$MODDIR/bin/pop_off.sh" --verify-only --locked')
        sync = service.index('[ -x "$MODDIR/bin/pop_state.sh" ] && sh "$MODDIR/bin/pop_state.sh"')
        self.assertGreater(sync, verify)

    def test_mirror_never_writes_the_receipt(self):
        text = (MODULE / "bin/pop_state.sh").read_text(encoding="utf-8")
        self.assertNotIn("pop_applied >", text)
        self.assertNotIn("pop_detail >", text)


class StaticTest(unittest.TestCase):
    def test_core_is_pure_java(self):
        text = CORE.read_text(encoding="utf-8")
        imports = [line.strip() for line in text.splitlines() if line.startswith("import ")]
        self.assertEqual(imports, [
            "import java.util.ArrayList;",
            "import java.util.LinkedHashMap;",
            "import java.util.List;",
            "import java.util.Map;",
        ])
        for banned in ("import android.", "import local.jiege.", "import java.io", "new File(",
                       "Symbols", "Log."):
            self.assertNotIn(banned, text, "PopReadinessCore must stay pure: " + banned)

    def test_readiness_never_reads_adb_and_uses_the_mirror(self):
        text = READINESS.read_text(encoding="utf-8")
        self.assertNotIn('"/data/adb', text, "PopReadiness must not read the root-only tree")
        self.assertNotIn("'/data/adb", text)
        self.assertIn("/data/user/0/com.oplus.camera/files/jiege/pop_state", text)
        self.assertIn("assets/pop_manifest.json", text)
        self.assertIn("MANIFEST_SCHEMA", text)
        self.assertIn("getClassLoader().getResourceAsStream", text)
        self.assertNotIn("ModuleSettings", text)
        self.assertNotIn("Settings.get", text)

    def test_three_symbols_only(self):
        text = READINESS.read_text(encoding="utf-8")
        block = text[text.index("REQUIRED_SYMBOLS"):text.index("};", text.index("REQUIRED_SYMBOLS"))]
        for symbol in ("ApkResources.uri", "PldPath.dir", "StillWriter.e0"):
            self.assertIn(symbol, block)
        self.assertEqual(block.count('"'), 6, "REQUIRED_SYMBOLS must contain exactly the three ids")
        for later in ("gl.o", "BaseMode", "FilterIpuAdapter", "Shutter.b3"):
            self.assertNotIn(later, text, "M1.3 must not gate on M2 symbols")

    def test_gate_only_checks_readiness_when_the_switch_is_on(self):
        text = GATE.read_text(encoding="utf-8")
        self.assertLess(text.index("MARKER.exists()"), text.index("Settings.get("))
        self.assertIn("if (enabled != null) return enabled;", text)
        true_branch = text.index("PopReadiness.check()")
        switch_guard = text.index("if (!value)")
        self.assertGreater(true_branch, switch_guard)
        self.assertIn("enabled = readiness.ready;", text)
        self.assertRegex(text, r"(?s)catch \(Throwable error\) \{.*?enabled = Boolean\.FALSE;")

    def test_app_switch_is_wired_to_the_toggle_path(self):
        text = ui_text()
        block = pop_block()
        self.assertNotIn("enabled = false", block, "M4.8 起总开关不再置灰")
        self.assertIn("store.changePopMode(want)", block, "POP 开关必须走 toggle-pop.sh 专用路径")
        self.assertIn("store.popPending()", block, "等待回执时禁用重复点击")
        self.assertIn("summary = POP_SUMMARY", block, "开关文案固定，不随开关状态变化")
        self.assertNotIn("LaunchedEffect", block, "the read must not run per LazyColumn item")
        self.assertIn("store.refreshPopState { state -> popState = state }", text, "进入/恢复页面时按实际状态对齐")
        for line in ("开发中，暂不开放", "功能仍未开放", "on ≠ ready"):
            self.assertNotIn(line, text, "M4.8 定稿后不得再出现旧的未开放文案")
        self.assertIn("开启OPPO Reno系列同款的POP模式", text, "Zeku 定稿的开关说明")
        self.assertTrue(text.count("= readPopStatus()") == 0, "旧的状态读取函数应已移除")
        self.assertEqual(text.count("syncPopModuleFlag("), 0, "M1.2 的死代码 helper 应已删除")

    def test_no_new_bad_row_guard_and_guard_untouched(self):
        for name in ("PopReadinessCore.java", "PopReadiness.java"):
            text = (POP / name).read_text(encoding="utf-8")
            self.assertNotIn("mode_data", text)
            self.assertNotIn("retroCamera", text)
        self.assertEqual(sha256(UNMOUNTED_GUARD), UNMOUNTED_GUARD_SHA)

    def test_scope_is_limited_to_the_allowed_table(self):
        result = subprocess.run(["git", "status", "--porcelain"],
                                cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        bad = []
        for line in result.stdout.splitlines():
            path = line[3:].strip()
            if " -> " in path:
                path = path.split(" -> ")[-1].strip()
            path = path.strip('"')
            if path in ALLOWED or path in ALLOWED_DOCS:
                continue
            if any(path.startswith(prefix) for prefix in ALLOWED_PREFIXES):
                continue
            bad.append(path)
        self.assertEqual(bad, [], "files outside the M1.3 allow-list:\n" + "\n".join(bad))


if __name__ == "__main__":
    unittest.main()
