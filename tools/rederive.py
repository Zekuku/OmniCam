"""List candidate members of a resolved class that match a spec signature (name removed)."""
import os, sys, json, re
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
os.environ.setdefault('SYMBOLS_WORK', os.path.join(ROOT, 'symbols_work'))
sys.path.insert(0, os.path.join(ROOT, 'OmniCam-Muse', 'tools', 'symbols'))
import dx, spec_eval

spec = json.load(open(os.path.join(ROOT, 'OmniCam-Muse/app/src/main/assets/symbols.json'), encoding='utf-8'))
tag = sys.argv[1] if len(sys.argv) > 1 else 'lafa_cam'
app = 'camera' if tag.endswith('cam') else 'gallery'
C = dx.load(tag)

def resolve_class(ref):
    if ref.startswith('@'):
        h = spec_eval.Replay(tag, spec[app]).run().get(ref[1:])
        return h[0]['class'] if isinstance(h, list) and len(h) == 1 else None
    return dx.D(ref)

def proto(params, ret):
    return '(' + ''.join(dx.D(p) if not p.startswith('L') and p not in PRIM else PRIM.get(p, p) for p in params) + ')' + PRIM.get(ret, ret)

PRIM = {'int':'I','boolean':'Z','float':'F','long':'J','double':'D','void':'V','byte':'B','char':'C','short':'S','java.lang.String':'Ljava/lang/String;'}

for sid in sys.argv[2:]:
    s = spec[app][sid]
    cls = resolve_class(s['in'])
    print(f'\n### {sid}  class={dx.J(cls) if cls else "?"}')
    if not cls or cls not in C: 
        print('  class not found'); continue
    want = proto(s.get('params', []), s.get('ret', 'V')) if s['kind'] == 'method' else None
    for m in C[cls]['methods']:
        ok = True
        if want:
            got = m['type']
            if got != want: ok = False
        if ok:
            strs = [x[:60] for x in m.get('strings', [])][:4]
            calls = [f'{dx.J(o)}.{n}'[:70] for o, n, p in m.get('calls', [])][:3]
            print(f"  {m['name']:<4} {m['type']:<28} strings={strs} calls={calls}")
