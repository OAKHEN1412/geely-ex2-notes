package com.oakhen.ex2dev;

import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * แปลงข้อความ/ลิงก์ที่ส่งจากมือถือ (Telegram/Shortcut) เป็นปลายทางนำทาง — logic ล้วน ไม่พึ่ง android.* (เทสบนคอมได้)
 *  - Google Maps: place/@lat,lng · !3d!4d · ?q= · ?query= · destination= · /dir/ · /search/ · geo: · ลิงก์สั้น maps.app.goo.gl / goo.gl/maps (ต้องตาม redirect: {@link Redirector})
 *  - Apple Maps: ll= · coordinate= · daddr= · address= · q= · ลิงก์สั้น maps.apple/p/... (ต้องตาม redirect)
 *  - คำสั่ง "/nav ชื่อ" · "ไป ชื่อ" · "lat,lng" เปล่า ๆ
 * ส่วนเครือข่ายอยู่ที่ {@link MapLinkResolve} (ฉีดเข้ามาทาง {@link Redirector} → เทสด้วยของปลอม)
 */
public final class MapLinkParse {
    private MapLinkParse() {}

    /** ปลายทาง: มีพิกัด (hasLatLng) หรือเป็นคำค้น (query) อย่างใดอย่างหนึ่ง · name = ชื่อที่ใช้แสดง (อาจว่าง) */
    public static final class Dest {
        public final boolean hasLatLng;
        public final double lat, lng;
        public final String name, query;
        Dest(boolean has, double lat, double lng, String name, String query) {
            this.hasLatLng = has; this.lat = lat; this.lng = lng;
            this.name = name == null ? "" : name; this.query = query == null ? "" : query;
        }
        /** ค่าที่ส่งให้ VoiceCmd.navTo: "lat,lng" หรือคำค้น */
        public String navTarget() { return hasLatLng ? ll(lat, lng) : query; }
        /** ชื่อที่แสดงในแชท */
        public String label() { return !name.isEmpty() ? name : hasLatLng ? ll(lat, lng) : query; }
        Dest named(String n) { return n == null || n.isEmpty() || !name.isEmpty() ? this : new Dest(hasLatLng, lat, lng, n, query); }
        @Override public String toString() { return "Dest{" + (hasLatLng ? ll(lat, lng) : "q=" + query) + (name.isEmpty() ? "" : ", name=" + name) + "}"; }
    }

    /** ตาม redirect ของลิงก์สั้น → URL ปลายทาง (null = ตามไม่ได้) · ตัวจริงคือ MapLinkResolve */
    public interface Redirector { String follow(String url); }

    /** ผลของ {@link #interpret}: dest != null = ได้ปลายทาง · error != null = เป็นคำสั่งนำทางแต่ใช้ไม่ได้ */
    public static final class Outcome {
        public final Dest dest; public final String error;
        Outcome(Dest d, String e) { dest = d; error = e; }
    }

    static String ll(double lat, double lng) { return String.format(Locale.US, "%.6f,%.6f", lat, lng); }

    // ---------------- ระดับบนสุด ----------------

    /**
     * ข้อความจากผู้ใช้ → ปลายทาง · null = ไม่ใช่ข้อความนำทาง (ปล่อยให้ตัวรับคำสั่งอื่นจัดการ)
     * rd = ตัวตาม redirect (null = ไม่ตาม → ลิงก์สั้นจะได้ error)
     */
    public static Outcome interpret(String text, Redirector rd) {
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty() || t.length() > 4000) return null;
        String arg = commandArg(t);
        boolean cmd = arg != null;
        if (cmd) { arg = arg.trim(); if (arg.isEmpty()) return new Outcome(null, "ใช้แบบนี้: /nav ชื่อสถานที่ หรือวางลิงก์ Google/Apple Maps"); }
        else arg = t;

        String url = findUrl(arg);
        if (url != null) {
            Dest d = parseUrl(url);
            String nm = nameBeforeUrl(arg, url);
            if (d == null && isShortLink(url)) {
                String full = rd == null ? null : rd.follow(url);
                if (full != null) d = parseUrl(full);
                if (d == null) return new Outcome(null, "ตามลิงก์สั้นไม่สำเร็จ (เน็ตรถ/ลิงก์หมดอายุ?) — ลองแชร์ลิงก์เต็มหรือพิมพ์ /nav ชื่อสถานที่");
            }
            if (d != null) return new Outcome(d.named(nm), null);
            if (isMapUrl(url)) return new Outcome(null, "อ่านปลายทางจากลิงก์นี้ไม่ได้ — ลองแชร์หมุดตำแหน่ง หรือพิมพ์ /nav ชื่อสถานที่");
            if (cmd) return new Outcome(null, "ลิงก์นี้ไม่ใช่ลิงก์แผนที่");
            return null;   // ลิงก์เว็บทั่วไป ไม่ยุ่ง
        }
        Dest p = parseLatLng(arg);
        if (p != null) return new Outcome(p, null);
        if (!cmd) return null;
        String q = clean(arg);
        if (q.length() < 2) return new Outcome(null, "ชื่อสถานที่สั้นเกินไป");
        if (q.length() > 160) q = q.substring(0, 160);
        return new Outcome(new Dest(false, 0, 0, q, q), null);
    }

    /** ข้อความนี้ดูเป็นข้อความนำทางไหม (คำสั่ง /nav·ไป · ลิงก์แผนที่ · lat,lng) — ไม่ใช้เครือข่าย ไว้ตัดสินว่าจะส่งต่อให้ interpret */
    public static boolean interpretable(String text) {
        return interpret(text, null) != null;
    }

    /** หมุด/สถานที่จาก Telegram (message.location / message.venue) */
    public static Dest fromPin(double lat, double lng, String name) {
        if (!validLatLng(lat, lng)) return null;
        return new Dest(true, lat, lng, clean(name), null);
    }

    // ---------------- คำสั่ง ----------------

    private static final Pattern CMD = Pattern.compile("^(?:/nav(?:@[A-Za-z0-9_]+)?|nav|ไป|นำทางไป|นำทาง)(?:\\s+(.*)|$)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** "/nav X" · "nav X" · "ไป X" · "นำทางไป X" → X (ว่างได้) · อย่างอื่น null */
    public static String commandArg(String text) {
        if (text == null) return null;
        Matcher m = CMD.matcher(text.trim());
        if (!m.matches()) return null;
        return m.group(1) == null ? "" : m.group(1);
    }

    // ---------------- หาลิงก์ในข้อความ ----------------

    private static final Pattern URL_FULL = Pattern.compile("(?i)(?:https?://|geo:)[^\\s<>\"']+");
    private static final Pattern URL_BARE = Pattern.compile("(?i)(?<![\\w./@-])((?:maps\\.app\\.goo\\.gl|goo\\.gl/maps|maps\\.apple\\.com|maps\\.apple/p|(?:www\\.|maps\\.)?google\\.[a-z.]+/maps)[^\\s<>\"']*)");

    /** URL แรกในข้อความ (รองรับไม่มี https://) · ตัดเครื่องหมายท้ายประโยค · null = ไม่มี */
    public static String findUrl(String text) {
        if (text == null) return null;
        Matcher m = URL_FULL.matcher(text);
        String u = null;
        if (m.find()) u = m.group();
        else { Matcher b = URL_BARE.matcher(text); if (b.find()) u = "https://" + b.group(1); }
        if (u == null) return null;
        while (!u.isEmpty() && ".,;:!?)]}>”’".indexOf(u.charAt(u.length() - 1)) >= 0) u = u.substring(0, u.length() - 1);
        return u.length() > 2000 || u.length() < 8 ? null : u;
    }

    /** ชื่อสถานที่ที่แอปแผนที่ใส่ไว้บรรทัดก่อนลิงก์ ("ชื่อร้าน\nที่อยู่\nhttps://...") → บรรทัดแรก · ว่างถ้าไม่มี */
    static String nameBeforeUrl(String text, String url) {
        int i = text.indexOf(url);
        if (i < 0) { int j = text.indexOf("://"); i = j < 0 ? -1 : text.lastIndexOf('\n', j); if (i < 0) return ""; }
        String before = text.substring(0, i).trim();
        if (before.isEmpty()) return "";
        String first = before.split("\\r?\\n")[0];
        if (commandArg(first) != null) return "";
        return clean(first);
    }

    // ---------------- โฮสต์ ----------------

    private static String host(String url) {
        try {
            String u = url;
            int s = u.indexOf("://");
            if (s < 0) return "";
            u = u.substring(s + 3);
            int e = u.length();
            for (int i = 0; i < u.length(); i++) { char c = u.charAt(i); if (c == '/' || c == '?' || c == '#') { e = i; break; } }
            u = u.substring(0, e);
            int at = u.lastIndexOf('@'); if (at >= 0) u = u.substring(at + 1);
            int col = u.indexOf(':'); if (col >= 0) u = u.substring(0, col);
            return u.toLowerCase(Locale.US);
        } catch (Throwable t) { return ""; }
    }

    private static String path(String url) {
        int s = url.indexOf("://");
        String u = s < 0 ? url : url.substring(s + 3);
        int slash = u.indexOf('/');
        if (slash < 0) return "";
        u = u.substring(slash);
        int e = u.length();
        for (int i = 0; i < u.length(); i++) { char c = u.charAt(i); if (c == '?' || c == '#') { e = i; break; } }
        return u.substring(0, e);
    }

    private static boolean isGoogleHost(String h) { return h.matches("(?:[a-z0-9-]+\\.)*google\\.(?:com|co\\.[a-z]{2}|[a-z]{2,3})"); }
    private static boolean isAppleHost(String h) { return h.equals("maps.apple.com") || h.equals("maps.apple"); }

    /** ลิงก์สั้นที่ต้องตาม redirect ก่อนถึงอ่านพิกัดได้ */
    public static boolean isShortLink(String url) {
        if (url == null) return false;
        String h = host(url), p = path(url);
        if (h.equals("maps.app.goo.gl")) return true;
        if (h.equals("goo.gl") || h.equals("www.goo.gl")) return p.startsWith("/maps");
        if (h.equals("maps.apple")) return p.startsWith("/p");
        return false;
    }

    /** เป็นลิงก์ของ Google/Apple Maps ไหม (รวมลิงก์สั้น) */
    public static boolean isMapUrl(String url) {
        if (url == null) return false;
        if (url.regionMatches(true, 0, "geo:", 0, 4)) return true;
        String h = host(url), p = path(url);
        if (isShortLink(url) || isAppleHost(h)) return true;
        if (isGoogleHost(h)) return h.startsWith("maps.") || p.startsWith("/maps");
        return false;
    }

    /** โฮสต์ที่อนุญาตให้ตาม redirect ไปหา (กัน SSRF: ห้ามไปโฮสต์อื่น/IP ภายใน) */
    public static boolean allowedRedirectHost(String url) {
        if (url == null) return false;
        String h = host(url);
        return h.equals("maps.app.goo.gl") || h.equals("goo.gl") || h.equals("www.goo.gl") || isGoogleHost(h) || isAppleHost(h);
    }

    // ---------------- อ่านพิกัด ----------------

    private static final Pattern LATLNG = Pattern.compile("^\\s*(?:loc:)?([+-]?\\d{1,3}(?:\\.\\d+)?)\\s*,\\s*([+-]?\\d{1,3}(?:\\.\\d+)?)\\s*(?:\\((.*)\\))?\\s*$");
    private static final Pattern AT = Pattern.compile("@([+-]?\\d{1,3}(?:\\.\\d+)?),([+-]?\\d{1,3}(?:\\.\\d+)?)");
    private static final Pattern D34 = Pattern.compile("!3d([+-]?\\d{1,3}(?:\\.\\d+)?)!4d([+-]?\\d{1,3}(?:\\.\\d+)?)");

    static boolean validLatLng(double lat, double lng) {
        return !Double.isNaN(lat) && !Double.isNaN(lng) && Math.abs(lat) <= 90 && Math.abs(lng) <= 180;
    }

    private static Dest latLng(String a, String b, String name) {
        try {
            double lat = Double.parseDouble(a), lng = Double.parseDouble(b);
            return validLatLng(lat, lng) ? new Dest(true, lat, lng, clean(name), null) : null;
        } catch (Throwable t) { return null; }
    }

    /** "lat,lng" หรือ "lat,lng (ชื่อ)" เปล่า ๆ → Dest · อย่างอื่น null */
    public static Dest parseLatLng(String s) {
        if (s == null) return null;
        Matcher m = LATLNG.matcher(s);
        return m.matches() ? latLng(m.group(1), m.group(2), m.group(3)) : null;
    }

    /** ค่าพารามิเตอร์ = พิกัด หรือไม่ก็คำค้น */
    private static Dest fromValue(String v, String name) {
        if (v == null) return null;
        v = v.trim();
        if (v.isEmpty()) return null;
        Dest d = parseLatLng(v);
        if (d != null) return d.named(name);
        String q = clean(v);
        if (q.isEmpty()) return null;
        return new Dest(false, 0, 0, name == null || name.isEmpty() ? q : clean(name), q);
    }

    /** อ่านปลายทางจาก URL (ไม่ใช้เครือข่าย) · null = อ่านไม่ได้ (ลิงก์สั้นก็ null) */
    public static Dest parseUrl(String url) {
        if (url == null) return null;
        url = url.trim();
        try {
            if (url.regionMatches(true, 0, "geo:", 0, 4)) return parseGeo(url);
            String h = host(url);
            if (h.isEmpty()) return null;
            if (isShortLink(url)) return null;
            Map<String, String> q = query(url);
            if (isAppleHost(h)) return parseApple(q);
            if ((isGoogleHost(h) || h.equals("goo.gl") || h.equals("www.goo.gl")) && isMapUrl(url)) return parseGoogle(url, h, q);   // google.com/search?q=... ไม่ใช่แผนที่
        } catch (Throwable t) { /* ผิดรูป → null */ }
        return null;
    }

    private static Dest parseGeo(String url) {
        String rest = url.substring(4);
        String qs = "";
        int i = rest.indexOf('?');
        if (i >= 0) { qs = rest.substring(i + 1); rest = rest.substring(0, i); }
        Map<String, String> q = new HashMap<String, String>();
        parseQs(qs, q);
        String qv = q.get("q");
        Dest in = qv == null ? null : fromValue(qv, null);
        // geo:0,0?q=ชื่อ = ค้นชื่อ · geo:lat,lng?q=ชื่อ = พิกัดนั้น + ชื่อ
        Dest pos = parseLatLng(rest.split(";")[0]);
        if (pos != null && pos.lat == 0 && pos.lng == 0 && in != null) return in;
        if (in != null && in.hasLatLng) return in;
        if (pos != null) return in != null ? pos.named(in.query) : pos;
        return in;
    }

    private static Dest parseGoogle(String url, String h, Map<String, String> q) {
        String p = path(url);
        // 1) พารามิเตอร์ปลายทางตรง ๆ
        String[] keys = {"destination", "daddr", "query", "q"};
        for (String k : keys) {
            String v = q.get(k);
            if (v != null && !v.trim().isEmpty()) {
                Dest d = fromValue(v, null);
                if (d != null) return d;
            }
        }
        // 2) path: /maps/place/<ชื่อ>/@.. · /maps/dir/<ต้นทาง>/<ปลายทาง>/ · /maps/search/<คำค้น>/
        String[] seg = p.split("/");
        String name = null;
        for (int i = 0; i < seg.length - 1; i++) {
            String s = seg[i];
            if (s.equals("place") || s.equals("search") || s.equals("dir")) {
                if (s.equals("dir")) {
                    String last = null;
                    for (int j = i + 1; j < seg.length; j++) {
                        String t = seg[j];
                        if (t.isEmpty() || t.startsWith("@") || t.startsWith("data=") || t.startsWith("am=")) continue;
                        last = t;
                    }
                    if (last != null) {
                        Dest d = fromValue(dec(last), null);
                        if (d != null) {
                            // /dir/ มี !3d!4d ของปลายทางใน data= → ใช้พิกัดแม่นกว่าชื่อ
                            Dest pin = d.hasLatLng ? null : pinFromData(p);
                            return pin != null ? pin.named(d.query) : d;
                        }
                    }
                } else if (!seg[i + 1].isEmpty() && !seg[i + 1].startsWith("@") && !seg[i + 1].startsWith("data=")) {
                    name = clean(dec(seg[i + 1]));
                    if (s.equals("search")) {
                        Dest d = fromValue(name, null);
                        if (d != null) return d;
                    }
                }
                break;
            }
        }
        Dest pin = pinFromData(p);                       // !3d!4d = พิกัดหมุดจริง (แม่นกว่า @ ซึ่งเป็นกลางวิวแผนที่)
        if (pin == null) pin = pinFromData(url);
        if (pin != null) return pin.named(name);
        Matcher at = AT.matcher(p);
        if (at.find()) {
            Dest d = latLng(at.group(1), at.group(2), name);
            if (d != null) return d;
        }
        if (name != null && !name.isEmpty()) return new Dest(false, 0, 0, name, name);   // มีแต่ชื่อ → ให้ Maps ค้น
        // 3) ll=/center= (ลิงก์เก่า)
        for (String k : new String[]{"ll", "sll", "center"}) {
            Dest d = fromValue(q.get(k), null);
            if (d != null && d.hasLatLng) return d;
        }
        return null;
    }

    private static Dest pinFromData(String s) {
        Matcher m = D34.matcher(s);
        Dest last = null;
        while (m.find()) last = latLng(m.group(1), m.group(2), null);   // หลายชุด (หลายจุดใน /dir/) → ชุดสุดท้าย = ปลายทาง
        return last;
    }

    private static Dest parseApple(Map<String, String> q) {
        String name = firstNonEmpty(q.get("name"), q.get("q"));
        // ปลายทางตรง ๆ ก่อน
        for (String k : new String[]{"daddr", "coordinate", "ll", "address", "sll"}) {
            String v = q.get(k);
            if (v == null || v.trim().isEmpty()) continue;
            Dest d = fromValue(v, null);
            if (d == null) continue;
            if (d.hasLatLng) return d.named(name == null ? null : name);
            // address= ชื่อ/ที่อยู่ล้วน
            return d;
        }
        String v = q.get("q");
        if (v != null && !v.trim().isEmpty()) return fromValue(v, null);
        return null;
    }

    private static String firstNonEmpty(String a, String b) { return a != null && !a.trim().isEmpty() ? a : b; }

    // ---------------- query string ----------------

    private static Map<String, String> query(String url) {
        Map<String, String> m = new HashMap<String, String>();
        int i = url.indexOf('?');
        if (i < 0) return m;
        String qs = url.substring(i + 1);
        int h = qs.indexOf('#');
        if (h >= 0) qs = qs.substring(0, h);
        parseQs(qs, m);
        return m;
    }

    private static void parseQs(String qs, Map<String, String> m) {
        for (String kv : qs.split("&")) {
            if (kv.isEmpty()) continue;
            int e = kv.indexOf('=');
            String k = dec(e < 0 ? kv : kv.substring(0, e)).toLowerCase(Locale.US);
            String v = e < 0 ? "" : dec(kv.substring(e + 1));
            if (!m.containsKey(k)) m.put(k, v);
        }
    }

    static String dec(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Throwable t) { return s; }   // % ผิดรูป → ใช้ดิบ
    }

    /** ตัดอักขระควบคุม/ช่องว่างซ้ำ · ยาวสุด 160 */
    static String clean(String s) {
        if (s == null) return "";
        s = s.replaceAll("[\\p{Cntrl}\\u200B-\\u200D\\uFEFF]+", " ").replaceAll("\\s+", " ").trim();
        return s.length() > 160 ? s.substring(0, 160) : s;
    }
}
