#!/usr/bin/env bash
# deploy_live.sh <adb-serial> — install the live perception app (com.oakhen.perception) + models, start it, print /status.
#   bash tools/realityview/live/perception/deploy_live.sh <adb-serial>
# Needs: app/build/outputs/apk/debug/app-debug.apk (gradlew assembleDebug) and _build/live_models/*.tflite.
# Never writes to /dev/*; models go to /data/local/tmp/perception first, then into the app's private files dir
# (run-as, the APK is debuggable) — or, if run-as is refused, as root with the app's owner + SELinux label,
# or last resort the app's external files dir /sdcard/Android/data/com.oakhen.perception/files/.
set -euo pipefail
export MSYS_NO_PATHCONV=1                     # Git Bash must not rewrite /data/... arguments
SERIAL="${1:?usage: deploy_live.sh <adb-serial>}"
winpwd() { ( cd "$1" && { pwd -W 2>/dev/null || pwd; } ); }                       # C:/... style on Git Bash (adb.exe needs it)
HERE="$(winpwd "$(dirname "$0")")"
REPO="$(winpwd "$HERE/../../../..")"
ADB="${ADB:-adb}"
PKG=com.oakhen.perception
APK="$HERE/app/build/outputs/apk/debug/app-debug.apk"
GPU_MODEL="$REPO/_build/live_models/yolo11s_r2b_384x640_fp16.tflite"        # std head, GPU delegate (car: ~236 ms)
CPU_MODEL="$REPO/_build/live_models/yolo11s_r2b_384x640_int8_split.tflite"  # split head, CPU fallback (~850 ms)
TMP=/data/local/tmp/perception
a() { "$ADB" -s "$SERIAL" "$@"; }

for f in "$APK" "$GPU_MODEL" "$CPU_MODEL"; do [ -f "$f" ] || { echo "!!! missing $f"; exit 1; }; done
echo ">>> device $SERIAL: $(a shell getprop ro.product.model | tr -d '\r') / Android $(a shell getprop ro.build.version.release | tr -d '\r')"

echo ">>> [1/5] install (grant storage = read /sdcard/EX2DASH/live.key)"
a install -r -g "$APK"

echo ">>> [2/5] push models to $TMP"
a shell mkdir -p "$TMP"
a push "$GPU_MODEL" "$TMP/model.tflite"
a push "$CPU_MODEL" "$TMP/model_cpu.tflite"
a shell chmod 644 "$TMP/model.tflite" "$TMP/model_cpu.tflite"

echo ">>> [3/5] copy into the app's files dir"
a shell am force-stop "$PKG" || true
placed=""
if a shell "run-as $PKG mkdir -p files && cat $TMP/model.tflite | run-as $PKG sh -c 'cat > files/model.tflite' && cat $TMP/model_cpu.tflite | run-as $PKG sh -c 'cat > files/model_cpu.tflite' && run-as $PKG rm -f files/gpu_attempt && echo PLACED" | tr -d '\r' | grep -q PLACED; then
  placed="run-as (files/)"
elif [ "$(a shell id -u | tr -d '\r')" = "0" ]; then
  UID_=$(a shell "stat -c %u /data/data/$PKG" | tr -d '\r')
  a shell "mkdir -p /data/data/$PKG/files && cp $TMP/model.tflite $TMP/model_cpu.tflite /data/data/$PKG/files/ && chown $UID_:$UID_ /data/data/$PKG/files /data/data/$PKG/files/model.tflite /data/data/$PKG/files/model_cpu.tflite && chmod 600 /data/data/$PKG/files/model*.tflite && rm -f /data/data/$PKG/files/gpu_attempt && restorecon -R /data/data/$PKG/files"
  placed="root cp (files/, uid $UID_)"
else
  EXT=/sdcard/Android/data/$PKG/files
  a shell "mkdir -p $EXT && cp $TMP/model.tflite $TMP/model_cpu.tflite $EXT/"
  placed="external files dir"
fi
echo "    models placed via $placed"
a shell rm -f "$TMP/model.tflite" "$TMP/model_cpu.tflite"

echo ">>> [4/5] start the service"
a shell am start-foreground-service -n "$PKG/.PerceptionService" --ez retry_gpu true

echo ">>> [5/5] /status in 20 s (adb forward tcp:47811)"
sleep 20
a forward tcp:47811 tcp:47811
curl -s --max-time 5 http://127.0.0.1:47811/status || echo "(no answer from 127.0.0.1:47811 — check: adb -s $SERIAL logcat -s Perception PerceptionInfer)"
echo
echo ">>> watch on the PC:  http://127.0.0.1:47811/   (forward stays until: adb -s $SERIAL forward --remove tcp:47811)"
echo ">>> watch on the phone: OAKHEN web page (:8088 / Tailscale :8089) card 'ภาพ AI สด'"
