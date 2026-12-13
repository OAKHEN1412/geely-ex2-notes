package com.oakhen.ex2dev;

import java.util.Calendar;

/**
 * ตัดสินว่า "รอบตารางแอร์ที่ถึงกำหนดแล้วแต่ยังไม่ได้ทำ" คือรอบไหน (Java ล้วน — ทดสอบบนคอม: devkit/test/run_climdue_test.sh)
 * ใช้ตอนจอตื่น (SCREEN_ON)/บริการเริ่ม: ปลุกที่ถึงเวลาตอนจอหลับอาจพลาด → เช็กย้อนหลังแทนการข้าม
 * รอบที่เลยมานานเกิน grace (ค่าเริ่ม 10 นาที) ไม่ทำ — ไม่เปิดแอร์ย้อนหลังนาน ๆ
 */
final class ClimateDue {
    private ClimateDue() {}

    /** เวลา h:m ล่าสุดที่ตรงกับวัน days (บิต 0 = อาทิตย์, 0 = ทุกวัน) โดย after < t <= upTo · ไม่มี = 0 */
    static long latest(int h, int m, int days, long after, long upTo) {
        if (upTo <= after) return 0;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(upTo);
        c.set(Calendar.HOUR_OF_DAY, h);
        c.set(Calendar.MINUTE, m);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        for (int i = 0; i < 9; i++) {
            long t = c.getTimeInMillis();
            if (t <= after) return 0;
            int bit = c.get(Calendar.DAY_OF_WEEK) - 1;
            if (t <= upTo && (days == 0 || (days & (1 << bit)) != 0)) return t;
            c.add(Calendar.DAY_OF_MONTH, -1);
            c.set(Calendar.HOUR_OF_DAY, h);
            c.set(Calendar.MINUTE, m);
        }
        return 0;
    }

    /**
     * รอบที่ต้องทำย้อนหลัง: ล่าสุดที่ after < t <= now และ now - t <= graceMs · ไม่มี = 0
     * (อาร์เรย์ hs/ms/days/on ขนานกัน = รายการตาราง · คืนดัชนีรายการที่ชนะใน outIdx[0] ถ้ามี)
     */
    static long missed(int[] hs, int[] ms, int[] days, boolean[] on, long after, long now, long graceMs, int[] outIdx) {
        long best = 0;
        for (int i = 0; i < hs.length; i++) {
            if (!on[i]) continue;
            long t = latest(hs[i], ms[i], days[i], after, now);
            if (t != 0 && now - t <= graceMs && t > best) { best = t; if (outIdx != null && outIdx.length > 0) outIdx[0] = i; }
        }
        return best;
    }
}
