#!/usr/bin/env bash
# MovieProfile tests (pure Java + real script execution under sh with fake sysfs/props/settings). No car/android.jar.
#   bash devkit/test/run_movie_test.sh      (JDK_BIN=/path/to/jdk/bin optional)
set -e
R="${REPO:-$(cd "$(dirname "$0")/../.." && pwd)}"
J="${JDK_BIN:-$R/_build/toolchain/jdk-17.0.20.1+1/bin}"
if [ ! -x "$J/javac.exe" ] && [ ! -x "$J/javac" ]; then J="$(dirname "$(command -v javac)")"; fi
JAVAC="$J/javac"; JAVA="$J/java"
[ -x "$J/javac.exe" ] && JAVAC="$J/javac.exe" && JAVA="$J/java.exe"
W="$R/_build/test_movie"; rm -rf "$W"; mkdir -p "$W/out"
"$JAVAC" -encoding UTF-8 -d "$W" "$R/devkit/src/com/oakhen/ex2dev/MovieProfile.java" "$R/devkit/test/com/oakhen/ex2dev/MovieProfileTest.java"
CP="$W"; [ -x "$J/javac.exe" ] && CP="$(cygpath -w "$W")"
"$JAVA" -Dfile.encoding=UTF-8 -cp "$CP" com.oakhen.ex2dev.MovieProfileTest
OUTD="$W/out"; [ -x "$J/javac.exe" ] && OUTD="$(cygpath -w "$W/out")"
"$JAVA" -cp "$CP" com.oakhen.ex2dev.MovieProfileTest dump "$OUTD"

echo "== real script execution (sh) =="
FAILS=0
ck() { if [ "$2" = "$3" ]; then echo "  ok   $1"; else echo "  FAIL $1 (got [$2] want [$3])"; FAILS=$((FAILS+1)); fi; }
T="$(mktemp -d)"
mkdir -p "$T/sys/class/devfreq/gpu" "$T/props" "$T/set"
printf '%s\n' "simple_ondemand userspace performance" > "$T/sys/class/devfreq/gpu/governor"
printf '%s' "keepme" > "$T/props/sys.movie.test"            # prop2 deliberately absent (empty)
printf '%s' "1" > "$T/set/global_wifi_sleep_policy"           # system:movie_new_key absent (null)
ST="$T/state"
xf() { sed -e "s#/data/local/tmp/ex2movie.state#$ST#g" -e "s#/sys/#$T/sys/#g" "$W/out/$1"; }
{
cat <<STUBS
getprop() { if [ -f "$T/props/\$1" ]; then cat "$T/props/\$1"; echo; fi; }
setprop() { printf '%s' "\$2" > "$T/props/\$1"; }
settings() { case "\$1" in
  get) if [ -f "$T/set/\$2_\$3" ]; then cat "$T/set/\$2_\$3"; echo; else echo null; fi;;
  put) printf '%s' "\$4" > "$T/set/\$2_\$3";;
  delete) rm -f "$T/set/\$2_\$3";; esac; }
STUBS
} > "$T/stubs.sh"
{ cat "$T/stubs.sh"; xf enter.sh; } > "$T/enter_run.sh"
{ cat "$T/stubs.sh"; xf exit.sh; } > "$T/exit_run.sh"
gov() { head -n1 "$T/sys/class/devfreq/gpu/governor"; }
pv() { [ -f "$T/props/$1" ] && cat "$T/props/$1"; true; }
sv() { if [ -f "$T/set/$1" ]; then cat "$T/set/$1"; else echo "<absent>"; fi; }

ck "exit with no STATE" "$(sh "$T/exit_run.sh")" "MOVIE_NOSTATE"
OUT="$(sh "$T/enter_run.sh")"
ck "enter prints SKIP for missing file" "$(echo "$OUT" | grep -c 'SKIP missing')" "1"
ck "enter ends MOVIE_ON" "$(echo "$OUT" | tail -n1)" "MOVIE_ON"
ck "file changed" "$(gov)" "performance"
ck "prop1 changed" "$(pv sys.movie.test)" "1"
ck "prop2 set" "$(pv sys.movie.empty)" "on"
ck "setting changed" "$(sv global_wifi_sleep_policy)" "2"
ck "new setting set" "$(sv system_movie_new_key)" "5"
ck "STATE has 5 lines (missing file skipped)" "$(wc -l < "$ST" | tr -d ' ')" "5"
cp "$ST" "$T/state1"
sh "$T/enter_run.sh" >/dev/null
ck "second enter leaves STATE identical (originals not overwritten)" "$(cmp -s "$ST" "$T/state1" && echo same || echo diff)" "same"
ck "STATE keeps original governor list" "$(grep -c 'simple_ondemand userspace performance' "$ST")" "1"
ck "STATE lines have 4 tab fields" "$(awk -F'\t' 'NF!=4{b++} END{print b+0}' "$ST")" "0"
OUT="$(sh "$T/exit_run.sh")"
ck "exit ends MOVIE_OFF" "$(echo "$OUT" | tail -n1)" "MOVIE_OFF"
ck "file restored (whole line)" "$(gov)" "simple_ondemand userspace performance"
ck "prop1 restored" "$(pv sys.movie.test)" "keepme"
ck "prop2 restored to empty" "$(pv sys.movie.empty)" ""
ck "setting restored" "$(sv global_wifi_sleep_policy)" "1"
ck "null setting deleted" "$(sv system_movie_new_key)" "<absent>"
ck "STATE removed" "$([ -e "$ST" ] && echo yes || echo no)" "no"
# hostile STATE must not be honoured
printf 'x\tFILE\t/dev/null\tpwn\ny\tPROP\tctl.restart\t1\nz\tPROP\tpersist.a\t1\nw\tSETTING\tbogus:k\tv\n' > "$ST"
OUT="$(sh "$T/exit_run.sh")"
ck "hostile STATE: ignored but cleaned" "$(echo "$OUT" | tail -n1)|$([ -e "$ST" ] && echo yes || echo no)" "MOVIE_OFF|no"
ck "hostile STATE: no prop written" "$(ls "$T/props" | grep -c -E '^(ctl|persist)')" "0"
rm -rf "$T"
if [ "$FAILS" -ne 0 ]; then echo "$FAILS SCRIPT TEST(S) FAILED"; exit 1; fi
echo "ALL SCRIPT TESTS PASSED"
