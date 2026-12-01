"""ดึงที่ชาร์จรถยนต์ไฟฟ้าทั้งประเทศไทยจาก OpenStreetMap (Overpass) → devkit/data/chargers_th.json (ฝังใน APK เป็นข้อมูลตั้งต้น)
รูปแบบกะทัดรัด: {"t": เวลา(ms), "c": [[lat, lng, "ชื่อ"], ...]} — แอปอัปเดตเองทุก 7 วัน (ChargerDb)
ใช้: py tools/fetch_chargers.py [ไฟล์ json ของ Overpass ที่โหลดไว้แล้ว]"""
import json, sys, time, urllib.parse, urllib.request
Q = '[out:json][timeout:180];area["ISO3166-1"="TH"][admin_level=2]->.a;nwr(area.a)[amenity=charging_station][motorcar!=no];out center tags;'
if len(sys.argv) > 1:
    d = json.load(open(sys.argv[1], encoding="utf-8"))
else:
    req = urllib.request.Request("https://overpass-api.de/api/interpreter", data=urllib.parse.urlencode({"data": Q}).encode(),
                                 headers={"User-Agent": "EX2-OAKHEN/1.0"})
    d = json.load(urllib.request.urlopen(req, timeout=240))
out = []
for e in d["elements"]:
    lat = e.get("lat", e.get("center", {}).get("lat")); lng = e.get("lon", e.get("center", {}).get("lon"))
    if lat is None: continue
    t = e.get("tags", {})
    out.append([round(lat, 6), round(lng, 6), t.get("name") or t.get("operator") or t.get("brand") or "สถานีชาร์จ"])
json.dump({"t": int(time.time() * 1000), "c": out}, open("devkit/data/chargers_th.json", "w", encoding="utf-8"), ensure_ascii=False, separators=(",", ":"))
print(len(out), "chargers")
