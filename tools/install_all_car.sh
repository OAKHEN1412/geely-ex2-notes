#!/usr/bin/env bash
# install_all_car.sh — รอรถออนไลน์ + จอด P (เช็ก 2 ครั้งห่าง 10 วิ) แล้วลงทุกอย่างรวดเดียว + ตรวจผล + เก็บ log หาเหตุจอรีบูต
#   ใช้:  bash tools/install_all_car.sh            (รอสูงสุด WAIT_H ชม. ค่าเริ่ม 12)
#   env:  OAK_APK / NAV_APK / PERC(=deploy_live.sh)  = ไฟล์ที่จะลง (ว่าง = ข้าม) · OUT = ที่เก็บผล · CARS = รายการที่อยู่รถ
#   ลำดับ: navapp → OAKHEN → แอป AI perception (+โมเดล) · ออกจาก P กลางทาง = หยุดทันที
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
R="C:/Users/Pishe/Desktop/geely-ex2-notes"
OAK_APK="${OAK_APK-$R/_signed-apk/EX2-BY-OAKHEN.apk}"
NAV_APK="${NAV_APK-$R/navapp/app/build/outputs/apk/osm/release/app-osm-release.apk}"
PERC="${PERC-$R/tools/realityview/live/perception/deploy_live.sh}"   # ติดตั้งแอป AI + โมเดล 2 ตัว + start
CARS="${CARS:-192.168.0.246:5555 100.76.174.70:5555}"
OUT="${OUT:-C:/Users/Pishe/AppData/Local/Temp/claude/s/900344984208/scratchpad/install_all}"
WAIT_H="${WAIT_H:-12}"
mkdir -p "$OUT"; LOG="$OUT/run.log"; : > "$LOG"
say() { echo "[$(date +%H:%M:%S)] $*" | tee -a "$LOG"; }
S=""
sh_car() { MSYS_NO_PATHCONV=1 timeout ${2:-60} "$ADB" -s "$S" shell "$1" </dev/null 2>&1 | tr -d '\r'; }
find_car() {
  for c in $CARS; do
    timeout 10 "$ADB" connect "$c" >/dev/null 2>&1
    if timeout 10 "$ADB" -s "$c" get-state 2>/dev/null | grep -q device; then S="$c"; return 0; fi
  done; return 1
}
TOKL=""
tok() { sh_car 'cat /data/data/com.geely.ex2.tools/shared_prefs/ex2dev.xml' | sed -n 's/.*name="web_dash_local_token">\([0-9a-f]*\)<.*/\1/p'; }
parked() {  # 0 = ยืนยันได้ว่าเกียร์ P และ < 1 km/h (fail-closed)
  [ -z "$TOKL" ] && TOKL=$(tok)
  "$ADB" -s "$S" forward tcp:18099 tcp:8088 >/dev/null 2>&1
  local L G V; L=$(curl -s -m 10 -H "x-token: $TOKL" http://127.0.0.1:18099/api/live)
  G=$(echo "$L" | sed -n 's/.*"gear":\([0-9]*\).*/\1/p'); V=$(echo "$L" | sed -n 's/.*"speed":\([0-9.]*\).*/\1/p')
  LAST="gear=${G:-?} speed=${V:-?}"
  [ "$G" = 4 ] && [ -n "$V" ] && awk "BEGIN{exit !($V < 1)}"
}
# push แบบเช็กขนาด + ลองซ้ำ (ลิงก์ DERP หลุดบ่อย) — ห้ามเขียนลง /dev/*
push_chk() {  # $1 local  $2 remote(/data/local/tmp/...)
  local want have; want=$(stat -c %s "$1")
  for t in 1 2 3 4 5 6; do
    have=$(sh_car "stat -c %s $2 2>/dev/null"); [ "$have" = "$want" ] && return 0
    MSYS_NO_PATHCONV=1 timeout 900 "$ADB" -s "$S" push "$1" "$2" >/dev/null 2>&1; sleep 3
  done
  have=$(sh_car "stat -c %s $2 2>/dev/null"); [ "$have" = "$want" ]
}
inst() {  # $1 local apk  $2 ชื่อ
  [ -n "$1" ] && [ -s "$1" ] || { say "ข้าม $2 (ไม่มีไฟล์)"; return 0; }
  push_chk "$1" /data/local/tmp/ia_$2.apk || { say "!!! push $2 ไม่ครบ"; return 1; }
  parked && sleep 5 && parked || { say "!!! ออกจาก P ($LAST) ก่อนลง $2 — หยุด"; exit 3; }
  local r; r=$(sh_car "pm install -r /data/local/tmp/ia_$2.apk; rm -f /data/local/tmp/ia_$2.apk" 300)
  say "$2: $(echo "$r" | tail -1) · local $(sha256sum "$1" | cut -c1-16)"
  echo "$r" | grep -q "Success" || { say "!!! ติดตั้ง $2 ไม่สำเร็จ — หยุดทั้งหมด"; exit 4; }
}

say "รอรถออนไลน์ + จอด P (สูงสุด ${WAIT_H} ชม.)"
end=$(( $(date +%s) + WAIT_H*3600 ))
while :; do
  [ $(date +%s) -gt $end ] && { say "หมดเวลารอ"; exit 1; }
  if find_car; then
    TOKL=$(tok)
    if parked; then sleep 10; parked && break; fi
  fi
  sleep 30
done
say "จอดแล้ว ที่ $S ($LAST) uptime: $(sh_car 'uptime | cut -c1-40')"

# ---- 1) เก็บหลักฐานจอรีบูต 6 ธ.ค. ก่อนลงอะไร (อ่านอย่างเดียว) ----
D="$OUT/diag"; mkdir -p "$D"
sh_car 'getprop | grep -iE "boot.?reason|bootreason|ro.boot.mode|sys.boot"' > "$D/bootreason.txt"
sh_car 'ls -la /data/system/dropbox/ | tail -80' > "$D/dropbox_ls.txt"
sh_car 'cd /data/system/dropbox && for f in $(ls -t | grep -E "SYSTEM_TOMBSTONE|system_server_crash|system_server_watchdog|SYSTEM_RESTART|SYSTEM_LAST_KMSG|kernel_panic|system_app_native_crash|SYSTEM_BOOT" | head -12); do echo "=== $f"; case $f in *.gz) zcat $f | head -60;; *) head -60 $f;; esac; done' 120 > "$D/dropbox_sel.txt"
sh_car 'ls /sys/fs/pstore/ 2>&1; for f in /sys/fs/pstore/*; do echo "=== $f"; tail -120 $f; done; ls -la /proc/last_kmsg 2>&1; tail -150 /proc/last_kmsg 2>/dev/null' 60 > "$D/pstore.txt"
sh_car 'ls -la /data/tombstones/ /data/anr/ 2>&1 | tail -40; logcat -b crash -d | tail -120' 60 > "$D/crash.txt"
sh_car 'logcat -b events -d | grep -iE "boot_progress|am_crash|watchdog|sysui_" | tail -60' 60 > "$D/events.txt"
say "เก็บ diag แล้ว → $D ($(cat "$D"/*.txt | wc -l) บรรทัด)"

# ---- 2) ลงแอป ----
inst "$NAV_APK" navapp
inst "$OAK_APK" oakhen    # LiveTap (เฟรมกล้องหน้าให้แอป AI) อยู่ใน OAKHEN ตัวนี้ → ลงก่อน perception
sh_car 'am start-foreground-service -n com.geely.ex2.tools/com.oakhen.ex2dev.DevService >/dev/null 2>&1; dumpsys package com.geely.ex2.tools | grep -m1 versionName' | tee -a "$LOG"
sh_car "pm path com.oakhen.nav >/dev/null 2>&1 && cmd package compile -m speed -f com.oakhen.nav | tail -1" 600 | sed "s/^/compile nav: /" | tee -a "$LOG"
if [ -n "$PERC" ]; then
  parked && sleep 5 && parked || { say "!!! ออกจาก P ($LAST) ก่อนลงแอป AI — หยุด"; exit 3; }
  ADB="$ADB" timeout 1200 bash "$PERC" "$S" 2>&1 | tee -a "$LOG" | tail -12
  sh_car "cmd package compile -m speed -f com.oakhen.perception | tail -1; am start-foreground-service -n com.oakhen.perception/.PerceptionService >/dev/null 2>&1; echo perception_restart=\$?" 600 | tee -a "$LOG"
fi

# ---- 3) ตรวจผล (อ่านอย่างเดียว) ----
sleep 45; TOKL=$(tok)
say "codec mount: $(sh_car 'grep -c " /vendor/etc/media_codecs.xml " /proc/self/mountinfo')"
say "battery stub: $(sh_car 'service check batteryproperties | tail -1')"
say "widevine: $(sh_car 'logcat -d -s EX2RootFix | tail -4 | tr "\n" " "')"
say "log mute: $(sh_car 'getprop log.tag.CmdSmdManager')"
say "logd cpu: $(sh_car 'top -b -n 1 -o %CPU,ARGS | grep -m1 logd')"
"$ADB" -s "$S" forward tcp:18811 tcp:47811 >/dev/null 2>&1
say "perception: $(curl -s -m 10 http://127.0.0.1:18811/status | head -c 600)"
say "OAKHEN ai/status: $(curl -s -m 10 -H "x-token: $TOKL" http://127.0.0.1:18099/api/ai/status | head -c 400)"
sh_car 'logcat -d | grep -E "LiveObjectFeed|Perception|LiveTap" | tail -20' | tee -a "$LOG"
say "เสร็จ · gear ตอนจบ: $(parked; echo $LAST)"
