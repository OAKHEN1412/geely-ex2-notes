#!/usr/bin/env python3
"""build_emu_app.py <in.apk> <out-unsigned.apk> <dex>...
Copy an APK and append the given dex files as classes<N+1>.dex ... (N = highest classesN.dex already inside).
Old signature files are dropped; every other entry keeps its bytes and its stored/deflated mode."""
import re, sys, zipfile
src, dst, extra = sys.argv[1], sys.argv[2], sys.argv[3:]
zin = zipfile.ZipFile(src)
top = 1
for n in zin.namelist():
    m = re.fullmatch(r'classes(\d*)\.dex', n)
    if m: top = max(top, int(m.group(1) or 1))
with zipfile.ZipFile(dst, 'w') as zout:
    for info in zin.infolist():
        if re.match(r'META-INF/[^/]+\.(SF|RSA|DSA|EC|MF)$', info.filename, re.I): continue
        zi = zipfile.ZipInfo(info.filename, info.date_time)
        zi.compress_type = info.compress_type; zi.external_attr = info.external_attr
        zout.writestr(zi, zin.read(info.filename), compress_type=info.compress_type)
    for i, d in enumerate(extra, 1):
        name = 'classes%d.dex' % (top + i)
        zout.write(d, name, compress_type=zipfile.ZIP_DEFLATED)
        print('    + %s  <- %s' % (name, d))
