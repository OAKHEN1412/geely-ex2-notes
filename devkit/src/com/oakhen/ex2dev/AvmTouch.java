package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

/**
 * สลับมุมกล้องรอบคันจากรีโมท = ทำท่านิ้วแบบเดียวกับคนแตะจอ (docs/19 เฟส 3.9)
 *
 * evsapp (หน้า 360°, native) อ่านจอสัมผัส /dev/input/event4 ตรง ๆ ไม่ผ่านระบบ input ของ Android
 * → InputManager.injectInputEvent ไปไม่ถึง ต้องเขียน event ลงอุปกรณ์เอง ซึ่งต้องเป็น root
 * ทาง root ที่มี: Termux adb client → adbd ของรถเอง (127.0.0.1:5555 เป็น root) → sendevent  (~0.1 วิ/ครั้ง)
 * adbd ของ ROM นี้ยึดพอร์ต 5037 ไว้เอง → adb server ใน Termux ต้องใช้พอร์ตอื่น (-P 5038)
 *
 * ท่าที่ evsapp รับ (วัดจริง 2 ธ.ค. ที่จอ 1920×1080):
 *   2D: ปัดขึ้น/ลง ≥ 200 px บนภาพซ้าย → มุมหลัง (vision 3) / มุมหน้า (vision 0) · แตะปุ่มเมนูไม่มีผล
 *   ปุ่มลูกบาศก์ (190,72) → สลับ 2D ↔ 3D (vision 8)
 *   3D: ปัดซ้าย/ขวาบนภาพซ้าย → หมุนมุมมองรอบคันอิสระ (เห็นด้านข้าง)
 * ความปลอดภัย: ยิงท่าเฉพาะตอนจอแสดงหน้า 360° อยู่จริง (ไม่งั้นนิ้วปลอมจะไปโดนแอปอื่น/แผนที่) และรถไม่วิ่ง (WebDash เช็ก)
 */
final class AvmTouch {
    private static final String TAG = "EX2Avm";
    private static final int BTN3D_X = 190, BTN3D_Y = 72;
    private static int sTrack = 3000;

    private AvmTouch() {}

    // ---- เขียน input_event ตรง ๆ (แทน sendevent ทีละตัว ~45 โปรเซส/การปัด ≈ 0.7 วิ) ----
    // struct input_event บน arm64 = timeval(16) + type u16 + code u16 + value s32 = 24 byte (เวลา kernel ใส่เอง)
    // ส่งเป็น base64 ก้อนละไม่เกิน ~40 event: stdout ของ toybox base64 บัฟเฟอร์ 1 KB → ก้อนเล็กกว่านั้น = เขียนครั้งเดียว
    // ไม่ผ่า event กลางตัว (evdev ทิ้งเศษ < 24 byte)
    private static final class Ev {
        final java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        Ev e(int type, int code, int value) {
            byte[] r = new byte[24];
            java.nio.ByteBuffer.wrap(r).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(0).putLong(0)
                    .putShort((short) type).putShort((short) code).putInt(value);
            b.write(r, 0, 24);
            return this;
        }
        Ev syn() { return e(0, 0, 0); }
        String w() { return "w " + android.util.Base64.encodeToString(b.toByteArray(), android.util.Base64.NO_WRAP) + ";"; }
    }

    private static Ev down(int x, int y) {
        return new Ev().e(3, 47, 0).e(3, 57, ++sTrack).e(3, 53, x).e(3, 54, y).e(3, 48, 10).e(3, 58, 50).e(1, 330, 1).syn();
    }

    private static String up() { return new Ev().e(3, 57, -1).e(1, 330, 0).syn().w(); }

    private static String tap(int x, int y) { return down(x, y).w() + "sleep 0.08;" + up(); }

    private static String swipe(int x1, int y1, int x2, int y2) {
        StringBuilder s = new StringBuilder(down(x1, y1).w());
        for (int i = 1; i <= 10; i += 2) {   // 10 จุด เป็น 5 ก้อน ก้อนละ 2 จุด
            Ev m = new Ev();
            for (int k = i; k <= i + 1; k++) m.e(3, 53, x1 + (x2 - x1) * k / 10).e(3, 54, y1 + (y2 - y1) * k / 10).syn();
            s.append(m.w()).append("sleep 0.03;");
        }
        return s.append(up()).toString();
    }

    /**
     * @param v front | rear | 3d | 2d | rotl | rotr | close (แตะ X ปิดหน้า 360°)
     * @return null = สำเร็จ · ไม่งั้นรหัส error (not_visible / bad_view / root)
     */
    static synchronized String view(Context c, String v) {
        int m = AvmCapture.is3d();
        if (m < 0) return "not_visible";
        String toggle = tap(BTN3D_X, BTN3D_Y) + "sleep 1.6;";   // 3D เพิ่งเปิดใหม่ ~1 วิแรกไม่รับการปัด
        String g;
        switch (v) {
            case "front": g = (m == 1 ? toggle : "") + swipe(600, 300, 600, 900); break;
            case "rear":  g = (m == 1 ? toggle : "") + swipe(600, 900, 600, 300); break;
            case "2d":    g = m == 1 ? toggle : ""; break;
            case "3d":    g = m == 0 ? toggle : ""; break;
            case "rotl":  g = (m == 0 ? toggle : "") + swipe(950, 600, 350, 600); break;
            case "rotr":  g = (m == 0 ? toggle : "") + swipe(350, 600, 950, 600); break;
            case "close": g = tap(1840, 72); break;
            default: return "bad_view";
        }
        if (g.isEmpty()) return null;
        // ปลอดภัย: (1) เส้นตาย — Termux/adb ช้า เกิน 6 วิแล้วไม่ยิง (หน้า 360° อาจปิดไปแล้ว นิ้วปลอมจะไปโดนแผนที่)
        // (2) ปล่อยนิ้วก่อนเริ่ม และ trap ปล่อยนิ้วเสมอเมื่อ shell จบ (ถูกตัดกลางท่า = นิ้วค้างบนจอ)
        long deadline = System.currentTimeMillis() / 1000 + 6;
        String rel = up();
        String remote = "D=/dev/input/event4; w(){ echo $1 | base64 -d > $D || exit 3; }; "
                + "[ $(date +%s) -le " + deadline + " ] || { echo LATE; exit 4; }; "
                + rel + " trap \"" + rel.replace(";", " ;").trim() + "\" EXIT; " + g + "echo TOUCH_OK";
        TermuxRun.Result r = RootAdb.run(c, remote, 8000);
        if (!RootAdb.ok(r, "TOUCH_OK")) {
            Log.w(TAG, "view " + v + " → " + r + " out=" + r.out.trim());
            return r.out.contains("LATE") ? "late" : "root";
        }
        return null;
    }
}
