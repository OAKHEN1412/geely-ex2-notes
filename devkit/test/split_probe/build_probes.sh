#!/usr/bin/env bash
# build_probes.sh - builds three tiny lifecycle/audio probe APKs.
#
#   probe.a  mode=stop,  relaunches on resize (NO configChanges)
#   probe.b  mode=pause, NO configChanges
#   probe.c  mode=stop,  declares configChanges like YouTube/Maps
#   probe.d  like probe.c but SLOW: after a stop, onRestart/onStart/onResume each block 700 ms (emulates YouTube on the car)
#
# Used by devkit/test/run_split_test.sh.
# Output: _build/split_probe/probe_{a,b,c,d}.apk (under the repo root).
# Optional: INSTALL=1 EMU_SERIAL=emulator-XXXX installs onto an EMULATOR only.
# Refuses any non-emulator serial. Never touches the car.
#
# Usage:
#   bash devkit/test/split_probe/build_probes.sh
#   INSTALL=1 EMU_SERIAL=emulator-5554 bash devkit/test/split_probe/build_probes.sh
set -e

R="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
SRC_DIR="$R/devkit/test/split_probe"
TEMPLATE="$SRC_DIR/ProbeActivity.java"
OUT="$R/_build/split_probe"

SDK="$(cygpath -u "$LOCALAPPDATA")/Android/Sdk"
JDK_BIN="$R/_build/toolchain/jdk-17.0.20.1+1/bin"
JAVAC="$JDK_BIN/javac.exe"
JAVA="$JDK_BIN/java.exe"
KEYTOOL="$JDK_BIN/keytool.exe"

die() { echo "ERROR: $*" >&2; exit 1; }

# --- Validate install request before doing any work ---
if [ "${INSTALL:-0}" = "1" ]; then
  if [ -z "${EMU_SERIAL:-}" ] || ! [[ "$EMU_SERIAL" =~ ^emulator-[0-9]+$ ]]; then
    die "INSTALL=1 requires EMU_SERIAL=emulator-<digits> (got '${EMU_SERIAL:-}'). Refusing non-emulator target."
  fi
fi

# --- Build tools ---
if [ -d "$SDK/build-tools/35.0.0" ]; then
  BT="$SDK/build-tools/35.0.0"
else
  BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -n1)"
  BT="${BT%/}"
fi
[ -n "$BT" ] && [ -d "$BT" ] || die "no build-tools under $SDK/build-tools"

# --- android.jar ---
if [ -f "$R/_build/toolchain/android28.jar" ]; then   # same jar as devkit/build_harness.sh
  AJAR="$R/_build/toolchain/android28.jar"
elif [ -f "$SDK/platforms/android-28/android.jar" ]; then
  AJAR="$SDK/platforms/android-28/android.jar"
else
  AJAR="$(ls "$SDK"/platforms/*/android.jar 2>/dev/null | sort -V | tail -n1)"
fi

for f in "$JAVAC" "$JAVA" "$KEYTOOL" "$AJAR" "$TEMPLATE" \
         "$BT/aapt2.exe" "$BT/zipalign.exe" "$BT/apksigner.bat" "$BT/lib/d8.jar"; do
  [ -e "$f" ] || die "missing: $f"
done

echo "build-tools: $BT"
echo "android.jar: $AJAR"

KS="$OUT/debug.keystore"
mkdir -p "$OUT"
if [ ! -f "$KS" ]; then
  "$KEYTOOL" -genkeypair -keystore "$(cygpath -w "$KS")" -storepass android -keypass android \
    -alias dbg -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=dbg"
fi

# build_variant <x> <NAME> <MODE> <CFG yes|no> [SLOW yes|no]
build_variant() {
  local x="$1" NAME="$2" MODE="$3" CFG="$4" SLOW="${5:-no}"
  local PKG="probe.$x"
  local G="$OUT/gen_$x"
  local SRCD="$G/probe/$x"
  local CFGATTR=""
  local CLASSES=()

  echo "== building $PKG (NAME=$NAME MODE=$MODE CFG=$CFG) =="
  rm -rf "$G"
  mkdir -p "$SRCD" "$G/classes" "$G/dex"

  # 1) generate source from template
  sed -e "s/^package PKG;/package $PKG;/" \
      -e "s/NAME_X/$NAME/g" \
      -e "s/MODE_X/$MODE/g" \
      -e "s/SLOW_X/$SLOW/g" \
      "$TEMPLATE" > "$SRCD/ProbeActivity.java"

  # 2) manifest
  if [ "$CFG" = "yes" ]; then
    CFGATTR=' android:configChanges="screenSize|smallestScreenSize|screenLayout|orientation|density|keyboardHidden|keyboard|navigation|uiMode"'
  fi
  cat > "$G/AndroidManifest.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="$PKG">
    <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="28" />
    <application android:label="Probe$NAME" android:resizeableActivity="true">
        <activity android:name=".ProbeActivity" android:exported="true"$CFGATTR>
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
EOF

  # 3) resources/base apk via aapt2
  "$BT/aapt2.exe" link \
    --manifest "$(cygpath -w "$G/AndroidManifest.xml")" \
    -I "$(cygpath -w "$AJAR")" \
    -o "$(cygpath -w "$G/base.apk")"

  # 4) compile java
  "$JAVAC" -source 8 -target 8 \
    -cp "$(cygpath -w "$AJAR")" \
    -d "$(cygpath -w "$G/classes")" \
    "$(cygpath -w "$SRCD/ProbeActivity.java")"

  # 5) dex via d8
  mapfile -t CLASSES < <(find "$G/classes" -name '*.class' | sort)
  local WINCLASSES=()
  local c
  for c in "${CLASSES[@]}"; do WINCLASSES+=("$(cygpath -w "$c")"); done
  "$JAVA" -cp "$(cygpath -w "$BT/lib/d8.jar")" com.android.tools.r8.D8 \
    --min-api 28 \
    --lib "$(cygpath -w "$AJAR")" \
    --output "$(cygpath -w "$G/dex")" \
    "${WINCLASSES[@]}"

  # 6) add classes.dex into base apk
  py -I -c "import zipfile,sys; z=zipfile.ZipFile(sys.argv[1],'a'); z.write(sys.argv[2],'classes.dex'); z.close()" \
    "$(cygpath -w "$G/base.apk")" "$(cygpath -w "$G/dex/classes.dex")"

  # 7) align
  "$BT/zipalign.exe" -f 4 "$(cygpath -w "$G/base.apk")" "$(cygpath -w "$G/aligned.apk")"

  # 8) sign
  cmd.exe //c "$(cygpath -w "$BT/apksigner.bat")" sign \
    --ks "$(cygpath -w "$KS")" --ks-key-alias dbg \
    --ks-pass pass:android --key-pass pass:android \
    --out "$(cygpath -w "$OUT/probe_$x.apk")" \
    "$(cygpath -w "$G/aligned.apk")"

  echo "built: $OUT/probe_$x.apk"
}

build_variant a A stop no
build_variant b B pause no
build_variant c C stop yes
build_variant d D stop yes yes

APK_A="$OUT/probe_a.apk"
APK_B="$OUT/probe_b.apk"
APK_C="$OUT/probe_c.apk"
APK_D="$OUT/probe_d.apk"

# --- Optional install: EMULATOR ONLY (serial validated above) ---
if [ "${INSTALL:-0}" = "1" ]; then
  ADB="$SDK/platform-tools/adb.exe"
  [ -e "$ADB" ] || die "adb not found: $ADB"
  for apk in "$APK_A" "$APK_B" "$APK_C" "$APK_D"; do
    "$ADB" -s "$EMU_SERIAL" install -r "$(cygpath -w "$apk")"
  done
fi

echo "APKS: $APK_A $APK_B $APK_C $APK_D"
