# gen_ccdjs.py — devkit/data/termux/ccd.js → devkit/src/com/oakhen/ex2dev/CcdJs.java (Java string constant)
#   py tools/gen_ccdjs.py   (run after editing ccd.js; the build does not do it for you)
import pathlib
R = pathlib.Path(__file__).resolve().parent.parent
js = (R / 'devkit/data/termux/ccd.js').read_text(encoding='utf-8')
def q(line):
    return '"' + line.replace('\\', '\\\\').replace('"', '\\"') + '\\n"'
lines = js.split('\n')
if lines and lines[-1] == '': lines = lines[:-1]
body = '\n            + '.join(q(l) for l in lines)
out = ('package com.oakhen.ex2dev;\n\n'
       '/** สร้างอัตโนมัติจาก devkit/data/termux/ccd.js ด้วย tools/gen_ccdjs.py — ห้ามแก้ตรงนี้ */\n'
       'final class CcdJs {\n    private CcdJs() {}\n\n    static final String JS =\n            ' + body + ';\n}\n')
(R / 'devkit/src/com/oakhen/ex2dev/CcdJs.java').write_text(out, encoding='utf-8', newline='\n')
print('CcdJs.java', len(js), 'chars')
