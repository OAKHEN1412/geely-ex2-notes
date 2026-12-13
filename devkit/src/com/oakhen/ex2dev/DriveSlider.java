package com.oakhen.ex2dev;

/**
 * logic แถบเลือกโหมดขับแนวตั้ง 3 ขั้น (บน SPORT / กลาง COMFORT / ล่าง ECO) — pure ไม่แตะ Android · ทดสอบ: devkit/test/run_driveslider_test.sh
 *  กดค้างแล้วลาก: ไฮไลต์ขั้นที่นิ้วอยู่ · ปล่อย = สั่งขั้นนั้น · แตะเฉย ๆ (ไม่ลากเกิน SLOP_PX) / ปล่อยที่ขั้นปัจจุบัน / ยกเลิก = ไม่สั่ง
 *  ผู้เรียกส่งพิกัด y ในกรอบแถบ (0..height) · ขั้นนับจากบน 0..STEPS-1
 */
final class DriveSlider {
    static final int STEPS = 3;
    static final int SPORT = 0, COMFORT = 1, ECO = 2;   // ลำดับจากบนลงล่าง
    static final String[] LABELS = {"SPORT", "COMFORT", "ECO"};
    static final float SLOP_PX = 12f;

    private float downY;
    private boolean dragging, active;
    private int hot = -1;

    /** ขั้นที่ y ตกอยู่ (นิ้วลากเกินกรอบ = ขั้นปลาย) */
    static int stepAt(float y, float height) {
        if (height <= 0) return COMFORT;
        int s = (int) Math.floor(y / height * STEPS);
        return Math.max(0, Math.min(STEPS - 1, s));
    }

    /** กึ่งกลางแนวตั้งของขั้น (วางป้าย/จุด) */
    static float centerY(int step, float height) { return (step + 0.5f) * height / STEPS; }

    /** ค่า Vhal → ขั้น (values เรียงบน→ล่าง: {SPORT, COMFORT, ECO}) · ไม่รู้ = -1 */
    static int stepOfValue(Integer v, int[] values) {
        if (v == null) return -1;
        for (int i = 0; i < values.length; i++) if (values[i] == v) return i;
        return -1;
    }

    void down(float y) { downY = y; dragging = false; active = true; hot = -1; }

    /** คืนขั้นที่ควรไฮไลต์ (-1 = ยังไม่ลาก ไม่ไฮไลต์) */
    int move(float y, float height) {
        if (!active) return -1;
        if (!dragging && Math.abs(y - downY) >= SLOP_PX) dragging = true;
        hot = dragging ? stepAt(y, height) : -1;
        return hot;
    }

    /** ปล่อยนิ้ว: คืนขั้นที่ต้องสั่ง หรือ -1 (แตะเฉย ๆ / ขั้นเดิม) · current = ขั้นปัจจุบันของรถ (-1 ไม่รู้ → สั่งได้) */
    int up(float y, float height, int current) {
        if (!active) return -1;
        move(y, height);
        active = false;
        int s = hot; hot = -1;
        if (!dragging || s < 0 || s == current) return -1;
        return s;
    }

    void cancel() { active = false; dragging = false; hot = -1; }
    boolean dragging() { return active && dragging; }
    int hot() { return hot; }

    /** หลังสั่ง: อ่านกลับแล้ว = ขั้นที่สั่ง → สำเร็จ · ไม่ใช่ = "เปลี่ยนไม่ได้" */
    static boolean confirmed(int wanted, int readBack) { return wanted >= 0 && wanted == readBack; }
}
