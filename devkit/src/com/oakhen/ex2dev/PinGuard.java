package com.oakhen.ex2dev;

/**
 * ตัวนับ PIN ผิด + ล็อกชั่วคราว (Java ล้วน — ทดสอบบนคอม: devkit/test/run_pinguard_test.sh)
 * เก็บเป็น wall clock (elapsedRealtime ใช้ข้ามรีบูตไม่ได้) → ValetMode เก็บ save() ลง SharedPreferences
 * กันนาฬิกาถอยหลัง: ถ้า lockUntil ไกลเกิน lockMs จาก now แสดงว่านาฬิกาถูกย้อน → หดเหลือ now + lockMs (ไม่ล็อกนานกว่ากำหนด)
 * ⚠️ นาฬิกาเดินหน้าไปไกล ๆ จะปลดล็อกได้ — ยอมรับ (ไม่มีนาฬิกาที่ทนรีบูตโดยไม่ใช้ wall clock)
 */
final class PinGuard {
    int fails;
    long lockUntil;
    final int maxFails;
    final long lockMs;

    PinGuard(int maxFails, long lockMs) { this.maxFails = maxFails; this.lockMs = lockMs; }

    /** ตรวจนาฬิกาถอยหลัง แล้วคืนจริงถ้ายังล็อกอยู่ */
    boolean locked(long now) {
        if (lockUntil - now > lockMs) lockUntil = now + lockMs;
        return now < lockUntil;
    }

    long waitMs(long now) { return locked(now) ? lockUntil - now : 0; }

    void onSuccess() { fails = 0; }

    /** PIN ผิด · คืน true ถ้าครั้งนี้ทำให้ถูกล็อก */
    boolean onFail(long now) {
        if (++fails >= maxFails) { fails = 0; lockUntil = now + lockMs; return true; }
        return false;
    }

    String save() { return fails + "," + lockUntil; }

    static PinGuard load(String s, int maxFails, long lockMs) {
        PinGuard g = new PinGuard(maxFails, lockMs);
        if (s == null || s.isEmpty()) return g;
        try {
            String[] f = s.split(",");
            g.fails = Math.max(0, Math.min(maxFails - 1, Integer.parseInt(f[0])));
            g.lockUntil = Long.parseLong(f[1]);
        } catch (Throwable e) { return new PinGuard(maxFails, lockMs); }
        return g;
    }
}
