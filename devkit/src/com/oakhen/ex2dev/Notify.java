package com.oakhen.ex2dev;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * แจ้งเตือนผ่าน Telegram (แบบแอป Tesla) — ฟีเจอร์อื่นเรียก Notify.send(ctx, "ข้อความ") ได้เลย (เช่น โหมดสุนัข/แคมป์)
 *  - send(): ไม่บล็อก · เข้าคิวแล้วส่งบนเธรด "ex2-tg-send" ของตัวเอง (HTTPS api.telegram.org) · ข้อความซ้ำใน 10 นาทีไม่ส่งซ้ำ
 *    · จำกัด 30 ข้อความ/ชม. · คิวเก็บใน Prefs สูงสุด 20 ข้อความ อายุ 24 ชม. (ออฟไลน์ → ลองใหม่แบบถอยเวลา 15 วิ → 5 นาที)
 *  - token + chat id อยู่ใน Prefs ของแอปในจอรถเท่านั้น (ใส่ผ่านหน้าเว็บที่จับคู่ PIN แล้ว) — ไม่อยู่ใน APK/repo ไม่ส่งกลับเต็ม ๆ
 *  - เหตุการณ์: ชาร์จ (อนุมานจากแบตเพิ่มตอนจอด P — ChargeDetect), แบตต่ำ (LowBattery), จบทริป (TripLog),
 *    Sentry-lite ประตู/ล็อก ตอนจอด [ทดลอง · ค่าเริ่มปิด · property ยังไม่ยืนยันบนรถ]
 *  - ตรวจค่ารถบนเธรด VHAL ทุก 60 วิ (10 วิเมื่อเปิด Sentry-lite) — ไม่ต่อเน็ตบนเธรด VHAL (แค่เข้าคิว)
 */
final class Notify {
    static final String TAG = "EX2Notify";
    // ---- Prefs ----
    static final String K_TOKEN = "tg_token", K_BOT = "tg_bot", K_CHAT = "tg_chat", K_CHAT_NAME = "tg_chat_name", K_OFFSET = "tg_offset",
            K_QUEUE = "tg_queue", K_LAST_SENT = "tg_last_sent", K_LAST_ERR = "tg_last_err";
    static final String K_REMOTE = "tg_remote", K_EV_CHARGE = "ntf_charge", K_EV_LOWBAT = "ntf_lowbat", K_EV_TRIP = "ntf_trip",
            K_EV_SENTRY = "ntf_sentry", K_EV_PET = "ntf_pet", K_TARGET = "ntf_charge_target", K_CHARGE_STATE = "ntf_charge_state";
    static final int DEF_TARGET = 80;
    static final int MAX_QUEUE = 20, MAX_PER_HOUR = 30;
    static final long DEDUPE_MS = 10 * 60000L, EXPIRE_MS = 24 * 3600000L, LATE_MS = 3 * 60000L;
    static final double TRIP_MIN_KM = 0.5;

    // ---- Sentry-lite [ทดลอง]: ชื่อ property จาก dumpsys car_service ของรถ (มีในรายการ) แต่ความหมายของค่ายังไม่ยืนยัน ----
    // DOOR_POS ของผู้ผลิต (int 0–1, area 1/4/0x10/0x40/ท้าย 0x20000000) · DOOR_LOCK ของผู้ผลิต (area 1/4/0x10/0x40)
    // docs/02: CentralEXAuto เคยอ่าน DOOR_POS ไม่ได้ (อาจต้องเป็นแอประบบ — เราเป็น uid system แล้ว)
    static final int DOOR_POS = 0x264020a9, DOOR_LOCK = 0x264020aa;
    static final int[] DOOR_AREAS = {1, 4, 0x10, 0x40, 0x20000000};
    static final String[] DOOR_NAMES = {"คนขับ", "ผู้โดยสารหน้า", "หลังซ้าย", "หลังขวา", "ท้ายรถ"};
    static final long SENTRY_ARM_MS = 2 * 60000L;

    private static Context sApp;
    private static boolean sStarted;
    private static Handler sSend;
    private static JSONArray sQueue;
    private static int sFails;
    private static final Map<String, Long> sRecent = new HashMap<String, Long>();
    private static final ArrayDeque<Long> sHour = new ArrayDeque<Long>();
    private static ChargeDetect sCharge;
    private static long sChargeAt;
    private static long sOffSince;
    private static Integer[] sDoorPrev, sLockPrev;
    private static volatile String sSentry = "ปิดอยู่";

    private Notify() {}

    // ================= ตั้งค่า =================

    static String token(Context c) { return Prefs.of(c).getString(K_TOKEN, null); }
    static long chatId(Context c) { return Prefs.of(c).getLong(K_CHAT, 0); }
    static String chatName(Context c) { return Prefs.of(c).getString(K_CHAT_NAME, null); }
    static String botName(Context c) { return Prefs.of(c).getString(K_BOT, null); }
    static boolean configured(Context c) { return TelegramBot.validToken(token(c)); }
    static boolean paired(Context c) { return configured(c) && chatId(c) != 0; }
    static String tokenHint(Context c) { return TelegramBot.mask(token(c)); }
    static int target(Context c) { return Prefs.of(c).getInt(K_TARGET, DEF_TARGET); }
    static long lastSent(Context c) { return Prefs.of(c).getLong(K_LAST_SENT, 0); }
    static String lastError(Context c) { return Prefs.of(c).getString(K_LAST_ERR, null); }

    /** สวิตช์รายเหตุการณ์ (ค่าเริ่ม: ชาร์จ/แบตต่ำ/จบทริป เปิด · Sentry-lite และคำสั่งจาก Telegram ปิด) */
    static boolean ev(Context c, String key) { return Prefs.get(c, key, defOf(key)); }
    static boolean defOf(String key) { return !(K_EV_SENTRY.equals(key) || K_REMOTE.equals(key)); }

    static void setEv(Context c, String key, boolean on) {
        Prefs.of(c).edit().putBoolean(key, on).apply();
        if (K_REMOTE.equals(key)) TelegramRemote.apply(c);
        if (K_EV_SENTRY.equals(key)) { synchronized (Notify.class) { sOffSince = 0; sDoorPrev = null; sLockPrev = null; } sSentry = on ? "รอค่าแรก" : "ปิดอยู่"; }
    }

    static void setTarget(Context c, int pct) { Prefs.of(c).edit().putInt(K_TARGET, Math.max(50, Math.min(100, pct))).apply(); }

    /** token ใหม่ = ล้าง chat/คิว/offset เดิม (บอทใหม่ = คนละห้องคุย) */
    static void saveBot(Context c, String token, String bot) {
        Prefs.of(c).edit().putString(K_TOKEN, token).putString(K_BOT, bot).remove(K_CHAT).remove(K_CHAT_NAME).remove(K_OFFSET)
                .remove(K_QUEUE).remove(K_LAST_ERR).apply();
        synchronized (Notify.class) { sQueue = null; }
        TelegramRemote.apply(c);
    }

    static void setChat(Context c, long id, String name) {
        Prefs.of(c).edit().putLong(K_CHAT, id).putString(K_CHAT_NAME, name).remove(K_LAST_ERR).apply();
        TelegramRemote.apply(c);
    }

    static void removeAll(Context c) {
        Prefs.of(c).edit().remove(K_TOKEN).remove(K_BOT).remove(K_CHAT).remove(K_CHAT_NAME).remove(K_OFFSET).remove(K_QUEUE)
                .remove(K_LAST_SENT).remove(K_LAST_ERR).apply();
        synchronized (Notify.class) { sQueue = null; }
        TelegramRemote.apply(c);
        Log.i(TAG, "ลบการตั้งค่า Telegram แล้ว");
    }

    // ================= เริ่มทำงาน (DevService) =================

    static synchronized void start(Context ctx) {
        if (sStarted) return;
        sStarted = true;
        sApp = ctx.getApplicationContext();
        Vhal.thread().postDelayed(MONITOR, 30000);
        kick(20000);   // คิวค้างจากรอบก่อน — รอเน็ตขึ้นก่อน
        TelegramRemote.apply(sApp);
    }

    // ================= ส่ง =================

    /** เข้าคิวส่งไปห้องคุยที่จับคู่ · ไม่บล็อก เรียกได้ทุกเธรด · false = ยังไม่ได้ตั้งค่า/ซ้ำ/เกินโควตา */
    static boolean send(Context ctx, String text) {
        if (ctx == null || text == null || text.trim().isEmpty()) return false;
        Context app = ctx.getApplicationContext();
        if (sApp == null) sApp = app;
        Alerts.add(app, text);   // ให้แอป iPhone ดึงไปแจ้งเตือนด้วย (ไม่ขึ้นกับ Telegram)
        if (!paired(app)) return false;
        long now = System.currentTimeMillis();
        synchronized (Notify.class) {
            for (Iterator<Map.Entry<String, Long>> it = sRecent.entrySet().iterator(); it.hasNext(); )
                if (now - it.next().getValue() > DEDUPE_MS) it.remove();
            if (sRecent.containsKey(text)) { Log.i(TAG, "ข้อความซ้ำ ไม่ส่ง: " + text); return false; }
            while (!sHour.isEmpty() && now - sHour.peekFirst() > 3600000L) sHour.pollFirst();
            if (sHour.size() >= MAX_PER_HOUR) { Log.w(TAG, "เกิน " + MAX_PER_HOUR + " ข้อความ/ชม. ไม่ส่ง: " + text); return false; }
            sHour.addLast(now);
            sRecent.put(text, now);
            try {
                JSONArray q = queue(app);
                q.put(new JSONObject().put("t", text).put("at", now));
                while (q.length() > MAX_QUEUE) q.remove(0);
                saveQueue(app);
            } catch (Throwable t) { Log.w(TAG, "queue", t); return false; }
        }
        kick(0);
        return true;
    }

    /** ส่งทันทีแบบรอผล (ข้อความทดสอบ / ตอบคำสั่ง) · null = สำเร็จ, ไม่งั้นข้อความ error ภาษาไทย · ห้ามเรียกบนเธรด main/VHAL */
    static String sendNow(Context ctx, String text) {
        Context app = ctx.getApplicationContext();
        if (!configured(app)) return "ยังไม่ได้ใส่ bot token";
        if (chatId(app) == 0) return "ยังไม่ได้จับคู่ chat (ส่ง /start ให้บอท แล้วกด “ตรวจหา chat”)";
        try {
            TelegramBot.sendMessage(token(app), chatId(app), text);
            Prefs.of(app).edit().putLong(K_LAST_SENT, System.currentTimeMillis()).remove(K_LAST_ERR).apply();
            return null;
        } catch (TelegramBot.TgError e) {
            String m = friendly(e);
            Prefs.of(app).edit().putString(K_LAST_ERR, m).apply();
            return m;
        } catch (Throwable e) {
            return "ต่อ Telegram ไม่ได้ (เน็ตรถ?) · " + e.getMessage();
        }
    }

    /** ส่งรูปไปห้องที่จับคู่ไว้ · null = สำเร็จ ไม่งั้นข้อความผิดพลาดภาษาไทย */
    static String sendPhotoNow(Context ctx, byte[] jpeg, String caption) {
        Context app = ctx.getApplicationContext();
        if (!configured(app)) return "ยังไม่ได้ใส่ bot token";
        if (chatId(app) == 0) return "ยังไม่ได้จับคู่ chat (ส่ง /start ให้บอท แล้วกด “ตรวจหา chat”)";
        try {
            TelegramBot.sendPhoto(token(app), chatId(app), jpeg, caption);
            Prefs.of(app).edit().putLong(K_LAST_SENT, System.currentTimeMillis()).remove(K_LAST_ERR).apply();
            return null;
        } catch (TelegramBot.TgError e) {
            return friendly(e);
        } catch (Throwable e) {
            return "ต่อ Telegram ไม่ได้ (เน็ตรถ?) · " + e.getMessage();
        }
    }

    static String friendly(TelegramBot.TgError e) {
        String d = String.valueOf(e.getMessage());
        if (e.code == 401 || e.code == 404) return "bot token ไม่ถูกต้องหรือถูกยกเลิก (สร้างใหม่ใน @BotFather)";
        if (e.code == 403) return "ส่งไม่ได้: ผู้ใช้บล็อกบอท หรือยังไม่ได้กด Start";
        if (e.code == 400 && d.contains("chat not found")) return "ไม่พบห้องคุย — ส่ง /start ให้บอทแล้วกด “ตรวจหา chat” ใหม่";
        if (e.code == 429) return "ส่งถี่เกินไป รอ " + e.retryAfter + " วิ";
        if (e.code == 409) return "บอทนี้มีโปรแกรมอื่นรับข้อความอยู่ (webhook/getUpdates)";
        return "Telegram: " + d;
    }

    static synchronized int queueSize(Context c) { return queue(c.getApplicationContext()).length(); }

    private static JSONArray queue(Context app) {
        if (sQueue == null) {
            try { sQueue = new JSONArray(Prefs.of(app).getString(K_QUEUE, "[]")); } catch (Throwable t) { sQueue = new JSONArray(); }
        }
        return sQueue;
    }

    private static void saveQueue(Context app) { Prefs.of(app).edit().putString(K_QUEUE, queue(app).toString()).apply(); }

    private static synchronized Handler sender() {
        if (sSend == null) {
            HandlerThread t = new HandlerThread("ex2-tg-send");
            t.start();
            sSend = new Handler(t.getLooper());
        }
        return sSend;
    }

    private static final Runnable DRAIN = new Runnable() { public void run() { try { drain(); } catch (Throwable t) { Log.w(TAG, "drain", t); } } };

    private static void kick(long delayMs) {
        Handler h = sender();
        h.removeCallbacks(DRAIN);
        h.postDelayed(DRAIN, delayMs);
    }

    /** ส่งหัวคิวทีละข้อความ (เธรด ex2-tg-send) */
    private static void drain() {
        Context app = sApp;
        if (app == null || !paired(app)) return;   // ยังไม่จับคู่ = เก็บคิวไว้
        long now = System.currentTimeMillis();
        JSONObject head;
        synchronized (Notify.class) {
            JSONArray q = queue(app);
            boolean changed = false;
            while (q.length() > 0 && now - q.optJSONObject(0).optLong("at") > EXPIRE_MS) { q.remove(0); changed = true; }
            if (changed) saveQueue(app);
            if (q.length() == 0) return;
            head = q.optJSONObject(0);
        }
        long at = head.optLong("at");
        String text = head.optString("t");
        if (now - at > LATE_MS) text += "\n(ส่งช้า · เกิดเมื่อ " + time(at) + ")";
        try {
            TelegramBot.sendMessage(token(app), chatId(app), text);
            removeHead(app, at);
            sFails = 0;
            Prefs.of(app).edit().putLong(K_LAST_SENT, System.currentTimeMillis()).remove(K_LAST_ERR).apply();
            Log.i(TAG, "ส่งแล้ว: " + head.optString("t"));
            kick(1100);   // Telegram: ≤ 1 ข้อความ/วิ ต่อห้อง
        } catch (TelegramBot.TgError e) {
            if (e.code == 429) { kick(Math.max(1, e.retryAfter) * 1000L); return; }
            if (e.code >= 500) { backoff(app, "Telegram ขัดข้อง " + e.code); return; }
            removeHead(app, at);   // 4xx = ส่งซ้ำก็ไม่ผ่าน → ทิ้ง
            Prefs.of(app).edit().putString(K_LAST_ERR, friendly(e)).apply();
            Log.w(TAG, "ทิ้งข้อความ: " + friendly(e));
            kick(1100);
        } catch (Throwable e) {
            backoff(app, "ส่งไม่ได้ (ออฟไลน์?) จะลองใหม่ · " + e.getMessage());
        }
    }

    private static void backoff(Context app, String why) {
        sFails++;
        long d = Math.min(5 * 60000L, 15000L << Math.min(sFails - 1, 5));
        Prefs.of(app).edit().putString(K_LAST_ERR, why).apply();
        Log.w(TAG, why + " · อีก " + d / 1000 + " วิ");
        kick(d);
    }

    private static synchronized void removeHead(Context app, long at) {
        JSONArray q = queue(app);
        if (q.length() > 0 && q.optJSONObject(0).optLong("at") == at) { q.remove(0); saveQueue(app); }
    }

    static String time(long ms) { return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(ms)); }

    // ================= เหตุการณ์ =================

    /** TripLog.tick (เธรด VHAL) → สรุปทริปที่จบ */
    static void onTrip(Context app, TripState.Trip t) {
        if (!paired(app) || !ev(app, K_EV_TRIP) || t.km < TRIP_MIN_KM) return;
        double cap = TripLog.capacity(app), price = TripLog.price(app);
        long min = Math.max(0, (t.end - t.start) / 60000);
        StringBuilder b = new StringBuilder(String.format(Locale.US, "🏁 จบทริป %.1f km · %s", t.km, dur(min)));
        double kwh = TripState.kwh(t, cap);
        if (t.socStart >= 0 && t.socEnd >= 0) {
            b.append(String.format(Locale.US, "\nแบต %.0f%% → %.0f%%", t.socStart, t.socEnd));
            if (kwh > 0) b.append(String.format(Locale.US, " · ใช้ ~%.1f kWh ≈ ฿%.0f", kwh, TripState.cost(t, cap, price)));
            if (kwh > 0.2) b.append(String.format(Locale.US, " · %.1f km/kWh", t.km / kwh));
        }
        if (t.movingMs > 0) b.append(String.format(Locale.US, "\nเฉลี่ย %.0f km/h · สูงสุด %.0f km/h", t.avgKmh(), t.maxKmh));
        b.append("\n").append(time(t.start)).append("–").append(time(t.end));
        send(app, b.toString());
    }

    /** LowBattery.check (เธรด VHAL) ตอนแบตลงต่ำกว่าเกณฑ์ครั้งแรก */
    static void lowBattery(Context app, double soc, int threshold) {
        if (!paired(app) || !ev(app, K_EV_LOWBAT)) return;
        Double range = num(app, WebDash.RANGE);
        send(app, String.format(Locale.US, "🪫 แบตเหลือ %.0f%% (ต่ำกว่าเกณฑ์ %d%%)%s\nพิมพ์ /charger หาที่ชาร์จใกล้สุด", soc, threshold,
                range != null && range > 0 ? String.format(Locale.US, " · วิ่งได้อีก ~%.0f km", range) : ""));
    }

    /** แจ้งเหตุของโหมดสัตว์เลี้ยง (PetMode) · เคารพสวิตช์ K_EV_PET (ค่าเริ่มเปิด) + ต้องจับคู่ Telegram แล้ว · ไม่บล็อก */
    static void petAlert(Context app, String text) {
        if (!paired(app) || !ev(app, K_EV_PET)) return;
        send(app, text);
    }

    static String dur(long min) { return min >= 60 ? (min / 60) + " ชม. " + (min % 60) + " นาที" : min + " นาที"; }

    /** float ก่อน ไม่ได้ค่อย int (แบต 0x2140a6ed บนรถเป็น int ×10 — dumpsys เห็น 630) · เรียกบนเธรด VHAL */
    static Double num(Context app, int prop) {
        Float f = Vhal.getFloat(app, prop, TripLog.GLOBAL);
        if (f != null) return (double) f;
        Integer i = Vhal.getInt(app, prop, TripLog.GLOBAL);
        return i == null ? null : (double) i;
    }

    static Double soc(Context app) {
        return TripLog.socPct(app);
    }

    // ---------- ตรวจค่ารถเป็นระยะ (เธรด VHAL) ----------

    private static final Runnable MONITOR = new Runnable() {
        public void run() {
            long next = 60000;
            try { next = monitor(sApp); } catch (Throwable t) { Log.w(TAG, "monitor", t); }
            Vhal.thread().postDelayed(this, next);
        }
    };

    private static long monitor(Context app) {
        if (app == null || !paired(app)) return 60000;
        boolean chargeOn = ev(app, K_EV_CHARGE), sentryOn = ev(app, K_EV_SENTRY);
        if (!chargeOn && !sentryOn) return 60000;
        if (Vhal.cpm(app) == null) return 60000;
        Integer gear = Vhal.getInt(app, TripLog.GEAR, TripLog.GLOBAL);
        long now = System.currentTimeMillis();
        if (chargeOn && now - sChargeAt >= 55000) { sChargeAt = now; charge(app, now, soc(app), gear); }
        if (sentryOn) sentry(app, now, gear);
        return sentryOn ? 10000 : 60000;
    }

    /** สถานะชาร์จสำหรับ /status และหน้าตั้งค่า (null = ไม่ได้ชาร์จ/ไม่รู้) */
    static String chargeStatus() {
        ChargeDetect d = sCharge;
        if (d == null || !d.charging) return null;
        return String.format(Locale.US, "กำลังชาร์จ (ประเมิน) · เริ่มที่ %.0f%%", d.startSoc);
    }

    static String sentryStatus(Context c) { return ev(c, K_EV_SENTRY) ? sSentry : "ปิดอยู่"; }

    private static String sChargeKey;

    private static void charge(Context app, long now, Double soc, Integer gear) {
        if (sCharge == null) sCharge = ChargeDetect.load(Prefs.of(app).getString(K_CHARGE_STATE, ""));
        int target = target(app);
        int ev = sCharge.onSample(now, soc, gear, target);
        // lastAt, lastSoc (2 ฟิลด์ท้ายของ save()) เปลี่ยนทุกนาที → เขียน prefs เฉพาะเมื่อฟิลด์อื่นเปลี่ยน (เดิม rewrite XML ทั้งก้อนทุกนาที)
        String cs = sCharge.save();
        int cut = cs.lastIndexOf(',');
        cut = cut < 0 ? -1 : cs.lastIndexOf(',', cut - 1);
        String ck = cut < 0 ? cs : cs.substring(0, cut);
        if (ev != ChargeDetect.NONE || !ck.equals(sChargeKey)) {
            Prefs.of(app).edit().putString(K_CHARGE_STATE, cs).apply();
            sChargeKey = ck;
        }
        if (ev == ChargeDetect.NONE || soc == null) return;
        Log.i(TAG, "ชาร์จ: เหตุการณ์ " + ev + " แบต " + soc);
        double cap = TripLog.capacity(app);
        if (ev == ChargeDetect.STARTED) {
            send(app, String.format(Locale.US, "🔌 ตรวจพบการชาร์จ · แบต %.0f%% → %.0f%%%s\n(ประเมินจากแบตที่เพิ่มขึ้นตอนจอด P)",
                    sCharge.startSoc, soc, target < 100 ? " · เป้า " + target + "%" : ""));
        } else if (ev == ChargeDetect.SLEPT) {
            String t = sCharge.sleptTo >= 99.5 ? " · เต็มแล้ว" : target < 100 && sCharge.sleptTo >= target ? " · ถึงเป้า " + target + "%" : "";
            send(app, String.format(Locale.US, "🔌 ชาร์จระหว่างจอหลับ %.0f%% → %.0f%% (+%.0f%% · ~%.1f kWh)%s\n(ประเมินจากแบตที่เพิ่มขึ้น ตอนจอหลับไม่มีตัวอย่าง)",
                    sCharge.sleptFrom, sCharge.sleptTo, sCharge.sleptTo - sCharge.sleptFrom, (sCharge.sleptTo - sCharge.sleptFrom) / 100.0 * cap, t));
        } else if (ev == ChargeDetect.TARGET) {
            Double range = num(app, WebDash.RANGE);
            send(app, String.format(Locale.US, "🔋 ชาร์จถึงเป้า %d%% แล้ว (ตอนนี้ %.0f%%)%s", target, soc,
                    range != null && range > 0 ? String.format(Locale.US, " · วิ่งได้ ~%.0f km", range) : ""));
        } else if (ev == ChargeDetect.FINISHED) {
            double added = Math.max(0, soc - sCharge.startSoc);
            String head = soc >= 99 ? String.format(Locale.US, "✅ ชาร์จเต็มแล้ว (%.0f%%)", soc)
                    : String.format(Locale.US, "⏹ หยุดชาร์จแล้วที่ %.0f%% (แบตไม่เพิ่มมา 30 นาที)", soc);
            send(app, head + String.format(Locale.US, "\nรอบนี้ %.0f%% → %.0f%% · ได้ ~%.1f kWh", sCharge.startSoc, soc, added / 100.0 * cap));
        }
    }

    /** Sentry-lite [ทดลอง]: จอด P + จอดับ ≥ 2 นาที → แจ้งเมื่อประตูถูกเปิด / ถูกปลดล็อก */
    private static void sentry(Context app, long now, Integer gear) {
        boolean screenOn = true;
        try { screenOn = ((PowerManager) app.getSystemService(Context.POWER_SERVICE)).isInteractive(); } catch (Throwable ignored) {}
        boolean parked = gear == null || gear == TripState.GEAR_P;
        if (!parked || screenOn) {
            synchronized (Notify.class) { sOffSince = 0; sDoorPrev = null; sLockPrev = null; }
            sSentry = "พัก (รถเปิดอยู่/ไม่ได้จอด)";
            return;
        }
        Integer[] door = new Integer[DOOR_AREAS.length], lock = new Integer[4];
        boolean any = false;
        for (int i = 0; i < DOOR_AREAS.length; i++) { door[i] = Vhal.getInt(app, DOOR_POS, DOOR_AREAS[i]); any |= door[i] != null; }
        for (int i = 0; i < lock.length; i++) { lock[i] = Vhal.getInt(app, DOOR_LOCK, DOOR_AREAS[i]); any |= lock[i] != null; }
        if (!any) { sSentry = "อ่านค่าประตู/ล็อกไม่ได้ (รถไม่รองรับหรือหลับ)"; return; }
        StringBuilder opened = new StringBuilder(), unlocked = new StringBuilder();
        boolean armed;
        synchronized (Notify.class) {
            if (sOffSince == 0) sOffSince = now;
            armed = now - sOffSince >= SENTRY_ARM_MS;
            if (armed && sDoorPrev != null)
                for (int i = 0; i < door.length; i++)
                    if (sDoorPrev[i] != null && sDoorPrev[i] == 0 && door[i] != null && door[i] != 0) opened.append(opened.length() > 0 ? ", " : "").append(DOOR_NAMES[i]);
            if (armed && sLockPrev != null)
                for (int i = 0; i < lock.length; i++)
                    if (sLockPrev[i] != null && sLockPrev[i] != 0 && lock[i] != null && lock[i] == 0) unlocked.append(unlocked.length() > 0 ? ", " : "").append(DOOR_NAMES[i]);
            sDoorPrev = door; sLockPrev = lock;
        }
        sSentry = armed ? "เฝ้าอยู่" : "จะเริ่มเฝ้าใน " + Math.max(1, (SENTRY_ARM_MS - (now - sOffSince)) / 60000 + 1) + " นาที";
        if (opened.length() > 0) send(app, "🚨 [ทดลอง] ประตู" + opened + " ถูกเปิดขณะจอด · " + time(now));
        if (unlocked.length() > 0) send(app, "🔓 [ทดลอง] ประตู" + unlocked + " ถูกปลดล็อกขณะจอด · " + time(now));
    }
}
