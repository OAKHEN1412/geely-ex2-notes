package com.oakhen.ex2dev;

import java.util.Calendar;
import java.util.TimeZone;

/** ทดสอบ ClimateDue บนคอม: bash devkit/test/run_climdue_test.sh */
public class ClimateDueTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static final long MIN = 60000, GRACE = 10 * MIN;

    // 2026-12-14 = วันจันทร์
    static long at(int day, int h, int m, int s) {
        Calendar c = new java.util.GregorianCalendar();
        c.clear();
        c.set(2026, Calendar.DECEMBER, day, h, m, s);
        return c.getTimeInMillis();
    }

    static long missed(int h, int m, int days, long after, long now) {
        return ClimateDue.missed(new int[]{h}, new int[]{m}, new int[]{days}, new boolean[]{true}, after, now, GRACE, null);
    }

    public static void main(String[] a) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Bangkok"));
        int WEEKDAY = 0x3E;

        System.out.println("1) จอตื่นช้า 4 นาทีหลังถึงเวลา → ต้องทำรอบนั้น");
        long due = at(14, 7, 30, 0);
        check(missed(7, 30, WEEKDAY, at(14, 6, 0, 0), at(14, 7, 34, 0)) == due, "ตื่น 07:34 ได้รอบ 07:30");
        check(missed(7, 30, WEEKDAY, at(14, 7, 30, 0), at(14, 7, 34, 0)) == 0, "ทำรอบนี้แล้ว (after = 07:30) → ไม่ซ้ำ");
        check(missed(7, 30, WEEKDAY, at(14, 6, 0, 0), at(14, 7, 29, 59)) == 0, "ยังไม่ถึงเวลา → ไม่ทำ");
        check(missed(7, 30, WEEKDAY, at(14, 6, 0, 0), due) == due, "ตรงเวลาพอดีนับว่าถึงแล้ว");

        System.out.println("2) เลย grace 10 นาที → ไม่ทำย้อนหลัง");
        check(missed(7, 30, WEEKDAY, at(14, 6, 0, 0), at(14, 7, 40, 0)) == due, "เลย 10 นาทีพอดี ยังทำ");
        check(missed(7, 30, WEEKDAY, at(14, 6, 0, 0), at(14, 7, 40, 1)) == 0, "เลย 10:01 → ข้าม");
        check(missed(7, 30, WEEKDAY, at(13, 20, 0, 0), at(14, 12, 0, 0)) == 0, "ตื่นตอนเที่ยง → ข้าม");

        System.out.println("3) วันในสัปดาห์");
        check(missed(7, 30, WEEKDAY, at(12, 6, 0, 0), at(13, 7, 33, 0)) == 0, "วันอาทิตย์ (ตาราง จ–ศ) ไม่ทำ");
        check(missed(7, 30, WEEKDAY, at(13, 6, 0, 0), at(14, 7, 33, 0)) == due, "วันจันทร์ ทำ");
        check(missed(7, 30, 0, at(12, 6, 0, 0), at(13, 7, 33, 0)) == at(13, 7, 30, 0), "days=0 = ทุกวัน");

        System.out.println("4) ข้ามเที่ยงคืน / ค้นหลายวัน");
        check(missed(0, 5, 0x7F, at(13, 23, 0, 0), at(14, 0, 8, 0)) == at(14, 0, 5, 0), "00:05 ตื่น 00:08");
        check(missed(23, 55, 0x7F, at(13, 23, 0, 0), at(14, 0, 2, 0)) == at(13, 23, 55, 0), "23:55 ตื่น 00:02 วันถัดไป (ย้อนวัน) ทำ");
        check(ClimateDue.latest(7, 30, WEEKDAY, at(5, 0, 0, 0), at(14, 7, 0, 0)) == at(11, 7, 30, 0), "ค้นย้อนหลายวัน ได้ศุกร์ 11");

        System.out.println("5) หลายรายการ ชนะอันล่าสุด + ปิดอยู่ไม่ทำ");
        int[] idx = {-1};
        long r = ClimateDue.missed(new int[]{7, 7}, new int[]{30, 35}, new int[]{0x7F, 0x7F}, new boolean[]{true, true}, at(14, 6, 0, 0), at(14, 7, 38, 0), GRACE, idx);
        check(r == at(14, 7, 35, 0) && idx[0] == 1, "ได้รายการ 07:35 (idx 1)");
        r = ClimateDue.missed(new int[]{7}, new int[]{30}, new int[]{0x7F}, new boolean[]{false}, at(14, 6, 0, 0), at(14, 7, 32, 0), GRACE, idx);
        check(r == 0, "รายการปิด ไม่ทำ");

        System.out.println(fail == 0 ? "PASS" : "FAIL " + fail);
        if (fail != 0) System.exit(1);
    }
}
