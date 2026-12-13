package com.oakhen.ex2dev;

/** ทดสอบ ParkRadarMath: bash devkit/test/run_parkradar_test.sh */
public class ParkRadarTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static final int N = ParkRadarMath.NONE;

    public static void main(String[] a) {
        // pdc -> cm
        check(ParkRadarMath.pdcToCm(72) == 72, "pdc 72 -> 72");
        check(ParkRadarMath.pdcToCm(511) == N, "pdc 511 = ไม่มีสิ่งกีดขวาง");
        check(ParkRadarMath.pdcToCm(65535) == N, "pdc 65535 = invalid");
        check(ParkRadarMath.pdcToCm(0) == N && ParkRadarMath.pdcToCm(-5) == N, "pdc 0/ติดลบ = ไม่ใช้");
        check(ParkRadarMath.pdcToCm(400) == N, "pdc เกิน MAX_CM = ไม่ใช้");
        // sensor -> cm
        check(ParkRadarMath.sensorToCm(7, 10) == 70, "sensor 7 dm -> 70 cm");
        check(ParkRadarMath.sensorToCm(7, 1) == 7, "unit 1 -> 7 cm");
        check(ParkRadarMath.sensorToCm(511, 10) == N && ParkRadarMath.sensorToCm(65535, 10) == N, "sensor sentinel กรองก่อนคูณหน่วย");
        check(ParkRadarMath.sensorToCm(0) == N, "sensor 0 = ไม่ใช้");
        check(ParkRadarMath.sensorToCm(31) == N, "sensor 31 dm = 310 cm เกิน MAX");
        check(ParkRadarMath.sensorToCm(30) == 300, "sensor 30 dm = 300 cm ขอบ");
        check(ParkRadarMath.sensorToCm(5, 0) == N, "unit 0 ป้องกันหาร/คูณศูนย์");
        // raw level
        check(ParkRadarMath.rawLevel(N) == 0 && ParkRadarMath.rawLevel(200) == 0, "ไกล = 0");
        check(ParkRadarMath.rawLevel(120) == 1 && ParkRadarMath.rawLevel(61) == 1, "61-120 = เหลือง");
        check(ParkRadarMath.rawLevel(60) == 2 && ParkRadarMath.rawLevel(31) == 2, "31-60 = ส้ม");
        check(ParkRadarMath.rawLevel(30) == 3 && ParkRadarMath.rawLevel(5) == 3, "<=30 = แดง");
        // hysteresis
        check(ParkRadarMath.level(50, 0) == 2, "เข้าใกล้ข้ามหลายระดับทันที 0->2");
        check(ParkRadarMath.level(28, 0) == 3, "เข้าใกล้ 0->3");
        check(ParkRadarMath.level(35, 3) == 3, "ถอยห่างนิดเดียวยังแดง (35 <= 30+8)");
        check(ParkRadarMath.level(38, 3) == 3, "38 ยังแดง (ขอบ)");
        check(ParkRadarMath.level(39, 3) == 2, "39 ลดเป็นส้ม");
        check(ParkRadarMath.level(65, 2) == 2, "65 ยังส้ม (<= 60+8)");
        check(ParkRadarMath.level(69, 2) == 1, "69 ลดเป็นเหลือง");
        check(ParkRadarMath.level(125, 1) == 1, "125 ยังเหลือง (<= 120+8)");
        check(ParkRadarMath.level(129, 1) == 0, "129 กลับเทา");
        check(ParkRadarMath.level(200, 3) == 0, "ห่างมาก 3->0 ทีเดียว");
        check(ParkRadarMath.level(N, 3) == 0, "ไม่มีข้อมูล = 0");
        check(ParkRadarMath.level(50, 99) == 2 && ParkRadarMath.level(50, -4) == 2, "prev นอกช่วงถูกบีบ");
        // ค่าสั่นรอบขอบ 30/31 ไม่กระพริบ
        int l = 0, flips = 0;
        int[] jitter = {32, 29, 31, 30, 33, 29, 34, 28};
        for (int cm : jitter) { int n = ParkRadarMath.level(cm, l); if (n < l) flips++; l = n; }
        check(flips == 0 && l == 3, "สั่นรอบ 30 ไม่กระพริบ (เริ่มที่ 0 ขึ้นได้ ไม่ลดลง)");
        // nearest
        check(ParkRadarMath.nearest(new int[]{N, 80, 45, N}) == 45, "nearest เลือกต่ำสุดที่ใช้ได้");
        check(ParkRadarMath.nearest(new int[]{N, N, N, N}) == N && ParkRadarMath.nearest(null) == N, "nearest ว่าง = NONE");
        check(ParkRadarMath.nearestOf(72, new int[]{50, N, N, N}) == 72, "nearestOf: pdc ก่อน");
        check(ParkRadarMath.nearestOf(N, new int[]{50, N, 40, N}) == 40, "nearestOf: ไม่มี pdc ใช้เซนเซอร์");
        // gear / poll
        check(ParkRadarMath.shouldPoll(2, null) && ParkRadarMath.shouldPoll(4, 50.0), "poll: R / P");
        check(ParkRadarMath.shouldPoll(8, 5.0) && ParkRadarMath.shouldPoll(1, 0.0), "poll: ช้า < 10");
        check(!ParkRadarMath.shouldPoll(8, 10.0) && !ParkRadarMath.shouldPoll(8, 60.0), "ไม่ poll: D ที่ >= 10");
        check(!ParkRadarMath.shouldPoll(null, null) && !ParkRadarMath.shouldPoll(8, null), "ไม่ poll: ไม่รู้ค่า");
        check(ParkRadarMath.shouldPoll(null, 3.0), "poll: เกียร์ไม่รู้แต่ช้า");
        check(ParkRadarMath.mustClose(2) && !ParkRadarMath.mustClose(4) && !ParkRadarMath.mustClose(8) && !ParkRadarMath.mustClose(null), "mustClose เฉพาะ R");
        System.out.println(fail == 0 ? "ผ่านทั้งหมด" : ("ล้มเหลว " + fail));
        System.exit(fail == 0 ? 0 : 1);
    }
}
