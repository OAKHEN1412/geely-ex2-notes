package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * เส้นทางเว็บของแอร์ล่วงหน้า/โหมดจอด — WebDash ส่งต่อมาหลังตรวจ token แล้ว (ใช้การจับคู่ PIN เดิม)
 *  GET  /api/climate              → สถานะ + ตารางเวลา + ค่าตั้ง
 *  POST /api/climate/start        mode=precool|dog|camp  temp=16–32  min=1–60 (precool)  fan=0–7
 *  POST /api/climate/stop
 *  POST /api/climate/schedule     list=[{on,h,m,days,temp,fan,min}, …] (แทนทั้งชุด สูงสุด 4)
 * ไม่มีเส้นทางของ Valet (ปิด Valet ต้องใส่ PIN ที่จอรถเท่านั้น)
 * เรียกบนเธรด request ของ WebDash (ไม่ใช่ main/VHAL) — งานรถส่งไป Vhal.thread() แล้วรอผล
 */
final class ClimateApi {
    private ClimateApi() {}

    /** code[0] = HTTP status ที่ต้องส่ง · คืน body JSON */
    static String handle(Context app, String method, String path, Map<String, String> form, int[] code) {
        code[0] = 200;
        try {
            if (method.equals("GET") && path.equals("/api/climate")) return info(app).toString();
            if (method.equals("POST") && path.equals("/api/climate/start")) {
                String m = String.valueOf(form.get("mode"));
                final int mode = m.equals("precool") ? ClimateKeeper.MODE_PRECOOL : m.equals("dog") ? ClimateKeeper.MODE_DOG
                        : m.equals("camp") ? ClimateKeeper.MODE_CAMP : -1;
                if (mode < 0) return err(code, 400, "bad_mode");
                float t = mode == ClimateKeeper.MODE_PRECOOL ? ClimateKeeper.preTemp(app) : ClimateKeeper.parkTemp(app);
                int min = ClimateKeeper.preMinutes(app), fan = 0;
                try {
                    if (form.containsKey("temp")) t = Float.parseFloat(form.get("temp"));
                    if (form.containsKey("min")) min = Integer.parseInt(form.get("min"));
                    if (form.containsKey("fan")) fan = Integer.parseInt(form.get("fan"));
                } catch (Throwable e) { return err(code, 400, "bad_number"); }
                if (t < 16 || t > 32 || min < 1 || min > ClimateKeeper.MAX_PRE_MIN || fan < 0 || fan > 7) return err(code, 400, "out_of_range");
                final float tt = ClimateKeeper.clampTemp(t);
                final int mm = min, ff = fan;
                if (mode == ClimateKeeper.MODE_PRECOOL) Prefs.of(app).edit().putFloat(ClimateKeeper.K_PRE_TEMP, tt).putInt(ClimateKeeper.K_PRE_MIN, mm).apply();
                else Prefs.of(app).edit().putFloat(ClimateKeeper.K_PARK_TEMP, tt).apply();
                String r = ClimateKeeper.onVhal(() -> ClimateKeeper.start(app, mode, tt, ff, mm, "จากมือถือ"));
                Log.i(ClimateKeeper.TAG, "เว็บสั่ง " + m + " → " + r);
                return info(app).put("result", r == null ? "⚠️ รถไม่ตอบ" : r).toString();
            }
            if (method.equals("POST") && path.equals("/api/climate/stop")) {
                String r = ClimateKeeper.onVhal(() -> ClimateKeeper.stop(app, "สั่งจากมือถือ", false));
                return info(app).put("result", r == null ? "⚠️ รถไม่ตอบ" : r).toString();
            }
            if (method.equals("POST") && path.equals("/api/climate/schedule")) {
                String s = form.get("list");
                if (s == null || s.length() > 4000) return err(code, 400, "bad_list");
                JSONArray a = new JSONArray(s);
                if (a.length() > ClimateSchedule.MAX) return err(code, 400, "too_many");
                List<ClimateSchedule.Item> list = new ArrayList<ClimateSchedule.Item>();
                for (int i = 0; i < a.length(); i++) list.add(ClimateSchedule.Item.parse(a.getJSONObject(i)));
                ClimateSchedule.save(app, list);
                return info(app).toString();
            }
            return err(code, 404, "not_found");
        } catch (Throwable t) {
            Log.w(ClimateKeeper.TAG, "api", t);
            return err(code, 400, "bad_request");
        }
    }

    private static JSONObject info(Context app) throws Exception {
        return new JSONObject()
                .put("status", ClimateKeeper.statusJson())
                .put("schedules", ClimateSchedule.toJson(ClimateSchedule.load(app)))
                .put("next", ClimateSchedule.nextText(app))
                .put("preTemp", (double) ClimateKeeper.preTemp(app)).put("preMin", ClimateKeeper.preMinutes(app))
                .put("parkTemp", (double) ClimateKeeper.parkTemp(app)).put("minSoc", ClimateKeeper.minSoc(app))
                .put("valet", ValetMode.on(app));
    }

    private static String err(int[] code, int c, String e) {
        code[0] = c;
        return "{\"error\":\"" + e + "\"}";
    }
}
