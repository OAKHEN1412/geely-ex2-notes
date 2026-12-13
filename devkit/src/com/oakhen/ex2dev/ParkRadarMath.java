package com.oakhen.ex2dev;

/**
 * ตรรกะล้วน (ไม่แตะ Android) ของจอเรดาร์จอดรถ: ค่า raw จากรถ -> ระยะ cm -> ระดับสี + ฮิสเทอรีซิส
 * ทดสอบ: bash devkit/test/run_parkradar_test.sh
 *
 * ระดับ: 0 = ปลอดภัย/ไม่มีสิ่งกีดขวาง (เทา) · 1 = เหลือง · 2 = ส้ม · 3 = แดง
 * ระยะ cm: -1 = ไม่มี/ใช้ไม่ได้
 */
final class ParkRadarMath {
    private ParkRadarMath() {}

    static final int NONE = -1;
    /** ค่า sentinel จากรถ (PDC_NEAREST เป็น cm): 511 = ไม่มีสิ่งกีดขวาง · 65535 = ใช้ไม่ได้ */
    static final int RAW_CLEAR = 511, RAW_INVALID = 65535;

    /**
     * หน่วยของ DRIVE_RADAR_OBSTACLE_DISTANCE_INFO (0x22408010) ต่อ 1 หน่วย raw เป็นกี่ cm
     * เดาว่าเป็นเดซิเมตร = 10 (ยังไม่ยืนยันบนรถ) — ที่เดียวที่ต้องแก้ถ้าหน่วยผิด
     */
    static final int SENSOR_UNIT_CM = 10;

    /** ขอบบนของแต่ละระดับ (cm): level1 <= 120 · level2 <= 60 · level3 <= 30 */
    static final int[] LIMIT_CM = {Integer.MAX_VALUE, 120, 60, 30};
    /** ต้องห่างเกินขอบ + HYST_CM ก่อนลดระดับ (กันกระพริบ) */
    static final int HYST_CM = 8;
    /** ระยะเกินนี้ไม่แสดงเป็นสิ่งกีดขวาง (เซนเซอร์จริงรายงานไกลสุดราว 2-3 ม.) */
    static final int MAX_CM = 300;

    /** ค่าจาก PDC_NEAREST_DISTANCE (cm) -> cm หรือ NONE (511 / 65535 / <= 0 / เกิน MAX_CM / ติดลบ) */
    static int pdcToCm(int raw) {
        if (raw <= 0 || raw == RAW_CLEAR || raw == RAW_INVALID) return NONE;
        return raw > MAX_CM ? NONE : raw;
    }

    /** ค่าจากเซนเซอร์ต่อช่อง (หน่วย unitCm ต่อ 1) -> cm หรือ NONE (กรอง sentinel ที่ raw ก่อนคูณหน่วย) */
    static int sensorToCm(int raw, int unitCm) {
        if (raw <= 0 || raw == RAW_CLEAR || raw == RAW_INVALID || unitCm <= 0) return NONE;
        long cm = (long) raw * unitCm;
        return cm > MAX_CM ? NONE : (int) cm;
    }

    static int sensorToCm(int raw) { return sensorToCm(raw, SENSOR_UNIT_CM); }

    /** ระดับดิบไม่มีฮิสเทอรีซิส */
    static int rawLevel(int cm) {
        if (cm < 0) return 0;
        for (int l = 3; l >= 1; l--) if (cm <= LIMIT_CM[l]) return l;
        return 0;
    }

    /**
     * ระดับพร้อมฮิสเทอรีซิส: เข้าใกล้ = ขึ้นระดับทันที · ห่างออก = ลดระดับต่อเมื่อเกินขอบระดับปัจจุบัน + HYST_CM
     * ไม่มีข้อมูล (NONE) = 0 ทันที (ผู้เรียกจะถือค่าเก่าสั้น ๆ เองถ้าต้องการ)
     */
    static int level(int cm, int prev) {
        if (cm < 0) return 0;
        int l = Math.max(0, Math.min(3, prev));
        while (l < 3 && cm <= LIMIT_CM[l + 1]) l++;
        while (l > 0 && cm > LIMIT_CM[l] + HYST_CM) l--;
        return l;
    }

    /** ค่าต่ำสุดที่ใช้ได้ (NONE ถ้าไม่มีสักช่อง) */
    static int nearest(int[] cm) {
        int m = NONE;
        if (cm == null) return m;
        for (int v : cm) if (v >= 0 && (m < 0 || v < m)) m = v;
        return m;
    }

    /** ตัวเลขที่ใกล้สุด: ใช้ PDC_NEAREST (cm ยืนยันแล้ว) ถ้าใช้ได้ · ไม่งั้นต่ำสุดของเซนเซอร์ */
    static int nearestOf(int pdcCm, int[] sensorCm) {
        return pdcCm >= 0 ? pdcCm : nearest(sensorCm);
    }

    // ---- เกียร์ ----
    static final int GEAR_N = 0, GEAR_R = 2, GEAR_P = 4, GEAR_D = 8;   // N จริงอาจเป็น 0 หรือ 1 (VehicleGear.N=1)
    static final double SLOW_KMH = 10.0;

    /** อ่านค่ารถ (ParkRadar poll) เฉพาะเกียร์ R หรือ P หรือความเร็ว < 10 km/h · อ่านเกียร์ไม่ได้ + ไม่รู้ความเร็ว = ไม่ */
    static boolean shouldPoll(Integer gear, Double kmh) {
        if (gear != null && (gear == GEAR_R || gear == GEAR_P)) return true;
        return kmh != null && Math.abs(kmh) < SLOW_KMH;
    }

    /** เกียร์ R = ต้องปิดหน้าจอเต็มทันที (ให้กล้องถอยของรถขึ้น) */
    static boolean mustClose(Integer gear) { return gear != null && gear == GEAR_R; }
}
