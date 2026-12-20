"""Host-only checks for POP M2.1 (capture request write entry).

Run: python3 tools/pop_m21_test.py

The stage replaces every hard-coded 7.006.120 anchor in PopAdjustCapture with Symbols lookups:
the capture-key registry, the four BaseMode setters, the store writer, the mode field and the
Lut3d singleton. These checks pin the structural contract and the offline replay, compile the class
against stubs, and drive the pure functions the hook relies on (reset then drag must not write the
old three axes back).

Nothing here touches the phone, Gradle, REA or the network.
"""
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = Path("/home/zeku/DSHWorkspace/OmniCam")
PROPOSAL = MAIN / "artifacts/pop-port/round5-m2x/proposal"  # canonical evidence, never a copy
FRAGMENT = PROPOSAL / "m21-spec-fragment.json"
EXPECT = PROPOSAL / "m21-expect-fragment.json"
COUNTS = PROPOSAL / "m21-counts.json"
BEFORE = PROPOSAL / "m21-before-symbols.json"
BASELINE = PROPOSAL / "m21-tests-baseline.txt"

SPEC = ROOT / "lafa-port/app/src/main/assets/symbols.json"
POP = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
CAPTURE = POP / "PopAdjustCapture.java"
LIVE = POP / "PopAdjustLive.java"
SYMBOLS_JAVA = POP / "PopAdjustSymbols.java"
TEST_FILE = ROOT / "tools/pop_m21_test.py"
SHARED = [
    "lafa-port/app/src/main/assets/symbols.json",
    "tools/spec_lafa.py",
    "tools/module_safety_test.py",
    "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopGate.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadiness.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadinessCore.java",
]
FORBIDDEN = [
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustProbe.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustNative.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustPreview.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopBaseFilter.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopShutterGeometry.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopBaseProbe.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopColorTag.java",
    "lafa-port/app/src/main/java/local/jiege/hook/guard/UnmountedGuard.java",
    "lafa-port/app/src/main/cpp/pop_adjust.cpp",
]
OWN = {"POP.adjust.keys", "POP.adjust.setter.sat", "POP.adjust.setter.light",
       "POP.adjust.setter.tone", "POP.adjust.setter.temp", "POP.adjust.storeWrite"}
REFERENCED = {"POP.adjust.panel", "Lut3d.mode"}
ALLOWED = {
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustCapture.java",
    "tools/pop_m21_test.py",
}
ALLOWED_PREFIXES = ()


def read(path):
    return Path(path).read_text(encoding="utf-8")


def capture_text():
    return read(CAPTURE)


def fragment():
    """The six definitions, flat: id -> structural constraints (task book section 6.1)."""
    return json.loads(read(FRAGMENT))


def expect():
    return json.loads(read(EXPECT))


def git(*args):
    return subprocess.run(["git", "-C", str(ROOT)] + list(args),
                          capture_output=True, text=True)


def spec_module():
    sys.path.insert(0, str(ROOT / "tools"))
    import spec_lafa  # noqa: E402
    return spec_lafa


def tool(name):
    local = ROOT / "tools/jdk/bin" / name
    if local.is_file():
        return str(local)
    return shutil.which(name)


class AnchorTest(unittest.TestCase):
    def test_no_obsolete_anchors(self):
        text = capture_text()
        forbidden = ['"eb.s"', '"y6"', '"N4"', '"Y3"', '"i4"',
                     'field(lut, "P")', 'field(mode, "W0")', 'field(mode, "P")',
                     '"$b"', 'getDeclaredField("a")', 'callMethod(store, "v"', 'callMethod(']
        for needle in forbidden:
            self.assertNotIn(needle, text, "hard-coded 7.006.120 anchor survived: " + needle)
        self.assertNotRegex(text, r'"v"\s*,', "the old store call signature must be gone")
        self.assertNotRegex(text, r'getDeclaredField\("(v|w|x|y|P|W0)"\)',
                            "cached value fields must be gone")

    def test_mode_field_is_symbol(self):
        text = capture_text()
        self.assertIn('"Lut3d.mode"', text)
        self.assertIn("symbols.field(MODE)", text)
        self.assertIn('"retroCamera"', text)
        self.assertIn("String.class.equals(mode.getType())", text)
        # 7.006.424: Lut3d.mode is an instance field; requiring static would refuse every install.
        self.assertIn("Modifier.isStatic(mode.getModifiers())", text)
        self.assertNotIn("!Modifier.isStatic(mode.getModifiers())", text)
        self.assertIn("is not an instance String", text)
        self.assertNotIn('"P"', text)

    def test_marker_retained(self):
        text = capture_text()
        self.assertIn("pop_adjust_capture_off", text)
        self.assertIn("OFF.exists()", text)
        hook = text[text.index("afterHookedMethod"):]
        self.assertIn("OFF.exists()", hook, "the marker must be checked on every event")
        self.assertIn("last", text, "the log dedupe field is gone")


class FragmentTest(unittest.TestCase):
    def test_symbol_ids_match_fragment(self):
        text = capture_text()
        constants = dict(re.findall(r'static final String (\w+) = "(POP\.[A-Za-z.]+)";', text))
        constants["MODE"] = "Lut3d.mode" if 'static final String MODE = "Lut3d.mode";' in text else ""
        if "PopAdjustSymbols.PANEL" in text:
            constants["PANEL"] = "POP.adjust.panel"
        setters = re.search(r"String\[\] SETTERS = \{(.*?)\};", text, re.S)
        self.assertIsNotNone(setters, "the setter id array is gone")
        setters = set(re.findall(r'"(POP\.[A-Za-z.]+)"', setters.group(1)))
        # Every id the class can ask for: the constants it defines, the shared canonical listener
        # and the setter array. Nothing else may appear.
        asked = {v for k, v in constants.items() if v} | setters
        self.assertEqual(asked, OWN | REFERENCED,
                         "the ids Java asks for and the fragment must be one set")
        # The fail-closed gate must actually ask for every one of them.
        gate = text[text.index("private static List<String> missing("):]
        gate = gate[:gate.index("return missing;")]
        gate_ids = set()
        if re.search(r"for \(String \w+ : SETTERS\)", gate):
            gate_ids |= setters
        for name in re.findall(r"ids\.add\((\w+)\);", gate):
            if name == "SETTERS":
                gate_ids |= setters
            elif name in constants and constants[name]:
                gate_ids.add(constants[name])
        self.assertEqual(gate_ids, OWN | REFERENCED,
                         "a symbol skipped by the gate would install a partial hook")
        self.assertEqual(set(fragment()), OWN)
        self.assertNotIn("POP.adjust.panel", fragment(),
                         "M2.2 defines the canonical listener; M2.1 only references it")

    def test_fragment_schema_and_formula_counts(self):
        data = fragment()
        exp = expect()
        self.assertEqual(set(data), set(exp),
                         "fragment and EXPECT must have the same key set")
        blob = json.dumps(data)
        self.assertNotIn('"name"', blob, "an obfuscated name is not a fingerprint")
        self.assertNotIn("ownerOf", blob, "this stage has no owner relation")
        before = json.loads(read(BEFORE))["camera"]
        current = json.loads(read(SPEC))["camera"]
        counts = json.loads(read(COUNTS))
        n = len(data)
        merged = set(current) & set(data) == set(data)
        if merged:
            # The main window applied the fragment: every definition must be present verbatim and
            # nothing else may have changed.
            for key, definition in data.items():
                self.assertEqual(current.get(key), definition,
                                 "merged fragment drifted from the proposal: " + key)
            # 后续 M2.x 阶段在同一棵树上追加自己的键（M2.5 加 8 个 Shutter.*），所以这里只要求
            # 本阶段的键全集都在、数值不低于本阶段记录；多出来的键归各自阶段的门禁管。
            self.assertLessEqual(set(before) | set(data), set(current),
                                 "本阶段合并后的键被删了")
            self.assertLessEqual(counts["after"]["camera"], len(current))
        else:
            self.assertEqual(set(current), set(before),
                             "the tree changed outside this stage's proposal: "
                             + repr(sorted(set(current) ^ set(before))[:5]))
            self.assertEqual(set(before) & set(data), set(),
                             "a fragment key already exists in the tree")
        self.assertEqual(counts["delta"]["fragment"], n)
        self.assertEqual(counts["delta"]["expect"], len(exp))
        self.assertEqual(counts["before"]["camera"], len(before))
        self.assertEqual(counts["after"]["camera"], counts["before"]["camera"] + n)
        self.assertEqual(counts["after"]["patches"], counts["before"]["patches"] + n)
        self.assertEqual(counts["after"]["expect"], counts["before"]["expect"] + n)
        # counts.head is the baseline the fragment was measured on, not the merge commit.
        self.assertEqual(counts["head"], json.loads(read(BEFORE))["head"])
        self.assertEqual(counts["beforeSymbols"], BEFORE.name)
        self.assertEqual(counts["baseline"], BASELINE.name)
        self.assertTrue(BASELINE.is_file(), "the recorded baseline output is missing")

    def test_counts_match_the_tree(self):
        counts = json.loads(read(COUNTS))
        spec_lafa = spec_module()
        current = json.loads(read(SPEC))["camera"]
        merged = set(current) & set(fragment()) == set(fragment())
        stage = "after" if merged else "before"
        # merged 之后 spec 是累加的：后续阶段会继续往 PATCH/EXPECT 里加键，所以只比下界。
        self.assertLessEqual(counts[stage]["patches"], len(spec_lafa.PATCH))
        self.assertLessEqual(counts[stage]["expect"], len(spec_lafa.EXPECT))
        self.assertGreaterEqual(counts["before"]["camera"], 313)

    def test_reference_graph_acyclic(self):
        defs = fragment()
        edges = {}
        for key, definition in defs.items():
            target = definition.get("ownerOf") or definition.get("in")
            if target and target.startswith("@"):
                edges.setdefault(target[1:], []).append(key)
                edges.setdefault(key, [])
        visiting, done = set(), set()

        def walk(node):
            if node in visiting:
                raise AssertionError("class/member cycle through " + node)
            if node in done:
                return
            visiting.add(node)
            for child in edges.get(node, []):
                walk(child)
            visiting.remove(node)
            done.add(node)

        for node in list(edges):
            walk(node)
        self.assertNotIn("ownerOf", json.dumps(defs))


class ReplayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sys.path.insert(0, str(ROOT / "OmniCam-Muse/tools/symbols"))
        os.environ.setdefault("SYMBOLS_WORK", str(ROOT / "symbols_work"))
        import spec_eval  # noqa: E402
        cls.spec_eval = spec_eval
        cls.spec = json.loads(read(SPEC))["camera"]
        cls.candidate = dict(cls.spec)
        cls.candidate.update(fragment())
        cls.base = spec_eval.Replay("lafa_cam_424", cls.spec).run()
        cls.result = spec_eval.Replay("lafa_cam_424", cls.candidate).run()

    def test_own_keys_land_once_and_match_expect(self):
        exp = expect()
        for key in sorted(OWN):
            hits = self.result.get(key)
            self.assertIsInstance(hits, list, "unresolved: " + key)
            self.assertEqual(len(hits), 1, "not a single landing: " + key)
            self.assertEqual(self.spec_eval.label(hits[0]), exp[key], "landing moved: " + key)

    def test_zero_regression(self):
        for key, landing in self.base.items():
            self.assertEqual(self.result.get(key), landing, "existing symbol moved: " + key)


class JavaContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = capture_text()

    def test_fail_closed_before_hooks(self):
        text = self.text
        gate = text.index("if (!missing.isEmpty())")
        first_hook = text.index("XposedBridge.hookMethod")
        self.assertLess(gate, first_hook, "the fail-closed gate must run before any hook")
        block = text[gate:text.index("}", gate) + 1]
        self.assertIn("Log.i", block)
        self.assertIn("return false", block)
        self.assertNotIn("catch", block, "the missing branch may not swallow anything")
        self.assertEqual(text.count("XposedBridge.hookMethod"), 1,
                         "all four setters go through one hook helper, installed once")

    def test_zero_gate_uses_live_snapshot(self):
        text = self.text
        self.assertIn("PopAdjustLive.snapshot()", text)
        self.assertNotRegex(text, r"(?m)^\s*(?:private|public|protected)?\s*static\s+(?:final\s+)?int\[\]\s+\w+\s*[;=]",
                            "this class may not keep its own value cache")
        self.assertNotIn("VALUE_FIELDS", text)
        self.assertNotRegex(text, r'getDeclaredField\("(v|w|x|y)"\)')
        self.assertIn("shouldWrite(values)", text)
        self.assertLess(text.index("if (values == null) return;"),
                        text.index("storeWrite.invoke"),
                        "a missing live set must return before any store write")

    def test_writes_all_four_keys(self):
        text = self.text
        self.assertIn("writeAll(", text)
        self.assertRegex(text, r"for \(int i = 0; i < keys\.length; i\+\+\)")
        self.assertIn("storeWrite.invoke(store, keys[i]", text)
        self.assertNotRegex(text, r"keys\[(index|slot)\]", "no single-axis write path")
        self.assertIn("Boolean.TRUE", text)

    def test_shared_surface_untouched(self):
        for path in SHARED + FORBIDDEN:
            status = git("status", "--porcelain", "--", path).stdout.strip()
            self.assertEqual(status, "", path + " must stay untouched by M2.1")

    def test_scope_allowed_files(self):
        status = git("status", "--porcelain").stdout
        outside = []
        for line in status.splitlines():
            path = line[3:].strip()
            if " -> " in path:
                path = path.split(" -> ")[-1]
            path = path.strip('"')
            if path in ALLOWED or path.startswith(ALLOWED_PREFIXES):
                continue
            outside.append(path)
        self.assertEqual(outside, [], "files outside the M2.1 scope: " + repr(outside))


class ScopeTest(unittest.TestCase):
    def test_canonical_panel_referenced_once(self):
        spec = json.loads(read(SPEC))
        self.assertIn("POP.adjust.panel", spec["camera"])
        self.assertEqual(spec["camera"]["POP.adjust.panel"].get("kind"), "method")
        self.assertNotIn("POP.adjust.panel", fragment(),
                         "M2.1 must not define the canonical listener (only call it by reference)")
        for path in (FRAGMENT, EXPECT):
            self.assertNotIn("PopAdjust.callback", read(path))
            self.assertNotIn("PopAdjust.listener", read(path))
        self.assertNotIn("POP.adjust.callback", capture_text())
        self.assertNotIn("POP.adjust.listener", capture_text())


STUBS = {
    "android/hardware/camera2/CaptureRequest.java": """package android.hardware.camera2;

public class CaptureRequest {
    public static class Key<T> {
        private final String name;

        public Key(String name) { this.name = name; }

        public String getName() { return name; }
    }
}
""",
    "de/robv/android/xposed/XC_MethodHook.java": """package de.robv.android.xposed;

public class XC_MethodHook {
    public static class MethodHookParam {
        public Object thisObject;
        public Object[] args = new Object[0];
    }

    protected void afterHookedMethod(MethodHookParam param) { }
}
""",
    "de/robv/android/xposed/XposedBridge.java": """package de.robv.android.xposed;

import java.lang.reflect.Method;

public final class XposedBridge {
    public static void hookMethod(Method method, XC_MethodHook hook) { }
}
""",
    "de/robv/android/xposed/XposedHelpers.java": """package de.robv.android.xposed;

public final class XposedHelpers { }
""",
    "local/jiege/hook/common/Log.java": """package local.jiege.hook.common;

public final class Log {
    public static void i(String tag, String message) { }
    public static void e(String tag, String message, Throwable error) { }
}
""",
    "local/jiege/hook/common/Symbols.java": """package local.jiege.hook.common;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

public class Symbols {
    public static Symbols get() { throw new IllegalStateException("stub"); }
    public boolean has(String... ids) { return false; }
    public Class<?> cls(String id) { return null; }
    public Method method(String id) { return null; }
    public Field field(String id) { return null; }
    public <T> List<T> all(String id) { return null; }
}
""",
    "local/jiege/hook/pop/M21Harness.java": """package local.jiege.hook.pop;

import android.hardware.camera2.CaptureRequest;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

public final class M21Harness {
    static int writes;
    static final String[] names = new String[4];
    static final int[] values = new int[4];

    public static final class Store {
        public void w(CaptureRequest.Key key, Object value, boolean log) {
            names[writes] = key.getName();
            values[writes] = ((Integer) value).intValue();
            writes++;
        }
    }

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    static void checkArray(int[] got, int[] want, String what) {
        if (got == null || got.length != want.length || !Arrays.equals(got, want)) {
            throw new AssertionError(what + ": " + Arrays.toString(got));
        }
    }

    public static void main(String[] args) throws Exception {
        int[] reset = {0, 0, 0, 0};
        check(!PopAdjustCapture.shouldWrite(reset), "all-zero gate must not write");
        checkArray(PopAdjustCapture.captureValues(reset, 0, 25), new int[]{25, 0, 0, 0}, "reset+drag sat");
        checkArray(PopAdjustCapture.captureValues(reset, 3, 30), new int[]{0, 0, 0, 30}, "reset+drag temp");
        int[] one = PopAdjustCapture.captureValues(reset, 0, 25);
        check(one[1] == 0 && one[2] == 0 && one[3] == 0, "the old three axes must stay zero");
        check(PopAdjustCapture.captureValues(null, 0, 1) == null, "no live set -> null");
        check(!PopAdjustCapture.shouldWrite(null), "null must not write");

        PopAdjustLive.publish(-83, 0, 66, 95);
        checkArray(PopAdjustLive.snapshot(), new int[]{-83, 0, 66, 95}, "published set");
        PopAdjustLive.publish(0, 0, 0, 0);
        checkArray(PopAdjustLive.snapshot(), new int[]{0, 0, 0, 0}, "reset publishes zeros");
        checkArray(PopAdjustCapture.captureValues(PopAdjustLive.snapshot(), 3, -40),
                new int[]{0, 0, 0, -40}, "after a reset only the dragged axis moves");

        CaptureRequest.Key[] keys = new CaptureRequest.Key[4];
        for (int i = 0; i < 4; i++) keys[i] = new CaptureRequest.Key("k" + i);
        Field keyField = PopAdjustCapture.class.getDeclaredField("keys");
        keyField.setAccessible(true);
        keyField.set(null, keys);
        Method write = Store.class.getDeclaredMethod("w", CaptureRequest.Key.class,
                Object.class, boolean.class);
        Field storeWrite = PopAdjustCapture.class.getDeclaredField("storeWrite");
        storeWrite.setAccessible(true);
        storeWrite.set(null, write);
        Method writeAll = PopAdjustCapture.class.getDeclaredMethod("writeAll", Object.class,
                int[].class);
        writeAll.setAccessible(true);
        writeAll.invoke(null, new Store(), new int[]{25, 0, 66, -40});
        check(writes == 4, "writeAll must reach all four keys, got " + writes);
        check("k0".equals(names[0]) && "k3".equals(names[3]), "key order changed");
        check(values[0] == 25 && values[1] == 0 && values[2] == 66 && values[3] == -40,
                "values not passed through: " + Arrays.toString(values));

        for (Field field : PopAdjustCapture.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == int[].class) {
                throw new AssertionError("static int[] cache: " + field.getName());
            }
        }
        System.out.println("HARNESS OK");
    }
}
""",
}

SOURCES = [
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustLive.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustSymbols.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustCapture.java",
]


class CompileTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.javac = tool("javac")
        cls.java = tool("java")
        if not cls.javac or not cls.java:
            raise AssertionError("javac/java is required for the M2.1 gate; neither is optional")
        cls.tmp = Path(tempfile.mkdtemp(prefix="pop_m21_"))
        for relative, body in STUBS.items():
            path = cls.tmp / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding="utf-8")
        for relative in SOURCES:
            path = cls.tmp / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / relative, path)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def test_javac_compiles_with_stubs(self):
        files = [str(p) for p in sorted(self.tmp.rglob("*.java"))]
        result = subprocess.run([self.javac, "-Xlint:-options", "-d", str(self.tmp / "out")] + files,
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_reset_then_drag_does_not_write_the_old_axes(self):
        files = [str(p) for p in sorted(self.tmp.rglob("*.java"))]
        build = subprocess.run([self.javac, "-Xlint:-options", "-d", str(self.tmp / "out")] + files,
                               capture_output=True, text=True)
        self.assertEqual(build.returncode, 0, build.stderr)
        run = subprocess.run([self.java, "-cp", str(self.tmp / "out"),
                              "local.jiege.hook.pop.M21Harness"],
                             capture_output=True, text=True)
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertIn("HARNESS OK", run.stdout)


if __name__ == "__main__":
    unittest.main()
