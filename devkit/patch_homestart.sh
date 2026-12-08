#!/usr/bin/env bash
# patch_homestart.sh — หน้าแรกของแอป (Car.apk MainActivity) เริ่มที่ "battery" (Pin) แทน "none" (จอขวาว่าง)
#   ทั้งค่าเริ่ม selectedRoute และปุ่มย้อนกลับ (เดิมกลับไป "none" = จอว่าง) → devkit/prebuilt/classes14-home.dex
#   build_oakhen.sh จะ swap classes14.dex ให้เองถ้ามีไฟล์นี้
set -e
R="$(cd "$(dirname "$0")/.." && pwd -W)"; T="$R/_build/toolchain"; J="$T/jdk-17.0.20.1+1/bin/java.exe"
CP="$T/baksmali.jar;$T/smali.jar;$T/dexlib2.jar;$T/util.jar;$T/guava.jar;$T/jcommander.jar;$T/antlr.jar"
W="$R/_build/homestart"; rm -rf "$W"; mkdir -p "$W"
unzip -p "$R/app/Geely-Ex2-Car.apk" classes14.dex > "$W/in.dex"
"$J" -cp "$CP" org.jf.baksmali.Main d "$W/in.dex" -o "$W/s" >/dev/null
F="$W/s/com/geely/ex2/tools/ComposableSingletons\$MainActivityKt\$lambda-1\$1.smali"
n=$(grep -c 'const-string v[0-9], "none"' "$F"); [ "$n" = 2 ] || { echo "!!! คาด \"none\" 2 จุด เจอ $n — Car.apk เปลี่ยน?"; exit 1; }
sed -i 's/const-string \(v[0-9]\), "none"/const-string \1, "battery"/' "$F"
"$J" -cp "$CP" org.jf.smali.Main a "$W/s" -o "$R/devkit/prebuilt/classes14-home.dex" --api 28
echo "OK → devkit/prebuilt/classes14-home.dex"
