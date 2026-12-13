#!/usr/bin/env bash
# deploy_car.sh — build EX2 BY OAKHEN แล้วลงจอรถ (ผ่าน Wi-Fi วงเดียวกัน หรือผ่าน Tailscale จากที่ไหนก็ได้)
#   ใช้:  bash tools/deploy_car.sh [ที่อยู่รถ]          ค่าเริ่ม = $EX2_CAR หรือ geely-ex2 (ชื่อในtailnet)
#         bash tools/deploy_car.sh 100.x.y.z            IP Tailscale ของรถ
#         bash tools/deploy_car.sh 192.168.0.246        IP ใน Wi-Fi T-Box (Wifi-ex2)
#   ตัวเลือก: NOBUILD=1 = ไม่ build ใหม่ ใช้ _signed-apk เดิม
# ทาง Tailscale: tailscaled บนรถ (Termux, userspace) ส่งต่อ tailnet:5555 → 127.0.0.1:5555 = adbd ของรถ
#   ต้องเป็นเครื่องที่ adb key ได้รับอนุญาตบนรถแล้ว (โน้ตบุ๊กเครื่องนี้) · จอรถต้องยังไม่ดับสนิท + มีเน็ต
set -e
R="$(cd "$(dirname "$0")/.." && pwd)"
T="$R/_build/toolchain"
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
HOST="${1:-${EX2_CAR:-geely-ex2}}"
DEV="$HOST:5555"

if [ -z "$NOBUILD" ]; then
  echo ">>> build"
  JAVAC="$T/jdk-17.0.20.1+1/bin/javac.exe" R8="$T/r8.jar" ANDROID_JAR="$T/android28.jar" bash "$R/devkit/build_harness.sh" | grep -E '!!!|เสร็จ'
  JAVA="$T/jdk-17.0.20.1+1/bin/java.exe" bash "$R/tools/build_oakhen.sh" | grep -E 'MATCH|!!!'
fi
APK="$R/_signed-apk/EX2-BY-OAKHEN.apk"
[ -s "$APK" ] || { echo "!!! ไม่มี $APK"; exit 1; }

echo ">>> ต่อรถ $DEV"
"$ADB" connect "$DEV" | tail -1
"$ADB" -s "$DEV" get-state >/dev/null 2>&1 || { echo "!!! ต่อรถไม่ได้ (จอดับสนิท / ไม่มีเน็ต / tailscaled บนรถไม่รัน?)"; exit 1; }
echo "    รถ: $("$ADB" -s "$DEV" shell 'uptime | cut -c1-30' | tr -d '\r')"

# ลงแอป = แอปบนรถรีสตาร์ท (เว็บ/BLE/ปุ่มลอยหายไปชั่วครู่ คำสั่งจากมือถือค้าง) → ห้ามตอนรถวิ่ง/อยู่เกียร์ D,R · FORCE=1 = ข้าม
if [ -z "$FORCE" ]; then
  TOKL=$(MSYS_NO_PATHCONV=1 "$ADB" -s "$DEV" shell cat /data/data/com.geely.ex2.tools/shared_prefs/ex2dev.xml 2>/dev/null \
         | tr -d '\r' | sed -n 's/.*name="web_dash_local_token">\([0-9a-f]*\)<.*/\1/p')
  "$ADB" -s "$DEV" forward tcp:18099 tcp:8088 >/dev/null 2>&1 || true
  LIVE=$(curl -s -m 8 -H "x-token: $TOKL" http://127.0.0.1:18099/api/live 2>/dev/null || true)
  SPD=$(echo "$LIVE" | sed -n 's/.*"speed":\([0-9.]*\).*/\1/p'); GEAR=$(echo "$LIVE" | sed -n 's/.*"gear":\([0-9]*\).*/\1/p')
  # fail-closed (Fable M8): ต้องอ่านได้ว่า "จอด P ความเร็ว < 1" เท่านั้น · อ่านไม่ได้ (แอปล่ม/ต่อไม่ได้) → ไม่ลง ต้อง FORCE=1
  if [ -z "$SPD" ] || [ "$GEAR" != "4" ] || awk "BEGIN{exit !($SPD >= 1)}"; then
    echo "!!! ไม่ได้ยืนยันว่าจอด P (speed=${SPD:-?} gear=${GEAR:-?}) — ไม่ลงแอปตอนนี้ (ลงแอป = แอปรีสตาร์ท)"
    echo "    ถ้าแน่ใจว่ารถจอดอยู่ (เช่น แอปล่มจนอ่านค่าไม่ได้): FORCE=1 bash tools/deploy_car.sh ..."
    exit 2
  fi
fi

echo ">>> ลงแอป ($(du -h "$APK" | cut -f1))"
"$ADB" -s "$DEV" install -r "$(cygpath -w "$APK" 2>/dev/null || echo "$APK")" | tail -1
# AotKeeper (แอปคอมไพล์ AOT ให้แอปที่อัปเดต เฉพาะจอด P): สคริปต์ root อยู่ที่ /data/local/tmp (รันด้วย sh จึงไม่ต้อง chmod) · ตัด CR กันไฟล์ถูกแปลงเป็น CRLF
AOTSH="$(mktemp)"; tr -d '\r' < "$R/devkit/data/root/aot_keep.sh" > "$AOTSH"
MSYS_NO_PATHCONV=1 "$ADB" -s "$DEV" push "$(cygpath -w "$AOTSH" 2>/dev/null || echo "$AOTSH")" /data/local/tmp/aot_keep.sh >/dev/null && echo "    aot_keep.sh -> /data/local/tmp" || echo "    !!! push aot_keep.sh ไม่สำเร็จ (AotKeeper จะเลิกลองจนกว่าแอปรีสตาร์ท)"
rm -f "$AOTSH"
sleep 6
"$ADB" -s "$DEV" shell "dumpsys package com.geely.ex2.tools | grep -m1 versionName; pidof com.geely.ex2.tools >/dev/null && echo '    service: running' || echo '    !!! service ไม่รัน'"
echo ">>> เสร็จ · log: adb -s $DEV logcat -s EX2Ble EX2Tailscale EX2Climate EX2Web"
