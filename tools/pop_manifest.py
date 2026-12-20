#!/usr/bin/env python3
"""POP manifest generator / checker (docs/pop-m13-handoff-prompt.md M1.3).

Writes two byte-identical copies of the runtime asset manifest:

    lafa-port/app/src/main/assets/pop_manifest.json   (read by the camera process)
    module/lafa_look/payload/pop_manifest.json        (root-side copy for --check)

Each entry carries two paths with different jobs:

    path    payload-relative source (module root relative); only the generator and --check use it
    target  runtime absolute path; PopReadiness checks existence/size/SHA-256 there

Stock tables that pop.sh rewrites in place (the v3/v4 -> v1 merge tables of the Portra/Positive
chain) have no payload source in this repository: they are vendor binaries the device already
ships. Those entries record source=stock-merge, sha256=null and lut17=true; readiness still
enforces 14,855 bytes + offset 8 == 1 + offset 24 == 0, which is the property that prevents a black
filter. Their exact bytes are deliberately not copied into the repository.

Usage:
    python3 tools/pop_manifest.py            # write both manifests
    python3 tools/pop_manifest.py --check    # read-only: validate both copies and the payload
"""
import argparse
import hashlib
import json
import struct
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODULE = ROOT / "module/lafa_look"
PAYLOAD = MODULE / "payload"
APK_MANIFEST = ROOT / "lafa-port/app/src/main/assets/pop_manifest.json"
ROOT_MANIFEST = PAYLOAD / "pop_manifest.json"

SCHEMA = "omnicam.pop.manifest"
VERSION = 1
LUT_SIZE = 14855
MAGIC = b".MS-LUT "

# The five filters Zeku accepted (Inst / CCD / 流光 / Portra / 正片) and the payload tables their
# SDK expansion chain needs. NH/NC/CC (fuji-*) and the neutral base are known files but not part of
# the accepted baseline yet, so they are listed as optional and never gate readiness.
REQUIRED_FILTERS = {
    "inst": ["Polaroid_normal.bin", "Polaroid_flash.bin", "polaroid_sdr.mslut"],
    "ccd": [
        "ccd_normal_cold.bin",
        "ccd_normal_warm.bin",
        "ccd_flash_cold.bin",
        "ccd_flash_warm.bin",
        "ccd_promist_neutral.bin",
    ],
    "glow": ["glow_sdr_gen_0_1.bin", "glow_sdr_gen_0_1_normal.bin"],
    "portra400": ["portra400_sdr_gen_a_1.bin", "portra400_sdr_gen_d_1.bin"],
    "positive": ["positive_sdr_gen_a_1.bin", "positive_sdr_gen_d_1.bin"],
}

OPTIONAL_LUTS = [
    "jiege_base_neutral.bin",
    "fuji-nc.bin",
    "fuji-proNegHi.bin",
    "fuji_cc.bin",
]

# M3.0-alpha (artifacts/pop-port/round3-m3) rewrote 22 tables to v1/flag0. These ten are the stock
# merges belonging to the Portra/Positive chain the accepted five read; the other rewritten stock
# tables (blackandwhite_HC_*, fuji-nc_master) are not part of the accepted five, so they are not
# required here. Stock tables only exist on the device (/odm), never in this repo.
STOCK_MERGES = [
    "portra400_master.bin",
    "portra400_normal.bin",
    "portra400_hdr_master_a_1.bin",
    "portra400_hdr_master_d_1.bin",
    "portra400_hdr_normal_a_1.bin",
    "portra400_hdr_normal_d_1.bin",
    "positive_master.bin",
    "positive_normal.bin",
    "positive_hdr_master_a_1.bin",
    "positive_hdr_master_d_1.bin",
]

CUBE_REQUIRED = [
    "bt2020_hlg_to_p3_srgb_3dlut_light.cube",
    "bt709_srgb_to_bt2020_hlg_3dlut_light.cube",
    "bt709_srgb_to_p3_srgb_3dlut_light.cube",
    "p3_srgb_to_bt2020_hlg_3dlut_light.cube",
]

RETRO_INI = "setting_Retro/SimTool_Master.ini"

# The minimum UI set PopResources needs for the retro title, the selected filter background, the
# mode background and the three accepted guide cards. The other animations stay optional.
UI_REQUIRED = [
    "json/retro_mode_title_selected_anim.json",
    "json/filter_retro_selected_bg_anim.json",
    "img/retro_ui_bg.webp",
    "img/retro_guide_filter_ccd_cold.webp",
    "img/retro_guide_filter_polaroid.webp",
    "img/retro_guide_filter_glow.webp",
]

CAMERA_VERSION = "7.006.424"
VENDOR_SOURCE = (
    "realme RMX5200_17.0.2.300 (Android 17), camera " + CAMERA_VERSION
    + "; POP assets ported from OPPO Muse PMA110 (docs/pop-mode-port-plan.md)"
)

NOTES = [
    "files[].path is module-root relative (payload/...); files[].target is the runtime absolute path.",
    "stock-merge entries have no payload source: the device ships those vendor tables and pop.sh only"
    " rewrites their MS-LUT header; lut17=true is the checked property, sha256 is intentionally null.",
    "lut17 entries must be 14,855 bytes with offset 8 == 1 and offset 24 == 0 (v1 / flag 0).",
    "fuji-* (NH/NC/CC) and jiege_base_neutral are listed optional: not part of the accepted five.",
]


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def expected_target(kind, rel):
    """The runtime path a payload file of this kind must be staged at (path-target contract)."""
    if kind == "lut":
        return "/odm/etc/camera/meishe_lut/" + Path(rel).name
    if kind == "cube":
        return "/odm/etc/camera/filters_lut/" + Path(rel).name
    if kind == "ini":
        return "/odm/etc/camera/basictone/" + RETRO_INI
    if kind == "ui":
        prefix = "payload/apk_resources/"
        if not rel.startswith(prefix):
            return None
        return "/data/user/0/com.oplus.camera/files/pop_port/apk_resources/" + rel[len(prefix):]
    return None


def lut_header(path):
    data = Path(path).read_bytes()
    return struct.unpack_from("<I", data, 8)[0], struct.unpack_from("<I", data, 24)[0]


def check_lut(path, label):
    data = Path(path).read_bytes()
    if len(data) != LUT_SIZE:
        raise SystemExit("%s: size %d, expected %d" % (label, len(data), LUT_SIZE))
    if data[:8] != MAGIC:
        raise SystemExit("%s: missing MS-LUT magic" % label)
    version, flag = struct.unpack_from("<I", data, 8)[0], struct.unpack_from("<I", data, 24)[0]
    if version != 1 or flag != 0:
        raise SystemExit("%s: version=%d flag=%d, expected 1/0" % (label, version, flag))


def git_head():
    try:
        out = subprocess.run(
            ["git", "rev-parse", "HEAD"], cwd=ROOT, capture_output=True, text=True, check=True
        )
        return out.stdout.strip()
    except Exception:
        return "unknown"


def payload_entry(entry_id, kind, rel, target, required, lut17):
    path = MODULE / rel
    if not path.is_file():
        raise SystemExit("payload asset missing: %s" % rel)
    if path.stat().st_size == 0:
        raise SystemExit("payload asset empty: %s" % rel)
    if lut17:
        check_lut(path, rel)
    return {
        "id": entry_id,
        "kind": kind,
        "path": rel,
        "target": target,
        "size": path.stat().st_size,
        "sha256": sha256(path),
        "lut17": lut17,
        "required": required,
        "source": "payload",
    }


def stock_entry(filename):
    if filename not in STOCK_MERGES:
        raise SystemExit("unlisted stock merge: %s" % filename)
    return {
        "id": "lut-stock-" + filename.replace(".bin", "").replace("_", "-"),
        "kind": "lut",
        "path": None,
        "target": "/odm/etc/camera/meishe_lut/" + filename,
        "size": LUT_SIZE,
        "sha256": None,
        "lut17": True,
        "required": True,
        "source": "stock-merge",
    }


def build_manifest():
    files = []
    seen_targets = set()

    def add(entry):
        if entry["target"] in seen_targets:
            raise SystemExit("duplicate manifest target: %s" % entry["target"])
        seen_targets.add(entry["target"])
        files.append(entry)

    for names in REQUIRED_FILTERS.values():
        for name in names:
            add(payload_entry(
                "lut-" + name.replace(".bin", "").replace(".mslut", "").replace("_", "-"),
                "lut", "payload/pop_lut/" + name,
                "/odm/etc/camera/meishe_lut/" + name, True, True,
            ))
    for name in STOCK_MERGES:
        add(stock_entry(name))
    for name in OPTIONAL_LUTS:
        add(payload_entry(
            "lut-" + name.replace(".bin", "").replace("_", "-"),
            "lut", "payload/pop_lut/" + name,
            "/odm/etc/camera/meishe_lut/" + name, False, True,
        ))
    for name in CUBE_REQUIRED:
        add(payload_entry(
            "cube-" + name.replace(".cube", "").replace("_", "-"),
            "cube", "payload/pop_seed/filters_lut_extra/" + name,
            "/odm/etc/camera/filters_lut/" + name, True, False,
        ))
    add(payload_entry(
        "ini-retro-master", "ini", "payload/pop_seed/" + RETRO_INI,
        "/odm/etc/camera/basictone/" + RETRO_INI, True, False,
    ))

    ui_root = PAYLOAD / "apk_resources"
    ui_files = sorted(
        path.relative_to(ui_root).as_posix()
        for path in ui_root.rglob("*")
        if path.is_file()
    )
    missing_required_ui = [rel for rel in UI_REQUIRED if rel not in ui_files]
    if missing_required_ui:
        raise SystemExit("required UI asset missing: %s" % ", ".join(missing_required_ui))
    ordered_ui = UI_REQUIRED + [rel for rel in ui_files if rel not in UI_REQUIRED]
    for rel in ordered_ui:
        add(payload_entry(
            "ui-" + rel.replace("/", "-").replace(".", "-"),
            "ui", "payload/apk_resources/" + rel,
            "/data/user/0/com.oplus.camera/files/pop_port/apk_resources/" + rel,
            rel in UI_REQUIRED, False,
        ))

    return {
        "schema": SCHEMA,
        "manifest_version": VERSION,
        "module": "lafa_look",
        "camera_version": CAMERA_VERSION,
        "vendor_source": VENDOR_SOURCE,
        "head": git_head(),
        "generated_by": "tools/pop_manifest.py",
        "required_filters": list(REQUIRED_FILTERS),
        "required_count": sum(1 for entry in files if entry["required"]),
        "files": files,
        "notes": NOTES,
    }


def render(manifest):
    return json.dumps(manifest, indent=2, sort_keys=True, ensure_ascii=False) + "\n"


def write_manifests():
    text = render(build_manifest())
    for path in (APK_MANIFEST, ROOT_MANIFEST):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
    print("pop_manifest: wrote %s and %s (%d bytes, %d files)"
          % (APK_MANIFEST.relative_to(ROOT), ROOT_MANIFEST.relative_to(ROOT),
             len(text.encode("utf-8")), len(json.loads(text)["files"])))


def is_ancestor(commit):
    try:
        subprocess.run(["git", "merge-base", "--is-ancestor", commit, "HEAD"],
                       cwd=ROOT, check=True, capture_output=True)
        return True
    except Exception:
        return False


def check_manifests():
    problems = []
    if not APK_MANIFEST.is_file():
        problems.append("missing " + str(APK_MANIFEST))
    if not ROOT_MANIFEST.is_file():
        problems.append("missing " + str(ROOT_MANIFEST))
    if problems:
        return problems
    apk_bytes = APK_MANIFEST.read_bytes()
    root_bytes = ROOT_MANIFEST.read_bytes()
    if apk_bytes != root_bytes:
        problems.append("assets and payload manifests differ")
    try:
        manifest = json.loads(apk_bytes.decode("utf-8"))
    except Exception as error:
        return problems + ["manifest is not valid JSON: %s" % error]

    if manifest.get("schema") != SCHEMA:
        problems.append("schema is %r" % manifest.get("schema"))
    if manifest.get("manifest_version") != VERSION:
        problems.append("manifest_version is %r" % manifest.get("manifest_version"))
    if manifest.get("module") != "lafa_look":
        problems.append("module is %r" % manifest.get("module"))
    if not manifest.get("vendor_source"):
        problems.append("vendor_source missing")
    head = manifest.get("head")
    if not head or head == "unknown":
        problems.append("head missing")
    elif not is_ancestor(head):
        problems.append("recorded head %s is not an ancestor of HEAD" % head)
    if manifest.get("required_filters") != list(REQUIRED_FILTERS):
        problems.append("required_filters does not match the accepted five")

    files = manifest.get("files")
    if not isinstance(files, list) or not files:
        return problems + ["files missing or empty"]
    required_count = sum(1 for entry in files if entry.get("required") is True)
    if required_count == 0:
        problems.append("no required files")
    if manifest.get("required_count") != required_count:
        problems.append("required_count %r does not match the files list (%d)"
                        % (manifest.get("required_count"), required_count))
    ids = [entry.get("id") for entry in files]
    targets = [entry.get("target") for entry in files]
    if len(set(ids)) != len(ids):
        problems.append("duplicate ids")
    if len(set(targets)) != len(targets):
        problems.append("duplicate targets")

    by_target = {entry.get("target"): entry for entry in files}
    expected_targets = set()
    for names in REQUIRED_FILTERS.values():
        for name in names:
            expected_targets.add("/odm/etc/camera/meishe_lut/" + name)
    for name in STOCK_MERGES:
        expected_targets.add("/odm/etc/camera/meishe_lut/" + name)
    for name in CUBE_REQUIRED:
        expected_targets.add("/odm/etc/camera/filters_lut/" + name)
    expected_targets.add("/odm/etc/camera/basictone/" + RETRO_INI)
    for rel in UI_REQUIRED:
        expected_targets.add(
            "/data/user/0/com.oplus.camera/files/pop_port/apk_resources/" + rel)
    missing = sorted(expected_targets - set(by_target))
    if missing:
        problems.append("required target missing from manifest: %s" % ", ".join(missing))
    for target in sorted(expected_targets):
        entry = by_target.get(target)
        if entry is not None and entry.get("required") is not True:
            problems.append("required target is not required=true: %s" % target)

    for entry in files:
        label = entry.get("id") or entry.get("target") or "?"
        kind = entry.get("kind")
        target = entry.get("target")
        source = entry.get("source")
        if kind not in ("lut", "cube", "ini", "ui"):
            problems.append("%s: bad kind %r" % (label, kind))
            continue
        if not isinstance(target, str) or not target.startswith("/"):
            problems.append("%s: target is not absolute" % label)
            continue
        if source == "payload":
            rel = entry.get("path")
            if not isinstance(rel, str) or not rel.startswith("payload/"):
                problems.append("%s: path is not payload-relative" % label)
                continue
            path = MODULE / rel
            if not path.is_file():
                problems.append("%s: payload file missing: %s" % (label, rel))
                continue
            expected = expected_target(kind, rel)
            if expected is None or target != expected:
                problems.append("%s: target does not match the %s path" % (label, kind))
            if entry.get("size") != path.stat().st_size:
                problems.append("%s: size does not match payload" % label)
            if entry.get("sha256") != sha256(path):
                problems.append("%s: sha256 does not match payload" % label)
            if entry.get("lut17"):
                try:
                    check_lut(path, label)
                except SystemExit as error:
                    problems.append(str(error))
            elif path.stat().st_size == 0:
                problems.append("%s: payload file is empty" % label)
        elif source == "stock-merge":
            if entry.get("path") is not None:
                problems.append("%s: stock merge must not claim a payload path" % label)
            if entry.get("sha256") is not None:
                problems.append("%s: stock merge cannot record a host sha256" % label)
            if entry.get("size") != LUT_SIZE:
                problems.append("%s: stock merge size must be %d" % (label, LUT_SIZE))
            if entry.get("lut17") is not True:
                problems.append("%s: stock merge must be lut17=true" % label)
            if not target.startswith("/odm/etc/camera/meishe_lut/"):
                problems.append("%s: stock merge target is not the meishe LUT dir" % label)
        else:
            problems.append("%s: unknown source %r" % (label, source))

    if problems:
        return problems
    print("pop_manifest: OK (%d files: %d required, %d optional; head %s)"
          % (len(files), sum(1 for e in files if e.get("required")),
             sum(1 for e in files if not e.get("required")), head[:12]))
    return []


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="read-only validation")
    args = parser.parse_args()
    if args.check:
        problems = check_manifests()
        if problems:
            for problem in problems:
                print("pop_manifest: FAIL: " + problem, file=sys.stderr)
            return 1
        return 0
    write_manifests()
    return 0


if __name__ == "__main__":
    sys.exit(main())
