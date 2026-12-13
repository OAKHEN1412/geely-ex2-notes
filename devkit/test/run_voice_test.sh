#!/usr/bin/env bash
# ทดสอบ VoiceParse (Java ล้วน) บนคอม — ไม่ต้องมีรถ · (ผู้ช่วยแบบ VoiceIntent ของอีกชุด: run_voice_intent_test.sh)
set -e
R="${REPO:-$(cd "$(dirname "$0")/../.." && pwd)}"
J="${JDK_BIN:-$R/_build/toolchain/jdk-17.0.20.1+1/bin}"
W="$R/_build/test-voice"; rm -rf "$W"; mkdir -p "$W"
"$J/javac.exe" -encoding UTF-8 --release 8 -d "$W" "$R/devkit/src/com/oakhen/ex2dev/VoiceParse.java" "$R/devkit/src/com/oakhen/ex2dev/VoiceIntent.java" "$R/devkit/src/com/oakhen/ex2dev/AppName.java" "$R/devkit/test/com/oakhen/ex2dev/VoiceParseTest.java"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$W" com.oakhen.ex2dev.VoiceParseTest
