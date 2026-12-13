package com.oakhen.ex2dev;

import java.util.List;

/** ทดสอบ PetAlerts (main() ล้วน) */
public class PetAlertsTest {
    static int fail = 0, n = 0;
    static void eq(String name, Object got, Object want) {
        n++;
        boolean ok = got.equals(want);
        if (!ok) fail++;
        System.out.println((ok ? "ok   " : "FAIL ") + name + " -> " + got + (ok ? "" : "  (ต้องได้ " + want + ")"));
    }
    static final long MIN = 60000L;

    public static void main(String[] a) {
        PetAlerts p;
        // 1-2 ขอบอุณหภูมิ
        p = new PetAlerts();
        eq("hot 3.0 ไม่แจ้ง", p.check(27f, 24f, 80.0, true, false, 0).toString(), "[]");
        eq("hot 3.1 แจ้ง", p.check(27.1f, 24f, 80.0, true, false, 0).toString(), "[" + PetAlerts.HOT + "]");
        // 3-4 ขอบแบต
        p = new PetAlerts();
        eq("soc 20 ไม่แจ้ง", p.check(24f, 24f, 20.0, true, false, 0).toString(), "[]");
        eq("soc 19 แจ้ง", p.check(24f, 24f, 19.0, true, false, 0).toString(), "[" + PetAlerts.LOW_BAT + "]");
        // 5 rate limit ภายใน 10 นาที
        p = new PetAlerts();
        p.check(30f, 24f, 80.0, true, false, 0);
        eq("hot ซ้ำที่ 9:59 ไม่แจ้ง", p.check(30f, 24f, 80.0, true, false, 10 * MIN - 1).toString(), "[]");
        // 6 ครบ 10 นาทีแจ้งอีก
        eq("hot ที่ 10:00 แจ้งอีก", p.check(30f, 24f, 80.0, true, false, 10 * MIN).toString(), "[" + PetAlerts.HOT + "]");
        // 7 rate limit แยกประเภท
        p = new PetAlerts();
        p.check(30f, 24f, 80.0, true, false, 0);
        eq("ประเภทอื่นไม่ถูกบล็อกโดย hot", p.check(30f, 24f, 10.0, true, false, MIN).toString(), "[" + PetAlerts.LOW_BAT + "]");
        // 8 หลายเหตุพร้อมกัน
        p = new PetAlerts();
        eq("ครบสามเหตุพร้อมกัน", p.check(30f, 24f, 10.0, false, true, 0).toString(),
                "[" + PetAlerts.HOT + ", " + PetAlerts.LOW_BAT + ", " + PetAlerts.AC_FAIL + "]");
        // 9 แอร์ดับ แต่ยังไม่ล้มเหลว ไม่แจ้ง
        p = new PetAlerts();
        eq("แอร์ดับแต่ยังไม่ fail ไม่แจ้ง", p.check(24f, 24f, 80.0, false, false, 0).toString(), "[]");
        // 10 acRestoreFailed แต่แอร์กลับมาเปิดแล้ว ไม่แจ้ง
        eq("fail แต่แอร์เปิดแล้ว ไม่แจ้ง", p.check(24f, 24f, 80.0, true, true, 0).toString(), "[]");
        // 11 ac fail แจ้งและไม่ซ้ำ
        eq("ac fail แจ้ง", p.check(24f, 24f, 80.0, false, true, 0).toString(), "[" + PetAlerts.AC_FAIL + "]");
        eq("ac fail ซ้ำใน 5 นาที ไม่แจ้ง", p.check(24f, 24f, 80.0, false, true, 5 * MIN).toString(), "[]");
        // 12 ค่า null ไม่แจ้ง
        p = new PetAlerts();
        eq("ไม่มีค่า ไม่แจ้ง", p.check(null, 24f, null, null, false, 0).toString(), "[]");
        // 13 เริ่ม/หยุด แจ้งทันทีเสมอ แม้ซ้ำ
        p = new PetAlerts();
        eq("start", p.onStart(0).toString(), "[" + PetAlerts.START + "]");
        eq("start ซ้ำทันที", p.onStart(1000).toString(), "[" + PetAlerts.START + "]");
        eq("stop", p.onStop(2000).toString(), "[" + PetAlerts.STOP + "]");
        eq("stop ซ้ำทันที", p.onStop(2001).toString(), "[" + PetAlerts.STOP + "]");
        // 14 เริ่มรอบใหม่ล้าง rate limit
        p = new PetAlerts();
        p.check(30f, 24f, 80.0, true, false, 0);
        p.onStop(MIN);
        p.onStart(2 * MIN);
        eq("รอบใหม่ hot แจ้งได้ทันที", p.check(30f, 24f, 80.0, true, false, 3 * MIN).toString(), "[" + PetAlerts.HOT + "]");
        // 15 ข้อความ
        eq("msg start", PetAlerts.message(PetAlerts.START, null, 22f, 63.0, null), "🐶 เริ่มโหมดสัตว์เลี้ยง · แอร์ตั้งไว้ 22°C · แบต 63%");
        eq("msg hot", PetAlerts.message(PetAlerts.HOT, 28.5f, 24f, null, null).contains("28.5°C"), true);

        System.out.println(fail == 0 ? "ผ่านทั้งหมด (" + n + " เคส)" : "ไม่ผ่าน " + fail + " ข้อ");
        System.exit(fail == 0 ? 0 : 1);
    }
}
