#!/usr/bin/env bash
# emu_setup.sh - prepare the RUNNING EX2_A9 emulator for the fake car. Idempotent; run after every emulator boot.
#   bash _research-clone/emulator/emu_setup.sh [--web] [--reinstall]
#     --web        also switch on our app's web dashboard (port 8088) with a local token -> adb forward tcp:8088
#     --reinstall  install the APKs even when they are already installed (after a rebuild)
# Does: adb root, SELinux permissive (so uid system may register "car_service"), hidden-API checks to "warn only"
# (the car's framework jars run from the app class loader here instead of the boot classpath), installs
# out/FakeCarService.apk + out/EX2-BY-OAKHEN-emu.apk, starts the fake CarService, then our DevService.
set -e
. "$(dirname "$0")/env.sh"
WEB=0; RE=0
for a in "$@"; do case "$a" in --web) WEB=1;; --reinstall) RE=1;; esac; done

adbe get-state >/dev/null 2>&1 || { echo "!!! $SERIAL is not running - start it with run_emulator.sh"; exit 1; }
[ "$(adbe shell getprop ro.kernel.qemu | tr -d '\r')" = "1" ] || { echo "!!! $SERIAL is not an emulator - refusing"; exit 1; }

echo ">>> root + SELinux permissive + hidden API policy"
adbe root >/dev/null 2>&1 || true; sleep 2; adbe wait-for-device
adbe shell 'setenforce 0; settings put global hidden_api_policy_pre_p_apps 1; settings put global hidden_api_policy_p_apps 1'

have() { adbe shell pm path "$1" 2>/dev/null | grep -q package:; }
if [ $RE = 1 ] || ! have com.android.car; then
  echo ">>> install FakeCarService.apk"
  [ -f "$EMU/out/FakeCarService.apk" ] || bash "$EMU/fakecar/build.sh"
  adbe install -r "$(cygpath -w "$EMU/out/FakeCarService.apk")"
fi
if [ $RE = 1 ] || ! have com.geely.ex2.tools; then
  echo ">>> install EX2-BY-OAKHEN-emu.apk"
  [ -f "$EMU/out/EX2-BY-OAKHEN-emu.apk" ] || bash "$EMU/build_emu_app.sh"
  adbe install -r "$(cygpath -w "$EMU/out/EX2-BY-OAKHEN-emu.apk")"
fi

echo ">>> start fake CarService"
# it may have come up at boot while SELinux was still enforcing (car_service not registered) -> restart it in that case
if ! adbe shell service list | grep -q 'car_service:'; then adbe shell am force-stop com.android.car; fi
adbe shell am startservice -n com.android.car/.CarService >/dev/null
for i in 1 2 3 4 5 6 7 8 9 10; do adbe shell service list | grep -q 'car_service:' && break; sleep 0.5; done
adbe shell service list | grep -q 'car_service:' || { echo "!!! car_service did not register - see: adb -s $SERIAL logcat -s FakeCar"; exit 1; }

if [ $WEB = 1 ]; then
  echo ">>> web dashboard on (emulator app data only)"
  TOK_FILE="$EMU/build/web_token.txt"; mkdir -p "$EMU/build"
  [ -s "$TOK_FILE" ] || py -c "import secrets;print(secrets.token_hex(24))" > "$TOK_FILE"
  TOK="$(tr -d '\r\n' < "$TOK_FILE")"
  adbe shell am force-stop com.geely.ex2.tools
  adbe shell "f=/data/data/com.geely.ex2.tools/shared_prefs/ex2dev.xml; mkdir -p \${f%/*};
    [ -f \$f ] || printf '%s\n%s\n%s\n' \"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\" '<map>' '</map>' > \$f;
    sed -i -e '/name=\"web_dash_on\"/d' -e '/name=\"web_dash_local_token\"/d' \$f;
    sed -i 's|</map>|    <boolean name=\"web_dash_on\" value=\"true\" />\n    <string name=\"web_dash_local_token\">$TOK</string>\n</map>|' \$f;
    chown -R system:system /data/data/com.geely.ex2.tools/shared_prefs; chmod 660 \$f; restorecon -R /data/data/com.geely.ex2.tools/shared_prefs"
  adbe forward tcp:8088 tcp:8088 >/dev/null
fi

echo ">>> start our DevService"
adbe shell am start-foreground-service -n com.geely.ex2.tools/com.oakhen.ex2dev.DevService >/dev/null
sleep 4
adbe shell dumpsys activity service com.android.car/.CarService | sed -n '2,12p'
echo ">>> ready.  fake car: bash $EMU/fake.sh help    smoke test: bash $EMU/smoke_test.sh"
