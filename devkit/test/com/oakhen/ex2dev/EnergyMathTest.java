package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;

/** ทดสอบ EnergyMath บนคอม: bash devkit/test/run_energy_test.sh */
public class EnergyMathTest {
    static int fail;
    static final double CAP = 39.4;

    static void check(String name, boolean ok, String detail) {
        if (!ok) fail++;
        System.out.println((ok ? "ok   " : "FAIL ") + name + "  " + detail);
    }

    static void near(String name, double got, double want, double tolFrac) {
        boolean ok = !Double.isNaN(got) && Math.abs(got - want) <= Math.abs(want) * tolFrac;
        check(name, ok, String.format("ได้ %.2f ต้องได้ %.2f ±%.0f%%", got, want, tolFrac * 100));
    }

    /** เครื่องจำลองแบบเดียวกับ EnergyLog: tick 5 วิ, เก็บทุก 30 วิ หรือเมื่อเลขแบตเปลี่ยน · แบตจากรถเป็นจำนวนเต็ม */
    static final class Sim {
        final List<EnergyMath.Sample> out = new ArrayList<EnergyMath.Sample>();
        long t = 1_700_000_000_000L; double odo = 10000, soc = 80.6; boolean round;
        double lastSoc = Double.NaN; long lastWrite; boolean lastDrive;
        Sim(boolean round) { this.round = round; }
        double shown() { return round ? Math.round(soc) : Math.floor(soc); }

        void drive(double km, double kmh, double whkm, int ac, double temp) {
            long ticks = Math.round(km / kmh * 3600 / 5);
            for (long i = 0; i < ticks; i++) {
                t += 5000;
                double dk = kmh * 5 / 3600.0;
                odo += dk; soc -= dk * whkm / 1000 / CAP * 100;
                sample(true, kmh, ac, temp, 30000);
            }
        }

        void park(long ms, double socChange) {
            long ticks = ms / 5000;
            for (long i = 0; i < ticks; i++) { t += 5000; soc += socChange / ticks; sample(false, 0, 0, Double.NaN, 600000); }
        }

        void sample(boolean drive, double kmh, int ac, double temp, long every) {
            double s = shown();
            boolean due = t - lastWrite >= every || drive != lastDrive || (s != lastSoc && (drive || t - lastWrite >= 60000));
            if (!due) return;
            EnergyMath.Sample x = new EnergyMath.Sample();
            x.t = t; x.odo = Math.round(odo * 10) / 10.0; x.soc = s; x.kmh = kmh; x.drive = drive; x.ac = ac; x.temp = temp;
            x.range = s * 3.3;
            // ผ่านรูปแบบไฟล์จริง (ทดสอบ csv/parse ไปด้วย)
            out.add(EnergyMath.Sample.parse(x.csv()));
            lastWrite = t; lastSoc = s; lastDrive = drive;
        }
    }

    public static void main(String[] a) {
        // 1) csv ↔ parse
        EnergyMath.Sample x = new EnergyMath.Sample();
        x.t = 1_733_000_000_000L; x.odo = 12345.6; x.soc = 55; x.drive = true; x.ac = 1;
        String line = x.csv();
        EnergyMath.Sample y = EnergyMath.Sample.parse(line);
        check("csv round-trip", y != null && y.t == x.t && y.odo == 12345.6 && y.soc == 55 && Double.isNaN(y.range) && y.ac == 1 && y.drive && Double.isNaN(y.temp), line);
        check("บรรทัดขาด (ไฟดับ) → null", EnergyMath.Sample.parse("1733000000,12345.6,55") == null, "");
        check("บรรทัดขยะ → null", EnergyMath.Sample.parse("abc,1,2,3,4,5,6,1") == null && EnergyMath.Sample.parse("") == null, "");

        // 2) ขับ 100 km ที่ 140 Wh/km แบตปัดลง → วัดได้ใกล้ 140 แม้แบตเป็นจำนวนเต็ม
        Sim s = new Sim(false);
        s.park(60000, 0);
        s.drive(100, 72, 140, 1, 24);
        s.park(5 * 60000, 0);
        EnergyMath.Summary r = EnergyMath.summarize(s.out, CAP, Double.NaN, Double.NaN, null, s.t);
        near("หน้าต่าง 50 km (ปัดลง)", r.w50.whkm(), 140, 0.03);
        check("หน้าต่าง 50 km ใช้ขอบทั้งสองปลาย", r.w50.valid && r.w50.edgeNew && r.w50.edgeOld, "km=" + String.format("%.1f", r.w50.km));
        near("หน้าต่าง 200 km (มีแค่ 100)", r.w200.whkm(), 140, 0.03);
        check("แหล่ง = log ความมั่นใจกลาง", r.source.equals("log") && r.confidence.equals("mid"), r.source + "/" + r.confidence + " · " + r.note);
        double soc = Math.floor(s.soc);
        near("ระยะคาดการณ์", r.predRange, soc / 100 * CAP * 1000 / 140, 0.04);
        check("การขับ 1 ครั้ง", r.segments.size() == 1, "n=" + r.segments.size());
        near("Wh/km รายทริป (ขอบต่อขอบ)", r.segments.get(0).whkm, 140, 0.03);
        check("กราฟ SoC มีจุด ≤ 201", r.driveKm.length > 10 && r.driveKm.length <= 201, "n=" + r.driveKm.length);
        near("ระยะในกราฟ", r.driveKm[r.driveKm.length - 1], 100, 0.02);
        check("จบแล้ว = ไม่ active", !r.driveActive, "");
        near("แอร์เปิดตลอด = 100% เวลา", r.acTimeShare, 1.0, 0.001);
        near("แอร์กินไฟ ≈ 1 kW × เวลา ÷ พลังงาน", r.acEnergyShare, (100 / 72.0) * 1.0 / (100 * 0.140), 0.05);
        double full = r.fullRangeKm();
        near("ระยะเต็มแบตให้ TripPlanner", full, CAP * 1000 / 140, 0.03);

        // 3) แบตแบบปัดเศษปกติ + ขับหลายช่วง มีชาร์จคั่น → ไม่นับการชาร์จ
        Sim q = new Sim(true);
        q.drive(40, 50, 120, 0, Double.NaN);
        q.park(3 * 3600000L, 30);      // ชาร์จ +30%
        q.drive(60, 90, 160, 1, 22);
        q.park(20 * 60000L, 0);
        q.drive(80, 90, 160, 0, Double.NaN);
        EnergyMath.Summary r2 = EnergyMath.summarize(q.out, CAP, Double.NaN, Double.NaN, null, q.t);
        check("3 การขับ", r2.segments.size() == 3, "n=" + r2.segments.size());
        near("50 km ล่าสุด = 160", r2.w50.whkm(), 160, 0.04);
        double want200 = (60 * 160.0 + 80 * 160 + 40 * 120) / 180;
        near("200 km (ข้ามการชาร์จ) ≈ ค่าเฉลี่ยถ่วงระยะ", r2.w200.whkm(), want200, 0.05);
        near("Wh/km ทริปแรก", r2.segments.get(0).whkm, 120, 0.06);
        near("แอร์เปิด 60/180 km ของเวลา", r2.acTimeShare, (60 / 90.0) / (40 / 50.0 + 60 / 90.0 + 80 / 90.0), 0.03);

        // 4) ข้อมูลน้อย: ขับ 3 km → ใช้ค่าทั่วไป ความมั่นใจต่ำ · ไม่ให้ TripPlanner
        Sim t = new Sim(false);
        t.drive(3, 40, 150, -1, Double.NaN);
        EnergyMath.Summary r3 = EnergyMath.summarize(t.out, CAP, 50, 160, null, t.t);
        check("หน้าต่างสั้นไม่ใช้", !r3.w50.valid && !r3.w200.valid, "");
        check("ค่าทั่วไป/ต่ำ", r3.source.equals("default") && r3.confidence.equals("low") && r3.consWhKm == EnergyMath.DEFAULT_WHKM, r3.note);
        check("ขับอยู่ = active", r3.driveActive, "");
        check("TripPlanner ไม่ใช้", r3.fullRangeKm() < 0, "");
        near("ระยะคาดการณ์จากค่าทั่วไป", r3.predRange, 0.5 * CAP * 1000 / 130, 0.001);
        check("ระยะรถที่ส่งเข้ามา", r3.carRange == 160, "");
        check("แอร์ไม่รู้ = NaN", Double.isNaN(r3.acTimeShare), "");

        // 5) สำรองจาก trips.csv
        double[][] trips = {{30, 50, 5, 40}, {90, 80, 60, 55}, {83, 61, 59, 46}};
        EnergyMath.Summary r4 = EnergyMath.summarize(t.out, CAP, 50, Double.NaN, trips, t.t);
        double wantT = (7 + 19 + 1 + 9) / 100.0 * CAP * 1000 / 125;
        near("สำรองจากทริป", r4.consWhKm, wantT, 0.001);
        check("แหล่ง trips ความมั่นใจกลาง", r4.source.equals("trips") && r4.confidence.equals("mid"), r4.note);
        check("ทริปที่ไม่มีแบตถูกข้าม", Double.isNaN(EnergyMath.fromTrips(new double[]{100}, new double[]{-1}, new double[]{-1}, CAP, 200, null)), "");

        // 6) ช่องว่าง > 10 นาที แยกการขับ · ไมล์ถอยหลังแยกการขับ
        List<EnergyMath.Sample> g = new ArrayList<EnergyMath.Sample>();
        long t0 = 1_700_000_000_000L;
        g.add(mk(t0, 100, 50, true)); g.add(mk(t0 + 30000, 100.5, 50, true));
        g.add(mk(t0 + 30000 + 11 * 60000, 101, 50, true)); g.add(mk(t0 + 30000 + 11 * 60000 + 30000, 101.5, 49, true));
        g.add(mk(t0 + 30000 + 11 * 60000 + 60000, 50, 49, true));
        check("แยกการขับ (ช่องว่าง/ไมล์ถอย)", EnergyMath.segments(g).size() == 3, "n=" + EnergyMath.segments(g).size());

        // 7) กำลังแอร์ตามอุณหภูมิ
        check("แอร์ 18° กินกว่า 26°", EnergyMath.acKw(18) > EnergyMath.acKw(26) && EnergyMath.acKw(Double.NaN) == EnergyMath.AC_KW_AT_24, "");

        // ปุ่ม −/+ ตั้งความจุ (EnergyPage)
        check("cap ไม่แตะค่าเดิมถ้าไม่กด", EnergyMath.stepCapacity(39.4f, 0) == 39.4f, "39.4 → " + EnergyMath.stepCapacity(39.4f, 0));
        check("cap + จากค่าที่ไม่ลงขั้น", EnergyMath.stepCapacity(39.4f, 1) == 40.0f, "39.4 + → " + EnergyMath.stepCapacity(39.4f, 1));
        check("cap − จากค่าที่ไม่ลงขั้น", EnergyMath.stepCapacity(39.4f, -1) == 39.0f, "39.4 − → " + EnergyMath.stepCapacity(39.4f, -1));
        check("cap ขั้น 0.5", EnergyMath.stepCapacity(40f, 1) == 40.5f && EnergyMath.stepCapacity(40f, -1) == 39.5f, "40 ± 0.5");
        check("cap ไม่ต่ำกว่า min", EnergyMath.stepCapacity(20f, -1) == 20f && EnergyMath.stepCapacity(3f, 0) == 20f, "20 − = 20, 3 → 20");
        check("cap ไม่เกิน max", EnergyMath.stepCapacity(100f, 1) == 100f && EnergyMath.stepCapacity(500f, 0) == 100f, "100 + = 100, 500 → 100");
        check("cap ค่าเสีย (NaN) → 39.4", EnergyMath.stepCapacity(Float.NaN, 0) == 39.4f, "NaN → " + EnergyMath.stepCapacity(Float.NaN, 0));
        boolean mono = true; float cx = EnergyMath.CAP_MIN;
        for (int i = 0; i < 400; i++) { float cy = EnergyMath.stepCapacity(cx, 1); if (cy < cx) mono = false; cx = cy; }
        check("cap กด + รัว ๆ จบที่ max", mono && cx == EnergyMath.CAP_MAX, "ได้ " + cx);
        System.out.println(fail == 0 ? "ผ่านทั้งหมด" : "ไม่ผ่าน " + fail + " ข้อ");
        System.exit(fail == 0 ? 0 : 1);
    }

    static EnergyMath.Sample mk(long t, double odo, double soc, boolean drive) {
        EnergyMath.Sample s = new EnergyMath.Sample();
        s.t = t; s.odo = odo; s.soc = soc; s.drive = drive;
        return s;
    }
}
