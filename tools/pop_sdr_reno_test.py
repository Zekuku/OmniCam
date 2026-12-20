#!/usr/bin/env python3
"""Host checks for the POP SDR Reno SC32 table port (M60).

The tables are module-owned and staged by pop.sh; the APK only redirects POP-mode reads.
This test pins the provenance, the single-source rule and the preview double-apply guard.
Run: python3 tools/pop_sdr_reno_test.py
"""
from __future__ import annotations

import hashlib
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APK = ROOT / "lafa-port/app/src/main"
MODULE = ROOT / "module/lafa_look"
TABLES = MODULE / "payload/pop_sc32_reno"
SEED = MODULE / "payload/pop_seed/setting_Retro/SimTool_Photo_Master.ini"
POP_SH = MODULE / "bin/pop.sh"

# OPPO Reno 17 Pro (PND110), OTA PND110_11.A.01_001_202611112309, Android 17.
# Source: /home/zeku/rom/PND110/x_odm/etc/camera/basictone/lmt/SC32Lut0..8
# Raw byte copies (393216 bytes, 32 cube float32 RGB).
EXPECTED = {
    "SC32Lut0": "b1feb3e83ebb054b012a5e81ace87b766e22671f41a4616efa7c2177fed4fa86",
    "SC32Lut1": "963e5e5b4a0b1fb08e7e946a2bebe7208547cd9f8ae91d3f548ee64818dfa733",
    "SC32Lut2": "f18dd576000add3dce57bd9fab653f6c235e2de2a0e22cfc4762d8d92603b441",
    "SC32Lut3": "86f816993eda1759432a1aee7dc7761fc5f2088a99ca1d774773dbdec697b65d",
    "SC32Lut4": "3c6483fddaf2ebc2cf1aa94aa855133acf8950e7565ffadf109a73e47a9c5456",
    "SC32Lut5": "4253fa60dbc8be2ba086a810d6bfa52453fb718d5fe827faef1cfb22c144453c",
    "SC32Lut6": "cd0844b91025e5fd4c331671da7bcee2f2d6fbb265e66063b167410790341242",
    "SC32Lut7": "76c41572c6b4fa9a973162b50f559c4fd94a083d41870cc3b781de1c8a9754e7",
    "SC32Lut8": "5b12a97c61568efdc1bb438a0db138986f9d7c9ecf34b291f62ac51d8b0faf11",
}
SEED_SHA = "f5b4d4681d8ecfa5a1cd317fcdcfd94073a5cd2ed89f64ec7fc524e3f729eb3a"


def check(what: str, condition: bool) -> None:
    if not condition:
        raise AssertionError(what)


def main() -> int:
    for name, digest in EXPECTED.items():
        path = TABLES / name
        check("missing " + name, path.is_file())
        data = path.read_bytes()
        check(name + " size " + str(len(data)), len(data) == 393216)
        check(name + " sha256", hashlib.sha256(data).hexdigest() == digest)
    check("seed missing", SEED.is_file())
    seed = SEED.read_bytes()
    check("seed size", len(seed) == 668)
    check("seed sha256", hashlib.sha256(seed).hexdigest() == SEED_SHA)
    readme = (TABLES / "README.md").read_text(encoding="utf-8")
    for needle in ("PND110", "PND110_11.A.01_001_202611112309", "未做任何修改"):
        check("provenance misses " + needle, needle in readme)
    for digest in EXPECTED.values():
        check("provenance table misses " + digest, digest in readme)

    popsh = POP_SH.read_text(encoding="utf-8")
    check("pop.sh does not stage Reno tables", 'SC32_DEST="$APP/files/jiege/pop_sc32_reno"' in popsh)
    check("pop.sh stages atomically", 'mv "$SC32_NEW" "$SC32_DEST"' in popsh)
    check("pop.sh checks the full set", '[ "$sc32_staged" -eq 9 ]' in popsh)
    check("pop.sh checks exactly SC32Lut0..8", "for i in 0 1 2 3 4 5 6 7 8; do" in popsh)
    check("pop.sh checks table size", "= 393216 ]" in popsh)
    check("pop.sh does not make the seed root-only", 'chmod 0644 "$BASIC/setting_Retro/SimTool_Photo_Master.ini"' in popsh)
    check("pop.sh seed copy failure is logged", "still master ini staging failed" in popsh)
    check("pop.sh removes the old APK second source",
          'rm -f "$APP/files/pop_port/setting_Retro/SimTool_Photo_Master.ini"' in popsh)
    subprocess.run(["sh", "-n", str(POP_SH)], check=True)

    remap = (APK / "cpp/pop_path_remap.cpp").read_text(encoding="utf-8")
    check("POP SC32 destination missing", "pop_sc32_reno" in remap)
    check("legacy pop_port setting_Retro source still present", "pop_port/setting_Retro" not in remap)
    check("legacy kAppRetro still present", "kAppRetro" not in remap)
    check("POP remap must not depend on a caller scan", "libBasicTonePhoto" not in remap)
    check("POP remap must use Reno before safe",
          "const bool popReady = modeIsPop() && destExists(pop);" in remap)
    check("mode check must be cached", "popCached" in remap)

    resources = (APK / "java/local/jiege/hook/pop/PopResources.java").read_text(encoding="utf-8")
    check("APK must not stage SC32 tables", "stageRenoSc32" not in resources)
    check("APK must not stage the still ini", "stageStillSetting" not in resources)
    check("APK must not bundle pop_reno_sc32", not (APK / "assets/pop_reno_sc32").exists())
    check("APK must not bundle pop_seed", not (APK / "assets/pop_seed").exists())

    palette = (APK / "java/local/jiege/hook/pop/PopPaletteCapture.java").read_text(encoding="utf-8")
    check("palette grant must stay vendor-default", "KEY_PALETTE_CAPTURE_ENABLE" not in palette)
    check("palette capture must not gate on mbPaletteEnable", "mbPaletteEnable" not in palette)
    check("palette capture must still add BasicTone", "withBasicTone" in palette)

    native = (APK / "java/local/jiege/hook/pop/PopAdjustNative.java").read_text(encoding="utf-8")
    check("preview GL must be gated by the staged Reno table",
          "nativeSetPreviewOn(!off && !RENO_SC_TABLE.isFile())" in native)

    print("PASS: POP SDR Reno SC32 module routing and preview gate")
    return 0


if __name__ == "__main__":
    sys.exit(main())
