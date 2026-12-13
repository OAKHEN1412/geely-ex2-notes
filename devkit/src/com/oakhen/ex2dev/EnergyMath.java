package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * คณิตของหน้า "พลังงาน" (Java ล้วน ไม่พึ่ง Android — ทดสอบบนคอมได้: bash devkit/test/run_energy_test.sh)
 *  - ตัวอย่าง (Sample) จาก EnergyLog: เวลา, ไมล์รวม, แบต %, ความเร็ว, ระยะที่รถบอก, แอร์, อุณหภูมิที่ตั้ง, กำลังขับไหม
 *  - การขับ (Segment) = ตัวอย่าง drive ต่อเนื่อง ห่างกันไม่เกิน 10 นาที
 *  - Wh/km = %แบตที่ลด × ความจุ ÷ ระยะ · แบตจากรถเป็นจำนวนเต็ม % → วัดจาก "ขอบ" (ตัวอย่างแรกหลังเลขแบตเปลี่ยน)
 *    ทั้งสองปลายหน้าต่าง ทำให้ค่าคลาดจากการปัดเศษหักล้างกัน · หน้าต่างสั้น/แบตลดน้อยเกินไป = ไม่ใช้
 *  - ช่วงจอด: แบตขึ้น (ชาร์จ) หรือลด > 1% = ไม่นับ · ลด ≤ 1% ถือเป็นเศษจากการขับ (ปัดเลขข้ามขั้นตอนจอด)
 *  - ระยะคาดการณ์ = kWh ที่เหลือ ÷ Wh/km ล่าสุด (ผสม 50 km กับ 200 km) · ข้อมูลน้อย = บอกความมั่นใจต่ำ
 *  - แอร์กินไฟ = เวลาเปิดแอร์ตอนขับ × กำลังแอร์โดยประมาณ (~1 kW ที่ 24 °C) ÷ พลังงานที่ใช้จริง — เป็นค่าประมาณ
 */
final class EnergyMath {
    static final long GAP_MS = 10 * 60 * 1000L;          // ห่างเกินนี้ = คนละการขับ
    static final long MAX_STEP_MS = 120000;               // เวลาต่อหนึ่งช่วงสูงสุด (กันช่องว่างทำ % เวลาแอร์เพี้ยน)
    static final double MAX_STEP_KM = 20;                 // ไมล์กระโดดเกินนี้ในช่วงเดียว = ค่าเพี้ยน
    static final double MIN_WHKM = 50, MAX_WHKM = 400;    // นอกช่วงนี้ = ข้อมูลผิดปกติ
    static final double DEFAULT_WHKM = 130;               // ไม่มีข้อมูลเลย — EX2 ขับจริงทั่วไปราว 120–150 Wh/km
    static final double AC_KW_AT_24 = 1.0;                // กำลังแอร์เฉลี่ยโดยประมาณที่ตั้ง 24 °C

    /** ความจุแบตที่ใช้งานได้ตั้งด้วยปุ่ม −/+: ขั้น 0.5 kWh ในช่วง CAP_MIN..CAP_MAX (dir 0 = แค่บีบเข้าขอบเขต ไม่ปัดค่า เช่น 39.4 ยังเป็น 39.4) */
    static final float CAP_MIN = 20f, CAP_MAX = 100f, CAP_STEP = 0.5f;

    static float stepCapacity(float cur, int dir) {
        if (Float.isNaN(cur) || Float.isInfinite(cur)) cur = 39.4f;
        float v = dir == 0 ? cur : Math.round(cur / CAP_STEP) * CAP_STEP + dir * CAP_STEP;
        return Math.max(CAP_MIN, Math.min(CAP_MAX, v));
    }

    static final class Sample {
        long t;                                           // ms
        double odo = Double.NaN, soc = Double.NaN, kmh = Double.NaN, range = Double.NaN, temp = Double.NaN;
        int ac = -1;                                      // -1 ไม่รู้, 0 ปิด, 1 เปิด
        boolean drive;

        /** บรรทัดในไฟล์: วินาที,ไมล์,แบต,ความเร็ว,ระยะรถ,แอร์,อุณหภูมิ,ขับ (ค่าที่อ่านไม่ได้ = ว่าง) */
        String csv() {
            return (t / 1000) + "," + f(odo, 1) + "," + f(soc, 1) + "," + f(kmh, 0) + "," + f(range, 0) + ","
                    + (ac < 0 ? "" : String.valueOf(ac)) + "," + f(temp, 1) + "," + (drive ? 1 : 0);
        }

        /** null = บรรทัดเสีย (เช่นเขียนไม่จบตอนไฟดับ) */
        static Sample parse(String line) {
            if (line == null) return null;
            String[] p = line.split(",", -1);
            if (p.length != 8) return null;
            try {
                Sample s = new Sample();
                s.t = Long.parseLong(p[0].trim()) * 1000L;
                s.odo = d(p[1]); s.soc = d(p[2]); s.kmh = d(p[3]); s.range = d(p[4]);
                s.ac = p[5].isEmpty() ? -1 : Integer.parseInt(p[5]);
                s.temp = d(p[6]);
                if (!p[7].equals("1") && !p[7].equals("0")) return null;
                s.drive = p[7].equals("1");
                return s.t > 0 ? s : null;
            } catch (Throwable e) { return null; }
        }

        private static double d(String v) { return v.isEmpty() ? Double.NaN : Double.parseDouble(v); }
        private static String f(double v, int dec) {
            if (Double.isNaN(v) || Double.isInfinite(v)) return "";
            return dec == 0 ? String.valueOf(Math.round(v)) : String.format(Locale.US, "%." + dec + "f", v);
        }
    }

    /** การขับหนึ่งครั้ง: ตัวอย่าง [from, to] (รวมปลาย) */
    static final class Segment {
        int from, to;
        long start, end;
        double km, socStart = Double.NaN, socEnd = Double.NaN;
        double whkm = Double.NaN;      // NaN = สั้น/ข้อมูลไม่พอ
        boolean edge;                  // วัดแบบขอบต่อขอบ (แม่นกว่า)
        double acShare = Double.NaN;   // สัดส่วนเวลาที่แอร์เปิด
    }

    /** ผลของหน้าต่างระยะล่าสุด */
    static final class Window {
        double km, socDrop, kwh;
        boolean edgeNew, edgeOld, valid;
        long acOnMs, acKnownMs;
        double acKwh;
        double whkm() { return km > 0 ? kwh * 1000 / km : Double.NaN; }
    }

    static final class Summary {
        double capacity, soc = Double.NaN, carRange = Double.NaN;
        Window w50, w200;
        double consWhKm = DEFAULT_WHKM;
        String source = "default";     // log / trips / default
        String confidence = "low";     // high / mid / low
        String note = "";
        double basisKm;
        double predRange = Double.NaN;
        double acTimeShare = Double.NaN, acEnergyShare = Double.NaN, acGainKm = Double.NaN;
        List<Segment> segments = new ArrayList<Segment>();
        Segment drive;                 // การขับตอนนี้/ล่าสุด
        boolean driveActive;
        double[] driveKm = new double[0], driveSoc = new double[0];
        int samples;

        /** ระยะเต็มแบตตามการขับจริง (ให้ TripPlanner) · ข้อมูลไม่พอ = -1 */
        double fullRangeKm() {
            if (source.equals("default") || confidence.equals("low") || !(consWhKm > 0)) return -1;
            return capacity * 1000 / consWhKm;
        }
    }

    private EnergyMath() {}

    // ---------- แบ่งการขับ ----------

    static List<Segment> segments(List<Sample> s) {
        List<Segment> out = new ArrayList<Segment>();
        Segment cur = null;
        for (int i = 0; i < s.size(); i++) {
            Sample x = s.get(i);
            boolean cont = cur != null && x.drive && x.t - s.get(i - 1).t <= GAP_MS && s.get(i - 1).drive
                    && !(ok(x.odo) && ok(s.get(cur.to).odo) && x.odo < s.get(cur.to).odo - 0.05);   // ไมล์ถอยหลัง = ข้อมูลใหม่
            if (cont) { cur.to = i; continue; }
            if (cur != null) out.add(finish(s, cur));
            cur = null;
            if (x.drive) { cur = new Segment(); cur.from = cur.to = i; }
        }
        if (cur != null) out.add(finish(s, cur));
        return out;
    }

    private static Segment finish(List<Sample> s, Segment g) {
        g.start = s.get(g.from).t; g.end = s.get(g.to).t;
        double km = 0; long on = 0, known = 0;
        for (int i = g.from + 1; i <= g.to; i++) {
            double dk = stepKm(s.get(i - 1), s.get(i));
            if (dk > 0) km += dk;
            long dt = Math.min(MAX_STEP_MS, s.get(i).t - s.get(i - 1).t);
            int ac = s.get(i - 1).ac;
            if (ac >= 0 && dt > 0) { known += dt; if (ac == 1) on += dt; }
        }
        g.km = km;
        g.acShare = known > 0 ? (double) on / known : Double.NaN;
        for (int i = g.from; i <= g.to; i++) if (ok(s.get(i).soc)) { g.socStart = s.get(i).soc; break; }
        for (int i = g.to; i >= g.from; i--) if (ok(s.get(i).soc)) { g.socEnd = s.get(i).soc; break; }
        return g;
    }

    /** Wh/km ของการขับหนึ่งครั้ง: ขอบแรก → ขอบสุดท้าย (แม่น) · ไม่งั้นต้น → ท้าย ถ้ายาวพอ */
    static void tripConsumption(List<Sample> s, Segment g, double cap) {
        int a = -1, b = -1;
        for (int i = g.from + 1; i <= g.to; i++) {
            if (isEdge(s, i, g.from)) { if (a < 0) a = i; b = i; }
        }
        if (a >= 0 && b > a && ok(s.get(a).odo) && ok(s.get(b).odo)) {
            double km = s.get(b).odo - s.get(a).odo, drop = s.get(a).soc - s.get(b).soc;
            if (km >= 2 && drop >= 1) {
                double w = drop / 100 * cap * 1000 / km;
                if (w >= MIN_WHKM && w <= MAX_WHKM) { g.whkm = w; g.edge = true; return; }
            }
        }
        if (g.km >= 8 && ok(g.socStart) && ok(g.socEnd)) {
            double w = (g.socStart - g.socEnd) / 100 * cap * 1000 / g.km;
            if (w >= MIN_WHKM && w <= MAX_WHKM) g.whkm = w;
        }
    }

    // ---------- หน้าต่างระยะล่าสุด ----------

    /**
     * เดินย้อนจากตัวอย่างล่าสุด สะสมระยะ/แบตที่ลด จนครบ windowKm แล้วเลยไปจนถึงขอบแบต (ไม่เกิน 1.6 เท่า)
     * ปลายใหม่เริ่มที่ขอบแบตล่าสุด · ข้ามช่วงจอดที่ชาร์จหรือแบตลดเกิน 1%
     */
    static Window recent(List<Sample> s, List<Segment> segs, double windowKm, double cap) {
        Window w = new Window();
        if (segs.isEmpty()) return w;
        int gi = segs.size() - 1;
        Segment g = segs.get(gi);
        // ปลายใหม่: ขอบล่าสุดในการขับล่าสุดที่มีขอบ (ถ้าไม่มีเลยใช้ตัวอย่างล่าสุด)
        int k = g.to;
        for (int i = g.to; i > g.from; i--) if (isEdge(s, i, g.from)) { k = i; w.edgeNew = true; break; }
        while (true) {
            // ช่วงภายในการขับ: k-1 → k
            while (k > g.from) {
                Sample p = s.get(k - 1), c = s.get(k);
                double dk = stepKm(p, c);
                if (dk > 0) w.km += dk;
                if (ok(p.soc) && ok(c.soc)) w.socDrop += p.soc - c.soc;
                long dt = Math.min(MAX_STEP_MS, c.t - p.t);
                if (p.ac >= 0 && dt > 0) {
                    w.acKnownMs += dt;
                    if (p.ac == 1) { w.acOnMs += dt; w.acKwh += acKw(p.temp) * dt / 3600000.0; }
                }
                k--;
                if (w.km >= windowKm && isEdge(s, k, g.from)) { w.edgeOld = true; return done(w, windowKm, cap); }
                if (w.km >= windowKm * 1.6) return done(w, windowKm, cap);
            }
            if (--gi < 0) break;
            Segment older = segs.get(gi);
            // ช่วงจอดระหว่างการขับ: นับเฉพาะแบตลด ≤ 1% (เศษจากการปัด) และจอดไม่เกิน 2 ชม.
            Sample a = s.get(older.to), b = s.get(g.from);
            if (ok(a.soc) && ok(b.soc)) {
                double drop = a.soc - b.soc;
                if (drop >= 0 && drop <= 1.0 && b.t - a.t <= 2 * 3600000L) {
                    w.socDrop += drop;
                    double dk = stepKm(a, b);
                    if (dk > 0 && dk < 2) w.km += dk;
                }
            }
            g = older;
            k = g.to;
            if (w.km >= windowKm && isEdge(s, k, g.from)) { w.edgeOld = true; return done(w, windowKm, cap); }
        }
        return done(w, windowKm, cap);
    }

    private static Window done(Window w, double windowKm, double cap) {
        w.kwh = Math.max(0, w.socDrop) / 100 * cap;
        double minKm = Math.min(20, windowKm * 0.4);
        double minDrop = w.edgeNew && w.edgeOld ? 2 : 4;   // ไม่ได้วัดขอบต่อขอบ → ต้องแบตลดมากกว่าเพื่อกลบเศษ ±1%
        double wh = w.whkm();
        w.valid = w.km >= minKm && w.socDrop >= minDrop && wh >= MIN_WHKM && wh <= MAX_WHKM;
        return w;
    }

    /** Wh/km จากบันทึกทริปเดิม (trips.csv) ย้อนจากทริปล่าสุดจนครบ windowKm · ไม่พอ = NaN · ใช้ตอนยังไม่มีข้อมูล EnergyLog */
    static double fromTrips(double[] km, double[] socStart, double[] socEnd, double cap, double windowKm, double[] outKm) {
        double sumKm = 0, drop = 0;
        for (int i = km.length - 1; i >= 0 && sumKm < windowKm; i--) {
            if (socStart[i] < 0 || socEnd[i] < 0 || km[i] <= 0) continue;
            sumKm += km[i]; drop += socStart[i] - socEnd[i];
        }
        if (outKm != null && outKm.length > 0) outKm[0] = sumKm;
        if (sumKm < 30 || drop < 3) return Double.NaN;
        double w = drop / 100 * cap * 1000 / sumKm;
        return w >= MIN_WHKM && w <= MAX_WHKM ? w : Double.NaN;
    }

    // ---------- สรุป ----------

    /**
     * @param socNow แบตตอนนี้ (NaN = ใช้ค่าล่าสุดในบันทึก) · carRange ระยะที่รถบอก (NaN = ใช้ค่าล่าสุดในบันทึก)
     * @param trips  {km[], socStart[], socEnd[]} จาก trips.csv หรือ null
     */
    static Summary summarize(List<Sample> s, double cap, double socNow, double carRange, double[][] trips, long now) {
        Summary r = new Summary();
        r.capacity = cap;
        r.samples = s.size();
        r.soc = socNow; r.carRange = carRange;
        for (int i = s.size() - 1; i >= 0 && (!ok(r.soc) || !ok(r.carRange)); i--) {
            if (!ok(r.soc) && ok(s.get(i).soc)) r.soc = s.get(i).soc;
            if (!ok(r.carRange) && ok(s.get(i).range) && now - s.get(i).t < 6 * 3600000L) r.carRange = s.get(i).range;
        }
        List<Segment> segs = segments(s);
        for (Segment g : segs) tripConsumption(s, g, cap);
        r.segments = segs;
        r.w50 = recent(s, segs, 50, cap);
        r.w200 = recent(s, segs, 200, cap);

        if (r.w50.valid && r.w200.valid) { r.consWhKm = 0.5 * r.w50.whkm() + 0.5 * r.w200.whkm(); r.basisKm = r.w200.km; r.source = "log"; }
        else if (r.w200.valid) { r.consWhKm = r.w200.whkm(); r.basisKm = r.w200.km; r.source = "log"; }
        else if (r.w50.valid) { r.consWhKm = r.w50.whkm(); r.basisKm = r.w50.km; r.source = "log"; }
        else if (trips != null) {
            double[] k = new double[1];
            double w = fromTrips(trips[0], trips[1], trips[2], cap, 200, k);
            if (ok(w)) { r.consWhKm = w; r.basisKm = k[0]; r.source = "trips"; }
        }
        if (r.source.equals("log")) r.confidence = r.basisKm >= 150 ? "high" : r.basisKm >= 40 ? "mid" : "low";
        else if (r.source.equals("trips")) r.confidence = r.basisKm >= 100 ? "mid" : "low";
        r.note = r.source.equals("default")
                ? "ข้อมูลยังน้อย — ใช้ค่าทั่วไป " + Math.round(DEFAULT_WHKM) + " Wh/km (ขับอีกสัก 20–50 km จะแม่นขึ้น)"
                : r.source.equals("trips")
                ? String.format(Locale.US, "จากบันทึกทริป %.0f km ล่าสุด (ยังไม่มีข้อมูลละเอียดพอ)", r.basisKm)
                : String.format(Locale.US, "จากการขับจริง %.0f km ล่าสุด%s", r.basisKm,
                    r.confidence.equals("low") ? " — ข้อมูลยังน้อย ค่าอาจแกว่ง" : "");
        if (ok(r.soc) && r.consWhKm > 0) r.predRange = Math.max(0, r.soc) / 100 * cap * 1000 / r.consWhKm;

        // แอร์: ใช้หน้าต่าง 200 km (ถ้ามี) ไม่งั้น 50 km
        Window aw = r.w200.acKnownMs > 0 ? r.w200 : r.w50;
        if (aw.acKnownMs > 60000) r.acTimeShare = (double) aw.acOnMs / aw.acKnownMs;
        if (aw.valid && aw.kwh > 0.5) {
            r.acEnergyShare = Math.max(0, Math.min(0.5, aw.acKwh / aw.kwh));
            if (ok(r.predRange)) r.acGainKm = r.predRange * r.acEnergyShare / (1 - r.acEnergyShare);
        }

        // การขับตอนนี้/ล่าสุด
        if (!segs.isEmpty()) {
            Segment last = segs.get(segs.size() - 1);
            r.drive = last;
            r.driveActive = last.to == s.size() - 1 && now - last.end < GAP_MS;
            int n = last.to - last.from + 1, step = Math.max(1, (n + 199) / 200);
            List<double[]> pts = new ArrayList<double[]>();
            double km = 0, odo0 = Double.NaN;
            for (int i = last.from; i <= last.to; i++) {
                Sample x = s.get(i);
                if (i > last.from) { double dk = stepKm(s.get(i - 1), x); if (dk > 0) km += dk; }
                if (Double.isNaN(odo0) && ok(x.odo)) odo0 = x.odo;
                if (ok(x.soc) && ((i - last.from) % step == 0 || i == last.to)) pts.add(new double[]{km, x.soc});
            }
            r.driveKm = new double[pts.size()]; r.driveSoc = new double[pts.size()];
            for (int i = 0; i < pts.size(); i++) { r.driveKm[i] = pts.get(i)[0]; r.driveSoc[i] = pts.get(i)[1]; }
        }
        return r;
    }

    // ---------- ตัวช่วย ----------

    /** ตัวอย่าง i เป็น "ตัวแรกหลังเลขแบตเปลี่ยน" ภายในการขับเดียวกัน (from = ตัวแรกของการขับ) */
    static boolean isEdge(List<Sample> s, int i, int from) {
        if (i <= from) return false;
        double a = s.get(i).soc, p = Double.NaN;
        for (int j = i - 1; j >= from; j--) if (ok(s.get(j).soc)) { p = s.get(j).soc; break; }
        return ok(a) && ok(p) && Math.abs(a - p) >= 0.05;
    }

    static double stepKm(Sample a, Sample b) {
        if (!ok(a.odo) || !ok(b.odo)) return 0;
        double d = b.odo - a.odo;
        return d >= 0 && d <= MAX_STEP_KM ? d : 0;
    }

    /** กำลังแอร์โดยประมาณ (kW) ตามอุณหภูมิที่ตั้ง — เย็นกว่า = กินมากกว่า */
    static double acKw(double temp) {
        if (!ok(temp)) return AC_KW_AT_24;
        return Math.max(0.5, Math.min(1.8, AC_KW_AT_24 + 0.08 * (24 - temp)));
    }

    static boolean ok(double v) { return !Double.isNaN(v) && !Double.isInfinite(v); }
}
