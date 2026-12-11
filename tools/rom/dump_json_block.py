import json, sys, re
path, needle = sys.argv[1], sys.argv[2]
s = open(path, "rb").read().rstrip(b"\x00").decode("utf8", "replace")
# strip // comments outside strings (config files allow them)
out = []
i = 0
in_str = False
while i < len(s):
    c = s[i]
    if c == '"' and (i == 0 or s[i-1] != "\\"):
        in_str = not in_str
    if not in_str and c == "/" and i + 1 < len(s) and s[i+1] == "/":
        while i < len(s) and s[i] != "\n":
            i += 1
        continue
    out.append(c)
    i += 1
txt = "".join(out)
d = json.loads(txt)
def walk(o, path=""):
    if isinstance(o, dict):
        if o.get("mode") == needle or o.get("mode_name") == needle:
            print(json.dumps(o, ensure_ascii=False, indent=1)[:6000])
            return True
        for k, v in o.items():
            if walk(v, path + "/" + k):
                return True
    elif isinstance(o, list):
        for v in o:
            if walk(v, path):
                return True
    return False
walk(d)
