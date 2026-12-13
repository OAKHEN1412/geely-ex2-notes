package com.oakhen.ex2dev;

/** ทดสอบ logic ล้วนของ VehicleStatus (ไม่พึ่ง android.*) — main() ล้วน */
public class VehicleStatusTest {
    static int fail = 0, n = 0;
    static void check(String name, boolean ok) { n++; if (!ok) { fail++; System.out.println("FAIL " + name); } else System.out.println("ok   " + name); }
    static boolean near(float a, float b) { return Math.abs(a - b) < 0.05f; }
    static final int NONE = VehicleStatus.LV_NONE, OK = VehicleStatus.LV_OK, WARN = VehicleStatus.LV_WARN, BAD = VehicleStatus.LV_BAD, INFO = VehicleStatus.LV_INFO;

    public static void main(String[] a) {
        // กติกายาง
        check("tire 240 kPa = OK", VehicleStatus.tireLevel(240f) == OK);
        check("tire 200 kPa = OK (ขอบ)", VehicleStatus.tireLevel(200f) == OK);
        check("tire 199 kPa = WARN", VehicleStatus.tireLevel(199f) == WARN);
        check("tire 180 kPa = WARN (ขอบ)", VehicleStatus.tireLevel(180f) == WARN);
        check("tire 179 kPa = BAD", VehicleStatus.tireLevel(179f) == BAD);
        check("tire 300 kPa = OK (ขอบ)", VehicleStatus.tireLevel(300f) == OK);
        check("tire 301 kPa = WARN (สูง)", VehicleStatus.tireLevel(301f) == WARN);
        check("tire NaN = NONE", VehicleStatus.tireLevel(Float.NaN) == NONE);
        // normalize หน่วย
        check("normalize 2.4 bar -> 240 kPa", near(VehicleStatus.normalizeTire(2.4f), 240f));
        check("normalize 35 psi -> ~241 kPa", near(VehicleStatus.normalizeTire(35f), 241.3f));
        check("normalize 250 kPa คงเดิม", near(VehicleStatus.normalizeTire(250f), 250f));
        check("normalize 0 = NaN", Float.isNaN(VehicleStatus.normalizeTire(0f)));
        check("normalize ติดลบ = NaN", Float.isNaN(VehicleStatus.normalizeTire(-5f)));
        check("normalize 5000 (เกินช่วง) = NaN", Float.isNaN(VehicleStatus.normalizeTire(5000f)));
        check("normalize NaN/Inf = NaN", Float.isNaN(VehicleStatus.normalizeTire(Float.NaN)) && Float.isNaN(VehicleStatus.normalizeTire(Float.POSITIVE_INFINITY)));
        // ประตู
        check("door ปิด = NONE", VehicleStatus.doorLevel(VehicleStatus.CLOSED, false) == NONE);
        check("door เปิดจอด = WARN", VehicleStatus.doorLevel(VehicleStatus.OPEN, false) == WARN);
        check("door เปิดขณะวิ่ง = BAD", VehicleStatus.doorLevel(VehicleStatus.OPEN, true) == BAD);
        check("door unknown = NONE", VehicleStatus.doorLevel(VehicleStatus.UNKNOWN, true) == NONE);
        check("parseDoor 0/1/2/null", VehicleStatus.parseDoor(0) == VehicleStatus.CLOSED && VehicleStatus.parseDoor(1) == VehicleStatus.OPEN
                && VehicleStatus.parseDoor(2) == VehicleStatus.UNKNOWN && VehicleStatus.parseDoor(null) == VehicleStatus.UNKNOWN);
        // หน้าต่าง
        check("window 0 = ปิด NONE", VehicleStatus.windowLevel(VehicleStatus.parseWindow(0)) == NONE);
        check("window 4 = ปิด (ต่ำกว่า 5%)", VehicleStatus.parseWindow(4) == VehicleStatus.CLOSED);
        check("window 50 = เปิด INFO", VehicleStatus.windowLevel(VehicleStatus.parseWindow(50)) == INFO);
        check("window 101/-1/null = UNKNOWN", VehicleStatus.parseWindow(101) == VehicleStatus.UNKNOWN && VehicleStatus.parseWindow(-1) == VehicleStatus.UNKNOWN && VehicleStatus.parseWindow(null) == VehicleStatus.UNKNOWN);
        // ความเร็ว
        check("moving 5.0 = ไม่เคลื่อนที่, 5.1 = เคลื่อนที่", !VehicleStatus.isMoving(5.0) && VehicleStatus.isMoving(5.1) && !VehicleStatus.isMoving(Double.NaN));
        // snapshot
        VehicleStatus.Snapshot e = VehicleStatus.build(null, null, null, null);
        check("ทุกอย่าง null = anyKnown false (ไม่วาด)", !e.anyKnown() && e.equals(VehicleStatus.Snapshot.empty()));
        VehicleStatus.Snapshot s = VehicleStatus.build(new Float[]{2.4f, 238f, null, 150f}, new Integer[]{0, 1, null, 0, 1, null},
                new Integer[]{0, 30, null, null}, 40.0);
        check("snapshot ยาง: FL 2.4bar OK / FR 235 OK / RL unknown / RR 150 BAD",
                s.tireLevel(0) == OK && "2.4".equals(s.tireBarText(0)) && s.tireLevel(1) == OK && s.tireBarText(2) == null && s.tireLevel(2) == NONE && s.tireLevel(3) == BAD);
        check("snapshot ประตู: FR เปิดขณะวิ่ง BAD, ท้ายเปิด BAD, ฝากระโปรง unknown NONE", s.doorLevel(1) == BAD && s.doorLevel(4) == BAD && s.doorLevel(5) == NONE && s.doorLevel(0) == NONE);
        check("snapshot หน้าต่าง FR เปิด INFO, RL unknown NONE", s.windowLevel(1) == INFO && s.windowLevel(2) == NONE && s.anyKnown());
        VehicleStatus.Snapshot s2 = VehicleStatus.build(new Float[]{2.4f, 238f, null, 150f}, new Integer[]{0, 1, null, 0, 1, null}, new Integer[]{0, 30, null, null}, 0.0);
        check("จอดอยู่ → ประตูเปิดเป็น WARN และ snapshot ต่างจากตอนวิ่ง", s2.doorLevel(1) == WARN && !s.equals(s2));
        VehicleStatus.Snapshot s3 = VehicleStatus.build(new Float[]{2.401f, 238.3f, null, 150f}, new Integer[]{0, 1, null, 0, 1, null}, new Integer[]{0, 30, null, null}, 40.0);
        check("เลขแรงดันขยับต่ำกว่าความละเอียด 0.1 bar = equals (ไม่วาดใหม่)", s.equals(s3));
        VehicleStatus.Snapshot s4 = VehicleStatus.build(new Float[]{2.4f, 238f, null, 150f}, new Integer[]{0, 1}, new Integer[]{0, 30}, 40.0);
        check("array สั้น/ขาด = UNKNOWN ไม่ crash", s4.door[5] == VehicleStatus.UNKNOWN && s4.window[3] == VehicleStatus.UNKNOWN);
        check("worstLevel: ยางแดง+ประตูแดง = BAD · ทุกอย่างปกติ = NONE",
                s.worstLevel() == BAD && VehicleStatus.build(new Float[]{240f, 240f, 240f, 240f}, new Integer[]{0, 0, 0, 0, 0, null}, new Integer[]{0, 0, 0, 0}, 0.0).worstLevel() == NONE);
        check("publish: ครั้งแรกเปลี่ยน version, ซ้ำไม่เปลี่ยน", pub());

        // ---- StatusChips ----
        {
            Float[] okT = {240f, 240f, 240f, 240f};
            Integer[] cl = {0, 0, 0, 0, 0, 0}, wc = {0, 0, 0, 0};
            check("chips: ปกติ = ไม่มีชิป", StatusChips.chips(VehicleStatus.build(okT, cl, wc, 0.0)).isEmpty());
            check("chips: null/unknown = ไม่มีชิป", StatusChips.chips(VehicleStatus.Snapshot.empty()).isEmpty() && StatusChips.chips(null).isEmpty());
            java.util.List<StatusChips.Chip> c1 = StatusChips.chips(VehicleStatus.build(okT, new Integer[]{1, 0, 0, 0, 0, 0}, wc, 0.0));
            check("chips: ประตูหน้าซ้ายเปิดจอด = WARN", c1.size() == 1 && c1.get(0).text.equals("ประตูหน้าซ้ายเปิด") && c1.get(0).level == WARN);
            java.util.List<StatusChips.Chip> c2 = StatusChips.chips(VehicleStatus.build(new Float[]{240f, 240f, 190f, 240f}, cl, wc, 0.0));
            check("chips: ยางหลังซ้าย 190kPa = 28 psi WARN", c2.size() == 1 && c2.get(0).text.equals("ยาง หลังซ้าย 28 psi") && c2.get(0).level == WARN && StatusChips.psi(190f) == 28);
            java.util.List<StatusChips.Chip> c3 = StatusChips.chips(VehicleStatus.build(new Float[]{240f, 240f, 190f, 150f}, new Integer[]{0, 0, 0, 0, 1, 0}, new Integer[]{0, 0, 0, 30}, 0.0));
            check("chips: เรียง BAD(ยางหลังขวา) → WARN(ท้าย, ยางหลังซ้าย) → INFO(หน้าต่าง)",
                    c3.size() == 4 && c3.get(0).level == BAD && c3.get(1).text.equals("ท้ายเปิด") && c3.get(2).text.startsWith("ยาง หลังซ้าย") && c3.get(3).text.equals("หน้าต่างหลังขวาเปิด") && c3.get(3).level == INFO);
            java.util.List<StatusChips.Chip> c4 = StatusChips.chips(VehicleStatus.build(new Float[]{150f, 150f, 150f, 150f}, new Integer[]{1, 1, 1, 1, 1, 1}, new Integer[]{30, 30, 30, 30}, 0.0));
            check("chips: เกิน 4 → 4 ชิป + \"+N\" (ทั้งหมด 14 → +10)", c4.size() == 5 && c4.get(4).text.equals("+10") && c4.get(4).level == VehicleStatus.LV_NONE && c4.get(0).level == BAD);
            check("chips: ฝากระโปรง/ท้ายขณะวิ่ง = BAD", StatusChips.chips(VehicleStatus.build(okT, new Integer[]{0, 0, 0, 0, 1, 0}, wc, 50.0)).get(0).level == BAD);
            check("chips: key ต่างเมื่อชิปต่าง · เท่ากันเมื่อเหมือน", !StatusChips.key(c1).equals(StatusChips.key(c2)) && StatusChips.key(c1).equals(StatusChips.key(StatusChips.chips(VehicleStatus.build(okT, new Integer[]{1, 0, 0, 0, 0, 0}, wc, 0.0)))));
        }

        System.out.println(n + " cases, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }

    static boolean pub() {
        int v0 = VehicleStatus.version();
        VehicleStatus.Snapshot s = VehicleStatus.build(new Float[]{2.5f, null, null, null}, null, null, null);
        boolean a = VehicleStatus.publish(s), b = VehicleStatus.publish(VehicleStatus.build(new Float[]{2.5f, null, null, null}, null, null, null));
        return a && !b && VehicleStatus.version() == v0 + 1 && VehicleStatus.get() == s;
    }
}
