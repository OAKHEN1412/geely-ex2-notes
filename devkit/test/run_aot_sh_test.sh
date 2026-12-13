#!/usr/bin/env bash
# ทดสอบ devkit/data/root/aot_keep.sh บนคอม (Git Bash sh) ด้วย pm/dumpsys/cmd/setprop/getprop ปลอมใน PATH — ไม่ต้องมีรถ
#   ใช้: bash devkit/test/run_aot_sh_test.sh
set -u
HERE="$(cd "$(dirname "$0")/.." && pwd)"
SCRIPT="$HERE/data/root/aot_keep.sh"
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
FAKE="$W/fake"; BIN="$W/bin"; export AOT_DIR="$W/tmp"; export FAKE
mkdir -p "$FAKE/pkgs" "$BIN" "$AOT_DIR"

# ---- คำสั่งปลอม ----
cat > "$BIN/pm" <<'X'
#!/bin/sh
# pm list packages -3
[ "$1 $2" = "list packages" ] || exit 1
for p in $(cat "$FAKE/third"); do echo "package:$p"; done
X
cat > "$BIN/dumpsys" <<'X'
#!/bin/sh
# dumpsys package <pkg> : เลียนรูปแบบ Android 9 (หลาย section, มีแพ็กเกจอื่นปนใน Dexopt state)
[ "$1" = package ] || exit 1
P="$2"; D="$FAKE/pkgs/$P"
if [ ! -d "$D" ]; then echo "Unable to find package: $P"; exit 0; fi
st=$(cat "$D/status"); lut=$(cat "$D/lut")
printf 'Activity Resolver Table:\r\n  Non-Data Actions:\r\n      android.intent.action.MAIN:\r\n'
echo "Packages:"
echo "  Package [$P] (abc123):"
echo "    userId=10050"
echo "    versionName=1.0"
echo "    firstInstallTime=2026-01-01 10:00:00"
echo "    lastUpdateTime=$lut"
echo "    lastUpdateTime=2000-01-01 00:00:00"
echo "Dexopt state:"
echo "  [com.decoy.other]"
echo "    path: /data/app/decoy/base.apk"
echo "      arm64: [status=verify] [reason=install]"
echo "  [$P]"
echo "    path: /data/app/$P-1/base.apk"
echo "      arm64: [status=$st] [reason=unknown]"
echo "    path: /data/app/$P-1/split_config.apk"
echo "      arm64: [status=verify] [reason=install]"
echo ""
echo "Compiler stats:"
echo "  [$P]"
echo "     base.apk - 123"
X
cat > "$BIN/cmd" <<'X'
#!/bin/sh
# cmd package compile -m <mode> -f <pkg> : ผลจาก $FAKE/result/<pkg>.<mode> (ไม่มี = Success)
[ "$1 $2" = "package compile" ] || exit 1
mode=$4; pkg=$6
echo "compile $pkg $mode" >> "$FAKE/calls"
[ -f "$FAKE/sleep" ] && sleep "$(cat "$FAKE/sleep")"
if [ -f "$FAKE/result/$pkg.$mode" ]; then cat "$FAKE/result/$pkg.$mode"; exit 0; fi
echo "$mode" > "$FAKE/pkgs/$pkg/status"
echo Success
X
cat > "$BIN/setprop" <<'X'
#!/bin/sh
echo "$1=$2" >> "$FAKE/props_set"
echo "$2" > "$FAKE/prop_$1"
X
cat > "$BIN/getprop" <<'X'
#!/bin/sh
[ -f "$FAKE/prop_$1" ] && cat "$FAKE/prop_$1" || echo
X
chmod +x "$BIN"/*
export PATH="$BIN:$PATH"
mkdir -p "$FAKE/result"

fail=0
ok() { echo "  ok   $1"; }
bad() { echo "  FAIL $1"; fail=$((fail+1)); }
eq() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1  (ได้ '$3' ต้องการ '$2')"; fi; }
has() { case "$3" in *"$2"*) ok "$1";; *) bad "$1  (ไม่พบ '$2' ใน '$3')";; esac; }
run() { "${AOT_SH:-sh}" "$SCRIPT" "$@"; }   # AOT_SH=dash ฯลฯ เพื่อลอง shell อื่น
pkg() { mkdir -p "$FAKE/pkgs/$1"; echo "$2" > "$FAKE/pkgs/$1/status"; echo "$3" > "$FAKE/pkgs/$1/lut"; }
reset() { rm -rf "$AOT_DIR"/* "$FAKE/calls" "$FAKE/props_set" "$FAKE"/prop_* "$FAKE/result"/* "$FAKE/sleep"; : > "$FAKE/calls"; }
calls() { cat "$FAKE/calls" 2>/dev/null | tr '\n' ';'; }

# ชุดแอป: fixed บางตัวติดตั้ง บางตัวไม่มี + third-party
pkg com.geely.ex2.tools run-from-apk "2026-12-10 18:20:24"
pkg com.google.android.gms run-from-apk "2026-12-09 01:02:03"
pkg com.google.android.gsf speed "2026-11-01 00:00:00"
pkg com.android.systemui speed "2026-01-01 00:00:00"
pkg com.app.a speed "2026-12-01 10:00:00"
pkg com.app.b speed-profile "2026-12-02 10:00:00"
pkg com.app.c verify "2026-12-03 10:00:00"
echo "com.app.a com.app.b com.app.c com.geely.ex2.tools" > "$FAKE/third"   # ซ้ำกับ fixed 1 ตัว

echo "1) status"
out=$(run status)
eq "พิมพ์ครบ 9 บรรทัดเดียว (ไม่ซ้ำ)" 9 "$(echo "$out" | wc -l | tr -d ' ')"
has "gms = run-from-apk + lastUpdateTime (ไม่ปนแพ็กเกจ decoy/split)" "com.google.android.gms|run-from-apk|2026-12-09 01:02:03" "$out"
has "oakhen ตัวเดียว" "com.geely.ex2.tools|run-from-apk|2026-12-10 18:20:24" "$out"
has "speed" "com.app.a|speed|2026-12-01 10:00:00" "$out"
has "speed-profile" "com.app.b|speed-profile|2026-12-02 10:00:00" "$out"
has "แพ็กเกจที่ไม่ได้ติดตั้ง = unknown + lut ว่าง" "com.android.vending|unknown|" "$out"
eq "ไม่ซ้ำ oakhen" 1 "$(echo "$out" | grep -c '^com.geely.ex2.tools|')"

echo "2) next เลือกตัวที่ไม่ใช่ speed ตัวแรก, ตั้ง threads แล้วคืนค่าเดิม"
reset; echo 4 > "$FAKE/prop_dalvik.vm.dex2oat-threads"
out=$(run next)
has "ผล AOT_DONE oakhen (fixed ตัวแรก)" "AOT_DONE com.geely.ex2.tools speed " "$out"
eq "compile ตัวเดียว" "compile com.geely.ex2.tools speed;" "$(calls)"
eq "threads ตั้ง 2 แล้วคืน 4" "dalvik.vm.dex2oat-threads=2;dalvik.vm.dex2oat-threads=4;" "$(cat "$FAKE/props_set" | tr '\n' ';')"
has "state บันทึก" "com.geely.ex2.tools|2026-12-10 18:20:24|speed|" "$(cat "$AOT_DIR/aot_keep.state")"
has "log บันทึก" "|AOT_DONE com.geely.ex2.tools speed " "$(cat "$AOT_DIR/aot_keep.log")"
[ -d "$AOT_DIR/aot_keep.lock" ] && bad "lock ต้องถูกลบ" || ok "lock ถูกลบหลังจบ"
echo "  last:"; has "last = บรรทัดสุดท้ายของ log" "AOT_DONE com.geely.ex2.tools speed" "$(run last)"

echo "3) ตัวถัดไปเรียงตามลำดับ ไม่ซ้ำตัวเดิม (ตัวเดิมตอนนี้ status=speed)"
out=$(run next); has "gms" "AOT_DONE com.google.android.gms speed" "$out"
out=$(run next); has "app.b" "AOT_DONE com.app.b speed" "$out"
out=$(run next); has "app.c" "AOT_DONE com.app.c speed" "$out"
out=$(run next); eq "ครบ = AOT_NONE" "AOT_NONE" "$out"
eq "last = AOT_NONE" "AOT_NONE" "$(run last | sed -n 's/^[0-9]*|[^|]*|//p')"
eq "ไม่ compile อะไรเพิ่ม" 4 "$(wc -l < "$FAKE/calls" | tr -d ' ')"

echo "4) speed fail -> fallback quicken"
reset; pkg com.google.android.gms run-from-apk "2026-12-09 01:02:03"; pkg com.geely.ex2.tools speed "2026-12-10 18:20:24"
pkg com.app.b speed "x"; pkg com.app.c speed "x"
echo Failure > "$FAKE/result/com.google.android.gms.speed"
out=$(run next)
has "ได้ quicken" "AOT_DONE com.google.android.gms quicken" "$out"
eq "ลอง speed แล้ว quicken" "compile com.google.android.gms speed;compile com.google.android.gms quicken;" "$(calls)"
has "state quicken" "com.google.android.gms|2026-12-09 01:02:03|quicken|" "$(cat "$AOT_DIR/aot_keep.state")"

echo "5) ล้มทั้งคู่ = AOT_FAIL, ไม่ลองซ้ำ lastUpdateTime เดิม (status quicken/ยังไม่ speed ก็ไม่ลอง)"
reset; pkg com.google.android.gms run-from-apk "2026-12-09 01:02:03"; pkg com.geely.ex2.tools speed "t"
echo Failure > "$FAKE/result/com.google.android.gms.speed"; echo Failure > "$FAKE/result/com.google.android.gms.quicken"
out=$(run next); eq "AOT_FAIL" "AOT_FAIL com.google.android.gms" "$out"
has "state FAIL" "com.google.android.gms|2026-12-09 01:02:03|FAIL|" "$(cat "$AOT_DIR/aot_keep.state")"
: > "$FAKE/calls"
# เหลือ app.b ... ให้ speed ทั้งหมดก่อนเพื่อตรวจ
pkg com.app.b speed x; pkg com.app.c speed x; : > "$FAKE/calls"
out=$(run next); eq "ไม่ลองซ้ำ -> AOT_NONE" "AOT_NONE" "$out"
eq "ไม่เรียก compile เลย" "" "$(calls)"

echo "6) lastUpdateTime เปลี่ยน (แอปอัปเดต) -> ลองใหม่ และ state ไม่ซ้ำบรรทัด"
rm -f "$FAKE"/result/*; echo "2026-12-12 09:00:00" > "$FAKE/pkgs/com.google.android.gms/lut"
out=$(run next); has "ลองใหม่" "AOT_DONE com.google.android.gms speed" "$out"
eq "state gms 1 บรรทัด" 1 "$(grep -c '^com.google.android.gms|' "$AOT_DIR/aot_keep.state")"
has "state lut ใหม่" "com.google.android.gms|2026-12-12 09:00:00|speed|" "$(cat "$AOT_DIR/aot_keep.state")"

echo "7) lock"
reset; pkg com.google.android.gms run-from-apk "L"; pkg com.geely.ex2.tools speed "t"; pkg com.app.b speed x; pkg com.app.c speed x
mkdir "$AOT_DIR/aot_keep.lock"
out=$(run next); eq "lock สด -> AOT_BUSY" "AOT_BUSY" "$out"
eq "ไม่ compile" "" "$(calls)"
[ -d "$AOT_DIR/aot_keep.lock" ] && ok "BUSY ไม่ลบ lock ของคนอื่น" || bad "BUSY ลบ lock ของคนอื่น!"
has "last แจ้ง AOT_BUSY" "AOT_BUSY" "$(run last)"
touch -d '2 hours ago' "$AOT_DIR/aot_keep.lock"
out=$(run next); has "lock เก่า (stale) -> ทำต่อ" "AOT_DONE com.google.android.gms" "$out"
[ -d "$AOT_DIR/aot_keep.lock" ] && bad "lock ต้องถูกลบ" || ok "lock ถูกลบ"
# lock ระหว่างรันจริง
reset; pkg com.google.android.gms run-from-apk "L"; pkg com.geely.ex2.tools speed "t"; pkg com.app.b speed x; pkg com.app.c speed x
echo 3 > "$FAKE/sleep"
( run next >"$W/bg.out" ) & BG=$!
sleep 1
out=$(run next); eq "ระหว่างรัน: อีกตัวได้ AOT_BUSY" "AOT_BUSY" "$out"
has "ระหว่างรัน: last มี AOT_BUSY" "AOT_BUSY" "$(run last)"
wait $BG
has "ตัวแรกจบปกติ" "AOT_DONE com.google.android.gms" "$(cat "$W/bg.out")"
[ -d "$AOT_DIR/aot_keep.lock" ] && bad "lock ค้างหลังจบ" || ok "lock ถูกลบหลังจบ"
rm -f "$FAKE/sleep"
# dex2oat ของระบบรันอยู่
reset; pkg com.google.android.gms run-from-apk "L"; pkg com.geely.ex2.tools speed "t"
printf '#!/bin/sh\necho 1234\n' > "$BIN/pidof"; chmod +x "$BIN/pidof"
out=$(run next); eq "dex2oat รันอยู่ -> AOT_BUSY" "AOT_BUSY" "$out"
eq "ไม่ compile" "" "$(calls)"
[ -d "$AOT_DIR/aot_keep.lock" ] && bad "ไม่ควรสร้าง lock" || ok "ไม่สร้าง lock"
rm -f "$BIN/pidof"

echo "8) log หมุนทิ้งเมื่อเกิน ~200 บรรทัด"
reset; for p in com.google.android.gms com.geely.ex2.tools com.app.b com.app.c; do pkg $p speed x; done
i=0; while [ $i -lt 230 ]; do echo "1|d|AOT_NONE" >> "$AOT_DIR/aot_keep.log"; i=$((i+1)); done
run next >/dev/null
n=$(wc -l < "$AOT_DIR/aot_keep.log" | tr -d ' ')
[ "$n" -lt 150 ] && [ "$n" -gt 50 ] && ok "log เหลือ $n บรรทัด" || bad "log $n บรรทัด"

echo "9) ใช้ได้แม้ threads เดิมว่าง และไม่เขียนนอก AOT_DIR"
reset; pkg com.google.android.gms run-from-apk "L"; pkg com.geely.ex2.tools speed "t"; pkg com.app.b speed x; pkg com.app.c speed x
run next >/dev/null
eq "คืน threads ว่าง" "dalvik.vm.dex2oat-threads=2;dalvik.vm.dex2oat-threads=;" "$(cat "$FAKE/props_set" | tr '\n' ';')"
ls "$AOT_DIR" | tr '\n' ' ' | grep -q 'tmp' && bad "เหลือไฟล์ .tmp" || ok "ไม่มีไฟล์ .tmp ค้าง"

echo "10) abort: หยุด next + dex2oat เฉพาะตอนมี next/lock อยู่ · ไม่มี = ไม่ฆ่าอะไร"
reset
printf '#!/bin/sh\necho "$@" >> "$FAKE/kills"\n' > "$BIN/fakekill"; chmod +x "$BIN/fakekill"
printf '#!/bin/sh\necho "  4321 sh /data/local/tmp/aot_keep.sh next"\necho "  999 grep other"\n' > "$BIN/ps"
printf '#!/bin/sh\necho 777 778\n' > "$BIN/pidof"; chmod +x "$BIN/ps" "$BIN/pidof"
export AOT_KILL="$BIN/fakekill"; rm -f "$FAKE/kills"
out=$(run abort); eq "abort -> AOT_ABORT" "AOT_ABORT" "$out"
eq "ฆ่า next 4321 + dex2oat 777 778 เท่านั้น" "4321;777;778;" "$(cat "$FAKE/kills" 2>/dev/null | tr '\n' ';')"
has "log มี AOT_ABORT" "AOT_ABORT" "$(cat "$AOT_DIR/aot_keep.log")"
printf '#!/bin/sh\n:\n' > "$BIN/ps"; rm -f "$FAKE/kills"
out=$(run abort); eq "ไม่มี next/lock -> AOT_NOTHING" "AOT_NOTHING" "$out"
[ -f "$FAKE/kills" ] && bad "ไม่ควรฆ่าอะไร (dex2oat ของระบบ)" || ok "ไม่ฆ่า dex2oat ของระบบ"
mkdir -p "$AOT_DIR/aot_keep.lock"; rm -f "$FAKE/kills"
out=$(run abort); eq "มี lock แต่ ps ไม่เห็น next -> ยัง abort" "AOT_ABORT" "$out"
eq "ฆ่าเฉพาะ dex2oat" "777;778;" "$(cat "$FAKE/kills" | tr '\n' ';')"
rm -rf "$AOT_DIR/aot_keep.lock" "$BIN/ps" "$BIN/pidof" "$BIN/fakekill"; unset AOT_KILL

echo
[ $fail -eq 0 ] && echo "ผ่านทั้งหมด" || { echo "ล้มเหลว $fail ข้อ"; exit 1; }
