#!/usr/bin/env bash
# ทดสอบ EnergyTail (Java ล้วน) บนคอม · build ลง temp ไม่แตะ repo
set -e
D="$(cd "$(dirname "$0")/.." && pwd)"
J="/c/Users/Pishe/Desktop/geely-ex2-notes/_build/toolchain/jdk-17.0.20.1+1/bin"
W="$(mktemp -d)"
"$J/javac.exe" -encoding UTF-8 --release 8 -d "$(cygpath -w "$W")" "$D/src/com/oakhen/ex2dev/EnergyMath.java" "$D/src/com/oakhen/ex2dev/EnergyTail.java" "$D/test/com/oakhen/ex2dev/EnergyTailTest.java"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$(cygpath -w "$W")" com.oakhen.ex2dev.EnergyTailTest
rm -rf "$W"
