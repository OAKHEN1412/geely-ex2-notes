# Fake car on the EX2_A9 emulator

Test `com.geely.ex2.tools` (EX2 BY OAKHEN) car features on this PC before installing on the real head unit.
Emulator only. No script here talks to the car: every adb call goes through `env.sh` with `-s emulator-5554` and refuses
any non-emulator serial.

```
our app (Vhal / EcarxFn / SwcWatch, unchanged production dex)
 -> android.car.jar + AdapterAPI.jar + AdapterAPIImpl.jar     the car's real jars, appended to the emulator APK
 -> binder ICar / ICarProperty / ICarConfigObserver
 -> FakeCarService.apk  (package com.android.car, uid system, "car_service")   in-memory copy of the car's 1,737 properties
 <- adb: am broadcast -a ex2.fake.*   (fake.sh)
```

Status 2026-11-30: `smoke_test.sh` = 27 / 27 passed on a fresh emulator boot. Findings from the jars are in `NOTES.md`.

## Run

```bash
cd /c/Users/Pishe/Desktop/geely-ex2-notes/_research-clone/emulator
bash fakecar/build.sh            # once / after editing fakecar/      -> out/FakeCarService.apk
bash build_emu_app.sh            # after every new production build   -> out/EX2-BY-OAKHEN-emu.apk
bash run_emulator.sh --web --reinstall   # boots EX2_A9 if needed, installs both, starts everything
bash smoke_test.sh               # 27 checks, exit code 0 = all passed
```

- Emulator already running: `bash emu_setup.sh --web` (add `--reinstall` after a rebuild). Run it after every boot.
- New app code: `devkit/build_harness.sh` + `tools/build_oakhen.sh` as usual, then `build_emu_app.sh`, then
  `emu_setup.sh --reinstall`. `build_emu_app.sh` takes `_signed-apk/EX2-BY-OAKHEN.apk` (or a path) and only appends dex.
- `--web` switches on the app's web dashboard in the emulator's app data and forwards the port:
  open <http://127.0.0.1:8088>, or `curl -H "x-token: $(cat build/web_token.txt)" http://127.0.0.1:8088/api/live`.
- Stop: close the emulator window, or `adb -s emulator-5554 emu kill`.

## Drive the fake car

```bash
bash fake.sh gear R            # P | R | N | D
bash fake.sh speed 42.5        bash fake.sh soc 55.5        bash fake.sh range 180      bash fake.sh odo 12000
bash fake.sh ac off            bash fake.sh fan 5           bash fake.sh temp 22        # temp 22 1 = driver only
bash fake.sh drive eco         bash fake.sh regen high
bash fake.sh key left          # left | right | up | down | voice ; long press: fake.sh key left 800
bash fake.sh set 0x2140a655 1  # any RAW property: set <prop> <value> [area]
bash fake.sh get 0x25401036    bash fake.sh dump [all]      bash fake.sh reset          bash fake.sh log
```

Underneath: `adb -s emulator-5554 shell am broadcast -a ex2.fake.SET --es prop 0x2140800f --es value 2 [--es area 0x1]`
(also `ex2.fake.KEY --es key left --ei hold 100`, `ex2.fake.GET`, `ex2.fake.FUNC --es func <id> --ei status 0..3`,
`ex2.fake.RESET`). Add `-n com.android.car/.Ctl` when the service is not running yet.

**Values are RAW**, not the ids `Vhal.java` uses. The car's adaptapi translates between them:

| App side (Vhal.java) | Raw property to inject | Raw values |
|---|---|---|
| gear `0x11400401` | `0x2140800f` | 1 P, 2 R, 3 N, 4 D |
| speed `0x11600207` | `0x11600207` | km/h float |
| SoC `0x2140a6ed` | `0x2140a6ed` | percent x 10 |
| odometer `0x11600204` | `0x11400204` | km x 10 |
| range `0x11400308` | `0x11400308` | km |
| A/C `0x15200505` | `0x21401023` | 1 on, 2 off |
| fan `0x15400500` | `0x2140101f` | 1-7 |
| temperature `0x25401036` (area 1 driver, 4 passenger) | `0x25401036` | (degC - 17) x 2 |
| drive mode `0x22010100` | `0x214020d5` | 1 COMFORT, 2 ECO, 3 DYNAMIC |
| regen `0x20020500` | `0x2140a6f3` | 1 low, 2 mid, 3 high |
| keys `0x41020400` left, `0200` right, `0100` up, `0300` down, `0500` voice | `0x2140a642`, `a643`, `a640`, `a641`, `a635` | 1 pressed, 3 released |

Watch: `adb -s emulator-5554 logcat -s FakeCar EX2Vhal EX2Swc EX2Web EX2Probe EX2Ecarx`. The fake logs every get (D), set and
injection (I), and every write it drops (W, with the reason).

## What the fake does

- `getPropertyList` returns the car's 1,737 configs (id, type, access, change mode, areas, min/max) from
  `dumps/dumpsys_car_service.txt`; defaults are the car's last real values (128 properties) plus a few seeds in
  `gen_props.py` (A/C on, fan 3, 19.0 degC, gear P, speed 0).
- A client write is stored and sent to listeners. Writes to an unknown property or a non-existent area are dropped
  without an exception, as seen on the car; writes to a read-only property or outside min/max are dropped the same way
  (assumed). `registerListener` answers with the current value.
- `fakecar/assets/rules.tsv` holds car reactions. One rule so far: A/C `0x21401023` write `1` flips status 1 <-> 2.
- `car_config`: every function "active", no supported-value list (change with `fake.sh func`). `audio`, `power` and
  other car services: a binder that answers 0 to everything.
- Values live in memory; restarting the service or `fake.sh reset` restores defaults.

## Verified on the emulator

- Connect: `Car.createCar` -> `car_service` -> `getCarManager("property")`, `ProperWrapperImpl` built, `ReverseWatch` OK.
- Read: gear 4, SoC 63.0, odometer 11592.2, range 254, A/C true, 19.0 degC, fan 3 through `/api/live`; fake changes to
  gear / SoC / speed show up.
- Write round trip via `/api/hvac`: A/C off and on, temperature 22 (both areas), fan 5. Drive mode and regen via `VhalProbe`.
- `SwcWatch`: 5 key codes registered, initial values skipped as on the car, fake key press and release delivered.
- `EcarxFn.status(0x2f010200)` = active.

## Gaps

- **A/C rule is an assumption.** The car's jar sends `1` for both on and off; the fake treats it as a toggle. If the real
  car does the same, "A/C on" while it is already on switches it off. Check on the car.
- **Wash mode `0x2f010200` is not in the car's property list.** The fake drops the write and returns null on read
  (`EcarxFn.get` -> 0x80000000). What the real CarService does with it is unknown.
- No vehicle logic beyond the one rule: fan does not stop when A/C goes off, speed does not move the odometer, gear R does
  not start anything by itself. Script scenarios with `fake.sh`.
- `android.hardware.type.automotive` is not declared (it boot-loops this image), so adaptapi `ICar.connect()` /
  `Car.createCar(ctx, ServiceConnection)` return null here. Our app does not use that path.
- The car's jars run from the app class loader instead of the boot classpath, with SELinux permissive and hidden-API
  checks relaxed. Permission, SELinux and boot-order problems of the real unit will not show up here.
- Out of scope / absent: EVS cameras, Termux, voice, Flyme launcher, real key input devices, CarPlay/AA, backlight.
- The original Geely part of the app logs `Failed to register VHAL callback ... NullPointerException` (tag
  `GeelyToolsVhal`) at start: its listener proxy returns null from `hashCode()` inside the car's
  `CarPropertyManager.registerCallback`. Same jar code as on the car; not checked there.

## Files

| Path | Purpose |
|---|---|
| `NOTES.md` | decompile findings: connect path, AIDL codes, id/value translation |
| `env.sh` | paths, `adbe` (emulator-only adb), platform signing |
| `gen_props.py` -> `fakecar/assets/props.tsv` | property table from the car's dumpsys |
| `fakecar/` (`src/`, `AndroidManifest.xml`, `assets/rules.tsv`, `build.sh`) | FakeCarService.apk |
| `shim/` | the two `V2_0` classes the AVD lacks |
| `build_emu_app.sh`, `build_emu_app.py` | emulator APK = production APK + car jars as extra dex |
| `run_emulator.sh`, `emu_setup.sh`, `fake.sh`, `smoke_test.sh` | run, prepare, drive, verify |
| `libs/`, `build/`, `out/` | generated |
| `../tools/` | jadx, dex2jar, decompiled sources (about 150 MB, safe to delete) |
