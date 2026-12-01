package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.util.Map;

/**
 * เส้นทางหน้าเว็บของการ์ด "แจ้งเตือน Telegram" — WebDash ส่งต่อมาหลังตรวจ token ของมือถือแล้ว (ใช้ระบบจับคู่ PIN เดิม)
 *  GET  /api/tg                    → สถานะ (token แสดงแบบปิดบังเท่านั้น)
 *  POST /api/tg  token=…           → ตรวจกับ getMe แล้วบันทึก (ล้าง chat เดิม)
 *  POST /api/tg  detect=1          → getUpdates หา chat ที่ส่ง /start มา แล้วจับคู่
 *  POST /api/tg  test=1            → ส่งข้อความทดสอบ
 *  POST /api/tg  remove=1          → ลบ token + chat + คิว
 *  POST /api/tg  set=<คีย์>&on=0|1  → สวิตช์เหตุการณ์ / คำสั่งจาก Telegram · target=50–100 → เป้าชาร์จ
 * โปรแกรมในเครื่อง (ex2 ใน Termux ทาง 127.0.0.1) ใช้เส้นทางนี้ไม่ได้
 * ต่อเน็ตบนเธรดของ request (pool ของ WebDash) — ไม่ใช่ main/VHAL
 */
final class TelegramApi {
    static final String TAG = "EX2TgApi";
    private static final String[] TOGGLES = {Notify.K_EV_CHARGE, Notify.K_EV_LOWBAT, Notify.K_EV_TRIP, Notify.K_EV_SENTRY, Notify.K_REMOTE};

    private TelegramApi() {}

    /** คืน {รหัส HTTP, JSON} */
    static String[] handle(Context app, String method, String path, Map<String, String> form, boolean local) {
        try {
            if (local) return res(403, new JSONObject().put("error", "local"));
            if (!path.equals("/api/tg")) return res(404, new JSONObject().put("error", "not_found"));
            if (method.equals("GET")) return res(200, info(app));
            if (!method.equals("POST")) return res(404, new JSONObject().put("error", "not_found"));
            String msg;
            if ("1".equals(form.get("remove"))) { Notify.removeAll(app); msg = "ลบ bot token และห้องคุยออกจากรถแล้ว"; }
            else if ("1".equals(form.get("detect"))) {
                if (!Notify.configured(app)) return res(400, info(app).put("error", "no_token").put("message", "ใส่ bot token ก่อน"));
                msg = TelegramRemote.detectChat(app)[1];
            } else if ("1".equals(form.get("test"))) {
                String err = Notify.sendNow(app, "🔔 ข้อความทดสอบจาก EX2 BY OAKHEN · " + Notify.time(System.currentTimeMillis())
                        + "\nถ้าเห็นข้อความนี้ แจ้งเตือนจากรถใช้งานได้แล้ว");
                msg = err == null ? "ส่งข้อความทดสอบแล้ว — ดูใน Telegram" : "ส่งไม่สำเร็จ: " + err;
            } else if (form.containsKey("set")) {
                String k = form.get("set");
                boolean known = false;
                for (String t : TOGGLES) known |= t.equals(k);
                if (!known) return res(400, new JSONObject().put("error", "bad_key"));
                boolean on = "1".equals(form.get("on")) || "true".equals(form.get("on"));
                Notify.setEv(app, k, on);
                msg = "บันทึกแล้ว";
            } else if (form.containsKey("target")) {
                int t;
                try { t = Integer.parseInt(form.get("target").trim()); } catch (Throwable e) { return res(400, new JSONObject().put("error", "bad_target")); }
                Notify.setTarget(app, t);
                msg = "ตั้งเป้าชาร์จ " + Notify.target(app) + "% แล้ว";
            } else if (form.containsKey("token")) {
                String t = TelegramBot.normalize(form.get("token"));
                if (!TelegramBot.validToken(t)) {
                    String head = t == null ? "" : t.substring(0, Math.min(6, t.length()));
                    return res(400, info(app).put("error", "bad_token").put("message",
                            "รูปแบบไม่ถูกต้อง — token จาก @BotFather หน้าตาแบบ 123456789:AA… · ที่วางมาขึ้นต้น “" + head + "” ยาว " + (t == null ? 0 : t.length()) + " ตัว"));
                }
                String bot;
                try {
                    JSONObject me = TelegramBot.call(t, "getMe", "", 15000, null).optJSONObject("result");
                    bot = me == null ? "" : me.optString("username", "");
                } catch (TelegramBot.TgError e) {
                    return res(400, info(app).put("error", "rejected").put("message", "Telegram ไม่รับ token นี้: " + Notify.friendly(e)));
                } catch (Throwable e) {
                    return res(502, info(app).put("error", "offline").put("message", "ต่อ Telegram ไม่ได้ (รถมีเน็ตไหม?) · " + e.getMessage()));
                }
                Notify.saveBot(app, t, bot);
                Log.i(TAG, "ตั้ง Telegram bot @" + bot);
                msg = "บันทึกแล้ว: @" + bot + "\nต่อไป: เปิด Telegram → แชตกับ @" + bot + " → กด Start แล้วกด “ตรวจหา chat”";
            } else return res(400, new JSONObject().put("error", "nothing"));
            return res(200, info(app).put("message", msg));
        } catch (Throwable t) {
            Log.w(TAG, "handle", t);
            return new String[]{"500", "{\"error\":\"internal\"}"};
        }
    }

    static JSONObject info(Context app) throws Exception {
        JSONObject j = new JSONObject();
        j.put("configured", Notify.configured(app));
        j.put("tokenHint", Notify.tokenHint(app) == null ? JSONObject.NULL : Notify.tokenHint(app));
        j.put("bot", Notify.botName(app) == null ? JSONObject.NULL : Notify.botName(app));
        j.put("paired", Notify.paired(app));
        j.put("chat", Notify.chatName(app) == null ? JSONObject.NULL : Notify.chatName(app));
        JSONObject ev = new JSONObject();
        for (String k : TOGGLES) ev.put(k, Notify.ev(app, k));
        j.put("toggles", ev);
        j.put("target", Notify.target(app));
        j.put("lastSent", Notify.lastSent(app));
        j.put("queue", Notify.queueSize(app));
        String err = Notify.lastError(app);
        j.put("lastError", err == null ? JSONObject.NULL : err);
        j.put("remoteState", TelegramRemote.state(app));
        j.put("sentryState", Notify.sentryStatus(app));
        String cs = Notify.chargeStatus();
        j.put("charge", cs == null ? JSONObject.NULL : cs);
        return j;
    }

    private static String[] res(int code, JSONObject j) { return new String[]{String.valueOf(code), j.toString()}; }
}
