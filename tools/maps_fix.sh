#!/usr/bin/env bash
# Google Maps closes right after opening on the head unit when the stub battery services are missing.
# The ROM has no `battery` / `batteryproperties` service, so Maps gets a null BatteryManager and crashes.
# devkit/stub/ex2stub.dex registers both (root app_process over adb). It is gone after every full reboot
# of the head unit (turning the car off/on only sleeps the screen). See docs/14 §6.
#
# Usage: tools/maps_fix.sh [<ip>|<ip:port>]   (default: the car's Tailscale address)
set -euo pipefail
HOST="${1:-100.76.174.70}"; [[ "$HOST" == *:* ]] || HOST="$HOST:5555"
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
R="$(cd "$(dirname "$0")/.." && pwd)"
win() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else echo "$1"; fi; }
timeout 25 "$ADB" connect "$HOST" >/dev/null 2>&1 || true
sh_car() { MSYS_NO_PATHCONV=1 timeout 40 "$ADB" -s "$HOST" shell "$1" </dev/null; }
sh_car 'true' >/dev/null 2>&1 || { echo "car not reachable at $HOST (is it on and online?)"; exit 1; }

if sh_car 'service check batteryproperties' | grep -q ': found'; then   # the stub registers batteryproperties (not "battery")
  echo "stub already running (battery service found)"
else
  sh_car 'ls /data/local/tmp/ex2stub.dex' >/dev/null 2>&1 \
    || MSYS_NO_PATHCONV=1 "$ADB" -s "$HOST" push "$(win "$R/devkit/stub/ex2stub.dex")" /data/local/tmp/ex2stub.dex >/dev/null
  sh_car 'CLASSPATH=/data/local/tmp/ex2stub.dex nohup app_process /system/bin com.oakhen.stub.StubServices </dev/null >/dev/null 2>&1 &'
  sleep 3
fi
sh_car 'service check batteryproperties'
# Play Services loses location permission whenever it is reinstalled or updated (docs/14 §7)
sh_car 'pm grant com.google.android.gms android.permission.ACCESS_FINE_LOCATION; pm grant com.google.android.gms android.permission.ACCESS_COARSE_LOCATION' 2>/dev/null || true
sh_car 'am force-stop com.google.android.apps.maps; echo "maps: $(dumpsys package com.google.android.apps.maps 2>/dev/null | grep -m1 versionName)"'
echo "done: open Google Maps on the screen again"
