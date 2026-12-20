#!/usr/bin/env python3
"""POP M2.3 host tests: the 基础 request-layer decision and the single drawing path.

Contract (docs/pop-m23-base-filter-prompt.md section 6):
  * The pure layer (PopBaseFilterPlan.java) is compiled with javac and driven by a temporary
    harness: classify/inject/forceOpen/injected truth tables and the per-request transitions.
  * PopBaseFilter.java is checked statically: no old obfuscated class literals, five named request
    methods resolved before use, symbols resolved before any hook, one drawing writer.
  * The symbol proposal is checked against landing.json; an EMPTY expect.json is UNKNOWN, never a
    pass (exit 2), and no text-index candidate is hardcoded here.
  * Counts come from len(fragment), never from a literal total.
  * The frozen payload (payload/pop_lut/**) is only read.

Host only: no device, no gradle, no repository install script. Run: python3 tools/pop_m23_test.py
Exit: 0 = RESULT: PASS, 1 = RESULT: FAIL, 2 = RESULT: UNKNOWN (an unconfirmed expectancy).
"""
import hashlib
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
POP = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
BASE = POP / "PopBaseFilter.java"
PLAN = POP / "PopBaseFilterPlan.java"
TEST = ROOT / "tools/pop_m23_test.py"
SYMBOLS_ASSET = ROOT / "lafa-port/app/src/main/assets/symbols.json"
MODULE_SAFETY = ROOT / "tools/module_safety_test.py"
SPEC_LAFA = ROOT / "tools/spec_lafa.py"
API_JAR = ROOT / "lafa-port/app/libs/api-82.jar"

PROPOSAL = ROOT / "artifacts/pop-port/round5-m23/proposal"
FRAGMENT = PROPOSAL / "symbols-fragment.json"
EXPECT = PROPOSAL / "expect.json"
LANDING = PROPOSAL / "landing.json"
LANDING_RAW = PROPOSAL / "landing.raw.json"
COUNTS = PROPOSAL / "counts.json"

PAYLOAD = ROOT / "module/lafa_look/payload/pop_lut"
NEUTRAL = PAYLOAD / "jiege_base_neutral.bin"
NEUTRAL_SIZE = 14855
NEUTRAL_SHA256 = "e48668d6d0a59f5f451434480e798e96a74fbbe0fc9538d4ce97367091f8516d"


def digest_tree(root):
    """sha256 of every file under a directory, keyed by repo-relative path."""
    return {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in sorted(root.rglob("*")) if path.is_file()}


# Taken at import time, before any test touches the tree.
PAYLOAD_AT_START = digest_tree(PAYLOAD)

# The decision layer keeps its own copy of these; the test only reads them.
UNKNOWN, BASE_STATE, REAL = 0, 1, 2
KEEP, WRITE_NEUTRAL = 0, 1

# Filled in when an expectancy cannot be confirmed yet; the run is then UNKNOWN, not PASS.
UNRESOLVED = []

# Section 3.1 of the task book, plus the four integration files the main window writes when it
# merges this stage (PATCH/EXPECT in spec_lafa.py, the rebuilt asset, and the S2 oracle).
ALLOWED_CHANGES = {
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopBaseFilter.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopBaseFilterPlan.java",
    "tools/pop_m23_test.py",
    "tools/spec_lafa.py",
    "lafa-port/app/src/main/assets/symbols.json",
    "tools/module_safety_test.py",
    # M4.2 (round 398): the four-slider preview pass itself and the APK version bump are this
    # round's production files. The scope check stays a hard allow-list, not a disabled scan.
    "lafa-port/app/src/main/cpp/pop_adjust.cpp",
    "lafa-port/app/build.gradle.kts",
    # the two stage-scope tests cross-reference each other's allow-list in round 398
    "tools/pop_m26_test.py",
    # M4.2 C3 (round 400): POP 基础 rainbow fix — native SC32Lut in-range guard, SC LUT generator
    # and payload, script note, and its regression test. The allow-list stays a hard scan.
    "lafa-port/app/src/main/cpp/pop_path_remap.cpp",
    "module/lafa_look/bin/sc_lut.sh",
    "module/lafa_look/payload/sc_lut/SC32Lut6",
    "module/lafa_look/payload/sc_lut/SC32Lut7",
    "module/lafa_look/payload/sc_lut/SC32Lut8",
    "tools/sc_lut_boost.py",
    "tools/sc_lut_test.py",
}
ALLOWED_PREFIXES = ("artifacts/pop-port/round5-m23/",)
# The part of section 3.2 that no M2.3 step may ever touch, merge included.
SHARED = (
    "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopGate.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadiness.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadinessCore.java",
)

HARNESS_JAVA = r"""package local.jiege.hook.pop;
public final class PopBaseFilterHarness {
    public static void main(String[] args) {
        String[] inputs = {null, "", " ", "default", "jiege_base_neutral.bin", "Polaroid_normal.bin",
                           "default ", "DEFAULT"};
        for (String input : inputs) {
            System.out.println("CLASSIFY\t" + quote(input) + "\t"
                + PopBaseFilterPlan.classify(input));
        }
        boolean[] bools = {false, true};
        int[] states = {0, 1, 2, 7};
        for (boolean pop : bools) {
            for (boolean marker : bools) {
                for (int state : states) {
                    System.out.println("GATE\tinject\t" + pop + "\t" + marker + "\t" + state + "\t"
                        + PopBaseFilterPlan.inject(state, pop, marker));
                    System.out.println("GATE\tforceOpen\t" + pop + "\t" + marker + "\t" + state
                        + "\t" + PopBaseFilterPlan.forceOpen(state, pop, marker));
                    System.out.println("GATE\tinjected\t" + pop + "\t" + marker + "\t" + state + "\t"
                        + PopBaseFilterPlan.injected(state, pop, marker));
                }
            }
        }
        baseRealBase();
        twoRequests();
        leavePop();
        enterPop();
        markerOff();
        unknownType();
        realOnly();
    }
    private static void baseRealBase() {
        PopBaseFilterPlan.Request r = new PopBaseFilterPlan.Request();
        step("base-real-base", "state", r.state);
        PopBaseFilterPlan.onConstruct(r, "retroCamera");
        step("base-real-base", "pop", r.pop);
        step("base-real-base", "state", r.state);
        step("base-real-base", "injected", injected(r, true));
        step("base-real-base", "base.action", PopBaseFilterPlan.onRetroType(r, "default", true));
        step("base-real-base", "base.state", r.state);
        step("base-real-base", "base.injected", injected(r, true));
        step("base-real-base", "real.action",
            PopBaseFilterPlan.onRetroType(r, "Polaroid_normal.bin", true));
        step("base-real-base", "real.state", r.state);
        step("base-real-base", "real.injected", injected(r, true));
        step("base-real-base", "back.action", PopBaseFilterPlan.onRetroType(r, "default", true));
        step("base-real-base", "back.state", r.state);
        step("base-real-base", "back.injected", injected(r, true));
    }
    private static void twoRequests() {
        PopBaseFilterPlan.Request first = new PopBaseFilterPlan.Request();
        PopBaseFilterPlan.Request second = new PopBaseFilterPlan.Request();
        PopBaseFilterPlan.onConstruct(first, "retroCamera");
        PopBaseFilterPlan.onConstruct(second, "retroCamera");
        PopBaseFilterPlan.onRetroType(first, "default", true);
        PopBaseFilterPlan.onRetroType(second, "Polaroid_normal.bin", true);
        step("two-requests", "first.state", first.state);
        step("two-requests", "first.injected", injected(first, true));
        step("two-requests", "second.state", second.state);
        step("two-requests", "second.injected", injected(second, true));
        PopBaseFilterPlan.onRetroType(first, "Polaroid_normal.bin", true);
        step("two-requests", "first-after-real.state", first.state);
        step("two-requests", "first-after-real.injected", injected(first, true));
        step("two-requests", "second-still.state", second.state);
    }
    private static void leavePop() {
        PopBaseFilterPlan.Request r = new PopBaseFilterPlan.Request();
        PopBaseFilterPlan.onConstruct(r, "retroCamera");
        PopBaseFilterPlan.onRetroType(r, "default", true);
        step("leave-pop", "base.state", r.state);
        step("leave-pop", "left", PopBaseFilterPlan.onCapMode(r, "photo"));
        step("leave-pop", "pop", r.pop);
        step("leave-pop", "state", r.state);
        step("leave-pop", "injected", injected(r, true));
    }
    private static void enterPop() {
        PopBaseFilterPlan.Request r = new PopBaseFilterPlan.Request();
        PopBaseFilterPlan.onConstruct(r, "photo");
        step("enter-pop", "pop", r.pop);
        step("enter-pop", "state", r.state);
        step("enter-pop", "left", PopBaseFilterPlan.onCapMode(r, "retroCamera"));
        step("enter-pop", "pop.after", r.pop);
        step("enter-pop", "state.after", r.state);
        step("enter-pop", "injected.before-type", injected(r, true));
        step("enter-pop", "neutral.action",
            PopBaseFilterPlan.onRetroType(r, "jiege_base_neutral.bin", true));
        step("enter-pop", "state.final", r.state);
        step("enter-pop", "injected.final", injected(r, true));
    }
    private static void markerOff() {
        PopBaseFilterPlan.Request r = new PopBaseFilterPlan.Request();
        PopBaseFilterPlan.onConstruct(r, "retroCamera");
        step("marker-off", "action", PopBaseFilterPlan.onRetroType(r, "default", false));
        step("marker-off", "state", r.state);
        step("marker-off", "injected", injected(r, false));
        step("marker-off", "forceOpen", PopBaseFilterPlan.forceOpen(r.state, r.pop, false));
    }
    private static void unknownType() {
        PopBaseFilterPlan.Request r = new PopBaseFilterPlan.Request();
        PopBaseFilterPlan.onConstruct(r, "retroCamera");
        step("unknown-type", "null.action", PopBaseFilterPlan.onRetroType(r, null, true));
        step("unknown-type", "null.state", r.state);
        step("unknown-type", "empty.action", PopBaseFilterPlan.onRetroType(r, "", true));
        step("unknown-type", "empty.state", r.state);
        step("unknown-type", "injected", injected(r, true));
        step("unknown-type", "forceOpen", PopBaseFilterPlan.forceOpen(r.state, r.pop, true));
    }
    private static void realOnly() {
        PopBaseFilterPlan.Request r = new PopBaseFilterPlan.Request();
        PopBaseFilterPlan.onConstruct(r, "retroCamera");
        step("real-only", "action",
            PopBaseFilterPlan.onRetroType(r, "Polaroid_normal.bin", true));
        step("real-only", "state", r.state);
        step("real-only", "injected", injected(r, true));
        step("real-only", "forceOpen", PopBaseFilterPlan.forceOpen(r.state, r.pop, true));
    }
    private static boolean injected(PopBaseFilterPlan.Request r, boolean marker) {
        return PopBaseFilterPlan.injected(r.state, r.pop, marker);
    }
    private static void step(String label, String key, Object value) {
        System.out.println("SEQ\t" + label + "\t" + key + "\t" + value);
    }
    private static String quote(String value) {
        return value == null ? "<null>" : "[" + value + "]";
    }
}"""

STUB_LOG = r"""
package local.jiege.hook.common;

public final class Log {
    private Log() {}
    public static void i(String tag, String message) {}
    public static void e(String tag, String message, Throwable error) {}
    public interface Installer { void install() throws Throwable; }
    public static void guard(String tag, String part, Installer installer) {}
}
"""

STUB_SYMBOLS = r"""
package local.jiege.hook.common;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class Symbols {
    private Symbols() {}
    public static Symbols get() { throw new IllegalStateException("stub"); }
    public boolean has(String... ids) { return false; }
    public Method method(String id) { return null; }
    public Class<?> cls(String id) { return null; }
    public Field field(String id) { return null; }
}
"""


def read(path):
    return path.read_text(encoding="utf-8")


def fragment():
    return json.loads(read(FRAGMENT))


def expect():
    return json.loads(read(EXPECT))


def landing():
    return json.loads(read(LANDING)) if LANDING.exists() else None


def strip_comments(text):
    """Source without comments: a name in a comment is not a hook."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


class JavaCache:
    """One javac+java run per process for the pure layer."""

    rows = None
    error = None

    @classmethod
    def run(cls):
        if cls.rows is not None or cls.error is not None:
            return cls.rows, cls.error
        javac = shutil.which("javac")
        java = shutil.which("java")
        if not javac or not java:
            cls.error = "javac/java not on PATH"
            return None, cls.error
        work = Path(tempfile.mkdtemp(prefix="omnicam-m23-"))
        try:
            (work / "PopBaseFilterHarness.java").write_text(HARNESS_JAVA, encoding="utf-8")
            run = subprocess.run(
                [javac, "-d", str(work / "out"), str(PLAN), str(work / "PopBaseFilterHarness.java")],
                capture_output=True, text=True)
            if run.returncode != 0:
                cls.error = "javac failed: " + (run.stderr or run.stdout).strip()
                return None, cls.error
            run = subprocess.run(
                [java, "-cp", str(work / "out"), "local.jiege.hook.pop.PopBaseFilterHarness"],
                capture_output=True, text=True)
            if run.returncode != 0:
                cls.error = "java failed: " + (run.stderr or run.stdout).strip()
                return None, cls.error
            rows = []
            for line in run.stdout.splitlines():
                if line.strip():
                    rows.append(line.split("\t"))
            cls.rows = rows
            return rows, None
        finally:
            shutil.rmtree(work, ignore_errors=True)


def table(rows, kind):
    return [row for row in rows if row[0] == kind]


def gate(rows, name):
    return {(row[2] == "true", row[3] == "true", int(row[4])): row[5] == "true"
            for row in table(rows, "GATE") if row[1] == name}


def sequence(rows, label):
    return {row[2]: row[3] for row in table(rows, "SEQ") if row[1] == label}


class PlanTruthTableTest(unittest.TestCase):
    """1-5, 22: the pure layer's truth table and per-request transitions."""

    @classmethod
    def setUpClass(cls):
        rows, error = JavaCache.run()
        if error:
            raise AssertionError(error)
        cls.rows = rows

    def test_01_classify(self):
        """classify: null/empty UNKNOWN, default/neutral BASE, anything else REAL."""
        got = {row[1]: int(row[2]) for row in table(self.rows, "CLASSIFY")}
        self.assertEqual(got["<null>"], UNKNOWN)
        self.assertEqual(got["[]"], UNKNOWN)
        self.assertEqual(got["[ ]"], REAL, "a single space is not trimmed into UNKNOWN")
        self.assertEqual(got["[default]"], BASE_STATE)
        self.assertEqual(got["[jiege_base_neutral.bin]"], BASE_STATE)
        self.assertEqual(got["[Polaroid_normal.bin]"], REAL)
        self.assertEqual(got["[default ]"], REAL, "no trimming/guessing")
        self.assertEqual(got["[DEFAULT]"], REAL, "no case folding")

    def test_02_inject_needs_pop_marker_and_base(self):
        """inject is true only for pop && marker && BASE."""
        table_inject = gate(self.rows, "inject")
        for (pop, marker, state), value in table_inject.items():
            want = pop and marker and state == BASE_STATE
            self.assertEqual(value, want, "inject(pop=%s, marker=%s, state=%s)" % (pop, marker, state))

    def test_03_force_open_is_base_only(self):
        """Must 1: forceOpen is true only for state == BASE; UNKNOWN/REAL never force."""
        table_force = gate(self.rows, "forceOpen")
        for (pop, marker, state), value in table_force.items():
            want = pop and marker and state == BASE_STATE
            self.assertEqual(value, want, "forceOpen(pop=%s, marker=%s, state=%s)" % (pop, marker, state))
        self.assertFalse(table_force[(True, True, UNKNOWN)], "UNKNOWN must stay closed")
        self.assertFalse(table_force[(True, True, REAL)], "REAL must stay closed")
        self.assertFalse(table_force[(True, True, 7)], "an unknown code must stay closed")

    def test_04_effect_gate_only_rewrites_base(self):
        """The three effect hooks share forceOpen; only BASE may rewrite."""
        base = read(BASE)
        body = strip_comments(base)
        self.assertEqual(body.count("PopBaseFilterPlan.forceOpen("), 2,
                         "exactly the two effect hooks and the flags hook may open the effect")
        self.assertEqual(body.count('| 2'), 1, "bit 2 is OR-ed in one place only")
        table_injected = gate(self.rows, "injected")
        for (pop, marker, state), value in table_injected.items():
            self.assertEqual(value, pop and marker and state == BASE_STATE)

    def test_05_base_real_base_and_per_request_state(self):
        """基础 -> 真实 -> 基础 leaves no residue; two requests never share state."""
        seq = sequence(self.rows, "base-real-base")
        self.assertEqual(seq["state"], str(UNKNOWN), "a fresh request is unobserved")
        self.assertEqual(seq["pop"], "true")
        self.assertEqual(seq["base.action"], str(WRITE_NEUTRAL))
        self.assertEqual(seq["base.state"], str(BASE_STATE))
        self.assertEqual(seq["base.injected"], "true")
        self.assertEqual(seq["real.action"], str(KEEP), "a real look is never rewritten")
        self.assertEqual(seq["real.state"], str(REAL))
        self.assertEqual(seq["real.injected"], "false")
        self.assertEqual(seq["back.action"], str(WRITE_NEUTRAL))
        self.assertEqual(seq["back.state"], str(BASE_STATE))
        self.assertEqual(seq["back.injected"], "true")

        two = sequence(self.rows, "two-requests")
        self.assertEqual(two["first.state"], str(BASE_STATE))
        self.assertEqual(two["first.injected"], "true")
        self.assertEqual(two["second.state"], str(REAL))
        self.assertEqual(two["second.injected"], "false")
        self.assertEqual(two["first-after-real.state"], str(REAL))
        self.assertEqual(two["first-after-real.injected"], "false")
        self.assertEqual(two["second-still.state"], str(REAL))

        body = strip_comments(read(BASE))
        self.assertIn("WeakHashMap", body, "per-request state, not one global flag")
        self.assertIn("WeakReference", body)
        self.assertIsNone(re.search(r"static\s+boolean\s+injected", body),
                          "no static boolean may cache the injected state")

    def test_22_other_filters_are_untouched(self):
        """Must 5: non-POP, marker-off and REAL paths do nothing at all."""
        leave = sequence(self.rows, "leave-pop")
        self.assertEqual(leave["left"], "true")
        self.assertEqual(leave["state"], str(UNKNOWN), "leaving POP forgets the observation")
        self.assertEqual(leave["injected"], "false")

        enter = sequence(self.rows, "enter-pop")
        self.assertEqual(enter["state"], str(UNKNOWN), "entering POP does not assume 基础")
        self.assertEqual(enter["injected.before-type"], "false")
        self.assertEqual(enter["state.after"], str(UNKNOWN))
        self.assertEqual(enter["neutral.action"], str(WRITE_NEUTRAL))

        off = sequence(self.rows, "marker-off")
        self.assertEqual(off["action"], str(KEEP))
        self.assertEqual(off["state"], str(UNKNOWN))
        self.assertEqual(off["injected"], "false")
        self.assertEqual(off["forceOpen"], "false")

        unknown = sequence(self.rows, "unknown-type")
        self.assertEqual(unknown["null.action"], str(KEEP))
        self.assertEqual(unknown["empty.action"], str(KEEP))
        self.assertEqual(unknown["injected"], "false")
        self.assertEqual(unknown["forceOpen"], "false")

        real = sequence(self.rows, "real-only")
        self.assertEqual(real["action"], str(KEEP))
        self.assertEqual(real["state"], str(REAL))
        self.assertEqual(real["injected"], "false")
        self.assertEqual(real["forceOpen"], "false")


class SourceContractTest(unittest.TestCase):
    """7-11: what the rewritten class must and must not contain."""

    def test_06_base_defaults_on_with_shared_off_switch(self):
        """M4.2: base injection is on by default; pop_adjust_gl_off turns injection and drawing off."""
        body = strip_comments(read(BASE))
        self.assertIn('new File("/data/user/0/com.oplus.camera/files/jiege/pop_adjust_gl_off")', body,
                      "the shared off switch path")
        self.assertNotIn("pop_base_filter", body, "the old opt-in marker is no longer the gate")
        self.assertNotIn("mkdirs", body)
        self.assertNotIn("createNewFile", body)
        self.assertNotIn("delete()", body)
        self.assertNotIn("Settings.get", body, "no App switch: the default and the off marker decide")
        self.assertRegex(body, r"private static volatile boolean on = true;",
                         "base injection starts on and is visible to the preview thread")
        self.assertIn("boolean wanted = !OFF.exists();", body)
        self.assertIn("if (now - checkedAt < CHECK_MS) return on;", body)
        rows, error = JavaCache.run()
        self.assertIsNone(error)
        table_inject = gate(rows, "inject")
        for (pop, marker, state), value in table_inject.items():
            if not marker:
                self.assertFalse(value, "off switch never injects")
        for (pop, marker, state), value in gate(rows, "forceOpen").items():
            if not marker:
                self.assertFalse(value, "off switch never forces the effect")
        native = read(POP / "PopAdjustNative.java")
        self.assertNotIn("PopBaseFilter.isInjected()", native,
                         "M4.2: base is drawn once by the Meishe preview hook, not by drawFrame")

    def test_07_old_obfuscated_names_are_gone(self):
        body = read(BASE)
        for old in ("zf" + ".u", "hg" + ".b"):
            self.assertNotIn(old, body, "old obfuscated class %s must be gone" % old)
        self.assertNotIn("Lut3dDataManager", body)
        self.assertIsNone(re.search(r'findClass\(\s*"', body), "no literal findClass")

    def test_08_five_named_methods_are_checked_before_use(self):
        """Must 3: each named method is looked up and a miss returns; no hookAllMethods."""
        body = strip_comments(read(BASE))
        for name in ("getCapModeName", "setCapModeName", "setCurrFilterTypeInternal", "isOpenEffect",
                     "getRetroEffect"):
            self.assertIn('"%s"' % name, body, "%s must be named explicitly" % name)
            lookups = len(re.findall(r'findMethodExactIfExists\([^;]*"%s"' % name, body)) + \
                len(re.findall(r'getDeclaredMethod\(\s*"%s"' % name, body))
            self.assertGreaterEqual(lookups, 1, "%s must be resolved before it is hooked" % name)
        self.assertRegex(body, r"if \(getCap == null \|\| setCap == null \|\| setType == null \|\|"
                               r" isOpen == null \|\| getRetro == null\) \{\s*\n\s*Log\.i\([^;]*;\s*\n\s*return;",
                         "a missing named method must return without installing anything")
        self.assertNotIn("hookAllMethods", body)
        self.assertIn("getDeclaredConstructor", body, "the constructor is checked the same way")
        self.assertIn('Log.i(TAG, "skipped: request constructor absent")', body)

    def test_09_symbols_are_resolved_before_any_hook(self):
        body = strip_comments(read(BASE))
        self.assertIn("Symbols.get()", body)
        self.assertIn("skipped: symbols not installed", body,
                      "an uninstalled symbol table is a skip reason, not an install error")
        has_at = body.index('symbols.has("EffectProcessor", "EffectProcessor.supportFlags")')
        first_hook = body.index("hookMethod")
        self.assertLess(has_at, first_hook, "symbols.has must come before any hook")
        self.assertIn('symbols.method("EffectProcessor.supportFlags")', body)
        self.assertIn('Log.i(TAG, "skipped: EffectProcessor symbols missing', body)
        self.assertRegex(body, r"ready = true;\s*\n\s*Log\.i\(TAG, \"installed\"",
                         "installed is printed only after every hook attached")
        self.assertIn("ready = true", body)
        self.assertGreaterEqual(body.count("if (!ready) return;"), 5,
                                "every hook body checks ready")
        self.assertEqual(body.count("XposedBridge.hookMethod"), 5,
                         "one installer per hook group (the getter installer serves both flags)")
        self.assertRegex(body, r"catch \(Throwable error\) \{\s*\n\s*ready = false;\s*\n\s*Log\.e\(TAG, \"skipped: hook attach failed\"")

    def test_10_single_drawing_writer(self):
        body = strip_comments(read(BASE))
        self.assertNotIn("applyToTexture", body, "no second base writer in PopBaseFilter")
        self.assertNotIn('"process"', body, "no per-frame preview hook")
        self.assertNotIn("FrameInfo", body)
        native = read(POP / "PopAdjustNative.java")
        self.assertNotIn("PopBaseFilter.isInjected()", native,
                         "M4.2: base reaches the Meishe preview hook through the neutral table, "
                         "so the old drawFrame post-pass must not apply the sliders a second time")
        self.assertNotIn("nativeApplyTexture(texture, w, h)", native,
                         "no second base drawFrame write")
        soft = read(ROOT / "lafa-port/app/src/main/cpp/soft_light.cpp")
        self.assertIn("if ((ret & 1) && out) popAdjustTexture(out->texture", soft,
                      "the Meishe preview hook is the single writer for base and real looks")

    def test_11_no_second_state(self):
        body = strip_comments(read(BASE))
        self.assertNotIn("matchRequestFlags", body)
        self.assertNotIn("setObjectField", body)
        self.assertNotIn("setBooleanField", body)
        self.assertNotIn("setIntField", body)
        self.assertNotIn("setCurrRenoFilterType", body,
                         "base injection must not write the retro filter type; a real look would "
                         "inherit ,jiege_base_neutral.bin and lose its preview LUT")
        self.assertNotIn("setCurrFilterTypeInternal(", body,
                         "the filter type setter is only hooked, never called")

    def test_23_compiles_against_the_platform_api(self):
        """javac of both files against api-82.jar plus minimal Log/Symbols stubs."""
        javac = shutil.which("javac")
        if not javac:
            self.fail("javac not on PATH")
        self.assertTrue(API_JAR.exists(), "the Xposed API jar must be in the repo")
        work = Path(tempfile.mkdtemp(prefix="omnicam-m23-javac-"))
        try:
            stub = work / "stub/local/jiege/hook/common"
            stub.mkdir(parents=True)
            (stub / "Log.java").write_text(STUB_LOG, encoding="utf-8")
            (stub / "Symbols.java").write_text(STUB_SYMBOLS, encoding="utf-8")
            run = subprocess.run(
                [javac, "-Xlint:all", "-d", str(work / "out"), "-cp", str(API_JAR),
                 str(stub / "Log.java"), str(stub / "Symbols.java"), str(PLAN), str(BASE)],
                capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stderr or run.stdout)
            self.assertEqual(run.stderr.strip(), "", "javac must be warning free under -Xlint:all")
        finally:
            shutil.rmtree(work, ignore_errors=True)


class ProposalTest(unittest.TestCase):
    """12-15: the symbol proposal, its landing and the counts formula."""

    def test_12_fragment_schema(self):
        """Must 6: no name field, no ownerOf/in cycle, structural anchors only."""
        data = fragment()
        self.assertTrue(data, "the fragment must not be empty")
        required = {"kind", "ifaces", "strings", "in", "params", "ret", "name", "ownerOf"}
        for sid, spec in data.items():
            self.assertIn("kind", spec, sid)
            unknown = set(spec) - required
            self.assertEqual(unknown, set(), "%s has unsupported keys %s" % (sid, unknown))
            self.assertNotIn("name", spec, "%s must not carry an obfuscated name" % sid)
            self.assertNotIn("ownerOf", spec, "%s must not depend on the owner" % sid)
            if spec["kind"] == "class":
                self.assertIn("ifaces", spec, "a class anchor is its interface")
                self.assertNotIn("in", spec)
            elif spec["kind"] == "method":
                self.assertIn("in", spec)
                self.assertIn("params", spec)
                self.assertIn("ret", spec)
                self.assertIn("strings", spec, "a method anchor is its constants")
                self.assertTrue(spec["in"].startswith("@"), "a method anchor names a fragment id")
        edges = {}
        for sid, spec in data.items():
            edges[sid] = [spec["in"][1:]] if spec["kind"] == "method" else []
        for start in edges:
            seen, stack = set(), [start]
            while stack:
                node = stack.pop()
                self.assertNotIn(node, seen, "in/ownerOf cycle at %s" % node)
                seen.add(node)
                stack.extend(edges.get(node, []))
        for sid, spec in data.items():
            if spec["kind"] == "method":
                self.assertIn(spec["in"][1:], data, "an anchor may only point inside the fragment")

    def test_13_fragment_versus_landing(self):
        """Must 2: an empty expect.json is UNKNOWN, not a pass."""
        data = fragment()
        want = expect()
        if not want:
            UNRESOLVED.append("expect.json is empty: the symbol landing is not confirmed")
            print("RESULT: UNKNOWN - expect.json is empty, the landing is unconfirmed")
            return
        landing_data = landing()
        self.assertIsNotNone(landing_data, "landing.json is required once expect.json is filled")
        self.assertEqual(landing_data.get("authority"), "rea",
                         "only a REA-confirmed landing counts")
        self.assertTrue(landing_data.get("confirmed"))
        # The expected label must live in expect/landing only: a hardcoded copy in this test
        # would let the oracle answer itself. The needle is assembled so this check cannot match
        # its own source.
        needle = r'"' + "c" + r"g" + r'.p"'
        self.assertIsNone(re.search(needle, read(TEST)),
                          "the test must not hardcode the expected landing")
        entries = landing_data["entries"]
        self.assertEqual(set(entries), set(data), "every fragment id needs a landing")
        for sid, entry in entries.items():
            self.assertEqual(entry["status"], "ok", sid)
            self.assertEqual(len(entry["labels"]), 1, "%s must land exactly once" % sid)

    def test_14_expect_matches_landing(self):
        """Must 2: expect[id] == landing.entries[id].labels[0], no additions, no misses."""
        want = expect()
        if not want:
            UNRESOLVED.append("expect.json is empty: nothing to compare")
            return
        landing_data = landing()
        self.assertIsNotNone(landing_data)
        entries = landing_data["entries"]
        self.assertEqual(set(want), set(entries), "expect and landing must cover the same ids")
        for sid, label in want.items():
            self.assertEqual(label, entries[sid]["labels"][0], sid)
        self.assertEqual(len(want), len(fragment()),
                         "expect covers exactly the proposed symbols")

    def test_15_counts_follow_the_formula(self):
        """Must 4: counts are len(fragment) derived; no literal total."""
        data = fragment()
        counts = json.loads(read(COUNTS))
        self.assertEqual(counts["base_camera_keys"], 313)
        self.assertEqual(counts["base_patches"], 34)
        self.assertEqual(counts["fragment_len"], len(data), "fragment_len must be len(fragment)")
        self.assertEqual(counts["camera_keys_single"], counts["base_camera_keys"] + len(data))
        self.assertEqual(counts["patches_single"], counts["base_patches"] + len(data))
        self.assertEqual(counts["camera_keys_merged"],
                         counts["base_camera_keys"] + counts["merged_fragment_len"])
        self.assertEqual(counts["patches_merged"],
                         counts["base_patches"] + counts["merged_fragment_len"])
        self.assertIn("313 + len(fragment)", counts["formula"])
        self.assertIn("34 + len(fragment)", counts["formula"])
        if not expect():
            UNRESOLVED.append("the EXPECT total is uncounted: expect.json is empty")
        else:
            self.assertEqual(counts["base_expect"], 23)
            self.assertEqual(counts["expect_total"], 23 + len(expect()))
        source = read(SPEC_LAFA)
        self.assertIn("CAMERA_KEYS = 313", source)
        self.assertRegex(source, r"EXPECT = \{")
        test_source = read(TEST)
        # The totals are built from parts so this check does not trip over its own pattern.
        self.assertIsNone(re.search(r"\b" + "31" + "5" + r"\b", test_source),
                          "no hardcoded total camera key count in the test")
        self.assertIsNone(re.search(r"patches\s*==\s*" + "3" + "6" + r"\b", test_source),
                          "no hardcoded total patch count in the test")
        self.assertIsNone(re.search(r"exactly\s+2\s+symbols", test_source, re.I))


class PayloadTest(unittest.TestCase):
    """16-18: the frozen neutral table is only read, and its mapping is not a look."""

    def test_16_neutral_table(self):
        self.assertTrue(NEUTRAL.exists(), "the neutral table must ship with the module")
        data = NEUTRAL.read_bytes()
        self.assertEqual(len(data), NEUTRAL_SIZE)
        self.assertEqual(data[8], 1, "MS-LUT version")
        self.assertEqual(data[24], 0, "MS-LUT flag: plain 3D table")
        self.assertTrue(data.startswith(b".MS-LUT "), "MS-LUT container")

    def test_17_neutral_table_is_not_a_look(self):
        source = read(ROOT / "lafa-port/app/src/main/java/local/jiege/hook/natural/PopLutUnify.java")
        start = source.index("PREFIX.put(")
        block = source[start:source.index("}", source.index("PREFIX.put(", start + 1))]
        self.assertNotIn("jiege_base_neutral", block,
                         "the neutral table must not be rewritten by the LUT unify map")
        for look in ("Polaroid_", "ccd_normal_", "glow_sdr_gen_0_1", "portra400_", "positive_"):
            self.assertIn(look, block, "the shipped look mapping stays intact")

    def test_18_payload_is_frozen(self):
        """The frozen payload must be identical to the import-time snapshot and to the OTA 424 git blob."""
        now = digest_tree(PAYLOAD)
        self.assertEqual(PAYLOAD_AT_START, now,
                         "payload/pop_lut/** changed while the tests ran")
        self.assertIn("module/lafa_look/payload/pop_lut/jiege_base_neutral.bin", now)
        self.assertEqual(now["module/lafa_look/payload/pop_lut/jiege_base_neutral.bin"],
                         NEUTRAL_SHA256, "the neutral table is frozen at this digest")
        # Only the POP LUT tree is frozen by this stage; payload/sc_lut belongs to the M4.2
        # SC32Lut fix and is checked by tools/sc_lut_test.py instead.
        result = subprocess.run(["git", "status", "--porcelain", "--", "module/lafa_look/payload/pop_lut"],
                                cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(result.stdout.strip(), "",
                         "git must see no change under the frozen payload")


class ScopeTest(unittest.TestCase):
    """19-21: this window's footprint and the S2 cleanup table."""

    @staticmethod
    def changed_paths():
        result = subprocess.run(["git", "status", "--porcelain"], cwd=ROOT,
                                capture_output=True, text=True)
        if result.returncode != 0:
            raise AssertionError(result.stderr)
        paths = []
        for line in result.stdout.splitlines():
            path = line[3:].strip()
            if " -> " in path:
                path = path.split(" -> ")[-1].strip()
            paths.append(path.strip('"'))
        return paths

    def test_19_scope(self):
        """Only section 3.1 plus the proposal directory; the shared surface has no diff."""
        self.assertTrue(ALLOWED_CHANGES, "sanity")
        stray = [p for p in self.changed_paths()
                 if p not in ALLOWED_CHANGES
                 and not p.startswith(ALLOWED_PREFIXES)
                 and p.rstrip("/") + "/" not in ALLOWED_PREFIXES]
        self.assertEqual(stray, [], "files outside the M2.3 allow-list:\n" + "\n".join(stray))
        shared = subprocess.run(["git", "status", "--porcelain", "--"] + list(SHARED),
                                cwd=ROOT, capture_output=True, text=True)
        self.assertEqual(shared.stdout.strip(), "",
                         "ModuleEntry/PopGate/PopReadiness* must stay untouched:\n" + shared.stdout)

    def test_20_no_device_and_no_build(self):
        tokens = ["ad" + "b", "gradle" + "w", "assemble" + "Debug", "phone" + ".sh acquire"]
        for path in (BASE, PLAN, TEST):
            text = read(path)
            if path == TEST:
                text = text.replace('"ad" + "b"', "").replace('"gradle" + "w"', "")
                text = text.replace('"assemble" + "Debug"', "")
                text = text.replace('"phone" + ".sh acquire"', "")
            for token in tokens:
                self.assertNotIn(token, text, "%s must not reference %s" % (path.name, token))

    def test_21_s2_cleanup_table(self):
        """The M2.3 file clears only its own two literals; the oracle is untouched."""
        body = read(BASE)
        self.assertNotIn("zf" + ".u", body)
        self.assertNotIn("hg" + ".b", body)
        for other in ("eb" + ".s", "nf" + ".o2", "co" + ".l", "xq" + ".f0$d"):
            self.assertNotIn(other, body, "%s belongs to another M2 window" % other)
        oracle = read(MODULE_SAFETY)
        # The main window writes this oracle when it merges a stage. M2.3 removed hg.b/zf.u and
        # M2.6 later removed eb.s/xq.f0$d, so the oracle must simply agree with the probe: a
        # literal that is still hardcoded is listed, a cleaned one is not.
        literals = re.search(r"EXPECTED_CLASS_LITERALS = (\{[^}]*\}|set\(\))", oracle)
        self.assertIsNotNone(literals, "the S2 oracle must be explicit")
        listed = set(re.findall(r'"([^"]+)"', literals.group(1)))
        self.assertNotIn("hg" + ".b", listed, "M2.3 removed hg.b")
        self.assertNotIn("zf" + ".u", listed, "M2.3 removed zf.u")
        probe = read(POP / "PopAdjustProbe.java")
        for later in ("eb" + ".s", "xq" + ".f0$d"):
            if '"' + later + '"' in probe:
                self.assertIn(later, listed,
                              "%s is still hardcoded and must stay listed" % later)
            else:
                self.assertNotIn(later, listed,
                                 "%s is already cleaned and must not stay listed" % later)
        landing_block = re.search(r"SYMBOL_LANDING = (\{[^}]*\}|set\(\))", oracle)
        self.assertIsNotNone(landing_block, "SYMBOL_LANDING must be explicit")
        landing_ids = re.findall(r'"([^"]+)"', landing_block.group(1))
        self.assertNotIn("hg" + ".b", landing_ids, "a deletion is not a relocation")
        symbols = json.loads(read(SYMBOLS_ASSET))["camera"]
        for sid in landing_ids:
            self.assertTrue(sid in symbols or sid.split(".")[0] in fragment(),
                            "landing %s is neither a merged symbol nor a proposal id" % sid)
        for moved in ("PopAdjustNative.java", "PopAdjustProbe.java", "PopTrace.java",
                      "PopAdjustCapture.java"):
            self.assertNotIn(moved, " ".join(self.changed_paths()),
                             "%s belongs to M2.2/M2.4/M2.6" % moved)
        symbols = json.loads(read(SYMBOLS_ASSET))["camera"]
        merged = [sid for sid in symbols if "EffectProcessor" in sid]
        want = expect()
        for sid in merged:
            self.assertIn(sid, want,
                          "%s is in symbols.json without a confirmed landing" % sid)


class LandingEvidenceTest(unittest.TestCase):
    """The landing must be re-derivable from the fragment, not hand-written."""

    def test_landing_matches_the_raw_replay(self):
        want = expect()
        if not want:
            UNRESOLVED.append("raw replay not compared: expect.json is empty")
            return
        self.assertTrue(LANDING_RAW.exists(), "keep the text-index replay for the audit trail")
        raw = json.loads(read(LANDING_RAW))
        self.assertEqual(set(raw), set(fragment()))
        for sid, entry in raw.items():
            self.assertEqual(entry["status"], "ok", sid)
            self.assertEqual(len(entry["labels"]), 1, sid)
            self.assertEqual(entry["labels"][0], want[sid],
                             "the confirmed landing must be the one the spec engine finds")


def main():
    if not BASE.exists() or not PLAN.exists():
        print("RESULT: FAIL - PopBaseFilter.java / PopBaseFilterPlan.java missing")
        return 1
    suite = unittest.defaultTestLoader.loadTestsFromModule(sys.modules[__name__])
    result = unittest.TextTestRunner(verbosity=2, stream=sys.stdout).run(suite)
    if not result.wasSuccessful():
        print("RESULT: FAIL")
        return 1
    if UNRESOLVED:
        for reason in sorted(set(UNRESOLVED)):
            print("UNKNOWN: " + reason)
        print("RESULT: UNKNOWN")
        return 2
    print("RESULT: PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
