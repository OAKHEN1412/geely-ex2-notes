package com.oakhen.ex2dev;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/** ทดสอบ EnergyTail บนคอม: bash devkit/test/run_energytail_test.sh */
public class EnergyTailTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static final long KEEP = 30L * 24 * 3600 * 1000, NOW = 1_800_000_000_000L;

    static String line(long sec, double soc) { return sec + ",100.0," + soc + ",50,200,1,25.0,1"; }

    static void write(File f, String s, boolean append) throws Exception {
        FileOutputStream o = new FileOutputStream(f, append);
        try { o.write(s.getBytes("UTF-8")); } finally { o.close(); }
    }

    public static void main(String[] a) throws Exception {
        File f = File.createTempFile("energy", ".csv");
        f.deleteOnExit();
        long t0 = NOW / 1000 - 3600;

        System.out.println("1) อ่านครั้งแรกทั้งไฟล์ แล้วอ่านเฉพาะส่วนต่อท้าย");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 1000; i++) b.append(line(t0 + i * 3, 80 - i * 0.01)).append('\n');
        write(f, b.toString(), false);
        long size1 = f.length();
        EnergyTail t = new EnergyTail();
        List<EnergyMath.Sample> r = t.read(f, 0, 0, NOW, KEEP);
        check(r.size() == 1000 && t.bytesRead == size1 && t.fullReads == 1, "ครั้งแรก 1000 แถว อ่าน " + t.bytesRead + " ไบต์ (ทั้งไฟล์)");
        r = t.read(f, 0, 0, NOW, KEEP);
        check(r.size() == 1000 && t.bytesRead == size1, "ไฟล์ไม่เปลี่ยน = ไม่อ่านเพิ่ม");
        write(f, line(t0 + 3000, 70) + "\n" + line(t0 + 3003, 69.9) + "\n", true);
        r = t.read(f, 0, 0, NOW, KEEP);
        long added = f.length() - size1;
        check(r.size() == 1002 && t.bytesRead == size1 + added && t.fullReads == 1, "ต่อท้าย 2 แถว อ่านเพิ่มเฉพาะ " + added + " ไบต์");
        check(r.get(1001).soc == 69.9, "แถวสุดท้ายถูก");

        System.out.println("2) บรรทัดท้ายค้าง (ไฟดับ/กำลังเขียน) ไม่นับ จนกว่าจะจบ");
        String part = line(t0 + 3006, 69.8);
        write(f, part.substring(0, 10), true);
        r = t.read(f, 0, 0, NOW, KEEP);
        check(r.size() == 1002, "ครึ่งบรรทัด ยังไม่นับ");
        write(f, part.substring(10) + "\n", true);
        r = t.read(f, 0, 0, NOW, KEEP);
        check(r.size() == 1003 && r.get(1002).soc == 69.8, "เติมจบบรรทัดแล้วนับ 1 แถว (ไม่ซ้ำ/ไม่เสีย)");

        System.out.println("3) บรรทัดเสีย + นาฬิกาถอยหลัง ถูกข้าม");
        write(f, "xxx,yyy\n" + line(t0 + 10, 50) + "\n" + line(t0 + 3009, 69.7) + "\n", true);
        r = t.read(f, 0, 0, NOW, KEEP);
        check(r.size() == 1004 && r.get(1003).soc == 69.7, "ข้ามเสีย+ถอยหลัง เหลือ +1");

        System.out.println("4) since กรอง · ไฟล์หด/gen เปลี่ยน (compact) อ่านใหม่ทั้งไฟล์");
        check(t.read(f, 0, (t0 + 3000) * 1000L, NOW, KEEP).size() == 4, "since = t0+3000 ได้ 4 แถว");
        write(f, line(t0 + 100, 79) + "\n" + line(t0 + 103, 78.9) + "\n", false);
        long fr = t.fullReads;
        r = t.read(f, 1, 0, NOW, KEEP);
        check(r.size() == 2 && t.fullReads == fr + 1, "ไฟล์ถูกเขียนทับ (gen 1) → 2 แถว อ่านใหม่");
        write(f, line(t0 + 106, 78.8) + "\n", true);
        check(t.read(f, 1, 0, NOW, KEEP).size() == 3, "ต่อท้ายต่อได้");
        write(f, line(t0 + 200, 77) + "\n", false);   // ไฟล์สั้นลงโดยไม่เปลี่ยน gen
        r = t.read(f, 1, 0, NOW, KEEP);
        check(r.size() == 1 && r.get(0).soc == 77, "ไฟล์สั้นกว่า offset → อ่านใหม่");

        System.out.println("5) ไฟล์หาย / ของเก่าเกิน 30 วันถูกทิ้ง");
        write(f, line(NOW / 1000 - 40L * 86400, 90) + "\n" + line(NOW / 1000 - 100, 60) + "\n", false);
        r = t.read(f, 2, 0, NOW, KEEP);
        check(r.size() == 1 && r.get(0).soc == 60, "ตัวอย่าง 40 วันก่อนถูกทิ้ง");
        f.delete();
        check(t.read(f, 2, 0, NOW, KEEP).isEmpty(), "ไม่มีไฟล์ = ว่าง ไม่พัง");

        System.out.println(fail == 0 ? "PASS" : "FAIL " + fail);
        if (fail != 0) System.exit(1);
    }
}
