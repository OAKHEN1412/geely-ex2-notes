package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * ที่ชาร์จทั้งประเทศไทยแบบเก็บในเครื่อง (OpenStreetMap) — ค้นทันที ไม่ต้องรอ Overpass ที่ล่ม/ช้าบ่อย
 * ข้อมูลตั้งต้นฝังใน APK (assets/chargers_th.json จาก tools/fetch_chargers.py) · อัปเดตเองทุก 7 วันตอนมีเน็ต → files/chargers_th.json
 * ⚠️ OSM ยังมีที่ชาร์จไม่ครบ (~300 จุดทั้งประเทศ) — NavHelper ใช้ Google Maps ค้นแทนเมื่อไม่มีจุดใกล้
 */
final class ChargerDb {
    static final String TAG = "EX2Chargers", FILE = "chargers_th.json";
    static final long REFRESH_MS = 7L * 24 * 3600 * 1000;
    private static List<NavHelper.Place> sAll;
    private static long sTime;
    private static boolean sRefreshing;

    private ChargerDb() {}

    static synchronized List<NavHelper.Place> all(Context c) {
        if (sAll == null) load(c);
        return sAll;
    }

    static synchronized int count(Context c) { return all(c).size(); }
    static synchronized long updatedAt(Context c) { all(c); return sTime; }

    private static void load(Context c) {
        sAll = new ArrayList<NavHelper.Place>();
        String json = null;
        try {
            File f = new File(c.getFilesDir(), FILE);
            InputStream in = f.exists() ? new java.io.FileInputStream(f) : c.getAssets().open(FILE);
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            in.close();
            json = b.toString("UTF-8");
            JSONObject o = new JSONObject(json);
            sTime = o.optLong("t");
            JSONArray a = o.getJSONArray("c");
            for (int i = 0; i < a.length(); i++) {
                JSONArray r = a.getJSONArray(i);
                sAll.add(new NavHelper.Place(r.getDouble(0), r.getDouble(1), r.optString(2, "สถานีชาร์จ")));
            }
            Log.i(TAG, "โหลดที่ชาร์จ " + sAll.size() + " แห่ง (" + (f.exists() ? "อัปเดตแล้ว" : "ข้อมูลตั้งต้น") + ")");
        } catch (Throwable t) { Log.w(TAG, "load", t); }
    }

    /** ใกล้สุดภายใน maxKm เรียงใกล้→ไกล */
    static List<NavHelper.Place> nearest(Context c, double lat, double lng, double maxKm, int max) {
        List<NavHelper.Place> out = new ArrayList<NavHelper.Place>();
        for (NavHelper.Place p : all(c)) {
            double d = NavHelper.km(lat, lng, p.lat, p.lng);
            if (d <= maxKm) { NavHelper.Place q = new NavHelper.Place(p.lat, p.lng, p.name); q.distKm = d; out.add(q); }
        }
        java.util.Collections.sort(out, (a, b) -> Double.compare(a.distKm, b.distKm));
        return out.size() > max ? out.subList(0, max) : out;
    }

    /** อัปเดตถ้าเก่ากว่า 7 วัน (เรียกได้บ่อย — ทำจริงไม่เกินครั้งละหนึ่ง, เธรดแยก) */
    static void refreshIfStale(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        synchronized (ChargerDb.class) {
            if (sRefreshing || System.currentTimeMillis() - updatedAt(app) < REFRESH_MS) return;
            sRefreshing = true;
        }
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);   // ดาวน์โหลด+parse JSON ทั้งประเทศ (หนัก, interpret) → ไม่แย่ง CPU จาก UI
            try {
                String q = "[out:json][timeout:180];area[\"ISO3166-1\"=\"TH\"][admin_level=2]->.a;nwr(area.a)[amenity=charging_station][motorcar!=no];out center tags;";
                JSONArray els = null;
                for (String host : new String[]{"https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter", "https://overpass.kumi.systems/api/interpreter"}) {
                    try { els = new JSONObject(NavHelper.post(host, "data=" + java.net.URLEncoder.encode(q, "UTF-8"), 240000)).getJSONArray("elements"); break; }
                    catch (Throwable t) { Log.w(TAG, "refresh " + host + ": " + t.getMessage()); }
                }
                if (els == null || els.length() < 50) return;   // ได้น้อยผิดปกติ = ไม่ทับของเดิม
                JSONArray c = new JSONArray();
                for (int i = 0; i < els.length(); i++) {
                    JSONObject e = els.getJSONObject(i), ctr = e.optJSONObject("center"), tg = e.optJSONObject("tags");
                    double la = e.has("lat") ? e.getDouble("lat") : ctr != null ? ctr.getDouble("lat") : Double.NaN;
                    double ln = e.has("lon") ? e.getDouble("lon") : ctr != null ? ctr.getDouble("lon") : Double.NaN;
                    if (Double.isNaN(la)) continue;
                    String name = tg == null ? "" : tg.optString("name", tg.optString("operator", tg.optString("brand", "")));
                    c.put(new JSONArray().put(la).put(ln).put(name.isEmpty() ? "สถานีชาร์จ" : name));
                }
                File tmp = new File(app.getFilesDir(), FILE + ".tmp");
                FileOutputStream o = new FileOutputStream(tmp);
                o.write(new JSONObject().put("t", System.currentTimeMillis()).put("c", c).toString().getBytes("UTF-8"));
                o.close();
                if (tmp.renameTo(new File(app.getFilesDir(), FILE))) synchronized (ChargerDb.class) { sAll = null; }
                Log.i(TAG, "อัปเดตที่ชาร์จแล้ว " + c.length() + " แห่ง");
            } catch (Throwable t) { Log.w(TAG, "refresh", t); }
            finally { synchronized (ChargerDb.class) { sRefreshing = false; } }
        }, "ex2-chargers").start();
    }
}
