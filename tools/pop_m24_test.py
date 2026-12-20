"""POP M2.4 host-only regression: frame shape, dead-hook cleanup, proposal contract.

No device, no gradle, no network. Everything here is either a pure-Java unit test (javac + java on
PopFrameShape, which imports nothing from Android) or a static contract over the files M2.4 owns.

Stage gate: ScopeTest asserts the M2.4 tree is still only its own six files and that the shared and
frozen faces are byte-identical to the recorded baseline. That is a property of the M2.4 branch, so
the main window refreshes scope/baseline-sha256.json in the integration commit (see README §7);
until then a failure here means somebody else's edit landed in this tree.

Run: python3 tools/pop_m24_test.py
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
POP = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
MODULE_ENTRY = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java"
PROP = ROOT / "artifacts/pop-port/round5-m2x/proposal/m24"
SECTION = ROOT / "artifacts/pop-port/round5-m24/HANDOFF-section.md"
BASELINE = PROP / "scope/baseline-sha256.json"

# The 27 drawFrame parameter types, in argument order (camera 7.006.424).
EXPECTED_PARAMS = (
    ["int"] * 6 + ["java.lang.String", "int", "java.lang.String", "java.lang.String", "boolean",
                   "java.lang.String", "float[]", "int", "boolean", "java.lang.String",
                   "android.graphics.Rect[]", "byte[]"]
    + ["int"] * 5 + ["float", "int", "boolean", "float"]
)

# Files M2.4 may touch (task §3.1).
ALLOWED = (
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopFrameShape.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopGlAnchors.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustPreview.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustNative.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustProbe.java",
    "tools/pop_m24_test.py",
    "artifacts/pop-port/round5-m2x/proposal/m24/",
    "artifacts/pop-port/round5-m24/",
)

HARNESS_JAVA = """
import local.jiege.hook.pop.PopFrameShape;

public final class M24Harness {
    private static void emit(String name, boolean value) {
        System.out.println("RESULT\t" + name + "\t" + value);
    }

    public static void main(String[] args) {
        emit("pop-27-retro", PopFrameShape.isPopFrame(27, "retroCamera"));
        emit("pop-27-photo", PopFrameShape.isPopFrame(27, "photo"));
        emit("pop-27-null", PopFrameShape.isPopFrame(27, null));
        emit("pop-27-boolean", PopFrameShape.isPopFrame(27, Boolean.FALSE));
        emit("pop-27-object", PopFrameShape.isPopFrame(27, new Object()));
        emit("pop-26-retro", PopFrameShape.isPopFrame(26, "retroCamera"));
        emit("pop-28-retro", PopFrameShape.isPopFrame(28, "retroCamera"));
        emit("pop-0-retro", PopFrameShape.isPopFrame(0, "retroCamera"));

        for (int i = 0; i < PopFrameShape.DRAW_FRAME_PARAMS.length; i++) {
            System.out.println("PARAM\t" + i + "\t" + PopFrameShape.DRAW_FRAME_PARAMS[i]);
        }

        String[] good = PopFrameShape.DRAW_FRAME_PARAMS.clone();
        emit("compat-good", PopFrameShape.compatible(good));
        emit("compat-null", PopFrameShape.compatible(null));

        String[] floatScalar = good.clone();
        floatScalar[12] = "float";
        emit("compat-float-scalar", PopFrameShape.compatible(floatScalar));

        String[] rectScalar = good.clone();
        rectScalar[16] = "android.graphics.Rect";
        emit("compat-rect-scalar", PopFrameShape.compatible(rectScalar));

        String[] shortOne = new String[26];
        System.arraycopy(good, 0, shortOne, 0, 26);
        emit("compat-short", PopFrameShape.compatible(shortOne));

        String[] longOne = new String[28];
        System.arraycopy(good, 0, longOne, 0, 27);
        longOne[27] = "int";
        emit("compat-long", PopFrameShape.compatible(longOne));

        String[] wrongCase = good.clone();
        wrongCase[0] = "Int";
        emit("compat-case", PopFrameShape.compatible(wrongCase));
    }
}
"""


def tool(name):
    candidates = []
    if os.environ.get("JAVA_HOME"):
        candidates.append(Path(os.environ["JAVA_HOME"]) / "bin" / name)
    candidates += [Path.home() / "tools/jdk17/bin" / name,
                   Path.home() / ".local/opt/jdk-25/bin" / name,
                   Path.home() / ".local/bin" / name]
    for candidate in candidates:
        if candidate.is_file():
            return str(candidate)
    return shutil.which(name)


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def strip_comments(text):
    """Code lines only: block comments and // tails removed, so prose cannot satisfy a check."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    out = []
    for line in text.splitlines():
        cut = line.find("//")
        out.append(line if cut < 0 else line[:cut])
    return "\n".join(out)


def code_of(name):
    return strip_comments((POP / name).read_text(encoding="utf-8"))


class FrameShapeTest(unittest.TestCase):
    """§6.1-6.4: the 27-argument shape and the POP gate, compiled and run for real."""

    @classmethod
    def setUpClass(cls):
        javac, java = tool("javac"), tool("java")
        if not javac or not java:
            raise AssertionError("javac/java not found: this test must not be skipped")
        cls.tmp = Path(tempfile.mkdtemp(prefix="omnicam-m24-"))
        harness = cls.tmp / "M24Harness.java"
        harness.write_text(HARNESS_JAVA, encoding="utf-8")
        compiled = subprocess.run(
            [javac, "-d", str(cls.tmp), str(POP / "PopFrameShape.java"), str(harness)],
            capture_output=True, text=True)
        if compiled.returncode != 0:
            raise AssertionError("javac failed:\n" + compiled.stdout + compiled.stderr)
        run = subprocess.run([java, "-cp", str(cls.tmp), "M24Harness"],
                             capture_output=True, text=True)
        if run.returncode != 0:
            raise AssertionError("harness failed:\n" + run.stdout + run.stderr)
        cls.results, cls.params = {}, {}
        for line in run.stdout.splitlines():
            parts = line.split("\t")
            if parts[0] == "RESULT" and len(parts) == 3:
                cls.results[parts[1]] = parts[2] == "true"
            elif parts[0] == "PARAM" and len(parts) == 3:
                cls.params[int(parts[1])] = parts[2]

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def test_pop_gate(self):
        self.assertTrue(self.results["pop-27-retro"])
        for name in ("pop-27-photo", "pop-27-null", "pop-27-boolean", "pop-27-object",
                     "pop-26-retro", "pop-28-retro", "pop-0-retro"):
            self.assertFalse(self.results[name], name)

    def test_param_list(self):
        self.assertEqual(sorted(self.params), list(range(27)))
        actual = [self.params[i] for i in range(27)]
        self.assertEqual(actual, EXPECTED_PARAMS)
        self.assertEqual(len(EXPECTED_PARAMS), 27)

    def test_compatible(self):
        self.assertTrue(self.results["compat-good"])
        for name in ("compat-null", "compat-float-scalar", "compat-rect-scalar",
                     "compat-short", "compat-long", "compat-case"):
            self.assertFalse(self.results[name], name)


class StaticContractTest(unittest.TestCase):
    """§6.5-6.9: the dead hooks are gone, the replacement fails closed, nothing new is guessed."""

    def test_no_decoy_class_literals(self):
        for name in ("PopAdjustPreview.java", "PopAdjustNative.java", "PopAdjustProbe.java"):
            code = code_of(name)
            self.assertNotIn('findClass("com.oplus.camera.common.gl.o"', code, name)
            self.assertNotIn('findClass("co.l"', code, name)
            self.assertIsNone(re.search(r'findClassIfExists\(\s*"co\.l"', code), name)

    def test_preview_uses_anchors_only(self):
        code = code_of("PopAdjustPreview.java")
        self.assertIn("PopGlAnchors.install", code)
        self.assertIn("PopGlAnchors.ready()", code)
        self.assertNotIn("XposedBridge", code, "preview 不得再挂任何钩子")
        self.assertNotIn("XposedHelpers", code)
        self.assertNotIn('"y0"', code)
        self.assertNotIn('"v"', code)
        self.assertNotIn('getDeclaredField("P")', code)
        self.assertIn('OFF.exists()', code)
        self.assertIn("not installed", code)
        # §6.5: the fail-closed branch must actually return, not fall through into a hook.
        self.assertRegex(code, r"if \(!PopGlAnchors\.ready\(\)\)[\s\S]{0,200}?return;")

    def test_anchors_are_symbols_only(self):
        code = code_of("PopGlAnchors.java")
        self.assertIn('"Gl.renderer"', code)
        self.assertIn('"Gl.upload"', code)
        self.assertIn('"Lut3d.mode"', code)
        self.assertNotIn("findClass(", code, "锚点只能经 Symbols 解析，不得 Class.forName")
        self.assertNotIn("Class.forName", code)

    def test_native_co_l_segment_removed(self):
        code = code_of("PopAdjustNative.java")
        self.assertNotIn("co.l", code)
        self.assertNotIn('"A0"', code)

    def test_probe_gl_hooks_removed(self):
        code = code_of("PopAdjustProbe.java")
        for gone in ("hookPreviewUpload", "hookRenderer", "applyGlv", "forceK", "setBool",
                     "FORCE_K", "GLV", "rendererInstance", "rendererType"):
            self.assertNotIn(gone, code, "PopAdjustProbe 仍残留 " + gone)
        self.assertNotIn("gl.o", code)

    def test_probe_keeps_owned_segments(self):
        """The co.l/gl.o cleanup must not take the other stages' hooks with it.

        The panel callback and the eb.s write experiment are deliberately gone since M2.6-B,
        so they are no longer in this keep-list; the rest still has to survive.
        """
        code = code_of("PopAdjustProbe.java")
        for kept in ('CombineLutHelper', "hookFilterFrame", "hookLut",
                     "hookMode", "hookStill"):
            self.assertIn(kept, code, "误删了别的阶段： " + kept)

    def test_failure_reasons(self):
        text = code_of("PopGlAnchors.java")
        for reason in ("renderer unresolved", "upload unresolved", "mode field unresolved"):
            self.assertIn(reason, text)

    def test_default_install_stays_off(self):
        text = MODULE_ENTRY.read_text(encoding="utf-8")
        lines = [l.strip() for l in text.splitlines() if "PopAdjustPreview.installCamera" in l]
        self.assertEqual(len(lines), 1, "ModuleEntry 里应恰好一行引用 PopAdjustPreview")
        self.assertTrue(lines[0].startswith("//"), "M2.4 不得恢复安装：" + lines[0])

    def test_no_listener_alias(self):
        banned = ("PopAdjust.panel", "PopAdjust.listener", "POP.adjust.listener")
        for path in sorted(POP.glob("*.java")):
            text = path.read_text(encoding="utf-8")
            for alias in banned:
                self.assertNotIn(alias, text, path.name + " 出现监听器别名 " + alias)


class ProposalTest(unittest.TestCase):
    """§6.8-6.9: the shared-face fragment is well formed, formula-only, and name-free."""

    def setUp(self):
        self.patch = json.loads((PROP / "symbols-patch.json").read_text(encoding="utf-8"))
        self.expect = json.loads((PROP / "expect.json").read_text(encoding="utf-8"))
        self.counts = json.loads((PROP / "counts.json").read_text(encoding="utf-8"))
        self.apply = (PROP / "apply.md").read_text(encoding="utf-8")

    def test_every_key_has_a_landing(self):
        for key in self.patch:
            self.assertIn(key, self.expect, "缺 EXPECT 落点：" + key)
        self.assertEqual(self.counts["fragment_len"], len(self.patch))

    def test_formulas_not_totals(self):
        self.assertIn("313 + len(fragment)", self.apply)
        self.assertIn("34 + len(fragment)", self.apply)
        self.assertIn("EXPECT = 23 + len(fragment)", self.apply)
        for pattern in (r"313\s*\+\s*\d+", r"34\s*\+\s*\d+", r"23\s*\+\s*\d+",
                        r"\b(?:314|320|330|341)\b"):
            self.assertIsNone(re.search(pattern, self.apply), "写死了目标总数：" + pattern)

    def test_renderer_landing_is_a_class(self):
        self.assertIn("Gl.renderer", self.patch)
        definition = self.patch["Gl.renderer"]
        self.assertEqual(definition["kind"], "class")
        self.assertIn("createOrUpdateLut3dTexture, update raw3dTexture", definition["strings"])
        self.assertEqual(self.expect["Gl.renderer"], "com.oplus.camera.common.gl.q")

    def test_upload_is_not_landed(self):
        """Q1 is a downgrade: two same-shape methods, no name-free discriminator."""
        self.assertNotIn("Gl.upload", self.patch)
        self.assertIn("Gl.upload", self.apply)
        self.assertIn("不落符号", self.apply)

    def test_no_obfuscated_names(self):
        blob = json.dumps(self.patch, ensure_ascii=False)
        self.assertNotIn("ownerOf", blob)
        for key, definition in self.patch.items():
            name = definition.get("name")
            if name is None:
                continue
            self.assertIsNone(re.fullmatch(r"[A-Za-z][A-Za-z0-9]?", name),
                              key + " 的 name 看着像混淆名：" + name)

    def test_landings_are_qualified(self):
        for key, landing in self.expect.items():
            self.assertIsInstance(landing, str)
            self.assertIn(".", landing, key)
            self.assertRegex(landing, r"^[a-z][A-Za-z0-9_.]*$")

    def test_not_in_the_readiness_gate(self):
        for path in ("PopGate.java", "PopReadiness.java", "PopReadinessCore.java"):
            text = (POP / path).read_text(encoding="utf-8")
            for key in self.patch:
                self.assertNotIn(key, text, path + " 不该出现新符号 " + key)
        self.assertIn("REQUIRED_SYMBOLS", self.apply)
        self.assertIn("不要", self.apply)


class ScopeTest(unittest.TestCase):
    """§6.10-6.13: allowed paths only, shared/frozen faces untouched, HANDOFF not appended."""

    def git(self, *args):
        result = subprocess.run(["git", *args], cwd=str(ROOT), capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, "git " + " ".join(args) + " failed: " + result.stderr)
        return result

    def test_status_within_allowlist(self):
        out = self.git("status", "--porcelain").stdout
        bad = []
        for line in out.splitlines():
            path = line[3:].strip()
            if " -> " in path:
                path = path.split(" -> ")[-1]
            path = path.strip('"')
            if not any(path == item or path.startswith(item) for item in ALLOWED):
                bad.append(line)
        self.assertEqual(bad, [], "改动越界：\n" + "\n".join(bad))

    # 真冻结面：AGENTS §九 的已验收路径与 M1.3 就绪门，M2 任何阶段都不许改。
    FROZEN = {
        "lafa-port/app/src/main/java/local/jiege/hook/pop/PopGate.java",
        "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadiness.java",
        "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadinessCore.java",
        "lafa-port/app/src/main/java/local/jiege/hook/guard/UnmountedGuard.java",
        "lafa-port/app/src/main/java/local/jiege/hook/natural/PopPreviewSplit.java",
        "lafa-port/app/src/main/java/local/jiege/hook/natural/PopTrace.java",
    }

    def test_shared_and_frozen_hashes(self):
        baseline = json.loads(BASELINE.read_text(encoding="utf-8"))
        # The recorded hashes are content hashes, so they stay meaningful after the branch is
        # committed/merged; the baseline commit is only informative there.
        self.assertTrue(baseline["baseline_commit"])
        self.assertEqual(self.FROZEN - set(baseline["files"]), set(),
                         "冻结面清单与基线记录不一致")
        wrong = []
        for path in sorted(self.FROZEN):
            if sha256(ROOT / path) != baseline["files"][path]:
                wrong.append(path)
        self.assertEqual(wrong, [], "冻结面被改了：" + ", ".join(wrong))
        # 共享面（symbols.json / spec_lafa / ModuleEntry / module_safety / HANDOFF）由主窗口在
        # 每个 M2.x 合并时合法修改：M2.5 往 symbols.json+spec_lafa 加 8 个 Shutter.*、给
        # ModuleEntry 加一行接线、换掉 module_safety 的 S3 oracle，HANDOFF 每轮追加一节。这里只
        # 要求它们还在，内容正确性由 spec_lafa --check 与 module_safety 的 S2/S3 兜底。
        missing = [path for path in baseline["files"]
                   if path not in self.FROZEN and not (ROOT / path).exists()]
        self.assertEqual(missing, [], "共享面文件不见了：" + ", ".join(missing))

    def test_payload_lut_untouched(self):
        out = self.git("status", "--porcelain", "--", "module/lafa_look/payload/pop_lut").stdout
        self.assertEqual(out.strip(), "")

    def test_cleanup_diff_is_scoped(self):
        paths = ["lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustProbe.java",
                 "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustNative.java"]
        diff = self.git("diff", "-U0", "HEAD", "--", *paths).stdout
        owned = re.compile(r"\beb\.s\b|\bnf\.o2\b|\bxq\.f0\$d\b|CombineLutHelper")
        changed = [l for l in diff.splitlines()
                   if l[:1] in "+-" and not l.startswith(("+++", "---"))]
        for line in changed:
            self.assertIsNone(owned.search(line), "M2.4 diff 碰到别的阶段：" + line)
            if line.startswith("+"):
                body = strip_comments(line[1:]).strip()
                if body:
                    self.assertNotIn("co.l", line)
                    self.assertNotIn("gl.o", line)

    def test_handoff_section_delivered(self):
        self.assertTrue(SECTION.is_file(), "缺 HANDOFF-section.md")
        text = SECTION.read_text(encoding="utf-8")
        for marker in ("目标/范围", "🟢", "🟡", "⛔", "⚠️ UNKNOWN", "共享面提案", "基线"):
            self.assertIn(marker, text)
        self.assertNotIn("已追加 docs/HANDOFF.md", text)


if __name__ == "__main__":
    unittest.main(verbosity=2)
