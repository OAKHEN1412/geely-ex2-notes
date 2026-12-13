package com.oakhen.ex2dev;

/** ทดสอบ IslandMode: bash devkit/test/run_islandmode_test.sh */
public class IslandModeTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static final int NONE = 0, NAV = 2, MUSIC = 4, CHARGE = 3;

    public static void main(String[] a) {
        long t = 1000;
        IslandMode m = new IslandMode();
        check(!m.expanded(), "เริ่ม = หด");
        // เพลงโผล่ครั้งแรก = เหตุการณ์ → ขยาย 4 วิ แล้วหดเอง
        check(m.update(t, MUSIC, "A", true, -1, true) && m.expanded(), "เพลงโผล่ → ขยาย");
        check(!m.update(t + 3000, MUSIC, "A", true, -1, true) && m.expanded(), "3 วิ ยังขยาย");
        check(m.update(t + 4000, MUSIC, "A", true, -1, true) && !m.expanded(), "ครบ 4 วิ → หดเอง");
        check(!m.update(t + 9000, MUSIC, "A", true, -1, true) && !m.expanded(), "เพลงเดิมเล่นต่อ = ไม่ขยายอีก");
        // เปลี่ยนเพลง / หยุด-เล่น
        check(m.update(t + 10000, MUSIC, "B", true, -1, true) && m.expanded(), "เปลี่ยนเพลง → ขยาย");
        m.update(t + 15000, MUSIC, "B", true, -1, true);
        check(!m.expanded(), "หดอีกรอบ");
        check(m.update(t + 16000, MUSIC, "B", false, -1, true) && m.expanded(), "หยุดเล่น → ขยาย");
        m.update(t + 21000, MUSIC, "B", false, -1, true);
        check(m.update(t + 22000, MUSIC, "B", true, -1, true) && m.expanded(), "เริ่มเล่น → ขยาย");
        // เกียร์ R: ไม่ขยายเพราะเหตุการณ์
        IslandMode r = new IslandMode();
        check(!r.update(t, MUSIC, "A", true, -1, false) && !r.expanded(), "เกียร์ R: ไม่ขยาย");
        // นำทาง: ไกลไม่ขยาย (นอกจากโผล่ครั้งแรก) · ข้าม 300 ม. = ขยาย
        IslandMode n = new IslandMode();
        n.update(t, NAV, "เลี้ยวซ้าย", false, 2000, true);   // โผล่
        n.update(t + 5000, NAV, "เลี้ยวซ้าย", false, 1500, true);
        check(!n.expanded(), "นำทางโผล่แล้วหด");
        check(!n.update(t + 6000, NAV, "เลี้ยวซ้าย", false, 800, true), "800 ม. ไม่ขยาย");
        check(n.update(t + 7000, NAV, "เลี้ยวซ้าย", false, 300, true) && n.expanded(), "ถึง 300 ม. → ขยาย");
        n.update(t + 11000, NAV, "เลี้ยวซ้าย", false, 150, true);
        check(!n.expanded(), "หดหลัง 4 วิ");
        check(!n.update(t + 12000, NAV, "เลี้ยวซ้าย", false, 50, true) && !n.expanded(), "ใกล้ขึ้นอีก ไม่ขยายซ้ำ");
        check(n.update(t + 13000, NAV, "เลี้ยวขวา", false, 200, true) && n.expanded(), "คำสั่งเลี้ยวใหม่ตอนใกล้ → ขยาย");
        // แตะแท็บ = ขยาย 6 วิ · ไม่ย่นของเดิมที่ยาวกว่า
        IslandMode k = new IslandMode();
        k.update(t, CHARGE, "", false, -1, true); k.update(t + 4000, CHARGE, "", false, -1, true);
        check(!k.expanded(), "ชาร์จหดแล้ว");
        check(k.expandForTap(t + 5000) && k.expanded(), "แตะ → ขยาย");
        k.update(t + 10000, CHARGE, "", false, -1, true);
        check(k.expanded(), "5 วิหลังแตะ ยังขยาย");
        k.update(t + 11000, CHARGE, "", false, -1, true);
        check(!k.expanded(), "6 วิหลังแตะ → หด");
        // แตะระหว่างขยายอัตโนมัติ: ต่อเวลา ไม่ลด
        IslandMode q = new IslandMode();
        q.update(t, MUSIC, "A", true, -1, true);
        q.expandForTap(t + 1000);
        q.update(t + 5000, MUSIC, "A", true, -1, true);
        check(q.expanded(), "แตะตอนขยายอัตโนมัติ → ต่อเป็น 6 วิ");
        // กิจกรรมหาย → หดทันที
        check(q.update(t + 5500, NONE, "", false, -1, true) && !q.expanded(), "กิจกรรมหาย → หด");
        // ชนิดเปลี่ยน = เหตุการณ์
        check(q.update(t + 6000, NAV, "x", false, 5000, true) && q.expanded(), "กิจกรรมใหม่ → ขยาย");
        // parse
        check(IslandMode.parseMeters("300 ม.") == 300, "parse 300 ม.");
        check(IslandMode.parseMeters("1.2 กม.") == 1200, "parse 1.2 กม.");
        check(IslandMode.parseMeters("0 ม.") == 0, "parse 0 ม.");
        check(IslandMode.parseMeters("450 m") == 450 && IslandMode.parseMeters("1.5 km") == 1500, "parse m/km");
        check(IslandMode.parseMeters("500 ft") == 152 && IslandMode.parseMeters("0.3 mi") == 483, "parse ft/mi");
        check(IslandMode.parseMeters("1,200 m") == 1200, "parse คอมมา");
        check(IslandMode.parseMeters("") == -1 && IslandMode.parseMeters(null) == -1 && IslandMode.parseMeters("ถึงแล้ว") == -1 && IslandMode.parseMeters("12") == -1, "parse อ่านไม่ได้ = -1");
        check(IslandMode.shortDist(300).equals("300ม") && IslandMode.shortDist(1200).equals("1.2กม") && IslandMode.shortDist(12000).equals("12กม") && IslandMode.shortDist(-1).equals(""), "shortDist");
        check(IslandMode.turnProgress(300) == 0f && IslandMode.turnProgress(0) == 1f && IslandMode.turnProgress(900) == 0f && IslandMode.turnProgress(150) == 0.5f && IslandMode.turnProgress(-1) == 0f, "turnProgress");
        check(IslandMode.quantize(50, 100) == 0.5f && IslandMode.quantize(51, 100) == 0.5f && IslandMode.quantize(0, 0) == -1f && IslandMode.quantize(500, 100) == 1f, "quantize");
        System.out.println(fail == 0 ? "ALL OK" : fail + " FAILED");
        System.exit(fail == 0 ? 0 : 1);
    }
}
