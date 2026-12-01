#!/usr/bin/env bash
# run_emulator.sh - start the EX2_A9 AVD (if it is not running), wait for boot, then run emu_setup.sh.
#   bash _research-clone/emulator/run_emulator.sh [--web] [--reinstall]
# The emulator window stays open after this script returns; close the window (or `adb -s emulator-5554 emu kill`) to stop.
set -e
. "$(dirname "$0")/env.sh"
if ! adbe get-state >/dev/null 2>&1; then
  echo ">>> starting AVD EX2_A9 (log: $EMU/build/emulator.log)"
  mkdir -p "$EMU/build"
  # -selinux permissive: the fake CarService can register "car_service" already at boot
  nohup "$SDK/emulator/emulator.exe" -avd EX2_A9 -no-snapshot -no-boot-anim -gpu auto -selinux permissive \
    > "$EMU/build/emulator.log" 2>&1 &
  sleep 5
fi
echo ">>> waiting for boot"
"$SDK/platform-tools/adb.exe" -s "$SERIAL" wait-for-device
for i in $(seq 1 100); do
  [ "$(adbe shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
  sleep 3
done
[ "$(adbe shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] || { echo "!!! boot did not finish"; exit 1; }
bash "$EMU/emu_setup.sh" "$@"
