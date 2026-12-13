package com.oakhen.ex2dev;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.PowerManager;
import android.util.Log;

import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * โหมดคนขับแทน / ขับนุ่ม (Valet / Chill) — ล็อกด้วย PIN 4 หลัก (เก็บเป็น SHA-256 + salt ใน Prefs)
 * ตอนเปิด: คงโหมดขับ ECO + รีเจนที่เลือก (อ่านก่อน สั่งเฉพาะตอนค่าเปลี่ยน · สั่งได้ไม่ถี่กว่า 5 วิ)
 *          + เกินความเร็วที่ตั้ง (ค่าเริ่ม 80 km/h) = เสียงเตือน + ฟองข้อความ
 * ⚠️ สั่งเฉพาะ DRIVE_MODE / REGEN ผ่านค่าคงที่เดิมใน Vhal เท่านั้น — ไม่แตะ property ขับเคลื่อนอื่น
 * ปิดโหมดต้องใส่ PIN · PIN ผิด 5 ครั้ง = ล็อก 60 วิ
 */
final class ValetMode {
    static final String TAG = "EX2Valet";
    static final String K_ON = "valet_on", K_HASH = "valet_pin_hash", K_SALT = "valet_pin_salt", K_SPEED = "valet_speed", K_REGEN = "valet_regen", K_GUARD = "valet_pin_guard";
    static final int DEF_SPEED = 80, DEF_REGEN = 1;               // regen: 0 ต่ำ 1 กลาง 2 สูง · -1 = ไม่ล็อกรีเจน
    static final int[] REGEN_VALS = {Vhal.REGEN_LOW, Vhal.REGEN_MID, Vhal.REGEN_HIGH};
    static final String[] REGEN_NAMES = {"ต่ำ", "กลาง", "สูง"};
    static final long TICK_MS = 2000, ENFORCE_MS = 5000, WARN_MS = 8000, LOCK_MS = 60000;
    static final int MAX_FAILS = 5;

    private static final SecureRandom RNG = new SecureRandom();
    private static boolean sTicking;
    private static long sLastEnforce, sLastWarn;
    private static int sFixes;
    private static PinGuard sGuard;   // โหลดจาก Prefs ครั้งแรกที่ใช้ — รอดทั้ง process restart/รีบูต
    private static volatile String sLive = "";
    private static ToneGenerator sTone;

    private ValetMode() {}

    static boolean on(Context c) { return Prefs.get(c, K_ON, false); }
    static boolean hasPin(Context c) { return Prefs.of(c).getString(K_HASH, "").length() == 64; }
    static int speedLimit(Context c) { return Prefs.of(c).getInt(K_SPEED, DEF_SPEED); }
    static int regen(Context c) { return Prefs.of(c).getInt(K_REGEN, DEF_REGEN); }
    static String live() { return sLive; }

    // ---------- PIN ----------

    static boolean validPin(String p) { return p != null && p.matches("\\d{4}"); }

    /** ตั้ง PIN ใหม่ — ถ้ามี PIN เดิม ต้องให้ old ถูก */
    static String setPin(Context c, String old, String pin) {
        if (!validPin(pin)) return "PIN ต้องเป็นตัวเลข 4 หลัก";
        if (hasPin(c) && !check(c, old)) return lockedMsg();
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        String s = hex(salt);
        Prefs.of(c).edit().putString(K_SALT, s).putString(K_HASH, hash(s, pin)).apply();
        Log.i(TAG, "ตั้ง PIN ใหม่");
        return null;
    }

    /** ตรวจ PIN (นับครั้งผิด) */
    static synchronized boolean check(Context c, String pin) {
        long now = System.currentTimeMillis();
        PinGuard g = guard(c);
        if (g.locked(now) || !validPin(pin)) return false;
        SharedPreferences sp = Prefs.of(c);
        String want = sp.getString(K_HASH, "");
        boolean ok = want.length() == 64 && MessageDigest.isEqual(want.getBytes(), hash(sp.getString(K_SALT, ""), pin).getBytes());
        if (ok) { if (g.fails != 0) { g.onSuccess(); persist(c); } return true; }
        if (g.onFail(now)) Log.w(TAG, "PIN ผิดหลายครั้ง → ล็อก 60 วิ");
        persist(c);
        return false;
    }

    /** เรียกหลัง check() (ที่โหลดตัวนับแล้ว) */
    static synchronized String lockedMsg() {
        long w = sGuard == null ? 0 : sGuard.waitMs(System.currentTimeMillis());
        return w > 0 ? "ใส่ผิดหลายครั้ง รอ " + (w / 1000 + 1) + " วินาที" : "PIN ไม่ถูกต้อง";
    }

    private static PinGuard guard(Context c) {
        if (sGuard == null) sGuard = PinGuard.load(Prefs.of(c).getString(K_GUARD, ""), MAX_FAILS, LOCK_MS);
        return sGuard;
    }

    private static void persist(Context c) { Prefs.of(c).edit().putString(K_GUARD, sGuard.save()).apply(); }

    private static String hash(String salt, String pin) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest((salt + ":" + pin).getBytes("UTF-8"))); }
        catch (Throwable t) { return ""; }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    // ---------- เปิด/ปิด ----------

    /** null = สำเร็จ */
    static String enable(Context c) {
        if (!hasPin(c)) return "ตั้ง PIN ก่อน";
        Prefs.of(c).edit().putBoolean(K_ON, true).apply();
        sFixes = 0;
        start(c);
        VoiceCmd.show(c.getApplicationContext(), "🔒 เปิดโหมด Valet · ECO · เตือนเกิน " + speedLimit(c) + " km/h", 5000);
        return null;
    }

    /** ต้องใส่ PIN ถูก · null = สำเร็จ */
    static String disable(Context c, String pin) {
        if (!check(c, pin)) return lockedMsg();
        Prefs.of(c).edit().putBoolean(K_ON, false).apply();
        sLive = "";
        VoiceCmd.show(c.getApplicationContext(), "🔓 ปิดโหมด Valet แล้ว", 3000);
        Log.i(TAG, "ปิดโหมด Valet");
        return null;
    }

    /** เริ่มเฝ้า (ถ้าเปิดอยู่) — เรียกตอนบริการเริ่ม/เปิดโหมด */
    static void start(Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (!on(app)) return;
        Vhal.thread().post(() -> {
            if (sTicking) return;
            sTicking = true;
            Vhal.thread().post(new Runnable() {
                public void run() {
                    if (!on(app)) { sTicking = false; return; }
                    try { tick(app); } catch (Throwable t) { Log.w(TAG, "tick", t); }
                    boolean scr = true;
                    try { scr = ((PowerManager) app.getSystemService(Context.POWER_SERVICE)).isInteractive(); } catch (Throwable ignored) {}
                    Vhal.thread().postDelayed(this, scr ? TICK_MS : 30000);
                }
            });
        });
    }

    private static void tick(Context app) {
        if (Vhal.cpm(app) == null) { sLive = "เชื่อมต่อระบบรถไม่ได้"; return; }
        long now = System.currentTimeMillis();
        int limit = speedLimit(app);
        Float f = Vhal.getFloat(app, TripLog.SPEED, TripLog.GLOBAL);
        Double kmh = f == null ? null : (double) Math.abs(f);
        if (kmh != null && kmh > limit && now - sLastWarn >= WARN_MS) {
            sLastWarn = now;
            chime();
            VoiceCmd.show(app, "⚠️ โหมด Valet: " + Math.round(kmh) + " km/h เกินที่ตั้งไว้ " + limit + " km/h — ชะลอความเร็ว", 5000);
            Log.i(TAG, "เกินความเร็ว " + kmh);
        }
        if (now - sLastEnforce >= ENFORCE_MS) {
            sLastEnforce = now;
            Integer dm = Vhal.getInt(app, Vhal.DRIVE_MODE, Vhal.DRIVE_AREAS);
            if (dm != null && (dm == Vhal.DRIVE_COMFORT || dm == Vhal.DRIVE_DYNAMIC)) {   // ดึงกลับเฉพาะโหมดที่รู้จัก · อ่านไม่ได้/0/ค่าแปลก = ไม่สั่ง
                Log.i(TAG, String.format("โหมดขับเปลี่ยนเป็น 0x%x → กลับ ECO", dm));
                if (Vhal.setInt(app, Vhal.DRIVE_MODE, Vhal.DRIVE_ECO, Vhal.DRIVE_AREAS)) sFixes++;
            }
            int ri = regen(app);
            if (ri >= 0 && ri < REGEN_VALS.length) {
                Integer rg = Vhal.getInt(app, Vhal.REGEN, Vhal.REGEN_AREAS);
                if (rg != null && rg != REGEN_VALS[ri] && (rg == Vhal.REGEN_LOW || rg == Vhal.REGEN_MID || rg == Vhal.REGEN_HIGH)) {
                    Log.i(TAG, String.format("รีเจนเปลี่ยนเป็น 0x%x → กลับ %s", rg, REGEN_NAMES[ri]));
                    if (Vhal.setInt(app, Vhal.REGEN, REGEN_VALS[ri], Vhal.REGEN_AREAS)) sFixes++;
                }
            }
        }
        sLive = "ECO" + (regen(app) >= 0 ? " · รีเจน" + REGEN_NAMES[Math.min(2, regen(app))] : "") + " · เตือนเกิน " + limit + " km/h"
                + (kmh == null ? "" : " · ตอนนี้ " + Math.round(kmh) + " km/h") + (sFixes > 0 ? " · ดึงกลับแล้ว " + sFixes + " ครั้ง" : "");
    }

    private static void chime() {
        try {
            if (sTone == null) sTone = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100);
            sTone.startTone(ToneGenerator.TONE_PROP_BEEP2, 600);
        } catch (Throwable t) { Log.w(TAG, "chime", t); sTone = null; }
    }
}
