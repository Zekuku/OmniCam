#!/usr/bin/env python3
"""POP M2.2 host tests: panel value source, live-value contract, fail-closed gate (host only).

Contract (docs/pop-m22-adjust-native-prompt.md section 7):
  * The candidate spec fragment must replay to exactly one landing per own key and must not move a
    single existing key; the counts are computed from the current spec, never written down.
  * The landings are the ones REA recorded in m22-landing.json, and that file carries the session,
    the time and the evidence id of every record.
  * PopAdjustSymbols / PopAdjustLive are pure JDK, so javac compiles them and a temporary harness
    drives them; PopAdjustNative is compiled against minimal stubs so a typo cannot ship unseen.
  * The static checks keep the M2.4 segments (co.l / A0, FilterIpuAdapter.drawFrame) intact and the
    old hard-coded names gone.

Run: python3 tools/pop_m22_test.py
"""
import json
import hashlib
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
NATIVE = POP / "PopAdjustNative.java"
SYMBOLS_JAVA = POP / "PopAdjustSymbols.java"
LIVE_JAVA = POP / "PopAdjustLive.java"
PRODUCTION = ROOT / "lafa-port/app/src"
PROPOSAL = ROOT / "artifacts/pop-port/round5-m2x/proposal"
FRAGMENT = PROPOSAL / "m22-spec-fragment.json"
LANDING = PROPOSAL / "m22-landing.json"
BASELINE = PROPOSAL / "tests/baseline.txt"
CPP = ROOT / "lafa-port/app/src/main/cpp/pop_adjust.cpp"
BASE_COMMIT = "aee7e32"

# What this stage is allowed to touch inside the worktree (section 3.1).
ALLOWED = {
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustSymbols.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustLive.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustNative.java",
    "tools/pop_m22_test.py",
}
# M2.1 merges after this stage and rewrites the capture file; once its symbols are in the tree the
# merged worktree may carry those two paths without that counting as an M2.2 change.
M21_OWNED = {
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustCapture.java",
    "tools/pop_m21_test.py",
}
ALLOWED_PREFIXES = ("artifacts/pop-port/round5-m2x/",)
# Shared integration files the main window edits when it applies this stage's fragment and oracle
# (task book section 11.1-11.2). Byte equality to the baseline commit stops applying once that merge
# landed; before it lands, an executor window touching them is exactly what this check catches.
MERGE_OWNED = {
    "lafa-port/app/src/main/assets/symbols.json",
    "tools/spec_lafa.py",
    "tools/module_safety_test.py",
    "tools/pop_m13_test.py",
}
# Shared integration files another stage owns; a change here is out of scope for this window.
FORBIDDEN = [
    "lafa-port/app/src/main/assets/symbols.json",
    "tools/spec_lafa.py",
    "tools/module_safety_test.py",
    "tools/pop_m12_test.py",
    "tools/pop_m13_test.py",
    "lafa-port/app/src/main/java/local/jiege/hook/ModuleEntry.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopGate.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadiness.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopReadinessCore.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustCapture.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustProbe.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustPreview.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopBaseFilter.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopShutterGeometry.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopBaseProbe.java",
    "lafa-port/app/src/main/java/local/jiege/hook/pop/PopColorTag.java",
    "lafa-port/app/src/main/cpp/pop_adjust.cpp",
    "lafa-port/app/src/main/java/local/jiege/hook/guard/UnmountedGuard.java",
]
OWN_KEYS = {"POP.adjust.panel", "POP.adjust.menu", "POP.adjust.host", "POP.adjust.items"}


def tool(name):
    local = ROOT / "tools/jdk/bin" / name
    if local.is_file():
        return str(local)
    return shutil.which(name)


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def m21_merged():
    """True once M2.1's capture stage is in this tree (its symbol ids are the marker)."""
    path = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop/PopAdjustCapture.java"
    return path.is_file() and "POP.adjust.keys" in path.read_text(encoding="utf-8")


def git_show_text(path, ref=None):
    """The file as committed at the given ref, HEAD by default (byte-identical check)."""
    ref = ref or BASE_COMMIT
    out = subprocess.run(["git", "-C", str(ROOT), "show", "%s:%s" % (ref, path)],
                         capture_output=True)
    if out.returncode != 0:
        raise AssertionError("git show %s:%s failed: %s" % (ref, path, out.stderr.decode()))
    return out.stdout


def git_show_sha(path, ref=None):
    return hashlib.sha256(git_show_text(path, ref)).hexdigest()


def head_rev():
    return subprocess.run(["git", "-C", str(ROOT), "rev-parse", "HEAD"],
                          capture_output=True, text=True).stdout.strip()


def java_sources():
    return sorted(p for p in PRODUCTION.rglob("*") if p.suffix in (".java", ".kt"))


def spec_module():
    sys.path.insert(0, str(ROOT / "tools"))
    os.environ.setdefault("SYMBOLS_WORK", str(ROOT / "symbols_work"))
    sys.path.insert(0, str(ROOT / "OmniCam-Muse/tools/symbols"))
    import spec_lafa  # noqa: E402
    import spec_eval  # noqa: E402
    return spec_lafa, spec_eval


def fragment():
    return json.loads(FRAGMENT.read_text(encoding="utf-8"))


# ------------------------------------------------------------------------------------------------
# 1-3: the spec fragment, its landings, and the REA record behind them
# ------------------------------------------------------------------------------------------------
class SpecTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.spec_lafa, cls.spec_eval = spec_module()
        cls.data = fragment()
        cls.base = cls.spec_lafa.build()
        cls.candidate = cls.spec_lafa.build()
        cls.new_keys = []
        for key, definition in cls.data["definitions"].items():
            if key not in cls.candidate["camera"]:
                cls.new_keys.append(key)
            cls.candidate["camera"][key] = definition
        cls.base_result = cls.spec_eval.Replay("lafa_cam_424", cls.base["camera"]).run()
        cls.result = cls.spec_eval.Replay("lafa_cam_424", cls.candidate["camera"]).run()

    def test_counts_are_the_formula_not_a_total(self):
        """camera/patch counts come from the tree plus the fragment, never from a written total."""
        base_keys = len(self.base["camera"])
        self.assertEqual(len(self.candidate["camera"]), base_keys + len(self.new_keys),
                         "candidate camera count is not baseline + fragment")
        # Provenance only: the recorded aee7e32 baseline, and no shrinkage below it. Never an
        # equality against 313 - M2.1/M2.3 merge into the same tree and raise the baseline.
        text = BASELINE.read_text(encoding="utf-8")
        self.assertIn("camera 313, gallery 37", text)
        self.assertIn("34 patches, 0 failure", text)
        definitions = self.data["definitions"]
        if self.new_keys:
            # Pre-merge window: every fragment key must still be absent from the tree.
            self.assertEqual(len(self.new_keys), len(definitions),
                             "a fragment key already exists in this spec: " + repr(self.new_keys))
        else:
            # Merged tree (the main window applied the fragment): it must be present verbatim,
            # and the overlay must have grown by exactly the fragment size.
            for key, definition in definitions.items():
                self.assertEqual(self.base["camera"].get(key), definition,
                                 "merged fragment drifted from the proposal: " + key)
            self.assertGreaterEqual(len(self.spec_lafa.PATCH), 34 + len(definitions),
                                    "the overlay did not grow by the M2.2 fragment")
            self.assertGreaterEqual(base_keys, 313 + len(definitions),
                                    "camera count did not grow by the M2.2 fragment")

    def test_replay_zero_regression(self):
        """Every existing key keeps its landing, and no old key becomes missing."""
        for key, before in self.base_result.items():
            if key in self.new_keys:
                continue
            self.assertEqual(self.result.get(key), before, "existing symbol moved: " + key)
        self.assertFalse([k for k, v in self.result.items()
                          if isinstance(v, str) and k not in self.new_keys],
                         "an existing symbol became unresolved")

    def test_own_keys_have_exactly_one_landing(self):
        for key in sorted(OWN_KEYS):
            hits = self.result.get(key)
            self.assertIsInstance(hits, list, "own symbol unresolved: " + key)
            self.assertEqual(len(hits), 1, "%s has %d landings" % (key, len(hits)))
            self.assertEqual(self.spec_lafa.label(hits[0]),
                             self.data["expect"][key], "%s lands elsewhere" % key)

    def test_landing_matches_the_rea_record(self):
        landing = json.loads(LANDING.read_text(encoding="utf-8"))
        for key in sorted(OWN_KEYS):
            record = landing["symbols"][key]
            self.assertEqual(record["landing"], self.data["expect"][key])
            self.assertTrue(record["evidence_id"].startswith("ev_"), key)
        self.assertIn("sha256", landing["session"])
        self.assertEqual(landing["session"]["sha256"],
                         "a113c812175461191053d52f230b65df76b5a566be65d7a494702af310539cc3")
        self.assertTrue(landing["session"]["captured_at"], "REA session time is missing")
        self.assertEqual(landing["symbols"]["POP.adjust.panel"]["owner"], "M2.2")
        self.assertEqual(len([k for k, v in landing["symbols"].items()
                              if v.get("owner") == "M2.2"]), 1,
                         "POP.adjust.panel is owned by exactly one record")

    def test_id_drift_guard(self):
        """PopAdjustSymbols.IDS, the fragment's own keys and the landing table are one set."""
        text = SYMBOLS_JAVA.read_text(encoding="utf-8")
        ids = set(re.findall(r'public static final String (?:PANEL|MENU|HOST|ITEMS) = "([^"]+)"',
                             text))
        self.assertEqual(ids, OWN_KEYS)
        defined = set(self.data["definitions"])
        self.assertEqual(defined, OWN_KEYS, "definitions must be exactly the four own keys")
        self.assertEqual(defined | set(self.data.get("dependency", {})), ids)
        self.assertEqual(set(json.loads(LANDING.read_text())["symbols"]), ids)
        for definition in self.data["definitions"].values():
            self.assertNotIn("name", definition, "no obfuscated name may enter the spec")


# ------------------------------------------------------------------------------------------------
# 4-5: the pure classes, compiled and driven
# ------------------------------------------------------------------------------------------------
SYMBOLS_HARNESS = """
import local.jiege.hook.pop.PopAdjustSymbols;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class SymbolsHarness {
    private static String join(List<String> values) {
        StringBuilder out = new StringBuilder();
        for (String value : values) {
            if (out.length() > 0) out.append(',');
            out.append(value);
        }
        return out.toString();
    }

    public static void main(String[] args) {
        List<String> none = PopAdjustSymbols.missing(new HashSet<String>());
        System.out.println("none=" + none.size() + "|" + join(none) + "|" + PopAdjustSymbols.reason(none));
        Set<String> all = new HashSet<String>(Arrays.asList(PopAdjustSymbols.IDS));
        List<String> full = PopAdjustSymbols.missing(all);
        System.out.println("all=" + full.size() + "|" + join(full) + "|" + PopAdjustSymbols.reason(full));
        Set<String> some = new HashSet<String>(all);
        some.remove(PopAdjustSymbols.MENU);
        List<String> partial = PopAdjustSymbols.missing(some);
        System.out.println("some=" + partial.size() + "|" + join(partial) + "|"
            + PopAdjustSymbols.reason(partial));
        java.util.List<String> nothing = PopAdjustSymbols.missing(null);
        System.out.println("null=" + nothing.size() + "|" + join(nothing) + "|"
            + PopAdjustSymbols.reason(nothing));
    }
}
"""

LIVE_HARNESS = """
package local.jiege.hook.pop;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public final class LiveHarness {
    private static void show(String step) {
        int[] values = PopAdjustLive.snapshot();
        System.out.println(step + "=" + (values == null ? "null" : Arrays.toString(values)));
    }

    /** The gate M2.1 uses: null = do not write, all zero = do not write, else write. */
    private static String gate() {
        int[] values = PopAdjustLive.snapshot();
        if (values == null) return "skip-null";
        for (int value : values) {
            if (value != 0) return "write";
        }
        return "skip-zero";
    }

    public static void main(String[] args) throws Exception {
        show("initial");
        System.out.println("initial-gate=" + gate());
        PopAdjustLive.publish(-83, 0, 66, 95);
        show("menu");
        System.out.println("menu-gate=" + gate());
        int[] copy = PopAdjustLive.snapshot();
        copy[0] = 999;
        show("after-caller-mutation");
        PopAdjustLive.publish(0, 0, 0, 0);
        show("reset");
        System.out.println("reset-gate=" + gate());
        PopAdjustLive.publish(0, 0, 0, -40);
        show("temp-only");
        System.out.println("temp-only-gate=" + gate());
        PopAdjustLive.publish(-20, 0, 0, -40);
        show("sat-again");

        PopAdjustLive.publish(-20, -20, -20, -20);   // every later set is uniform, so a torn read shows
        final AtomicInteger mismatches = new AtomicInteger();
        final CountDownLatch start = new CountDownLatch(1);
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            final int id = i;
            threads[i] = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        start.await();
                    } catch (InterruptedException stop) {
                        return;
                    }
                    for (int round = 0; round < 2000; round++) {
                        if (id % 2 == 0) {
                            PopAdjustLive.publish(id, id, id, id);
                        } else {
                            int[] values = PopAdjustLive.snapshot();
                            if (values != null && !(values[0] == values[1] && values[1] == values[2]
                                    && values[2] == values[3])) {
                                mismatches.incrementAndGet();
                            }
                        }
                    }
                }
            });
            threads[i].start();
        }
        start.countDown();
        for (Thread thread : threads) thread.join();
        System.out.println("torn=" + mismatches.get());
    }
}
"""


class PureClassTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.javac = tool("javac")
        cls.java = tool("java")
        if not cls.javac or not cls.java:
            raise AssertionError("javac/java not found: the pure-class checks are part of the gate")
        cls.tmp = Path(tempfile.mkdtemp(prefix="omnicam-m22-"))

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def compile_and_run(self, name, sources, harness_source, main):
        work = self.tmp / name
        (work / "classes").mkdir(parents=True)
        harness = work / (main.rsplit(".", 1)[-1] + ".java")
        harness.write_text(harness_source, encoding="utf-8")
        compiled = subprocess.run([self.javac, "-d", str(work / "classes")]
                                  + [str(s) for s in sources] + [str(harness)],
                                  capture_output=True, text=True)
        self.assertEqual(compiled.returncode, 0, "javac failed:\n" + compiled.stdout + compiled.stderr)
        run = subprocess.run([self.java, "-cp", str(work / "classes"), main],
                             capture_output=True, text=True)
        self.assertEqual(run.returncode, 0, "harness failed:\n" + run.stdout + run.stderr)
        return dict(line.split("=", 1) for line in run.stdout.splitlines() if "=" in line)

    def test_symbols_fail_closed(self):
        out = self.compile_and_run("symbols", [SYMBOLS_JAVA], SYMBOLS_HARNESS, "SymbolsHarness")
        self.assertEqual(out["none"], "4|POP.adjust.panel,POP.adjust.menu,POP.adjust.host,"
                                      "POP.adjust.items|symbols-missing:POP.adjust.panel,"
                                      "POP.adjust.menu,POP.adjust.host,POP.adjust.items")
        self.assertEqual(out["all"], "0||")
        self.assertEqual(out["some"], "1|POP.adjust.menu|symbols-missing:POP.adjust.menu")
        self.assertEqual(out["null"], "4|POP.adjust.panel,POP.adjust.menu,"
                                      "POP.adjust.host,POP.adjust.items|symbols-missing:"
                                      "POP.adjust.panel,POP.adjust.menu,POP.adjust.host,"
                                      "POP.adjust.items")

    def test_live_matrix(self):
        out = self.compile_and_run("live", [LIVE_JAVA], LIVE_HARNESS, "local.jiege.hook.pop.LiveHarness")
        self.assertEqual(out["initial"], "null")
        self.assertEqual(out["initial-gate"], "skip-null")
        self.assertEqual(out["menu"], "[-83, 0, 66, 95]")
        self.assertEqual(out["menu-gate"], "write")
        self.assertEqual(out["after-caller-mutation"], "[-83, 0, 66, 95]",
                         "snapshot must hand out a copy")
        self.assertEqual(out["reset"], "[0, 0, 0, 0]", "a reset publishes zeros, not the old set")
        self.assertEqual(out["reset-gate"], "skip-zero")
        self.assertEqual(out["temp-only"], "[0, 0, 0, -40]", "the other axes must not be refilled")
        self.assertEqual(out["temp-only-gate"], "write")
        self.assertEqual(out["sat-again"], "[-20, 0, 0, -40]")
        self.assertEqual(out["torn"], "0", "a reader saw a half-written set")

    def test_live_has_no_partial_writer(self):
        text = LIVE_JAVA.read_text(encoding="utf-8")
        self.assertIn("static void publish(int sat, int light, int tone, int temp)", text)
        self.assertNotIn("static void publish(", text.replace(
            "static void publish(int sat, int light, int tone, int temp)", ""),
            "publish must always take the complete set")
        self.assertIn("VALUES.clone()", text)

    def test_native_compiles_against_stubs(self):
        """A typo in PopAdjustNative would otherwise only surface in the main window's build."""
        work = self.tmp / "native"
        src = work / "src"
        src.mkdir(parents=True)
        (work / "classes").mkdir()
        stubs = NATIVE_STUBS
        for relative, body in stubs.items():
            target = src / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(body, encoding="utf-8")
        shutil.copy(SYMBOLS_JAVA, src / "PopAdjustSymbols.java")
        shutil.copy(LIVE_JAVA, src / "PopAdjustLive.java")
        shutil.copy(NATIVE, src / "PopAdjustNative.java")
        sources = sorted(str(p) for p in src.rglob("*.java"))
        compiled = subprocess.run([self.javac, "-Xlint:all", "-d", str(work / "classes")] + sources,
                                  capture_output=True, text=True)
        self.assertEqual(compiled.returncode, 0,
                         "PopAdjustNative does not compile:\n" + compiled.stdout + compiled.stderr)


NATIVE_STUBS = {
    "android/os/SystemClock.java":
        "package android.os;\npublic final class SystemClock {\n"
        "    public static long uptimeMillis() { return 0L; }\n}\n",
    "de/robv/android/xposed/XC_MethodHook.java":
        "package de.robv.android.xposed;\npublic abstract class XC_MethodHook {\n"
        "    public static final class MethodHookParam {\n"
        "        public Object[] args = new Object[0];\n        public Object thisObject;\n"
        "        public Object getResult() { return null; }\n    }\n"
        "    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}\n"
        "    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}\n}\n",
    "de/robv/android/xposed/XposedBridge.java":
        "package de.robv.android.xposed;\nimport java.lang.reflect.Member;\n"
        "public final class XposedBridge {\n    public static void log(String text) {}\n"
        "    public static Object hookAllMethods(Class<?> c, String n, XC_MethodHook h) { return null; }\n"
        "    public static Object hookMethod(Member m, XC_MethodHook h) { return null; }\n}\n",
    "de/robv/android/xposed/XposedHelpers.java":
        "package de.robv.android.xposed;\npublic final class XposedHelpers {\n"
        "    public static Class<?> findClass(String name, ClassLoader loader) { return null; }\n}\n",
    "local/jiege/hook/common/Log.java":
        "package local.jiege.hook.common;\npublic final class Log {\n"
        "    public static void i(String tag, String message) {}\n"
        "    public static void e(String tag, String message, Throwable error) {}\n"
        "    public static void guard(String tag, String part, Installer installer) {}\n"
        "    public interface Installer { void install() throws Throwable; }\n}\n",
    "local/jiege/hook/common/Symbols.java":
        "package local.jiege.hook.common;\nimport java.lang.reflect.Field;\n"
        "import java.lang.reflect.Method;\npublic final class Symbols {\n"
        "    public static Symbols get() { return null; }\n"
        "    public boolean has(String... ids) { return false; }\n"
        "    public Method method(String id) { return null; }\n"
        "    public Field field(String id) { return null; }\n}\n",
    "local/jiege/hook/pop/PopBaseFilter.java":
        "package local.jiege.hook.pop;\npublic final class PopBaseFilter {\n"
        "    public static boolean isInjected() { return false; }\n}\n",
}


# ------------------------------------------------------------------------------------------------
# 6-9: static shape of PopAdjustNative, and the JNI contract it must not move
# ------------------------------------------------------------------------------------------------
class NativeShapeTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.text = NATIVE.read_text(encoding="utf-8")

    def test_old_sources_are_gone_but_m24_stays(self):
        for gone in ('"nf.o2"', '"com.coui.appcompat.searchview.e"', "keyInt(", "helperClass",
                     'field(item, "g")', 'field(key, "f")', "keySuffix"):
            self.assertNotIn(gone, self.text, "M2.2 must not leave " + gone + " behind")
        # M2.4 owns these two segments. In the M2.2 stage tree they must still be there (deleting
        # them here would be out of scope); once the main window merged wt/pop-m24 (marker:
        # PopGlAnchors.java) they must be gone, precisely because co.l is a synthetic lambda and
        # the A0 hook installed onto nothing.
        if (POP / "PopGlAnchors.java").is_file():
            self.assertNotIn('findClass("co.l"', self.text)
            self.assertNotIn('"A0"', self.text)
        else:
            self.assertIn('XposedHelpers.findClass("co.l", classLoader)', self.text)
            self.assertIn('XposedBridge.hookAllMethods(renderer, "A0"', self.text)
        self.assertIn("FilterIpuAdapter", self.text)

    def test_gate_runs_before_any_hook(self):
        body = self.text[self.text.index("public static void installCamera"):]
        body = body[:body.index('Log.i(TAG, bridgeInstalled')]
        gate = body.index("PopAdjustSymbols.missing")
        first_hook = min(index for index in (
            body.find("XposedBridge.hookAllMethods("),
            body.find("XposedBridge.hookMethod("),
            body.find("XposedHelpers.findClass("),
        ) if index >= 0)
        self.assertLess(gate, first_hook, "the gate must come before the first hook or lookup")
        branch = body[body.index("if (!missing.isEmpty())"):body.index("symbols = resolved;")]
        self.assertIn("return;", branch, "a missing symbol must return, not fall through")
        self.assertIn("M2.2 disabled: ", branch)

    def test_panel_round_counts_what_it_read(self):
        """Independent review M1: a first-seen counter stopped every later round from publishing."""
        body = self.text[self.text.index("private static int absorbPanel"):]
        body = body[:body.index("private static boolean itemFields")]
        self.assertNotIn("if (!SEEN[slot]) found++;", body,
                         "the per-round count must not be gated on the ever-seen slots")
        self.assertRegex(body, r"boolean\[\]\s+seenNow", "the round needs its own tally")
        self.assertIn("seenNow[slot]", body)
        self.assertRegex(self.text, r"private static synchronized int readPanel\(String src\)",
                         "readPanel must report how much the round read")
        # Review S-a: only a round that read nothing may fall back to the last published set,
        # otherwise a 3-of-4 round would push a mixed set into native.
        self.assertRegex(self.text, r"read\s*<=\s*0\s*\)\s*resend\(\)")
        # Review S-b: a drag outranks the entry list for a moment.
        self.assertRegex(self.text, r"now\s*-\s*lastCallbackAt\s*<\s*CALLBACK_HOLD_MS\s*\)\s*return;")
        self.assertIn("lastCallbackAt = SystemClock.uptimeMillis();", self.text)

    def test_only_symbol_ids(self):
        self.assertNotIn('"POP.adjust.', self.text, "no bare POP.adjust string in this class")
        calls = re.findall(r"symbols\.(?:method|field|cls)\(([^)]*)\)|resolved\.(?:method|field|cls)\(([^)]*)\)",
                           self.text)
        self.assertTrue(calls, "the class must resolve its symbols through Symbols")
        for first, second in calls:
            argument = (first or second).strip()
            self.assertRegex(argument, r"^PopAdjustSymbols\.(PANEL|MENU|HOST|ITEMS)$",
                             "symbol id must come from PopAdjustSymbols: " + argument)

    def test_jni_contract_unchanged(self):
        self.assertIn("private static native void nativeSetValues(int sat, int light, int tone, "
                      "int temp, boolean active);", self.text)
        cpp = CPP.read_text(encoding="utf-8")
        self.assertIn("nativeSetValues", cpp)
        # M4.2 C2 legitimately changed the shader/scratch/dither implementation.  The M2.2 stage
        # check could freeze the whole file only while that stage owned every byte; now freeze the
        # JNI export names and parameter lists instead, so an accidental Java/native ABI change
        # still fails while approved native rendering work remains possible.
        def jni_signatures(text):
            return [re.sub(r"\s+", " ", match) for match in re.findall(
                r"Java_local_jiege_hook_pop_PopAdjustNative_[A-Za-z0-9_]+\s*\([^)]*\)", text)]
        self.assertEqual(jni_signatures(cpp), jni_signatures(git_show_text(
            "lafa-port/app/src/main/cpp/pop_adjust.cpp").decode("utf-8")),
            "JNI export names and parameter lists must stay unchanged")
        # The marker still reaches the drawing switch only.
        marker = self.text[self.text.index("private static synchronized void push"):]
        marker = marker[:marker.index("private static void resend")]
        self.assertIn("nativeSetPreviewOn(!off && !RENO_SC_TABLE.isFile())", marker)
        self.assertNotIn("nativeSetValues", marker.split("nativeSetPreviewOn(")[0])
        # No native entry point gained a call site in the working tree.  Compare against the
        # committed baseline rather than the M2.2 snapshot: C5 deliberately removed the duplicate
        # drawFrame call site, and later stages may also change the Java-side wiring only via an
        # explicit, reviewed commit.
        baseline = git_show_text("lafa-port/app/src/main/java/local/jiege/hook/pop/"
                                 "PopAdjustNative.java", head_rev()).decode("utf-8")
        for call in ("nativeApplyTexture(", "nativeApplyBaseTexture("):
            self.assertEqual(self.text.count(call), baseline.count(call),
                             call + " gained or lost a call site")
        self.assertGreaterEqual(self.text.count("nativeSetValues("), baseline.count("nativeSetValues("),
                                "the value push must still reach native")


# ------------------------------------------------------------------------------------------------
# 10-11: scope, and the single definition of the canonical listener
# ------------------------------------------------------------------------------------------------
class ScopeTest(unittest.TestCase):
    def test_worktree_scope(self):
        status = subprocess.run(["git", "-C", str(ROOT), "status", "--porcelain"],
                                capture_output=True, text=True).stdout
        changed = set()
        for line in status.splitlines():
            path = line[3:].strip()
            if " -> " in path:
                path = path.split(" -> ")[1]
            changed.add(path)
        owned = ALLOWED | (M21_OWNED if m21_merged() else set())
        outside = [p for p in changed
                   if p not in owned and not p.startswith(ALLOWED_PREFIXES)]
        self.assertEqual(outside, [], "files outside section 3.1 changed")

    def test_forbidden_files_are_byte_identical(self):
        # Once the main window has applied this stage's fragment to symbols.json, the four shared
        # files in MERGE_OWNED are expected to differ from the baseline; SpecTest checks their
        # merged content (keys, landings, counts). Every other forbidden file must stay untouched.
        merged = '"POP.adjust.panel"' in (ROOT / "lafa-port/app/src/main/assets/symbols.json").read_text(
            encoding="utf-8")
        # In the stage worktree (HEAD is still the baseline) this is the strict "byte-identical to
        # the baseline" check. Once the main window merged this stage, later stages legitimately
        # edit the shared files (M2.5 added Shutter.* to symbols.json/spec_lafa, wired ModuleEntry
        # and moved module_safety's Shutter oracle), so the check narrows to "no uncommitted edit
        # here"; their content is gated by spec_lafa --check and module_safety.
        ref = BASE_COMMIT if head_rev().startswith(BASE_COMMIT) else "HEAD"
        for relative in FORBIDDEN:
            path = ROOT / relative
            if not path.exists():
                continue
            if merged and relative in MERGE_OWNED:
                continue
            if m21_merged() and relative in M21_OWNED:
                continue
            self.assertEqual(sha256(path), git_show_sha(relative, ref),
                             relative + " changed since " + ref)

    def test_one_canonical_listener_definition(self):
        for path in java_sources():
            text = path.read_text(encoding="utf-8")
            self.assertNotIn("PopAdjust.callback", text, str(path))
            self.assertNotIn("PopAdjust.listener", text, str(path))
            if path.name == "PopAdjustSymbols.java":
                continue
            self.assertNotIn('"POP.adjust.panel"', text,
                             "%s must reference PopAdjustSymbols.PANEL" % path)
        self.assertEqual(
            sum(p.read_text(encoding="utf-8").count('"POP.adjust.panel"')
                for p in java_sources() if p.name != "PopAdjustSymbols.java"), 0)


if __name__ == "__main__":
    unittest.main(verbosity=2)
