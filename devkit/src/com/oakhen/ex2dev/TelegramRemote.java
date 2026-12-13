package com.oakhen.ex2dev;

import android.content.Context;
import android.location.Location;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * คำสั่งจาก Telegram (สวิตช์ "สั่งรถผ่าน Telegram" · ค่าเริ่มปิด) + ตรวจหา chat ตอนจับคู่
 *  - long-poll getUpdates บนเธรด "ex2-tg-poll" ของตัวเอง เฉพาะตอนเปิดสวิตช์และจับคู่แล้ว
 *  - รับเฉพาะข้อความจาก chat id ที่จับคู่ไว้ — ห้องอื่นเงียบ (ไม่ตอบ ไม่บอกว่ามีบอท)
 *  - ปลายทางจากมือถือ: หมุด/สถานที่ของ Telegram · ลิงก์ Google/Apple Maps · /nav ชื่อ · "ไป ชื่อ" → PhoneDest (นำทางบนจอรถ)
 *  - คำสั่ง: /status /ac on|off /temp 24 /fan 3 /charger /help · สั่งได้เฉพาะแอร์ ห้ามโหมดขับ/รีเจน/ระบบขับเคลื่อน
 *  - คำสั่งแอร์ที่ค้างนานเกิน 2 นาที (เน็ตรถหลุด/รถหลับ) ไม่ทำ กันแอร์เปิดเองทีหลัง
 *  - เขียนค่าแอร์ผ่าน Vhal.setAc/setFloat/setInt บนเธรด VHAL (รอผลด้วย latch)
 */
final class TelegramRemote {
    static final String TAG = "EX2TgRemote";
    static final long STALE_CMD_S = 120, PAIR_WINDOW_S = 15 * 60;

    private static volatile Thread sThread;
    private static volatile boolean sStop;
    private static final HttpURLConnection[] sConn = new HttpURLConnection[1];
    private static volatile String sState = "ปิดอยู่";
    /** ข้อความล่าสุดจากห้องที่ไม่ได้จับคู่ (poller เก็บไว้ให้ "ตรวจหา chat" ใช้) */
    private static volatile JSONObject sStranger;
    private static long sCmdWindow; private static int sCmdCount;

    private TelegramRemote() {}

    static boolean running() { return sThread != null && sThread.isAlive() && !sStop; }
    static String state(Context c) { return Notify.ev(c, Notify.K_REMOTE) ? sState : "ปิดอยู่"; }

    /** เริ่ม/หยุดตามสวิตช์ + การจับคู่ (เรียกซ้ำได้) */
    static synchronized void apply(Context ctx) {
        final Context app = ctx.getApplicationContext();
        try { PhoneDest.arm(app); } catch (Throwable t) { Log.w(TAG, "PhoneDest.arm", t); }   // ปลายทางที่ค้างจากมือถือ (รอจอรถติด)
        boolean want = Notify.ev(app, Notify.K_REMOTE) && Notify.paired(app);
        if (want && (sThread == null || !sThread.isAlive() || sStop)) {
            if (sThread != null && sThread.isAlive()) { sStop = true; cut(); }   // ตัวเก่ากำลังหยุด → เริ่มตัวใหม่แทน
            sStop = false;
            final Thread t = new Thread(() -> loop(app), "ex2-tg-poll");
            t.setDaemon(true);
            sThread = t;
            t.start();
            Log.i(TAG, "เริ่มรับคำสั่งจาก Telegram");
        } else if (!want && sThread != null) {
            sStop = true;
            cut();
            sThread = null;
            sState = "ปิดอยู่";
            Log.i(TAG, "หยุดรับคำสั่งจาก Telegram");
        }
    }

    private static void cut() {
        new Thread(() -> { HttpURLConnection c = sConn[0]; if (c != null) try { c.disconnect(); } catch (Throwable ignored) {} }, "ex2-tg-cut").start();
    }

    private static void loop(Context app) {
        Thread me = Thread.currentThread();
        int fails = 0;
        while (!sStop && sThread == me && Notify.paired(app) && Notify.ev(app, Notify.K_REMOTE)) {
            try {
                long off = Prefs.of(app).getLong(Notify.K_OFFSET, 0);
                sState = "รอคำสั่ง";
                JSONObject r = TelegramBot.call(Notify.token(app), "getUpdates",
                        "timeout=50&allowed_updates=" + TelegramBot.enc("[\"message\"]") + (off > 0 ? "&offset=" + off : ""), 65000, sConn);
                fails = 0;
                JSONArray res = r.optJSONArray("result");
                if (res == null) continue;
                for (int i = 0; i < res.length() && !sStop; i++) {
                    JSONObject u = res.optJSONObject(i);
                    if (u == null) continue;
                    Prefs.of(app).edit().putLong(Notify.K_OFFSET, u.optLong("update_id") + 1).apply();   // ยืนยันก่อนทำ → ไม่ทำซ้ำถ้าแอปตายกลางคำสั่ง
                    JSONObject m = u.optJSONObject("message");
                    if (m != null) try { onMessage(app, m); } catch (Throwable t) { Log.w(TAG, "onMessage", t); }
                }
            } catch (TelegramBot.TgError e) {
                if (sStop) break;
                if (e.code == 401 || e.code == 404) { sState = "bot token ใช้ไม่ได้"; pause(5 * 60000L); }
                else if (e.code == 409) { sState = "มีตัวอื่นรับข้อความอยู่ (ตรวจหา chat?) · รอสักครู่"; pause(5000); }
                else if (e.code == 429) pause(Math.max(1, e.retryAfter) * 1000L);
                else pause(Math.min(120000L, 5000L << Math.min(fails++, 5)));
            } catch (Throwable e) {
                if (sStop) break;
                sState = "ออฟไลน์ · จะลองใหม่";
                pause(Math.min(120000L, 5000L << Math.min(fails++, 5)));
            }
        }
        Log.i(TAG, "เธรดรับคำสั่งจบ");
    }

    private static void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    // ================= จับคู่ chat (จากหน้าเว็บ) =================

    static String chatTitle(JSONObject chat) {
        String n = (chat.optString("first_name", "") + " " + chat.optString("last_name", "")).trim();
        if (n.isEmpty()) n = chat.optString("title", "");
        String u = chat.optString("username", "");
        return (n + (u.isEmpty() ? "" : " (@" + u + ")")).trim();
    }

    /** เรียก getUpdates ครั้งเดียว → จับคู่ห้องคุยส่วนตัวแรกที่ส่ง /start มา (ใน 15 นาที) · คืน {ok, message} */
    private static volatile String sPairCode;
    private static volatile long sPairCodeUntil;

    /** ข้อความนี้คือรหัสจับคู่ไหม ("/start 123456" หรือ "123456") */
    private static boolean hasCode(JSONObject m, String code) {
        String t = m.optString("text", "").trim();
        if (t.startsWith("/start")) t = t.substring(6).trim();
        return code != null && t.equals(code);
    }

    static String[] detectChat(Context app) {
        String token = Notify.token(app);
        if (!TelegramBot.validToken(token)) return new String[]{null, "ยังไม่ได้ใส่ bot token"};
        long nowS = System.currentTimeMillis() / 1000;
        // จับคู่ด้วยรหัสสุ่มที่โชว์เฉพาะในหน้าเว็บที่ล็อกอินแล้ว — คนอื่นที่รู้ชื่อบอทแอบส่งข้อความมาก่อนจะแย่งจับคู่ไม่ได้
        String code = sPairCode;
        if (code == null || nowS > sPairCodeUntil) {
            code = String.format(Locale.US, "%06d", new java.security.SecureRandom().nextInt(1000000));
            sPairCode = code; sPairCodeUntil = nowS + PAIR_WINDOW_S;
            return new String[]{null, "เปิดแชตกับบอทใน Telegram แล้วพิมพ์:  /start " + code + "  → จากนั้นกด “ตรวจหา chat” อีกครั้ง (รหัสใช้ได้ 15 นาที)"};
        }
        JSONObject pick = null, any = null;
        long maxId = -1;
        try {
            JSONObject r;
            try {
                r = TelegramBot.call(token, "getUpdates", "timeout=0&limit=100", 20000, null);
            } catch (TelegramBot.TgError e) {
                if (e.code != 409) throw e;
                TelegramBot.call(token, "deleteWebhook", "drop_pending_updates=false", 15000, null);   // บอทเคยตั้ง webhook → ปิดก่อน
                r = TelegramBot.call(token, "getUpdates", "timeout=0&limit=100", 20000, null);
            }
            JSONArray res = r.optJSONArray("result");
            for (int i = 0; res != null && i < res.length(); i++) {
                JSONObject u = res.optJSONObject(i);
                maxId = Math.max(maxId, u.optLong("update_id"));
                JSONObject m = u.optJSONObject("message");
                if (m == null || m.optJSONObject("chat") == null || !"private".equals(m.optJSONObject("chat").optString("type"))) continue;
                if (nowS - m.optLong("date") > PAIR_WINDOW_S) continue;
                if (pick == null && hasCode(m, code)) pick = m;
            }
        } catch (TelegramBot.TgError e) {
            return new String[]{null, Notify.friendly(e)};
        } catch (Throwable e) {
            return new String[]{null, "ต่อ Telegram ไม่ได้ (เน็ตรถ?) · " + e.getMessage()};
        }
        JSONObject s = sStranger;   // poller อาจรับข้อความไปก่อน (กรณีเปิดรับคำสั่งอยู่)
        if (pick == null && s != null && nowS - s.optLong("date") <= PAIR_WINDOW_S && hasCode(s, code)) pick = s;
        if (maxId >= 0) {
            Prefs.of(app).edit().putLong(Notify.K_OFFSET, maxId + 1).apply();
            try { TelegramBot.call(token, "getUpdates", "timeout=0&limit=1&offset=" + (maxId + 1), 15000, null); } catch (Throwable ignored) {}   // ยืนยันว่าอ่านแล้ว
        }
        if (pick == null) return new String[]{null, "ยังไม่เจอรหัส — พิมพ์  /start " + code + "  ในแชตกับบอท แล้วกดตรวจหาอีกครั้ง"};
        sPairCode = null;
        JSONObject chat = pick.optJSONObject("chat");
        long id = chat.optLong("id");
        String name = chatTitle(chat);
        if (name.isEmpty()) name = "chat " + id;
        Notify.setChat(app, id, name);
        sStranger = null;
        Log.i(TAG, "จับคู่ chat " + name);
        String err = Notify.sendNow(app, "✅ จับคู่กับรถ EX2 แล้ว\nจะได้รับแจ้งเตือนที่ห้องนี้ · พิมพ์ /help ดูคำสั่ง (ต้องเปิด “สั่งรถผ่าน Telegram” ในหน้าตั้งค่าก่อน)");
        return new String[]{name, "จับคู่กับ “" + name + "” แล้ว" + (err == null ? " · ส่งข้อความยืนยันไปแล้ว" : " · แต่ส่งข้อความยืนยันไม่ได้: " + err)};
    }

    // ================= คำสั่ง =================

    private static void onMessage(Context app, JSONObject m) {
        JSONObject chat = m.optJSONObject("chat");
        if (chat == null) return;
        long id = chat.optLong("id");
        if (id != Notify.chatId(app)) {
            if ("private".equals(chat.optString("type"))) sStranger = m;
            Log.w(TAG, "ไม่สนข้อความจาก chat อื่น " + id);
            return;
        }
        String text = m.optString("text", "").trim();
        JSONObject venue = m.optJSONObject("venue");
        JSONObject pin = venue != null && venue.optJSONObject("location") != null ? venue.optJSONObject("location") : m.optJSONObject("location");
        if (text.isEmpty() && pin == null) return;
        long now = System.currentTimeMillis();
        synchronized (TelegramRemote.class) {   // กันสแปม: ≤ 20 คำสั่ง/นาที
            if (now - sCmdWindow > 60000) { sCmdWindow = now; sCmdCount = 0; }
            if (++sCmdCount > 20) return;
        }
        long ageS = now / 1000 - m.optLong("date", now / 1000);
        String[] w = text.split("\\s+", 3);
        String cmd = w[0].toLowerCase(Locale.US);
        int at = cmd.indexOf('@');
        if (at > 0) cmd = cmd.substring(0, at);
        String arg = w.length > 1 ? w[1].toLowerCase(Locale.US) : "";
        // ปลายทางจากมือถือ: หมุด/สถานที่ หรือข้อความนำทาง (/nav, ไป, ลิงก์แผนที่, lat,lng) — คำสั่ง / อื่น ๆ ไปทางเดิม
        if (pin != null || ((!cmd.startsWith("/") || cmd.equals("/nav")) && MapLinkParse.interpretable(text))) {
            Log.i(TAG, "ปลายทางจากมือถือ (อายุ " + ageS + " วิ)");
            if (ageS > PhoneDest.PENDING_MAX_MS / 1000) { Notify.sendNow(app, "⏱ ปลายทางนี้ค้างมา " + ageS / 60 + " นาที — ไม่ทำ ส่งใหม่อีกครั้งได้"); return; }
            final JSONObject fpin = pin; final String ftext = text;
            final String vname = venue != null ? venue.optString("title", "") : "";
            new Thread(() -> {   // ตามลิงก์สั้น = ต่อเน็ต → ไม่บล็อกเธรด poll
                String rep;
                try {
                    PhoneDest.Result r = fpin != null ? PhoneDest.handlePin(app, fpin.optDouble("latitude", Double.NaN), fpin.optDouble("longitude", Double.NaN), vname)
                            : PhoneDest.handleText(app, ftext);
                    rep = r == null ? null : r.text;
                } catch (Throwable t) { Log.w(TAG, "nav", t); rep = "⚠️ นำทางไม่สำเร็จ"; }
                if (rep != null) { String e = Notify.sendNow(app, rep); if (e != null) Log.w(TAG, "ตอบไม่ได้: " + e); }
            }, "ex2-tg-nav").start();
            return;
        }
        Log.i(TAG, "คำสั่ง " + cmd + " " + arg + " (อายุ " + ageS + " วิ)");
        String reply;
        switch (cmd) {
            case "/start": case "/help": case "help": case "ช่วย": reply = help(); break;
            case "/status": case "สถานะ": reply = status(app); break;
            case "/charger": case "ที่ชาร์จ": reply = charger(app); break;
            case "/cam": case "กล้อง": case "รูป": {   // ภาพรอบรถจากกล้องตัวรถ (ไม่ขึ้นจอรถ) — ส่งรูปเอง ตอบข้อความเฉพาะตอนพลาด
                String v = arg.equals("หน้า") || arg.equals("front") ? "front" : arg.equals("หลัง") || arg.equals("rear") ? "rear"
                        : arg.equals("ซ้าย") || arg.equals("left") ? "left" : arg.equals("ขวา") || arg.equals("right") ? "right" : "grid";
                String e = ageS > STALE_CMD_S ? "⏱ คำสั่งค้างมา " + ageS / 60 + " นาที — ไม่ถ่าย (ส่งใหม่ได้)" : CarCam.sendTelegram(app, v);
                if (e == null) return;
                reply = "📷 " + e;
                break;
            }
            case "/ac": case "/temp": case "/fan":
                reply = ageS < -60 ? "⏱ นาฬิการถไม่ตรง (ต่างจาก Telegram " + (-ageS) + " วิ) — ไม่สั่งแอร์ เพื่อความปลอดภัย"
                        : ageS > STALE_CMD_S ? "⏱ คำสั่งนี้ค้างมา " + ageS / 60 + " นาที (รถออฟไลน์?) — ไม่ทำ เพื่อความปลอดภัย ส่งใหม่อีกครั้งได้"
                        : hvac(app, cmd, arg);
                break;
            default: reply = "ไม่รู้จักคำสั่งนี้ · พิมพ์ /help ดูคำสั่งทั้งหมด"; break;
        }
        String err = Notify.sendNow(app, reply);
        if (err != null) Log.w(TAG, "ตอบไม่ได้: " + err);
    }

    static String help() {
        return "🚗 EX2 BY OAKHEN — คำสั่ง\n"
                + "/status — แบต ระยะ เกียร์ แอร์ ตำแหน่งรถ\n"
                + "/ac on | /ac off — เปิด/ปิดแอร์\n"
                + "/temp 24 — ตั้งอุณหภูมิ (16–32 °C)\n"
                + "/fan 3 — ระดับพัดลม (1–7)\n"
                + "/charger — ที่ชาร์จใกล้รถ (ลิงก์ Google Maps)\n"
                + "/cam — ภาพรอบรถ 4 มุมจากกล้องตัวรถ (/cam หน้า | หลัง | ซ้าย | ขวา)\n"
                + "🧭 ส่งปลายทางไปรถ: แชร์หมุด/ลิงก์ Google Maps/Apple Maps มาที่แชทนี้ · /nav ชื่อสถานที่ · ไป ชื่อสถานที่ (จอรถดับ = จำไว้ 2 ชม.)\n"
                + "ใช้ได้เมื่อจอรถเปิด/ตื่นและมีเน็ต (กล้องต้องรถไม่หลับ) · สั่งได้เฉพาะแอร์";
    }

    private interface Job { String run(); }

    /** รันบนเธรด VHAL แล้วรอผล (สูงสุด 5 วิ) */
    private static String onVhal(final Job j) {
        final String[] res = new String[1];
        final CountDownLatch l = new CountDownLatch(1);
        Vhal.thread().post(() -> { try { res[0] = j.run(); } catch (Throwable t) { Log.w(TAG, "vhal job", t); } finally { l.countDown(); } });
        try { l.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return res[0];
    }

    private static String hvac(final Context app, String cmd, String arg) {
        if (cmd.equals("/ac")) {
            final Boolean on = arg.equals("on") || arg.equals("เปิด") || arg.equals("1") ? Boolean.TRUE
                    : arg.equals("off") || arg.equals("ปิด") || arg.equals("0") ? Boolean.FALSE : null;
            if (on == null) return "ใช้แบบนี้: /ac on หรือ /ac off";
            String r = onVhal(() -> {
                if (Vhal.cpm(app) == null) return "⚠️ เชื่อมต่อระบบรถไม่ได้ (รถหลับ?)";
                boolean ok = Vhal.setAc(app, on);   // ต้องผ่าน setAc เสมอ (คำสั่งของรถเป็นแบบสลับ — setAc อ่านก่อน)
                Log.i(TAG, "Telegram สั่ง A/C " + on + " → " + ok);
                return ok ? (on ? "❄️ เปิดแอร์แล้ว" : "✓ ปิดแอร์แล้ว") : "⚠️ รถไม่รับคำสั่งแอร์";
            });
            return r == null ? "⚠️ รถไม่ตอบ" : r;
        }
        if (cmd.equals("/temp")) {
            final float t;
            try { t = Math.max(16f, Math.min(32f, Math.round(Float.parseFloat(arg.replace("°", "").replace("c", "")) * 2f) / 2f)); }
            catch (Throwable e) { return "ใช้แบบนี้: /temp 24 (16–32)"; }
            String r = onVhal(() -> {
                if (Vhal.cpm(app) == null) return "⚠️ เชื่อมต่อระบบรถไม่ได้ (รถหลับ?)";
                boolean ok = Vhal.setFloat(app, Vhal.HVAC_TEMP, t, Vhal.TEMP_AREAS);
                Log.i(TAG, "Telegram ตั้งอุณหภูมิ " + t + " → " + ok);
                return ok ? String.format(Locale.US, "🌡 ตั้งอุณหภูมิ %.1f °C แล้ว", t) : "⚠️ รถไม่รับคำสั่งอุณหภูมิ";
            });
            return r == null ? "⚠️ รถไม่ตอบ" : r;
        }
        final int f;
        try { f = Math.max(1, Math.min(7, Integer.parseInt(arg))); }
        catch (Throwable e) { return "ใช้แบบนี้: /fan 3 (1–7)"; }
        String r = onVhal(() -> {
            if (Vhal.cpm(app) == null) return "⚠️ เชื่อมต่อระบบรถไม่ได้ (รถหลับ?)";
            boolean ok = Vhal.setInt(app, Vhal.HVAC_FAN, f, Vhal.HVAC_AREAS);
            Log.i(TAG, "Telegram ตั้งพัดลม " + f + " → " + ok);
            return ok ? "🌀 ตั้งพัดลมระดับ " + f + " แล้ว" : "⚠️ รถไม่รับคำสั่งพัดลม";
        });
        return r == null ? "⚠️ รถไม่ตอบ" : r;
    }

    private static final String[] GEARS = {null, "N", "R", null, "P", null, null, null, "D"};

    static String status(Context app) {
        StringBuilder b = new StringBuilder("🚗 สถานะรถ · ").append(Notify.time(System.currentTimeMillis())).append('\n');
        try {
            JSONObject j = new JSONObject(WebDash.liveJson(app));   // อ่านบนเธรด VHAL (WebDash รอผลด้วย latch)
            if (!j.optBoolean("car")) b.append("⚠️ เชื่อมต่อระบบรถไม่ได้\n");
            else {
                if (!j.isNull("soc")) b.append(String.format(Locale.US, "🔋 แบต %.0f%%", j.optDouble("soc")));
                if (!j.isNull("range")) b.append(String.format(Locale.US, " · วิ่งได้ ~%.0f km", j.optDouble("range")));
                b.append('\n');
                String cs = Notify.chargeStatus();
                if (cs != null) b.append("🔌 ").append(cs).append('\n');
                if (!j.isNull("gear")) {
                    int g = j.optInt("gear");
                    b.append("⚙️ เกียร์ ").append(g >= 0 && g < GEARS.length && GEARS[g] != null ? GEARS[g] : String.valueOf(g));
                    if (!j.isNull("speed")) b.append(String.format(Locale.US, " · %.0f km/h", j.optDouble("speed")));
                    b.append('\n');
                }
                b.append("❄️ แอร์ ").append(j.isNull("ac") ? "?" : j.optBoolean("ac") ? "เปิด" : "ปิด");
                if (!j.isNull("temp")) b.append(String.format(Locale.US, " · ตั้ง %.1f °C", j.optDouble("temp")));
                if (!j.isNull("fan")) b.append(" · พัดลม ").append(j.optInt("fan"));
                b.append('\n');
                String trip = j.optString("trip", "");
                if (!trip.isEmpty()) b.append("🛣 ").append(trip).append('\n');
            }
        } catch (Throwable t) { b.append("⚠️ อ่านค่ารถไม่ได้\n"); }
        Location loc = null;
        try { loc = NavHelper.location(app); } catch (Throwable ignored) {}
        if (loc != null) {
            long ageMin = (System.currentTimeMillis() - loc.getTime()) / 60000;
            b.append(String.format(Locale.US, "📍 https://maps.google.com/?q=%.6f,%.6f", loc.getLatitude(), loc.getLongitude()));
            if (ageMin >= 2) b.append(" (เมื่อ ").append(Notify.dur(ageMin)).append("ก่อน)");
        } else b.append("📍 ยังไม่รู้ตำแหน่งรถ");
        return b.toString();
    }

    static String charger(Context app) {
        Location loc = null;
        try { loc = NavHelper.location(app); } catch (Throwable ignored) {}
        String search = "https://www.google.com/maps/search/?api=1&query=" + TelegramBot.enc("สถานีชาร์จรถยนต์ไฟฟ้า");
        if (loc == null) return "📍 ยังไม่รู้ตำแหน่งรถ — ค้นใน Google Maps:\n" + search;
        List<NavHelper.Place> ps;
        try { ps = ChargerDb.nearest(app, loc.getLatitude(), loc.getLongitude(), 30, 3); } catch (Throwable t) { ps = null; }
        if (ps == null || ps.isEmpty())
            return "ไม่มีที่ชาร์จในฐานข้อมูลภายใน 30 km — ค้นใน Google Maps:\nhttps://www.google.com/maps/search/?api=1&query="
                    + TelegramBot.enc("สถานีชาร์จรถยนต์ไฟฟ้า") + String.format(Locale.US, "&center=%.5f,%.5f", loc.getLatitude(), loc.getLongitude());
        StringBuilder b = new StringBuilder("⚡ ที่ชาร์จใกล้รถ (OpenStreetMap)\n");
        int n = 1;
        for (NavHelper.Place p : ps) {
            b.append(String.format(Locale.US, "%d. %s — %.1f km\nhttps://www.google.com/maps/dir/?api=1&destination=%s\n", n++, p.name, p.distKm, p.ll()));
        }
        return b.append("(ส่งลิงก์ไปเปิดในมือถือ — รถไม่นำทางเอง)").toString();
    }
}
