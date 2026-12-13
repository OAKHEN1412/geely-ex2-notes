package com.oakhen.ex2dev;

import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/**
 * สรุปทริปวันนี้ + พลังงาน 7 วัน (Java ล้วน ไม่พึ่ง Android — ทดสอบ: devkit/test/run_tripsummary_test.sh)
 * ทริปนับเข้าวันที่ "เริ่ม" ทริป (ทริปข้ามเที่ยงคืนนับเป็นวันที่เริ่ม)
 */
final class TripSummary {
    static final String[] DAY_TH = {"อา", "จ", "อ", "พ", "พฤ", "ศ", "ส"};   // index = Calendar.DAY_OF_WEEK - 1

    /** ข้อมูลทริปแบบธรรมดา · costOverride ≥ 0 = ค่าใช้จ่ายจริงที่ผู้ใช้ใส่ (ไม่งั้นคำนวณจาก kWh × ราคา) */
    static final class Rec {
        final long startMs; final double km, kwh, costOverride;
        Rec(long startMs, double km, double kwh) { this(startMs, km, kwh, -1); }
        Rec(long startMs, double km, double kwh, double costOverride) { this.startMs = startMs; this.km = km; this.kwh = kwh; this.costOverride = costOverride; }
    }

    static final class Result {
        double todayKm, todayKwh, todayCost;
        double kwhPer100 = -1;            // -1 = คำนวณไม่ได้ (ไม่มีระยะ/ไม่มี kWh)
        int todayTrips;
        final double[] dayKwh = new double[7];   // วันนี้อยู่ท้าย (index 6)
        final String[] dayLabel = new String[7];
        boolean hasToday() { return todayTrips > 0; }
        boolean same(Result o) {
            if (o == null || todayTrips != o.todayTrips || todayKm != o.todayKm || todayKwh != o.todayKwh || todayCost != o.todayCost || kwhPer100 != o.kwhPer100) return false;
            for (int i = 0; i < 7; i++) if (dayKwh[i] != o.dayKwh[i] || !dayLabel[i].equals(o.dayLabel[i])) return false;
            return true;
        }
    }

    private TripSummary() {}

    static Result compute(List<Rec> recs, long now, TimeZone tz, double pricePerKwh) {
        Result r = new Result();
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        long[] b = new long[8];   // ขอบวัน: วัน i = [b[i], b[i+1])
        b[6] = c.getTimeInMillis();
        c.add(Calendar.DAY_OF_MONTH, 1); b[7] = c.getTimeInMillis();
        c.setTimeInMillis(b[6]);
        for (int i = 5; i >= 0; i--) { c.add(Calendar.DAY_OF_MONTH, -1); b[i] = c.getTimeInMillis(); }
        for (int i = 0; i < 7; i++) { c.setTimeInMillis(b[i]); r.dayLabel[i] = DAY_TH[c.get(Calendar.DAY_OF_WEEK) - 1]; }
        if (recs != null) for (Rec t : recs) {
            if (t == null || t.startMs < b[0] || t.startMs >= b[7]) continue;
            int d = 6;
            while (d > 0 && t.startMs < b[d]) d--;
            double kwh = ok(t.kwh) ? Math.max(0, t.kwh) : 0, km = ok(t.km) ? Math.max(0, t.km) : 0;
            r.dayKwh[d] += kwh;
            if (d == 6) {
                r.todayTrips++; r.todayKm += km; r.todayKwh += kwh;
                r.todayCost += t.costOverride >= 0 ? t.costOverride : kwh * Math.max(0, pricePerKwh);
            }
        }
        if (r.todayKm > 0 && r.todayKwh > 0) r.kwhPer100 = r.todayKwh / r.todayKm * 100;
        return r;
    }

    private static boolean ok(double v) { return !Double.isNaN(v) && !Double.isInfinite(v); }

    static String fmtKm(Result r) { return String.format(java.util.Locale.US, "%.1f", r.todayKm); }
    static String fmtPer100(Result r) { return r.kwhPer100 < 0 ? "--" : String.format(java.util.Locale.US, "%.1f", r.kwhPer100); }
    static String fmtCost(Result r) { return String.format(java.util.Locale.US, "%.0f", r.todayCost); }
}
