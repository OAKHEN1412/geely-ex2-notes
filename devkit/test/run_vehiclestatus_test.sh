#!/usr/bin/env bash
# ทดสอบ VehicleStatus (logic ล้วน) บนคอม — คอมไพล์โดยใส่ android28.jar ใน classpath (sourcepath ดึง TripLog ที่มี lambda) แต่รันโดยไม่มี android · build ไว้ใน temp
set -e
D="$(cd "$(dirname "$0")/.." && pwd)"
T="/c/Users/Pishe/Desktop/geely-ex2-notes/_build/toolchain"
J="$T/jdk-17.0.20.1+1/bin"
W="$(mktemp -d)"
# WebDashPage ถูกสร้างตอน build จริง — ใส่ตัวแทนว่างเพื่อให้ sourcepath คอมไพล์ผ่าน (ไม่ได้ใช้ในเทส)
mkdir -p "$W/gen" && echo "package com.oakhen.ex2dev; final class WebDashPage { static final String HTML = \"\"; }" > "$W/gen/WebDashPage.java"
"$J/javac.exe" -encoding UTF-8 -cp "$(cygpath -w $T/android28.jar)" -sourcepath "$(cygpath -w $D/src)" -d "$W" \
  "$W/gen/WebDashPage.java" \
  "$D/src/com/oakhen/ex2dev/VehicleStatus.java" "$D/src/com/oakhen/ex2dev/CarStatusView.java" "$D/src/com/oakhen/ex2dev/StatusChips.java" "$D/test/com/oakhen/ex2dev/VehicleStatusTest.java"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$W" com.oakhen.ex2dev.VehicleStatusTest
rm -rf "$W"
