package com.oakhen.ex2dev;

/** ทดสอบ PinGuard บนคอม: bash devkit/test/run_pinguard_test.sh */
public class PinGuardTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static final long T0 = 1000000000000L, LOCK = 60000;

    public static void main(String[] a) {
        System.out.println("1) ผิด 5 ครั้ง = ล็อก 60 วิ แล้วปลดเอง");
        PinGuard g = new PinGuard(5, LOCK);
        for (int i = 0; i < 4; i++) check(!g.onFail(T0), "ผิดครั้งที่ " + (i + 1) + " ยังไม่ล็อก");
        check(!g.locked(T0), "ยังไม่ล็อก");
        check(g.onFail(T0), "ครั้งที่ 5 ล็อก");
        check(g.locked(T0 + 1000), "ล็อกอยู่ที่ +1 วิ");
        check(g.waitMs(T0 + 10000) == 50000, "เหลือ 50 วิ");
        check(!g.locked(T0 + LOCK), "ปลดที่ +60 วิ");

        System.out.println("2) รีสตาร์ท process (save/load) ไม่รีเซ็ตตัวนับ");
        g = new PinGuard(5, LOCK);
        for (int i = 0; i < 3; i++) g.onFail(T0);
        PinGuard r = PinGuard.load(g.save(), 5, LOCK);
        check(r.fails == 3, "fails ยัง 3 หลังโหลด");
        check(!r.onFail(T0) && r.onFail(T0), "ผิดอีก 2 ครั้งถึงล็อก (รวม 5)");
        g = new PinGuard(5, LOCK);
        for (int i = 0; i < 5; i++) g.onFail(T0);
        r = PinGuard.load(g.save(), 5, LOCK);
        check(r.locked(T0 + 5000), "ล็อกค้างหลังรีสตาร์ท");
        check(!r.locked(T0 + LOCK + 1), "ปลดหลังหมดเวลา");

        System.out.println("3) นาฬิกาถอยหลัง (เช่น รีบูตแล้วเวลาเพี้ยน) → ไม่ล็อกนานกว่า 60 วิ");
        g = new PinGuard(5, LOCK);
        for (int i = 0; i < 5; i++) g.onFail(T0);
        long back = T0 - 3600000L;   // ถอย 1 ชม.
        check(g.waitMs(back) == LOCK, "รอไม่เกิน 60 วิ (ได้ " + g.waitMs(back) + ")");
        check(!g.locked(back + LOCK), "ปลดเมื่อครบ 60 วิจากนาฬิกาใหม่");

        System.out.println("4) ถูกครั้งเดียวล้างตัวนับ · ข้อมูลเสีย = เริ่มใหม่");
        g = new PinGuard(5, LOCK);
        g.onFail(T0); g.onFail(T0); g.onSuccess();
        check(g.fails == 0, "ล้างแล้ว");
        check(PinGuard.load("zzz", 5, LOCK).fails == 0 && PinGuard.load(null, 5, LOCK).fails == 0 && PinGuard.load("", 5, LOCK).fails == 0, "ข้อมูลเสีย/ว่าง = 0");
        check(PinGuard.load("99,5", 5, LOCK).fails == 4, "fails ล้นถูกจำกัด");

        System.out.println(fail == 0 ? "PASS" : "FAIL " + fail);
        if (fail != 0) System.exit(1);
    }
}
