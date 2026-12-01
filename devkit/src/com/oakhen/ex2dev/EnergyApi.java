package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * สรุปพลังงานเป็น JSON ให้หน้าเว็บ (/api/energy), Claude (get_energy), หน้า "พลังงาน" บนจอ และ TripPlanner
 * คำนวณจาก EnergyLog (30 วันล่าสุด) + trips.csv (สำรองตอนข้อมูลละเอียดยังไม่พอ) · cache 15 วิ
 * ห้ามเรียกบนเธรด main / VHAL (อาจรอค่าสดจาก WebDash.liveJson)
 */
final class EnergyApi {
    static final String K_USABLE = "energy_usable_kwh";   // ความจุใช้งานได้ (kWh) · ไม่ตั้ง = ตามหน้าบันทึกทริป
    private static final long CACHE_MS = 15000;
    private static volatile EnergyMath.Summary sCache;
    private static long sCacheAt;

    private EnergyApi() {}

    static float usable(Context c) { return Prefs.of(c).getFloat(K_USABLE, TripLog.capacity(c)); }

    static void setUsable(Context c, float kwh) {
        if (kwh > 5 && kwh < 200) Prefs.of(c).edit().putFloat(K_USABLE, kwh).apply();
        sCache = null;   // ไม่ lock — summary() อาจกำลังรอค่าจากรถ (UI ห้ามค้าง)
    }

    static synchronized EnergyMath.Summary summary(Context c) {
        long now = System.currentTimeMillis();
        if (sCache != null && now - sCacheAt < CACHE_MS) return sCache;
        Context app = c.getApplicationContext();
        List<EnergyMath.Sample> s = EnergyLog.read(app, now - EnergyLog.KEEP_MS);
        double soc = Double.NaN, range = Double.NaN;
        if (now - EnergyLog.liveAt < 60000) soc = EnergyLog.liveSoc;
        if (now - EnergyLog.rangeAt < 15 * 60000) range = EnergyLog.liveRange;
        if (Double.isNaN(soc)) {   // ไม่มีค่าสดในหน่วยความจำ (เช่น TripLog ยังไม่เริ่ม) → อ่านจากรถ
            try {
                JSONObject live = new JSONObject(WebDash.liveJson(app));
                if (!live.isNull("soc")) soc = live.getDouble("soc");
                if (!live.isNull("range") && Double.isNaN(range)) range = live.getDouble("range");
            } catch (Throwable ignored) {}
        }
        double[][] trips = null;
        try {
            List<Object> all = TripLog.readAll(app);
            int n = 0;
            for (Object o : all) if (o instanceof TripState.Trip) n++;
            trips = new double[3][n];
            int i = 0;
            for (Object o : all) {
                if (!(o instanceof TripState.Trip)) continue;
                TripState.Trip t = (TripState.Trip) o;
                trips[0][i] = t.km; trips[1][i] = t.socStart; trips[2][i] = t.socEnd; i++;
            }
        } catch (Throwable t) { Log.w(EnergyLog.TAG, "trips", t); }
        sCache = EnergyMath.summarize(s, usable(app), soc, range, trips, now);
        sCacheAt = now;
        return sCache;
    }

    /** ระยะเต็มแบตจากการขับจริง (km) ให้ TripPlanner · ข้อมูลไม่พอ/ผิดพลาด = -1 */
    static double plannerFullKm(Context c) {
        try { return summary(c).fullRangeKm(); } catch (Throwable t) { return -1; }
    }

    /** JSON เต็ม (หน้าเว็บ) */
    static String json(Context c) {
        try { return build(summary(c), true).toString(); }
        catch (Throwable t) { Log.w(EnergyLog.TAG, "json", t); return "{\"error\":\"energy\"}"; }
    }

    /** JSON ย่อ (Claude) — ไม่มีจุดกราฟ */
    static String agentJson(Context c) {
        try { return build(summary(c), false).toString(); }
        catch (Throwable t) { return "{\"error\":\"energy\"}"; }
    }

    private static JSONObject build(EnergyMath.Summary r, boolean full) throws Exception {
        JSONObject j = new JSONObject();
        j.put("capacity_kwh", r1(r.capacity));
        put(j, "soc", r1(r.soc));
        put(j, "car_range_km", r0(r.carRange));
        put(j, "predicted_range_km", r0(r.predRange));
        j.put("consumption_wh_km", r0(r.consWhKm));
        j.put("source", r.source);
        j.put("confidence", r.confidence);
        j.put("note", r.note);
        j.put("basis_km", r0(r.basisKm));
        put(j, "last50_wh_km", r.w50 != null && r.w50.valid ? r0(r.w50.whkm()) : Double.NaN);
        put(j, "last200_wh_km", r.w200 != null && r.w200.valid ? r0(r.w200.whkm()) : Double.NaN);
        put(j, "ac_time_pct", pct(r.acTimeShare));
        put(j, "ac_energy_pct", pct(r.acEnergyShare));
        put(j, "ac_off_gain_km", r0(r.acGainKm));
        JSONArray trips = new JSONArray();
        int shown = 0;
        for (int i = r.segments.size() - 1; i >= 0 && shown < (full ? 12 : 5); i--) {
            EnergyMath.Segment g = r.segments.get(i);
            if (g.km < 1) continue;
            JSONObject t = new JSONObject().put("start", g.start).put("km", r1(g.km));
            put(t, "wh_km", r0(g.whkm));
            put(t, "ac_pct", pct(g.acShare));
            if (full) { t.put("end", g.end); t.put("precise", g.edge); }
            trips.put(t);
            shown++;
        }
        j.put("recent_drives", trips);
        if (full) {
            j.put("samples", r.samples);
            JSONObject d = new JSONObject().put("active", r.driveActive);
            if (r.drive != null) d.put("start", r.drive.start).put("km", r1(r.drive.km));
            JSONArray pts = new JSONArray();
            for (int i = 0; i < r.driveKm.length; i++) pts.put(new JSONArray().put(r2(r.driveKm[i])).put(r1(r.driveSoc[i])));
            d.put("points", pts);
            j.put("drive", d);
        }
        return j;
    }

    private static void put(JSONObject j, String k, double v) throws Exception {
        if (Double.isNaN(v) || Double.isInfinite(v)) j.put(k, JSONObject.NULL); else j.put(k, v);
    }
    private static double pct(double share) { return Double.isNaN(share) ? Double.NaN : Math.round(share * 100); }
    static double r0(double v) { return Double.isNaN(v) ? v : Math.round(v); }
    static double r1(double v) { return Double.isNaN(v) ? v : Math.round(v * 10) / 10.0; }
    static double r2(double v) { return Double.isNaN(v) ? v : Math.round(v * 100) / 100.0; }
}
