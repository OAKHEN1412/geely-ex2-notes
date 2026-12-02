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

    private static String tap(int x, int y) {
        int id = ++sTrack;
        return "sendevent $D 3 47 0;sendevent $D 3 57 " + id + ";sendevent $D 3 53 " + x + ";sendevent $D 3 54 " + y
                + ";sendevent $D 3 48 10;sendevent $D 3 58 50;sendevent $D 1 330 1;sendevent $D 0 0 0;sleep 0.08;"
                + "sendevent $D 3 57 -1;sendevent $D 1 330 0;sendevent $D 0 0 0;";
    }

    private static String swipe(int x1, int y1, int x2, int y2) {
        int id = ++sTrack;
        StringBuilder s = new StringBuilder("sendevent $D 3 47 0;sendevent $D 3 57 " + id + ";sendevent $D 3 53 " + x1
                + ";sendevent $D 3 54 " + y1 + ";sendevent $D 3 48 10;sendevent $D 3 58 50;sendevent $D 1 330 1;sendevent $D 0 0 0;");
        for (int i = 1; i <= 10; i++) {
            s.append("sendevent $D 3 53 ").append(x1 + (x2 - x1) * i / 10).append(";sendevent $D 3 54 ")
                    .append(y1 + (y2 - y1) * i / 10).append(";sendevent $D 0 0 0;sleep 0.02;");
        }
        return s.append("sendevent $D 3 57 -1;sendevent $D 1 330 0;sendevent $D 0 0 0;").toString();
    }

    /**
     * @param v front | rear | 3d | 2d | rotl | rotr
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
            default: return "bad_view";
        }
        if (g.isEmpty()) return null;
        // ไม่มี ' ใน g → ส่งทั้งก้อนใน '...' ให้ sh ของ adbd ตีความ $D เอง
        String script = "adb -P 5038 connect 127.0.0.1:5555 >/dev/null 2>&1; "
                + "adb -P 5038 -s 127.0.0.1:5555 shell 'D=/dev/input/event4;" + g + "echo OK'";
        TermuxRun.Result r = TermuxRun.run(c, script, null, 15000);
        if (r.fail != null || !r.out.contains("OK")) {
            Log.w(TAG, "view " + v + " → " + r + " out=" + r.out.trim());
            return "root";
        }
        return null;
    }
}
