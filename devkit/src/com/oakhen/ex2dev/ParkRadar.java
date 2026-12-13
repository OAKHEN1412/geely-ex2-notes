package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * อ่านเรดาร์จอดรถจาก VHAL (อ่านอย่างเดียว — ไม่เขียน property ใด ๆ · ไม่แตะกล้อง/AVM)
 *  - 0x2140a669 PDC_NEAREST_DISTANCE: area 5 = หน้า, 6 = หลัง · หน่วย cm (ยืนยันบนรถแล้ว)
 *  - 0x22408010 DRIVE_RADAR_OBSTACLE_DISTANCE_INFO: ต่อเซนเซอร์ตาม area · หน่วย/ลำดับซ้าย-ขวา ยังไม่ยืนยัน (ดู ParkRadarMath.SENSOR_UNIT_CM)
 *  - poll ทุก 150 ms เฉพาะตอนมีผู้ดู (acquire) และ เกียร์ R/P หรือความเร็ว < 10 km/h · นอกเงื่อนไข = อ่านเกียร์/ความเร็วอย่างเดียวทุก 500 ms
 *  - ไม่มีผู้ดู = ไม่มีเธรดวนเลย · binder call ทั้งหมดบนเธรด Vhal.thread()
 */
final class ParkRadar {
    static final String TAG = "EX2ParkRadar";
    static final int PROP_NEAREST = 0x2140a669, AREA_FRONT = 5, AREA_REAR = 6;
    static final int PROP_SENSOR = 0x22408010;
    /** ซ้าย -> ขวา เมื่อมองรถจากด้านบนหัวรถชี้ขึ้น (ลำดับเดา — ต้องยืนยันบนรถ) */
    static final int[] FRONT_AREAS = {0x1, 0x2, 0x4, 0x10};
    static final int[] REAR_AREAS = {0x20, 0x40, 0x100, 0x200};
    static final long POLL_MS = 150, IDLE_MS = 500, MAX_AGE_MS = 400;

    /** ผลอ่านหนึ่งครั้ง (immutable) · cm: -1 = ไม่มี/ใช้ไม่ได้ · level: 0..3 (หลังฮิสเทอรีซิส) */
    static final class Snap {
        final long at;
        final Integer gear;           // null = อ่านไม่ได้
        final Double kmh;             // null = อ่านไม่ได้
        final boolean polled;         // false = อยู่นอกเงื่อนไข (ไม่ได้อ่านเซนเซอร์)
        final int[] frontCm, rearCm, frontLevel, rearLevel;
        final int nearestFront, nearestRear;
        Snap(long at, Integer gear, Double kmh, boolean polled, int[] fCm, int[] rCm, int[] fLv, int[] rLv, int nF, int nR) {
            this.at = at; this.gear = gear; this.kmh = kmh; this.polled = polled;
            frontCm = fCm; rearCm = rCm; frontLevel = fLv; rearLevel = rLv; nearestFront = nF; nearestRear = nR;
        }
    }

    private static final int[] EMPTY = {-1, -1, -1, -1}, ZERO = {0, 0, 0, 0};
    private static final Object LOCK = new Object();
    private static int sRefs;
    private static boolean sLoop;
    private static volatile Snap sLast;
    private static int[] sFrontLv = new int[4], sRearLv = new int[4];   // ฮิสเทอรีซิส (แตะเฉพาะบนเธรด Vhal)

    private ParkRadar() {}

    /** ผู้ดู (View/Activity) เริ่มดู — เริ่ม poll · ต้องคู่กับ release() */
    static void acquire(final Context c) {
        final Context app = c.getApplicationContext();
        synchronized (LOCK) {
            sRefs++;
            if (sLoop) return;
            sLoop = true;
        }
        Vhal.thread().post(new Runnable() { public void run() { tick(app); } });
    }

    static void release() {
        synchronized (LOCK) { if (sRefs > 0) sRefs--; }
    }

    /** ผลล่าสุด (null = ยังไม่เคยอ่าน) */
    static Snap latest() { return sLast; }

    private static void tick(Context app) {
        long next = IDLE_MS;
        synchronized (LOCK) {
            if (sRefs <= 0) { sLoop = false; sFrontLv = new int[4]; sRearLv = new int[4]; return; }   // ไม่มีใครดู = หยุด
        }
        try {
            Snap s = read(app, false, true);
            sLast = s;
            if (s.polled) next = POLL_MS;
        } catch (Throwable t) { Log.w(TAG, "tick", t); }
        Vhal.thread().postDelayed(new Runnable() { public void run() { tick(app); } }, next);
    }

    /**
     * อ่านสดแบบ block (≤ 2 วิ) สำหรับ endpoint · force = อ่านเซนเซอร์ไม่สนเงื่อนไขเกียร์/ความเร็ว (อ่านครั้งเดียว ไม่ใช่ loop)
     * ใช้ผลที่ใหม่กว่า MAX_AGE_MS ซ้ำถ้ามี (กันหลายคำขอรัวกระแทก binder)
     */
    static Snap readNow(final Context c) {
        Snap s = sLast;
        if (s != null && s.polled && System.currentTimeMillis() - s.at <= MAX_AGE_MS) return s;
        final Context app = c.getApplicationContext();
        final Snap[] out = new Snap[1];
        final CountDownLatch l = new CountDownLatch(1);
        Vhal.thread().post(new Runnable() { public void run() {
            try { out[0] = read(app, true, false); } catch (Throwable t) { Log.w(TAG, "readNow", t); }
            finally { l.countDown(); }
        } });
        try { l.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return out[0];
    }

    /** บนเธรด Vhal เท่านั้น · useHyst = ใช้/อัปเดตระดับฮิสเทอรีซิสของ loop (endpoint ไม่ใช้ = ระดับดิบ) */
    private static Snap read(Context app, boolean force, boolean useHyst) {
        Integer gear = ReverseWatch.readGear(app);
        Double kmh = null;
        Float f = Vhal.getFloat(app, TripLog.SPEED, TripLog.GLOBAL);
        if (f != null) kmh = (double) Math.abs(f);
        else { Integer i = Vhal.getInt(app, TripLog.SPEED_DISP, TripLog.GLOBAL); if (i != null) kmh = Math.abs(i) / 18.0; }
        long now = System.currentTimeMillis();
        if (!force && !ParkRadarMath.shouldPoll(gear, kmh)) {
            if (useHyst) { sFrontLv = new int[4]; sRearLv = new int[4]; }
            return new Snap(now, gear, kmh, false, EMPTY, EMPTY, ZERO, ZERO, -1, -1);
        }
        int[] fCm = new int[4], rCm = new int[4], fLv = new int[4], rLv = new int[4];
        for (int i = 0; i < 4; i++) {
            fCm[i] = sensor(app, FRONT_AREAS[i]);
            rCm[i] = sensor(app, REAR_AREAS[i]);
        }
        int pF = pdc(app, AREA_FRONT), pR = pdc(app, AREA_REAR);
        for (int i = 0; i < 4; i++) {
            fLv[i] = ParkRadarMath.level(fCm[i], useHyst ? sFrontLv[i] : 0);
            rLv[i] = ParkRadarMath.level(rCm[i], useHyst ? sRearLv[i] : 0);
        }
        if (useHyst) { sFrontLv = fLv; sRearLv = rLv; }
        return new Snap(now, gear, kmh, true, fCm, rCm, fLv, rLv,
                ParkRadarMath.nearestOf(pF, fCm), ParkRadarMath.nearestOf(pR, rCm));
    }

    private static int sensor(Context app, int area) {
        Integer v = Vhal.getInt(app, PROP_SENSOR, area);
        return v == null ? ParkRadarMath.NONE : ParkRadarMath.sensorToCm(v);
    }

    private static int pdc(Context app, int area) {
        Integer v = Vhal.getInt(app, PROP_NEAREST, area);
        return v == null ? ParkRadarMath.NONE : ParkRadarMath.pdcToCm(v);
    }
}
