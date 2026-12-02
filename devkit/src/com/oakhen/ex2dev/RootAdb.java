package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

/**
 * ทาง root ของแอป: Termux adb client → adbd ของรถเอง (127.0.0.1:5555 รันเป็น root, SELinux su = permissive)
 * แอปเรา (system_app) เรียก su ไม่ได้ (error=13) — ทางนี้ทางเดียวที่มี
 * adbd ของ ROM นี้ยึดพอร์ต 5037 ไว้เอง → adb server ใน Termux ต้องใช้พอร์ตอื่น (-P 5038)
 * ~0.1 วิ/คำสั่ง (+ ~0.5 วิ ค่าเรียก Termux)
 */
final class RootAdb {
    private static final String TAG = "EX2Root";

    private RootAdb() {}

    /**
     * รัน remote (ห้ามมี ') ใน sh ของ adbd ที่เป็น root
     * ลองซ้ำ (kill-server แล้วต่อใหม่) เฉพาะเมื่อ "ยังไม่ได้เริ่มรัน" (ไม่มี marker) — คำสั่งที่รันไปแล้วบางส่วนจะไม่ถูกรันซ้ำ
     */
    static TermuxRun.Result run(Context c, String remote, long timeoutMs) {
        if (remote.indexOf('\'') >= 0) throw new IllegalArgumentException("remote มี '");
        String rq = "'echo ADB_START; " + remote + "'";
        String script = "A='adb -P 5038'; S=127.0.0.1:5555; $A connect $S >/dev/null 2>&1; "
                + "o=$($A -s $S shell " + rq + " 2>&1); case \"$o\" in *ADB_START*) echo \"$o\";; *) "
                + "$A kill-server >/dev/null 2>&1; $A connect $S >/dev/null 2>&1; sleep 1; $A -s $S shell " + rq + " 2>&1;; esac";
        TermuxRun.Result r = TermuxRun.run(c, script, null, timeoutMs);
        if (!r.out.contains("ADB_START")) Log.w(TAG, "ต่อ adbd ไม่ได้: " + r + " out=" + r.out.trim());
        return r;
    }

    /** ได้รันจริงและจบด้วย marker ที่ remote echo เอง */
    static boolean ok(TermuxRun.Result r, String marker) {
        return r.fail == null && r.out.contains("ADB_START") && r.out.contains(marker);
    }
}
