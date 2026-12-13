package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;

/**
 * คำนวณหน้าชาร์จ (Java ล้วน ไม่พึ่ง Android — ทดสอบบนคอม: devkit/test/run_chargemath_test.sh)
 *  - etaMinutes/formatEta: เวลาถึงเป้า % จากกำลังชาร์จ (kW) มี taper หลัง 80%
 *  - energyIn/cost: kWh ที่เข้าแบตรอบนี้ (จาก %แบตที่เพิ่ม × ความจุ) และค่าไฟ
 *  - Tracker: ตัวประเมินสถานะ "กำลังชาร์จ" + kW สด จากแบต % ที่ป้อนเป็นระยะ (รถยังไม่มี property กำลังชาร์จที่ยืนยันแล้ว)
 */
final class ChargeMath {
    static final double TAPER_FROM = 80;        // % ที่เริ่มชาร์จช้าลง
    static final double TAPER_END_FACTOR = 0.25; // ที่ 100% ชาร์จที่ 25% ของกำลังตอนก่อน 80%
    static final double MAX_MIN = 24 * 60;      // เกินนี้ถือว่าไม่สมเหตุสมผล = ไม่รู้

    private ChargeMath() {}

    /** ตัวคูณกำลังที่ SOC นั้น (1.0 ถึง 80% แล้วลดเป็นเส้นตรงถึง 0.25 ที่ 100%) */
    static double factor(double soc) {
        if (soc <= TAPER_FROM) return 1;
        if (soc >= 100) return TAPER_END_FACTOR;
        return 1 - (1 - TAPER_END_FACTOR) * (soc - TAPER_FROM) / (100 - TAPER_FROM);
    }

    /**
     * นาทีที่ต้องชาร์จจาก socPct → targetPct ที่กำลังสด kw (วัดที่ socPct ปัจจุบัน)
     * คืน 0 = ถึงแล้ว · -1 = ไม่รู้ (kw ≤ 0/NaN, ความจุ ≤ 0, soc ไม่ถูกต้อง)
     */
    static double etaMinutes(double socPct, double targetPct, double kw, double capacityKwh) {
        if (Double.isNaN(socPct) || Double.isNaN(targetPct) || socPct < 0 || socPct > 100) return -1;
        if (socPct >= targetPct) return 0;
        if (Double.isNaN(kw) || Double.isInfinite(kw) || kw <= 0 || capacityKwh <= 0) return -1;
        double t = Math.min(100, targetPct);
        double ref = kw / factor(socPct);   // กำลังเต็มช่วงก่อน taper
        double hours = 0, s = socPct;
        while (s < t - 1e-9) {
            double step = Math.min(0.5, t - s);
            double mid = s + step / 2;
            hours += capacityKwh * step / 100.0 / (ref * factor(mid));
            s += step;
        }
        double m = hours * 60;
        return m > MAX_MIN ? -1 : m;
    }

    /** "1 ชม. 20 นาที" / "35 นาที" / "ถึงแล้ว" / "--" (ปัดขึ้นเป็นนาที) */
    static String formatEta(double minutes) {
        if (Double.isNaN(minutes) || minutes < 0) return "--";
        if (minutes <= 0) return "ถึงแล้ว";
        int m = (int) Math.ceil(minutes - 1e-9);
        if (m < 1) m = 1;
        int h = m / 60, r = m % 60;
        if (h == 0) return r + " นาที";
        return r == 0 ? h + " ชม." : h + " ชม. " + r + " นาที";
    }

    /** kWh ที่เข้าแบต = %ที่เพิ่ม × ความจุ (ลดลง/ข้อมูลผิด = 0) — ไม่รวมความสูญเสียที่ที่ชาร์จ */
    static double energyIn(double startSoc, double nowSoc, double capacityKwh) {
        if (startSoc < 0 || nowSoc < 0 || capacityKwh <= 0 || Double.isNaN(startSoc) || Double.isNaN(nowSoc)) return 0;
        return Math.max(0, (nowSoc - startSoc) / 100.0 * capacityKwh);
    }

    static double cost(double kwh, double pricePerKwh) {
        if (kwh <= 0 || pricePerKwh <= 0 || Double.isNaN(kwh) || Double.isNaN(pricePerKwh)) return 0;
        return kwh * pricePerKwh;
    }

    /** "12.3" ; NaN/<=0 = "--" */
    static String formatKw(double kw) {
        if (Double.isNaN(kw) || kw <= 0) return "--";
        return String.format(java.util.Locale.US, "%.1f", kw);
    }

    // =====================================================================================
    /**
     * ประเมินว่ากำลังชาร์จ + kW สดจากแบต % (ป้อนทุก ~1 วิ) · ไม่ thread-safe (ผู้เรียก synchronize)
     *  - เริ่มชาร์จ: จอด P (หรือเกียร์ไม่รู้) แล้วแบตสูงกว่าค่าต่ำสุดในหน้าต่าง 4 นาที ≥ 0.3%
     *  - หยุด: ออกจาก P ทันที · หรือแบตไม่เพิ่มเลย 5 นาที
     *  - kW: (แบตที่เพิ่ม ÷ 100 × ความจุ) ÷ เวลา ในหน้าต่าง 4 นาที เมื่อมีช่วง ≥ 90 วิ (แบตละเอียด 0.1% จึงต้องเฉลี่ยยาว)
     *    ถ้ามี kwDirect (property กำลังชาร์จจริงจากรถ ถ้าวันหนึ่งยืนยันได้) ใช้แทน
     */
    static final class Tracker {
        static final long WINDOW_MS = 240000, MIN_SPAN_MS = 90000, STALL_MS = 300000, KEEP_GAP_MS = 5000;
        static final double RISE_START = 0.3;

        boolean charging;
        double kw = Double.NaN;        // NaN = ยังไม่รู้
        double soc = -1, startSoc = -1;
        long startAt, lastRiseAt;
        private double maxSoc = -1;
        private final List<double[]> win = new ArrayList<double[]>();   // {timeMs, soc}

        void reset() { charging = false; kw = Double.NaN; startSoc = -1; startAt = 0; lastRiseAt = 0; maxSoc = -1; win.clear(); }

        /** soc null = อ่านไม่ได้ (ข้าม) · gear null = ไม่รู้ (ถือว่าจอด) · kwDirect null = ไม่มี · capacityKwh ใช้คำนวณ kW */
        void feed(long now, Double socNow, Integer gear, Double kwDirect, double capacityKwh) {
            if (gear != null && gear != TripState.GEAR_P) { reset(); soc = socNow == null ? soc : socNow; return; }
            if (socNow == null || socNow < 0 || socNow > 100) return;
            soc = socNow;
            if (win.isEmpty() || now - win.get(win.size() - 1)[0] >= KEEP_GAP_MS) win.add(new double[] {now, socNow});
            while (!win.isEmpty() && now - win.get(0)[0] > WINDOW_MS) win.remove(0);
            if (!charging) {
                double min = 101; long minAt = now;
                for (double[] w : win) if (w[1] < min) { min = w[1]; minAt = (long) w[0]; }
                if (socNow - min >= RISE_START) {
                    charging = true; startSoc = min; startAt = minAt; lastRiseAt = now; maxSoc = socNow;
                }
            } else {
                if (socNow > maxSoc + 0.05) { maxSoc = socNow; lastRiseAt = now; }
                if (now - lastRiseAt >= STALL_MS) { reset(); soc = socNow; win.add(new double[] {now, socNow}); return; }
            }
            if (!charging) { kw = Double.NaN; return; }
            if (kwDirect != null && kwDirect > 0) { kw = kwDirect; return; }
            double[] a = win.get(0);
            long span = now - (long) a[0];
            if (span >= MIN_SPAN_MS && capacityKwh > 0) {
                double k = (socNow - a[1]) / 100.0 * capacityKwh / (span / 3600000.0);
                kw = k > 0.05 ? k : Double.NaN;
            }
        }
    }
}
