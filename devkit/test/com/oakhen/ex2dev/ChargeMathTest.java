package com.oakhen.ex2dev;

/** ทดสอบ ChargeMath: bash devkit/test/run_chargemath_test.sh */
public class ChargeMathTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static boolean near(double a, double b, double e) { return Math.abs(a - b) <= e; }

    public static void main(String[] a) {
        double cap = 39.4;
        // ETA
        double m = ChargeMath.etaMinutes(20, 80, 7, cap);   // 60% x 39.4 = 23.64 kWh / 7 kW = 202.4 นาที
        check(near(m, 23.64 / 7 * 60, 0.5), "20->80% ที่ 7kW ~ 203 นาที (" + m + ")");
        check(ChargeMath.etaMinutes(85, 80, 7, cap) == 0, "เกินเป้าแล้ว = 0");
        check(ChargeMath.etaMinutes(50, 80, 0, cap) < 0, "kW = 0 -> ไม่รู้");
        check(ChargeMath.etaMinutes(50, 80, Double.NaN, cap) < 0, "kW NaN -> ไม่รู้");
        check(ChargeMath.etaMinutes(50, 80, 7, 0) < 0, "ความจุ 0 -> ไม่รู้");
        check(ChargeMath.etaMinutes(-1, 80, 7, cap) < 0, "soc ผิด -> ไม่รู้");
        double to100 = ChargeMath.etaMinutes(80, 100, 7, cap), lin = 0.2 * cap / 7 * 60;
        check(to100 > lin * 1.5, "80->100 ช้ากว่าเส้นตรงเพราะ taper (" + to100 + " > " + lin + ")");
        check(ChargeMath.etaMinutes(20, 100, 7, cap) > ChargeMath.etaMinutes(20, 80, 7, cap), "ถึง 100 นานกว่าถึง 80");
        check(near(ChargeMath.etaMinutes(10, 50, 7, cap), 0.4 * cap / 7 * 60, 0.5), "ต่ำกว่า 80% ไม่มี taper");
        // format
        check(ChargeMath.formatEta(80).equals("1 ชม. 20 นาที"), "format 80 นาที");
        check(ChargeMath.formatEta(120).equals("2 ชม."), "format 120 นาที");
        check(ChargeMath.formatEta(35.2).equals("36 นาที"), "format ปัดขึ้น");
        check(ChargeMath.formatEta(0).equals("ถึงแล้ว"), "format ถึงแล้ว");
        check(ChargeMath.formatEta(-1).equals("--") && ChargeMath.formatEta(Double.NaN).equals("--"), "format ไม่รู้");
        check(ChargeMath.formatEta(0.2).equals("1 นาที"), "format < 1 นาที");
        // พลังงาน/ค่าไฟ
        check(near(ChargeMath.energyIn(40, 60, cap), 7.88, 0.001), "energyIn 40->60");
        check(ChargeMath.energyIn(60, 40, cap) == 0 && ChargeMath.energyIn(-1, 40, cap) == 0, "energyIn ลด/ผิด = 0");
        check(near(ChargeMath.cost(10, 5), 50, 1e-9) && ChargeMath.cost(-1, 5) == 0 && ChargeMath.cost(10, 0) == 0, "cost");
        check(ChargeMath.formatKw(Double.NaN).equals("--") && ChargeMath.formatKw(7.04).equals("7.0"), "formatKw");
        // Tracker: 7kW => 0.0494%/วิ
        ChargeMath.Tracker t = new ChargeMath.Tracker();
        long t0 = 1000000000000L; double soc = 40;
        for (int i = 0; i < 60; i++) t.feed(t0 + i * 1000L, round(soc), 4, null, cap);
        check(!t.charging, "แบตนิ่ง = ไม่ชาร์จ");
        for (int i = 60; i < 60 + 300; i++) { soc += 7.0 / cap * 100 / 3600; t.feed(t0 + i * 1000L, round(soc), 4, null, cap); }
        check(t.charging, "แบตเพิ่ม = ชาร์จ");
        check(near(t.startSoc, 40, 0.15), "startSoc ~40 (" + t.startSoc + ")");
        check(!Double.isNaN(t.kw) && near(t.kw, 7, 1.5), "kW ประเมิน ~7 (" + t.kw + ")");
        t.feed(t0 + 400000L, round(soc), 3, null, cap);
        check(!t.charging && Double.isNaN(t.kw), "ออกจาก P = จบ");
        // หยุดเพิ่ม 5 นาที
        t = new ChargeMath.Tracker(); soc = 40;
        for (int i = 0; i < 200; i++) { soc += 0.02; t.feed(t0 + i * 1000L, round(soc), null, null, cap); }
        check(t.charging, "gear null ชาร์จได้");
        for (int i = 200; i < 200 + 320; i++) t.feed(t0 + i * 1000L, round(soc), null, null, cap);
        check(!t.charging, "แบตไม่เพิ่ม 5 นาที = หยุด");
        t.feed(t0 + 900000L, null, 4, null, cap);
        check(true, "soc null ไม่ crash");
        t = new ChargeMath.Tracker(); soc = 40;
        for (int i = 0; i < 100; i++) { soc += 0.03; t.feed(t0 + i * 1000L, round(soc), 4, 11.0, cap); }
        check(t.charging && t.kw == 11.0, "kwDirect ใช้แทน");
        System.out.println(fail == 0 ? "ผ่านทั้งหมด" : "FAIL " + fail);
        if (fail != 0) System.exit(1);
    }
    static double round(double v) { return Math.round(v * 10) / 10.0; }
}
