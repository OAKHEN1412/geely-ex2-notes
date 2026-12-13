#!/system/bin/sh
# AotKeeper (OAKHEN AotKeeper.java) -- keep apps AOT-compiled on the head unit.
# JIT is off (dalvik.vm.usejit=false), so any app left at speed-profile / run-from-apk after an install or update
# runs interpreted and is very slow. This compiles ONE package per `next` call: `cmd package compile -m speed -f`,
# then `-m quicken -f` if speed fails (quicken keeps a vdex, so no verify on every process start).
#
#   aot_keep.sh status   one line per target: pkg|<dexopt status>|<lastUpdateTime>
#   aot_keep.sh next     compile the first target that is not "speed" and not yet tried for its current lastUpdateTime.
#                        Last stdout line: AOT_DONE <pkg> <filter> <sec>s | AOT_FAIL <pkg> | AOT_NONE | AOT_BUSY
#                        Takes minutes (up to ~8 on failure): AotKeeper starts it detached (setsid nohup ... &).
#   aot_keep.sh abort    stop a running `next` (AotKeeper calls it when the gear leaves P): SIGTERM the `next` script (its trap
#                        restores dex2oat-threads + lock; nothing is recorded, so that package is retried next time in P)
#                        and SIGTERM every dex2oat alive meanwhile (`next` refuses to start when one already exists, so any
#                        dex2oat seen while we hold the lock started after us). Kills nothing if no `next` / lock is present.
#   aot_keep.sh last     last result line of the log (epoch|date|AOT_...) + AOT_BUSY if a run still holds the lock
#
# Runs as root in /system/bin/sh (mksh + toybox, Android 9): no awk, no bash-isms, no `local`.
# Writes only inside $AOT_DIR (/data/local/tmp): aot_keep.state, aot_keep.log, aot_keep.lock/, aot_keep.dump* (temp).
#   aot_keep.state  pkg|lastUpdateTime|filter that worked or FAIL|seconds   (one line per pkg: do not retry the same build)
#   aot_keep.log    epoch|YYYY-MM-DD HH:MM:SS|AOT_... (rotated at ~200 lines)
# Pushed by tools/deploy_car.sh. Undo: delete these files (compiled code can be reset with `cmd package compile --reset <pkg>`).

# third-party apps (pm list packages -3) are always targets; these are added on top
FIXED="com.geely.ex2.tools com.google.android.gms com.google.android.gsf com.android.vending com.flyme.auto.launcher com.android.systemui"

AOT_DIR=${AOT_DIR:-/data/local/tmp}
STATE=$AOT_DIR/aot_keep.state
LOG=$AOT_DIR/aot_keep.log
LOCK=$AOT_DIR/aot_keep.lock
STALE_SEC=1800
LOG_MAX=200
THREADS=2

now() { date +%s; }
stamp() { date '+%Y-%m-%d %H:%M:%S'; }
# dots of a package name -> \. for use in a sed/grep regex
rx() { printf '%s' "$1" | sed 's/\./\\./g'; }

targets() {
  SEEN=" "
  for p in $FIXED $(pm list packages -3 2>/dev/null | tr -d '\r' | sed -n 's/^package://p'); do
    case "$SEEN" in *" $p "*) continue;; esac
    SEEN="$SEEN$p "
    echo "$p"
  done
}

# info <pkg> -> sets ST (status of the first arm64/arm line under "Dexopt state:" for that package) and LUT (lastUpdateTime)
info() {
  # dumpsys of big apps (Maps, GMS, Google app) is too large for a shell variable passed to printf
  # ("Argument list too long" -> empty LUT -> package silently skipped), so work on files.
  PE=$(rx "$1"); DF=$AOT_DIR/aot_keep.dump
  dumpsys package "$1" 2>/dev/null | tr -d '\r' > "$DF"
  LUT=$(sed -n 's/^ *lastUpdateTime=//p' "$DF" | head -n 1)
  sed -n '/^ *Dexopt state:/,/^[^ ]/p' "$DF" > "$DF.dex"
  sed -n "/^ *\[$PE\] *\$/,/^ *\[/{ /^ *\[/!p; }" "$DF.dex" > "$DF.blk"
  [ -s "$DF.blk" ] || cp "$DF.dex" "$DF.blk"
  ST=$(grep -E -m1 '^ *(arm64|arm):' "$DF.blk" | sed -n 's/.*\[status=\([^]]*\)\].*/\1/p')
  rm -f "$DF" "$DF.dex" "$DF.blk"
  [ -n "$ST" ] || ST=unknown
}

lock_age() { m=$(stat -c %Y "$LOCK" 2>/dev/null) || m=; [ -n "$m" ] && echo $(( $(now) - m )) || echo 0; }
lock_held() { [ -d "$LOCK" ] && [ "$(lock_age)" -lt "$STALE_SEC" ]; }
acquire() {
  mkdir "$LOCK" 2>/dev/null && return 0
  if [ -d "$LOCK" ] && [ "$(lock_age)" -ge "$STALE_SEC" ]; then
    rmdir "$LOCK" 2>/dev/null
    mkdir "$LOCK" 2>/dev/null && return 0
  fi
  return 1
}

THR_SET=0; THR_OLD=
cleanup() {
  if [ "$THR_SET" = 1 ]; then setprop dalvik.vm.dex2oat-threads "$THR_OLD"; THR_SET=0; fi
  rmdir "$LOCK" 2>/dev/null
}

log() {   # log <text>: append, rotate
  echo "$(now)|$(stamp)|$1" >> "$LOG"
  n=$(wc -l < "$LOG" 2>/dev/null | tr -d ' ')
  if [ -n "$n" ] && [ "$n" -gt "$LOG_MAX" ]; then
    tail -n $((LOG_MAX / 2)) "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
  fi
}

tried() {   # tried <pkg> <lut>
  [ -f "$STATE" ] && grep -q "^$(rx "$1")|$(rx "$2")|" "$STATE"
}

record() {   # record <pkg> <lut> <filter|FAIL> <sec>
  if [ -f "$STATE" ]; then grep -v "^$(rx "$1")|" "$STATE" > "$STATE.tmp"; mv "$STATE.tmp" "$STATE"; fi
  echo "$1|$2|$3|$4" >> "$STATE"
}

cmd_status() {
  for p in $(targets); do
    info "$p"
    echo "$p|$ST|$LUT"
  done
}

cmd_last() {
  [ -f "$LOG" ] && tail -n 1 "$LOG"
  lock_held && echo AOT_BUSY
  return 0
}

KILL=${AOT_KILL:-kill}
cmd_abort() {
  NP=$(ps -A -o PID,ARGS 2>/dev/null | grep '[a]ot_keep.sh next' | sed -n 's/^ *\([0-9][0-9]*\) .*/\1/p')
  if [ -z "$NP" ] && ! lock_held; then echo AOT_NOTHING; return 0; fi
  for q in $NP; do $KILL "$q" 2>/dev/null; done
  for q in $(pidof dex2oat 2>/dev/null); do $KILL "$q" 2>/dev/null; done
  log AOT_ABORT
  echo AOT_ABORT
}

cmd_next() {
  if pidof dex2oat >/dev/null 2>&1 || ! acquire; then echo AOT_BUSY; return 0; fi
  trap cleanup EXIT
  trap 'exit 1' HUP INT TERM
  for p in $(targets); do
    info "$p"
    [ -n "$LUT" ] || continue            # not installed
    [ "$ST" = speed ] && continue
    tried "$p" "$LUT" && continue
    THR_OLD=$(getprop dalvik.vm.dex2oat-threads)
    setprop dalvik.vm.dex2oat-threads $THREADS
    THR_SET=1
    t0=$(now); F=
    out=$(cmd package compile -m speed -f "$p" 2>&1)
    case "$out" in
      *Success*) F=speed;;
      *) out=$(cmd package compile -m quicken -f "$p" 2>&1)
         case "$out" in *Success*) F=quicken;; esac;;
    esac
    secs=$(( $(now) - t0 ))
    setprop dalvik.vm.dex2oat-threads "$THR_OLD"; THR_SET=0
    if [ -n "$F" ]; then
      record "$p" "$LUT" "$F" "$secs"
      log "AOT_DONE $p $F ${secs}s"
      echo "AOT_DONE $p $F ${secs}s"
    else
      record "$p" "$LUT" FAIL "$secs"
      log "AOT_FAIL $p"
      echo "AOT_FAIL $p"
    fi
    return 0
  done
  log AOT_NONE
  echo AOT_NONE
}

case "$1" in
  status) cmd_status;;
  next) cmd_next;;
  last) cmd_last;;
  abort) cmd_abort;;
  *) echo "usage: aot_keep.sh status|next|last|abort"; exit 2;;
esac
