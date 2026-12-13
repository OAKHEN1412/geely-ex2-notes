package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;

/** ทดสอบ ChargeDetect บนคอม: bash devkit/test/run_charge_test.sh */
public class ChargeDetectTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static final long M = 60000;
    static ChargeDetect d;
    static long t;
    static List<Integer> ev = new ArrayList<Integer>();
    static void reset() { d = new ChargeDetect(); t = 1000000000000L; ev.clear(); }
    static void feed(Double soc, Integer gear, int target) { t += M; int e = d.onSample(t, soc, gear, target); if (e != ChargeDetect.NONE) ev.add(e); }
    static int count(int e) { int n = 0; for (int x : ev) if (x == e) n++; return n; }

    public static void main(String[] a) {
        System.out.println("1) จอด P ชาร์จ 40 → 85% (0.3%/นาที) เป้า 80 แล้วเต็มหยุด");
        reset();
        double soc = 40;
        for (int i = 0; i < 10; i++) feed(soc, 4, 80);
        while (soc < 85) { soc += 0.3; feed(soc, 4, 80); }
        for (int i = 0; i < 40; i++) feed(soc, 4, 80);
        check(count(ChargeDetect.STARTED) == 1, "เริ่มชาร์จ 1 ครั้ง");
        check(count(ChargeDetect.TARGET) == 1, "ถึงเป้า 1 ครั้ง");
        check(count(ChargeDetect.FINISHED) == 1, "หยุด/เสร็จ 1 ครั้ง");
        check(ev.size() == 3 && ev.get(0) == ChargeDetect.STARTED && ev.get(1) == ChargeDetect.TARGET && ev.get(2) == ChargeDetect.FINISHED, "ลำดับ เริ่ม→เป้า→เสร็จ");
        check(Math.abs(d.startSoc - 40) < 0.01, "เริ่มที่ 40%");

        System.out.println("2) จอด P แบตลดช้า ๆ (เปิดแอร์) + แกว่ง ±0.1 → ไม่แจ้งอะไร");
        reset();
        soc = 70;
        for (int i = 0; i < 300; i++) { soc -= 0.02; feed(soc + ((i % 2) * 0.1), 4, 80); }
        check(ev.isEmpty(), "ไม่มีเหตุการณ์");

        System.out.println("3) ขับ (เกียร์ D) แบตขึ้นจากรีเจน → ไม่ใช่การชาร์จ");
        reset();
        soc = 50;
        for (int i = 0; i < 30; i++) { soc += 0.2; feed(soc, 8, 80); }
        check(ev.isEmpty(), "ไม่มีเหตุการณ์");

        System.out.println("4) ชาร์จแล้วออกรถกลางทาง → จบรอบเงียบ ๆ");
        reset();
        soc = 30;
        for (int i = 0; i < 20; i++) { soc += 0.3; feed(soc, 4, 80); }
        feed(soc, 8, 80);
        for (int i = 0; i < 40; i++) feed(soc, 8, 80);
        check(count(ChargeDetect.STARTED) == 1 && count(ChargeDetect.FINISHED) == 0, "เริ่ม 1 ไม่มีเสร็จ");
        check(!d.charging, "ไม่อยู่ในสถานะชาร์จ");

        System.out.println("5) เริ่มชาร์จตอนเกินเป้า (85 → 95) → ไม่แจ้งถึงเป้า");
        reset();
        soc = 85;
        for (int i = 0; i < 3; i++) feed(soc, 4, 80);
        while (soc < 95) { soc += 0.3; feed(soc, 4, 80); }
        check(count(ChargeDetect.TARGET) == 0 && count(ChargeDetect.STARTED) == 1, "เริ่ม 1 ไม่มีถึงเป้า");

        System.out.println("6) เป้า 100 → แจ้งเฉพาะเต็ม (ไม่แจ้งถึงเป้า)");
        reset();
        soc = 60;
        feed(soc, 4, 100);
        while (soc < 100) { soc = Math.min(100, soc + 0.5); feed(soc, 4, 100); }
        for (int i = 0; i < 35; i++) feed(soc, 4, 100);
        check(count(ChargeDetect.TARGET) == 0 && count(ChargeDetect.FINISHED) == 1, "เสร็จ 1 ไม่มีถึงเป้า");

        System.out.println("7) จอหลับระหว่างชาร์จ: 40% → ตื่นมา 90% (เกียร์อ่านไม่ได้ = null)");
        reset();
        feed(40.0, 4, 80);
        t += 6 * 3600000L;
        feed(90.0, null, 80);
        feed(90.0, null, 80);
        check(count(ChargeDetect.SLEPT) == 1 && count(ChargeDetect.STARTED) == 0 && count(ChargeDetect.TARGET) == 0, "สรุปครั้งเดียว (ไม่แยกเริ่ม/ถึงเป้า)");
        check(Math.abs(d.sleptFrom - 40) < 0.01 && Math.abs(d.sleptTo - 90) < 0.01, "ชาร์จระหว่างจอหลับ 40 → 90");
        check(d.charging && d.targetSent, "ยังถือว่าชาร์จอยู่ + ไม่แจ้งถึงเป้าซ้ำ");
        for (int i = 0; i < 40; i++) feed(90.0, null, 80);
        check(count(ChargeDetect.FINISHED) == 1 && ev.size() == 2, "หลังนั้นนิ่ง 30 นาที = เสร็จ 1 ครั้ง (รวมสองเหตุการณ์)");

        System.out.println("7b) จอหลับ แบตเพิ่มไม่ถึง 1.5% / หลับสั้นกว่า 5 นาที → ไม่สรุป");
        reset();
        feed(40.0, 4, 80);
        t += 3600000L;
        feed(40.8, null, 80);
        check(ev.isEmpty(), "เพิ่ม 0.8% ตอนหลับ = เงียบ");
        reset();
        feed(40.0, 4, 80);
        t += 3 * M;
        feed(42.0, 4, 80);
        check(count(ChargeDetect.SLEPT) == 0, "ช่องว่าง 4 นาที (< 5) ไม่ใช่การหลับ");

        System.out.println("7c) ชาร์จอยู่แล้วจอหลับ → ตื่นมาเพิ่ม 60 → 75 (เป้า 80) สรุปจากค่าก่อนหลับ");
        reset();
        soc = 60;
        feed(soc, 4, 80);
        for (int i = 0; i < 8; i++) { soc += 0.3; feed(soc, 4, 80); }
        double before = soc;
        t += 2 * 3600000L;
        feed(75.0, null, 80);
        check(count(ChargeDetect.STARTED) == 1 && count(ChargeDetect.SLEPT) == 1, "เริ่ม 1 + สรุปหลับ 1");
        check(Math.abs(d.sleptFrom - before) < 0.01 && Math.abs(d.sleptTo - 75) < 0.01, "จาก " + before + " → 75");
        check(!d.targetSent, "ยังไม่ถึงเป้า 80 → ยังแจ้งถึงเป้าได้ทีหลัง");
        while (soc < 82) { soc = Math.max(soc, 75) + 0.3; feed(soc, 4, 80); }
        check(count(ChargeDetect.TARGET) == 1, "ถึงเป้าตอนตื่น แจ้ง 1 ครั้ง");

        System.out.println("7d) หลับ + ออกขับ (เกียร์ D ตอนตื่น) → ไม่สรุป");
        reset();
        feed(40.0, 4, 80);
        t += 3600000L;
        feed(60.0, 8, 80);
        check(ev.isEmpty(), "ขับอยู่ = ไม่ใช่การชาร์จ");

        System.out.println("8) save/load คงสถานะ");
        reset();
        soc = 50;
        feed(soc, 4, 80);
        for (int i = 0; i < 8; i++) { soc += 0.3; feed(soc, 4, 80); }
        ChargeDetect l = ChargeDetect.load(d.save());
        check(l.charging == d.charging && Math.abs(l.startSoc - d.startSoc) < 0.05 && l.riseAt == d.riseAt, "ค่าเท่ากันหลังโหลด");
        check(ChargeDetect.load("พัง").baseSoc < 0, "ข้อมูลเสีย → เริ่มใหม่");
        check(Math.abs(l.lastSoc - d.lastSoc) < 0.05 && l.lastAt == d.lastAt, "lastSoc/lastAt คงอยู่หลังโหลด");
        check(ChargeDetect.load("true,false,50.0,52.0,50.0,1,2,3").lastSoc < 0, "สถานะเก่า (8 ฟิลด์) โหลดได้");

        System.out.println(fail == 0 ? "\nผ่านทั้งหมด" : "\nไม่ผ่าน " + fail + " ข้อ");
        if (fail > 0) System.exit(1);
    }
}
