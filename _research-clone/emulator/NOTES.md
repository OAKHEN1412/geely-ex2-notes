# Step 1 findings: how the car's jars reach CarService (2026-11-30)

Source: `../framework/*.jar` pulled from the IHU629G, decompiled with jadx 1.5.1 into `../tools/decomp/`
(jadx drops the bodies of large `switch` blocks in the adaptapi modules; value codings below marked "measured" were
obtained by running the real jars on the emulator against the fake service, not by reading code).

**Verdict: the approach works.** Nothing in the client path needs a service the AVD cannot fake.

## 1. `android.car.Car` (ECarX build, AOSP P base with Q-style additions)

| Entry | What it does |
|---|---|
| `createCar(Context)` -> `createCar(Context, Handler)` | **Used by our `Vhal` / `ReverseWatch`.** Polls `ServiceManager.getService("car_service")` every 50 ms, max 100 tries (5 s), and also calls `startCarService()`. Returns `null` after 5 s. No feature check. |
| `createCar(Context, ServiceConnection[, Handler])` | Returns `null` unless `hasSystemFeature("android.hardware.type.automotive")`. Used by adaptapi `VehicleSignalManager.connect()` only. |
| `startCarService()` | `bindServiceAsUser(Intent{package=com.android.car, action=android.car.ICar}, conn, BIND_AUTO_CREATE, CURRENT_OR_SELF)`; retries 20 x 500 ms. |
| `getCarManager("property")` | `ICar.getCarService("property")` -> `new CarPropertyManager(car, ICarProperty)`, then **also** `getCarManager("audio")` and `getCarManager("car_config")`, then `setProperWrapper(...)` = `com.ecarx.xui.adaptapi.car.Car.createProperWrapper(ctx, manager, configManager)` (reflection -> `ProperWrapperImpl` in AdapterAPIImpl.jar). |

So a fake needs **both**: a `car_service` entry in ServiceManager and the bindable `com.android.car/.CarService`.

## 2. AIDL (transaction codes from the car's dex)

- `android.car.ICar`: `setCarServiceHelper(IBinder)`=1, `getCarService(String)`=2 -> IBinder, `getCarConnectionType()`=3.
- `android.car.hardware.property.ICarProperty`: `registerListener(int propId, float rate, ICarPropertyEventListener)`=1,
  `unregisterListener(int, listener)`=2, `getPropertyList()`=3 -> `List<CarPropertyConfig>`, `getProperty(int prop, int area)`=4
  -> `CarPropertyValue`, `setProperty(CarPropertyValue)`=5.
- `ICarPropertyEventListener`: `onEvent(List<CarPropertyEvent>)`=1 (oneway).
- `android.car.carconfig.ICarConfigObserver` ("car_config", ECarX-only): `isConfigFunctionSupported(prop, zone, operator)`=1 -> int
  (ordinal of `FunctionStatus`: 0 active, 1 notactive, 2 notavailable, 3 error), `getConfigSupportedFunctionValue(prop)`=2 -> int[],
  `registerCarConfigCallback`=3, `unregisterCarConfigCallback`=4, `getInfoFromConfigFile(cmd)`=5, `updateMediaStatus`=6, `updatePhoneStatus`=7.
- `ICarAudio` ("audio"): ~140 methods; `CarAudioManager`'s constructor calls none of them, so a binder that answers every
  transaction with "no exception, 0" is enough.

The fake APK carries the car's own `android.car.jar` dex, so parcelables (`CarPropertyValue`, `CarPropertyConfig`,
`CarPropertyEvent`) and stubs are byte-identical to the car's.

## 3. The important one: app-facing ids are NOT the ids CarService sees

`CarPropertyManager` routes every get/set/register through `IProperWrapper` (`ProperWrapperImpl` -> `VehicleModules` ->
`HvacModule`, `NativeModule`, `PHEVModule`, `VenDorModule`, ...), which translates **function id + value** to a **raw vendor
property + raw value** and back. Measured on the emulator with the real jars:

| What the app uses (Vhal.java) | Raw property CarService gets | Raw coding |
|---|---|---|
| A/C `0x15200505` bool, area 0x75 | `0x21401023` HVAC_AC_ON (int, **global**) | read: 1 = on, anything else = off (car reported 2 with HVAC off). **write: always 1, for both true and false** (`NativeModule.convertFunctionValueToPropValue`: `case 354419973..354419978: return 1`) |
| fan `0x15400500` int 1-7, area 0x75 | `0x2140101f` HVAC_FAN_SPEED_ADJUST (int, global) | identity |
| temperature `0x25401036` float, areas 1 / 4 | `0x25401036` HVAC_TEMPERATURE_ADJUST (int, areas 1, 4) | raw = (degC - 17) x 2; 19.0 -> 4, 22.0 -> 10 |
| drive mode `0x22010100` | `0x214020d5` PHEV_DRV_MODE_SET (global) | 1 = COMFORT (...02), 2 = ECO (...01), 3 = DYNAMIC (...03) |
| regen `0x20020500` | `0x2140a6f3` (global) | 1 = low, 2 = mid, 3 = high |
| gear `0x11400401` | `0x2140800f` GEAR_SELECTION (read-only) | 1 -> 4 (P), 2 -> 2 (R), 3 -> 1 (N), 4 and 5 -> 8 (D) |
| speed `0x11600207` float | same id | identity |
| odometer `0x11600204` float km | `0x11400204` PERF_ODOMETER (int) | raw / 10 |
| SoC `0x2140a6ed` | same id (int) | raw / 10 (630 -> 63.0) |
| range `0x11400308` | same id (int) | app reads it as float |
| steering keys `0x41020400 / 0200 / 0100 / 0300 / 0500` | `0x2140a642 / a643 / a640 / a641 / a635` MCU_KEY_CODE_* | raw 1 -> 1 (pressed), raw 3 -> 2 (released), raw 2 -> 4 |
| wash mode `0x2f010200` | `0x2f010200` (not in the car's property list) | write MOVING (...01) -> raw 1 |

Consequences:
- The raw HVAC / drive-mode properties are **global**; the area the app passes (0x75, 0, 1...) is forwarded untouched.
  That is why "wrong area does not throw" on the car.
- `0x15200505`, `0x15400500`, `0x25401036` exist in the car's list too, but the app never reaches the first two through
  `CarPropertyManager`; it always lands on the raw twins.
- **A/C write is a button press, not a state.** `setBool(HVAC_AC_ON, true)` and `(…, false)` put the same `1` on the wire.

## 4. adaptapi `ICarFunction` (EcarxFn.java)

`Car.create(ctx)` -> `CarImpl` -> `VehicleSignalManager` singleton. `getICarFunction()` -> `CarFunctionImpl` -> `VehicleModules`.
It counts as connected when `mCarPropertyManager != null`, which `ProperWrapperImpl`'s constructor sets as a side effect of
`android.car.Car.getCarManager("property")`. So `EcarxFn` only works after `Vhal.cpm()` ran in the same process (true on the
car as well). `isFunctionSupported` -> `ICarConfigObserver.isConfigFunctionSupported`; get/set -> same property path as above.

## 5. What the AVD lacks, and what was done

- Class check (2,529 types referenced by the three dex files, resolved on the AVD): only
  `android.hardware.automotive.vehicle.V2_0.VehicleProperty` and `VehicleArea` are missing (used for `toString()` in logs;
  constants are inlined) -> 2-class shim. (`androidx.annotation.NonNull` is also absent; annotation only.)
- `android.hardware.type.automotive` **cannot be declared** on this image: with it `system_server` starts
  `com.android.internal.car.CarServiceHelperService` (car-frameworks-service.jar, not in the AVD's system-server
  classpath) and boot-loops. Tried and reverted. Only `createCar(ctx, ServiceConnection)` needs the feature.
- The three jars are boot-classpath jars on the car. The AVD boot image cannot be extended without rebuilding it, so
  the emulator build of our app carries them as extra dex files (no class-name overlap with the app's 17 dex files).
- SELinux: `car_service` has no entry in the AVD's service_contexts, so the emulator runs permissive.
- Hidden-API enforcement (API 28) would apply to the car jars because they now load from an app class loader ->
  `hidden_api_policy_*_apps = 1` (warn only).
