package com.oakhen.ex2dev;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * กล่องแจ้งเตือนให้แอป iPhone มาดึง (GET /api/alerts?since=id) — เพราะแอปที่ลงด้วย Apple ID ฟรีใช้ push ของ Apple ไม่ได้
 *   ทุกข้อความที่ผ่าน Notify.send (Telegram) ถูกเก็บที่นี่ด้วย ไม่ว่าจะตั้ง Telegram ไว้หรือไม่
 *   เก็บล่าสุด 50 รายการใน prefs (รอดรีสตาร์ท) · id เพิ่มขึ้นเรื่อย ๆ
 */
final class Alerts {
    private static final String K = "alerts_box", K_ID = "alerts_id";
    private static final int MAX = 50;
    private static final long DEDUPE_MS = 10 * 60 * 1000;

    private Alerts() {}

    static synchronized void add(Context c, String text) {
        if (c == null || text == null || text.trim().isEmpty()) return;
        try {
            JSONArray a = load(c);
            long now = System.currentTimeMillis();
            for (int i = a.length() - 1; i >= 0; i--) {
                JSONObject o = a.getJSONObject(i);
                if (now - o.optLong("at") > DEDUPE_MS) break;
                if (text.equals(o.optString("t"))) return;
            }
            long id = Prefs.of(c).getLong(K_ID, 0) + 1;
            a.put(new JSONObject().put("id", id).put("at", now).put("t", text));
            JSONArray out = new JSONArray();
            for (int i = Math.max(0, a.length() - MAX); i < a.length(); i++) out.put(a.get(i));
            Prefs.of(c).edit().putLong(K_ID, id).putString(K, out.toString()).apply();
        } catch (Throwable ignored) {}
    }

    /** {"last":id,"items":[{id,at,t},…]} เฉพาะ id > since */
    static synchronized String since(Context c, long since) {
        try {
            JSONArray a = load(c), items = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (a.getJSONObject(i).optLong("id") > since) items.put(a.get(i));
            return new JSONObject().put("last", Prefs.of(c).getLong(K_ID, 0)).put("items", items).toString();
        } catch (Throwable t) { return "{\"last\":0,\"items\":[]}"; }
    }

    private static JSONArray load(Context c) {
        try { return new JSONArray(Prefs.of(c).getString(K, "[]")); } catch (Throwable t) { return new JSONArray(); }
    }
}
