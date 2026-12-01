#!/usr/bin/env bash
# shim/build.sh - android.hardware.automotive.vehicle.V2_0.{VehicleProperty,VehicleArea} stand-ins -> build/shim/classes.dex
# (the only two classes the car's jars reference that the AOSP API-28 emulator does not have)
set -e
. "$(dirname "$0")/../env.sh"
B="$EMU/build/shim"; rm -rf "$B"; mkdir -p "$B/classes"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn -bootclasspath "$AJ" -d "$B/classes" \
  $(find "$EMU/shim/src" -name '*.java') 2> "$B/javac.log" || { cat "$B/javac.log"; exit 1; }
"$JAVA" -cp "$R8" com.android.tools.r8.D8 --release --min-api 26 --lib "$AJ" --output "$B" \
  $(find "$B/classes" -name '*.class') 2> "$B/d8.log" || { cat "$B/d8.log"; exit 1; }
echo ">>> shim: $B/classes.dex"
