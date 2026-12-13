package com.oakhen.ex2dev;

import android.content.Context;

import java.util.Arrays;

/**
 * สถานะรถบนภาพ EX2: ยาง 4 ล้อ · ประตู 4 + ท้าย + ฝากระโปรง · หน้าต่าง 4
 *
 * ส่วน "logic ล้วน" (static บน VehicleStatus + Snapshot) ไม่แตะ android.* → เทสบนคอมได้ (VehicleStatusTest)
 * ส่วนอ่านค่าอยู่ใน Reader (คลาสแยก) — รันบน Vhal.thread() เท่านั้น · อ่านไม่ได้/ไม่มี android.car = UNKNOWN ไม่ crash
 *
 * ลำดับดัชนี  ยาง: 0=FL 1=FR 2=RL 3=RR · ประตู: 0=FL 1=FR 2=RL 3=RR 4=ท้าย 5=ฝากระโปรง · หน้าต่าง: 0=FL 1=FR 2=RL 3=RR
 *
 * TODO ยืนยันบนรถ (รัน VhalProbe หรือ dump property อ่านค่าจริง):
 *  - TIRE_PRESSURE 0x17600309 คืนค่าจริงไหม และหน่วย kPa (dump ระบุช่วง 100–300) — parser normalize ไว้ให้แล้ว
 *  - DOOR_POS 0x264020a9: 1 = เปิดจริงไหม, area 1/4/0x10/0x40 ตรงกับ FL/FR/RL/RR จริงไหม
 *  - WINDOW_POS 0x234020ab: 0 = ปิด/100 = เปิดสุดไหม
 *  - ฝากระโปรง: ไม่มี DOOR_POS area ฝากระโปรงในรถ; BCM_HOOD_STATUS 0x2140801e ยังไม่ทราบความหมายค่า → READ_HOOD=false (ไม่แสดง)
 */
final class VehicleStatus {
    private VehicleStatus() {}

    // ---- ค่าคงที่ ----
    static final int UNKNOWN = -1, CLOSED = 0, OPEN = 1;                 // สถานะประตู/หน้าต่าง
    static final int LV_NONE = 0, LV_OK = 1, LV_INFO = 2, LV_WARN = 3, LV_BAD = 4;   // ระดับการแสดงผล (NONE = ไม่วาด)
    static final int TIRES = 4, DOORS = 6, WINDOWS = 4;
    static final int D_TRUNK = 4, D_HOOD = 5;

    static final float KPA_BAD = 180f, KPA_LOW = 200f, KPA_HIGH = 300f;   // <180 แดง · <200 หรือ >300 ส้ม
    static final double MOVING_KMH = 5.0;                                 // เร็วกว่านี้ = รถเคลื่อนที่
    static final int WINDOW_OPEN_PCT = 5;                                 // ตำแหน่งหน้าต่าง ≥ 5% = เปิด
    static final long MIN_INTERVAL_MS = 3000L;                            // อ่านไม่ถี่กว่านี้
    static final boolean READ_HOOD = false;                               // ดู TODO ด้านบน

    static final String[] TIRE_NAMES = {"ล้อหน้าซ้าย", "ล้อหน้าขวา", "ล้อหลังซ้าย", "ล้อหลังขวา"};
    static final String[] DOOR_NAMES = {"ประตูหน้าซ้าย", "ประตูหน้าขวา", "ประตูหลังซ้าย", "ประตูหลังขวา", "ท้ายรถ", "ฝากระโปรง"};
    static final String[] WINDOW_NAMES = {"กระจกหน้าซ้าย", "กระจกหน้าขวา", "กระจกหลังซ้าย", "กระจกหลังขวา"};

    // ================= logic ล้วน (เทสได้) =================

    /**
     * แปลงค่าดิบของแรงดันยางเป็น kPa · NaN = ใช้ไม่ได้
     * สมมติฐาน (dump ระบุช่วง 100–300 = kPa แต่กันไว้เผื่อหน่วยอื่น): 0.3..10 = bar · 10..60 = psi · 60..800 = kPa · นอกนั้น/≤0/NaN = ไม่ถูกต้อง
     */
    static float normalizeTire(float raw) {
        if (Float.isNaN(raw) || Float.isInfinite(raw) || raw < 0.3f || raw > 800f) return Float.NaN;
        if (raw < 10f) return raw * 100f;
        if (raw < 60f) return raw * 6.894757f;
        return raw;
    }

    /** ระดับของยางจาก kPa (NaN = NONE) */
    static int tireLevel(float kpa) {
        if (Float.isNaN(kpa)) return LV_NONE;
        if (kpa < KPA_BAD) return LV_BAD;
        if (kpa < KPA_LOW || kpa > KPA_HIGH) return LV_WARN;
        return LV_OK;
    }

    /** ค่า DOOR_POS ดิบ → สถานะ (0 ปิด, 1 เปิด, อื่น ๆ/null = UNKNOWN) */
    static int parseDoor(Integer raw) {
        if (raw == null) return UNKNOWN;
        return raw == 0 ? CLOSED : raw == 1 ? OPEN : UNKNOWN;
    }

    /** ค่า WINDOW_POS ดิบ 0..100 → สถานะ (นอกช่วง/null = UNKNOWN) */
    static int parseWindow(Integer raw) {
        if (raw == null || raw < 0 || raw > 100) return UNKNOWN;
        return raw >= WINDOW_OPEN_PCT ? OPEN : CLOSED;
    }

    static boolean isMoving(double kmh) { return !Double.isNaN(kmh) && Math.abs(kmh) > MOVING_KMH; }

    /** ประตู/ท้าย/ฝากระโปรง: ปิด = ไม่วาด · เปิด = ส้ม, ถ้ารถเคลื่อนที่ = แดง · UNKNOWN = ไม่วาด */
    static int doorLevel(int state, boolean moving) {
        if (state != OPEN) return LV_NONE;
        return moving ? LV_BAD : LV_WARN;
    }

    /** หน้าต่าง: เปิด = INFO (ฟ้า) · ปิด/UNKNOWN = ไม่วาด */
    static int windowLevel(int state) { return state == OPEN ? LV_INFO : LV_NONE; }

    /** ประกอบ snapshot จากค่าดิบ (null = อ่านไม่ได้) — ใช้ใน Reader และเทส */
    static Snapshot build(Float[] tireRaw, Integer[] doorRaw, Integer[] winRaw, Double speedKmh) {
        float[] t = new float[TIRES];
        int[] d = new int[DOORS], w = new int[WINDOWS];
        for (int i = 0; i < TIRES; i++) t[i] = tireRaw != null && i < tireRaw.length && tireRaw[i] != null ? normalizeTire(tireRaw[i]) : Float.NaN;
        for (int i = 0; i < DOORS; i++) d[i] = doorRaw != null && i < doorRaw.length ? parseDoor(doorRaw[i]) : UNKNOWN;
        for (int i = 0; i < WINDOWS; i++) w[i] = winRaw != null && i < winRaw.length ? parseWindow(winRaw[i]) : UNKNOWN;
        return new Snapshot(t, d, w, speedKmh != null && isMoving(speedKmh));
    }

    /** สถานะที่เปลี่ยนค่าไม่ได้ (immutable) — equals ใช้เทียบว่าต้องวาดใหม่ไหม */
    static final class Snapshot {
        final float[] tireKpa;     // NaN = ไม่ทราบ
        final int[] door;          // UNKNOWN/CLOSED/OPEN
        final int[] window;
        final boolean moving;
        Snapshot(float[] t, int[] d, int[] w, boolean moving) {
            this.tireKpa = t.clone(); this.door = d.clone(); this.window = w.clone(); this.moving = moving;
        }
        static Snapshot empty() {
            float[] t = new float[TIRES];
            Arrays.fill(t, Float.NaN);
            int[] d = new int[DOORS], w = new int[WINDOWS];
            Arrays.fill(d, UNKNOWN); Arrays.fill(w, UNKNOWN);
            return new Snapshot(t, d, w, false);
        }
        int tireLevel(int i) { return VehicleStatus.tireLevel(tireKpa[i]); }
        int doorLevel(int i) { return VehicleStatus.doorLevel(door[i], moving); }
        int windowLevel(int i) { return VehicleStatus.windowLevel(window[i]); }
        /** แรงดันเป็น bar 1 ตำแหน่ง เช่น "2.4" · ไม่ทราบ = null */
        String tireBarText(int i) {
            float k = tireKpa[i];
            if (Float.isNaN(k)) return null;
            return String.format(java.util.Locale.US, "%.1f", k / 100f);
        }
        /** มีอะไรให้วาดไหม (ทุกอย่าง unknown = false) */
        boolean anyKnown() {
            for (float k : tireKpa) if (!Float.isNaN(k)) return true;
            for (int v : door) if (v != UNKNOWN) return true;
            for (int v : window) if (v != UNKNOWN) return true;
            return false;
        }
        /** ต้องเตือนอะไรสักอย่างไหม (ส้ม/แดง) */
        int worstLevel() {
            int m = LV_NONE;
            for (int i = 0; i < TIRES; i++) m = Math.max(m, tireLevel(i) == LV_OK ? LV_NONE : tireLevel(i));
            for (int i = 0; i < DOORS; i++) m = Math.max(m, doorLevel(i));
            return m;
        }
        @Override public boolean equals(Object o) {
            if (!(o instanceof Snapshot)) return false;
            Snapshot s = (Snapshot) o;
            if (moving != s.moving || !Arrays.equals(door, s.door) || !Arrays.equals(window, s.window)) return false;
            for (int i = 0; i < TIRES; i++) {
                // เทียบที่ความละเอียดที่แสดง (0.1 bar) — เลขเปลี่ยนนิดเดียวไม่ต้องวาดใหม่
                String a = tireBarText(i), b = s.tireBarText(i);
                if (a == null ? b != null : !a.equals(b)) return false;
                if (tireLevel(i) != s.tireLevel(i)) return false;
            }
            return true;
        }
        @Override public int hashCode() { return Arrays.hashCode(door) * 31 + Arrays.hashCode(window); }
    }

    // ================= สถานะที่ UI อ่านได้ทันที =================

    private static volatile Snapshot sSnap = Snapshot.empty();
    private static volatile int sVersion;
    private static volatile long sLastRun;
    private static volatile boolean sBusy;

    /** snapshot ล่าสุด (ไม่เคยเป็น null · ยังไม่อ่านหรืออ่านไม่ได้ = ทุกอย่าง UNKNOWN) */
    static Snapshot get() { return sSnap; }

    /** เพิ่มทุกครั้งที่ snapshot เปลี่ยนจริง */
    static int version() { return sVersion; }

    /** ตั้งค่าตรง ๆ (เทส/จำลอง) · คืน true ถ้าเปลี่ยน */
    static synchronized boolean publish(Snapshot s) {
        if (s == null || s.equals(sSnap)) return false;
        sSnap = s;
        sVersion++;
        return true;
    }

    /**
     * สั่งอ่านใหม่บน Vhal.thread() (เรียกจากเธรดไหนก็ได้ รวม main) · ข้ามถ้าเพิ่งอ่านภายใน 3 วิ หรือยังอ่านรอบก่อนไม่เสร็จ
     * ผู้เรียก (UI) เรียก get()/version() แล้ว invalidate เองเมื่อ version เปลี่ยน
     */
    static void refresh(Context c) {
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (VehicleStatus.class) {
            if (sBusy || (sLastRun != 0 && now - sLastRun < MIN_INTERVAL_MS)) return;
            sBusy = true;
            sLastRun = now;
        }
        try {
            Vhal.thread().post(new Reader(c.getApplicationContext()));
        } catch (Throwable t) {
            sBusy = false;
        }
    }

    /** อ่านค่าจาก Vhal — ต้องรันบน Vhal.thread() (binder call) */
    static final class Reader implements Runnable {
        private final Context app;
        Reader(Context app) { this.app = app; }
        @Override public void run() {
            try {
                if (Vhal.cpm(app) == null) { publish(Snapshot.empty()); return; }
                Float[] tire = new Float[TIRES];
                for (int i = 0; i < TIRES; i++) tire[i] = Vhal.getFloat(app, Vhal.TIRE_PRESSURE, Vhal.TIRE_AREAS[i]);
                Integer[] door = new Integer[DOORS];
                for (int i = 0; i < D_TRUNK + 1; i++) door[i] = Vhal.getInt(app, Vhal.DOOR_POS, Vhal.DOOR_POS_AREAS[i]);
                if (READ_HOOD) door[D_HOOD] = Vhal.getInt(app, Vhal.HOOD_STATUS, 0);
                Integer[] win = new Integer[WINDOWS];
                for (int i = 0; i < WINDOWS; i++) win[i] = Vhal.getInt(app, Vhal.WINDOW_POS, Vhal.WINDOW_AREAS[i]);
                Double kmh = null;
                Float f = Vhal.getFloat(app, TripLog.SPEED, TripLog.GLOBAL);
                if (f != null) kmh = (double) Math.abs(f);
                publish(build(tire, door, win, kmh));
            } catch (Throwable t) {
                publish(Snapshot.empty());
            } finally {
                sBusy = false;
            }
        }
    }
}
