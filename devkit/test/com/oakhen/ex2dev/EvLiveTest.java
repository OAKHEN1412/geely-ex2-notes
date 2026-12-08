package com.oakhen.ex2dev;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.json.JSONArray;
import org.json.JSONObject;

/** ทดสอบ EvLive บนคอม: bash devkit/test/run_evmap_test.sh [--live] */
public class EvLiveTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static String read(String dir, String f) throws Exception { return new String(Files.readAllBytes(new File(dir, f).toPath()), "UTF-8"); }

    static EvLive.St byId(List<EvLive.St> l, String id) { for (EvLive.St s : l) if (s.id.equals(id)) return s; return null; }

    public static void main(String[] a) throws Exception {
        String data = a[0];
        boolean live = a.length > 1 && a[1].equals("--live");

        System.out.println("1) แปลงสถานะ EA → สถานะของเรา");
        check("available".equals(EvLive.mapStatus("Open", 3, 1)), "Open + มีหัวว่าง → available");
        check("in_use".equals(EvLive.mapStatus("Open", 0, 2)), "Open + ไม่มีหัวว่างเลย → in_use");
        check("in_use".equals(EvLive.mapStatus("In Use", 0, 3)), "In Use → in_use");
        check("in_use".equals(EvLive.mapStatus("Reserved", 0, 1)), "Reserved ไม่มีหัวว่าง → in_use");
        check("available".equals(EvLive.mapStatus("Reserved", 1, 1)), "Reserved แต่ยังมีหัวว่าง → available");
        check("offline".equals(EvLive.mapStatus("Maintenance", 0, 1)), "Maintenance → offline");
        check("offline".equals(EvLive.mapStatus("Temporarily Closed", 0, 1)), "Temporarily Closed → offline");
        check("offline".equals(EvLive.mapStatus("Temporarily Closed", 2, 1)), "Temporarily Closed ต่อให้มีหัวว่าง → offline");
        check("closed".equals(EvLive.mapStatus("Permanent Closed", 0, 1)), "Permanent Closed → closed");
        check("closed".equals(EvLive.mapStatus("Closed", 0, 1)), "Closed → closed");
        check("unknown".equals(EvLive.mapStatus("", null, 0)), "ไม่มีข้อมูล → unknown");
        check("unknown".equals(EvLive.mapStatus("Open", null, 0)), "Open แต่ไม่มีหัวชาร์จในข้อมูล → unknown");

        System.out.println("2) อ่านกำลังไฟ (kW)");
        check(EvLive.parseKw("Power electricity 55.00 kW") == 55.0, "55.00 kW → 55");
        check(EvLive.parseKw("Power electricity 35.00 - 38.00 kW") == 38.0, "ช่วง 35-38 → 38");
        check(EvLive.parseKw("Power electricity 11.04 - 22.08 kW") == 22.08, "ช่วง 11.04-22.08 → 22.08");
        check(EvLive.parseKw("Power electricity 0.00 kW") == 0.0, "0.00 → 0");
        check(EvLive.parseKw(null) == 0.0 && EvLive.parseKw("") == 0.0, "null/ว่าง → 0");

        System.out.println("3) ตัวอย่างจริง EA (devkit/test/data/ea_sample.json)");
        List<EvLive.St> ea = EvLive.parseEa(read(data, "ea_sample.json"), 1234L);
        check(ea.size() == 23, "จำนวนสถานี 23 (ได้ " + ea.size() + ")");
        Map<String, Integer> cnt = new TreeMap<String, Integer>();
        for (EvLive.St s : ea) cnt.merge(s.status, 1, Integer::sum);
        System.out.println("       " + cnt);
        check(cnt.getOrDefault("available", 0) == 11 && cnt.getOrDefault("in_use", 0) == 1 && cnt.getOrDefault("closed", 0) == 6
                && cnt.getOrDefault("offline", 0) == 5, "Open 11→available, In Use→in_use, Closed+Permanent 6→closed, Temp+Maint 5→offline");
        EvLive.St s243 = byId(ea, "243");
        check(s243 != null && s243.status.equals("available") && s243.live && s243.src.equals("ea") && s243.updated == 1234L, "243 Chamchuri: available, live, src=ea, updated");
        check(s243 != null && s243.conns.size() == 3, "243: 3 ชนิดหัว");
        EvLive.Conn ccs = s243 == null ? null : s243.conns.get(2);
        check(ccs != null && ccs.type.equals("CCS 2") && ccs.kind.equals("DC") && ccs.kw == 30.0 && ccs.avail == 1 && ccs.total == null, "243: CCS 2 / DC / 30 kW / ว่าง 1 / total=null");
        EvLive.Conn t1 = s243 == null ? null : s243.conns.get(0);
        check(t1 != null && t1.kind.equals("AC") && t1.avail == 0 && t1.kw == 22.08, "243: Type 1 AC 22.08 kW ว่าง 0");
        EvLive.St s509 = byId(ea, "509");
        check(s509 != null && s509.conns.get(1).kw == 38.0, "509: ช่วง 35-38 kW → 38");
        check("in_use".equals(byId(ea, "356").status), "356 (In Use, ว่าง 0 ทุกหัว) → in_use");
        check("offline".equals(byId(ea, "771").status), "771 Maintenance → offline");
        check("offline".equals(byId(ea, "212").status) && byId(ea, "212").conns.isEmpty(), "212 Temporarily Closed ไม่มีหัว → offline");
        check("closed".equals(byId(ea, "2").status), "2 Siam Paragon Permanent Closed → closed");
        JSONObject j243 = s243.json();
        check(j243.getString("status").equals("available") && j243.getJSONArray("connectors").getJSONObject(2).isNull("total")
                && j243.getJSONArray("connectors").getJSONObject(2).getInt("available") == 1 && j243.getBoolean("live"), "JSON ออกมารูปแบบตามสเปก");
        // Open แต่ไม่มีหัวว่างเลย (ไม่มีในตัวอย่าง → สร้างเอง)
        List<EvLive.St> syn = EvLive.parseEa("{\"success\":true,\"data\":[{\"id\":\"9\",\"name\":\"X\",\"latitude\":13.7,\"longitude\":100.5,\"status\":\"Open\","
                + "\"list_connector\":[{\"connector_type_name\":\"CCS 2\",\"charger_type_name\":\"DC\",\"total_available\":0,\"discharge_electricity\":\"Power electricity 120.00 kW\"}]}]}", 1L);
        check(syn.size() == 1 && syn.get(0).status.equals("in_use"), "Open + หัวว่าง 0 → in_use");
        boolean authThrown = false;
        try { EvLive.parseEa("[]", 1L); } catch (Exception e) { authThrown = "auth".equals(e.getMessage()); }
        check(authThrown, "ตอบ [] (ไม่มี/ผิดคีย์) → โยน auth");

        System.out.println("4) KML ของ PEA VOLTA");
        List<EvLive.Pt> kml = EvLive.parseKml(read(data, "kml_sample.xml"));
        check(kml.size() == 4, "ได้ 4 จุด (ข้าม Placemark ที่ไม่มี Point) — ได้ " + kml.size());
        check(kml.get(0).name.equals("PEA VOLTA นครราชสีมา") && Math.abs(kml.get(0).lat - 14.97424412) < 1e-9 && Math.abs(kml.get(0).lng - 102.0835495) < 1e-9, "จุดแรก: ชื่อไทย + lat/lng (KML เรียง lng,lat)");
        check(kml.get(0).kw == 50.0 && kml.get(1).kw == 50.0, "โฟลเดอร์ \"50 kW (1)\" → 50 kW");
        check(kml.get(1).name.equals("PEA VOLTA R&D Hub"), "&amp; ถูกแปลงกลับ");
        check(kml.get(2).kw == 25.0 && kml.get(2).name.equals("PEA VOLTA เชียงใหม่"), "โฟลเดอร์ \"DC VOLTA 25 KW\" → 25 kW");
        check(kml.get(3).kw == 0.0, "โฟลเดอร์ \"VOLTA HUB\" → ไม่ทราบ kW (0)");

        System.out.println("5) Tesla (supercharge.info) — กรองไทย + OPEN เท่านั้น แบบสตรีม");
        String sc = read(data, "sc_sample.json");
        for (int chunk : new int[]{65536, 97, 13, 7}) {   // ก้อนเล็ก ๆ ทดสอบเรคอร์ดคร่อมขอบก้อน
            List<EvLive.Pt> tes = EvLive.parseSupercharge(new StringReader(sc), chunk);
            check(tes.size() == 2 && tes.get(0).name.contains("VT Namnuang") && tes.get(1).name.contains("Central World"), "chunk=" + chunk + ": ได้ 2 ไซต์ไทยที่ OPEN (ข้าม CONSTRUCTION/ต่างประเทศ) — ได้ " + tes.size());
            if (tes.size() == 2) check(tes.get(0).kw == 250 && tes.get(0).stalls == 4 && tes.get(0).type.equals("CCS 2") && tes.get(1).stalls == 8, "chunk=" + chunk + ": kW/stall/ปลั๊ก");
        }

        System.out.println("6) dedup: ตัดจุดคงที่ที่ห่างตู้สด EA ≤ 60 ม.");
        EvLive.St liveS = mk("L", 13.7500, 100.5000, true);
        EvLive.St n40 = mk("n40", 13.7500 + 40.0 / 111195.0, 100.5000, false);     // ~40 ม.
        EvLive.St n59 = mk("n59", 13.7500, 100.5000 + 59.0 / (111195.0 * Math.cos(Math.toRadians(13.75))), false);   // ~59 ม.
        EvLive.St n80 = mk("n80", 13.7500 + 80.0 / 111195.0, 100.5000, false);     // ~80 ม.
        EvLive.St far = mk("far", 13.80, 100.50, false);
        List<EvLive.St> kept = EvLive.dedup(Collections.singletonList(liveS), java.util.Arrays.asList(n40, n59, n80, far), 60);
        check(kept.size() == 2 && kept.get(0) == n80 && kept.get(1) == far, "40 ม. และ 59 ม. ถูกตัด · 80 ม. และไกลกว่าอยู่ครบ (เหลือ " + kept.size() + ")");
        check(EvLive.dedup(Collections.<EvLive.St>emptyList(), java.util.Arrays.asList(n40, far), 60).size() == 2, "ไม่มีตู้สด → ไม่ตัดอะไร");

        System.out.println("7) คีย์ EA: ดึงจาก evmap.js · แคช · คีย์เปลี่ยนแล้วดึงใหม่เอง (Http จำลอง)");
        check("abc 12345678".equals(EvLive.extractKey("headers: { 'x-api-key': 'abc 12345678' },")), "extractKey (เครื่องหมาย ')");
        check("zz-key-1234567".equals(EvLive.extractKey("{\"x-api-key\" : \"zz-key-1234567\"}")), "extractKey (เครื่องหมาย \")");
        check(EvLive.extractKey("nothing here") == null, "ไม่มี → null");
        File tmp = Files.createTempDirectory("evlive").toFile();
        final String[] serverKey = {"key-ONE-0000000"};
        final int[] jsHits = {0}, apiHits = {0};
        final String eaOk = read(data, "ea_sample.json");
        EvLive.Http fake = new EvLive.Http() {
            public InputStream open(String url, String[] h, int ms) throws Exception {
                if (url.endsWith("/js/evmap.js")) { jsHits[0]++; return bytes("var h={headers:{ 'x-api-key': '" + serverKey[0] + "' }};"); }
                if (url.contains("agency=5")) apiHits[0]++;   // นับเฉพาะ EA สด (เธรดรีเฟรช static เบื้องหลังก็ยิง fake นี้ด้วย)
                String k = null; for (int i = 0; h != null && i + 1 < h.length; i += 2) if (h[i].equals("x-api-key")) k = h[i + 1];
                return bytes(serverKey[0].equals(k) ? eaOk : "[]");   // EA ตอบ [] เมื่อคีย์ผิด
            }
        };
        check(EvLive.apiKey(tmp, fake, false).equals("key-ONE-0000000") && jsHits[0] == 1, "ครั้งแรกดึง evmap.js 1 ครั้ง");
        check(EvLive.apiKey(tmp, fake, false).equals("key-ONE-0000000") && jsHits[0] == 1, "ครั้งที่สองใช้แคชไฟล์ (ไม่ดึงซ้ำ)");
        serverKey[0] = "key-TWO-0000000";   // EA หมุนคีย์
        String body = EvLive.eaBody(tmp, fake, 5, 13.6, 100.4, 13.9, 100.7, 12);
        check(body.contains("Siam Paragon") && jsHits[0] == 2 && EvLive.apiKey(tmp, fake, false).equals("key-TWO-0000000"), "คีย์เก่าถูกปฏิเสธ → ดึง evmap.js ใหม่ → ลองซ้ำสำเร็จ");
        EvLive.Http dead = new EvLive.Http() { public InputStream open(String u, String[] h, int ms) throws Exception { throw new java.io.IOException("offline"); } };
        check(EvLive.apiKey(tmp, dead, false).equals("key-TWO-0000000"), "เน็ตล่ม ใช้คีย์ที่แคชไว้");

        System.out.println("8) query รวม (Http จำลอง): แคช 60 วิ + สถานะแหล่ง + dedup กับ OSM");
        File d2 = Files.createTempDirectory("evlive2").toFile();
        serverKey[0] = "key-ONE-0000000"; apiHits[0] = 0; jsHits[0] = 0;
        // OSM 2 จุด: จุดหนึ่งซ้อนกับ Chamchuri Square (EA 243) อีกจุดห่างออกไป
        EvLive.St c243 = byId(ea, "243");
        List<EvLive.Pt> osm = new ArrayList<EvLive.Pt>();
        osm.add(new EvLive.Pt(c243.lat + 0.0002, c243.lng, "OSM dup"));     // ~22 ม.
        osm.add(new EvLive.Pt(13.72, 100.50, "OSM only"));
        JSONObject r1 = EvLive.query(d2, fake, 13.7425, 100.5325, 10, osm, 99L);
        JSONObject src1 = r1.getJSONObject("sources");
        check(src1.getJSONObject("ea").getBoolean("ok") && src1.getJSONObject("ea").getInt("count") > 0, "sources.ea ok + count=" + src1.getJSONObject("ea").getInt("count"));
        check(src1.getJSONObject("osm").getInt("count") == 1 && r1.getInt("dedup") >= 1, "OSM ที่ซ้อนตู้ EA ถูกตัด (เหลือ 1, dedup=" + r1.getInt("dedup") + ")");
        check(src1.has("pea") && src1.has("tesla") && src1.has("egat") && src1.has("mea"), "มีสถานะครบทุกแหล่ง");
        JSONArray st = r1.getJSONArray("stations");
        boolean liveFirst = st.length() > 0 && st.getJSONObject(0).getBoolean("live");
        check(liveFirst && r1.getJSONObject("center").getDouble("km") == 10.0, "ตู้สดมาก่อน + center ถูกต้อง");
        int hits = apiHits[0];
        EvLive.query(d2, fake, 13.7430, 100.5330, 10, osm, 99L);
        check(apiHits[0] == hits, "ยิงซ้ำภายใน 60 วิ (ขยับนิดเดียว) ใช้แคชช่องเดิม — ไม่ยิง EA เพิ่ม");

        if (live) {
            System.out.println("9) LIVE: EA จริง กรอบกรุงเทพ 13.6–13.9N 100.4–100.7E (ผ่านโค้ด EvLive)");
            File d3 = Files.createTempDirectory("evlive3").toFile();
            String body3 = EvLive.eaBody(d3, EvLive.NET, 5, 13.6, 100.4, 13.9, 100.7, 12);
            List<EvLive.St> all = EvLive.parseEa(body3, System.currentTimeMillis());
            Map<String, Integer> c3 = new TreeMap<String, Integer>();
            Map<String, Integer> raw = new TreeMap<String, Integer>();
            int withAvail = 0;
            org.json.JSONArray ra = new JSONObject(body3).getJSONArray("data");
            for (int i = 0; i < ra.length(); i++) raw.merge(ra.getJSONObject(i).optString("status"), 1, Integer::sum);
            for (EvLive.St s : all) { c3.merge(s.status, 1, Integer::sum); for (EvLive.Conn c : s.conns) if (c.avail != null && c.avail > 0) { withAvail++; break; } }
            System.out.println("       body " + body3.length() + " bytes, stations " + all.size());
            System.out.println("       EA raw status      : " + raw);
            System.out.println("       mapped status      : " + c3);
            System.out.println("       key                : cached from evmap.js = " + (new File(d3, "evlive_key.json").exists()));
            check(all.size() > 50, "ได้สถานีมากกว่า 50");
            int sum = 0; for (int v : c3.values()) sum += v;
            check(sum == all.size(), "ทุกสถานีถูกจัดสถานะ");
            check(c3.getOrDefault("available", 0) + c3.getOrDefault("in_use", 0) > 0, "มีตู้ที่เปิดใช้งานอยู่จริง (available+in_use > 0)");
            System.out.println("       สถานีที่มีหัวว่างอย่างน้อย 1: " + withAvail);
            System.out.println("9b) LIVE: query เต็ม (EA สด + static จริง) รอบกรุงเทพ 25 กม.");
            long t0 = System.currentTimeMillis();
            JSONObject q = EvLive.query(d3, EvLive.NET, 13.75, 100.52, 25, new ArrayList<EvLive.Pt>(), 0);
            System.out.println("       query แรก " + (System.currentTimeMillis() - t0) + " ms · static กำลังโหลดเบื้องหลัง");
            for (int i = 0; i < 120; i++) {   // รอ static ครบสูงสุด 2 นาที
                boolean busy = false;
                for (String s2 : EvLive.STATIC_SRC) if (EvLive.staticSet(d3, s2).pts.isEmpty() && EvLive.lastErr(d3, s2) == null) busy = true;
                if (!busy) break;
                Thread.sleep(1000);
            }
            q = EvLive.query(d3, EvLive.NET, 13.75, 100.52, 25, new ArrayList<EvLive.Pt>(), 0);
            JSONObject so = q.getJSONObject("sources");
            for (String k : new String[]{"ea", "pea", "tesla", "egat", "mea"}) System.out.println("       " + k + " " + so.getJSONObject(k));
            System.out.println("       stations=" + q.getJSONArray("stations").length() + " dedup=" + q.getInt("dedup")
                    + " static ในไฟล์: pea=" + EvLive.staticSet(d3, "pea").pts.size() + " tesla=" + EvLive.staticSet(d3, "tesla").pts.size()
                    + " egat=" + EvLive.staticSet(d3, "egat").pts.size() + " mea=" + EvLive.staticSet(d3, "mea").pts.size());
            check(so.getJSONObject("ea").getBoolean("ok"), "sources.ea ok");
            check(EvLive.staticSet(d3, "pea").pts.size() > 300, "PEA KML > 300 จุด");
            check(EvLive.staticSet(d3, "tesla").pts.size() > 20, "Tesla TH > 20 ไซต์");
            check(EvLive.staticSet(d3, "egat").pts.size() > 50, "EGAT > 50 จุด");
        }

        System.out.println(fail == 0 ? "\nผ่านทั้งหมด" : "\nล้มเหลว " + fail + " ข้อ");
        System.exit(fail == 0 ? 0 : 1);
    }

    static InputStream bytes(String s) throws Exception { return new ByteArrayInputStream(s.getBytes("UTF-8")); }

    static EvLive.St mk(String id, double lat, double lng, boolean live) {
        EvLive.St s = new EvLive.St(); s.id = id; s.lat = lat; s.lng = lng; s.live = live; s.src = live ? "ea" : "osm"; s.name = id; return s;
    }
}
