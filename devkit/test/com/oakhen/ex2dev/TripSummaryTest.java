package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/** ทดสอบ TripSummary: bash devkit/test/run_tripsummary_test.sh */
public class TripSummaryTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static boolean near(double a, double b) { return Math.abs(a - b) < 1e-6; }
    static final TimeZone TZ = TimeZone.getTimeZone("Asia/Bangkok");
    static final long H = 3600000L, D = 24 * H;
    // 2026-12-12 (ศุกร์) 12:00 +07 = 05:00 UTC
    static final long NOW = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC")) != null ? utc(2026, 12, 12, 5, 0) : 0;
    static long utc(int y, int mo, int d, int h, int mi) {
        java.util.Calendar c = java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear(); c.set(y, mo - 1, d, h, mi); return c.getTimeInMillis();
    }
    static final long MIDNIGHT = NOW - 12 * H;   // 00:00 วันนี้ (+07)

    public static void main(String[] a) {
        List<TripSummary.Rec> r = new ArrayList<TripSummary.Rec>();
        TripSummary.Result x = TripSummary.compute(r, NOW, TZ, 5);
        check(!x.hasToday() && x.todayKm == 0 && x.kwhPer100 < 0, "ไม่มีข้อมูล");
        check(TripSummary.fmtPer100(x).equals("--"), "ไม่มีข้อมูล แสดง --");
        x = TripSummary.compute(null, NOW, TZ, 5);
        check(!x.hasToday(), "list null ไม่ crash");
        check(String.join(",", x.dayLabel).equals("ส,อา,จ,อ,พ,พฤ,ศ"), "ป้ายวัน 7 วัน (อา..ส)");

        r.add(new TripSummary.Rec(MIDNIGHT + 2 * H, 20, 3));
        r.add(new TripSummary.Rec(MIDNIGHT + 8 * H, 30, 5));
        x = TripSummary.compute(r, NOW, TZ, 5);
        check(near(x.todayKm, 50) && near(x.todayKwh, 8) && x.todayTrips == 2, "รวมวันนี้ 50 กม. 8 kWh");
        check(near(x.kwhPer100, 16), "16 kWh/100km");
        check(near(x.todayCost, 40), "ค่าไฟ 8x5 = 40");
        check(near(x.dayKwh[6], 8), "แท่งวันนี้ท้ายสุด");

        // ข้ามเที่ยงคืน: เริ่ม 23:30 เมื่อวาน นับเมื่อวาน
        r.add(new TripSummary.Rec(MIDNIGHT - 30 * 60000L, 10, 2));
        x = TripSummary.compute(r, NOW, TZ, 5);
        check(near(x.todayKm, 50) && near(x.dayKwh[5], 2), "ทริปเริ่มก่อนเที่ยงคืนนับเมื่อวาน");
        // เริ่ม 00:00 พอดี นับวันนี้
        r.add(new TripSummary.Rec(MIDNIGHT, 5, 1));
        x = TripSummary.compute(r, NOW, TZ, 5);
        check(near(x.todayKm, 55), "00:00 พอดี = วันนี้");

        // หลายวัน + นอกช่วง
        r.clear();
        for (int i = 0; i < 10; i++) r.add(new TripSummary.Rec(MIDNIGHT - i * D + 10 * H, 10, i + 1));
        x = TripSummary.compute(r, NOW, TZ, 5);
        check(near(x.dayKwh[6], 1) && near(x.dayKwh[5], 2) && near(x.dayKwh[0], 7), "7 วัน เรียงวันนี้ท้าย");
        double sum = 0; for (double d : x.dayKwh) sum += d;
        check(near(sum, 28), "ทริปเก่ากว่า 7 วันไม่นับ");
        check(near(x.todayKm, 10), "วันนี้ในชุดหลายวัน");

        // หาร 0
        r.clear(); r.add(new TripSummary.Rec(MIDNIGHT + H, 0, 0));
        x = TripSummary.compute(r, NOW, TZ, 5);
        check(x.kwhPer100 < 0 && x.hasToday(), "km=0 kWh=0 ไม่หาร 0");
        r.clear(); r.add(new TripSummary.Rec(MIDNIGHT + H, 12, 0));
        x = TripSummary.compute(r, NOW, TZ, 5);
        check(x.kwhPer100 < 0, "kWh=0 (ไม่มีแบต) = --");
        r.clear(); r.add(new TripSummary.Rec(MIDNIGHT + H, Double.NaN, Double.NaN));
        x = TripSummary.compute(r, NOW, TZ, 5);
        check(x.todayKm == 0 && x.todayKwh == 0, "NaN ถูกกรอง");

        // ค่าใช้จ่ายจริงทับ
        r.clear(); r.add(new TripSummary.Rec(MIDNIGHT + H, 10, 2, 99));
        x = TripSummary.compute(r, NOW, TZ, 5);
        check(near(x.todayCost, 99), "costOverride");
        // เที่ยงคืนพอดีของ now
        x = TripSummary.compute(r, MIDNIGHT, TZ, 5);
        check(x.dayLabel[6].equals("ศ"), "now = 00:00 พอดี ยังเป็นวันนั้น");
        TripSummary.Result y = TripSummary.compute(r, MIDNIGHT, TZ, 5);
        check(x.same(y), "same()");
        System.out.println(fail == 0 ? "ผ่านทั้งหมด" : "FAIL " + fail);
        if (fail != 0) System.exit(1);
    }
}
