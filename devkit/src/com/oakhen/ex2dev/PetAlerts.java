package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * ตัดสินใจว่าจะแจ้ง Telegram เรื่องอะไรในโหมดสัตว์เลี้ยง — logic ล้วน ไม่พึ่ง android (เทสบนคอมได้)
 *  - เริ่ม/หยุด: แจ้งทันทีเสมอ · เหตุอื่น (ร้อนเกิน/แบตต่ำ/แอร์เปิดไม่ติด): แต่ละประเภทแจ้งซ้ำไม่ถี่กว่า 10 นาที
 *  - ใช้จากเธรดเดียว (VHAL) · ไม่ synchronized
 */
final class PetAlerts {
    static final int START = 0, STOP = 1, HOT = 2, LOW_BAT = 3, AC_FAIL = 4;
    static final int KINDS = 5;
    static final float HOT_OVER_C = 3.0f;       // แจ้งเมื่อ cabin − set > 3.0 (เท่ากับ 3.0 ยังไม่แจ้ง)
    static final double LOW_SOC = 20.0;         // แจ้งเมื่อ soc < 20 (เท่ากับ 20 ยังไม่แจ้ง)
    static final long MIN_GAP_MS = 10 * 60000L;

    private final long[] last = new long[KINDS];
    private final boolean[] sent = new boolean[KINDS];

    /** เริ่มโหมด: ล้างประวัติ rate limit ของรอบก่อน + คืน START (แจ้งเสมอ) */
    List<Integer> onStart(long nowMs) {
        for (int i = 0; i < KINDS; i++) sent[i] = false;
        mark(START, nowMs);
        return one(START);
    }

    /** หยุดโหมด: แจ้งเสมอ */
    List<Integer> onStop(long nowMs) {
        mark(STOP, nowMs);
        return one(STOP);
    }

    /**
     * รอบตรวจ · cabinTemp/soc/acOn เป็น null = ไม่มีค่า (ไม่แจ้งเหตุนั้น) · คืนเหตุที่ควรส่งตอนนี้ (อาจว่าง) แล้วบันทึกเวลาส่งให้เอง
     * acRestoreFailed = สั่งเปิดแอร์คืนแล้วเช็กซ้ำยังดับ
     */
    List<Integer> check(Float cabinTemp, float setTemp, Double soc, Boolean acOn, boolean acRestoreFailed, long nowMs) {
        List<Integer> out = new ArrayList<Integer>();
        if (cabinTemp != null && cabinTemp - setTemp > HOT_OVER_C + 0.0001f && due(HOT, nowMs)) { mark(HOT, nowMs); out.add(HOT); }
        if (soc != null && soc < LOW_SOC && due(LOW_BAT, nowMs)) { mark(LOW_BAT, nowMs); out.add(LOW_BAT); }
        if (acRestoreFailed && !Boolean.TRUE.equals(acOn) && due(AC_FAIL, nowMs)) { mark(AC_FAIL, nowMs); out.add(AC_FAIL); }
        return out;
    }

    private boolean due(int kind, long now) { return !sent[kind] || now - last[kind] >= MIN_GAP_MS; }
    private void mark(int kind, long now) { sent[kind] = true; last[kind] = now; }
    private static List<Integer> one(int k) { List<Integer> l = new ArrayList<Integer>(); l.add(k); return l; }

    /** ข้อความ Telegram ภาษาไทย (อิโมจิได้) */
    static String message(int kind, Float cabinTemp, float setTemp, Double soc, String why) {
        switch (kind) {
            case START: return String.format(Locale.US, "🐶 เริ่มโหมดสัตว์เลี้ยง · แอร์ตั้งไว้ %s°C%s", fmt(setTemp), soc == null ? "" : String.format(Locale.US, " · แบต %.0f%%", soc));
            case STOP: return "🐾 หยุดโหมดสัตว์เลี้ยงแล้ว" + (why == null || why.isEmpty() ? "" : " · " + why);
            case HOT: return String.format(Locale.US, "🌡️ ในรถร้อนกว่าที่ตั้ง · ตอนนี้ %s°C (ตั้งไว้ %s°C) — สัตว์เลี้ยงอยู่ในรถ รีบกลับไปดู", cabinTemp == null ? "?" : fmt(cabinTemp), fmt(setTemp));
            case LOW_BAT: return String.format(Locale.US, "🪫 แบตเหลือ %s%% ระหว่างโหมดสัตว์เลี้ยง — แอร์อาจดับเร็ว ๆ นี้", soc == null ? "?" : String.format(Locale.US, "%.0f", soc));
            case AC_FAIL: return "❄️ แอร์ดับและเปิดคืนไม่ได้ในโหมดสัตว์เลี้ยง — กลับไปดูรถด่วน";
            default: return "";
        }
    }

    private static String fmt(float t) { return t == Math.floor(t) ? String.valueOf((int) t) : String.valueOf(t); }
}
