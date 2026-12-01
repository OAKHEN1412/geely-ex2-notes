package com.oakhen.ex2dev;

import android.content.Context;
import android.location.Location;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * วางแผนทริปพร้อมจุดชาร์จ: ปลายทาง (Nominatim) → เส้นทาง (OSRM) → เทียบระยะที่แบตวิ่งได้จริงจากรถ
 * → ไม่พอ = เลือกที่ชาร์จใกล้เส้นทาง (Overpass) ก่อนแบตเหลือสำรอง → เปิด Google Maps พร้อมจุดแวะ
 * สมมติฐาน (ปรับได้ที่ค่าคงที่): สำรองไว้ max(25 km, 12%) · ชาร์จถึง 80% · ไปถึงจุดชาร์จก่อนระยะที่ใช้ได้ 90%
 * ห้ามเรียกบนเธรด main / VHAL (ต่อเน็ต + รอ VHAL ผ่าน WebDash.liveJson)
 */
final class TripPlanner {
    static final String TAG = "EX2Plan";
    static final double CHARGE_TO = 0.80, AIM = 0.90, RESERVE_MIN_KM = 25, RESERVE_FRAC = 0.12, DEFAULT_FULL_KM = 330;
    static final int MAX_STOPS = 5;

    static final class Plan {
        NavHelper.Place origin, dest;
        double km, hours, arriveSoc = -1;
        final List<NavHelper.Place> stops = new ArrayList<NavHelper.Place>();
        final List<Double> stopKm = new ArrayList<Double>();
        String warning;
    }

    private TripPlanner() {}

    /** วางแผน + เปิด Maps · คืนข้อความสรุปภาษาไทย */
    static String planAndGo(Context c, String destQuery) {
        try {
            Plan p = plan(c, destQuery);
            boolean opened = NavHelper.directions(c, p.origin, p.dest, p.stops);
            return summary(p) + (opened ? "" : "\n⚠️ เปิด Google Maps ไม่ได้");
        } catch (Throwable t) {
            Log.w(TAG, "plan", t);
            return "⚠️ วางแผนไม่สำเร็จ: " + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        }
    }

    static String summary(Plan p) {
        StringBuilder b = new StringBuilder();
        b.append(String.format(Locale.US, "✓ %s · %.0f km ~%s", p.dest.name, p.km, hm(p.hours)));
        if (p.stops.isEmpty()) b.append(" · แบตพอ ไม่ต้องชาร์จ");
        else {
            b.append(" · ชาร์จ ").append(p.stops.size()).append(" จุด: ");
            for (int i = 0; i < p.stops.size(); i++) {
                if (i > 0) b.append(", ");
                b.append(String.format(Locale.US, "%s (กม. %.0f)", p.stops.get(i).name, p.stopKm.get(i)));
            }
            b.append(" · ชาร์จถึง 80%");
        }
        if (p.arriveSoc >= 0) b.append(String.format(Locale.US, " · ถึงแล้วเหลือ ~%.0f%%", p.arriveSoc));
        if (p.warning != null) b.append("\n⚠️ ").append(p.warning);
        return b.toString();
    }

    private static String hm(double h) {
        int m = (int) Math.round(h * 60);
        return m >= 60 ? (m / 60) + " ชม. " + (m % 60) + " นาที" : m + " นาที";
    }

    static Plan plan(Context c, String destQuery) throws Exception {
        Location loc = NavHelper.location(c);
        if (loc == null) throw new Exception("ยังไม่รู้ตำแหน่งรถ (รอ GPS จับสัญญาณ)");
        Plan p = new Plan();
        p.origin = new NavHelper.Place(loc.getLatitude(), loc.getLongitude(), "ตำแหน่งปัจจุบัน");
        p.dest = NavHelper.geocode(destQuery, loc);
        if (p.dest == null) throw new Exception("ไม่เจอสถานที่ “" + destQuery + "”");

        // ระยะที่วิ่งได้จากรถ
        double rangeKm = -1, soc = -1;
        try {
            JSONObject live = new JSONObject(WebDash.liveJson(c));
            if (!live.isNull("range")) rangeKm = live.getDouble("range");
            if (!live.isNull("soc")) soc = live.getDouble("soc");
        } catch (Throwable ignored) {}
        double full = (rangeKm > 0 && soc > 5) ? rangeKm / (soc / 100.0) : DEFAULT_FULL_KM;
        full = Math.max(220, Math.min(420, full));   // EX2 39.4 kWh วิ่งจริงเต็มแบตราว 300–400 km — กันค่าเพี้ยนจากรถ
        double measured = EnergyApi.plannerFullKm(c);   // Wh/km จากการขับจริง (ข้อมูลพอ) → ใช้แทนตัวเลขรถ · ไม่พอ = -1
        if (measured > 0 && measured < full) { full = Math.max(220, measured); if (soc > 0) rangeKm = Math.min(rangeKm > 0 ? rangeKm : 1e9, full * soc / 100); }   // ใช้ค่าวัดจริงเฉพาะตอนมองโลกแง่ร้ายกว่ารถ (กันข้ามจุดชาร์จ)
        if (rangeKm <= 0) { rangeKm = soc > 0 ? full * soc / 100 : full * 0.5; p.warning = "อ่านระยะวิ่งได้จากรถไม่ได้ ใช้ค่าประมาณ"; }
        double reserve = Math.max(RESERVE_MIN_KM, RESERVE_FRAC * full);

        // เส้นทาง
        String path = String.format(Locale.US, "router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson",
                p.origin.lng, p.origin.lat, p.dest.lng, p.dest.lat);
        String body;
        try { body = NavHelper.get("https://" + path, 25000); }
        catch (Exception e) {   // Android 9 TLS ไม่พอ / IPv6 ต่อไม่ได้ → HTTP (อนุญาตเฉพาะโดเมนนี้ใน ex2_net.xml)
            Log.w(TAG, "OSRM https: " + e.getMessage() + " → ลอง http");
            body = NavHelper.get("http://" + path, 25000);
        }
        JSONObject r = new JSONObject(body);
        if (!"Ok".equals(r.optString("code"))) throw new Exception("หาเส้นทางไม่ได้ (" + r.optString("code") + ")");
        JSONObject route = r.getJSONArray("routes").getJSONObject(0);
        p.km = route.getDouble("distance") / 1000.0;
        p.hours = route.getDouble("duration") / 3600.0;
        JSONArray co = route.getJSONObject("geometry").getJSONArray("coordinates");
        int n = co.length();
        double[] lat = new double[n], lng = new double[n], cum = new double[n];
        for (int i = 0; i < n; i++) {
            JSONArray pt = co.getJSONArray(i);
            lng[i] = pt.getDouble(0); lat[i] = pt.getDouble(1);
            if (i > 0) cum[i] = cum[i - 1] + NavHelper.km(lat[i - 1], lng[i - 1], lat[i], lng[i]);
        }
        double scale = cum[n - 1] > 0 ? p.km / cum[n - 1] : 1;   // ให้ระยะตามจุดตรงกับระยะถนนของ OSRM
        for (int i = 0; i < n; i++) cum[i] *= scale;

        double pos = 0, avail = rangeKm - reserve;
        if (avail < 10) p.warning = "แบตเหลือน้อยมาก — ควรชาร์จก่อนออกเดินทาง";
        // ที่ชาร์จตลอดแนวเส้นทาง (ค้นครั้งเดียว) → คิดว่าอยู่ กม. ไหนของเส้นทาง + ห่างถนนเท่าไหร่
        List<NavHelper.Place> along = new ArrayList<NavHelper.Place>();
        List<double[]> info = new ArrayList<double[]>();   // {กม.ตามเส้นทาง, ห่างถนน}
        if (p.km > avail) {
            ChargerDb.refreshIfStale(c);
            double minLa = 90, maxLa = -90, minLn = 180, maxLn = -180;
            for (int i = 0; i < n; i++) { minLa = Math.min(minLa, lat[i]); maxLa = Math.max(maxLa, lat[i]); minLn = Math.min(minLn, lng[i]); maxLn = Math.max(maxLn, lng[i]); }
            int step = Math.max(1, n / 2000);
            for (NavHelper.Place cand : ChargerDb.all(c)) {   // ฐานข้อมูลในเครื่อง: กรองกรอบก่อน แล้วหาจุดบนเส้นทางที่ใกล้สุด
                if (cand.lat < minLa - 0.08 || cand.lat > maxLa + 0.08 || cand.lng < minLn - 0.08 || cand.lng > maxLn + 0.08) continue;
                int ni = 0; double bd = Double.MAX_VALUE;
                for (int i = 0; i < n; i += step) { double d = NavHelper.km(lat[i], lng[i], cand.lat, cand.lng); if (d < bd) { bd = d; ni = i; } }
                if (bd > 5) continue;
                along.add(cand);
                info.add(new double[]{cum[ni], bd});
            }
            Log.i(TAG, "ที่ชาร์จห่างเส้นทาง ≤ 5 km: " + along.size() + " แห่ง (จากฐานข้อมูล " + ChargerDb.count(c) + ")");
        }
        while (p.km - pos > avail && p.stops.size() < MAX_STOPS) {
            NavHelper.Place pick = null; double pickKm = -1;
            double target = pos + Math.max(5, avail * AIM), bestScore = Double.MAX_VALUE;
            for (int i = 0; i < along.size(); i++) {
                double a = info.get(i)[0], off = info.get(i)[1];
                if (a <= pos + 5 || a - pos > avail) continue;               // ต้องอยู่หน้าเรา และไปถึงได้ก่อนแบตเหลือสำรอง
                double score = off * 3 + Math.abs(target - a) * 0.3 + (a > target ? 5 : 0);   // ใกล้ถนน + ใกล้จุดเป้า (เผื่อไว้ก่อน)
                if (score < bestScore) { bestScore = score; pick = along.get(i); pickKm = a; }
            }
            if (pick == null) {
                p.warning = String.format(Locale.US, "ช่วง กม. %.0f–%.0f ไม่มีข้อมูลที่ชาร์จในฐานข้อมูล — ค้น “สถานีชาร์จ” ใน Google Maps ก่อนถึง กม. %.0f",
                        pos, pos + avail, pos + avail * AIM);
                break;
            }
            p.stops.add(pick); p.stopKm.add(pickKm);
            Log.i(TAG, String.format(Locale.US, "จุดชาร์จ %s กม. %.0f", pick.name, pickKm));
            pos = pickKm;
            avail = full * CHARGE_TO - reserve;
        }
        double left = (p.stops.isEmpty() ? rangeKm : full * CHARGE_TO) - (p.km - pos);
        p.arriveSoc = Math.max(0, left / full * 100);
        Log.i(TAG, "แผน " + summary(p));
        return p;
    }

    private static int indexAt(double[] cum, double km) {
        for (int i = 0; i < cum.length; i++) if (cum[i] >= km) return i;
        return cum.length - 1;
    }

    private static int nearestIndex(double[] lat, double[] lng, double la, double ln, int from, int to) {
        int best = from; double bd = Double.MAX_VALUE;
        for (int i = from; i < Math.min(to, lat.length); i++) {
            double d = NavHelper.km(lat[i], lng[i], la, ln);
            if (d < bd) { bd = d; best = i; }
        }
        return best;
    }
}
