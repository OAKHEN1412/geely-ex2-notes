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

echo ">>> ลงแอป ($(du -h "$APK" | cut -f1))"
"$ADB" -s "$DEV" install -r "$(cygpath -w "$APK" 2>/dev/null || echo "$APK")" | tail -1
sleep 6
"$ADB" -s "$DEV" shell "dumpsys package com.geely.ex2.tools | grep -m1 versionName; pidof com.geely.ex2.tools >/dev/null && echo '    service: running' || echo '    !!! service ไม่รัน'"
echo ">>> เสร็จ · log: adb -s $DEV logcat -s EX2Ble EX2Tailscale EX2Climate EX2Web"
