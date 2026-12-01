package com.oakhen.ex2dev;

import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.List;
import java.util.Locale;

/**
 * ตำแหน่งรถ + ค้นที่ชาร์จ (OpenStreetMap ผ่าน Overpass) + เปิด Google Maps นำทาง
 * บริการสาธารณะที่ใช้: Overpass (ที่ชาร์จ), Nominatim (หาพิกัดปลายทาง), OSRM (เส้นทาง) — ส่งแค่พิกัด/ชื่อสถานที่ที่จำเป็น
 * ทุกเมธอดที่ต่อเน็ต: ห้ามเรียกบนเธรด main / เธรด VHAL
 */
final class NavHelper {
    static final String TAG = "EX2Nav";
    static final String MAPS = "com.google.android.apps.maps";
    private static final String UA = "EX2-OAKHEN/1.0 (car head unit)";
    private static final String[] OVERPASS = {"https://overpass.kumi.systems/api/interpreter", "https://overpass.private.coffee/api/interpreter",
            "https://overpass-api.de/api/interpreter"};

    private NavHelper() {}

    static final class Place {
        double lat, lng; String name; double distKm;
        Place(double lat, double lng, String name) { this.lat = lat; this.lng = lng; this.name = name; }
        String ll() { return String.format(Locale.US, "%.6f,%.6f", lat, lng); }
    }

    /**
     * ตำแหน่งรถ: ใช้ค่าล่าสุดถ้าใหม่กว่า 10 นาที ไม่งั้นขอ GPS/เครือข่ายใหม่ 1 ครั้ง รอสูงสุด 15 วิ
     * (ถ้ายังไม่มีแอปไหนเปิด GPS มาก่อน getLastKnownLocation จะว่าง) · null = ไม่รู้
     */
    static Location location(Context c) {
        Location last = lastKnown(c);
        if (last != null && System.currentTimeMillis() - last.getTime() < 10 * 60 * 1000) return last;
        final Location[] got = {null};
        final java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
        android.os.HandlerThread ht = new android.os.HandlerThread("ex2-loc");
        ht.start();
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        android.location.LocationListener ls = new android.location.LocationListener() {
            public void onLocationChanged(Location x) { if (got[0] == null) { got[0] = x; l.countDown(); } }
            public void onStatusChanged(String p, int s, android.os.Bundle b) {}
            public void onProviderEnabled(String p) {}
            public void onProviderDisabled(String p) {}
        };
        try {
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER})
                try { if (lm.isProviderEnabled(p)) lm.requestSingleUpdate(p, ls, ht.getLooper()); } catch (Throwable ignored) {}
            l.await(15, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable t) { Log.w(TAG, "request location", t); }
        finally { try { lm.removeUpdates(ls); } catch (Throwable ignored) {} ht.quitSafely(); }
        if (got[0] != null) { Log.i(TAG, "ได้ตำแหน่งใหม่จาก " + got[0].getProvider()); return got[0]; }
        return last;   // เก่าก็ยังดีกว่าไม่มี
    }

    private static Location lastKnown(Context c) {
        try {
            LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
            Location best = null;
            for (String p : lm.getProviders(false)) {
                try {
                    @SuppressWarnings("MissingPermission") Location l = lm.getLastKnownLocation(p);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (Throwable ignored) {}
            }
            if (best != null) Log.i(TAG, "ตำแหน่ง " + best.getProvider() + " อายุ " + (System.currentTimeMillis() - best.getTime()) / 1000 + " วิ");
            return best;
        } catch (Throwable t) { Log.w(TAG, "location", t); return null; }
    }

    static double km(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371, dLat = Math.toRadians(lat2 - lat1), dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    static String get(String url, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Language", "th,en");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            if (in != null) { while ((n = in.read(buf)) > 0) b.write(buf, 0, n); in.close(); }
            if (code != 200) throw new Exception("HTTP " + code + " " + url.replaceAll("\\?.*", ""));
            return b.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    /** ที่ชาร์จรถยนต์ (OSM amenity=charging_station ที่ไม่ได้ระบุว่าห้ามรถยนต์) ในรัศมี radiusKm เรียงใกล้→ไกล */
    static List<Place> chargers(double lat, double lng, int radiusKm, int max) throws Exception {
        String q = String.format(Locale.US, "[out:json][timeout:25];nwr(around:%d,%.6f,%.6f)[amenity=charging_station][motorcar!=no];out center %d;",
                radiusKm * 1000, lat, lng, max * 3);
        List<Place> out = parse(overpass(q), lat, lng);
        java.util.Collections.sort(out, (a, b) -> Double.compare(a.distKm, b.distKm));
        return out.size() > max ? out.subList(0, max) : out;
    }

    /** ที่ชาร์จทั้งหมดในรัศมี radiusKm ตลอดแนวเส้น (ส่งครั้งเดียว — Overpass around แบบ polyline) */
    static List<Place> chargersAlong(double[] lat, double[] lng, int radiusKm, int maxPoints) throws Exception {
        StringBuilder pts = new StringBuilder();
        int step = Math.max(1, lat.length / maxPoints);
        for (int i = 0; i < lat.length; i += step) pts.append(String.format(Locale.US, ",%.5f,%.5f", lat[i], lng[i]));
        pts.append(String.format(Locale.US, ",%.5f,%.5f", lat[lat.length - 1], lng[lng.length - 1]));
        String q = "[out:json][timeout:60];nwr(around:" + radiusKm * 1000 + pts + ")[amenity=charging_station][motorcar!=no];out center 500;";
        return parse(overpass(q), lat[0], lng[0]);
    }

    /** POST ไป Overpass (เซิร์ฟเวอร์หลักล่ม 502 บ่อย → ลองตัวสำรอง) */
    private static JSONArray overpass(String q) throws Exception {
        Exception last = null;
        for (String host : OVERPASS) {
            try { return new JSONObject(post(host, "data=" + URLEncoder.encode(q, "UTF-8"), 45000)).getJSONArray("elements"); }
            catch (Exception e) { last = e; Log.w(TAG, "overpass " + host + ": " + e.getMessage()); }
        }
        throw new Exception("ค้นที่ชาร์จไม่ได้ (เซิร์ฟเวอร์ OpenStreetMap ไม่ว่าง)" + (last != null ? "" : ""));
    }

    static String post(String url, String form, int timeoutMs) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(timeoutMs);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] b = form.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(b.length);
            java.io.OutputStream o = c.getOutputStream(); o.write(b); o.close();
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            if (in != null) { while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); in.close(); }
            if (code != 200) throw new Exception("HTTP " + code + " " + url);
            return bo.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    private static List<Place> parse(JSONArray els, double lat, double lng) throws Exception {
        List<Place> out = new java.util.ArrayList<Place>();
        for (int i = 0; i < els.length(); i++) {
            JSONObject e = els.getJSONObject(i);
            JSONObject ctr = e.optJSONObject("center");
            double la = e.has("lat") ? e.getDouble("lat") : ctr != null ? ctr.getDouble("lat") : Double.NaN;
            double ln = e.has("lon") ? e.getDouble("lon") : ctr != null ? ctr.getDouble("lon") : Double.NaN;
            if (Double.isNaN(la)) continue;
            JSONObject tg = e.optJSONObject("tags");
            String name = tg == null ? "" : tg.optString("name", tg.optString("operator", tg.optString("brand", "")));
            Place p = new Place(la, ln, name.isEmpty() ? "สถานีชาร์จ" : name);
            p.distKm = km(lat, lng, la, ln);
            out.add(p);
        }
        return out;
    }

    /** หาพิกัดสถานที่ (เน้นในไทย) · null = ไม่เจอ */
    static Place geocode(String query, Location near) throws Exception {
        String url = "https://nominatim.openstreetmap.org/search?format=json&limit=1&accept-language=th&countrycodes=th&q=" + URLEncoder.encode(query, "UTF-8");
        JSONArray a = new JSONArray(get(url, 15000));
        if (a.length() == 0) return null;
        JSONObject o = a.getJSONObject(0);
        String name = o.optString("display_name", query);
        int comma = name.indexOf(',');
        return new Place(o.getDouble("lat"), o.getDouble("lon"), comma > 0 ? name.substring(0, comma) : name);
    }

    /** เปิด Google Maps นำทางไปพิกัด (เริ่มนำทางทันที) */
    static boolean navigate(Context c, Place p) {
        return open(c, Uri.parse("google.navigation:q=" + p.ll() + "&mode=d"));
    }

    /** เปิด Google Maps ด้วยคำค้น (ให้ Maps หาเองใกล้ตำแหน่งปัจจุบัน) */
    static boolean navigateQuery(Context c, String q) {
        return open(c, Uri.parse("google.navigation:q=" + Uri.encode(q) + "&mode=d"));
    }

    /** เส้นทางหลายจุด (จุดแวะชาร์จ) ใน Google Maps */
    static boolean directions(Context c, Place origin, Place dest, List<Place> stops) {
        StringBuilder u = new StringBuilder("https://www.google.com/maps/dir/?api=1&travelmode=driving&dir_action=navigate");
        if (origin != null) u.append("&origin=").append(origin.ll());
        u.append("&destination=").append(dest.ll());
        if (stops != null && !stops.isEmpty()) {
            StringBuilder w = new StringBuilder();
            for (Place s : stops) { if (w.length() > 0) w.append('|'); w.append(s.ll()); }
            u.append("&waypoints=").append(Uri.encode(w.toString()));
        }
        return open(c, Uri.parse(u.toString()));
    }

    private static boolean open(Context c, Uri u) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, u).setPackage(MAPS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            Log.i(TAG, "เปิด Maps " + u);
            return true;
        } catch (Throwable t) {
            try { c.startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true; }
            catch (Throwable t2) { Log.w(TAG, "open maps", t2); return false; }
        }
    }

    // ---------- คำสั่งระดับสูง (คืนข้อความให้ผู้ใช้) ----------

    /** นำทางไปที่ชาร์จใกล้สุด */
    static String toNearestCharger(Context c) {
        Location loc = location(c);
        ChargerDb.refreshIfStale(c);
        if (loc != null) {
            // ฐานข้อมูลในเครื่อง (ทันที) — ถ้าไม่มีจุดภายใน 20 km ให้ Google Maps ค้น (ข้อมูลครบกว่า OSM)
            List<Place> ps = ChargerDb.nearest(c, loc.getLatitude(), loc.getLongitude(), 20, 1);
            if (!ps.isEmpty()) {
                Place p = ps.get(0);
                if (!navigate(c, p)) return "⚠️ เปิด Google Maps ไม่ได้";
                return String.format(Locale.US, "✓ นำทางไป %s (%.1f km)", p.name, p.distKm);
            }
        }
        // ไม่รู้ตำแหน่ง/ค้นไม่ได้ → ให้ Google Maps หาเอง
        if (!navigateQuery(c, "สถานีชาร์จรถยนต์ไฟฟ้า")) return "⚠️ หาที่ชาร์จไม่ได้ และเปิด Google Maps ไม่ได้";
        return loc == null ? "✓ ยังไม่รู้ตำแหน่งรถ — ให้ Google Maps หาที่ชาร์จใกล้สุดแทน" : "✓ เปิด Google Maps หาที่ชาร์จใกล้สุด";
    }
}
