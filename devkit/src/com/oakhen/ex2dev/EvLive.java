package com.oakhen.ex2dev;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * แผนที่ตู้ชาร์จสด (docs/20-ev-charger-sources.md) — รวมหลายแหล่งเป็น JSON เดียว
 *  - สด: EA Anywhere (สถานะรายหัวชาร์จ) ผ่าน endpoint ของเว็บ eaanywhere.com · คีย์ x-api-key ดึงจาก /js/evmap.js (แคช 24 ชม. · คีย์เปลี่ยน = ดึงใหม่เอง)
 *  - คงที่ (status "unknown"): PEA VOLTA (KML), Tesla TH (supercharge.info), EGAT EleXA + MEA (EA agency 1/3), OSM (ChargerDb) · รีเฟรชไม่เกินทุก 7 วัน เก็บใน files/
 *  - จุดคงที่ที่อยู่ห่างตู้สด EA ไม่เกิน 60 ม. ถูกตัดทิ้ง
 * ใช้ java.* + org.json ล้วน (Context ใช้เฉพาะ json() ตัวห่อ) → ทดสอบบนคอมได้ (devkit/test/run_evmap_test.sh)
 * ทุกเมธอดที่ต่อเน็ต: ห้ามเรียกบนเธรด main/VHAL · ความผิดพลาดรายแหล่งอยู่ใน sources.<src>.err ไม่ทำให้ทั้งก้อนล้ม
 */
final class EvLive {
    static final String EA = "https://www.eaanywhere.com";
    static final String KML_URL = "https://www.google.com/maps/d/kml?mid=1HGW0AWNfy1UmC82D3A8S6YqlQ7VfoTRz&forcekml=1";
    static final String SC_URL = "https://supercharge.info/service/supercharge/allSites";
    static final long KEY_TTL = 24L * 3600 * 1000, TILE_TTL = 60L * 1000, STATIC_TTL = 7L * 24 * 3600 * 1000, RETRY_MS = 30L * 60 * 1000;
    static final double GRID = 0.05;        // ปัดกรอบค้นเป็นช่อง ~5.5 กม. → รถขยับนิดหน่อยยังใช้แคชเดิม (ยิง EA ไม่เกิน 1 ครั้ง/ช่อง/นาที)
    static final double DEDUP_M = 60;
    static final int MAX_STATIC = 1200;
    static final String[] STATIC_SRC = {"pea", "tesla", "egat", "mea"};   // + "osm" จาก ChargerDb

    private EvLive() {}

    // ---------- ชนิดข้อมูล ----------

    static final class Conn {
        String type, kind; double kw; Integer avail, total;
        JSONObject json() throws Exception {
            return new JSONObject().put("type", type == null ? "" : type).put("kind", kind == null ? "" : kind)
                    .put("kw", kw > 0 ? (Object) kw : JSONObject.NULL)
                    .put("available", avail == null ? JSONObject.NULL : (Object) avail)
                    .put("total", total == null ? JSONObject.NULL : (Object) total);
        }
    }

    static final class St {
        String id, src, name, addr, status = "unknown"; double lat, lng; boolean live; long updated;
        List<Conn> conns = new ArrayList<Conn>();
        double distKm;
        JSONObject json() throws Exception {
            JSONArray cs = new JSONArray();
            for (Conn c : conns) cs.put(c.json());
            JSONObject o = new JSONObject().put("id", id).put("src", src).put("name", name).put("lat", lat).put("lng", lng)
                    .put("status", status).put("connectors", cs).put("live", live).put("updated", updated);
            if (addr != null && !addr.isEmpty()) o.put("addr", addr);
            return o;
        }
    }

    /** จุดคงที่ (ไม่มีสถานะสด) · row ในไฟล์แคช: [lat,lng,name,kw,stalls,kind,type,id] */
    static final class Pt {
        double lat, lng, kw; int stalls; String name, kind = "", type = "", id = "";
        Pt(double lat, double lng, String name) { this.lat = lat; this.lng = lng; this.name = name; }
    }

    interface Http { InputStream open(String url, String[] headers, int timeoutMs) throws Exception; }

    // ---------- เน็ต ----------

    static final Http NET = new Http() {
        public InputStream open(String url, String[] headers, int timeoutMs) throws Exception {
            final HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            boolean ok = false;
            try {
                c.setConnectTimeout(10000);
                c.setReadTimeout(timeoutMs);
                c.setRequestProperty("User-Agent", "EX2-OAKHEN/1.0 (car head unit)");
                c.setRequestProperty("Accept-Encoding", "gzip");   // ตั้งเอง = ต้องแตก gzip เอง (ทั้ง JDK และ Android)
                if (headers != null) for (int i = 0; i + 1 < headers.length; i += 2) c.setRequestProperty(headers[i], headers[i + 1]);
                int code = c.getResponseCode();
                if (code != 200) throw new IOException("HTTP " + code);
                InputStream in = c.getInputStream();
                if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
                ok = true;
                return new FilterInputStream(in) {
                    @Override public void close() throws IOException { try { super.close(); } finally { c.disconnect(); } }
                };
            } finally { if (!ok) c.disconnect(); }
        }
    };

    static byte[] readAll(InputStream in, int max, long deadlineMs) throws IOException {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream(1 << 16);
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
                if (b.size() > max) throw new IOException("response too large");
                if (System.currentTimeMillis() > deadlineMs) throw new IOException("timeout");
            }
            return b.toByteArray();
        } finally { try { in.close(); } catch (Throwable ignored) {} }
    }

    static String getString(Http http, String url, String[] headers, int max) throws Exception {
        return new String(readAll(http.open(url, headers, 15000), max, System.currentTimeMillis() + 40000), "UTF-8");
    }

    // ---------- คีย์ EA (ดึงจาก evmap.js ของเว็บ ไม่ฝังในโค้ด) ----------

    private static final Object KEY_LOCK = new Object();
    private static long sKeyFailAt;

    /** หาค่า x-api-key ใน evmap.js · null = ไม่เจอ */
    static String extractKey(String js) {
        int i = js == null ? -1 : js.indexOf("x-api-key");
        while (i >= 0) {
            int c = js.indexOf(':', i);
            if (c < 0) return null;
            int q = c + 1;
            while (q < js.length() && Character.isWhitespace(js.charAt(q))) q++;
            if (q < js.length() && (js.charAt(q) == '\'' || js.charAt(q) == '"')) {
                int e = js.indexOf(js.charAt(q), q + 1);
                if (e > q + 8) return js.substring(q + 1, e);
            }
            i = js.indexOf("x-api-key", i + 9);
        }
        return null;
    }

    /** คีย์ปัจจุบัน: แคชไฟล์ 24 ชม. → ไม่งั้นดึง evmap.js ใหม่ · ดึงไม่ได้ = ใช้คีย์เก่าที่แคชไว้ · force = คีย์ถูกปฏิเสธ → ดึงใหม่ทันที */
    static String apiKey(File dir, Http http, boolean force) throws Exception {
        synchronized (KEY_LOCK) {
            File f = new File(dir, "evlive_key.json");
            String cached = null; long t = 0;
            try {
                if (f.exists()) { JSONObject o = new JSONObject(readFile(f)); cached = o.optString("k", null); t = o.optLong("t"); }
            } catch (Throwable ignored) {}
            long now = System.currentTimeMillis();
            if (!force && cached != null && now - t < KEY_TTL) return cached;
            if (!force && cached != null && now - sKeyFailAt < 5 * 60 * 1000) return cached;   // เพิ่งดึงไม่ผ่าน → ไม่ลองซ้ำถี่
            try {
                String k = extractKey(getString(http, EA + "/js/evmap.js", null, 2 << 20));
                if (k == null) throw new Exception("key not found in evmap.js");
                writeFile(f, new JSONObject().put("k", k).put("t", now).toString());
                return k;
            } catch (Exception e) {
                sKeyFailAt = now;
                if (cached != null && !force) return cached;
                throw e;
            }
        }
    }

    // ---------- แปลงข้อมูล EA ----------

    /** "Power electricity 55.00 kW" → 55 · ช่วง "35.00 - 38.00 kW" → 38 (ค่าสูงสุด) · ไม่มี/0 → 0 */
    static double parseKw(String s) {
        if (s == null) return 0;
        double best = 0; int n = s.length(), i = 0;
        while (i < n) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') {
                int j = i;
                while (j < n && ((s.charAt(j) >= '0' && s.charAt(j) <= '9') || s.charAt(j) == '.')) j++;
                try { best = Math.max(best, Double.parseDouble(s.substring(i, j))); } catch (Throwable ignored) {}
                i = j;
            } else i++;
        }
        return best;
    }

    /**
     * สถานะสถานี EA → available | in_use | offline | closed | unknown
     *  - Permanent Closed / Closed → closed · Temporarily Closed / Maintenance → offline (ตัดสินก่อนดูหัวชาร์จ)
     *  - นอกนั้น: มีหัวว่างอย่างน้อย 1 → available · In Use / Reserved / Open แต่ไม่มีหัวว่าง → in_use · ไม่มีข้อมูล → unknown
     * availSum = ผลรวม total_available ของทุกหัว (null = ไม่มีข้อมูลหัวเลย) · nConn = จำนวนชนิดหัวที่ระบุ
     */
    static String mapStatus(String raw, Integer availSum, int nConn) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.US);
        if (s.contains("temporar")) return "offline";
        if (s.contains("closed")) return "closed";
        if (s.contains("maint") || s.contains("out of service") || s.contains("offline") || s.contains("unavailable") || s.contains("fault")) return "offline";
        if (availSum != null && availSum > 0) return "available";
        if (s.contains("in use") || s.contains("busy") || s.contains("occupied") || s.contains("charging") || s.contains("reserved")) return "in_use";
        if (s.equals("open") && nConn > 0) return "in_use";   // เปิดอยู่แต่ไม่มีหัวว่างเลย
        return "unknown";
    }

    /** ตอบของ stations_website → สถานี · ข้อความขึ้นต้น "[" = ไม่ผ่านคีย์ (EA ตอบ [] เมื่อไม่มี/ผิด key) → โยน "auth" */
    static List<St> parseEa(String body, long ts) throws Exception {
        String t = body == null ? "" : body.trim();
        if (t.startsWith("[")) throw new Exception("auth");
        JSONObject root = new JSONObject(t);
        JSONArray a = root.optJSONArray("data");
        if (a == null) throw new Exception(root.optString("message", "no data"));
        List<St> out = new ArrayList<St>(a.length());
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            double la = o.optDouble("latitude", Double.NaN), ln = o.optDouble("longitude", Double.NaN);
            if (Double.isNaN(la) || Double.isNaN(ln) || (la == 0 && ln == 0)) continue;
            St s = new St();
            s.id = o.optString("id"); s.src = "ea"; s.name = o.optString("name", "EA Anywhere"); s.addr = o.optString("address", "");
            s.lat = la; s.lng = ln; s.live = true; s.updated = ts;
            JSONArray cs = o.optJSONArray("list_connector");
            int sum = 0; boolean any = false;
            if (cs != null) for (int k = 0; k < cs.length(); k++) {
                JSONObject c = cs.optJSONObject(k);
                if (c == null) continue;
                Conn cn = new Conn();
                cn.type = c.optString("connector_type_name", "");
                cn.kind = "DC".equalsIgnoreCase(c.optString("charger_type_name", "")) ? "DC" : "AC";
                cn.kw = parseKw(c.optString("discharge_electricity", ""));
                if (c.has("total_available") && !c.isNull("total_available")) { cn.avail = c.optInt("total_available", 0); sum += cn.avail; any = true; }
                // EA ไม่บอกจำนวนหัวทั้งหมด (total_available = หัวว่างของชนิดนั้น) → total = null
                s.conns.add(cn);
            }
            s.status = mapStatus(o.optString("status", ""), any ? (Integer) sum : null, s.conns.size());
            out.add(s);
        }
        return out;
    }

    // ---------- ตัวอ่านข้อมูลคงที่ ----------

    static String unescapeXml(String s) {
        if (s.indexOf('&') < 0) return s;
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&");
    }

    /** PEA VOLTA (Google My Maps KML) · ชื่อโฟลเดอร์ "50 kW (1)" → กำลังไฟ · ข้าม Placemark ที่ไม่มีพิกัดจุด */
    static List<Pt> parseKml(String kml) {
        List<Pt> out = new ArrayList<Pt>();
        int pos = 0;
        while (true) {
            int p = kml.indexOf("<Placemark", pos);
            if (p < 0) break;
            int e = kml.indexOf("</Placemark>", p);
            if (e < 0) break;
            pos = e + 12;
            String pm = kml.substring(p, e);
            int c1 = pm.indexOf("<coordinates>");
            if (c1 < 0) continue;
            int c2 = pm.indexOf("</coordinates>", c1);
            if (c2 < 0) continue;
            String[] xy = pm.substring(c1 + 13, c2).trim().split(",");
            if (xy.length < 2) continue;
            double lng, lat;
            try { lng = Double.parseDouble(xy[0].trim()); lat = Double.parseDouble(xy[1].trim()); } catch (Throwable t) { continue; }
            String name = "PEA VOLTA";
            int n1 = pm.indexOf("<name>");
            if (n1 >= 0) { int n2 = pm.indexOf("</name>", n1); if (n2 > n1) name = unescapeXml(pm.substring(n1 + 6, n2).trim()); }
            double kw = 0;
            int f = kml.lastIndexOf("<Folder>", p);
            if (f >= 0) {
                int fn = kml.indexOf("<name>", f);
                if (fn >= 0 && fn < p) { int fe = kml.indexOf("</name>", fn); if (fe > fn && fe < p) kw = folderKw(kml.substring(fn + 6, fe)); }
            }
            Pt pt = new Pt(lat, lng, name.isEmpty() ? "PEA VOLTA" : name);
            pt.kw = kw; pt.kind = "DC";
            out.add(pt);
        }
        return out;
    }

    /** "50 kW (1)" / "DC VOLTA 25 KW" → ตัวเลขหน้า kW · "VOLTA HUB" → 0 */
    static double folderKw(String name) {
        String u = name.toUpperCase(Locale.US);
        int k = u.indexOf("KW");
        if (k < 0) return 0;
        int e = k;
        while (e > 0 && u.charAt(e - 1) == ' ') e--;
        int b = e;
        while (b > 0 && (Character.isDigit(u.charAt(b - 1)) || u.charAt(b - 1) == '.')) b--;
        try { return b < e ? Double.parseDouble(u.substring(b, e)) : 0; } catch (Throwable t) { return 0; }
    }

    private static final String TH_MARK = "\"country\":\"Thailand\"", REC_START = "{\"id\":", REC_SEP = "},{\"id\":";

    /**
     * supercharge.info allSites (6.7 MB ทั้งโลก) แบบสตรีม — ไม่โหลดทั้งก้อนเป็นสตริงเดียว/ไม่ parse ทุกไซต์ (JIT ปิดบนจอ):
     * เจอเครื่องหมาย "country":"Thailand" เท่านั้นถึงตัดเรคอร์ดนั้นไป parse · เฉพาะ status OPEN
     */
    static List<Pt> parseSupercharge(Reader r, int chunk) throws IOException {
        List<Pt> out = new ArrayList<Pt>();
        char[] cb = new char[chunk];
        String carry = "";
        int n;
        while ((n = r.read(cb)) > 0) {
            String s = carry + new String(cb, 0, n);
            int pos = 0, keep = -1;
            while (true) {
                int j = s.indexOf(TH_MARK, pos);
                if (j < 0) break;
                int rs = s.lastIndexOf(REC_START, j);
                if (rs < pos) { pos = j + TH_MARK.length(); continue; }   // ต้นเรคอร์ดหลุดไปแล้ว (ไม่ควรเกิด) ข้าม
                int re = s.indexOf(REC_SEP, j);
                if (re < 0) { keep = rs; break; }   // เรคอร์ดยังมาไม่ครบ → เก็บไว้รอบหน้า
                addSite(out, s.substring(rs, re + 1));
                pos = re + 1;
            }
            if (keep < 0) {
                int ls = s.lastIndexOf(REC_START);
                keep = Math.max(pos, ls >= pos ? ls : s.length() - TH_MARK.length());
                if (keep < 0) keep = 0;
            }
            carry = s.substring(keep);
        }
        if (carry.contains(TH_MARK)) {
            int rs = carry.lastIndexOf(REC_START, carry.indexOf(TH_MARK));
            int end = carry.lastIndexOf('}');
            if (rs >= 0 && end > rs) addSite(out, carry.substring(rs, end + 1));
        }
        return out;
    }

    private static void addSite(List<Pt> out, String rec) {
        try {
            JSONObject o = new JSONObject(rec);
            if (!"Thailand".equals(o.optJSONObject("address") == null ? "" : o.getJSONObject("address").optString("country"))) return;
            if (!"OPEN".equalsIgnoreCase(o.optString("status"))) return;
            JSONObject g = o.optJSONObject("gps");
            if (g == null) return;
            Pt p = new Pt(g.getDouble("latitude"), g.getDouble("longitude"), "Tesla Supercharger " + o.optString("name", ""));
            p.kw = o.optDouble("powerKilowatt", 0); if (Double.isNaN(p.kw)) p.kw = 0;
            p.stalls = o.optInt("stallCount", 0); p.kind = "DC"; p.id = o.optString("id", "");
            JSONObject pl = o.optJSONObject("plugs");
            if (pl != null) {
                String bt = ""; int bn = -1;
                java.util.Iterator<String> it = pl.keys();
                while (it.hasNext()) { String k = it.next(); int v = pl.optInt(k, 0); if (v > bn) { bn = v; bt = k; } }
                p.type = bt.toLowerCase(Locale.US).equals("nacs") ? "NACS" : bt.toLowerCase(Locale.US).equals("ccs2") ? "CCS 2" : bt.toUpperCase(Locale.US);
            }
            out.add(p);
        } catch (Throwable ignored) {}
    }

    /** ตำแหน่ง EA agency 1/3 (ตอบ list_connector ว่าง ไม่มีสถานะ) → จุดคงที่ */
    static List<Pt> eaLocations(String body) throws Exception {
        List<Pt> out = new ArrayList<Pt>();
        for (St s : parseEa(body, 0)) { Pt p = new Pt(s.lat, s.lng, s.name); p.id = s.id; out.add(p); }
        return out;
    }

    // ---------- ข้อมูลคงที่: แคชไฟล์ + รีเฟรชเบื้องหลัง ----------

    static final class StaticSet { long t; List<Pt> pts = new ArrayList<Pt>(); }

    private static final Map<String, StaticSet> sStatic = new HashMap<String, StaticSet>();
    private static final Map<String, String> sErr = new HashMap<String, String>();
    private static final Map<String, Long> sAttempt = new HashMap<String, Long>();
    private static boolean sRefreshing;

    private static String k(File dir, String src) { return dir.getPath() + "|" + src; }

    static synchronized String lastErr(File dir, String src) { return sErr.get(k(dir, src)); }

    private static File staticFile(File dir, String src) { return new File(dir, "evlive_" + src + ".json"); }

    static synchronized StaticSet staticSet(File dir, String src) {
        StaticSet s = sStatic.get(k(dir, src));
        if (s != null) return s;
        s = new StaticSet();
        try {
            File f = staticFile(dir, src);
            if (f.exists()) {
                JSONObject o = new JSONObject(readFile(f));
                s.t = o.optLong("t");
                JSONArray a = o.getJSONArray("p");
                for (int i = 0; i < a.length(); i++) {
                    JSONArray r = a.getJSONArray(i);
                    Pt p = new Pt(r.getDouble(0), r.getDouble(1), r.optString(2, ""));
                    p.kw = r.optDouble(3, 0); p.stalls = r.optInt(4, 0); p.kind = r.optString(5, ""); p.type = r.optString(6, ""); p.id = r.optString(7, "");
                    s.pts.add(p);
                }
            }
        } catch (Throwable t) { s = new StaticSet(); sErr.put(k(dir, src), "cache: " + t.getMessage()); }
        sStatic.put(k(dir, src), s);
        return s;
    }

    static void saveStatic(File dir, String src, List<Pt> pts, long now) throws Exception {
        JSONArray a = new JSONArray();
        for (Pt p : pts) a.put(new JSONArray().put(p.lat).put(p.lng).put(p.name).put(p.kw).put(p.stalls).put(p.kind).put(p.type).put(p.id));
        writeFile(staticFile(dir, src), new JSONObject().put("t", now).put("p", a).toString());
        StaticSet s = new StaticSet(); s.t = now; s.pts = pts;
        synchronized (EvLive.class) { sStatic.put(k(dir, src), s); sErr.remove(k(dir, src)); }
    }

    /** เรียกทุก query: ถ้ามีแหล่งที่ไม่มี/เก่ากว่า 7 วัน (และไม่ได้ลองใน 30 นาทีล่าสุด) → เริ่มเธรดรีเฟรชเบื้องหลังหนึ่งตัว */
    static void ensureStatic(final File dir, final Http http) {
        final List<String> due = new ArrayList<String>();
        long now = System.currentTimeMillis();
        synchronized (EvLive.class) {
            if (sRefreshing) return;
            for (String src : STATIC_SRC) {
                StaticSet s = staticSet(dir, src);
                Long at = sAttempt.get(k(dir, src));
                if ((s.pts.isEmpty() || now - s.t > STATIC_TTL) && (at == null || now - at > RETRY_MS)) due.add(src);
            }
            if (due.isEmpty()) return;
            sRefreshing = true;
        }
        Thread t = new Thread(new Runnable() { public void run() {
            try { for (String src : due) refreshOne(dir, http, src); }
            finally { synchronized (EvLive.class) { sRefreshing = false; } }
        } }, "ex2-evlive-static");
        t.setDaemon(true);
        t.start();
    }

    static void refreshOne(File dir, Http http, String src) {
        synchronized (EvLive.class) { sAttempt.put(k(dir, src), System.currentTimeMillis()); }
        try {
            List<Pt> pts;
            if (src.equals("pea")) {
                pts = parseKml(new String(readAll(http.open(KML_URL, null, 15000), 4 << 20, System.currentTimeMillis() + 60000), "UTF-8"));
            } else if (src.equals("tesla")) {
                InputStream in = http.open(SC_URL, null, 15000);
                try { pts = parseSupercharge(new java.io.InputStreamReader(in, "UTF-8"), 65536); } finally { try { in.close(); } catch (Throwable ignored) {} }
            } else {
                String body = eaBody(dir, http, src.equals("egat") ? 1 : 3, 5.0, 97.0, 21.0, 106.0, 5);
                pts = eaLocations(body);
            }
            if (pts.isEmpty()) throw new Exception("ไม่พบข้อมูล");
            saveStatic(dir, src, pts, System.currentTimeMillis());
        } catch (Throwable e) {
            synchronized (EvLive.class) { sErr.put(k(dir, src), String.valueOf(e.getMessage() == null ? e.toString() : e.getMessage())); }
        }
    }

    // ---------- EA สด: ดึงเป็นช่อง (tile) แคช 60 วิ ----------

    static final class Tile { long fetched, dataT; List<St> st; String err; }

    private static final Object TILE_LOCK = new Object();
    private static final LinkedHashMap<String, Tile> TILES = new LinkedHashMap<String, Tile>();

    static String eaUrl(int agency, int zoom, double n, double e, double s, double w) {
        return String.format(Locale.US, EA + "/webservices/stations_website?agency=%d&zoom=%d&lang=en&ne_lat=%.5f&ne_lon=%.5f&sw_lat=%.5f&sw_lon=%.5f", agency, zoom, n, e, s, w);
    }

    /** GET stations_website พร้อมคีย์ · EA ตอบ [] / 401 / 403 = คีย์ใช้ไม่ได้ → ดึง evmap.js ใหม่แล้วลองอีกครั้งเดียว */
    static String eaBody(File dir, Http http, int agency, double s, double w, double n, double e, int zoom) throws Exception {
        String url = eaUrl(agency, zoom, n, e, s, w);
        String key = apiKey(dir, http, false);
        for (int attempt = 0; ; attempt++) {
            String body = null; Exception err = null;
            try { body = getString(http, url, new String[]{"x-api-key", key, "Accept", "application/json"}, 8 << 20); }
            catch (Exception ex) { err = ex; }
            boolean rejected = (body != null && body.trim().startsWith("["))
                    || (err != null && err.getMessage() != null && (err.getMessage().startsWith("HTTP 401") || err.getMessage().startsWith("HTTP 403")));
            if (!rejected) { if (err != null) throw err; return body; }
            if (attempt > 0) throw new Exception("EA ปฏิเสธคีย์");
            String nk = apiKey(dir, http, true);
            if (nk.equals(key)) throw new Exception("EA ปฏิเสธคีย์ (คีย์ใน evmap.js ไม่เปลี่ยน)");
            key = nk;
        }
    }

    static Tile eaTile(File dir, Http http, double s, double w, double n, double e) {
        String k = String.format(Locale.US, "%.2f,%.2f,%.2f,%.2f", s, w, n, e);
        synchronized (TILE_LOCK) {
            long now = System.currentTimeMillis();
            Tile c = TILES.get(k);
            if (c != null && now - c.fetched < TILE_TTL) return c;   // ใหม่พอ (หรือเพิ่งล้มเหลว → ไม่ยิงซ้ำภายใน 60 วิ)
            Tile t = new Tile();
            t.fetched = now;
            try {
                t.st = parseEa(eaBody(dir, http, 5, s, w, n, e, 12), now);
                t.dataT = now;
            } catch (Throwable ex) {
                t.st = c == null ? null : c.st; t.dataT = c == null ? 0 : c.dataT;   // ล้มเหลว → ใช้ของเก่าที่มีต่อ
                t.err = String.valueOf(ex.getMessage() == null ? ex.toString() : ex.getMessage());
            }
            TILES.remove(k);
            TILES.put(k, t);
            while (TILES.size() > 6) TILES.remove(TILES.keySet().iterator().next());
            return t;
        }
    }

    // ---------- รวม ----------

    static double km(double la1, double ln1, double la2, double ln2) {
        double dLat = Math.toRadians(la2 - la1), dLng = Math.toRadians(ln2 - ln1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 12742 * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    /** ตัดจุดคงที่ที่อยู่ห่างตู้สดไม่เกิน meters ม. · คืนรายการที่เหลือ */
    static List<St> dedup(List<St> live, List<St> stat, double meters) {
        List<St> out = new ArrayList<St>(stat.size());
        double dLat = meters / 111000.0 * 1.2;   // กรองหยาบด้วยองศาก่อนคำนวณระยะจริง
        for (St s : stat) {
            boolean dup = false;
            for (St l : live) {
                if (Math.abs(l.lat - s.lat) > dLat) continue;
                if (km(l.lat, l.lng, s.lat, s.lng) * 1000 <= meters) { dup = true; break; }
            }
            if (!dup) out.add(s);
        }
        return out;
    }

    private static St fromPt(Pt p, String src, long ts) {
        St s = new St();
        s.src = src; s.name = p.name; s.lat = p.lat; s.lng = p.lng; s.updated = ts; s.live = false; s.status = "unknown";
        s.id = src + ":" + (p.id.isEmpty() ? String.format(Locale.US, "%.5f,%.5f", p.lat, p.lng) : p.id);
        if (p.kw > 0 || p.stalls > 0) {
            Conn c = new Conn();
            c.type = p.type; c.kind = p.kind.isEmpty() ? (p.kw >= 40 ? "DC" : "") : p.kind; c.kw = p.kw;
            c.total = p.stalls > 0 ? (Integer) p.stalls : null;
            s.conns.add(c);
        }
        return s;
    }

    private static JSONObject srcInfo(boolean ok, int count, long ts, String err) throws Exception {
        return new JSONObject().put("ok", ok).put("count", count).put("ts", ts).put("err", err == null ? JSONObject.NULL : (Object) err);
    }

    private static List<St> within(List<Pt> pts, String src, long ts, double lat, double lng, double radius) {
        List<St> out = new ArrayList<St>();
        double dLat = radius / 111.0 * 1.05, dLng = radius / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(lat)))) * 1.05;
        for (Pt p : pts) {
            if (Math.abs(p.lat - lat) > dLat || Math.abs(p.lng - lng) > dLng) continue;
            double d = km(lat, lng, p.lat, p.lng);
            if (d > radius) continue;
            St s = fromPt(p, src, ts); s.distKm = d;
            out.add(s);
        }
        return out;
    }

    /** แกนหลัก (ไม่ใช้ Android): osm = จุดจาก ChargerDb (อาจ null) */
    static JSONObject query(File dir, Http http, double lat, double lng, double radiusKm, List<Pt> osm, long osmT) throws Exception {
        radiusKm = Math.max(1, Math.min(80, radiusKm));
        long now = System.currentTimeMillis();
        JSONObject sources = new JSONObject();
        List<St> live = new ArrayList<St>();

        // EA สด — กรอบค้นปัดเป็นช่อง GRID แล้วกรองกลับเป็นวงกลมรัศมี radiusKm
        double dLat = radiusKm / 111.0, dLng = radiusKm / (111.32 * Math.max(0.2, Math.cos(Math.toRadians(lat))));
        double s = Math.floor((lat - dLat) / GRID) * GRID, n = Math.ceil((lat + dLat) / GRID) * GRID;
        double w = Math.floor((lng - dLng) / GRID) * GRID, e = Math.ceil((lng + dLng) / GRID) * GRID;
        try {
            Tile t = eaTile(dir, http, s, w, n, e);
            int cnt = 0;
            if (t.st != null) for (St x : t.st) {
                if (km(lat, lng, x.lat, x.lng) > radiusKm) continue;
                x.distKm = km(lat, lng, x.lat, x.lng);
                live.add(x); cnt++;
            }
            sources.put("ea", srcInfo(t.err == null, cnt, t.dataT, t.err));
        } catch (Throwable ex) { sources.put("ea", srcInfo(false, 0, 0, String.valueOf(ex.getMessage()))); }

        // คงที่
        ensureStatic(dir, http);
        List<St> stat = new ArrayList<St>();
        int dropped = 0;
        for (String src : STATIC_SRC) {
            StaticSet ss = staticSet(dir, src);
            List<St> in = within(ss.pts, src, ss.t, lat, lng, radiusKm);
            List<St> kept = dedup(live, in, DEDUP_M);
            dropped += in.size() - kept.size();
            String err = lastErr(dir, src);
            if (ss.pts.isEmpty() && err == null) err = "loading";
            stat.addAll(kept);
            sources.put(src, srcInfo(!ss.pts.isEmpty() && err == null, kept.size(), ss.t, ss.pts.isEmpty() || err != null ? err : null));
        }
        if (osm != null) {
            List<St> in = within(osm, "osm", osmT, lat, lng, radiusKm);
            List<St> kept = dedup(live, in, DEDUP_M);
            dropped += in.size() - kept.size();
            stat.addAll(kept);
            sources.put("osm", srcInfo(!osm.isEmpty(), kept.size(), osmT, osm.isEmpty() ? "ไม่มีข้อมูล" : null));
        }
        Collections.sort(stat, new Comparator<St>() { public int compare(St a, St b) { return Double.compare(a.distKm, b.distKm); } });
        if (stat.size() > MAX_STATIC) stat = stat.subList(0, MAX_STATIC);

        JSONArray arr = new JSONArray();
        for (St x : live) arr.put(x.json());
        for (St x : stat) arr.put(x.json());
        return new JSONObject().put("updated", now).put("center", new JSONObject().put("lat", lat).put("lng", lng).put("km", radiusKm))
                .put("sources", sources).put("dedup", dropped).put("stations", arr);
    }

    /** รายละเอียดสถานี EA (รูป/เวลาเปิด/หัวชาร์จ) — ส่งต่อ JSON ของ EA ตามเดิม · id ต้องเป็นอักขระปลอดภัย */
    static String detail(File dir, Http http, String id) throws Exception {
        if (id == null || !id.matches("[A-Za-z0-9_\\-]{1,64}")) throw new Exception("bad_id");
        String url = EA + "/webservices/stations_website/" + id + "/?lang=en";
        String key = apiKey(dir, http, false);
        String body;
        try { body = getString(http, url, new String[]{"x-api-key", key}, 1 << 20); }
        catch (Exception ex) {
            if (ex.getMessage() == null || !(ex.getMessage().startsWith("HTTP 401") || ex.getMessage().startsWith("HTTP 403"))) throw ex;
            body = getString(http, url, new String[]{"x-api-key", apiKey(dir, http, true)}, 1 << 20);
        }
        return new JSONObject().put("src", "ea").put("id", id).put("detail", new JSONObject(body.trim().startsWith("{") ? body : "{}")).toString();
    }

    // ---------- ตัวห่อ Android ----------

    /** JSON พร้อมส่ง (เรียกจากเธรดของ request) */
    static String json(Context c, double lat, double lng, double km) throws Exception {
        Context app = c.getApplicationContext();
        List<Pt> osm = new ArrayList<Pt>();
        long osmT = 0;
        try {
            for (NavHelper.Place p : ChargerDb.all(app)) osm.add(new Pt(p.lat, p.lng, p.name));
            osmT = ChargerDb.updatedAt(app);
        } catch (Throwable ignored) {}
        return query(app.getFilesDir(), NET, lat, lng, km, osm, osmT).toString();
    }

    static String detail(Context c, String id) throws Exception { return detail(c.getApplicationContext().getFilesDir(), NET, id); }

    // ---------- ไฟล์ ----------

    static String readFile(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } finally { in.close(); }
    }

    static void writeFile(File f, String s) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        FileOutputStream o = new FileOutputStream(tmp);
        try { o.write(s.getBytes("UTF-8")); } finally { o.close(); }
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw new IOException("rename " + f); }
    }
}
