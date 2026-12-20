#!/usr/bin/env python3
"""M2.5 host-only checks for the shutter-geometry proposal.

No Gradle, no adb, no device: the file only reads the proposal and the two Java files. The merged
oracle (symbols.json + EXPECT + ModuleEntry call) lives in module_safety_test.py S3 and stays red
in this tree by design; everything here is about the proposal being internally consistent and the
code being fail-closed. Every checker is exercised against a mutated copy too, so the assertions
are proven to be able to fail.
"""

import json
import os
import re
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PROP = Path("/home/zeku/DSHWorkspace/OmniCam/artifacts/pop-port/round5-m25/proposal")
JAVA = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop/PopShutterGeometry.java"
SYMBOLS = ROOT / "lafa-port/app/src/main/assets/symbols.json"
PORT = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop/PopPort.java"
ENTRY = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java"
SHARED = (
    "lafa-port/app/src/main/assets/symbols.json",
    "tools/spec_lafa.py",
    "tools/module_safety_test.py",
    "docs/HANDOFF.md",
    "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java",
)
REQUIRED = (
    "Shutter.draw", "Shutter.geometry", "Shutter.drawRounded", "Shutter.ringDraw",
    "Shutter.rects", "Shutter.linears", "Shutter.sweep", "Shutter.ringPaint",
)
OLD_NAMES = ("b3", "t4", "H4", "j1", "s3", "k1")
PLACEHOLDER = re.compile(r"<(?!(?:init|clinit)>)[^>]*>")


def merged_tree():
    """True once the main window has applied the fragment (post-merge checks still run)."""
    try:
        camera = json.loads(SYMBOLS.read_text(encoding="utf-8"))["camera"]
    except (OSError, ValueError, KeyError):
        return False
    return set(REQUIRED) <= set(camera)


def load(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def refs(value):
    if isinstance(value, str):
        return [value[1:]] if value.startswith("@") else []
    if isinstance(value, list):
        return [item[1:] for item in value if isinstance(item, str) and item.startswith("@")]
    return []


def fragment_problems(frag):
    problems = []
    camera, expect = frag.get("camera", {}), frag.get("expect", {})
    if set(camera) != set(REQUIRED):
        problems.append("camera keys %s != required %s" % (sorted(camera), sorted(REQUIRED)))
    if set(expect) != set(camera):
        problems.append("expect keys do not match camera keys")
    for key, definition in camera.items():
        if "ownerOf" in definition:
            problems.append(key + ": ownerOf is not allowed in M2.5")
        if key != "Shutter.draw" and "name" in definition:
            problems.append(key + ": obfuscated name is not allowed")
        for ref in refs(definition.get("calledBy")) + refs(definition.get("readBy")) + refs(definition.get("writtenBy")):
            if ref not in camera:
                problems.append(key + ": dangling @" + ref)
    for section in ("camera", "expect", "rewrites"):
        for key, value in frag.get(section, {}).items():
            if PLACEHOLDER.search(str(value)):
                problems.append("%s/%s still has a placeholder" % (section, key))
    return problems


def marker_problems(text):
    problems = []
    if "/data/user/0/com.oplus.camera/files/jiege/pop_shutter_geometry" not in text:
        problems.append("marker path missing")
    if "MARKER.exists()" not in text:
        problems.append("marker is not stat'ed")
    if "createNewFile" in text or "mkdirs" in text:
        problems.append("marker is created by the hook")
    if "findAndHookMethod" in text:
        head = text[: text.index("findAndHookMethod")]
        if "MARKER.exists()" not in head:
            problems.append("hook installs before the marker check")
    return problems


def order_problems(text):
    problems = []
    if "symbols.has(REQUIRED)" not in text:
        problems.append("no has(REQUIRED) gate")
    elif "findAndHookMethod" in text and text.index("symbols.has(REQUIRED)") > text.index("findAndHookMethod"):
        problems.append("hook installs before the symbol check")
    return problems


def entry_problems(entry_text):
    """The added call must sit inside the popHooks() block, after installResources."""
    call = "PopPort.installShutterGeometry(classLoader)"
    problems = []
    if call not in entry_text:
        return ["installShutterGeometry call missing"]
    if "if (popHooks()) {" not in entry_text:
        return ["popHooks block missing"]
    start = entry_text.index("if (popHooks()) {")
    end = entry_text.index("\n                }", start)
    if not start < entry_text.index(call) < end:
        problems.append("call is outside popHooks()")
    if "PopPort.installResources(classLoader)" not in entry_text[: entry_text.index(call)]:
        problems.append("call is before installResources")
    return problems


class ProposalTest(unittest.TestCase):
    def setUp(self):
        self.frag = load(PROP / "symbols-fragment.json")

    def test_fragment_is_complete(self):
        self.assertEqual(fragment_problems(self.frag), [])

    def test_replay_passed(self):
        text = (PROP / "replay.txt").read_text(encoding="utf-8")
        self.assertIn("0 missing", text)
        self.assertIn("EXPECT all landed", text)
        self.assertIn("CAMERA_KEYS = 313 + 8 - 0 = 321", text)
        self.assertIn("patches = 34 + 8 + 0 = 42", text)
        self.assertIn("EXPECT = 23 + 8 + 0 = 31", text)
        self.assertGreaterEqual(
            os.path.getmtime(PROP / "replay.txt"),
            max(os.path.getmtime(PROP / "symbols-fragment.json"),
                os.path.getmtime(PROP / "replay_m25.py")),
            "replay.txt is older than the fragment/script: rerun replay_m25.py")

    def test_java_is_fail_closed(self):
        text = JAVA.read_text(encoding="utf-8")
        self.assertEqual(marker_problems(text), [])
        self.assertEqual(order_problems(text), [])
        self.assertIn("Shutter.geometry", text)
        self.assertNotIn("findClass(", text)
        for word in ("adb", "su ", "mount", "gradlew"):
            self.assertNotIn(word, text)

    def test_java_does_not_hardcode_old_fields(self):
        text = JAVA.read_text(encoding="utf-8")
        self.assertEqual([name for name in OLD_NAMES if '"%s"' % name in text], [])

    def test_port_wrapper_is_guarded(self):
        text = PORT.read_text(encoding="utf-8")
        self.assertIn("public static void installShutterGeometry(ClassLoader classLoader)", text)
        self.assertIn("PopShutterGeometry.install(classLoader)", text)
        block = text[text.index("installShutterGeometry"):]
        self.assertIn("catch (Throwable error)", block[: block.index("\n    }")])
        self.assertLessEqual(len(text.splitlines()), 100)

    def test_java_and_port_within_line_caps(self):
        self.assertLessEqual(len(JAVA.read_text(encoding="utf-8").splitlines()), 300)
        self.assertLessEqual(len(PORT.read_text(encoding="utf-8").splitlines()), 100)

    def test_module_entry_diff_is_one_line_inside_pop_hooks(self):
        diff = (PROP / "module-entry.diff").read_text(encoding="utf-8")
        added = [line for line in diff.splitlines() if line.startswith("+") and not line.startswith("+++")]
        self.assertEqual(len(added), 1, "module-entry.diff must add exactly one line")
        self.assertIn("PopPort.installShutterGeometry(classLoader)", added[0])
        self.assertIn('skip("no_pop_rest")', added[0])
        original = ENTRY.read_text(encoding="utf-8")
        anchor = '                    if (!skip("no_pop_rest")) PopPort.installResources(classLoader);'
        self.assertIn(anchor, original)
        patched = original.replace(anchor, anchor + "\n" + added[0][1:])
        self.assertEqual(entry_problems(patched), [])
        # negative control: move it above the popHooks block
        moved = patched.replace(added[0][1:] + "\n", "")
        moved = moved.replace("if (popHooks()) {", added[0][1:] + "\n                if (popHooks()) {")
        self.assertNotEqual(entry_problems(moved), [])

    def test_s3_diff_scope(self):
        diff = (PROP / "module-safety-s3.diff").read_text(encoding="utf-8")
        touched = re.findall(r"^[+-][^+-].*$", diff, re.M)
        self.assertTrue(touched)
        self.assertIn('required = re.findall', diff)
        self.assertIn("test_pop_shutter_geometry_has_complete_symbols_or_safe_disable", diff)
        self.assertIn("import sys", diff)
        self.assertNotIn("def test_pop_adjust", diff)
        original = (ROOT / "tools/module_safety_test.py").read_text(encoding="utf-8")
        # Post-merge the oracle is already in the tree; applying the diff again would not match.
        already = merged_tree() and "required = re.findall" in original
        result = original if already else apply_unified(original, diff)
        self.assertEqual(len(re.findall(r"def test_", result)), len(re.findall(r"def test_", original)))
        self.assertLessEqual(len(result.splitlines()), 1000)

    def test_spec_patch_uses_formula(self):
        diff = (PROP / "spec-lafa.patch").read_text(encoding="utf-8")
        self.assertIn("CAMERA_KEYS = 313 + 8", diff)
        self.assertNotIn("CAMERA_KEYS = 321", diff)
        self.assertIn("len(M2.5 fragment)", diff)
        added = "".join(line for line in diff.splitlines(True) if line.startswith("+"))
        self.assertIn("M2.5 rebuilt the shutter geometry", added)
        self.assertNotIn("only PopShutterGeometry reads them", added)

    def test_shared_surface_untouched(self):
        entries = subprocess.run(
            ["git", "-C", str(ROOT), "status", "--porcelain"],
            text=True, capture_output=True, check=True,
        ).stdout.splitlines()
        changed = {line[3:].strip() for line in entries}
        changed.discard("tools/pop_m25_test.py")  # this proposal's own test file
        if merged_tree():
            # Post-merge the shared files are supposed to carry the proposal; they must not touch
            # the gate/readiness/device surface.
            forbidden = {
                "lafa-port/app/src/main/java/local/jiege/hook/pop/PopGate.java",
                "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadiness.java",
                "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadinessCore.java",
                "tools/phone.sh",
                "tools/device_gateway.py",
                "module/lafa_look/payload/pop_manifest.json",
            }
            self.assertEqual(sorted(changed & forbidden), [], "post-merge touches a forbidden file")
        else:
            self.assertEqual(sorted(changed), [
                "lafa-port/app/src/main/java/local/jiege/hook/pop/PopPort.java",
                "lafa-port/app/src/main/java/local/jiege/hook/pop/PopShutterGeometry.java",
            ])
            for path in SHARED:
                self.assertNotIn(path, changed)

    def test_mutations_are_caught(self):
        java = JAVA.read_text(encoding="utf-8")
        self.assertNotEqual(marker_problems(java.replace("if (!MARKER.exists())", "if (false)")), [])
        self.assertNotEqual(order_problems(java.replace("if (!symbols.has(REQUIRED))", "if (false)")), [])
        dangling = json.loads(json.dumps(self.frag))
        dangling["camera"]["Shutter.geometry"]["calledBy"] = ["@Shutter.nope"]
        self.assertNotEqual(fragment_problems(dangling), [])


def apply_unified(original, diff):
    """Apply the single-file unified diff produced by GNU diff -u (context lines only)."""
    lines = original.splitlines(keepends=True)
    out = []
    position = 0
    for line in diff.splitlines(keepends=True):
        if line.startswith("---") or line.startswith("+++"):
            continue
        if line.startswith("@@"):
            match = re.match(r"@@ -(\d+)", line)
            target = int(match.group(1)) - 1
            out.extend(lines[position:target])
            position = target
            continue
        if line.startswith(" "):
            out.append(lines[position])
            position += 1
        elif line.startswith("+"):
            out.append(line[1:])
        elif line.startswith("-"):
            position += 1
    out.extend(lines[position:])
    return "".join(out)


if __name__ == "__main__":
    unittest.main()
