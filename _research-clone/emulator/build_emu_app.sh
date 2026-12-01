#!/usr/bin/env bash
# build_emu_app.sh - EMULATOR-ONLY variant of our car app (com.geely.ex2.tools).
#   bash _research-clone/emulator/build_emu_app.sh [path/to/EX2-BY-OAKHEN.apk]     (default: _signed-apk/EX2-BY-OAKHEN.apk)
# out: _research-clone/emulator/out/EX2-BY-OAKHEN-emu.apk
#
# Takes the PRODUCTION apk byte-for-byte (same dex, manifest, resources) and only appends the car's framework jars,
# because on the car android.car.jar / AdapterAPI.jar / AdapterAPIImpl.jar are in the BOOT classpath and the AVD has none:
#     classes<N+1>.dex  android.car.jar        (pulled from the car)
#     classes<N+2>.dex  AdapterAPI.jar         (pulled from the car)
#     classes<N+3>.dex  AdapterAPIImpl.jar     (pulled from the car)
#     classes<N+4>.dex  V2_0 shim (2 tiny classes the AVD lacks)
# then re-signs with the platform key. Nothing in devkit/ or tools/ is changed; never install this file on the car.
set -e
. "$(dirname "$0")/env.sh"
IN="${1:-$REPO/_signed-apk/EX2-BY-OAKHEN.apk}"
OUT="$EMU/out/EX2-BY-OAKHEN-emu.apk"
B="$EMU/build/emuapp"; rm -rf "$B"; mkdir -p "$B" "$EMU/out"
[ -f "$IN" ] || { echo "!!! not found: $IN (build it first with tools/build_oakhen.sh)"; exit 1; }

echo ">>> [1/3] shim + car dex"
bash "$EMU/shim/build.sh" >/dev/null
for j in android.car AdapterAPI AdapterAPIImpl; do unzip -p "$FW/$j.jar" classes.dex > "$B/$j.dex"; done

echo ">>> [2/3] append dex to $(basename "$IN")"
py -X utf8 "$EMU/build_emu_app.py" "$(cygpath -w "$IN")" "$(cygpath -w "$B/unsigned.apk")" \
  "$(cygpath -w "$B/android.car.dex")" "$(cygpath -w "$B/AdapterAPI.dex")" "$(cygpath -w "$B/AdapterAPIImpl.dex")" \
  "$(cygpath -w "$EMU/build/shim/classes.dex")"

echo ">>> [3/3] sign with the platform key"
sign_platform "$B/unsigned.apk" "$OUT"
rm -f "$B/unsigned.apk"
echo ">>> done: $OUT ($(stat -c%s "$OUT") bytes)   <- emulator only"
