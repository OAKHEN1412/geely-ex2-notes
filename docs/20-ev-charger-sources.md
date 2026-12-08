# 20 - EV charger data sources in Thailand (locations + live status, no login)

Researched 2026-12-06. Read-only: GET requests only, no accounts, no bypass. ~40 requests.

## Summary table

| Network | Source URL | Auth? | Live status? | Sample fields | Notes |
|---|---|---|---|---|---|
| EA Anywhere (Energy Absolute) | `https://www.eaanywhere.com/webservices/stations_website?agency=5&zoom=10&lang=en&ne_lat=..&ne_lon=..&sw_lat=..&sw_lon=..` ; detail `/webservices/stations_website/{id}/?lang=en` | Header `x-api-key` that is hard-coded in the public site JS (`/js/evmap.js`); without it returns `[]` | YES (station + per-connector-type counts; site auto-refreshes every 10 s) | `status` (Open / In Use / Closed / Temporarily Closed / Maintenance / Reserved / Permanent Closed), `status_id`, `list_connector[].connector_type_name`, `.charger_type_name`, `.total_available`, `.charger_available`, `.discharge_electricity` | BEST SOURCE. 412 own stations. Key is the site's own client key, no ToS page found; use politely (low frequency, bbox queries). Could be rotated any time. |
| EGAT EleXA (+ partner feeds via EA platform) | same endpoint, `agency=1` (55 stations in BKK bbox) | same site key | NO via this endpoint (`status` empty, `status_id` 100, `list_connector` empty; detail returns "service not found") | `id, name, latitude, longitude, ocpi_id:"1"` | Locations only. EleXA app itself has live status but no public web map/API found (`elexa.egat.co.th` does not resolve; `egatev.egat.co.th` is a WordPress marketing site with Google Maps embed). |
| MEA EV (via same platform) | `agency=3` (2 stations in BKK bbox) | same site key | NO | same location-only shape, `ocpi_id:"3"` | `https://ev.mea.or.th` is a Next.js member portal (MEA ID OAuth login, `developers.mea.or.th` baseURL) - no public map. |
| PEA VOLTA | Google My Maps KML: `https://www.google.com/maps/d/kml?mid=1HGW0AWNfy1UmC82D3A8S6YqlQ7VfoTRz&forcekml=1` ; also `agency=4` on EA platform (17 BKK) | none (KML) | NO (static list, ~480 placemarks) | `<name>`, `<description>` with province, address, hours, lat/lon, Call Center 1129 | Official page https://www.pea.co.th/en/knowledge/ev-charging embeds that My Map. Live status only in PEA VOLTA app. `peavoltaev.pea.co.th` = WP marketing site. Also xlsx list at `/sites/default/files/images/volta/PEA_VOLTA_May_2024.xlsx`. |
| PTT/OR EV Station PluZ | `https://evstationpluz.pttor.com/th/home` (Next.js) | n/a | NO web map at all | - | Site is marketing only (all `/map`, `/station` routes 404; JS bundles contain no station API, only PDPA/cookie endpoints). Locations/status only in app (com.pttor.evstationpluz). `evstation.pttor.com` unreachable. |
| Other EA-platform partner feed | `agency=2` (251 in BKK bbox, ids like `010-00002`) | same key | NO (`status` empty) | `ocpi_id:"2"` | Unidentified roaming partner (lists Siam Paragon, SUSCO, etc.). Duplicates EA data in part. Use only as location supplement. |
| EVolt | `https://evolt.co.th` | - | NO public map found | - | Marketing site only, app-based. |
| SHARGE TH | `https://sharge.co.th` | - | NO public map found | - | App-based. |
| Altervim | `https://www.altervim.com` | - | NO (only static map image + Google embed) | - | App-based. |
| Haupcar / Haupkey | `https://www.haupcar.com` | - | NO | - | Car-sharing; apps only. |
| Tesla Supercharger TH | `https://supercharge.info/service/supercharge/allSites` (community data, 6.7 MB, filter `address.country=="Thailand"` -> 63 sites) | none | NO (locations/stall count/kW/open date only) | `name, status (OPEN/...), gps.latitude, gps.longitude, stallCount, powerKilowatt, dateOpened` | Tesla's own site/API returns 403 to curl and live data needs Tesla auth. Live stalls only via Google Maps (Tesla integration, global). |
| BYD / Rever, MG Super Charge, GWM, Shell Recharge TH, Bangchak, Caltex, ChargeNow/BMW, EVme | not found | - | - | - | No public web map or endpoint found (guessed URLs 404/unresolved; `chargenow.com` is a generic page). Likely only visible in their apps / aggregated by Google, Electromaps, OCM. |
| Open Charge Map | `https://api.openchargemap.io/v3/poi/?countrycode=TH&key=KEY` | Free API key (request without: 403 "You must specify an API key") | Weak: `StatusType`/`OperationalStatus` is crowd-sourced/static (e.g. Operational / Temporarily unavailable), NOT live per-connector occupancy | `AddressInfo.Latitude/Longitude`, `Connections[].ConnectionType`, `PowerKW`, `StatusType`, `DateLastStatusUpdate` | Good as location fallback for everything above (includes PEA VOLTA entries). Open data, CC-BY 4.0-style attribution. |
| PlugShare | `https://api.plugshare.com/v3/...` | Partner key; anonymous call -> `401 Unknown consumer`. Developer center states commercial licences only, no personal use | Partial, check-ins and some networks; not for Thai networks as far as found | - | NOT usable for this project. |
| Google Places API (New) `evChargeOptions` | `places.googleapis.com/v1/places:searchNearby` with fieldmask `places.evChargeOptions` | API key + billing (anonymous -> "You must use an API key") | Schema supports it: `connectorAggregation[].availableCount`, `.outOfServiceCount`, `.availabilityLastUpdateTime` - but only populated where the operator feeds Google. No evidence found that Thai networks feed it (real-time list found: Tesla global, EA-US, ChargePoint etc.). Must be tested with a key to know. | `evChargeOptions.connectorCount`, `connectorAggregation[].type/maxChargeRateKw/count/availableCount` | Locations good (Google added Thai EV search Oct 2022); live probably empty for Thai networks except possibly Tesla. Cost per request. |
| Electromaps / Chargemap | app only for live | - | Live in app only | - | No public API found. |
| Other Thai aggregators (ev-charging.in.th, evcharge.in.th, ev.in.th) | do not resolve | - | - | - | None found. EGAT 2022 press release says 5 operators (MEA, PEA VOLTA, EleXA, PluZ, EA) unified location search since 2023-10-15 inside the apps; no public API announced. EPPO plans a national database with real-time status (Bangkok Post) - not public yet. |

## Evidence: EA Anywhere (the one that works)

Page https://www.eaanywhere.com/maps loads `/js/config` (`__CONFIG.webservices_url="/webservices"`, `station_map_autorefreshtime=10000`) and `/js/evmap.js`, which calls:

- `GET /webservices/stations_website?agency=5` with query `zoom, lang, ne_lat, ne_lon, sw_lat, sw_lon` and header `x-api-key: eaanywhere-website <jwt-like public string in evmap.js>`
- `GET /webservices/stations_website/{id}/?lang=en` (detail, pictures, hours)
- `GET /webservices/stations_website/search?keyword=..&limit_record=..`

Test (Bangkok bbox ne 14.2,101.0 / sw 13.5,100.2): HTTP 200, 533 KB, `"Total 412 Station"`. Status counts at test time: Open 217, Permanent Closed 78, Closed 48, Temporarily Closed 41, Maintenance 22, In Use 5, Reserved 1.

Trimmed sample (first ~400 chars):

```
{"success":true,"message":"Total 412 Station","data":[{"id":"2","station_favorite":false,"name":"Siam Paragon","address":"Pathum Wan, Pathum Wan, Bangkok","description":"GA [North]  B18-B19,C18-C19","latitude":13.745764,"longitude":100.53473,"status":"Permanent Closed","status_id":"2","remark_charger_type":"...AC 11kW (3Ph) / 7kW (1Ph)","distance":"- km","list_connector":[{"connector_type_id":"2","connector_type_name":"Type 2","charger_type_name":"AC","total_available":0,"charger_available":false,...
```

Open example connector entry: `{"connector_type_name":"CCS 2","charger_type_name":"DC","total_available":2,"charger_available":true,"can_be_walk_in":true,"status":"Walk In only","discharge_electricity":"Power electricity 55.00 kW"}`.

Notes:
- `total_available` = free connectors of that type; station `status` "In Use" = all busy. Station-level `status_id` maps to icons at `/filesserver/station_status_pictrue/{id}.png`; names in `/js/config` `__station_status`.
- The response lists the whole bbox in one call; zoom parameter may affect clustering (not examined). Use bbox around the car, poll >= 30-60 s.
- Terms: no ToS found for the map; key is public-by-design in client JS but is the operator's key, so keep traffic tiny, and be ready for it to change. Ask EA for official OCPI access if this becomes a product. The detail response has `ocpi_id`, suggesting an OCPI backend exists behind it.
- Unauthenticated (no header) call returns `[]`.

## Evidence: other probes

- PEA KML: HTTP 200, 771 KB, 480 `<Placemark>`; first = "PEA VOLTA นครราชสีมา", description CDATA with province/address/hours/lat/lon.
- supercharge.info: 11,536 sites worldwide, 63 in Thailand; sample `{"id":10357,"name":"Udon Thani, Thailand - VT Namnuang","status":"OPEN","gps":{...},"stallCount":4,"powerKilowatt":250}`.
- PluZ: 15 JS chunks downloaded and grepped, only `cookie.orcloudapp.pttor.com` / `pdpa.pttor.com` found.
- MEA EV: chunks only reference `/api/ev/backend/users/profile` (needs MEA ID login) and `developers.mea.or.th`.
- DNS-dead or unreachable from this machine: pea-volta.com, elexa.egat.co.th, evstation.pttor.com, ev-charging.in.th.
- OCM / PlugShare / Google: all return auth errors without key (quoted above).

## Recommendation (best coverage with live status)

1. **EA Anywhere website endpoint** - only Thai network found with truly live, no-login, per-connector availability (412 stations, nationwide via bbox).
2. **Google Places API (New) evChargeOptions** - get a key, test in a few Thai sites; use for locations of every network and check whether `availableCount` ever appears (likely Tesla and maybe some). Costs money; cache.
3. **Open Charge Map (free key)** - broad location layer for all networks (PluZ, EleXA, Evolt, SHARGE, etc.), show as "status unknown".
4. **PEA VOLTA KML** (static, ~480 sites) + **supercharge.info** Thai sites (63 Tesla) as offline-cacheable location layers (refresh weekly).
5. Optional: EA platform `agency=1/3/4` feeds for EGAT/MEA/PEA locations (no status), ask operators (EGAT/EleXA, OR, PEA) for OCPI access if live status for them matters; the apps have it but no public endpoint exists. Reverse-engineering the app APIs was out of scope (auth required / not attempted).

UI suggestion: three states per marker - live (EA), static (others, "status unknown"), with age of last fetch.
