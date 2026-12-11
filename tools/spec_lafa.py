"""Build the lafa symbol spec: Muse's symbols.json plus a structural overlay for camera 7.006.120.

The Muse asset (OmniCam-Muse/app/src/main/assets/symbols.json) stays the read-only base; this tool
replaces only the keys in PATCH and writes the result to lafa-port/app/src/main/assets/symbols.json.

Do NOT regenerate the asset from OmniCam-Muse/tools/symbols/sym_*.py: those sources are 65 camera
symbols behind the shipped asset (the whole FilterMenu / FilterStrip / StylePager family that the
legacy filter panel needs), so sym.py would delete them. The overlay is the only way to change the
spec until the sources are brought back in sync.

  python3 tools/spec_lafa.py            build in memory + verify (writes nothing)
  python3 tools/spec_lafa.py --write    write the asset, then verify what was written
  python3 tools/spec_lafa.py --check    verify the asset on disk is exactly the built spec
  python3 tools/spec_lafa.py --diff     show the overlay (old vs new definitions)

Verification is offline against symbols_work/idx_lafa_cam.pkl:
  * camera 312 keys, gallery 31 keys (drift sentinel: the Muse base has 309 / 31)
  * no missing symbol in the camera section
  * every symbol that resolved on the Muse base still resolves (no regression)
  * the 20 patched symbols land on the exact members found by hand (EXPECT)

The evidence for every entry is in docs/symbols-lafa.md; the shorthand used below:
  gg.p        FilterPresenter        ig.k        FilterMenuHolder (the static menu holder)
  T/Handler   com.oplus.camera.feature.filter.view.h (the page indicator's Handler, message 3)
"""
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MUSE = os.path.join(ROOT, "OmniCam-Muse", "app", "src", "main", "assets", "symbols.json")
ASSET = os.path.join(ROOT, "lafa-port", "app", "src", "main", "assets", "symbols.json")
os.environ.setdefault("SYMBOLS_WORK", os.path.join(ROOT, "symbols_work"))
sys.path.insert(0, os.path.join(ROOT, "OmniCam-Muse", "tools", "symbols"))

S = "java.lang.String"
FILTER_MENU = "@FilterMenu"
# The page indicator's Handler: the only class whose code says this, so no class name is needed.
PAGE_INDICATOR_STRINGS = ["handleMessage, unknown message: "]
DATA_MANAGER_GET = "Lcom/oplus/camera/data/DataManager;->g(Lcom/oplus/camera/data/DataKey;Ljava/lang/Object;)V"
DATA_MANAGER_READ = "Lcom/oplus/camera/data/DataManager;->b(Lcom/oplus/camera/data/DataKey;Ljava/lang/Object;)Ljava/lang/Object;"
FILTER_GROUP_TYPES = "Lcom/oplus/camera/filter/FilterGroup;->getTypeList(Z)Ljava/util/List;"
FILTER_GROUP_MANAGER = "Lcom/oplus/camera/filter/FilterGroupManager;"

# The 20 overlaid definitions. New keys: StylePageIndicator*, FilterPresenter.quickVideoGuard.
PATCH = {
    # --- POP 流光 still: the picture writer --------------------------------------------------------
    # e0(File, byte[], HardwareBuffer, long, long) writes the still by file path when data is null
    # and the buffer is a BLOB; it is the only writer that also takes a byte[] and a buffer.
    "StillWriter": {"kind": "class", "name": "xn.n"},
    "StillWriter.e0": {
        "kind": "method",
        "in": "@StillWriter",
        "params": ["java.io.File", "byte[]", "android.hardware.HardwareBuffer", "long", "long"],
        "ret": "boolean",
    },
    # --- the page indicator (lafa: view.h), the anchor of the whole style-page family -------------
    # The stock message 3 path is clamp -> store -> apply(styleFilter()) -> syncPalette -> pager;
    # LegacyFilterPanel.selectPage() repeats exactly that sequence, so these anchors are the same
    # methods the stock camera calls when a page of the strip is selected.
    "StylePageIndicator": {"kind": "class", "strings": PAGE_INDICATOR_STRINGS},
    "StylePageIndicator.handleMessage": {
        "kind": "method",
        "in": "@StylePageIndicator",
        "name": "handleMessage",  # framework override name, not obfuscated
        "params": ["android.os.Message"],
        "ret": "void",
    },
    # --- the filter menu holder (lafa: ig.k, a static holder; the Muse one was an instance) --------
    # The old fingerprint (strings "FilterEffectUIManager") also matches gg.p itself, so the holder
    # is anchored by what it hands out instead: the one class with a method returning @FilterMenu.
    "FilterMenuHolder": {"kind": "class", "ownerOf": "@FilterMenuHolder.menu"},
    "FilterMenuHolder.menu": {"kind": "method", "params": [], "ret": FILTER_MENU},
    "FilterMenuHolder.title": {"kind": "method", "in": "@FilterMenuHolder", "params": [S], "ret": "void"},
    # menus: name "P" matched gg.p.P, a static AtomicBoolean. Anchor on the type instead.
    "FilterPresenter.menus": {"kind": "field", "in": "@FilterPresenter", "type": "@FilterMenuHolder"},
    # --- the style pages (palette filters / master presets) --------------------------------------
    # syncPalette: the only FilterPresenter method that sets the menu title.
    "FilterPresenter.syncPalette": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "void",
        "invokes": ["@FilterMenuHolder.title"],
    },
    # palette: the single boolean syncPalette asks ("is the palette in play").
    "FilterPresenter.palette": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "boolean",
        "calledBy": ["@FilterPresenter.syncPalette"],
    },
    # styleMode: the boolean gate of the message 3 branch.
    "FilterPresenter.styleMode": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "boolean",
        "calledBy": ["@StylePageIndicator.handleMessage"],
    },
    # clampStyle: the only (int,int)->boolean in FilterPresenter. It no longer lists styleTarget as a
    # field constraint: styleTarget is defined from it, and the two would wait for each other.
    "FilterPresenter.clampStyle": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": ["int", "int"],
        "ret": "boolean",
    },
    # styleTarget: the int clampStyle writes; handleMessage then reads it as storeStyle's argument.
    "FilterPresenter.styleTarget": {
        "kind": "field",
        "in": "@FilterPresenter",
        "type": "int",
        "writtenBy": ["@FilterPresenter.clampStyle"],
    },
    # storeStyle: the handler's other int argument, the one that persists the page (same data key
    # that styleCurrent reads); applyFilter is called from the same place but stores nothing.
    "FilterPresenter.storeStyle": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": ["int"],
        "ret": "void",
        "calledBy": ["@StylePageIndicator.handleMessage"],
        "invokes": [DATA_MANAGER_GET],
    },
    # styleCurrent: current index, overridden by the stored style. Requiring only currentIndex and
    # the data read would also match groupIndex, which builds its answer from FilterGroup types.
    "FilterPresenter.styleCurrent": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "int",
        "invokes": ["@FilterPresenter.currentIndex", DATA_MANAGER_READ],
        "notInvokes": [FILTER_GROUP_TYPES],
    },
    # styleFilter: the Muse constraints already fit; it only failed because styleCurrent was missing.
    "FilterPresenter.styleFilter": {
        "kind": "method",
        "in": "@FilterPresenter",
        "params": [],
        "ret": "int",
        "strings": ["com.oplus.camera.feature.capture_params"],
        "invokes": ["@FilterPresenter.styleCurrent", "Ljava/lang/Math;->max(II)I"],
    },
    # paletteList: reloadStrip branches on it to list the style pages (fg.e.k + currentIndex) instead
    # of the filters (fg.e.q + video/group index). "A" is the video/group index flag, excluded by the
    # one writer that touches it but not the style flag; quickVideoGuard exists only for that.
    "FilterPresenter.quickVideoGuard": {
        "kind": "method",
        "in": "@FilterPresenter",
        "name": "onQuickVideoStateChanged",
    },
    "FilterPresenter.paletteList": {
        "kind": "field",
        "in": "@FilterPresenter",
        "type": "boolean",
        "readBy": ["@FilterPresenter.reloadStrip"],
        "notWrittenBy": ["@FilterPresenter.quickVideoGuard"],
    },
    # --- the mode name the hooks read through the presenter --------------------------------------
    # The Muse softLightIndex read the field directly; lafa's calls getCameraMode() instead, so the
    # readBy link is gone. The class com.oplus.camera.feature.arch.mvp.x keeps its source names.
    "FeaturePresenter.modeName": {
        "kind": "field",
        "in": "@FeaturePresenter",
        "name": "mModeName",
        "type": S,
    },
    # --- GR / soft light / zoom, for the hooks that are not installed on lafa yet ------------------
    # "refresh the effect entry, and return at once when GR is supported": the one ()V in
    # CaptureParams that both asks GrSupport and posts a UI task.
    "CaptureParams.refreshEffectEntry": {
        "kind": "method",
        "in": "@CaptureParams",
        "params": [],
        "ret": "void",
        "invokes": [
            "@GrSupport.supported",
            "Lcom/oplus/camera/common/thread/ThreadManager;->m(Ljava/lang/Runnable;)V",
        ],
    },
    # The per-mode soft light lists: lafa takes the listener explicitly and is no longer static, so
    # the parameters keep only the int and the mode name. Both matches are the pair the Muse spec
    # described (type list and name-id list).
    "SoftLight.typesForMode": {
        "kind": "method",
        "params": ["int", None, S],
        "ret": "java.util.List",
        "multi": True,
        "fields": [
            FILTER_GROUP_MANAGER + "->sSoftLightFilterGroup:Lcom/oplus/camera/filter/FilterGroup;",
            FILTER_GROUP_MANAGER + "->sLightingFilterGroup:Lcom/oplus/camera/filter/FilterGroup;",
        ],
    },
    # fadeLabels: the label animator's listener calls it to apply alpha/colour to the label paints;
    # the base class's version is an empty method, which is why ZoomBase overrides it.
    "Zoom.fadeLabels": {
        "kind": "method",
        "in": "com.oplus.camera.feature.zoom.view.ZoomSeekBar",
        "params": [],
        "ret": "void",
        "invokes": ["Landroid/graphics/Paint;->setAlpha(I)V"],
    },
    # --- the stock flash/torch default reset (mode memory) ----------------------------------------
    # jd.d.H runs on capture-session creation (every mode switch that reopens the camera) and writes
    # the flash preference back to its default, which undoes ModeStateSplit's per-mode restore. The
    # hook re-applies the mode's value after this returns. The exact log string is unique in the dex.
    "Flash.resetDefaults": {
        "kind": "method",
        "params": [],
        "ret": "void",
        "strings": ["resetFlashAndTorchDefaultToData"],
    },
}

# Where each patched symbol must land on camera 7.006.120. A symbol that is unique but wrong is the
# failure this catches (the Muse spec's own FilterMenuHolder bug was exactly that).
EXPECT = {
    "StylePageIndicator": "com.oplus.camera.feature.filter.view.h",
    "StylePageIndicator.handleMessage": "com.oplus.camera.feature.filter.view.h.handleMessage",
    "FilterPresenter.quickVideoGuard": "gg.p.onQuickVideoStateChanged",
    "FilterMenuHolder": "ig.k",
    "FilterMenuHolder.menu": "ig.k.c",
    "FilterMenuHolder.title": "ig.k.j",
    "FilterPresenter.menus": "gg.p.c",
    "FilterPresenter.palette": "gg.p.N2",
    "FilterPresenter.styleMode": "gg.p.E2",
    "FilterPresenter.clampStyle": "gg.p.w1",
    "FilterPresenter.styleTarget": "gg.p.T0",
    "FilterPresenter.storeStyle": "gg.p.g3",
    "FilterPresenter.styleCurrent": "gg.p.X1",
    "FilterPresenter.styleFilter": "gg.p.W1",
    "FilterPresenter.syncPalette": "gg.p.r1",
    "FilterPresenter.paletteList": "gg.p.z",
    "FeaturePresenter.modeName": "com.oplus.camera.feature.arch.mvp.x.mModeName",
    "CaptureParams.refreshEffectEntry": "kf.n.H2",
    "SoftLight.typesForMode": ["fg.e.r", "fg.e.t"],
    "Zoom.fadeLabels": "com.oplus.camera.feature.zoom.view.ZoomSeekBar.f4",
    "ZoomBase.fadeLabels": "wa.q.f4",  # follows Zoom.fadeLabels through overrideOf
    "StillWriter.e0": "xn.n.e0",
    "Flash.resetDefaults": "jd.d.H",
}

# The 16 symbols that were missing on the Muse spec before the overlay (HANDOFF §7).
MISSING_BEFORE = {
    "CaptureParams.refreshEffectEntry", "SoftLight.typesForMode", "FeaturePresenter.modeName",
    "Zoom.fadeLabels", "ZoomBase.fadeLabels", "FilterMenuHolder.menu", "FilterMenuHolder.title",
    "FilterPresenter.palette", "FilterPresenter.styleMode", "FilterPresenter.styleTarget",
    "FilterPresenter.paletteList", "FilterPresenter.storeStyle", "FilterPresenter.styleCurrent",
    "FilterPresenter.clampStyle", "FilterPresenter.styleFilter", "FilterPresenter.syncPalette",
}

CAMERA_KEYS = 315  # 309 in the Muse base + the three anchor symbols + the still writer + flash reset
GALLERY_KEYS = 31


def build():
    """Muse's spec with the camera overlay applied; gallery untouched."""
    spec = json.load(open(MUSE, encoding="utf-8"))
    camera = spec["camera"]
    for key, definition in PATCH.items():
        camera[key] = definition
    return spec


def render(spec):
    """The asset text, byte-identical to the Muse file apart from the overlaid keys."""
    return json.dumps(spec, ensure_ascii=False, indent=1) + "\n"


def label(hit):
    """Symbol target as "class.member" (class only for a class symbol)."""
    if isinstance(hit, dict):
        return hit["class"][1:-1].replace("/", ".") + ("." + hit["name"] if "name" in hit else "")
    raise TypeError(hit)


def replay(spec, section="camera", tag=None):
    """Resolved / missing buckets for one section, with the same rules as replay_lafa.py."""
    import spec_eval

    tag = tag or ("lafa_cam" if section == "camera" else "lafa_gal")
    results = spec_eval.Replay(tag, spec[section]).run()
    resolved, multi, missing = {}, {}, {}
    for sid, hits in results.items():
        if isinstance(hits, str):
            missing[sid] = hits
        elif spec[section][sid].get("multi"):
            (multi if hits else missing)[sid] = hits
        elif len(hits) == 1:
            resolved[sid] = hits[0]
        else:
            missing[sid] = hits
    return resolved, multi, missing


def verify(spec, quiet=False):
    """The four offline checks; returns the number of failures."""
    failures = []
    report = print if not quiet else (lambda *a, **k: None)

    def check(ok, message):
        report(("  ok   " if ok else "  FAIL ") + message)
        if not ok:
            failures.append(message)

    report(f"== keys: camera {len(spec['camera'])}, gallery {len(spec['gallery'])}")
    check(len(spec["camera"]) == CAMERA_KEYS, f"camera has {CAMERA_KEYS} symbols")
    check(len(spec["gallery"]) == GALLERY_KEYS, f"gallery has {GALLERY_KEYS} symbols")

    base = json.load(open(MUSE, encoding="utf-8"))
    base_resolved, _, base_missing = replay(base)
    report(f"== Muse base: {len(base_resolved)} resolved, {len(base_missing)} missing")
    check(set(base_missing) == MISSING_BEFORE,
          f"the Muse base misses exactly the {len(MISSING_BEFORE)} documented symbols")

    resolved, multi, missing = replay(spec)
    report(f"== lafa: {len(resolved)} resolved, {len(multi)} multi, {len(missing)} missing")
    check(not missing, "no symbol is missing" + ("" if not missing else ": " + ", ".join(sorted(missing))))
    lost = sorted(set(base_resolved) - set(resolved))
    check(not lost, "every symbol resolved on the Muse base still resolves" + ("" if not lost else ": " + ", ".join(lost)))

    wrong = []
    for sid, want in EXPECT.items():
        if sid not in spec["camera"]:
            wrong.append(f"{sid}: absent from the spec")
            continue
        got = [label(h) for h in (multi.get(sid) or [resolved[sid]] if sid in multi or sid in resolved else [])]
        want_list = want if isinstance(want, list) else [want]
        if sorted(got) != sorted(want_list):
            wrong.append(f"{sid}: {got} != {want_list}")
    check(not wrong, f"all {len(EXPECT)} patched symbols land on the intended members"
                     + ("" if not wrong else ": " + "; ".join(wrong)))

    gallery_resolved, _, gallery_missing = replay(spec, "gallery")
    check(not gallery_missing, f"gallery still resolves all {len(gallery_resolved)} symbols")

    report(f"== {len(PATCH)} patches, {len(failures)} failure(s)")
    return len(failures)


def diff():
    base = json.load(open(MUSE, encoding="utf-8"))["camera"]
    for key, definition in PATCH.items():
        old = base.get(key)
        print(f"\n### {key}")
        print("  old:", json.dumps(old, ensure_ascii=False) if old else "(new symbol)")
        print("  new:", json.dumps(definition, ensure_ascii=False))


def main():
    if "--diff" in sys.argv:
        diff()
        return 0
    spec = build()
    text = render(spec)
    if "--write" in sys.argv:
        with open(ASSET, "w", encoding="utf-8") as out:
            out.write(text)
        print(f"wrote {os.path.relpath(ASSET, ROOT)} ({len(text)} bytes)")
    if "--check" in sys.argv:
        on_disk = open(ASSET, encoding="utf-8").read()
        if on_disk != text:
            print("FAIL the asset on disk differs from the built spec; run --write")
            return 1
        print("  ok   the asset on disk is the built spec")
    return 1 if verify(spec) else 0


if __name__ == "__main__":
    sys.exit(main())
