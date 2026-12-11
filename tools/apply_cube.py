"""Apply a .cube LUT to an image (trilinear), for validating camera-side LUT application."""
import sys
from PIL import Image

def parse_cube(path):
    n=None; vals=[]
    for line in open(path, errors='ignore'):
        s=line.strip()
        if not s or s.startswith('#') or s.startswith('TITLE'): continue
        if s.upper().startswith('LUT_3D_SIZE'): n=int(s.split()[-1]); continue
        if s.upper().startswith(('DOMAIN_MIN','DOMAIN_MAX')): continue
        p=s.split()
        if len(p)==3: vals.append(tuple(float(x) for x in p))
    return n, vals

def apply(img, n, vals):
    img=img.convert('RGB')
    px=img.load(); w,h=img.size
    def at(r,g,b): return vals[((b*n+g)*n+r)]
    for y in range(h):
        for x in range(w):
            r,g,b=px[x,y]
            fr=r/255*(n-1); fg=g/255*(n-1); fb=b/255*(n-1)
            r0=min(int(fr),n-2); g0=min(int(fg),n-2); b0=min(int(fb),n-2)
            tr=fr-r0; tg=fg-g0; tb=fb-b0
            def mix(a,c,t): return tuple(a[i]+(c[i]-a[i])*t for i in range(3))
            c00=mix(at(r0,g0,b0),at(r0+1,g0,b0),tr)
            c10=mix(at(r0,g0+1,b0),at(r0+1,g0+1,b0),tr)
            c01=mix(at(r0,g0,b0+1),at(r0+1,g0,b0+1),tr)
            c11=mix(at(r0,g0+1,b0+1),at(r0+1,g0+1,b0+1),tr)
            c0=mix(c00,c10,tg); c1=mix(c01,c11,tg)
            out=mix(c0,c1,tb)
            px[x,y]=tuple(max(0,min(255,int(v*255+0.5))) for v in out)
    return img

if __name__=='__main__':
    src, cube, dst = sys.argv[1], sys.argv[2], sys.argv[3]
    n, vals = parse_cube(cube)
    im=Image.open(src)
    im.thumbnail((1000,1000))
    apply(im, n, vals).save(dst)
    print('wrote', dst, 'from', src, 'cube', n)
