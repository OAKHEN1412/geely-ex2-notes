#!/usr/bin/env bash
# ทดสอบ MapLinkParse (Java ล้วน ไม่ใช้เน็ต) บนคอม — ไม่ต้องมีรถ/เครื่องจำลอง · ไฟล์ build ไว้ใน temp ไม่แตะ repo
set -e
D="$(cd "$(dirname "$0")/.." && pwd)"
J="/c/Users/Pishe/Desktop/geely-ex2-notes/_build/toolchain/jdk-17.0.20.1+1/bin"
W="$(mktemp -d)"
"$J/javac.exe" -encoding UTF-8 -d "$(cygpath -w "$W")" "$(cygpath -w "$D/src/com/oakhen/ex2dev/MapLinkParse.java")" "$(cygpath -w "$D/test/com/oakhen/ex2dev/MapLinkParseTest.java")"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$(cygpath -w "$W")" com.oakhen.ex2dev.MapLinkParseTest
rm -rf "$W"
