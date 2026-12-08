#!/usr/bin/env bash
# ทดสอบ EvLive (แผนที่ตู้ชาร์จสด) บนคอม: แปลงข้อมูล EA / KML / supercharge / dedup / คีย์ + (ถ้าใส่ --live) ยิง EA จริงครั้งเดียว
#   bash devkit/test/run_evmap_test.sh          # ออฟไลน์ล้วน
#   bash devkit/test/run_evmap_test.sh --live   # + ดึงจริงกรอบกรุงเทพ 13.6–13.9N 100.4–100.7E แล้วพิมพ์จำนวนตามสถานะ
set -e
R="/c/Users/Pishe/Desktop/geely-ex2-notes"
J="$R/_build/toolchain/jdk-17.0.20.1+1/bin"
TC="$R/_build/toolchain"
W="$R/_build/test-evmap"; rm -rf "$W"; mkdir -p "$W"
JSON="$TC/json-20231013.jar"   # org.json (บนจอใช้ของ Android) — โหลดครั้งเดียว
[ -s "$JSON" ] || curl -sL https://repo1.maven.org/maven2/org/json/json/20231013/json-20231013.jar -o "$JSON"
# android28.jar ใช้ตอนคอมไพล์อย่างเดียว (EvLive.json(Context) อ้าง android.content.Context) — ตอนรันไม่ต้องมี
"$J/javac.exe" -encoding UTF-8 -cp "$(cygpath -w "$JSON");$(cygpath -w "$TC/android28.jar")" -d "$W" \
  "$R/devkit/src/com/oakhen/ex2dev/EvLive.java" "$R/devkit/src/com/oakhen/ex2dev/NavHelper.java" "$R/devkit/src/com/oakhen/ex2dev/ChargerDb.java" \
  "$R/devkit/test/com/oakhen/ex2dev/EvLiveTest.java"
"$J/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$(cygpath -w "$W");$(cygpath -w "$JSON")" \
  com.oakhen.ex2dev.EvLiveTest "$(cygpath -w "$R/devkit/test/data")" "$@"
