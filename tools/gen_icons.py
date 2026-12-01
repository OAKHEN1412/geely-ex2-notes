"""Lucide SVG (lucide-static 0.460.0, ISC) -> devkit/src/com/oakhen/ex2dev/LucideIcons.java
แปลงทุกรูปทรง (path/circle/rect/line/polyline/polygon/ellipse) เป็น path data ชุดเดียว
ใช้: py tools/gen_icons.py <โฟลเดอร์ svg> <ไฟล์ java>"""
import os, re, sys, xml.etree.ElementTree as ET
src, out = sys.argv[1], sys.argv[2]
def f(v): return float(v)
def shape(el):
    t = el.tag.split('}')[-1]; a = el.attrib
    if t == 'path': return a['d']
    if t == 'line': return f"M{a['x1']} {a['y1']}L{a['x2']} {a['y2']}"
    if t in ('polyline', 'polygon'):
        pts = re.findall(r'-?[\d.]+', a['points']); ps = [f"{pts[i]} {pts[i+1]}" for i in range(0, len(pts), 2)]
        return 'M' + 'L'.join(ps) + ('Z' if t == 'polygon' else '')
    if t in ('circle', 'ellipse'):
        cx, cy = f(a['cx']), f(a['cy']); rx = f(a.get('r', a.get('rx'))); ry = f(a.get('r', a.get('ry')))
        return f"M{cx-rx} {cy}a{rx} {ry} 0 1 0 {2*rx} 0a{rx} {ry} 0 1 0 {-2*rx} 0Z"
    if t == 'rect':
        x, y, w, h = f(a.get('x', 0)), f(a.get('y', 0)), f(a['width']), f(a['height'])
        r = f(a.get('rx', a.get('ry', 0)))
        if r == 0: return f"M{x} {y}h{w}v{h}h{-w}Z"
        return (f"M{x+r} {y}h{w-2*r}a{r} {r} 0 0 1 {r} {r}v{h-2*r}a{r} {r} 0 0 1 {-r} {r}"
                f"h{-(w-2*r)}a{r} {r} 0 0 1 {-r} {-r}v{-(h-2*r)}a{r} {r} 0 0 1 {r} {-r}Z")
    return None
icons = {}
for fn in sorted(os.listdir(src)):
    if not fn.endswith('.svg'): continue
    root = ET.parse(os.path.join(src, fn)).getroot()
    ds = [d for d in (shape(e) for e in root.iter()) if d]
    icons[fn[:-4]] = ds
lines = ["package com.oakhen.ex2dev;", "",
         "/** ไอคอน Lucide (lucide-static 0.460.0, ISC license) — สร้างโดย tools/gen_icons.py ห้ามแก้มือ · viewBox 24, stroke 2 */",
         "final class LucideIcons {", "    private LucideIcons() {}", "    static String[] get(String n) {", "        switch (n) {"]
for k, ds in icons.items():
    lines.append('            case "%s": return new String[]{%s};' % (k, ", ".join('"%s"' % d for d in ds)))
lines += ["            default: return null;", "        }", "    }", "}", ""]
open(out, 'w', encoding='utf-8', newline='\n').write("\n".join(lines))
print(len(icons), "icons")
