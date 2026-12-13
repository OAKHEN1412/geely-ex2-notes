#!/usr/bin/env bash
# ทดสอบ TripSummary (Java ล้วน) บนคอม · build ลง temp ไม่แตะ repo
set -e
D="$(cd "$(dirname "$0")/.." && pwd)"
J="/c/Users/Pishe/Desktop/geely-ex2-notes/_build/toolchain/jdk-17.0.20.1+1/bin"
W="$(mktemp -d)"
"$J/javac.exe" -encoding UTF-8 --release 8 -d "$(cygpath -w "$W")" "$D/src/com/oakhen/ex2dev/TripSummary.java" "$D/src/com/oakhen/ex2dev/TripState.java" "$D/test/com/oakhen/ex2dev/TripSummaryTest.java"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$(cygpath -w "$W")" com.oakhen.ex2dev.TripSummaryTest
rm -rf "$W"
