package com.oakhen.ex2dev;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * อ่าน/สั่งค่ารถผ่าน VHAL (android.car CarPropertyManager) — เราเป็น uid system จึงเขียน property ของผู้ผลิตได้
 * ทางเชื่อมต่อเดียวกับ ReverseWatch (Car.createCar → connect → getCarManager("property")) · ใช้ reflection เพราะ
 * android.car ไม่อยู่ใน android.jar ที่คอมไพล์
 * รหัส property / area มาจาก CentralEXAuto ที่ใช้งานได้บนจอ IHU629G (ดู docs/15-feature-plan.md) — ต้องยืนยันบนรถ
 * ทุกเมธอดเป็น binder call → เรียกบนเธรด thread() เท่านั้น
 */
final class Vhal {
    static final String TAG = "EX2Vhal";

    // ---- โหมดขับ / รีเจน ----
    static final int DRIVE_MODE = 0x22010100;
    static final int DRIVE_ECO = 0x22010101, DRIVE_COMFORT = 0x22010102, DRIVE_DYNAMIC = 0x22010103;
    static final int[] DRIVE_AREAS = {0, 1, 0x1000000};
    static final int REGEN = 0x20020500;
    static final int REGEN_LOW = 0x20020501, REGEN_MID = 0x20020502, REGEN_HIGH = 0x20020503;
    static final int[] REGEN_AREAS = {0, 1};
    // ---- แอร์ ----
    // ยืนยันบนรถ 30 พ.ย. ด้วย VhalProbe: 0x15600099 (ค่าจาก CentralEXAuto) ไม่มีในรายการของรถ → setBool "ผ่าน" แต่ไม่มีผล
    // ของจริง = AOSP HVAC_AC_ON 0x15200505 (Boolean) และพัดลม 0x15400500 (1–7) ใช้ area เดียวคือ 0x75
    // setter ของรถไม่ throw เมื่อ area ผิด → ต้องใส่ area ที่ถูกเป็นตัวแรก
    static final int HVAC_AC_ON = 0x15200505;
    static final int HVAC_FAN = 0x15400500;
    static final int[] HVAC_AREAS = {0x75};
    static final int HVAC_TEMP = 0x25401036;          // float °C · area 1 คนขับ, 4 ผู้โดยสาร (ยืนยันบนรถ: ตั้ง 19→20 อ่านกลับได้ 20)
    static final int[] TEMP_AREAS = {1, 4};
    // ---- โหมดล้างรถของรถเอง (ECarX adaptapi ISceneMode ใน ConnAdaptor/ca_fix ของจอนี้) ----
    // MOVING = ล้างแบบสายพาน: รถค้างเกียร์ N ลาก/เข็นได้ → ใช้จอดซ้อนคัน · เลขรูปแบบเดียวกับโหมดขับ 0x22010100 ที่สั่งผ่าน VHAL ได้
    static final int WASH_MODE = 0x2f010200;
    static final int WASH_OFF = 0x2f010200, WASH_MOVING = 0x2f010201, WASH_WASHING = 0x2f010202;
    static final int[] WASH_AREAS = {0, 1, 0x1000000};

    // ---- สถานะรถบนภาพ (VehicleStatus) — หลักฐาน: _research-clone/dumps/dumpsys_car_service.txt (รายการ property จากรถจริง) ----
    // แรงดันยาง: บรรทัด 3073 TIRE_PRESSURE 0x17600309 float, access 0x1, ช่วง 100–300 (= kPa), area 1/2/4/8 = FL/FR/RL/RR (AOSP VehicleAreaWheel) · ยังไม่ยืนยันว่ารถคืนค่าจริงตอนอ่าน
    static final int TIRE_PRESSURE = 0x17600309;
    static final int[] TIRE_AREAS = {1, 2, 4, 8};
    // ประตู: บรรทัด 3262 DOOR_POS 0x264020a9 int 0..1 area 1/4/0x10/0x40/0x20000000 = FL/FR/RL/RR/ท้าย (AOSP VehicleAreaDoor; ตรงกับ Notify.DOOR_AREAS) · 1 = เปิด (สมมติ — ยังไม่ยืนยันบนรถ)
    static final int DOOR_POS = 0x264020a9;
    static final int[] DOOR_POS_AREAS = {1, 4, 0x10, 0x40, 0x20000000};
    // หน้าต่าง: บรรทัด 2967 WINDOW_POS 0x234020ab int 0..100 area 0x10/0x40/0x100/0x400 = FL/FR/RL/RR (AOSP VehicleAreaWindow) + 0x10000/0x20000 (ซันรูฟ — ไม่ใช้) · 0 = ปิด 100 = เปิดสุด (สมมติตาม AOSP)
    static final int WINDOW_POS = 0x234020ab;
    static final int[] WINDOW_AREAS = {0x10, 0x40, 0x100, 0x400};
    // ฝากระโปรงหน้า: DOOR_POS ไม่มี area ฝากระโปรง (0x10000000) ในรายการรถ · มีแต่ BCM_HOOD_STATUS 0x2140801e (dump บรรทัด 2469) ซึ่ง "ไม่ทราบความหมายค่า" → ไม่อ่านจนกว่าจะยืนยันบนรถ
    static final int HOOD_STATUS = 0x2140801e;

    private static Object sCar, sCpm;
    private static volatile boolean sNoCar;   // ไม่มี android.car (เครื่องจำลอง) → ไม่ต้องลองซ้ำ
    private static volatile boolean sProbed;
    private static Handler sThread;

    private Vhal() {}

    static synchronized Handler thread() {
        if (sThread == null) {
            HandlerThread t = new HandlerThread("ex2-vhal");
            t.start();
            sThread = new Handler(t.getLooper());
        }
        return sThread;
    }

    /** ไม่มี android.car บนเครื่องนี้ (เครื่องจำลอง) — ตรวจครั้งเดียว · มี class = รถจริง ต่อให้ต่อไม่ติดก็ไม่ใช่เครื่องจำลอง */
    static boolean noCar() {
        if (!sProbed) {
            try { Class.forName("android.car.Car"); } catch (ClassNotFoundException e) { sNoCar = true; } catch (Throwable ignored) {}
            sProbed = true;
        }
        return sNoCar;
    }

    /** ใช้รถจำลอง (SimCar) แทน VHAL ไหม — เฉพาะเมื่อไม่มี android.car และไม่ได้ปิดใน Prefs (KEY_SIM_OFF) · บนรถจริงเป็น false เสมอ */
    static boolean sim(Context c) {
        return noCar() && !Prefs.get(c, Prefs.KEY_SIM_OFF, false);
    }

    /** SimCar ที่เดินอยู่ (ใช้เมื่อ sim() เป็น true เท่านั้น) */
    private static SimCar car() {
        SimCar s = SimCar.instance();
        s.start();
        return s;
    }

    /**
     * ฟังการเปลี่ยนค่าของ prop (0 = ทุกตัว) จากรถจำลอง · false = ไม่ใช่โหมดจำลอง → ผู้เรียกลง CarPropertyManager.registerCallback เอง
     * callback ถูกส่งบนเธรด main (เหมือน callback ของ Car) และได้ค่าปัจจุบันก่อนทันทีหนึ่งครั้ง (เหมือนบนรถ — SwcWatch ข้ามค่าแรก)
     */
    static boolean listen(Context c, int prop, final SimCar.Listener l) {
        if (!sim(c)) return false;
        final Handler main = new Handler(android.os.Looper.getMainLooper());
        car().listen(prop, new SimCar.Listener() {
            public void onChange(final int p, final int a, final Object v) {
                main.post(new Runnable() { public void run() { l.onChange(p, a, v); } });
            }
        });
        return true;
    }

    /** CarPropertyManager หรือ null (ยังเชื่อมไม่เสร็จ/ไม่มีระบบรถ เช่นเครื่องจำลอง) · รอเชื่อมต่อสูงสุด ~2 วิ
     *  โหมดจำลอง: คืน SimCar เป็นตัวแทน (ไม่ใช่ null → QuickPanel/TripLog ถือว่า "ต่อรถได้") · ห้ามเอาไป reflect เป็น CarPropertyManager */
    static synchronized Object cpm(Context ctx) {
        if (sim(ctx)) return car();
        if (sCpm != null) return sCpm;
        if (sNoCar) return null;
        try {
            Class<?> carCls = Class.forName("android.car.Car");
            if (sCar == null) {
                sCar = carCls.getMethod("createCar", Context.class).invoke(null, ctx.getApplicationContext());
                if (sCar == null) return null;
            }
            Method isConn = carCls.getMethod("isConnected");
            if (!(Boolean) isConn.invoke(sCar)) {
                try { carCls.getMethod("connect").invoke(sCar); } catch (Throwable ignored) {}   // กำลังเชื่อมอยู่ = IllegalStateException
                for (int i = 0; i < 20 && !(Boolean) isConn.invoke(sCar); i++) SystemClock.sleep(100);
                if (!(Boolean) isConn.invoke(sCar)) return null;
            }
            sCpm = carCls.getMethod("getCarManager", String.class).invoke(sCar, "property");
            return sCpm;
        } catch (ClassNotFoundException e) {
            sNoCar = true;
            Log.w(TAG, "ไม่มี android.car บนเครื่องนี้");
            return sim(ctx) ? car() : null;
        } catch (Throwable t) {
            Log.w(TAG, "car connect: " + t);
            return null;
        }
    }

    // แคช Method ของ CarPropertyManager — เดิม getMethod() ใหม่ทุกครั้งที่อ่าน/สั่ง property (JIT ปิด = reflection รันแบบ interpret ช้า, TripLog/LiveTap/WebDash เรียกถี่)
    private static final java.util.concurrent.ConcurrentHashMap<String, Method> sMeth = new java.util.concurrent.ConcurrentHashMap<String, Method>();

    private static Method cpmMethod(Object cpm, String name, Class<?>... types) throws NoSuchMethodException {
        Method x = sMeth.get(name);
        if (x == null || !x.getDeclaringClass().isInstance(cpm)) { x = cpm.getClass().getMethod(name, types); sMeth.put(name, x); }   // คนละคลาส (SimCar/รถจริง) → หาใหม่แล้วทับ ไม่มี race กับ clear
        return x;
    }

    private static java.util.Set<Integer> sProps;

    /** รถประกาศ property นี้ไว้จริงไหม (getPropertyList) — ใช้กันปุ่มสั่งของที่รถไม่มี */
    static boolean supported(Context c, int prop) {
        if (sim(c)) return car().has(prop);
        Object m = cpm(c);
        if (m == null) return false;
        if (sProps == null) {
            java.util.Set<Integer> s = new java.util.HashSet<Integer>();
            try {
                for (Object cfg : (java.util.List<?>) m.getClass().getMethod("getPropertyList").invoke(m))
                    s.add((Integer) cfg.getClass().getMethod("getPropertyId").invoke(cfg));
            } catch (Throwable t) { Log.w(TAG, "getPropertyList: " + t); return false; }
            sProps = s;
            Log.i(TAG, "รถมี property " + s.size() + " ตัว");
        }
        return sProps.contains(prop);
    }

    static Integer getInt(Context c, int prop, int... areas) {
        if (sim(c)) return car().getInt(prop, areas);
        Object m = cpm(c);
        if (m == null) return null;
        for (int a : areas) {
            try { return (Integer) cpmMethod(m, "getIntProperty", int.class, int.class).invoke(m, prop, a); }
            catch (Throwable ignored) {}
        }
        return null;
    }

    static Float getFloat(Context c, int prop, int... areas) {
        if (sim(c)) return car().getFloat(prop, areas);
        Object m = cpm(c);
        if (m == null) return null;
        for (int a : areas) {
            try { return (Float) cpmMethod(m, "getFloatProperty", int.class, int.class).invoke(m, prop, a); }
            catch (Throwable ignored) {}
        }
        return null;
    }

    static Boolean getBool(Context c, int prop, int... areas) {
        if (sim(c)) return car().getBool(prop, areas);
        Object m = cpm(c);
        if (m == null) return null;
        for (int a : areas) {
            try { return (Boolean) cpmMethod(m, "getBooleanProperty", int.class, int.class).invoke(m, prop, a); }
            catch (Throwable ignored) {}
        }
        return null;
    }

    /** สั่งค่า int — ลองทีละ area จนกว่าจะผ่าน (แบบ CentralEXAuto) · true = มี area ที่รับ */
    static boolean setInt(Context c, int prop, int value, int... areas) {
        if (sim(c)) return car().setInt(prop, value, areas);
        Object m = cpm(c);
        if (m == null) return false;
        for (int a : areas) {
            try {
                cpmMethod(m, "setIntProperty", int.class, int.class, int.class).invoke(m, prop, a, value);
                Log.i(TAG, String.format("set 0x%08x area 0x%x = 0x%x", prop, a, value));
                return true;
            } catch (Throwable ignored) {}
        }
        Log.w(TAG, String.format("set 0x%08x = 0x%x ไม่ผ่านทุก area", prop, value));
        return false;
    }

    static boolean setFloat(Context c, int prop, float value, int... areas) {
        if (sim(c)) return car().setFloat(prop, value, areas);
        Object m = cpm(c);
        if (m == null) return false;
        boolean any = false;
        for (int a : areas) {   // อุณหภูมิ: ตั้งทุก area (คนขับ+ผู้โดยสาร) ไม่ใช่แค่ area แรก
            try {
                cpmMethod(m, "setFloatProperty", int.class, int.class, float.class).invoke(m, prop, a, value);
                any = true;
            } catch (Throwable ignored) {}
        }
        Log.i(TAG, String.format("setFloat 0x%08x = %.1f %s", prop, value, any ? "ok" : "ไม่ผ่าน"));
        return any;
    }

    /**
     * เปิด/ปิดแอร์ให้ได้สถานะที่ต้องการ — adaptapi ของรถแปลงเป็น "กดปุ่ม" (ส่ง 1 ทั้งเปิดและปิด = สลับ)
     * ถ้าสั่งตรง ๆ ตอนสถานะตรงอยู่แล้วจะกลายเป็นปิด → อ่านก่อน สั่งเฉพาะตอนต้องเปลี่ยน (พบจากระบบเทส emulator 30 พ.ย.)
     */
    static boolean setAc(Context c, boolean on) {
        Boolean cur = getBool(c, HVAC_AC_ON, HVAC_AREAS);
        if (cur == null) { Log.w(TAG, "อ่านสถานะ A/C ไม่ได้ → ไม่สั่ง (คำสั่งนี้เป็นสลับ สั่งมั่วอาจกลายเป็นตรงข้าม)"); return false; }
        if (cur == on) { Log.i(TAG, "A/C เป็น " + on + " อยู่แล้ว ไม่สั่งซ้ำ"); return true; }
        return setBool(c, HVAC_AC_ON, on, HVAC_AREAS);
    }

    static boolean setBool(Context c, int prop, boolean value, int... areas) {
        if (sim(c)) return car().setBool(prop, value, areas);
        Object m = cpm(c);
        if (m == null) return false;
        for (int a : areas) {
            try {
                cpmMethod(m, "setBooleanProperty", int.class, int.class, boolean.class).invoke(m, prop, a, value);
                Log.i(TAG, String.format("setBool 0x%08x area 0x%x = %s", prop, a, value));
                return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }
}
