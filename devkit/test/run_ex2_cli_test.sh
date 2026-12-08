#!/usr/bin/env bash
# ทดสอบสคริปต์ `ex2` ที่ OAKHEN สร้าง: เขียนออกมา → bash -n → รันทุกคำสั่งย่อยกับเซิร์ฟเวอร์จำลอง 127.0.0.1:18088 (py -I) แล้วเช็ค endpoint/พารามิเตอร์
#   bash devkit/test/run_ex2_cli_test.sh
set -e
R="${REPO:-$(cd "$(dirname "$0")/../.." && pwd)}"
J="${JDK_BIN:-$R/_build/toolchain/jdk-17.0.20.1+1/bin}"
JAVAC="$J/javac"; JAVA="$J/java"
[ -x "$J/javac.exe" ] && JAVAC="$J/javac.exe" && JAVA="$J/java.exe"
W="$R/_build/test-ex2-cli"; rm -rf "$W"; mkdir -p "$W/classes"
S="$R/devkit/src/com/oakhen/ex2dev"
"$JAVAC" -encoding UTF-8 -d "$(cygpath -w "$W/classes" 2>/dev/null || echo "$W/classes")" "$S/ClaudeCodeText.java" "$R/devkit/test/com/oakhen/ex2dev/DumpEx2.java"
"$JAVA" -Dfile.encoding=UTF-8 -cp "$(cygpath -w "$W/classes" 2>/dev/null || echo "$W/classes")" com.oakhen.ex2dev.DumpEx2 "$(cygpath -w "$W" 2>/dev/null || echo "$W")"
bash -n "$W/ex2" && echo "ok   bash -n ex2"
head -c 60 "$W/CLAUDE.md" | head -1
PY=py; command -v py >/dev/null || PY=python3
# python เรียก bash ต้องเป็น Git Bash (ไม่ใช่ WSL bash ใน System32) · path ส่งแบบ Windows (cygpath -m) ถ้ามี
if command -v cygpath >/dev/null; then BASHX="$(cygpath -m "$(command -v bash)")"; WS="$(cygpath -m "$W")"; else BASHX="$(command -v bash)"; WS="$W"; fi
EX2_TEST_BASH="$BASHX" "$PY" -X utf8 -I "$R/devkit/test/ex2_cli_test.py" "$WS/ex2" "$WS"
