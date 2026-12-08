#!/usr/bin/env bash
# pull_dashcam.sh — ดึงคลิปกล้องติดรถ (/sdcard/EX2DASH/cam) ที่ยังไม่มีในเครื่อง มาไว้ _drive/<YYYYMMDD>/
#   ใช้:  bash tools/pull_dashcam.sh [IP:PORT] [--wait]
#   --wait  = รอจนรถออนไลน์ (ลองทุก 60 วิ สูงสุด 24 ชม.) แล้วค่อยดึง
#   ข้ามคลิปที่กำลังอัดอยู่ (แก้ไขล่าสุด < 90 วิ) · ดึงเป็น .part ก่อนแล้วค่อย rename (ไม่มีไฟล์ครึ่ง ๆ)
#   คลิปที่ถูกล็อกทีหลัง (ชื่อเปลี่ยนเป็น _lock) จะ rename ในเครื่องแทนการดึงซ้ำ
set -u
REPO="$(cd "$(dirname "$0")/.." && pwd)"
DEV="${1:-100.76.174.70:5555}"
WAIT=0; for a in "$@"; do [ "$a" = "--wait" ] && WAIT=1; done
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
SRC=/sdcard/EX2DASH/cam
OUT="$REPO/_drive"

online() { "$ADB" connect "$DEV" >/dev/null 2>&1; "$ADB" -s "$DEV" shell true >/dev/null 2>&1; }

if ! online; then
  [ $WAIT = 1 ] || { echo "!!! รถออฟไลน์ ($DEV)"; exit 1; }
  echo "[$(date +%T)] รอรถออนไลน์..."
  for i in $(seq 1 1440); do sleep 60; online && break; done
  online || { echo "!!! รอ 24 ชม.แล้วรถยังออฟไลน์"; exit 1; }
fi
echo "[$(date +%T)] รถออนไลน์ — อ่านรายการคลิป"

NOW=$("$ADB" -s "$DEV" shell date +%s | tr -d '\r')
LIST=$("$ADB" -s "$DEV" shell "stat -c '%n %s %Y' $SRC/cam_*.mp4 2>/dev/null" | tr -d '\r')
[ -n "$LIST" ] || { echo "ไม่พบคลิปในรถ"; exit 0; }

todo=(); total=0; skipped_rec=0; have=0
while read -r path size mtime; do
  name=$(basename "$path"); day=${name:4:8}
  if [ $((NOW - mtime)) -lt 90 ]; then skipped_rec=$((skipped_rec+1)); continue; fi
  dst="$OUT/$day/$name"
  if [ -f "$dst" ] && [ "$(stat -c%s "$dst")" = "$size" ]; then have=$((have+1)); continue; fi
  alt="$OUT/$day/${name/_lock.mp4/.mp4}"; [ "$alt" = "$dst" ] && alt="$OUT/$day/${name%.mp4}_lock.mp4"
  if [ -f "$alt" ] && [ "$(stat -c%s "$alt")" = "$size" ]; then mv "$alt" "$dst"; have=$((have+1)); echo "rename: $(basename "$alt") -> $name"; continue; fi
  todo+=("$path $size"); total=$((total+size))
done <<< "$LIST"

echo "มีในเครื่องแล้ว $have · ต้องดึง ${#todo[@]} คลิป ($((total/1048576)) MB) · ข้ามคลิปที่กำลังอัด $skipped_rec"
n=0; got=0; t0=$(date +%s)
for item in "${todo[@]}"; do
  path=${item% *}; size=${item##* }; name=$(basename "$path"); day=${name:4:8}
  mkdir -p "$OUT/$day"; n=$((n+1))
  # Git Bash จะแปลง /sdcard/... เป็น C:/Program Files/Git/sdcard/... → ปิดการแปลง แล้วส่ง path ฝั่ง PC เป็นแบบ Windows เอง
  if MSYS_NO_PATHCONV=1 "$ADB" -s "$DEV" pull "$path" "$(cygpath -w "$OUT/$day/$name.part")" >/dev/null 2>&1 && [ "$(stat -c%s "$OUT/$day/$name.part")" = "$size" ]; then
    mv "$OUT/$day/$name.part" "$OUT/$day/$name"; got=$((got+size))
    el=$(( $(date +%s) - t0 + 1 ))
    echo "[$n/${#todo[@]}] $name  ($((got/1048576))/$((total/1048576)) MB, $((got/1024/el)) KB/s)"
  else
    rm -f "$OUT/$day/$name.part"; echo "[$n/${#todo[@]}] !!! ดึงไม่สำเร็จ: $name"
    online || { echo "!!! รถหลุดระหว่างดึง — รันใหม่ได้ จะต่อจากที่ค้าง"; exit 2; }
  fi
done
echo "[$(date +%T)] เสร็จ: ดึงมา $n คลิป ($((got/1048576)) MB) -> $OUT/"
