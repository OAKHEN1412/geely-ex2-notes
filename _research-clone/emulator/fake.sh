#!/usr/bin/env bash
# fake.sh - drive the fake car on the emulator (thin wrapper over `am broadcast -a ex2.fake.*`).
#   bash fake.sh set <prop> <value> [area]     store a RAW value + fire the change event      fake.sh set 0x2140800f 2
#   bash fake.sh key left|right|up|down|voice [hold_ms]   steering-wheel key press + release  fake.sh key left 800
#   bash fake.sh get <prop>                    print the raw value(s)
#   bash fake.sh func <id> <status> [v1,v2]    car_config: 0 active 1 notactive 2 notavailable 3 error
#   bash fake.sh reset                         all values back to defaults
#   bash fake.sh dump [all]                    listeners + values written since start (or everything)
#   bash fake.sh log                           follow the fake car's log (tag FakeCar)
# Shortcuts (raw codes found by running the car's own adaptapi, see README):
#   bash fake.sh gear P|R|N|D      speed <km/h>      soc <percent>      range <km>      odo <km>
#   bash fake.sh ac on|off         fan <1-7>         temp <degC> [1|4]  drive eco|comfort|sport   regen low|mid|high
. "$(dirname "$0")/env.sh"
bc() { adbe shell am broadcast "$@" >/dev/null; }
set_raw() { if [ -n "$3" ]; then bc -a ex2.fake.SET --es prop "$1" --es value "$2" --es area "$3"; else bc -a ex2.fake.SET --es prop "$1" --es value "$2"; fi; }
last() { sleep 0.4; adbe shell "logcat -d -s FakeCar:I | tail -${1:-1}"; }
cmd="$1"; shift || true
case "$cmd" in
  set)   set_raw "$1" "$2" "$3"; last;;
  key)   bc -a ex2.fake.KEY --es key "$1" --ei hold "${2:-100}"; sleep "$(py -c "print(${2:-100}/1000+0.5)")"; last 2;;
  get)   bc -a ex2.fake.GET --es prop "$1"; last 4 | grep "value ";;
  func)  if [ -n "$3" ]; then bc -a ex2.fake.FUNC --es func "$1" --ei status "$2" --es values "$3"; else bc -a ex2.fake.FUNC --es func "$1" --ei status "$2"; fi; last;;
  reset) bc -a ex2.fake.RESET; last;;
  dump)  adbe shell dumpsys activity service com.android.car/.CarService $1;;
  log)   adbe logcat -s FakeCar;;
  gear)  case "$(echo "$1" | tr a-z A-Z)" in P) v=1;; R) v=2;; N) v=3;; D) v=4;; *) echo "gear P|R|N|D"; exit 1;; esac; set_raw 0x2140800f $v; last;;
  speed) set_raw 0x11600207 "$1"; last;;
  soc)   set_raw 0x2140a6ed "$(py -c "print(round(float('$1')*10))")"; last;;
  range) set_raw 0x11400308 "$1"; last;;
  odo)   set_raw 0x11400204 "$(py -c "print(round(float('$1')*10))")"; last;;
  ac)    case "$1" in on) v=1;; off) v=2;; *) echo "ac on|off"; exit 1;; esac; set_raw 0x21401023 $v; last;;
  fan)   set_raw 0x2140101f "$1"; last;;
  temp)  v="$(py -c "print(round((float('$1')-17)*2))")"; if [ -n "$2" ]; then set_raw 0x25401036 $v "$2"; else set_raw 0x25401036 $v 1; set_raw 0x25401036 $v 4; fi; last 2;;
  drive) case "$1" in eco) v=2;; comfort) v=1;; sport|dynamic) v=3;; *) echo "drive eco|comfort|sport"; exit 1;; esac; set_raw 0x214020d5 $v; last;;
  regen) case "$1" in low) v=1;; mid) v=2;; high) v=3;; *) echo "regen low|mid|high"; exit 1;; esac; set_raw 0x2140a6f3 $v; last;;
  *)     sed -n '2,13p' "$0";;
esac
