import logging, sys, re
logging.disable(logging.CRITICAL)
from androguard.core.apk import APK

path, pat = sys.argv[1], sys.argv[2]
a = APK(path)
arsc = a.get_android_resources()
locs = arsc.get_resolved_strings()["com.oplus.camera"]
rx = re.compile(pat)
names = set()
for typ in ("string", "array"):
    for k in arsc.resource_keys.get("com.oplus.camera", {}).get(typ, []) if isinstance(arsc.resource_keys.get("com.oplus.camera", {}), dict) else []:
        names.add(k)
if not names:
    # fall back: try a curated list from the key pool
    import sys as _s
    names = set(x.strip() for x in open("/home/zeku/rom/retro_keys.txt"))
out = []
for name in sorted(names):
    if not rx.search(name):
        continue
    rid = arsc.get_res_id_by_key("com.oplus.camera", "string", name)
    if rid is None:
        rid = arsc.get_res_id_by_key("com.oplus.camera", "array", name)
    if rid is None:
        continue
    d = locs.get("DEFAULT", {}).get(rid)
    z = locs.get("zh-rCN", {}).get(rid)
    out.append((name, d, z))
for name, d, z in out:
    print("%s | DEFAULT=%r | zh=%r" % (name, d, z))
print("# total", len(out))
