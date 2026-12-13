package com.oakhen.ex2dev;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * endpoint อ่านอย่างเดียวของเรดาร์จอดรถ (ให้ WebDash ต่อสาย: GET /api/parkradar)
 * {"front":[cm x4],"rear":[cm x4],"nearestFront":cm,"nearestRear":cm,"gear":n} · cm = -1 ไม่มี/ใช้ไม่ได้ · ซ้าย -> ขวา · gear = null ถ้าอ่านไม่ได้
 * เสริม: "levelFront"/"levelRear" (0 เทา 1 เหลือง 2 ส้ม 3 แดง) · "kmh" · "polled" · "ageMs" · อ่านครั้งเดียวต่อคำขอ (ไม่เปิด loop)
 * เรียกจากเธรด HTTP ได้ (บล็อก ≤ 2 วิ)
 */
final class ParkRadarApi {
    private ParkRadarApi() {}

    static JSONObject json(Context c) {
        JSONObject o = new JSONObject();
        try {
            ParkRadar.Snap s = ParkRadar.readNow(c);
            if (s == null) return o.put("error", "read_failed");
            o.put("front", arr(s.frontCm)).put("rear", arr(s.rearCm))
             .put("nearestFront", s.nearestFront).put("nearestRear", s.nearestRear)
             .put("gear", s.gear == null ? JSONObject.NULL : s.gear)
             .put("levelFront", arr(s.frontLevel)).put("levelRear", arr(s.rearLevel))
             .put("kmh", s.kmh == null ? JSONObject.NULL : (Object) (Math.round(s.kmh * 10) / 10.0))
             .put("polled", s.polled).put("ageMs", Math.max(0, System.currentTimeMillis() - s.at));
        } catch (Throwable t) {
            try { o.put("error", String.valueOf(t)); } catch (Throwable ignored) {}
        }
        return o;
    }

    private static JSONArray arr(int[] v) {
        JSONArray a = new JSONArray();
        for (int x : v) a.put(x);
        return a;
    }
}
