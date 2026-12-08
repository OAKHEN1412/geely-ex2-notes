#!/system/bin/sh
# Play Store (Finsky) answers Play Age Signals with "API is not enabled" on this head unit, so Disney+ shows
# "Access restricted" (OnCheckAgeSignalsCallback onError -1). The switch is the boolean flag below in Finsky's
# experiment-flags files (entry = 0x08, u16 name length, name, 1 value byte). Server flag sync sets it back to 0,
# so OAKHEN RootFix runs this (as root via adbd) every 30 min. Verified 6 Dec 2026: flag 1 -> onCompleteCheckAgeSignals,
# Disney+ home loads.
# toybox grep -b gives wrong offsets on binary files -> find the end of the name by bisecting `head -c N | grep -q`.
N=Clownfish__enable_clownfish_third_party_api_age_signals_service
L=${#N}; ch=0
byte() { dd if="$1" bs=1 skip="$2" count=1 2>/dev/null | od -An -tu1 | tr -d " \n"; }
for f in /data/data/com.android.vending/files/experiment-flags-regular-*; do
  [ -f "$f" ] || continue
  grep -a -q "$N" "$f" || continue
  lo=$L; hi=$(stat -c %s "$f")
  while [ $lo -lt $hi ]; do
    mid=$(( (lo + hi) / 2 ))
    if head -c $mid "$f" | grep -a -q "$N"; then hi=$mid; else lo=$((mid + 1)); fi
  done
  p=$lo   # value byte follows the name
  # sanity: entry header = 0x08, length L (u16 big-endian) right before the name; value must be 0 or 1
  [ "$(byte "$f" $((p - L - 3)))" = 8 ] && [ "$(byte "$f" $((p - L - 1)))" = "$L" ] || { echo "AGE_LAYOUT_CHANGED $f"; continue; }
  v=$(byte "$f" $p)
  if [ "$v" = 0 ]; then
    # toybox dd here has conv=notrunc disabled -> rebuild the file, then cat over it (keeps owner + SELinux label)
    t=/data/local/tmp/agefix.tmp
    { head -c $p "$f"; printf "\001"; tail -c +$((p + 2)) "$f"; } > $t
    if [ "$(stat -c %s $t)" = "$(stat -c %s "$f")" ] && [ "$(byte $t $p)" = 1 ]; then cat $t > "$f"; ch=1
    else echo "AGE_WRITE_FAILED $f"; fi
    rm -f $t
  elif [ "$v" != 1 ]; then echo "AGE_LAYOUT_CHANGED $f"; fi
done
if [ $ch = 1 ]; then am force-stop com.android.vending; echo AGE_PATCHED; else echo AGE_OK; fi
