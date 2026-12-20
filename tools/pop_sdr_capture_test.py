#!/usr/bin/env python3
"""Host test for the POP SDR capture algorithm-list helper (M4.6 fix).

Checks that adding BasicTone to the SDR capture list keeps the Ultra HDR order
(hybridraw, segment, basic_tone, rectify, ...), is idempotent and never drops another node.
Run: python3 tools/pop_sdr_capture_test.py
"""
from __future__ import annotations

import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
JAVA_DIR = ROOT / "lafa-port/app/src/main/java/local/jiege/hook/pop"
HELPER = JAVA_DIR / "PopCaptureAlgos.java"

MAIN = r"""
package local.jiege.hook.pop;

public class Main {
    static String join(String[] a) { return a == null ? "null" : String.join(",", a); }
    static void eq(String got, String want, String what) {
        if (!want.equals(got)) throw new AssertionError(what + ": got " + got + " want " + want);
    }
    public static void main(String[] args) {
        String[] base = {"aps_algo_hybridraw", "aps_algo_oplus_segment", "aps_algo_rectify",
                         "aps_algo_filter", "aps_algo_rotate_mirror", "aps_algo_upscale"};
        eq(join(PopCaptureAlgos.withBasicTone(base)),
           "aps_algo_hybridraw,aps_algo_oplus_segment,aps_algo_basic_tone,aps_algo_rectify,aps_algo_filter,aps_algo_rotate_mirror,aps_algo_upscale",
           "insert before rectify");
        String[] hdr = {"aps_algo_hybridraw", "aps_algo_oplus_segment", "aps_algo_basic_tone",
                        "aps_algo_rectify", "aps_algo_fb_hdr_convert", "aps_algo_filter"};
        if (PopCaptureAlgos.withBasicTone(hdr) != hdr) throw new AssertionError("already present changed");
        String[] noRect = {"aps_algo_hybridraw", "aps_algo_filter", "aps_algo_rotate_mirror"};
        eq(join(PopCaptureAlgos.withBasicTone(noRect)),
           "aps_algo_hybridraw,aps_algo_basic_tone,aps_algo_filter,aps_algo_rotate_mirror",
           "insert before filter");
        String[] empty = {"aps_algo_hybridraw"};
        eq(join(PopCaptureAlgos.withBasicTone(empty)), "aps_algo_hybridraw,aps_algo_basic_tone",
           "append at end");
        if (PopCaptureAlgos.withBasicTone(null) != null) throw new AssertionError("null");
    }
}
"""


def main() -> int:
    if not HELPER.is_file():
        print("FAIL: missing", HELPER)
        return 1
    with tempfile.TemporaryDirectory() as tmp_str:
        tmp = Path(tmp_str)
        main_java = tmp / "Main.java"
        main_java.write_text(MAIN, encoding="utf-8")
        build = subprocess.run(
            ["javac", "-d", str(tmp), str(HELPER), str(main_java)],
            capture_output=True, text=True)
        if build.returncode != 0:
            print("FAIL: compile error\n" + build.stderr[:4000])
            return 1
        run = subprocess.run(["java", "-cp", str(tmp), "local.jiege.hook.pop.Main"], capture_output=True, text=True)
        if run.returncode != 0:
            print("FAIL:\n" + run.stdout + run.stderr)
            return 1
    print("PASS: POP SDR capture algorithm list")
    return 0


if __name__ == "__main__":
    sys.exit(main())
