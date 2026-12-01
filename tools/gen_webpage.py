"""dash.html -> WebDashPage.java (สตริงฝังใน dex · แบ่งชิ้นกันเกินขีด 64 KB ของค่าคงที่ Java)
ใช้: py tools/gen_webpage.py <dash.html> <out.java>"""
import json, sys
html = open(sys.argv[1], encoding="utf-8").read()
parts = [html[i:i + 4000] for i in range(0, len(html), 4000)]
lits = ",\n        ".join(json.dumps(p, ensure_ascii=True) for p in parts)
open(sys.argv[2], "w", encoding="utf-8").write(
    "package com.oakhen.ex2dev;\n\n/** สร้างอัตโนมัติจาก devkit/web/dash.html โดย tools/gen_webpage.py — ห้ามแก้มือ */\n"
    "final class WebDashPage {\n    static final String HTML = join(new String[] {\n        " + lits +
    "\n    });\n    private static String join(String[] p) { StringBuilder b = new StringBuilder(); for (String s : p) b.append(s); return b.toString(); }\n"
    "    private WebDashPage() {}\n}\n")
