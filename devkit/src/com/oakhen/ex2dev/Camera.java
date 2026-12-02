package com.oakhen.ex2dev;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * เรียกกล้องรอบคัน 360 / AVM ของ ECARX ตามสั่ง (เปิดได้ตอนเกียร์ P/คลาน)
 *
 * กลไก (ยืนยันบนรถจริง 2 ธ.ค.): แอปกล้อง com.ecarx.parking ลงทะเบียน action
 *   ecarx.intent.action.ECARX_VR_APP_OPEN + category ...ECARX_VR_APP_OPEN_360
 * (ช่องทางที่ผู้ช่วยเสียงใช้สั่ง "เปิด 360") — ยิง intent นี้แล้ว evsapp (native)
 * วาดภาพกล้อง overlay ทับทุก activity (รวม CarPlay) ภาพสด
 *
 * ปิด: evsapp ไม่รับ event ที่ inject (ทัช/คีย์), property INFO_ID_AVM_SHOW_MODE
 * (0x2140A668) เขียนไม่ติด (status 3) → ปิดโดยผู้ใช้แตะ X ที่จอรถ หรือเปลี่ยนเกียร์
 * จึงมีแค่ "เปิด" จากแอป ส่วน "ปิด" พึ่งหน้าจอรถ
 */
public class Camera {
    static final String TAG = "EX2Camera";
    static final String ACT = "ecarx.intent.action.ECARX_VR_APP_OPEN";
    static final String CAT = "ecarx.intent.category.ECARX_VR_APP_OPEN_360";

    /** เปิดกล้องรอบคัน 360 บนจอรถ · true = ยิง intent สำเร็จ */
    static boolean open360(Context c) {
        try {
            Intent i = new Intent(ACT);
            i.addCategory(CAT);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            c.getApplicationContext().startActivity(i);
            Log.i(TAG, "open360 → ยิง intent แล้ว");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "open360: " + t);
            return false;
        }
    }
}
