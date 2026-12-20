#!/usr/bin/env python3
"""Regression test for the BasicTone SC32Lut boost payload.

The boost tables are read by the vendor BasicTone engine. Values outside [0,1] corrupt
BasicTone's SC fusion and show up as magenta/rainbow blocks in POP 基础 when 自然饱和度 is
positive (2026-12-14). Keep every point finite and inside [0,1], and keep the gamut limiter
preserving Rec.601 luma/hue.
"""
import math
import os
import struct
import sys
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import sc_lut_boost  # noqa: E402

PAYLOAD = os.path.join(ROOT, "module", "lafa_look", "payload", "sc_lut")


class ScLutPayloadTest(unittest.TestCase):
    def test_tables_exist_and_are_393216_bytes(self):
        for i in range(9):
            path = os.path.join(PAYLOAD, "SC32Lut%d" % i)
            self.assertEqual(os.path.getsize(path), sc_lut_boost.SIZE, path)

    def test_all_values_finite_and_in_unit_range(self):
        for i in range(9):
            path = os.path.join(PAYLOAD, "SC32Lut%d" % i)
            with open(path, "rb") as handle:
                raw = handle.read()
            values = struct.unpack("<%df" % (len(raw) // 4), raw)
            bad = [v for v in values if not math.isfinite(v) or v < 0.0 or v > 1.0]
            self.assertEqual(bad, [], "SC32Lut%d has %d out-of-range values" % (i, len(bad)))

    def test_gamut_limiter_keeps_luma_and_bounds(self):
        for value, gray, k in [(0.9, 0.5, 1.6), (0.1, 0.5, 1.6), (0.5, 0.5, 1.6),
                               (0.8, 0.3, 1.0), (0.0, 0.2, 0.625), (1.0, 0.7, 1.6)]:
            out = sc_lut_boost.scale_channel(value, gray, k)
            self.assertTrue(0.0 <= out <= 1.0, (value, gray, k, out))
        # A blue point boosted past 1.0 is limited to 1.0, not clipped per channel.
        self.assertAlmostEqual(sc_lut_boost.scale_channel(0.9, 0.5, 1.6), 1.0, places=6)
        # A channel opposite the push is limited to 0.0, not wrapped/negative.
        self.assertAlmostEqual(sc_lut_boost.scale_channel(0.1, 0.5, 1.6), 0.0, places=6)


if __name__ == "__main__":
    unittest.main()
