#!/usr/bin/env python3
"""Dump camera_unit_feature_config.protobuf to text: mode -> feature list."""
import sys
sys.path.insert(0, "/home/zeku/DSHWorkspace/OmniCam/tools")
import feature_config as fc

def pool_str(pool, i):
    return pool[i] if 0 <= i < len(pool) else f"<bad {i}>"

def dump(path, only=None):
    d = fc.load(path)
    pool = d["pool"]
    print(f"# {path}\n# version={d['version']} pool={len(pool)}")
    modes = fc.map_entries(d["f2"]) if d["f2"] else []
    print(f"# modes({len(modes)}): " + ", ".join(str(k) for k, _ in modes))
    for mode, mv in modes:
        if only and mode != only: continue
        mode = mode.decode() if isinstance(mode, bytes) else str(mode)
        print(f"\n## {mode}")
        types = fc.map_entries(mv) if mv else []
        for ct, tv in types:
            print(f"  camera_type={ct}: {len(fc.parse(tv))} features")
            for f in fc.parse(tv):
                if f["fn"] != 1: continue
                sub = fc.parse(f["val"])
                g = {}
                for s in sub:
                    g[s["fn"]] = fc.varint_value(s) if s["wt"] == 0 else s["val"]
                name = pool_str(pool, g.get(1, -1))
                key = pool_str(pool, g.get(2, -1))
                rng = pool_str(pool, g.get(3, -1))
                dflt = pool_str(pool, g.get(4, -1))
                et = pool_str(pool, g.get(5, -1))
                vt = pool_str(pool, g.get(6, -1))
                print(f"    {name} | key={key} | range={rng} | default={dflt} | entry={et} | type={vt}")

if __name__ == "__main__":
    only = sys.argv[2] if len(sys.argv) > 2 else None
    dump(sys.argv[1], only)
