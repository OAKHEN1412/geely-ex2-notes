#!/usr/bin/env bash
# ทดสอบ EnergyMath (Java ล้วน) บนคอม — ไม่ต้องมีรถ
set -e
D="$(cd "$(dirname "$0")/.." && pwd)"   # devkit/
J="/c/Users/Pishe/Desktop/geely-ex2-notes/_build/toolchain/jdk-17.0.20.1+1/bin"
W="$D/../_build/test-energy"; rm -rf "$W"; mkdir -p "$W"
"$J/javac.exe" -encoding UTF-8 --release 8 -d "$W" "$D/src/com/oakhen/ex2dev/EnergyMath.java" "$D/test/com/oakhen/ex2dev/EnergyMathTest.java"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$W" com.oakhen.ex2dev.EnergyMathTest
