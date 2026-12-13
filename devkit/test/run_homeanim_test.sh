#!/usr/bin/env bash
# ทดสอบ HomeAnim (logic ล้วน) บนคอม — คอมไพล์โดยใส่ android28.jar ใน classpath (HomeAnim มีตัวช่วยฝั่ง android) รันโดยใส่ android28.jar เป็นแค่ stub ให้ verifier โหลด class ได้ (ฟังก์ชันที่เทสไม่เรียก android จริง) · build ไว้ใน temp
set -e
D="$(cd "$(dirname "$0")/.." && pwd)"
T="/c/Users/Pishe/Desktop/geely-ex2-notes/_build/toolchain"
J="$T/jdk-17.0.20.1+1/bin"
W="$(mktemp -d)"
"$J/javac.exe" -encoding UTF-8 --release 8 -cp "$(cygpath -w $T/android28.jar)" -d "$W" \
  "$D/src/com/oakhen/ex2dev/HomeAnim.java" "$D/test/com/oakhen/ex2dev/HomeAnimTest.java"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$(cygpath -w "$W");$(cygpath -w $T/android28.jar)" com.oakhen.ex2dev.HomeAnimTest
rm -rf "$W"
