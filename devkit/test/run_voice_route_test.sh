#!/usr/bin/env bash
# ทดสอบ VoiceRoute (ตัดสินเส้นทางคำสั่งเสียง) + EvPick (เลือกตู้ชาร์จ) บนคอม — Java ล้วน ไม่ต้องมีรถ/เครื่องจำลอง
#   bash devkit/test/run_voice_route_test.sh
set -e
R="${REPO:-$(cd "$(dirname "$0")/../.." && pwd)}"
J="${JDK_BIN:-$R/_build/toolchain/jdk-17.0.20.1+1/bin}"
JSON="$R/_build/toolchain/json-20231013.jar"   # org.json (บนจอใช้ของ Android)
[ -s "$JSON" ] || curl -sL https://repo1.maven.org/maven2/org/json/json/20231013/json-20231013.jar -o "$JSON"
JAVAC="$J/javac"; JAVA="$J/java"
[ -x "$J/javac.exe" ] && JAVAC="$J/javac.exe" && JAVA="$J/java.exe"
W="$R/_build/test-voice-route"; rm -rf "$W"; mkdir -p "$W"
S="$R/devkit/src/com/oakhen/ex2dev"
"$JAVAC" -encoding UTF-8 -cp "$(cygpath -w "$JSON")" -d "$W" "$S/VoiceRoute.java" "$S/VoiceParse.java" "$S/VoiceIntent.java" "$S/EvPick.java" "$S/AppName.java" \
  "$R/devkit/test/com/oakhen/ex2dev/VoiceRouteTest.java"
"$JAVA" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$(cygpath -w "$W");$(cygpath -w "$JSON")" com.oakhen.ex2dev.VoiceRouteTest
