#!/usr/bin/env bash
# ทดสอบ ChargeDetect (Java ล้วน) บนคอม — ไม่ต้องมีรถ/เครื่องจำลอง · ไฟล์ build ไว้ใน temp ไม่แตะ repo
set -e
D="$(cd "$(dirname "$0")/.." && pwd)"
J="/c/Users/Pishe/Desktop/geely-ex2-notes/_build/toolchain/jdk-17.0.20.1+1/bin"
W="$(mktemp -d)"
"$J/javac.exe" -encoding UTF-8 -d "$W" "$D/src/com/oakhen/ex2dev/ChargeDetect.java" "$D/src/com/oakhen/ex2dev/TripState.java" "$D/test/com/oakhen/ex2dev/ChargeDetectTest.java"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$W" com.oakhen.ex2dev.ChargeDetectTest
rm -rf "$W"
