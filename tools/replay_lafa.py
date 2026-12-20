"""Replay a symbol spec against the lafa (RMX5200) camera/gallery indexes.

  python3 tools/replay_lafa.py               replay the spec the app ships (lafa-port assets)
  python3 tools/replay_lafa.py --muse        replay the pristine Muse spec against the 7.006.120 index
  python3 tools/replay_lafa.py --spec PATH   replay any spec file
  python3 tools/replay_lafa.py --quiet       only the summary lines

The camera index defaults to lafa_cam_424 (camera 7.006.424, the build the phone runs). Set
OMNICAM_CAM_TAG=lafa_cam to replay the historical 7.006.120 index; --muse always uses the old one.

The result is written to symbols_work/replay_lafa.json together with the spec it came from, so the
snapshot always says what was replayed.
"""
import os
import sys
import json

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
os.environ.setdefault("SYMBOLS_WORK", os.path.join(ROOT, "symbols_work"))
BASE = os.path.join(ROOT, "OmniCam-Muse")
SHIPPED = os.path.join(ROOT, "lafa-port", "app", "src", "main", "assets", "symbols.json")
MUSE = os.path.join(BASE, "app", "src", "main", "assets", "symbols.json")
sys.path.insert(0, os.path.join(BASE, "tools", "symbols"))
import spec_eval  # noqa: E402


def spec_path(argv):
    if "--muse" in argv:
        return MUSE
    if "--spec" in argv:
        return os.path.abspath(argv[argv.index("--spec") + 1])
    return SHIPPED


def main():
    argv = sys.argv[1:]
    path = spec_path(argv)
    quiet = "--quiet" in argv
    spec = json.load(open(path, encoding="utf-8"))
    print(f"spec: {os.path.relpath(path, ROOT)}")
    out = {"spec": os.path.relpath(path, ROOT)}
    muse = "--muse" in argv
    cam_tag = "lafa_cam" if muse else os.environ.get("OMNICAM_CAM_TAG", "lafa_cam_424")
    for app, tag in (("camera", cam_tag), ("gallery", "lafa_gal")):
        res = spec_eval.Replay(tag, spec[app]).run()
        ok, multi, miss = [], [], []
        for sid, h in res.items():
            if isinstance(h, list):
                if spec[app][sid].get("multi"):
                    (multi if h else miss).append(sid)
                elif len(h) == 1:
                    ok.append(sid)
                else:
                    miss.append(sid)
            else:
                miss.append(sid)
        print(f"{app}: total={len(res)} ok={len(ok)} multi={len(multi)} miss={len(miss)}")
        out[app] = {
            "ok": ok,
            "multi": multi,
            "miss": miss,
            "detail": {
                k: (v if isinstance(v, str) else [spec_eval.label(x) for x in v])
                for k, v in res.items()
                if k in miss
            },
        }
        if not quiet:
            print(f"\n-- {app} misses --")
            for sid in miss[:60]:
                d = out[app]["detail"][sid]
                print(f"  {sid:34s} {d if isinstance(d, str) else (', '.join(d) if d else 'no hit')}")
            if not miss:
                print("  (none)")
    json.dump(out, open(os.path.join(ROOT, "symbols_work", "replay_lafa.json"), "w"),
              ensure_ascii=False, indent=1)
    return 1 if out["camera"]["miss"] or out["gallery"]["miss"] else 0


if __name__ == "__main__":
    sys.exit(main())
