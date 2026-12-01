#!/usr/bin/env python3
"""gen_props.py - build the fake car's property table from the real car's `dumpsys car_service`.

  py -X utf8 gen_props.py            -> fakecar/assets/props.tsv

Sources inside dumps/dumpsys_car_service.txt:
  * "PropertyHalService / Properties available" : CarPropertyConfig{...}  (exactly what getPropertyList() returns: 1,737)
  * "**All properties**"                          : HAL names (+ HAL-only ids are ignored)
  * "**All Events"                                : last real value per property/zone  -> used as defaults
Output lines (TAB separated):
  P  id  type  access  changeMode  areaType  configArray|-  name|-  area:min:max,...|-
  V  id  area  value                 (value: int / float / true|false / s:text / b:1,2,3 / i:1,2 / l:1,2)
type: I=Integer F=Float B=Boolean S=String Y=byte[] AI=Integer[] AL=Long[] O=Object(mixed)
"""
import io, os, re, sys
HERE = os.path.dirname(os.path.abspath(__file__))
DUMP = os.path.join(HERE, '..', 'dumps', 'dumpsys_car_service.txt')
OUT = os.path.join(HERE, 'fakecar', 'assets', 'props.tsv')
TYPES = {'java.lang.Integer': 'I', 'java.lang.Float': 'F', 'java.lang.Boolean': 'B', 'java.lang.String': 'S',
         '[B': 'Y', '[Ljava.lang.Integer;': 'AI', '[Ljava.lang.Long;': 'AL', 'java.lang.Object': 'O'}

# Defaults in the RAW VHAL domain (what CarService really stores). The app-facing ids (0x15200505 A/C, 0x15400500 fan,
# 0x11400401 gear, 0x22010100 drive mode ...) are translated to these by the car's own adaptapi (see NOTES.md).
# Only where the dump's last event is not a useful "parked, HVAC running" state.   (prop, area) -> value
SEED = {
    (0x21401023, 0): '1',     # HVAC_AC_ON status: 1 = on, 2 = off (dump had 2: HVAC was off)  -> app reads A/C = true
    (0x2140101f, 0): '3',     # fan speed 1..7 (dump had 0: HVAC was off)
    (0x25401036, 1): '4',     # temperature raw = (degC - 17) * 2  -> 19.0 degC driver   (confirmed on the car: reads 19.0)
    (0x25401036, 4): '4',     #                                     -> 19.0 degC passenger
    (0x11600207, 0): '0.0',   # speed km/h
    (0x2140800f, 0): '1',     # GEAR_SELECTION raw 1 -> app sees CURRENT_GEAR 4 (P)
}

txt = io.open(DUMP, encoding='utf-8', errors='replace').read()
names = {}
for m in re.finditer(r'^Property:0x([0-9a-fA-F]+),Property name:([^,]*),', txt, re.M):
    names[int(m.group(1), 16)] = m.group(2).strip()

props = []
for m in re.finditer(r'CarPropertyConfig\{mPropertyId=(-?\d+), mAccess=(\d+), mAreaType=(\d+), mChangeMode=(\d+), '
                     r'mConfigArray=\[([^\]]*)\], mConfigString=([^,]*), mMaxSampleRate=([\d.]+), mMinSampleRate=([\d.]+), '
                     r'mSupportedAreas=\{(.*?)\}, mType=class ([^}]+)\}', txt):
    pid = int(m.group(1)) & 0xffffffff
    areas = []
    for a in re.finditer(r'(-?\d+)=(null|CarAreaConfig\{mMinValue=([^,]+), mMaxValue=([^}]+)\})', m.group(9)):
        areas.append((int(a.group(1)), a.group(3), a.group(4)))
    props.append(dict(id=pid, access=int(m.group(2)), areaType=int(m.group(3)), change=int(m.group(4)),
                      cfg=m.group(5).replace(' ', ''), type=TYPES[m.group(10).strip()], areas=areas))

vals = {}
for m in re.finditer(r'lastEvent:Property:0x([0-9a-fA-F]+),timestamp:\d+,zone:0x([0-9a-fA-F]+),floatValues: \[([^\]]*)\],'
                     r'int32Values: \[([^\]]*)\],int64Values: \[([^\]]*)\],bytes: \[([^\]]*)\],string: (.*)$', txt, re.M):
    vals[(int(m.group(1), 16), int(m.group(2), 16))] = dict(f=m.group(3).replace(' ', ''), i=m.group(4).replace(' ', ''),
                                                           l=m.group(5).replace(' ', ''), b=m.group(6).replace(' ', ''), s=m.group(7))

def default(p, area, amin):
    t = p['type']
    ev = vals.get((p['id'], area))
    if ev:
        if t == 'I' and ev['i']: return ev['i'].split(',')[0]
        if t == 'B' and ev['i']: return 'true' if ev['i'].split(',')[0] != '0' else 'false'
        if t == 'F' and ev['f']: return ev['f'].split(',')[0]
        if t == 'S': return 's:' + ev['s']
        if t == 'Y': return 'b:' + ev['b']
        if t == 'AI': return 'i:' + ev['i']
        if t == 'AL': return 'l:' + ev['l']
    if t == 'I': return amin if amin not in (None, 'null') and amin.lstrip('-').isdigit() else '0'
    if t == 'F': return '0.0'
    if t == 'B': return 'false'
    if t == 'S': return 's:'
    if t == 'Y': return 'b:'
    if t == 'AI': return 'i:'
    if t == 'AL': return 'l:'
    return '0'          # O (mixed) -> Integer 0

lines, nv = [], 0
for p in sorted(props, key=lambda p: p['id']):
    ar = ','.join('%x:%s:%s' % (a, mn if mn is not None else '', mx if mx is not None else '') for a, mn, mx in p['areas']) or '-'
    lines.append('P\t%08x\t%s\t%d\t%d\t%d\t%s\t%s\t%s' % (p['id'], p['type'], p['access'], p['change'], p['areaType'],
                                                       p['cfg'] or '-', names.get(p['id'], '-') or '-', ar))
    for a, mn, mx in (p['areas'] or [(0, None, None)]):
        v = SEED.get((p['id'], a), default(p, a, mn))
        lines.append('V\t%08x\t%x\t%s' % (p['id'], a, v)); nv += 1
os.makedirs(os.path.dirname(OUT), exist_ok=True)
io.open(OUT, 'w', encoding='utf-8', newline='\n').write('\n'.join(lines) + '\n')
ids = {p['id'] for p in props}
print('properties: %d  values: %d  from real events: %d  -> %s' % (len(props), nv, sum(1 for k in vals if k[0] in ids), OUT))
for (pid, a) in SEED:
    if pid not in ids: print('  !!! seed 0x%08x is not in the car list - ignored' % pid)
