package com.oakhen.ex2dev;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * เลือก/จัดอันดับตู้ชาร์จจากผล EvLive.query (JSON เดียวกับ /api/evmap) ให้ `ex2 chargers` / `ex2 charger-nav`
 * Java + org.json ล้วน ทดสอบบนคอมได้ (devkit/test/run_voice_route_test.sh)
 * ลำดับ: สดว่าง (available) → in_use → unknown (จุดคงที่) → offline/closed · ในกลุ่มเดียวกันใกล้ก่อน
 * (เหมือนที่หน้า dash.html เรียง — ข้อ 6)
 */
final class EvPick {
    static final double DC_MIN_KW = 40;   // ตรงกับ EvLive.fromPt: จุดคงที่ที่ไม่ระบุชนิดแต่ ≥40 kW ถือเป็น DC

    static final class Row {
        String id, src, name, status; double lat, lng, kw, distKm; boolean dc, live; int avail = -1, total = -1;
    }

    private EvPick() {}

    static int group(String status) {
        if ("available".equals(status)) return 0;
        if ("in_use".equals(status)) return 1;
        if ("offline".equals(status) || "closed".equals(status)) return 3;
        return 2;
    }

    static double km(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1), dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    /** แปลงผล EvLive.query → แถวเรียงแล้ว · availOnly = เฉพาะสดและว่าง · dcOnly = เฉพาะ DC · maxKm ≤ 0 = ไม่จำกัด */
    static List<Row> rank(JSONObject q, boolean availOnly, boolean dcOnly, double maxKm) throws Exception {
        JSONObject c = q.optJSONObject("center");
        double clat = c == null ? 0 : c.optDouble("lat", 0), clng = c == null ? 0 : c.optDouble("lng", 0);
        JSONArray a = q.optJSONArray("stations");
        List<Row> out = new ArrayList<Row>();
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject s = a.optJSONObject(i);
            if (s == null) continue;
            Row r = new Row();
            r.id = s.optString("id", ""); r.src = s.optString("src", ""); r.name = s.optString("name", "");
            r.status = s.optString("status", "unknown"); r.lat = s.optDouble("lat"); r.lng = s.optDouble("lng"); r.live = s.optBoolean("live", false);
            r.distKm = km(clat, clng, r.lat, r.lng);
            JSONArray cs = s.optJSONArray("connectors");
            int av = 0, tot = 0; boolean anyAv = false, anyTot = false;
            for (int k = 0; cs != null && k < cs.length(); k++) {
                JSONObject cn = cs.optJSONObject(k);
                if (cn == null) continue;
                double kw = cn.isNull("kw") ? 0 : cn.optDouble("kw", 0);
                String kind = cn.optString("kind", "");
                if ("DC".equalsIgnoreCase(kind) || (kind.isEmpty() && kw >= DC_MIN_KW)) r.dc = true;
                if (kw > r.kw) r.kw = kw;
                if (!cn.isNull("available")) { av += cn.optInt("available"); anyAv = true; }
                if (!cn.isNull("total")) { tot += cn.optInt("total"); anyTot = true; }
            }
            if (anyAv) r.avail = av;
            if (anyTot) r.total = tot;
            if (availOnly && !"available".equals(r.status)) continue;
            if (dcOnly && !r.dc) continue;
            if (maxKm > 0 && r.distKm > maxKm) continue;
            out.add(r);
        }
        Collections.sort(out, new Comparator<Row>() {
            public int compare(Row x, Row y) {
                int g = Integer.compare(group(x.status), group(y.status));
                return g != 0 ? g : Double.compare(x.distKm, y.distKm);
            }
        });
        return out;
    }

    private static String clip(String s, int n) { return s.length() <= n ? s : s.substring(0, n - 1) + "…"; }

    /** บรรทัดสั้น ๆ ให้ Claude อ่าน: id | ชื่อ | แหล่ง | สถานะ | kW | ชนิด | ระยะ */
    static String line(Row r) {
        String st = r.status + (r.avail >= 0 && r.total > 0 ? " " + r.avail + "/" + r.total : "");
        return String.format(Locale.US, "%s | %s | %s | %s | %s | %s | %.1fkm", r.id.isEmpty() ? r.src + "@" + String.format(Locale.US, "%.5f,%.5f", r.lat, r.lng) : r.id,
                clip(r.name, 36), r.src, st, r.kw > 0 ? String.format(Locale.US, "%.0fkW", r.kw) : "?kW", r.dc ? "DC" : "AC/?", r.distKm);
    }

    static String list(List<Row> rows, int limit) {
        if (rows.isEmpty()) return "ไม่พบตู้ชาร์จตามเงื่อนไข";
        StringBuilder b = new StringBuilder("id | ชื่อ | แหล่ง | สถานะ | กำลัง | ชนิด | ระยะ\n");
        for (int i = 0; i < rows.size() && i < limit; i++) b.append(line(rows.get(i))).append('\n');
        if (rows.size() > limit) b.append("… อีก ").append(rows.size() - limit).append(" แห่ง\n");
        return b.toString();
    }

    /**
     * which = nearest-available | nearest-dc | <id> (id ตรงกับสถานะในผล) → null = ไม่เจอ
     * nearest-available = สดและว่างใกล้สุด · nearest-dc = DC ที่ไม่ปิด/ไม่เสีย ตามลำดับ rank (ว่างสดก่อน แล้วค่อยใกล้สุด)
     */
    static Row pick(JSONObject q, String which) throws Exception {
        if ("nearest-available".equals(which)) { List<Row> l = rank(q, true, false, 0); return l.isEmpty() ? null : nearestOf(l); }
        if ("nearest-dc".equals(which)) {
            for (Row r : rank(q, false, true, 0)) if (group(r.status) < 3) return r;
            return null;
        }
        for (Row r : rank(q, false, false, 0)) if (r.id.equals(which)) return r;
        return null;
    }

    private static Row nearestOf(List<Row> l) {
        Row best = null;
        for (Row r : l) if (best == null || r.distKm < best.distKm) best = r;
        return best;
    }
}
