#!/usr/bin/env bash
# ทดสอบ AotKeeper.decide/due/parseResult (Java ล้วน) บนคอม — ไม่ต้องมีรถ/เครื่องจำลอง
#   ใช้: [REPO=...] [TOOLCHAIN=.../_build/toolchain] bash devkit/test/run_aot_test.sh
#   REPO = รากของ repo ที่จะทดสอบ (ค่าเริ่ม = โฟลเดอร์ที่สคริปต์นี้อยู่) · ผลลัพธ์ build ลง temp ไม่ลง repo
set -e
REPO="${REPO:-$(cd "$(dirname "$0")/../.." && pwd)}"
TC="${TOOLCHAIN:-/c/Users/Pishe/Desktop/geely-ex2-notes/_build/toolchain}"
J="$TC/jdk-17.0.20.1+1/bin"
AJ="$(cygpath -w "${ANDROID_JAR:-$TC/android28.jar}")"
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
SRC="$REPO/devkit/src"
# AotKeeper อ้าง Prefs/RootAdb/ReverseWatch/TermuxRun → ให้ javac หาจาก sourcepath, android28.jar เป็น classpath (decide ไม่แตะ Android)
"$J/javac.exe" -encoding UTF-8 -proc:none -nowarn -cp "$AJ" -sourcepath "$(cygpath -w "$SRC")" -d "$(cygpath -w "$W")" \
  "$(cygpath -w "$SRC/com/oakhen/ex2dev/AotKeeper.java")" "$(cygpath -w "$REPO/devkit/test/com/oakhen/ex2dev/AotKeeperTest.java")" 2>&1 | grep -v '^Note:' || true
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$(cygpath -w "$W");$AJ" com.oakhen.ex2dev.AotKeeperTest
