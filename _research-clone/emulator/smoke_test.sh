#!/usr/bin/env bash
# smoke_test.sh - end-to-end check on the emulator: our app (Vhal / EcarxFn / SwcWatch / WebDash) <-> the car's own
# android.car + adaptapi jars <-> FAKE CarService.   Needs: bash emu_setup.sh --web   (or run_emulator.sh --web)
#   bash _research-clone/emulator/smoke_test.sh
# Exit code 0 = every check passed.
. "$(dirname "$0")/env.sh"
TOK="$(tr -d '\r\n' < "$EMU/build/web_token.txt" 2>/dev/null)"
[ -n "$TOK" ] || { echo "!!! no web token - run: bash $EMU/emu_setup.sh --web"; exit 2; }
adbe forward tcp:8088 tcp:8088 >/dev/null
PASS=0; FAIL=0
ok()   { PASS=$((PASS+1)); echo "  PASS  $1"; }
bad()  { FAIL=$((FAIL+1)); echo "  FAIL  $1   (got: $2)"; }
check() { if [ "$2" = "$3" ]; then ok "$1 = $3"; else bad "$1 expected $3" "$2"; fi; }
live() { sleep 1.3; curl -s -m 8 -H "x-token: $TOK" http://127.0.0.1:8088/api/live; }       # /api/live is cached for 1 s
field() { py -c "import sys,json; d=json.loads(sys.argv[1] or '{}'); v=d.get(sys.argv[2]); print('null' if v is None else (str(v).lower() if isinstance(v,bool) else ('%g' % v if isinstance(v,(int,float)) else v)))" "$1" "$2"; }
hvac() { curl -s -m 8 -H "x-token: $TOK" -d "$1" http://127.0.0.1:8088/api/hvac; }
raw()  { adbe shell dumpsys activity service com.android.car/.CarService all | grep -i "  0x$1 .* area 0x$2 = " | sed -E 's/.* = ([^ ]+).*/\1/' | tr -d '\r' | head -1; }
inject() { adbe shell am broadcast -a ex2.fake.SET --es prop "$1" --es value "$2" >/dev/null; }
probe() { adbe shell am broadcast -n com.geely.ex2.tools/com.oakhen.ex2dev.VhalProbe "$@" >/dev/null; sleep 1.5; }

echo "== 1. services"
adbe shell service list | grep -q 'car_service: \[android.car.ICar\]' && ok "ServiceManager has car_service (fake)" || bad "car_service registered" "missing"
adbe shell am broadcast -a ex2.fake.RESET >/dev/null
adbe shell am force-stop com.geely.ex2.tools
adbe shell am start-foreground-service -n com.geely.ex2.tools/com.oakhen.ex2dev.DevService >/dev/null
for i in $(seq 1 20); do J="$(curl -s -m 3 -H "x-token: $TOK" http://127.0.0.1:8088/api/live)"; [ -n "$J" ] && break; sleep 1; done
[ -n "$J" ] && ok "our app's web API answers on :8088" || { bad "web API on :8088" "no answer"; echo "FAILED"; exit 1; }
n="$(adbe shell dumpsys activity service com.android.car/.CarService | grep -c MCU_KEY_CODE)"
[ "$n" -ge 5 ] && ok "SwcWatch registered $n steering-key listeners in the fake" || bad "SwcWatch listeners >= 5" "$n"

echo "== 2. read (Vhal.getInt/getFloat/getBool through the car's jars)"
J="$(live)"
check "car connected" "$(field "$J" car)" true
check "gear (raw GEAR_SELECTION 1)" "$(field "$J" gear)" 4
check "SoC % (raw 630)" "$(field "$J" soc)" 63
check "A/C" "$(field "$J" ac)" true
check "temperature" "$(field "$J" temp)" 19
check "fan" "$(field "$J" fan)" 3

echo "== 3. car-side changes reach the app"
inject 0x2140800f 2; inject 0x2140a6ed 555; inject 0x11600207 42.5
J="$(live)"
check "gear after fake R" "$(field "$J" gear)" 2
check "SoC after fake 55.5%" "$(field "$J" soc)" 55.5
check "speed after fake 42.5" "$(field "$J" speed)" 42.5
inject 0x2140800f 1; inject 0x11600207 0.0

echo "== 4. set from the app (WebDash /api/hvac -> Vhal.setBool/setFloat/setInt) round-trips"
J="$(hvac ac=0)";    check "A/C off: app reads" "$(field "$J" ac)" false;  check "A/C off: fake raw 0x21401023" "$(raw 21401023 0)" 2
J="$(hvac ac=1)";    check "A/C on: app reads" "$(field "$J" ac)" true;    check "A/C on: fake raw 0x21401023" "$(raw 21401023 0)" 1
J="$(hvac temp=22)"; check "temp 22: app reads" "$(field "$J" temp)" 22;   check "temp 22: fake raw driver" "$(raw 25401036 1)" 10
                     check "temp 22: fake raw passenger" "$(raw 25401036 4)" 10
J="$(hvac fan=5)";   check "fan 5: app reads" "$(field "$J" fan)" 5;       check "fan 5: fake raw 0x2140101f" "$(raw 2140101f 0)" 5

echo "== 5. drive mode / regen (Vhal.setInt via VhalProbe)"
probe --es prop 22010100 --ei area 0 --es setInt 570491139;  check "drive DYNAMIC: fake raw 0x214020d5" "$(raw 214020d5 0)" 3
probe --es prop 22010100 --ei area 0 --es setInt 570491137;  check "drive ECO: fake raw 0x214020d5" "$(raw 214020d5 0)" 2
probe --es prop 20020500 --ei area 0 --es setInt 537003267;  check "regen HIGH: fake raw 0x2140a6f3" "$(raw 2140a6f3 0)" 3

echo "== 6. steering-wheel key event reaches SwcWatch"
adbe logcat -c
adbe shell am broadcast -a ex2.fake.KEY --es key left --ei hold 150 >/dev/null; sleep 1.2
L="$(adbe shell logcat -d -s EX2Swc | tr -d '\r')"
echo "$L" | grep -q '0x41020400 = 1' && ok "SwcWatch saw key LEFT pressed (0x41020400 = 1)" || bad "SwcWatch key down" "$(echo "$L" | tail -1)"
echo "$L" | grep -q '0x41020400 = 2' && ok "SwcWatch saw key LEFT released (0x41020400 = 2)" || bad "SwcWatch key up" "$(echo "$L" | tail -1)"

echo "== 7. ECarX adaptapi ICarFunction (EcarxFn)"
adbe logcat -c
probe --es fn 2f010200
L="$(adbe shell logcat -d -s EX2Probe | tr -d '\r' | grep 'fn 0x2f010200' | tail -1)"
echo "$L" | grep -q 'status=active' && ok "EcarxFn.status(WASH_MODE) = active (car_config answered by the fake)" || bad "EcarxFn status" "$L"

adbe shell am broadcast -a ex2.fake.RESET >/dev/null
echo "== $PASS passed, $FAIL failed"
[ "$FAIL" = 0 ]
