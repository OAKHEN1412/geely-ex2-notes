#!/usr/bin/env bash
# build.sh - build FakeCarService.apk (package com.android.car, platform-signed) for the EX2_A9 emulator.
#   bash _research-clone/emulator/fakecar/build.sh
# out: _research-clone/emulator/out/FakeCarService.apk
# The APK carries: classes.dex = the fake service, classes2.dex = the car's own android.car.jar (AIDL + parcelables,
# so the wire format is the car's, not ours), classes3.dex = V2_0 shim, assets/props.tsv = property table of the car.
set -e
. "$(dirname "$0")/../env.sh"
F="$EMU/fakecar"; B="$EMU/build/fakecar"; OUT="$EMU/out"
rm -rf "$B"; mkdir -p "$B/classes" "$B/shim" "$B/apk/assets" "$OUT" "$EMU/libs"

echo ">>> [1/5] property table from the car's dumpsys"
py -X utf8 "$EMU/gen_props.py"

echo ">>> [2/5] class jars of the car's dex (compile-time only)"
for j in android.car AdapterAPI AdapterAPIImpl; do
  [ -f "$EMU/libs/$j-classes.jar" ] || "$JAVA" -cp "$D2J/*" com.googlecode.dex2jar.tools.Dex2jarCmd -f -o "$EMU/libs/$j-classes.jar" "$FW/$j.jar" >/dev/null 2>&1
done

echo ">>> [3/5] javac + D8"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn -bootclasspath "$AJ" -cp "$EMU/libs/android.car-classes.jar" \
  -d "$B/classes" "$F"/src/com/android/car/*.java 2> "$B/javac.log" || { cat "$B/javac.log"; exit 1; }
"$JAVA" -cp "$R8" com.android.tools.r8.D8 --release --min-api 26 --lib "$AJ" --classpath "$EMU/libs/android.car-classes.jar" \
  --output "$B/apk" $(find "$B/classes" -name '*.class') 2> "$B/d8.log" || { cat "$B/d8.log"; exit 1; }
bash "$EMU/shim/build.sh" >/dev/null

echo ">>> [4/5] assemble (apktool)"
cp "$F/AndroidManifest.xml" "$F/apktool.yml" "$B/apk/"
unzip -p "$FW/android.car.jar" classes.dex > "$B/apk/classes2.dex"
cp "$EMU/build/shim/classes.dex" "$B/apk/classes3.dex"
cp "$F/assets/"*.tsv "$B/apk/assets/"
"$JAVA" -jar "$APKTOOL" b "$B/apk" -o "$B/unsigned.apk" > "$B/apktool.log" 2>&1 || { tail -20 "$B/apktool.log"; exit 1; }

echo ">>> [5/5] sign with the platform key"
sign_platform "$B/unsigned.apk" "$OUT/FakeCarService.apk"
echo ">>> done: $OUT/FakeCarService.apk ($(stat -c%s "$OUT/FakeCarService.apk") bytes)"
