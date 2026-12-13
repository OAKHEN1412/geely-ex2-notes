package com.oakhen.ex2dev;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * แอร์ล่วงหน้า (pre-cool) + โหมดสัตว์เลี้ยง (Dog) + โหมดแคมป์ (Camp) — แบบ Tesla
 *  - PRECOOL: เปิดแอร์ N นาทีแล้วปิด (ปิดเฉพาะตอนยังอยู่เกียร์ P · ออกรถไปแล้ว = ปล่อยแอร์ไว้) · ผู้ใช้ปิดแอร์เอง = จบ
 *  - DOG / CAMP: เปิดได้เฉพาะเกียร์ P · คอยดูทุก 5 วิ: แอร์ดับ → เปิดใหม่ผ่าน Vhal.setAc (อ่านก่อนสั่ง เพราะ A/C ของรถนี้เป็นแบบสลับ)
 *    หยุดเองเมื่อแบต < เกณฑ์ (ปิดแอร์ด้วย) หรือเกียร์ออกจาก P (ไม่ปิดแอร์ — คนกำลังขับ) · จอติดตลอดด้วย overlay (ClimateOverlay)
 *  - ไม่สั่งอะไรนอกจากแอร์ (A/C, อุณหภูมิ, พัดลม) · งาน VHAL ทั้งหมดรันบน Vhal.thread()
 *  - ⚠️ จอรถหลับตอนดับรถ → ทุกอย่างในนี้ทำงานได้เฉพาะตอนจอตื่น (ไม่มี property สถานะกุญแจ/ACC ที่ยืนยันแล้วใน docs)
 *    ⚠️ ยังไม่ยืนยันบนรถ: แอร์ทำงานจากแบตใหญ่ตอนจอด P โดยไม่ READY ได้ไหม
 */
final class ClimateKeeper {
    static final String TAG = "EX2Climate";
    static final int MODE_NONE = 0, MODE_PRECOOL = 1, MODE_DOG = 2, MODE_CAMP = 3;
    static final String[] MODE_KEYS = {"none", "precool", "dog", "camp"};
    static final String[] MODE_NAMES = {"ไม่ได้ใช้งาน", "แอร์ล่วงหน้า", "โหมดสัตว์เลี้ยง", "โหมดแคมป์"};

    static final String K_STATE = "clim_state", K_PARK_TEMP = "clim_park_temp", K_PRE_TEMP = "clim_pre_temp",
            K_PRE_MIN = "clim_pre_min", K_MIN_SOC = "clim_min_soc";
    static final float DEF_TEMP = 24f;
    static final int DEF_PRE_MIN = 10, DEF_MIN_SOC = 20, MAX_PRE_MIN = 60;
    static final int GEAR_P = 4;
    static final long TICK_MS = 5000, AC_RETRY_MS = 20000, RESUME_WINDOW_MS = 3 * 60 * 1000;

    /** ผู้ฟังเหตุการณ์ (เช่น ส่งแจ้งเตือน Telegram) — ถูกเรียกบนเธรด VHAL: ห้ามบล็อก/ต่อเน็ตตรง ๆ ให้ post ไปเธรดของตัวเอง */
    interface Listener { void onEvent(String msg); }
    private static volatile Listener sListener;
    static void setListener(Listener l) { sListener = l; }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Context sApp;

    // สถานะรอบปัจจุบัน — เขียนบนเธรด VHAL เท่านั้น, อ่านได้ทุกเธรด
    private static volatile int sMode;
    private static volatile float sTarget = DEF_TEMP;
    private static volatile int sFan;                 // 0 = ไม่ยุ่งพัดลม
    private static volatile long sStartAt, sEndAt;    // sEndAt 0 = ไม่มีกำหนด (dog/camp)
    private static volatile String sWhy = "";
    private static volatile Boolean sAc;
    private static volatile Float sTemp;
    private static volatile Double sSoc;
    private static volatile Integer sGear;
    private static volatile String sLastEvent = "";
    private static long sLastAcTry;
    private static int sAcFails;
    private static int sLowSocTicks, sBlindTicks;     // แบตต่ำติดกัน / อ่านสถานะแอร์ไม่ได้ติดกัน (กันค่าหลอกครั้งเดียว)
    private static long sLastTickEl;                  // elapsedRealtime ของ tick ล่าสุด — ห่างมาก = จอเพิ่งตื่นจากหลับ
    private static boolean sSawAcOn, sTicking, sAcBefore;   // sAcBefore = แอร์เปิดอยู่ก่อนเริ่ม (ครบเวลาแล้วไม่ปิดให้)

    private ClimateKeeper() {}

    // ================= ค่าตั้ง =================

    static float parkTemp(Context c) { return Prefs.of(c).getFloat(K_PARK_TEMP, DEF_TEMP); }
    static float preTemp(Context c) { return Prefs.of(c).getFloat(K_PRE_TEMP, DEF_TEMP); }
    static int preMinutes(Context c) { return Prefs.of(c).getInt(K_PRE_MIN, DEF_PRE_MIN); }
    static int minSoc(Context c) { return Prefs.of(c).getInt(K_MIN_SOC, DEF_MIN_SOC); }
    static float clampTemp(float t) { return Math.max(16f, Math.min(32f, Math.round(t * 2f) / 2f)); }
    static int mode() { return sMode; }
    static float target() { return sTarget; }

    // ================= สั่งงาน (เรียกจากเธรดไหนก็ได้) =================

    /** เริ่มเฉย ๆ แล้วโชว์ผลเป็นฟองข้อความบนจอ (ใช้จากหน้า UI / overlay) */
    static void startAsync(Context ctx, final int mode, final float temp, final int fan, final int minutes, final String why) {
        final Context app = ctx.getApplicationContext();
        Vhal.thread().post(() -> VoiceCmd.show(app, start(app, mode, temp, fan, minutes, why), 5000));
    }

    static void stopAsync(Context ctx, final String why) {
        final Context app = ctx.getApplicationContext();
        Vhal.thread().post(() -> VoiceCmd.show(app, stop(app, why, false), 5000));
    }

    /** ปรับอุณหภูมิเป้าหมายของรอบที่ทำงานอยู่ (+/- จาก overlay) */
    static void nudgeAsync(Context ctx, final float delta) {
        final Context app = ctx.getApplicationContext();
        Vhal.thread().post(() -> {
            if (sMode == MODE_NONE) return;
            sTarget = clampTemp(sTarget + delta);
            Vhal.setFloat(app, Vhal.HVAC_TEMP, sTarget, Vhal.TEMP_AREAS);
            if (sMode == MODE_DOG || sMode == MODE_CAMP) Prefs.of(app).edit().putFloat(K_PARK_TEMP, sTarget).apply();
            persist(app);
            pushOverlay(app);
        });
    }

    /** รันบนเธรด VHAL แล้วรอผล (สูงสุด 5 วิ) — ห้ามเรียกจาก main (ใช้กับ request ของเว็บ) */
    static <T> T onVhal(final Callable<T> job) {
        if (Looper.myLooper() == Vhal.thread().getLooper()) {
            try { return job.call(); } catch (Throwable t) { Log.w(TAG, "job", t); return null; }
        }
        final Object[] res = new Object[1];
        final CountDownLatch l = new CountDownLatch(1);
        Vhal.thread().post(() -> {
            try { res[0] = job.call(); } catch (Throwable t) { Log.w(TAG, "job", t); } finally { l.countDown(); }
        });
        try { l.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        @SuppressWarnings("unchecked") T r = (T) res[0];
        return r;
    }

    /** คำสั่งเสียง kind "climate" (VoiceParse) · เรียกบนเธรด VHAL จาก VoiceCmd.exec */
    static String voice(Context app, VoiceParse.Cmd c) {
        if (c.value == 1) return c.on ? PetMode.startNow(app) : PetMode.stopNow(app, "สั่งด้วยเสียง");   // โหมดสัตว์เลี้ยง → ผ่าน PetMode (preset + หน้าจอเต็ม)
        if (!c.on) return stop(app, "สั่งด้วยเสียง", false);
        int mode = c.value == 1 ? MODE_DOG : c.value == 2 ? MODE_CAMP : MODE_PRECOOL;
        int min = c.temp >= 1 ? Math.round(c.temp) : preMinutes(app);
        return start(app, mode, mode == MODE_PRECOOL ? preTemp(app) : parkTemp(app), 0, min, "สั่งด้วยเสียง");
    }

    // ================= ตัวจริง (เธรด VHAL) =================

    /** เริ่มโหมด · คืนข้อความผล ✓/⚠️ · minutes ใช้กับ PRECOOL เท่านั้น · fan 0 = ไม่ยุ่ง */
    static String start(Context ctx, int mode, float temp, int fan, int minutes, String why) {
        Context app = ctx.getApplicationContext();
        sApp = app;
        if (mode != MODE_PRECOOL && mode != MODE_DOG && mode != MODE_CAMP) return "⚠️ ไม่รู้จักโหมด";
        if (Vhal.cpm(app) == null) return "⚠️ เชื่อมต่อระบบรถไม่ได้ (รถดับอยู่?)";
        temp = clampTemp(temp);
        Integer gear = readGear(app);
        Double soc = readSoc(app);
        int min = minSoc(app);
        if (mode == MODE_DOG || mode == MODE_CAMP) {
            if (gear == null) return "⚠️ อ่านเกียร์ไม่ได้ — " + MODE_NAMES[mode] + "เปิดได้เฉพาะเกียร์ P";
            if (gear != GEAR_P) return "⚠️ เข้าเกียร์ P ก่อน แล้วค่อยเปิด" + MODE_NAMES[mode];
        }
        if (soc != null && soc < min) return String.format(Locale.US, "⚠️ แบตเหลือ %.0f%% ต่ำกว่าเกณฑ์ %d%% — ไม่เปิดแอร์ค้างไว้", soc, min);
        if (mode == MODE_PRECOOL && (sMode == MODE_DOG || sMode == MODE_CAMP))
            return "⚠️ กำลังใช้" + MODE_NAMES[sMode] + "อยู่ — ไม่เริ่มแอร์ล่วงหน้าซ้อน";
        if (mode == MODE_PRECOOL) minutes = Math.max(1, Math.min(MAX_PRE_MIN, minutes));

        boolean wasPre = sMode == MODE_PRECOOL;   // เริ่ม precool ซ้อน → คงค่าเดิม (ไม่งั้นแอร์ที่เราเปิดเองจะถูกนับว่า "เปิดอยู่ก่อน")
        if (!wasPre) sAcBefore = Boolean.TRUE.equals(Vhal.getBool(app, Vhal.HVAC_AC_ON, Vhal.HVAC_AREAS));
        boolean ok = Vhal.setAc(app, true);
        Vhal.setFloat(app, Vhal.HVAC_TEMP, temp, Vhal.TEMP_AREAS);
        if (fan >= 1 && fan <= 7) Vhal.setInt(app, Vhal.HVAC_FAN, fan, Vhal.HVAC_AREAS);

        long now = System.currentTimeMillis();
        sMode = mode; sTarget = temp; sFan = fan; sStartAt = now;
        sEndAt = mode == MODE_PRECOOL ? now + minutes * 60000L : 0;
        sWhy = why == null ? "" : why;
        sLastAcTry = now; sAcFails = 0; sSawAcOn = false; sLowSocTicks = 0; sBlindTicks = 0;
        sLastTickEl = android.os.SystemClock.elapsedRealtime();
        sGear = gear; sSoc = soc;
        persist(app);
        ensureTicking(app);
        pushOverlay(app);
        String msg = mode == MODE_PRECOOL
                ? String.format(Locale.US, "❄️ เปิดแอร์ล่วงหน้า %s° %d นาที%s", fmtT(temp), minutes, sWhy.isEmpty() ? "" : " (" + sWhy + ")")
                : (mode == MODE_DOG ? "🐶 เริ่มโหมดสัตว์เลี้ยง " : "⛺ เริ่มโหมดแคมป์ ") + fmtT(temp) + "°";
        event(app, msg, false);
        if (mode == MODE_DOG) PetMode.onStarted(app, temp, soc);
        return ok ? "✓ " + msg.substring(msg.indexOf(' ') + 1) : "⚠️ สั่งเปิดแอร์ไม่สำเร็จ — รถพร้อม (READY) อยู่ไหม?";
    }

    /** หยุดโหมดตามที่ผู้ใช้สั่ง (ไม่ปิดแอร์) */
    static String stop(Context ctx, String why, boolean acOff) { return stop(ctx, why, acOff, false); }

    /** หยุดโหมด · acOff = ปิดแอร์ด้วย (ปิดเฉพาะตอนยังอยู่ P) · alert = หยุดอัตโนมัติที่ผู้ใช้ควรรู้ (แบตต่ำ/เกียร์) */
    private static String stop(Context ctx, String why, boolean acOff, boolean alert) {
        Context app = ctx.getApplicationContext();
        int was = sMode;
        if (was == MODE_NONE) { hideOverlay(); return "ไม่มีโหมดที่ทำงานอยู่"; }
        boolean offDone = false;
        if (acOff) {
            Integer g = readGear(app);
            if (g == null || g == GEAR_P) offDone = Vhal.setAc(app, false);
        }
        Boolean acNow = offDone ? Boolean.FALSE : Vhal.getBool(app, Vhal.HVAC_AC_ON, Vhal.HVAC_AREAS);
        sMode = MODE_NONE; sEndAt = 0;
        Prefs.of(app).edit().remove(K_STATE).apply();
        hideOverlay();
        String msg = "หยุด" + MODE_NAMES[was] + (why == null || why.isEmpty() ? "" : " · " + why)
                + (offDone ? " · ปิดแอร์แล้ว" : Boolean.TRUE.equals(acNow) ? " · แอร์ยังเปิดอยู่" : "");
        event(app, (alert ? "⚠️ " : "✓ ") + msg, alert);
        if (was == MODE_DOG) PetMode.onStopped(app, why);
        return "✓ " + msg;
    }

    private static void ensureTicking(final Context app) {
        if (sTicking) return;
        sTicking = true;
        Vhal.thread().postDelayed(new Runnable() {
            public void run() {
                if (sMode == MODE_NONE) { sTicking = false; return; }
                try { tick(app); } catch (Throwable t) { Log.w(TAG, "tick", t); }
                if (sMode == MODE_NONE) { sTicking = false; return; }
                Vhal.thread().postDelayed(this, TICK_MS);
            }
        }, TICK_MS);
    }

    private static void tick(Context app) {
        long el = android.os.SystemClock.elapsedRealtime();
        long gap = el - sLastTickEl;
        sLastTickEl = el;
        if (gap > 60000) {   // จอหลับไปนาน (ดับรถ) แล้วเพิ่งตื่น — รอบเดิมหมดความหมาย: จบเงียบ ๆ ไม่แตะแอร์
            Log.i(TAG, "tick ห่าง " + gap / 1000 + " วิ (จอหลับ) → จบ" + MODE_NAMES[sMode] + " โดยไม่แตะแอร์");
            stop(app, "จอหลับไประหว่างทำงาน", false, false);
            return;
        }
        boolean park0 = sMode == MODE_DOG || sMode == MODE_CAMP;
        if (Vhal.cpm(app) == null) { blind(app, park0); return; }
        long now = System.currentTimeMillis();
        Integer gear = readGear(app);
        Double soc = readSoc(app);
        Boolean ac = Vhal.getBool(app, Vhal.HVAC_AC_ON, Vhal.HVAC_AREAS);
        Float temp = Vhal.getFloat(app, Vhal.HVAC_TEMP, Vhal.TEMP_AREAS);
        sGear = gear; sSoc = soc; sAc = ac; sTemp = temp;
        int min = minSoc(app);
        boolean park = sMode == MODE_DOG || sMode == MODE_CAMP;
        if (sMode == MODE_DOG) PetMode.onTick(app, sTarget, soc, ac, sAcFails >= 2 && Boolean.FALSE.equals(ac), now);   // แจ้ง Telegram (เธรด VHAL เดิม ไม่เพิ่ม poll)

        if (park && gear != null && gear != GEAR_P) { stop(app, "เกียร์ออกจาก P", false, true); return; }
        sLowSocTicks = (soc != null && soc < min) ? sLowSocTicks + 1 : 0;   // ต้องต่ำติดกัน 2 รอบ (กันค่าหลอกครั้งเดียว)
        if (sLowSocTicks >= 2) { stop(app, String.format(Locale.US, "แบตเหลือ %.0f%% ต่ำกว่า %d%%", soc, min), true, true); return; }
        if (ac == null) blind(app, park); else sBlindTicks = 0;
        if (sMode == MODE_PRECOOL) {
            if (now >= sEndAt) { stop(app, "ครบเวลา", !sAcBefore, false); return; }
            if (ac != null && !ac && sSawAcOn) { stop(app, "ปิดแอร์เองที่รถ", false, false); return; }
        }
        // ผู้ใช้ปรับอุณหภูมิที่ปุ่มรถ → ยึดค่าใหม่เป็นเป้าหมาย (ไม่สู้กับคนในรถ)
        if (temp != null && Math.abs(temp - sTarget) >= 0.5f && Boolean.TRUE.equals(ac)) sTarget = clampTemp(temp);

        if (Boolean.TRUE.equals(ac)) { sSawAcOn = true; sAcFails = 0; }
        else if (ac != null && park && now - sLastAcTry >= AC_RETRY_MS) {
            // แอร์ดับ (รถตัดเอง/มีคนกด) → เปิดใหม่ · setAc อ่านก่อนสั่งเสมอ ไม่ยิงสลับมั่ว
            sLastAcTry = now;
            sAcFails++;
            Log.i(TAG, "แอร์ดับระหว่าง" + MODE_NAMES[sMode] + " → เปิดใหม่ ครั้งที่ " + sAcFails);
            Vhal.setAc(app, true);
            Vhal.setFloat(app, Vhal.HVAC_TEMP, sTarget, Vhal.TEMP_AREAS);
            if (sFan >= 1 && sFan <= 7) Vhal.setInt(app, Vhal.HVAC_FAN, sFan, Vhal.HVAC_AREAS);
            if (sAcFails == 3) event(app, "⚠️ " + MODE_NAMES[sMode] + ": แอร์ดับ และเปิดใหม่ 3 ครั้งไม่ติด — กลับไปดูรถด่วน", true);
        }
        persist(app);
        pushOverlay(app);
    }

    /** เกียร์จากรถ · 0 = ยังไม่มีค่า → null (getIntProperty คืน 0 ตอนไม่มีค่า) */
    private static Integer readGear(Context app) {
        Integer g = Vhal.getInt(app, TripLog.GEAR, TripLog.GLOBAL);
        return g == null || g == 0 ? null : g;
    }

    /** อ่านสถานะแอร์ไม่ได้ติดกัน 3 รอบ (~15 วิ) ระหว่างโหมดจอด → เตือนด่วน (ไม่รู้ว่าแอร์ยังเปิดอยู่ไหม) */
    private static void blind(Context app, boolean park) {
        sAc = null;
        if (++sBlindTicks == 3 && park)
            event(app, "⚠️ " + MODE_NAMES[sMode] + ": อ่านสถานะแอร์จากรถไม่ได้ — ไม่แน่ใจว่าแอร์ยังเปิดอยู่ กลับไปดูรถ", true);
        pushOverlay(app);
    }

    /** เรียกจากตัวเฝ้าเกียร์ของ overlay (เร็ว 250ms) เมื่อเกียร์ออกจาก P — ไปจบบนเธรด VHAL */
    static void onGearLeftPark(final Context app) {
        Vhal.thread().post(new Runnable() {
            public void run() {
                if (sMode == MODE_DOG || sMode == MODE_CAMP) stop(app, "เกียร์ออกจาก P", false, true);
            }
        });
    }

    private static Double readSoc(Context app) {
        return TripLog.socPct(app);
    }

    // ================= เหตุการณ์ / สถานะ =================

    /**
     * จุดรวมเหตุการณ์ทั้งหมดของแอร์/โหมดจอด (เริ่ม/หยุด/หยุดอัตโนมัติ/แอร์ดับ) — ผู้เรียกอื่นใช้ส่งข้อความเข้าระบบเดียวกันได้
     * โชว์ฟองข้อความบนจอ + log + ส่งต่อ Listener
     */
    static void onEvent(String msg) {
        Context app = sApp;
        if (app != null) event(app, msg, false);
        else Log.i(TAG, msg);
    }

    private static void event(Context app, String msg, boolean urgent) {
        Log.i(TAG, msg);
        sLastEvent = new java.text.SimpleDateFormat("HH:mm", Locale.US).format(new java.util.Date()) + " " + msg;
        VoiceCmd.show(app, msg, urgent ? 0 : 8000);
        // TODO(notify): ส่งแจ้งเตือนเข้ามือถือ (Telegram) ตรงนี้ — อีกทีมกำลังทำ · ห้ามต่อเน็ตบนเธรดนี้ (เธรด VHAL)
        Listener l = sListener;
        if (l != null) { try { l.onEvent(msg); } catch (Throwable t) { Log.w(TAG, "listener", t); } }
    }

    /** สรุปสั้นภาษาไทย เช่น "โหมดสัตว์เลี้ยง · แอร์เปิด 24° · แบต 63% · 12 นาที" */
    static String status() {
        int m = sMode;
        if (m == MODE_NONE) return MODE_NAMES[0];
        StringBuilder b = new StringBuilder(MODE_NAMES[m]);
        Boolean ac = sAc;
        b.append(" · แอร์").append(ac == null ? "?" : ac ? "เปิด" : "ดับ").append(' ').append(fmtT(sTarget)).append('°');
        Double soc = sSoc;
        if (soc != null) b.append(String.format(Locale.US, " · แบต %.0f%%", soc));
        long now = System.currentTimeMillis();
        if (m == MODE_PRECOOL) b.append(" · เหลือ ").append(Math.max(0, (sEndAt - now + 59999) / 60000)).append(" นาที");
        else b.append(" · ").append((now - sStartAt) / 60000).append(" นาที");
        return b.toString();
    }

    static JSONObject statusJson() {
        JSONObject j = new JSONObject();
        try {
            int m = sMode;
            long now = System.currentTimeMillis();
            j.put("mode", MODE_KEYS[m]).put("text", status()).put("target", (double) sTarget).put("why", sWhy)
             .put("startAt", m == MODE_NONE ? 0 : sStartAt).put("endAt", m == MODE_PRECOOL ? sEndAt : 0)
             .put("remainSec", m == MODE_PRECOOL ? Math.max(0, (sEndAt - now) / 1000) : 0)
             .put("ac", sAc == null ? JSONObject.NULL : sAc).put("soc", sSoc == null ? JSONObject.NULL : sSoc)
             .put("gear", sGear == null ? JSONObject.NULL : sGear).put("lastEvent", sLastEvent);
        } catch (Throwable ignored) {}
        return j;
    }

    static String lastEvent() { return sLastEvent; }
    static Boolean ac() { return sAc; }
    static Double soc() { return sSoc; }
    static long startAt() { return sStartAt; }
    static long endAt() { return sEndAt; }
    static String fmtT(float t) { return t == Math.floor(t) ? String.valueOf((int) t) : String.valueOf(t); }

    // ================= overlay =================

    private static void pushOverlay(final Context app) {
        final int m = sMode;
        if (m != MODE_CAMP) { hideOverlay(); return; }   // DOG ใช้ PetModeActivity แทน overlay
        MAIN.post(() -> ClimateOverlay.show(app, m));
    }

    private static void hideOverlay() { MAIN.post(ClimateOverlay::hide); }

    // ================= เก็บ/คืนสถานะ =================

    private static void persist(Context app) {
        if (sMode == MODE_NONE) return;
        try {
            JSONObject j = new JSONObject().put("m", sMode).put("t", (double) sTarget).put("f", sFan).put("s", sStartAt)
                    .put("e", sEndAt).put("w", sWhy).put("beat", System.currentTimeMillis());
            Prefs.of(app).edit().putString(K_STATE, j.toString()).apply();
        } catch (Throwable ignored) {}
    }

    /**
     * เรียกตอน DevService เริ่ม: คืนโหมดที่ค้าง (เฉพาะ process ตายไปไม่เกิน 3 นาที — รอบเก่าข้ามวันทิ้ง)
     * + ตั้งปลุกตารางเวลาแอร์ + เริ่ม Valet ถ้าเปิดค้างไว้
     */
    static void boot(Context ctx) {
        final Context app = ctx.getApplicationContext();
        sApp = app;
        String s = Prefs.of(app).getString(K_STATE, "");
        if (!s.isEmpty()) {
            try {
                JSONObject j = new JSONObject(s);
                long now = System.currentTimeMillis();
                int m = j.optInt("m");
                long end = j.optLong("e");
                if (now - j.optLong("beat") < RESUME_WINDOW_MS && m >= MODE_PRECOOL && m <= MODE_CAMP && (m != MODE_PRECOOL || end > now)) {
                    sMode = m; sTarget = (float) j.optDouble("t", DEF_TEMP); sFan = j.optInt("f"); sStartAt = j.optLong("s");
                    sEndAt = end; sWhy = j.optString("w"); sLastAcTry = 0; sSawAcOn = false;
                    Log.i(TAG, "คืน" + MODE_NAMES[m] + " หลัง process เริ่มใหม่");
                    Vhal.thread().post(() -> { ensureTicking(app); pushOverlay(app); if (m == MODE_DOG) PetMode.onRestored(app); });
                } else Prefs.of(app).edit().remove(K_STATE).apply();
            } catch (Throwable t) { Prefs.of(app).edit().remove(K_STATE).apply(); }
        }
        try { ClimateSchedule.arm(app); } catch (Throwable t) { Log.e(TAG, "schedule", t); }
        try { ValetMode.start(app); } catch (Throwable t) { Log.e(TAG, "valet", t); }
    }
}
