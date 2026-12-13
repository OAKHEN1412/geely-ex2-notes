package com.oakhen.ex2dev;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;

import java.util.List;

/**
 * โหมดสัตว์เลี้ยงแบบ Tesla — จุดเรียกเดียวสำหรับปุ่มหน้าหลัก / เสียง / ที่อื่น
 *  - ตัวทำงานจริง = ClimateKeeper MODE_DOG (ค้างแอร์ · เฉพาะเกียร์ P · เช็กทุก 5 วิ) · ไฟล์นี้ = preset + หน้าจอเต็ม (PetModeActivity) + แจ้ง Telegram (PetAlerts)
 *  - isOn/start/stop เรียกได้ทุกเธรด ทุกครั้งซ้ำได้ปลอดภัย (start ตอนเปิดอยู่แล้ว = แค่เปิดหน้าจอซ้ำ ไม่เริ่มรอบใหม่/ไม่แจ้งซ้ำ)
 *  - on*() ถูก ClimateKeeper เรียกบนเธรด VHAL
 */
final class PetMode {
    static final String TAG = "EX2Pet";
    static final float PRESET_TEMP = 22f;        // ใช้เมื่อผู้ใช้ไม่เคยตั้งอุณหภูมิโหมดจอดเอง (K_PARK_TEMP)
    static final float SCREEN_BRIGHTNESS = 0.5f; // ความสว่างหน้าจอคงที่ตอนโหมดทำงาน (0..1)
    /** HVAC_TEMPERATURE_CURRENT ของ AOSP (SET คือ 0x15600503) · ยังไม่ยืนยันบนรถ — อ่านไม่ได้ = ใช้อุณหภูมิที่ตั้ง */
    static final int HVAC_TEMP_CURRENT = 0x15600502;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final PetAlerts ALERTS = new PetAlerts();   // เข้าถึงบนเธรด VHAL เท่านั้น
    private static volatile Float sCabin;

    private PetMode() {}

    // ================= API สำหรับปุ่ม/เสียง =================

    static boolean isOn(Context ctx) { return ClimateKeeper.mode() == ClimateKeeper.MODE_DOG; }

    /** ข้อความบนปุ่มหน้าหลัก */
    static String buttonLabel(Context ctx) { return isOn(ctx) ? "ปิดโหมดสัตว์เลี้ยง" : "โหมดสัตว์เลี้ยง"; }

    /** ไอคอนสุนัขเส้น (วาดเอง) สำหรับวางบนปุ่ม */
    static View icon(Context ctx, int color) { return new PetModeActivity.DogView(ctx, color); }

    /** เปิดโหมด + หน้าจอเต็ม (เธรดไหนก็ได้ · ผลขึ้นเป็นฟองข้อความ) */
    static void start(Context ctx) {
        final Context app = ctx.getApplicationContext();
        Vhal.thread().post(new Runnable() { public void run() { VoiceCmd.show(app, startNow(app), 5000); } });
    }

    /** ปิดโหมด (เธรดไหนก็ได้) · หน้าจอเต็มปิดตัวเองภายใน 2 วิ */
    static void stop(Context ctx) {
        final Context app = ctx.getApplicationContext();
        Vhal.thread().post(new Runnable() { public void run() { VoiceCmd.show(app, stopNow(app, "ปิดโหมดสัตว์เลี้ยง"), 5000); } });
    }

    /** กดปุ่มเดียวสลับ */
    static void toggle(Context ctx) { if (isOn(ctx)) stop(ctx); else start(ctx); }

    // ================= ตัวจริง (เธรด VHAL เท่านั้น — ClimateKeeper/เสียงเรียก) =================

    static String startNow(Context app) {
        if (ClimateKeeper.mode() == ClimateKeeper.MODE_DOG) { showScreen(app); return "✓ โหมดสัตว์เลี้ยงเปิดอยู่แล้ว"; }
        float t = Prefs.of(app).contains(ClimateKeeper.K_PARK_TEMP) ? ClimateKeeper.parkTemp(app) : PRESET_TEMP;
        String r = ClimateKeeper.start(app, ClimateKeeper.MODE_DOG, t, 0, 0, "โหมดสัตว์เลี้ยง");
        if (ClimateKeeper.mode() == ClimateKeeper.MODE_DOG) showScreen(app);   // สำเร็จ (แม้เปิดแอร์ไม่ติด ClimateKeeper จะลองใหม่เอง)
        return r;
    }

    static String stopNow(Context app, String why) {
        return ClimateKeeper.stop(app, why, false);
    }

    /** ClimateKeeper.start (MODE_DOG) สำเร็จ */
    static void onStarted(Context app, float setTemp, Double soc) {
        sCabin = null;
        send(app, ALERTS.onStart(System.currentTimeMillis()), null, setTemp, soc, null);
    }

    /** ClimateKeeper.stop ขณะอยู่ MODE_DOG (ทุกสาเหตุ: เสียง/ปุ่ม/แบตต่ำ/เกียร์) */
    static void onStopped(Context app, String why) {
        send(app, ALERTS.onStop(System.currentTimeMillis()), null, ClimateKeeper.target(), ClimateKeeper.soc(), why);
        MAIN.post(new Runnable() { public void run() { PetModeActivity.finishIfOpen(); } });
    }

    /** process เริ่มใหม่แล้วคืนโหมด → เปิดหน้าจอกลับ (ไม่แจ้งเริ่มซ้ำ) */
    static void onRestored(Context app) { showScreen(app); }

    /** ทุก tick 5 วิของ ClimateKeeper (เธรด VHAL) */
    static void onTick(Context app, float setTemp, Double soc, Boolean ac, boolean acRestoreFailed, long now) {
        Float cabin = readCabin(app);
        sCabin = cabin;
        List<Integer> due = ALERTS.check(cabin, setTemp, soc, ac, acRestoreFailed, now);
        if (!due.isEmpty()) send(app, due, cabin, setTemp, soc, null);
    }

    private static Float readCabin(Context app) {
        try {
            Float f = Vhal.getFloat(app, HVAC_TEMP_CURRENT, Vhal.TEMP_AREAS);
            if (f != null && f > -30f && f < 90f && f != 0f) return f;
        } catch (Throwable ignored) {}
        return null;
    }

    private static void send(Context app, List<Integer> kinds, Float cabin, float setTemp, Double soc, String why) {
        for (int k : kinds) {
            try { Notify.petAlert(app, PetAlerts.message(k, cabin, setTemp, soc, why)); }
            catch (Throwable t) { Log.w(TAG, "notify", t); }
        }
    }

    // ================= สำหรับหน้าจอ =================

    /** อุณหภูมิห้องโดยสารที่จะโชว์: อ่านจริงได้ = ค่าจริง, ไม่ได้ = อุณหภูมิที่ตั้งแอร์ */
    static float displayTemp() { Float c = sCabin; return c != null ? c : ClimateKeeper.target(); }
    static boolean cabinIsReal() { return sCabin != null; }

    static void showScreen(final Context app) {
        MAIN.post(new Runnable() {
            public void run() {
                try {
                    Intent i = new Intent(app, PetModeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    app.startActivity(i);
                } catch (Throwable t) { Log.w(TAG, "showScreen", t); }
            }
        });
    }
}
