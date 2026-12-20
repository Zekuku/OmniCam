#!/usr/bin/env python3
"""M2.6 host-only tests for the temporary panel probe and the deletion contract.

Scope: static assertions on the probe source, the install footprint, the old-probe
deletion patch, the repository scope and the symbol fragment. No device, no Gradle,
no network. Run from the worktree root:

    python3 tools/pop_m26_test.py

The tests never modify the repository. T7/T7b copy evidence into a temporary
directory and apply the deletion there.
"""

import difflib
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
POP = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
PROPOSAL = ROOT / "artifacts/pop-port/round5-m26/proposal"
PROBE = PROPOSAL / "probe"
_PROBE = "PopTemp" + "Panel" + "Probe"   # split so this host test is not itself a reference
PROBE_SRC = PROBE / (_PROBE + ".java")
# The real pre-cleanup baseline (main 7975c79); the A-phase patch sample predates M2.4.
BASELINE_SAMPLE = PROBE.parents[2] / "round5-m26b/evidence/PopAdjustProbe.7975c79.java"

FORBIDDEN_SUBSTRINGS = [
    "setResult(", "setBoolean", "setInt", "setObject", "callMethod(",
    "FileOutputStream", "Files.write", "ProcessBuilder", "Runtime.getRuntime",
    "GLES", "CaptureRequest", "Settings",
]

OBFUSCATED_LITERALS = [
    "xq.f0", "nf.o2", "eb.s", "zf.u", "yq.y", "qf.l2", "gl.o", "gl.q", "hg.b",
    "co.l", "PanelListener",
]

ALLOWED_CLASS_PREFIXES = ["com.", "android.", "java.", "local.", "de."]

# Files the unified contract says the executor must never write. The S2 oracle is exempted
# for M2.6-B only, because this stage owns emptying it; the hash is still checked for every
# other shared file, and T8 additionally proves the oracle itself is still a hard assertion.
SHARED_FILES = [
    "lafa-port/app/src/main/assets/symbols.json",
    "tools/spec_lafa.py",
    "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopGate.java",
    "tools/module_safety_test.py",
]

SHARED_EXEMPT = {"tools/module_safety_test.py"}

# M2.6-B scope: the probe this stage cleans up, the S2 oracle that listed its literals,
# and the tests that locked the pre-cleanup snapshot. The POP gate chain, symbols, module
# scripts and the settings page are not part of it: SHARED_FILES still proves the gate
# files are byte-identical to HEAD.
B_ALLOWED_PRODUCTION = {
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustProbe.java",
    # M4.2 base sliders: base injection is on by default and shares the pop_adjust_gl_off switch.
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopBaseFilter.java",
    # M4.2 (round 398): the preview pass and the APK version bump belong to the rainbow fix, not
    # to M2.6-B; the allow-list stays hard.
    "lafa-port/app/src/main/cpp/pop_adjust.cpp",
    "lafa-port/app/build.gradle.kts",
    # M4.2 C3 (round 400): SC32Lut in-range guard + regenerated SC LUT payload.
    "lafa-port/app/src/main/cpp/pop_path_remap.cpp",
    "module/lafa_look/bin/sc_lut.sh",
    "module/lafa_look/payload/sc_lut/SC32Lut6",
    "module/lafa_look/payload/sc_lut/SC32Lut7",
    "module/lafa_look/payload/sc_lut/SC32Lut8",
}

B_ALLOWED = {
    "tools/module_safety_test.py",
    "tools/pop_m26_test.py",
    "tools/pop_m24_test.py",
    # the two stage-scope tests cross-reference each other's allow-list in round 398
    "tools/pop_m23_test.py",
    "docs/HANDOFF.md",
    "docs/HANDOFF-archive.md",
    "docs/HANDOFF-index.md",
    "docs/pop-m26b-prompt.md",
    "tools/sc_lut_boost.py",
    "tools/sc_lut_test.py",
}

B_ALLOWED_PREFIXES = (
    "artifacts/pop-port/round5-m26b/",
    "artifacts/pop-port/round5-m26/",
)


def read(path):
    return Path(path).read_text(encoding="utf-8")


def strip_comments(text):
    """Remove // and /* */ comments (the probe has no comment markers in strings)."""
    text = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
    text = re.sub(r"//[^\n]*", " ", text)
    return text


def strip_strings(text):
    return re.sub(r'"(\\.|[^"\\])*"', '""', text)


def call_literals(text, names):
    """Return the quoted string literals passed to the named call forms."""
    out = []
    for name in names:
        for m in re.finditer(re.escape(name) + r"\s*\(\s*", text):
            tail = text[m.end():m.end() + 400]
            lit = re.match(r'"((?:\\.|[^"\\])*)"', tail)
            if lit:
                out.append(lit.group(1))
    return out


def git(*args):
    return subprocess.run(["git", *args], cwd=ROOT, capture_output=True,
                          text=True, check=True).stdout


class ProbeStaticTest(unittest.TestCase):
    """T1-T5: read-only, no obfuscated literals, marker off, budget, fail-closed."""

    @classmethod
    def setUpClass(cls):
        cls.raw = read(PROBE_SRC)
        cls.code = strip_comments(cls.raw)
        cls.code_ns = strip_strings(cls.code)

    def test_t1_read_only(self):
        for bad in FORBIDDEN_SUBSTRINGS:
            self.assertNotIn(bad, self.code_ns,
                             "probe must stay read-only: found %r" % bad)

    def test_t2_no_obfuscated_literals(self):
        literals = call_literals(self.code, ["findClass", "Class.forName", "hookAllMethods"])
        self.assertTrue(literals, "expected at least one class lookup")
        for lit in literals:
            self.assertTrue(
                any(lit.startswith(p) for p in ALLOWED_CLASS_PREFIXES),
                "class literal must use a stable prefix: %r" % lit)
        for bad in OBFUSCATED_LITERALS:
            for lit in literals:
                self.assertNotIn(bad, lit, "obfuscated literal in lookup: %r" % lit)

    def test_t3_marker_default_off(self):
        m = re.search(r"public\s+static\s+void\s+install\s*\([^)]*\)\s*\{", self.raw)
        self.assertIsNotNone(m, "install(ClassLoader) not found")
        body = self.raw[m.end():m.end() + 400]
        self.assertRegex(body, r"if\s*\(\s*!\s*MARKER\.exists\(\)\s*\)\s*\{")
        self.assertIn("return", body.split("Log.guard")[0],
                      "install must return before installing hooks")
        self.assertIn("temp", self.raw, "marker path must contain temp")

    def test_t4_budget(self):
        for name, limit in [("MAX_LINES", 120), ("PER_METHOD", 20), ("PER_SECOND", 10)]:
            m = re.search(r"int\s+" + name + r"\s*=\s*(\d+)\s*;", self.raw)
            self.assertIsNotNone(m, name + " constant missing")
            self.assertLessEqual(int(m.group(1)), limit, name + " over budget")
        emit = re.search(r"private\s+static\s+void\s+emit\s*\(", self.raw)
        self.assertIsNotNone(emit, "emit() missing")
        body = self.raw[emit.end():emit.end() + 2500]
        self.assertIn("MAX_LINES", body, "emit must check the total budget")
        self.assertIn("SEEN", body, "emit must deduplicate")
        self.assertIn("MAX_LINE", body, "emit must truncate a single line")
        self.assertNotIn("String.format(\"%f", self.raw)
        self.assertNotIn("Arrays.toString", self.raw)

    def test_t5_fail_closed(self):
        self.assertEqual(len(re.findall(r"findClass\s*\(", self.code)), 1,
                         "no candidate-class fallback: exactly one class lookup")
        self.assertIn("hooked == 0", self.code)
        self.assertRegex(self.code, r"hooked\s*==\s*0[^}]*UNKNOWN")
        self.assertIn("isPopActive", self.code)
        self.assertIn("catch (Throwable", self.code)


class InstallFootprintTest(unittest.TestCase):
    """T6: one line into PopPort.installHighPixel, shared files untouched."""

    def test_t6_one_line(self):
        before = read(PROBE / "PopPort.before.java")
        snippet = read(PROBE / "install.snippet")
        # The worktree must still equal the baseline (A phase only writes the patch).
        worktree = read(POP / "PopPort.java")
        self.assertEqual(worktree, before, "PopPort.java must be untouched in A phase")
        # Inserting the snippet adds exactly one line.
        lines = before.splitlines(keepends=True)
        idx = next(i for i, l in enumerate(lines)
                   if "installHighPixel" in l and "(" in l and ")" in l)
        inserted = lines[:idx + 1] + [snippet] + lines[idx + 1:]
        after = "".join(inserted)
        self.assertEqual(after.count("\n"), before.count("\n") + 1)
        self.assertEqual(after.replace(snippet, ""), before,
                         "removing the snippet must restore the baseline")
        # ModuleEntry must be untouched.
        self.assertTrue(any(p.endswith("ModuleEntry.java") for p in SHARED_FILES))


class DeleteTryRunTest(unittest.TestCase):
    """T7 / T7b: deleting the probe and the old-probe segments is exact."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="omnicam-m26-")
        self.addCleanup(self.tmp.cleanup)
        self.dir = Path(self.tmp.name)

    def test_t7_new_probe_removal(self):
        before = read(PROBE / "PopPort.before.java")
        snippet = read(PROBE / "install.snippet")
        target = self.dir / "PopPort.java"
        target.write_text(before, encoding="utf-8")
        with target.open("a", encoding="utf-8") as fh:
            fh.write(snippet)
        self.assertIn(snippet, target.read_text(encoding="utf-8"))
        # Delete the snippet and compare byte-for-byte with the baseline.
        text = target.read_text(encoding="utf-8")
        self.assertEqual(text.replace(snippet, ""), before)
        # No reference to the probe anywhere in production trees.
        for tree in ["lafa-port", "module", "tools"]:
            out = subprocess.run(["grep", "-RIn", _PROBE, str(ROOT / tree)],
                                 capture_output=True, text=True)
            self.assertEqual(out.returncode, 1,
                             _PROBE + " must not exist in %s" % tree)

    def test_t7b_old_probe_deletion(self):
        before_path = PROBE / "PopAdjustProbe.before.java"
        patch_path = PROBE / "delete-old-panel.patch"
        before = read(before_path)
        self.assertIn('findClass("xq.f0$d"', before)
        self.assertIn('findClass("eb.s"', before)

        # The patch is validated against the frozen pre-cleanup sample only. The live file has
        # already been cleaned, so a dry-run against it proves nothing (M2.6-B, §4).
        co_before = len(re.findall(r"co\.l", before))
        gl_before = len(re.findall(r"gl\.o", before))
        self.assertTrue(co_before and gl_before, "baseline must contain co.l/gl.o")

        target = self.dir / "PopAdjustProbe.java"
        shutil.copy(before_path, target)
        proc = subprocess.run(["patch", "-p1"], cwd=self.dir,
                              input=read(patch_path), capture_output=True, text=True)
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        after = read(target)

        self.assertNotIn('findClass("xq.f0$d"', after)
        self.assertNotIn('findClass("eb.s"', after)
        self.assertEqual(len(re.findall(r"co\.l", after)), co_before,
                         "co.l belongs to M2.4 and must survive")
        self.assertEqual(len(re.findall(r"gl\.o", after)), gl_before,
                         "gl.o belongs to M2.4 and must survive")
        # Only the two M2.6 sections disappeared; the rest of the probe remains.
        for kept in ["hookLut", "hookCombine", "hookMode", "hookStill",
                     "booleanSetter", "popMode"]:
            self.assertIn(kept, after, "unrelated segment removed: " + kept)
        self.assertNotIn("hookPanel", after)
        self.assertNotIn("describeKey", after)
        self.assertNotIn("writeCaptureKeys", after)
        # M2.1 already resolved Capture's eb.s by symbolising the file, and this patch
        # must not touch it at all: the deleted file list is exactly PopAdjustProbe.java.
        patch_names = set()
        for line in read(patch_path).splitlines():
            m = re.match(r"(?:---|\+\+\+)\s+(?:a|b)/(\S+)", line)
            if m:
                patch_names.add(m.group(1))
        self.assertEqual(patch_names, {"PopAdjustProbe.java"},
                         "the deletion patch may only touch PopAdjustProbe.java")
        capture = read(POP / "PopAdjustCapture.java")
        self.assertNotIn('findClass("eb.s"', capture,
                         "Capture's eb.s is M2.1's job and is already resolved")

        # The tree itself must now carry the cleaned file: same deletions, same survivors.
        live = read(POP / "PopAdjustProbe.java")
        for gone in ('findClass("xq.f0$d"', 'findClass("eb.s"', "hookPanel", "describeKey",
                     "writeCaptureKeys", "base == 2"):
            self.assertNotIn(gone, live, "live probe still carries " + gone)
        for kept in ["hookLut", "hookCombine", "hookEncoder", "hookMode", "hookStill",
                     "hookFilterFrame", "booleanSetter", "popMode", "if (base == 1"]:
            self.assertIn(kept, live, "live probe lost " + kept)
        self.assertLessEqual(len(live.splitlines()), 1000, "PopAdjustProbe over the file limit")

        # The A-phase sample predates M2.4, so the contract is also checked against the real
        # baseline: the live file may only lose the six areas, nothing else.
        baseline = read(BASELINE_SAMPLE)
        self.assertEqual(len([l for l in baseline.splitlines() if "co.l" in l]), 0)
        removed = [line for line in difflib.unified_diff(
            baseline.splitlines(), live.splitlines(), lineterm="", n=0)
            if line.startswith("-") and not line.startswith("---")]
        self.assertTrue(removed, "the live probe is identical to the baseline")
        # Nothing belonging to a kept section may disappear: the only lines that go are the two
        # removed sections, their blank lines, the renumbered headers and the reworded comment.
        # "base == 1" is absent on purpose: deleting the base==2 branch mechanically rewrites
        # "else if (base == 1 …)" into "if (base == 1 …)", which the live-tree check above covers.
        kept_markers = ("hookLut", "hookCombine", "hookEncoder", "hookMode", "hookStill",
                        "hookFilterFrame", "booleanSetter", "popMode", "CombineLutHelper")
        for line in removed:
            body = line[1:].strip()
            if not body:
                continue
            for marker in kept_markers:
                self.assertNotIn(marker, body,
                                 "deleted a line that belongs to a kept section: " + line)
        self.assertEqual(len(live.splitlines()), len(baseline.splitlines()) - 62)


class CompileTest(unittest.TestCase):
    """T10: the cleaned probe still compiles (host javac, no Gradle, no device)."""

    # Reused by the reviewer: same command as evidence/javac.txt.
    ANDROID_JAR = Path("/home/zeku/tools/android-sdk/platforms/android-37.0/android.jar")
    XPOSED_JAR = ROOT / "lafa-port/app/libs/api-82.jar"

    def test_t10_probe_compiles(self):
        javac = shutil.which("javac")
        if not javac or not self.ANDROID_JAR.is_file() or not self.XPOSED_JAR.is_file():
            self.skipTest("javac / android.jar / api-82.jar not available on this host")
        with tempfile.TemporaryDirectory(prefix="omnicam-m26-javac-") as tmp:
            root = Path(tmp)
            stub = root / "stub/local/jiege/hook/common/Log.java"
            stub.parent.mkdir(parents=True)
            stub.write_text(
                "package local.jiege.hook.common;\n"
                "public final class Log {\n"
                "    private Log() {}\n"
                "    public static void i(String tag, String message) {}\n"
                "    public static void e(String tag, String message, Throwable error) {}\n"
                "    public static void guard(String tag, String part, Installer installer) {\n"
                "        try { installer.install(); } catch (Throwable ignored) {}\n"
                "    }\n"
                "    public interface Installer { void install() throws Throwable; }\n"
                "}\n", encoding="utf-8")
            proc = subprocess.run(
                [javac, "-Xlint:all", "-cp", "%s:%s" % (self.ANDROID_JAR, self.XPOSED_JAR),
                 "-sourcepath", str(root / "stub"), "-d", str(root / "out"),
                 str(stub), str(POP / "PopAdjustProbe.java")],
                capture_output=True, text=True)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertEqual(proc.stderr.strip(), "", "javac printed warnings: " + proc.stderr)


class ScopeTest(unittest.TestCase):
    """T8: repository scope and shared-surface hashes."""

    def test_t8_scope(self):
        # Shared files must be byte-identical to HEAD.
        for rel in SHARED_FILES:
            head = git("rev-parse", "HEAD:" + rel).strip()
            work = git("hash-object", rel).strip()
            if rel in SHARED_EXEMPT:
                # Exempted for this stage only: M2.6-B owns the S2 oracle. It must still be a
                # hard assertion, i.e. the scan set is compared for equality, not disabled.
                oracle = read(ROOT / rel)
                self.assertIn("EXPECTED_CLASS_LITERALS = set()", oracle)
                self.assertIn("assertEqual(set(literals), self.EXPECTED_CLASS_LITERALS,", oracle)
                continue
            self.assertEqual(work, head, "shared file changed: " + rel)
        for rel in sorted((ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop")
                          .glob("PopReadiness*.java")):
            rel_posix = rel.relative_to(ROOT).as_posix()
            head = git("rev-parse", "HEAD:" + rel_posix).strip()
            work = git("hash-object", rel_posix).strip()
            self.assertEqual(work, head, "shared file changed: " + rel_posix)

        # M2.6-B is the cleanup stage: it may touch the probe, the S2 oracle and the tests that
        # locked the old snapshot, and nothing else. Written by path (not by staging state), so it
        # keeps holding whether these files are staged or committed.
        for line in git("status", "--porcelain").splitlines():
            path = line[3:].strip()
            if not path:
                continue
            if path.startswith(("lafa-port/", "module/")):
                # production trees: only the probe this stage owns may change
                self.assertIn(path, B_ALLOWED_PRODUCTION,
                              "production file touched: " + path)
                continue
            allowed = (path in B_ALLOWED
                       or any(path.startswith(prefix) for prefix in B_ALLOWED_PREFIXES))
            self.assertTrue(allowed, "file outside the allowed areas: " + path)


class SymbolFragmentTest(unittest.TestCase):
    """T9: the fragment carries at most the canonical id, no aliases or cycles."""

    def test_t9_fragment(self):
        data = json.loads(read(PROPOSAL / "spec-fragment.json"))
        defs = data.get("definitions", {})
        self.assertLessEqual(len(defs), 1, "at most one new key")
        for key in defs:
            self.assertEqual(key, "POP.adjust.panel")
        blob = json.dumps(data)
        for bad in ["PanelListener", "PanelListener.a", "PopAdjust.listener",
                    "PopAdjust.callback"]:
            self.assertNotIn(bad, blob)
        for bad in ["ownerOf", '"in"', '"name"']:
            self.assertNotIn(bad, blob)

        readme = read(PROPOSAL / "README.md")
        self.assertIn("313 + len(fragment)", readme)
        self.assertIn("34 + len(fragment)", readme)
        for fixed in ["314", "315", "320"]:
            self.assertNotIn("= " + fixed, readme,
                             "counts must use the formula, not a fixed value")


if __name__ == "__main__":
    unittest.main(verbosity=2)
