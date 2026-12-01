#!/usr/bin/env bash
# env.sh - shared paths for the emulator-only scripts (source it; nothing here touches the real car).
REPO="/c/Users/Pishe/Desktop/geely-ex2-notes"
EMU="$REPO/_research-clone/emulator"
FW="$REPO/_research-clone/framework"          # jars pulled from the car (android.car.jar, AdapterAPI*.jar)
TC="$REPO/_build/toolchain"
JAVA="$TC/jdk-17.0.20.1+1/bin/java.exe"
JAVAC="$TC/jdk-17.0.20.1+1/bin/javac.exe"
R8="$TC/r8.jar"
AJ="$TC/android28.jar"
APKTOOL="$REPO/_build/apktool.jar"
KIT="$REPO/_signing-kit"
D2J="$REPO/_research-clone/tools/d2j/dex-tools-v2.4/lib"
SDK="$(cygpath -u "$LOCALAPPDATA")/Android/Sdk"
SERIAL="${EMU_SERIAL:-emulator-5554}"
# ALWAYS -s <emulator>: the real car (192.168.1.133:5555) may be attached to the same adb server.
case "$SERIAL" in emulator-*) ;; *) echo "!!! EMU_SERIAL must be an emulator-* serial (got $SERIAL)"; exit 1;; esac
adbe() { MSYS_NO_PATHCONV=1 "$SDK/platform-tools/adb.exe" -s "$SERIAL" "$@"; }

# sign_platform <in.apk> <out.apk>  - platform key of _signing-kit (same AOSP test key as the AVD image)
sign_platform() {
  local tmp="$EMU/build/sign_$$"; rm -rf "$tmp"; mkdir -p "$tmp"
  "$JAVA" -jar "$KIT/uas.jar" --apks "$1" --out "$tmp" --ks "$KIT/platform.jks" --ksAlias platform \
    --ksPass android --ksKeyPass android --allowResign > "$tmp/sign.log" 2>&1 || { cat "$tmp/sign.log"; return 1; }
  local s; s="$(ls "$tmp"/*.apk | head -1)"; [ -f "$s" ] || { cat "$tmp/sign.log"; return 1; }
  cp "$s" "$2"; rm -rf "$tmp"
}
