#!/usr/bin/env bash
# run_split_test.sh - end-to-end split-screen test on the emulator, driven through the OAKHEN app's web API:
#   POST http://127.0.0.1:8088/api/split   form: quick=1 | last=1 | end=1 | apps=pkg/cls|pkg/cls   header: x-token
# Probe apps: probe.a (relaunches when resized), probe.b, probe.c (handles configChanges: must NEVER be destroyed).
# Probes log lifecycle to logcat tag PROBE (e.g. "A onDestroy changing=true pid=123", "A onStop pid=...").
#
# Prerequisites (all must hold before running):
#   1. emulator running, and `bash _research-clone/emulator/emu_setup.sh --web` done (web token + :8088 forward)
#   2. freeform windows enabled on that emulator
#   3. probes installed: INSTALL=1 EMU_SERIAL=emulator-5600 bash devkit/test/split_probe/build_probes.sh
# Run:   EMU_SERIAL=emulator-5600 bash devkit/test/run_split_test.sh
# Exit:  0 = all passed · 1 = some failed · 2 = prerequisite missing (nothing was tested)
# Talks ONLY to EMU_SERIAL (must be emulator-<n>): a real car may be attached to the same adb server.
# Tap coordinates are for this AVD (1920x1080, 160dpi).

if ! [[ "${EMU_SERIAL:-}" =~ ^emulator-[0-9]+$ ]]; then
  echo "!!! EMU_SERIAL must be set to an emulator serial, e.g. EMU_SERIAL=emulator-5600 (got '${EMU_SERIAL:-}')"
  exit 2
fi
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
. "$REPO/_research-clone/emulator/env.sh"

TOK="$(tr -d '\r\n' < "$EMU/build/web_token.txt" 2>/dev/null)"
[ -n "$TOK" ] || { echo "!!! no web token at $EMU/build/web_token.txt - run: bash _research-clone/emulator/emu_setup.sh --web"; exit 2; }
for p in probe.a probe.b probe.c; do
  adbe shell pm path "$p" 2>/dev/null | tr -d '\r' | grep -q '^package:' \
    || { echo "!!! $p is not installed on $EMU_SERIAL - run: INSTALL=1 EMU_SERIAL=$EMU_SERIAL bash devkit/test/split_probe/build_probes.sh"; exit 2; }
done
adbe forward tcp:8088 tcp:8088 >/dev/null

PASS=0; FAIL=0
ok()  { PASS=$((PASS+1)); echo "  PASS  $1"; }
bad() { FAIL=$((FAIL+1)); echo "  FAIL  $1   (got: $2)"; }

api()   { curl -s -m 10 -H "x-token: $TOK" -d "$1" http://127.0.0.1:8088/api/split; }
tap()   { adbe shell input tap "$1" "$2"; }
# แตะแอพใน picker ตามชื่อ (ไม่ใช้พิกัดตายตัว): picker (SlotPicker) เรียงแอพตามชื่อ (ไม่สนตัวพิมพ์) เป็นตาราง 5 คอลัมน์บน AVD นี้
# และไม่แสดงแอพตัวเอง + แอพที่อยู่ช่องซ้าย → หาลำดับจาก GET /api/apps แล้วคำนวณจุดกึ่งกลางเซลล์
# (uiautomator ใช้ไม่ได้: หน้าต่าง picker ไม่มี root node / "could not get idle state") · $1 = ชื่อที่จะแตะ · $2.. = ชื่อที่ต้องตัดออก
# เซลล์: คอลัมน์ x = 1076 + 168*col · แถว y = 186 + 147*row (วัดจากภาพจอ 1920x1080 160dpi) · คืน 1 ถ้าไม่พบชื่อ
tap_picker() {
  local want="$1"; shift
  local xy
  xy="$(curl -s -m 10 -H "x-token: $TOK" http://127.0.0.1:8088/api/apps | py -X utf8 -c "
import sys,json
want=sys.argv[1]; skip=set(sys.argv[2:])|{'EX2 BY OAKHEN'}
l=sorted([x for x in json.load(sys.stdin) if x not in skip],key=lambda x:x.lower())
i=l.index(want)
print(1076+168*(i%5),186+147*(i//5))
" "$want" "$@" 2>/dev/null)"
  [ -n "$xy" ] || return 1
  adbe shell input tap $xy
}
# tasks: one line per task "taskId pkg mode left top right bottom visible" (mode = windowing mode of its stack)
tasks() {
  adbe shell am stack list | tr -d '\r' | awk '
    /^Stack id=/ { mode = "" }
    /mWindowingMode=/ && mode == "" { m = $0; sub(/.*mWindowingMode=/, "", m); sub(/[^a-z].*/, "", m); mode = m }
    /taskId=[0-9]+:/ {
      s = $0; sub(/.*taskId=/, "", s); tid = s; sub(/:.*/, "", tid)
      c = s; sub(/^[0-9]+: */, "", c); pkg = c; sub(/\/.*/, "", pkg)
      l = 0; t = 0; r = 0; bt = 0
      if (match($0, /bounds=\[[-0-9]+,[-0-9]+\]\[[-0-9]+,[-0-9]+\]/)) {
        x = substr($0, RSTART, RLENGTH); gsub(/[^-0-9]+/, " ", x); split(x, n, " ")
        l = n[1]; t = n[2]; r = n[3]; bt = n[4]
      }
      v = "?"; if (match($0, /visible=[a-z]+/)) v = substr($0, RSTART+8, RLENGTH-8)
      print tid, pkg, mode, l, t, r, bt, v
    }'
}
ptask()  { tasks | awk -v p="$1" '$2 == p { print; exit }'; }
nofree() { [ -z "$(tasks | awk '$3 == "freeform"')" ]; }
near()   { [ -n "$1" ] && awk -v a="$1" -v b="$2" -v t="$3" 'BEGIN { d = a - b; if (d < 0) d = -d; exit !(d <= t) }'; }
# pt_geom <pkg> <mode> <L> <R> <T> <B>  (ptask must exist with that mode; a "-" skips a field; tolerance 12 px)
pt_geom() {
  local line tid pkg m l t r b v
  line="$(ptask "$1")"; [ -n "$line" ] || return 1
  read -r tid pkg m l t r b v <<< "$line"
  [ "$m" = "$2" ] || return 1
  [ "$3" = - ] || near "$l" "$3" 12 || return 1
  [ "$4" = - ] || near "$r" "$4" 12 || return 1
  [ "$5" = - ] || near "$t" "$5" 12 || return 1
  [ "$6" = - ] || near "$b" "$6" 12 || return 1
  return 0
}
# wait_for "<shell condition>" <timeout_s>: poll every 0.3 s, returns 0 once the condition is true
wait_for() {
  local cond="$1" n i=0
  n="$(awk -v t="$2" 'BEGIN { printf "%d", t / 0.3 }')"
  while :; do
    eval "$cond" && return 0
    [ "$i" -ge "$n" ] && return 1
    sleep 0.3; i=$((i+1))
  done
}
expect_wait() { if wait_for "$2" "$3"; then ok "$1"; else bad "$1" "$(tasks | tr '\n' ';')"; fi; }
reset() {
  for p in probe.a probe.b probe.c; do adbe shell am force-stop "$p" >/dev/null; done
  adbe shell input keyevent KEYCODE_HOME >/dev/null
  sleep 1
}
# lifecount <pattern>: matching lines in logcat tag PROBE since the last clear
lifecount() { adbe logcat -d -s PROBE 2>/dev/null | tr -d '\r' | grep -c "$1"; }
# crashes: non-header lines of the crash buffer (must be empty)
crashes() { adbe logcat -d -b crash 2>/dev/null | tr -d '\r' | grep -v '^---------' | grep .; }
newtest() { adbe logcat -c; adbe logcat -b crash -c; }
check_crashes() {
  local c; c="$(crashes | head -3)"
  if [ -z "$c" ]; then ok "$1: crash buffer empty"; else bad "$1: crash buffer empty" "$(echo "$c" | tr '\n' ' ')"; fi
}
cleanup() { api "end=1" >/dev/null 2>&1; reset >/dev/null 2>&1; }
trap cleanup EXIT

# ---- T1 quick split --------------------------------------------------------------------------------
t1() {
  echo "== T1 quick split: probe.a shrinks to the left half"
  newtest; reset
  adbe shell am start -n probe.a/probe.a.ProbeActivity >/dev/null; sleep 2.5
  B="$(api "quick=1")"
  echo "$B" | grep -q '"ok":true' && ok "api quick=1 returns ok" || bad "api quick=1 returns ok" "$B"
  expect_wait "probe.a freeform L0 R960 T24 B1024" 'pt_geom probe.a freeform 0 960 24 1024' 10
  sleep 1
  n="$(lifecount "A onDestroy")"
  [ "$n" -le 1 ] && ok "A onDestroy <= 1 (got $n)" || bad "A onDestroy <= 1" "$n"
  o="$(tasks | awk '$2 ~ /^probe\./ && $2 != "probe.a" { k++ } END { print k + 0 }')"
  [ "$o" -eq 0 ] && ok "no other probe window" || bad "no other probe window" "$(tasks | tr '\n' ';')"
  sb="$(adbe shell dumpsys window windows | tr -d '\r' | grep -c SplitBackdropActivity)"
  [ "$sb" -eq 0 ] && ok "no leftover SplitBackdropActivity window" || bad "no leftover SplitBackdropActivity window" "$sb"
  check_crashes T1
}

# ---- T2 pick app -----------------------------------------------------------------------------------
t2() {
  echo "== T2 pick app: ProbeB fills the right half (continues from T1 picker)"
  a0="$(lifecount "A onStop")"
  tap_picker ProbeB ProbeA || bad "ProbeB found in /api/apps" "api"
  expect_wait "probe.b freeform L960 R1920" 'pt_geom probe.b freeform 960 1920 - -' 10
  sleep 1
  pt_geom probe.a freeform 0 960 24 1024 && ok "probe.a bounds unchanged" || bad "probe.a bounds unchanged" "$(ptask probe.a)"
  b="$(lifecount "B onDestroy")"
  [ "$b" -eq 0 ] && ok "B onDestroy == 0 (got $b)" || bad "B onDestroy == 0" "$b"
  a1="$(lifecount "A onStop")"
  [ "$a1" -le "$a0" ] && ok "A onStop not increased (before $a0, after $a1)" || bad "A onStop not increased" "before $a0, after $a1"
  check_crashes T2
}

# ---- T3 close right pane with its X ----------------------------------------------------------------
t3() {
  echo "== T3 close right pane with its X: probe.a goes fullscreen"
  wait_for 'bars_ge 2' 8 || echo "   (pane bars not up: $(bars))"
  tap 1475 47
  t3_ok() {
    [ -z "$(ptask probe.b)" ] || return 1
    pt_geom probe.a fullscreen 0 1920 - - || return 1
    local h; h="$(ptask probe.a | awk '{ print $7 - $5 }')"
    [ -n "$h" ] && [ "$h" -ge 1000 ] && [ "$h" -le 1080 ]
  }
  expect_wait "probe.b gone, probe.a fullscreen W1920 H1000..1080" t3_ok 10
  sleep 1
  pin="$(tasks | awk '$3 == "pinned" { k++ } END { print k + 0 }')"
  [ "$pin" -eq 0 ] && ok "probe.a not in PINNED mode" || bad "probe.a not in PINNED mode" "$(tasks | tr '\n' ';')"
  # the home page (TeslaHomeActivity) is an app window of com.geely.ex2.tools now, so count only OVERLAY windows: no leftover pane bars, <= 2 overlays (the menu box + its divider)
  sleep 1
  ov="$(adbe shell dumpsys window windows | tr -d '\r' | grep -c 'mAttrs=.*APPLICATION_OVERLAY')"
  [ "$(bars)" -eq 0 ] && ok "no leftover pane bars" || bad "no leftover pane bars" "$(bars)"
  [ "$ov" -le 3 ] && ok "overlay windows <= 3 (got $ov)" || bad "overlay windows <= 3" "$ov"
  check_crashes T3
}

# ---- T4 last pair ----------------------------------------------------------------------------------
t4() {
  echo "== T4 last pair: left pane closed, probe.b goes fullscreen"
  newtest; reset
  B="$(api "last=1")"
  echo "$B" | grep -q '"ok":true' && ok "api last=1 returns ok" || bad "api last=1 returns ok" "$B"
  expect_wait "probe.a freeform left half, probe.b freeform right half" \
    'pt_geom probe.a freeform 0 960 - - && pt_geom probe.b freeform 960 1920 - -' 12
  wait_for 'bars_ge 2' 8 || echo "   (pane bars not up: $(bars))"
  tap 515 47
  expect_wait "probe.a gone, probe.b fullscreen" '[ -z "$(ptask probe.a)" ] && pt_geom probe.b fullscreen - - - -' 10
  check_crashes T4
}

# ---- T5 picker close -------------------------------------------------------------------------------
t5() {
  echo "== T5 picker close: probe.b returns fullscreen"
  newtest; reset
  adbe shell am start -n probe.b/probe.b.ProbeActivity >/dev/null; sleep 2.5
  B="$(api "quick=1")"
  echo "$B" | grep -q '"ok":true' && ok "api quick=1 returns ok" || bad "api quick=1 returns ok" "$B"
  sleep 3.5
  tap 1843 64
  expect_wait "probe.b fullscreen, no freeform task remains" 'pt_geom probe.b fullscreen - - - - && nofree' 10
  check_crashes T5
}

# ---- T6 configChanges app never destroyed -----------------------------------------------------------
t6() {
  echo "== T6 configChanges app (probe.c) is never destroyed"
  newtest; reset
  adbe shell am start -n probe.c/probe.c.ProbeActivity >/dev/null; sleep 2.5
  B="$(api "quick=1")"
  echo "$B" | grep -q '"ok":true' && ok "api quick=1 returns ok" || bad "api quick=1 returns ok" "$B"
  sleep 3.5
  tap 1843 64
  sleep 4
  d="$(lifecount "C onDestroy")"
  [ "$d" -eq 0 ] && ok "C onDestroy == 0 (got $d)" || bad "C onDestroy == 0" "$d"
  c="$(lifecount "C onCreate")"
  [ "$c" -eq 1 ] && ok "C onCreate == 1 (got $c)" || bad "C onCreate == 1" "$c"
  check_crashes T6
}

# ---- T7 three panes --------------------------------------------------------------------------------
t7() {
  echo "== T7 three panes (legacy apps=...): lefts 0/640/1280, then end=1"
  newtest; reset
  B="$(api "apps=probe.a/probe.a.ProbeActivity|probe.b/probe.b.ProbeActivity|probe.c/probe.c.ProbeActivity")"
  echo "$B" | grep -q '"ok":true' && ok "api apps=a|b|c returns ok" || bad "api apps=a|b|c returns ok" "$B"
  t7_ok() {
    set -- $(tasks | awk '$3 == "freeform" { print $4 }' | sort -n)
    [ "$#" -eq 3 ] && near "$1" 0 12 && near "$2" 640 12 && near "$3" 1280 12
  }
  expect_wait "3 freeform panes, lefts ~0/640/1280" t7_ok 12
  B="$(api "end=1")"
  echo "$B" | grep -q '"ok":true' && ok "api end=1 returns ok" || bad "api end=1 returns ok" "$B"
  expect_wait "no freeform task remains after end=1" nofree 10
  check_crashes T7
}

# ---- T8 bad args -----------------------------------------------------------------------------------
t8() {
  echo "== T8 bad args"
  B="$(api "bad=1")"
  echo "$B" | grep -q 'error' && ok "api bad=1 returns error JSON" || bad "api bad=1 returns error JSON" "$B"
  check_crashes T8
}

# ---- resume helpers (floating "split again" island = overlay window Wx80 px at 160 dpi) ------------
btn_up()   { adbe shell dumpsys window windows | tr -d '\r' | grep -qE '\([0-9]+x80\).*APPLICATION_OVERLAY'; }   # เกาะ "แบ่งจอเดิม" (SplitResume): สูง 80px = ISLAND_BODY_H 56 + โค้ง 12x2 · กว้างตามข้อความ
btn_down() { ! btn_up; }
# number of pane bars (the [back][X] overlays, 140x36 px at 160 dpi) on screen
bars() { adbe shell dumpsys window windows | tr -d '
' | grep -c '(140x36).*APPLICATION_OVERLAY'; }
bars_ge() { [ "$(bars)" -ge "$1" ]; }
a_b_split() { pt_geom probe.a freeform 0 960 - - && pt_geom probe.b freeform 960 1920 - -; }
# both panes freeform side by side AND both stacks visible (probe.b not buried under a fullscreen app)
a_b_visible() { a_b_split && [ "$(ptask probe.a | awk '{print $8}')" = true ] && [ "$(ptask probe.b | awk '{print $8}')" = true ]; }
start_pair() {
  api "end=1" >/dev/null; newtest; reset
  B="$(api "apps=probe.a/probe.a.ProbeActivity|probe.b/probe.b.ProbeActivity")"
  echo "$B" | grep -q '"ok":true' || echo "   (apps=a|b -> $B)"
  wait_for a_b_visible 14 || echo "   (pair not up: $(tasks | tr '\n' ';'))"
  sleep 3.5   # past the 3 s launch grace of the watcher
}

# ---- T9 split covered by a fullscreen app: button shows, coming back re-splits by itself ------------
t9() {
  echo "== T9 covered by probe.c: floating button, back to probe.a -> split again by itself"
  start_pair
  adbe shell am start -n probe.c/probe.c.ProbeActivity >/dev/null
  expect_wait "probe.c fullscreen on top of the split" 'pt_geom probe.c fullscreen 0 1920 - -' 8
  expect_wait "floating button shows (covered, pending)" btn_up 8
  adbe shell am start -n probe.a/probe.a.ProbeActivity >/dev/null
  t0=$(date +%s.%N)
  expect_wait "probe.a back -> a|b split again, probe.b visible (auto, <= 8 s)" a_b_visible 8
  echo "   (back -> split restored in $(awk -v a="$t0" -v b="$(date +%s.%N)" 'BEGIN { printf "%.1f", b - a }') s)"
  expect_wait "floating button gone after the split is back" btn_down 6
  check_crashes T9
}

# ---- T10 Home ends the split: button shows, coming back to probe.a re-splits -------------------------
t10() {
  echo "== T10 Home: split ends, button shows; open probe.a -> split again by itself"
  start_pair
  adbe shell input keyevent KEYCODE_HOME >/dev/null
  expect_wait "split ended (no freeform) + button shows" 'nofree && btn_up' 10
  adbe shell am start -n probe.a/probe.a.ProbeActivity >/dev/null
  t0=$(date +%s.%N)
  expect_wait "probe.a fullscreen -> a|b split again (auto, <= 8 s)" a_b_visible 8
  echo "   (back -> split restored in $(awk -v a="$t0" -v b="$(date +%s.%N)" 'BEGIN { printf "%.1f", b - a }') s)"
  expect_wait "floating button gone after the split is back" btn_down 6
  # loop guard: end it by Home again + come back again - still allowed (user action each time), never an endless cycle
  sleep 4
  check_crashes T10
}

# ---- T11 user closes the split (X): never auto-split afterwards -------------------------------------
t11() {
  echo "== T11 X (user closes): back to probe.a does NOT split"
  start_pair
  wait_for 'bars_ge 2' 8 || echo "   (pane bars not up: $(bars))"
  tap 1475 47   # X of the right pane -> probe.a goes fullscreen
  expect_wait "probe.b gone, probe.a fullscreen" '[ -z "$(ptask probe.b)" ] && pt_geom probe.a fullscreen - - - -' 10
  adbe shell input keyevent KEYCODE_HOME >/dev/null; sleep 1.5
  adbe shell am start -n probe.c/probe.c.ProbeActivity >/dev/null; sleep 1.5
  adbe shell am start -n probe.a/probe.a.ProbeActivity >/dev/null
  sleep 6
  nofree && ok "no freeform window after returning to probe.a" || bad "no freeform window after returning to probe.a" "$(tasks | tr '\n' ';')"
  btn_down && ok "no floating button" || bad "no floating button" "button up"
  check_crashes T11
  echo "== T11b end=1 (user ends): back to probe.a does NOT split"
  start_pair
  api "end=1" >/dev/null
  expect_wait "no freeform after end=1" nofree 10
  adbe shell am start -n probe.c/probe.c.ProbeActivity >/dev/null; sleep 2
  adbe shell am start -n probe.a/probe.a.ProbeActivity >/dev/null
  sleep 6
  nofree && btn_down && ok "no auto split and no button after end=1" || bad "no auto split and no button after end=1" "$(tasks | tr '\n' ';')"
  check_crashes T11b
}

# ---- T12 last=1 and the voice command "แบ่งจอเดิม" -------------------------------------------------------
t12() {
  echo "== T12 last=1 and voice \"แบ่งจอเดิม\" bring the last pair back"
  start_pair
  api "end=1" >/dev/null
  expect_wait "ended" nofree 10
  B="$(api "last=1")"
  echo "$B" | grep -q '"ok":true' && ok "api last=1 returns ok" || bad "api last=1 returns ok" "$B"
  expect_wait "last=1 -> a|b split" a_b_visible 12
  api "end=1" >/dev/null
  expect_wait "ended again" nofree 10
  adbe logcat -c
  adbe shell am broadcast -n com.geely.ex2.tools/com.oakhen.ex2dev.VhalProbe --es said "แบ่งจอเดิม" >/dev/null
  expect_wait "voice (VoiceCmd) 'แบ่งจอเดิม' -> a|b split" a_b_visible 12
  api "end=1" >/dev/null
  expect_wait "ended again" nofree 10
  adbe shell am broadcast -n com.geely.ex2.tools/com.oakhen.ex2dev.VhalProbe --es saidva "กลับไปแบ่งจอ" >/dev/null
  expect_wait "voice (VoiceAssistant) 'กลับไปแบ่งจอ' -> a|b split" a_b_visible 14
  api "end=1" >/dev/null
  expect_wait "ended again" nofree 10
  adbe shell am broadcast -n com.geely.ex2.tools/com.oakhen.ex2dev.VhalProbe --es said "แบ่งจอเหมือนเดิม" >/dev/null
  expect_wait "voice 'แบ่งจอเหมือนเดิม' -> a|b split" a_b_visible 12
  check_crashes T12
}

# ---- T13 opening OAKHEN's SettingsActivity (same package as the home page) must NOT end the split ----
t13() {
  echo "== T13 SettingsActivity over the split: split stays (button shows), back -> a|b restored"
  start_pair
  adbe shell am start -n com.geely.ex2.tools/com.oakhen.ex2dev.SettingsActivity >/dev/null
  sleep 5
  [ -n "$(adbe shell dumpsys activity activities | tr -d '\r' | grep -m1 'mResumedActivity.*SettingsActivity')" ] && ok "SettingsActivity on top" || bad "SettingsActivity on top" "$(tasks | tr '\n' ';')"
  [ -n "$(ptask probe.a)" ] && [ -n "$(ptask probe.b)" ] && pt_geom probe.a freeform 0 960 - - && ok "split not ended (probe.a still freeform left)" || bad "split not ended" "$(tasks | tr '\n' ';')"
  adbe shell am start -n probe.a/probe.a.ProbeActivity >/dev/null
  expect_wait "back to probe.a -> a|b visible again" a_b_visible 10
  check_crashes T13
}

t1; t2; t3; t4; t5; t6; t7; t8; t9; t10; t11; t12; t13
echo "RESULT: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ] || exit 1
exit 0
