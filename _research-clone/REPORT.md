# Clone head unit → PC for testing — research report (Claude Fable 5.2, 2026-11-30)

Read-only on the car; small pulls (3.2 MB) are in this folder (`framework/`, `etc/`, `dumps/`).

## Verdict on full cloning
**Feasible but impractical, close to not feasible. Not recommended.** Dumping is easy (root `dd`), booting it is not:
1. Kernel/boot chain are board-specific (MediaTek 4.4 kernel, `ecarxp` board) — QEMU has no model of this SoC.
2. `vendor` is all MediaTek HALs (GPU, audio, Wi-Fi, modem, nvram, sensors) → long boot-loop work after swapping.
3. Car part would still be dead: real VHAL talks to the MCU over SPI (`/dev/spidev0.0`) → fake VHAL needed anyway.
4. ARM64 on x86_64 = full software emulation (WHPX accelerates x86 guests only), est. 10–50× slower (not measured).
Effort: weeks, uncertain. A dump is still worth keeping as a backup archive.

## Recommended: real client jars + fake CarService on the existing `EX2_A9` AVD (2–4 days)
```
app (Vhal.java / EcarxFn.java, reflection)
 -> com.ecarx.xui.adaptapi (AdapterAPI.jar + AdapterAPIImpl.jar)   [pulled]
 -> android.car.Car / CarPropertyManager (ECarX android.car.jar)   [pulled]
 -> com.android.car CarService (binder ICar / ICarProperty)        <-- cut here
 -> IVehicle HIDL -> arm64 VHAL -> SPI -> MCU -> CAN
```
1. Decompile the three jars (0.5 d): `Car.createCar`/connect path, `ICar`/`ICarProperty` signatures, adaptapi function-id → property mapping.
2. Parse `dumps/dumpsys_car_service.txt` (1,741 properties: id/type/access/areas) into a table (2 h).
3. `FakeCarService.apk` (1 d): package `com.android.car`, service `.CarService`, platform-signed (`_signing-kit`), against pulled `android.car.jar`; also register as `car_service` (app_process pattern of `devkit/stub/StubServices.java`); adb-broadcast channel to inject values/events.
4. Emulator flavor of `com.geely.ex2.tools` bundling the 3 jars (0.5–1 d); stub missing ECarX services as they surface.
5. Scripted scenarios (0.5–1 d): HVAC, drive mode, regen, wash, reverse, steering keys.

- Can test: UI/logic, real reflection signatures vs real ECarX classes, property get/set/subscribe with real IDs/types/areas, system-app behaviour on API 28.
- Cannot test: real vehicle semantics, Flyme launcher/SystemUI, GeelyInputDispatcherService, real ecarx-keypad, tbox0, backlight, CarPlay/AA coexistence, EVS cameras.
- Main risk: ECarX `Car`/adaptapi init may need services the AVD lacks (step 1 answers it).

| Option | Effort | Why not first |
|---|---|---|
| In-app mock backends behind Vhal/EcarxFn | 0.5–1 d | UI/logic only; good first step |
| Real CarService.apk + fake HIDL VHAL on AVD | 1–2 wk | boot classpath/image changes, ECarX hooks |
| android-28 automotive-playstore x86 | — | assumed non-rootable, no system app / ECarX jars |
| android-33/34 automotive x86_64 | — | wrong OS version, no adaptapi |
| ARM translation / Waydroid / cloud ARM | — | app is Java-only; no API 28 car stack |
| Spare IHU629G on 12 V bench supply | cost? | only true high-fidelity route |

## What to pull
- Already pulled (enough): `framework/` (android.car.jar, AdapterAPI*.jar, car-frameworks-service.jar, services.ecarx.jar, mcuupdate java, com.flyme.auto.sdk.jar), `etc/`, `dumps/`.
- Optional (~50 MB): `/system/priv-app/CarService/CarService.apk`, `XSFEASCoreService.apk`, `DimService.apk`, `GeelyXSFCarService.apk`, flyme sdk vdex.
- Optional backup (~4–5 GB gz): system, vendor, boot, recovery, dtbo, logo, lk/lk2, odm2, ivres, vechilecfg, private_ui via `adb exec-out "dd if=/dev/block/by-name/<p> bs=4M | gzip -1"` + sha256. Skip userdata/update/log/cache. nvram/nvdata/nvcfg/proinfo/protect*/pki/seccfg are device-unique secrets.

## Verified facts
- Car: MediaTek ECARX (`ro.board.platform=ecarxp`, connsys 0x6771), 8 cores, Linux 4.4.146+ aarch64, 6 GB RAM, 58 GiB eMMC/51 partitions, Android 9 Treble VNDK 28, no A/B, verified boot green, dm-verity enforcing, flash locked, /data unencrypted. VHAL 22 MB arm64 root binary → SPI to MCU. 1,741 car properties (0x15200505 area 0x75, 0x25401036 areas 1/4 present). AdapterAPIImpl sits on CarService.
- Partitions: system 6.0 GiB (3.5 GB used), vendor 1.84 GiB (317 MB), boot/recovery 32 MB, dtbo/logo 8 MB, odm2 67 MB, ivres 1 GiB (286 MB), userdata 30.9 GiB, update 10 GiB, log 3 GiB.
- PC: i5-10300H 4C/8T, 16 GB, WHPX usable, emulator 37.1.11 (has qemu-system-aarch64), only `android-28;default;x86_64` installed, **C: ~30 GB free (94% full)**, no Java on PATH (sdkmanager fails).
- SDK images available (not downloaded): android-28/29 automotive-playstore x86 (~0.9 GB), 30 x86_64, 32 x86_64/arm64, 33/34/35/36 automotive x86_64, android-28 default arm64-v8a (427 MB).

## Not verified
Exact SoC part number (MT6771 family?), emulation slowdown, whether emulator 37.x runs arm64 AVD on x86 host (cheap test: 427 MB arm64 API 28 image), API-28 automotive image rootability, hostos/gz partition roles, whether ECarX Car/adaptapi init works against a fake com.android.car.
