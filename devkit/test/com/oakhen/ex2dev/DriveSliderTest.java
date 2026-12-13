package com.oakhen.ex2dev;

/** ทดสอบ DriveSlider: bash devkit/test/run_driveslider_test.sh */
public class DriveSliderTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }

    public static void main(String[] a) {
        float H = 300;
        check(DriveSlider.stepAt(0, H) == 0 && DriveSlider.stepAt(99, H) == 0, "ส่วนบน = SPORT");
        check(DriveSlider.stepAt(100, H) == 1 && DriveSlider.stepAt(199, H) == 1, "ส่วนกลาง = COMFORT");
        check(DriveSlider.stepAt(200, H) == 2 && DriveSlider.stepAt(299, H) == 2, "ส่วนล่าง = ECO");
        check(DriveSlider.stepAt(-50, H) == 0 && DriveSlider.stepAt(900, H) == 2, "ลากเกินกรอบ = ขั้นปลาย");
        check(DriveSlider.stepAt(10, 0) == 1, "สูง 0 ไม่ระเบิด");
        check(DriveSlider.centerY(0, H) == 50 && DriveSlider.centerY(2, H) == 250, "กึ่งกลางขั้น");
        int[] vals = {0x22010103, 0x22010102, 0x22010101};
        check(DriveSlider.stepOfValue(0x22010103, vals) == 0 && DriveSlider.stepOfValue(0x22010101, vals) == 2
                && DriveSlider.stepOfValue(7, vals) == -1 && DriveSlider.stepOfValue(null, vals) == -1, "ค่ารถ → ขั้น (SPORT บน)");
        // แตะเฉย ๆ = ไม่สั่ง
        DriveSlider s = new DriveSlider();
        s.down(50); check(s.move(52, H) == -1, "ยังไม่ลาก = ไม่ไฮไลต์");
        check(s.up(52, H, 1) == -1, "แตะเฉย ๆ = ไม่เปลี่ยน");
        // ลากลงล่าง ปล่อย = ECO
        s.down(150);
        check(s.move(170, H) == 1 && s.dragging(), "ลากเกิน slop: ไฮไลต์ขั้นที่นิ้วอยู่");
        check(s.move(280, H) == 2 && s.hot() == 2, "ไฮไลต์ตามนิ้ว");
        check(s.up(280, H, 0) == 2, "ปล่อย = สั่ง ECO");
        // ลากแล้วกลับมาขั้นเดิม = ไม่สั่ง
        s.down(50); s.move(150, H); s.move(60, H);
        check(s.up(60, H, 0) == -1, "ปล่อยที่ขั้นปัจจุบัน = ไม่สั่ง");
        // ไม่รู้ค่าปัจจุบัน = สั่งได้
        s.down(250); s.move(60, H);
        check(s.up(60, H, -1) == 0, "ไม่รู้ค่าปัจจุบัน → สั่งขั้นที่ปล่อย");
        // ยกเลิก
        s.down(50); s.move(250, H); s.cancel();
        check(s.up(250, H, 0) == -1 && !s.dragging(), "ยกเลิก (ACTION_CANCEL) = ไม่สั่ง");
        check(DriveSlider.confirmed(2, 2) && !DriveSlider.confirmed(2, 1) && !DriveSlider.confirmed(2, -1) && !DriveSlider.confirmed(-1, -1), "ยืนยันหลังอ่านกลับ");
        System.out.println(fail == 0 ? "ALL OK" : fail + " FAILED");
        System.exit(fail == 0 ? 0 : 1);
    }
}
