#!/usr/bin/env bash
# Sapo-style CarPlay monitor patch for IHU629G (recipe from EX Sapo Central experimental v2.17.4).
# What it does: in /system/bin/CarplayMonitor, the Wi-Fi interface string "wlan0\0" is replaced
# by "ap0\0\0\0" so wireless CarPlay runs over the head unit's own hotspot (ap0).
# The patched copy lives in /data/local/tmp/fixes and is BIND-MOUNTED (ephemeral):
# a reboot of the head unit always brings back the factory binary. /system is never written.
#
# Usage: tools/carplay_sapo_patch.sh <ip>[:port] status|apply|revert
#   status  read-only: build, md5, mount state, interfaces, CarPlay processes
#   apply   generate patch on the car (md5-checked), bind-mount, restart CarplayMonitor
#   revert  unmount + restart CarplayMonitor (same as rebooting the screen)
# Only run apply/revert in gear P.
set -euo pipefail
HOST="${1:?ip}"; CMD="${2:?status|apply|revert}"
[[ "$HOST" == *:* ]] || HOST="$HOST:5555"
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
"$ADB" connect "$HOST" >/dev/null
sh_car() { MSYS_NO_PATHCONV=1 "$ADB" -s "$HOST" shell "$1"; }

COMMON='
T=/system/bin/CarplayMonitor
F=/data/local/tmp/fixes/CarplayMonitor
MD=$(md5sum $T | cut -d" " -f1)
case "$MD" in
  c474b4bb1a2244d5bd1d3119d6fb0bfc) B=1111; SEEK=116650; EXP=2c019dfb1d38ee6e5c3b20a876ae73fb ;;
  de34e468ad334b7062038c5de46f1c52) B=1114; SEEK=116641; EXP=3c1c4d714d1810373b0b0728b68ec648 ;;
  2c019dfb1d38ee6e5c3b20a876ae73fb|3c1c4d714d1810373b0b0728b68ec648) B=PATCHED; SEEK=; EXP=$MD ;;
  *) B=UNKNOWN ;;
esac
MOUNTED=$(grep -c " $T " /proc/mounts)
'

case "$CMD" in
status)
  sh_car "$COMMON"'
echo "build=$(getprop ro.build.version.incremental) monitor_md5=$MD monitor_build=$B bind_mounted=$MOUNTED"
P=$(pidof CarplayMonitor); echo "CarplayMonitor pid=$P svc=$(getprop init.svc.CarplayMonitor) running_md5=$([ -n "$P" ] && md5sum /proc/$P/exe | cut -d" " -f1)"
[ "$B" != UNKNOWN ] && [ -n "$SEEK" ] && echo "bytes@seek: $(dd if=$T bs=1 skip=$SEEK count=6 2>/dev/null | od -An -c)"
echo "--- interfaces"; ip -br addr | grep -E "wlan|ap0|p2p|usb"
echo "--- ap0 stations"; iw dev ap0 station dump 2>/dev/null | grep Station || echo none
echo "--- carplay procs"; ps -A | grep -iE "carplay|njda|iap|mdns" | grep -v grep
echo "persist.cpaa.enable=$(getprop persist.cpaa.enable)"'
  ;;
apply)
  sh_car "$COMMON"'
[ "$B" = UNKNOWN ] && { echo "ABORT: unknown CarplayMonitor md5 $MD"; exit 1; }
[ "$MOUNTED" != 0 ] && { echo "already bind-mounted"; exit 0; }
[ "$B" = PATCHED ] && { echo "ABORT: /system binary already patched?"; exit 1; }
[ "$(dd if=$T bs=1 skip=$SEEK count=6 2>/dev/null | od -An -c | tr -d " ")" = "wlan0\\0" ] || { echo "ABORT: wlan0 not at offset $SEEK"; exit 1; }
mkdir -p /data/local/tmp/fixes
LBL=$(ls -Z $T | cut -d" " -f1)
{ head -c $SEEK $T; printf "ap0\000\000\000"; tail -c +$((SEEK+7)) $T; } > $F
M2=$(md5sum $F | cut -d" " -f1)
[ "$M2" = "$EXP" ] || { echo "ABORT: patch md5 $M2 != $EXP"; rm -f $F; exit 1; }
chown root:root $F; chmod 755 $F; chcon "$LBL" $F || { echo "ABORT: chcon"; exit 1; }
mount --bind $F $T && echo "BIND_OK build=$B"
setprop ctl.stop CarplayMonitor; sleep 2; setprop ctl.start CarplayMonitor; sleep 3
P=$(pidof CarplayMonitor); echo "svc=$(getprop init.svc.CarplayMonitor) running_md5=$([ -n "$P" ] && md5sum /proc/$P/exe | cut -d" " -f1) (want $EXP)"'
  ;;
revert)
  sh_car '
T=/system/bin/CarplayMonitor
umount $T 2>/dev/null; grep -c " $T " /proc/mounts
setprop ctl.stop CarplayMonitor; sleep 2; setprop ctl.start CarplayMonitor; sleep 3
P=$(pidof CarplayMonitor); echo "svc=$(getprop init.svc.CarplayMonitor) running_md5=$([ -n "$P" ] && md5sum /proc/$P/exe | cut -d" " -f1)"'
  ;;
*) echo "unknown cmd"; exit 2 ;;
esac
