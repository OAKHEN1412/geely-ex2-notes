# OAKHEN Nav

Landscape car head-unit navigation with two product flavors (same package `com.oakhen.nav`, install one at a time):

- `osm`    "OAKHEN Nav"     free stack: MapLibre (OpenGL ES 3.0) + OpenFreeMap tiles + OSRM + own `GuidanceEngine`. No key.
- `google` "OAKHEN Nav (G)" Google Navigation SDK 8.1.0 (needs a Maps Platform key with Navigation SDK enabled).

Shared (`src/main`): search (Geocoder, Nominatim fallback), recents, intent API, buttons/banners, `VehicleOverlay` interface.
Flavor code: `src/osm` (`OsmBackend`, `OsmVehicleOverlay` = fill-extrusion boxes), `src/google` (`GoogleBackend`, `GoogleVehicleOverlay` = polygons).

Key: put `MAPS_API_KEY=...` in `navapp/local.properties` (gitignored). It is injected only into the google flavor manifest.
Signing: google debug+release and osm release use `../_signing-kit/nav/keystore.properties` (never copied here).

Build: JDK 17, `./gradlew assembleOsmDebug assembleOsmRelease assembleGoogleDebug assembleGoogleRelease`; tests: `./gradlew testOsmDebugUnitTest`.
Toolchain: Gradle 9.1.0, AGP 9.0.1 (required by Nav SDK 8.x), compileSdk/targetSdk 36, desugar_jdk_libs_nio 2.1.5.

Intent API: `com.oakhen.nav.NAVIGATE` (extras `lat`, `lng` double, optional `name`), `geo:lat,lng?q=...`, `google.navigation:q=lat,lng`.
Debug builds only: "จำลองการขับ" toggle, "รถจำลองรอบข้าง" (3 fake cars orbiting the ego), and NAVIGATE extras
`sim_lat`/`sim_lng` (simulated start), `sim_cars` (enable fake cars), `reset_terms` (google: re-show Google terms).

Vehicle overlay contract: `VehicleOverlay.update(List<NearbyObject>, egoLat, egoLng, egoBearing)`; `NearbyObject` = id, class,
x (m right of ego), y (m ahead), headingDeg (relative to ego). Feed it at ~5 Hz from any source.

## Live object feed

Another app on the head unit (e.g. a camera-perception service) can push detections into the vehicle overlay over TCP.
`LiveObjectFeed` listens on **127.0.0.1:47820 only** (started in `onStart`, closed in `onStop`/`onDestroy`; if the port is taken it retries every 5 s).
One client at a time (a new connection replaces the old). Newline-delimited JSON, one frame per line:

    {"t":1700000000000,"objs":[{"id":"7","cls":"car","x":-1.8,"y":12.4,"h":3.0}]}

`x` = m right of ego, `y` = m ahead, `h` = heading relative to ego (deg clockwise); `cls` = car/truck/bus/motorcycle or anything else (default size).
Max 64 objects per frame, lines > 64 KB drop the connection, malformed lines are skipped. Frames are applied on the main thread with the
current ego pose, at most 15 Hz (newest wins); no frame for 1.0 s clears the overlay. While live frames arrive the debug fake cars are suppressed.
Works in release builds.

Test from a PC: `adb -s <serial> forward tcp:47820 tcp:47820`, then `py tools/feed_sim.py --seconds 60` (args `--host --port --seconds`).
