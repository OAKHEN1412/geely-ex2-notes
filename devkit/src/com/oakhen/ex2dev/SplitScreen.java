package com.oakhen.ex2dev;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/**
 * แบ่งจอ 2–3 แอพ = โหมดหน้าต่างอิสระ (freeform) ของ Android 9
 *
 * ===== DESIGN NOTE (รื้อใหม่ธ.ค. 2026) =====
 * ขั้นตอนที่ผู้ใช้เห็น
 *  1. กด "แบ่งจอ" (☰ / เสียง "แบ่งจอ" เฉย ๆ / WebDash /api/split quick=1) → quickSplit(): แอพที่อยู่หน้าจอย่อเหลือซ้ายครึ่งจอ
 *     ช่องขวาเลื่อนเข้ามาเป็นตารางแอพ (SlotPicker, เป้าแตะใหญ่) · แตะแอพ = เปิดเข้าช่องขวา (ตัวเลือกค้างจนหน้าต่างแอพขึ้นจริง)
 *  2. ปิดช่องใดก็ได้ (✕ ของเรา บนแถบหัวหน้าต่าง / ✕ ของระบบ / แอพปิดตัวเอง / ✕ ของตัวเลือกแอพ) → อีกแอพเต็มจอแบบแอพเดี่ยว
 *     (finishSplit): ไม่มีเส้นแบ่ง/พื้นดำ/หน้าต่างเล็ก · แอพที่ไปอยู่ PiP ถูกดึงออกมาเต็มจอ · ช่องที่ปิดด้วย ✕ ของเรา = ปิดแอพนั้น (removeTask)
 *  3. "แบ่งจอล่าสุด" / เสียง "แบ่งจอ ก กับ ข" / หน้าเลือก 2–3 แอพ → launchSet() ใช้ท่อเดียวกัน (ม่านภาพนิ่ง → วาง → รอ → ปุ่ม)
 *     K_LAST เก็บเฉพาะชุดที่ครบทุกช่อง (quick split ที่ยังไม่เลือกแอพขวา ไม่ทับชุดล่าสุด)
 *
 * ทำไมแอพที่แบ่งจอ "หยุดเล่น" (วัดบนเครื่องจำลอง Android 9 ด้วยแอพ probe — devkit/test/split_probe, logcat PROBE + events)
 *  a. [แก้แล้ว] พื้นดำ SplitBackdropActivity เปิดเต็มจอ "ทับ" แอพก่อนย่อ → แอพโดน onPause+onStop ทั้งที่ยังต้องเห็น (ภายหลังย่อค่อย onStart)
 *     → ชุดธรรมดาไม่มี backdrop แล้ว (กรอบเต็มพื้นที่แอพพอดี ไม่มีร่อง) · เหลือเฉพาะชุด CarPlay ที่กรอบไม่เต็มพื้นที่
 *  b. [แก้แล้ว] สลับโฟกัสซ้ำ: เดิม moveTaskToFront ทุก task หลายรอบ + รอบตรวจ toFront ซ้ำทุกวินาที → แอพที่หยุดใน onPause
 *     (pause→resume วนซ้ำ) และแย่งโฟกัสเสียงกันเอง → ตอนนี้ toFront เฉพาะตอนวางแอพ ไม่มีการดึงซ้ำในชุดธรรมดา
 *  c. [ลดแล้ว ลบไม่ได้] relaunch: แอพที่ไม่ประกาศ android:configChanges (screenSize ฯลฯ) จะถูก destroy/create เมื่อขนาดเปลี่ยน
 *     (probe: onDestroy changing=true) = เพลเยอร์ตาย ต้องกด play ใหม่ · ทำได้แค่ลดจำนวนครั้ง: เปิดแอพใหม่ด้วย launch bounds ตรง ๆ
 *     (0 relaunch) · แอพที่รันอยู่ ย่อครั้งเดียว (1 relaunch) · ไม่เปลี่ยนซ้ำถ้ากรอบตรงแล้ว · ไม่ force-stop (pid เดิม) ·
 *     แอพที่ประกาศ configChanges (YouTube/Maps ส่วนใหญ่) = 0 relaunch (probe C: onConfigurationChanged อย่างเดียว)
 *  d. [Android 9 ทำไม่ได้] multi-resume มาใน Android 10: Android 9 มี activity RESUMED ได้ตัวเดียว (ตัวที่โฟกัส) อีกหน้าต่างเป็น
 *     PAUSED แต่ยัง visible (ไม่ onStop) · แอพที่หยุดเพลงใน onPause จึงหยุดเมื่อผู้ใช้แตะอีกฝั่ง — ทำอะไรจากฝั่งเราไม่ได้
 *     (docked/SPLIT_SCREEN_PRIMARY มีกฎเดียวกัน และต้องพึ่ง Divider ของ SystemUI รถที่ไม่เคยยืนยัน → คง freeform ที่ยืนยันบนรถแล้ว)
 *     สิ่งที่ทำได้: ไม่ทำให้ฝั่งที่ไม่ได้แตะหยุดเพิ่ม (a,b) · ไม่ขอ audio focus เลย
 *  e. [Android ทำไม่ได้] โฟกัสเสียง: สองแอพเล่นเพลงพร้อมกันไม่ได้ (แอพที่สองขอ focus → แอพแรกได้ LOSS ตามกติกา) · เสียงนำทางยังแทรกได้ปกติ
 *
 * ความลื่น (JIT ปิด → ห้ามงาน Java ต่อเฟรม)
 *  - SplitCurtain: ภาพนิ่งของจอ (SurfaceControl.screenshot ตัวเดียวกับ AvmCapture) คลุมขณะย่อ/ขยาย → ไม่เห็นหน้าหลักแวบ/หน้าต่างกระโดดกลางจอ
 *    เปิดเมื่อเกียร์ P เท่านั้น + เฝ้าเกียร์ 250 ms (กฎซ้อนเต็มจอ) · ช่องขวาเลื่อนเข้าด้วย ViewPropertyAnimator (GPU: ต้อง FLAG_HARDWARE_ACCELERATED
 *    เพราะหน้าต่างลอยจาก Service วาดซอฟต์แวร์ถ้าไม่ขอ) · animOff ระหว่างย้าย
 *  - รอแบบ event-driven (ถาม getAllStackInfos ทุก 40 ms จน task อยู่ในกรอบ) แทนตัวจับเวลา 3.4 วิเดิม → พร้อมใน ~0.5 วิบนเครื่องจำลอง
 *  - เต็มจอสะอาด (leaveWindow): กรอบ = พื้นที่แอพ (ไม่ใช่ทั้งจอ — เดิมแอพไปอยู่ใต้แถบล่างรถ) และเด้งผ่าน freeform เต็มจออีกรอบเพื่อล้าง
 *    caption ค้าง (วัดแล้ว: เปลี่ยนโหมดอย่างเดียวค้างกรอบครึ่งจอ; ขยายแล้วเปลี่ยนโหมดค้าง caption 42px)
 *
 * ข้อจำกัด/ความเสี่ยงที่ต้องยืนยันบนรถ: ดูรายงานส่งมอบ · เดิม (ยังใช้อยู่ในชุด CarPlay):
 *  - เปิดครั้งแรก: ตั้ง Settings.Global 3 ค่า (development_settings_enabled, enable_freeform_support,
 *    force_resizable_activities) = 1 แล้ว "รีบูตจอ 1 ครั้ง" — วิธีเดียวกับ CentralEXAuto (SplitScreen) ที่ใช้กับจอนี้
 *  - เปิดแอพ: ActivityOptions.setLaunchBounds + setLaunchWindowingMode(FREEFORM=5) (hidden → reflection)
 *    แอพที่เปิดค้างอยู่แล้ว task เดิมจะไม่ยอมเปลี่ยนโหมด → ย้ายด้วย IActivityManager.setTaskWindowingMode
 *    + resizeTask (= `am task resize`) · ไม่ force-stop (เคยตัด CarPlay/นำทางที่กำลังใช้)
 *  เราเป็น uid system: เขียน Settings.Global / เรียก API ซ่อน (รวม removeTask) ได้เอง ไม่ต้องพึ่ง adb
 */
final class SplitScreen {
    static final String TAG = "EX2Split";
    static final int WINDOWING_MODE_FULLSCREEN = 1;
    static final int WINDOWING_MODE_PINNED = 2;
    static final int WINDOWING_MODE_FREEFORM = 5;
    static final String[] KEYS = {"development_settings_enabled", "enable_freeform_support", "force_resizable_activities"};

    private SplitScreen() {}

    private static Handler sWorker;
    /** app context ล่าสุดที่เข้ามาทางทางเข้าแบ่งจอ — ให้ setMode (ไม่มี Context) เช็คเกียร์ได้ */
    private static volatile Context sApp;

    /** เกียร์ R ตอนนี้ (กล้องถอยขึ้น) → ห้ามดึง task/stack ใดขึ้นหน้า (อาจทับกล้องถอยถ้ากล้องเป็น activity) */
    static boolean reverseNow(Context c) {
        if (c == null) c = sApp;
        if (c == null) return false;
        try { return ReverseWatch.isReverse(ReverseWatch.readGear(c)); } catch (Throwable t) { return false; }
    }
    /** เธรดเบื้องหลังเดียวสำหรับสั่งหน้าต่าง (ทำตามลำดับ ไม่บล็อกหน้าจอ) */
    static synchronized Handler worker() {
        if (sWorker == null) {
            HandlerThread t = new HandlerThread("ex2-split");
            t.start();
            sWorker = new Handler(t.getLooper());
        }
        return sWorker;
    }

    static boolean freeformReady(Context c) {
        for (String k : KEYS) {
            if (Settings.Global.getInt(c.getContentResolver(), k, 0) != 1) return false;
        }
        return true;
    }

    /** ตั้ง 3 ค่า — true = มีค่าที่เปลี่ยน (ต้องรีบูตจอให้มีผล) */
    static boolean enableFreeform(Context c) {
        boolean changed = false;
        for (String k : KEYS) {
            if (Settings.Global.getInt(c.getContentResolver(), k, 0) != 1) {
                Settings.Global.putInt(c.getContentResolver(), k, 1);
                changed = true;
            }
        }
        return changed;
    }

    static final String[] EXTRA = {"com.njda.carplay/.platform.adapter.CarplayActivity"};

    /** แอพที่มีไอคอนบนหน้าหลัก (ยกเว้นตัวเอง) + EXTRA เรียงตามชื่อ */
    static List<ResolveInfo> launchables(Context c) {
        final PackageManager pm = c.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> all = pm.queryIntentActivities(i, 0);
        List<ResolveInfo> out = new ArrayList<ResolveInfo>();
        for (ResolveInfo r : all) {
            if (!c.getPackageName().equals(r.activityInfo.packageName)) out.add(r);
        }
        // แอพระบบที่ไม่มีไอคอน launcher แต่เปิดเป็นหน้าต่างได้ (ทดสอบบนรถ 2026-09-29: CarPlay ย่อครึ่งจอได้)
        for (String s : EXTRA) {
            try {
                ResolveInfo r = pm.resolveActivity(new Intent(Intent.ACTION_MAIN)
                        .setComponent(ComponentName.unflattenFromString(s)), 0);
                if (r != null && r.activityInfo != null) out.add(r);
            } catch (Throwable ignored) {}
        }
        Collections.sort(out, new Comparator<ResolveInfo>() {
            public int compare(ResolveInfo a, ResolveInfo b) {
                return String.valueOf(a.loadLabel(pm)).compareToIgnoreCase(String.valueOf(b.loadLabel(pm)));
            }
        });
        return out;
    }

    /** พื้นที่ใช้งาน (ใต้แถบบน, เหนือแถบล่าง) แบ่งเป็น n คอลัมน์เท่ากัน */
    static Rect[] layout(Context c, int n) {
        WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        Point p = new Point();
        wm.getDefaultDisplay().getSize(p);   // ขนาดพื้นที่แอพ (ไม่รวมแถบล่าง)
        int top = 0;
        int id = c.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (id > 0) top = c.getResources().getDimensionPixelSize(id);
        int gap = 0, w = (p.x - gap * (n - 1)) / n;   // 0 = ชิดกัน (ไม่มี backdrop แล้ว ร่องจะเห็นหน้าหลักข้างหลัง)
        Rect[] r = new Rect[n];
        for (int k = 0; k < n; k++) {
            int left = k * (w + gap);
            r[k] = new Rect(left, top, (k == n - 1) ? p.x : left + w, p.y);
        }
        return r;
    }

    // ---------- CarPlay: ภาพจาก iPhone ตายตัว 1920×968 (log [DADAO_CP] mViewArea) — ย่อแล้วต้องคงสัดส่วน ไม่งั้นถูกบีบ ----------
    static final String CARPLAY_PKG = "com.njda.carplay";
    static final int CP_W = 1920, CP_H = 968, CP_WIN_W = 1280;
    static final String K_CP_W = "split_cp_w";   // ความกว้าง CarPlay ที่ผู้ใช้ลากไว้ล่าสุด = ค่าเริ่มต้นครั้งต่อไป

    static boolean isCarPlay(ComponentName c) { return c != null && CARPLAY_PKG.equals(c.getPackageName()); }

    /** ชุดที่มี CarPlay → เรียงเป็น [ซ้ายเต็มสูง, CarPlay ขวาบน, ขวาล่าง] (null = ช่องว่าง ให้เลือกแอพ) · ไม่มี CarPlay = คืนเดิม */
    static List<ComponentName> arrange(List<ComponentName> apps) {
        ComponentName cp = null;
        List<ComponentName> others = new ArrayList<ComponentName>();
        for (ComponentName c : apps) {
            if (c == null) continue;
            if (isCarPlay(c)) cp = c; else others.add(c);
        }
        if (cp == null) return others;
        List<ComponentName> out = new ArrayList<ComponentName>();
        out.add(others.size() > 0 ? others.get(0) : null);
        out.add(cp);
        out.add(others.size() > 1 ? others.get(1) : null);
        return out;
    }

    /** ชุดที่ arrange แล้ว → กรอบแต่ละช่อง */
    static Rect[] layoutFor(Context c, List<ComponentName> apps) {
        if (!isCarPlayLayout(apps)) {
            Rect[] base = layout(c, apps.size());
            if (isNavPair(apps)) {   // มี Maps/Waze 1 ใน 2 → แมพแคบ 1/3 (ค่าคงที่ใน SplitMath) · ทุกทางเปิดแบ่งจอผ่านที่นี่ (begin)
                int[][] b = SplitMath.pair(base[0].left, base[0].top, base[1].right, base[0].bottom,
                        apps.get(0) != null && SplitMath.isNav(apps.get(0).getPackageName()),
                        apps.get(1) != null && SplitMath.isNav(apps.get(1).getPackageName()));
                for (int k = 0; k < 2; k++) base[k] = new Rect(b[k][0], b[k][1], b[k][2], b[k][3]);
            }
            return base;
        }
        Rect[] out = {new Rect(), new Rect(), new Rect()};
        CarPlayDivider.compute(layout(c, 1)[0], Prefs.of(c).getInt(K_CP_W, CP_WIN_W), out);
        return out;
    }

    /** ชุด 2 ช่องธรรมดาที่มีแอพนำทาง (ช่องว่างนับว่าไม่ใช่แมพ) */
    static boolean isNavPair(List<ComponentName> apps) {
        if (apps == null || apps.size() != 2) return false;
        boolean a = apps.get(0) != null && SplitMath.isNav(apps.get(0).getPackageName());
        boolean b = apps.get(1) != null && SplitMath.isNav(apps.get(1).getPackageName());
        return SplitMath.navLayout(a, b);
    }

    static boolean isCarPlayLayout(List<ComponentName> apps) { return apps.size() == 3 && isCarPlay(apps.get(1)); }

    /** กรอบเรียงเป็นแถวเดียวซ้าย→ขวา (เส้นแบ่งลากได้เฉพาะแบบนี้) */
    static boolean isRow(Rect[] r) {
        for (int i = 1; i < r.length; i++) if (r[i].top != r[0].top || r[i].bottom != r[0].bottom || r[i].left < r[i - 1].right) return false;
        return true;
    }

    static String flatten(List<ComponentName> apps) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < apps.size(); i++) {
            ComponentName c = apps.get(i);
            if (i > 0) sb.append('|');
            sb.append(c == null ? "_" : c.flattenToString());
        }
        return sb.toString();
    }

    /** เปิด (หรือย้าย) แอพให้อยู่ในกรอบ bounds แบบหน้าต่างอิสระ */
    static boolean place(Context c, ComponentName cn, Rect bounds) {
        if (reverseNow(c)) { Log.i(TAG, "place: เกียร์ R ไม่เปิด/ย้าย " + cn.getPackageName()); return false; }
        Integer task = runningTaskOf(c, cn.getPackageName());
        if (task != null && moveTask(task, bounds)) {
            toFront(c, task);
            Log.i(TAG, cn.getPackageName() + " task " + task + " -> " + bounds.toShortString());
            return true;
        }
        // task เดิมย้ายไม่ได้ → ไม่ force-stop (เคยทำ: ตัด CarPlay/นำทางที่กำลังใช้) — เปิดด้วย ActivityOptions ต่อไป
        if (task != null) Log.w(TAG, "place: ย้าย task " + task + " ไม่ได้ (" + cn.getPackageName() + ")");
        try {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(cn)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            ActivityOptions o = ActivityOptions.makeBasic();
            o.setLaunchBounds(bounds);
            try {
                ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(o, WINDOWING_MODE_FREEFORM);
            } catch (Throwable t) { Log.w(TAG, "setLaunchWindowingMode", t); }
            c.startActivity(i, o.toBundle());
            Log.i(TAG, "start " + cn.flattenToShortString() + " @ " + bounds.toShortString());
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "start " + cn, t);
            return false;
        }
    }

    /**
     * ย้ำให้แอพอยู่ในกรอบของมัน (เรียกหลังเปิดครบ)
     * บนจอรถ (ทดสอบ 2026-09-28): แอพแรกเข้า freeform ตาม ActivityOptions แต่แอพที่ 2 ที่เปิดตามติด ๆ
     * ไปโผล่ใน stack fullscreen → ย้าย task ด้วย setTaskWindowingMode(FREEFORM)+resizeTask ใช้ได้จริง
     * (เทียบ `am stack move-task` + `am task resize` บนรถแล้ว)
     */
    static void enforce(Context c, List<ComponentName> apps, Rect[] r) {
        for (int k = 0; k < apps.size() && k < r.length; k++) {
            if (apps.get(k) == null) continue;
            Integer task = runningTaskOf(c, apps.get(k).getPackageName());
            if (task == null) { Log.w(TAG, "enforce: ไม่เจอ task " + apps.get(k).getPackageName()); continue; }
            boolean ok = moveTask(task, r[k]);
            toFront(c, task);
            Log.i(TAG, "enforce " + apps.get(k).getPackageName() + " task " + task + " -> " + r[k].toShortString() + " " + ok);
        }
    }

    /** เปิดพื้นหลังดำเต็มจอ (บังวอลเปเปอร์) — ต้องเปิดก่อนแอพที่แบ่ง */
    static void showBackdrop(Context c) {
        try {
            Intent i = new Intent(c, SplitBackdropActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ActivityOptions o = ActivityOptions.makeBasic();
            try {   // บังคับเต็มจอ — เปิด freeform ไว้ ระบบอาจเปิดเป็นหน้าต่าง
                ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class).invoke(o, WINDOWING_MODE_FULLSCREEN);
            } catch (Throwable t) { Log.w(TAG, "backdrop windowing mode", t); }
            c.startActivity(i, o.toBundle());
        } catch (Throwable t) { Log.w(TAG, "backdrop", t); }
    }

    /** ปุ่ม "คืนเต็มจอ" = จบแบ่งจอแบบเดียวกับ endSession
     *  (ตัวเก่าสั่งเต็มจอ+ขึ้นหน้าทุก task เรียงใหม่→เก่า = แอพเก่าสุดโผล่บนสุด และไม่ resize ก่อน = ค้างครึ่งจอ) */
    static void exitAll(Context c) { SplitResume.cancel(c); endSession(c); }   // ผู้ใช้สั่งเลิกเอง = ไม่ auto กลับมา

    /** เวลาที่เริ่มเปิดชุดล่าสุด — ช่วงจัดหน้าต่างพื้นดำอาจถูกบังชั่วคราว ห้ามจบแบ่งจอ */
    static volatile long sLaunchAt;
    /** รอบของแบ่งจอ: เพิ่มทุกครั้งที่เปิดชุดใหม่/จบ — งานที่ตั้งเวลาไว้เช็คแล้วยกเลิกตัวเองถ้ารอบเปลี่ยน
     *  (กันงาน enforce/toFront ค้างคิวดึงหน้าต่างทับกล้องถอย/หน้าหลักหลังผู้ใช้ออกจากแบ่งจอแล้ว) */
    static volatile int sGen;

    // ---------- ลำดับหน้าต่างจริงของจอหลัก (IActivityManager.getAllStackInfos: stack บน→ล่าง) ----------
    static final class TaskRec {
        int id, mode; String pkg, name; boolean visible; Rect bounds;
        public String toString() { return id + ":" + pkg + (visible ? "" : "(hidden)") + " m" + mode; }
    }

    /** task บน display 0 เรียงบน→ล่าง (รวมข้อมูลโหมด/มองเห็น/กรอบ) · ว่าง = อ่านไม่ได้ */
    static List<TaskRec> tasks() {
        List<TaskRec> out = new ArrayList<TaskRec>();
        try {
            Object s = iam();
            List<?> stacks = (List<?>) s.getClass().getMethod("getAllStackInfos").invoke(s);
            for (Object si : stacks) {
                Class<?> k = si.getClass();
                if (k.getField("displayId").getInt(si) != 0) continue;   // จอคลัสเตอร์/virtual display ไม่ยุ่ง
                boolean vis = k.getField("visible").getBoolean(si);
                int[] ids = (int[]) k.getField("taskIds").get(si);
                String[] names = (String[]) k.getField("taskNames").get(si);
                Rect[] tb = (Rect[]) k.getField("taskBounds").get(si);
                int mode = 0;
                try {
                    Object cfg = k.getField("configuration").get(si);
                    Object wc = cfg.getClass().getField("windowConfiguration").get(cfg);
                    mode = (Integer) wc.getClass().getMethod("getWindowingMode").invoke(wc);
                } catch (Throwable ignored) {}
                for (int i = ids.length - 1; i >= 0; i--) {   // task ท้าย array = บนสุดของ stack
                    TaskRec r = new TaskRec();
                    r.id = ids[i]; r.mode = mode; r.visible = vis;
                    r.name = names != null && i < names.length ? names[i] : "";
                    ComponentName cn = ComponentName.unflattenFromString(r.name);
                    r.pkg = cn != null ? cn.getPackageName() : r.name;
                    r.bounds = tb != null && i < tb.length ? tb[i] : null;
                    out.add(r);
                }
            }
        } catch (Throwable t) { Log.w(TAG, "getAllStackInfos", t); }
        return out;
    }

    private static java.util.Set<String> sHomes;
    private static long sHomesAt;
    /** แพ็กเกจที่มี HOME activity ทุกตัว (ไม่ว่าตั้งเป็นค่าเริ่มต้นหรือยัง — ถ้ามีสองตัวแล้วไม่ได้เลือก resolveActivity ได้ "android") · cache 30 วิ · ไม่รวม FallbackHome ของ Settings */
    static synchronized java.util.Set<String> homePkgs(Context c) {
        long now = System.currentTimeMillis();
        if (sHomes != null && now - sHomesAt < 30_000) return sHomes;
        java.util.Set<String> out = new HashSet<String>();
        try {
            List<ResolveInfo> l = c.getPackageManager().queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            if (l != null) for (ResolveInfo r : l) {
                if (r.activityInfo == null) continue;
                if ("com.android.settings".equals(r.activityInfo.packageName) && r.activityInfo.name.endsWith("FallbackHome")) continue;
                out.add(r.activityInfo.packageName);
            }
        } catch (Throwable ignored) {}
        if (out.isEmpty()) return java.util.Collections.<String>emptySet();   // อ่านไม่ได้ → ไม่จำ ถามใหม่รอบหน้า
        sHomes = out; sHomesAt = now;
        return out;
    }

    /**
     * task นี้คือหน้าหลักของรถไหม · หน้าหลักเป็นแอปเราเอง (TeslaHomeActivity, 12 ธ.ค.) → ต้องดูชื่อ activity ด้วย
     * ไม่งั้นหน้า OAKHEN/พื้นดำแบ่งจอ (แพ็กเกจเดียวกัน) จะถูกนับเป็นหน้าหลักแล้วจบแบ่งจอเอง
     */
    static boolean isHome(Context c, TaskRec t) {
        if (t == null || t.pkg == null || !homePkgs(c).contains(t.pkg)) return false;
        if (!t.pkg.equals(c.getPackageName())) return true;
        return t.name != null && t.name.endsWith("TeslaHomeActivity");
    }

    static boolean isBackdrop(TaskRec r) { return r.name != null && r.name.endsWith("SplitBackdropActivity"); }

    /**
     * แบ่งจอถูกบัง (กดหน้าหลัก / เปิดแอพเต็มจออื่น) → จบแบ่งจอ: เอาปุ่ม/เส้นแบ่ง/พื้นดำออก และคืนหน้าต่างทุกบานเป็นเต็มจอ
     * ไม่งั้น task ค้างโหมดหน้าต่าง → เปิดแอพจากหน้าหลักรถทีหลัง ระบบดึงหน้าต่างครึ่งจอเดิมขึ้นมา (บั๊กที่เจอกับ YouTube)
     * task บนสุดที่ไม่ใช่หน้าหลัก (= แอพที่เพิ่งกดเปิด) ขึ้นหน้าเป็นเต็มจอ ที่เหลือคืนแบบอยู่ข้างหลัง
     */
    static void endSession(Context c) { endSession(c, false); }

    /** keepAnimOff = ปิดแอนิเมชันระบบไว้ต่อ (ผู้เรียกคืนเอง) — ใช้ตอนขยายใต้ม่านภาพนิ่ง */
    static void endSession(Context c, boolean keepAnimOff) {
        sApp = c.getApplicationContext();
        sGen++;
        SplitBackButtons.clear(c);
        SplitDividers.clear(c);
        animRestore(c);
        if (keepAnimOff) animOff(c);
        Point ap = new Point();   // พื้นที่แอพ (บนรถไม่รวมแถบล่างของรถ 968–1080) — แอพเต็มจอต้องมีกรอบเท่านี้ ไม่ใช่ทั้งจอ (เดิมใช้ทั้งจอ → แอพไปอยู่ใต้แถบรถ)
        ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getSize(ap);
        try {
            boolean first = true;   // task แรกที่เจอ (ถ้าไม่มีหน้าหลัก/หน้าของเราอยู่บนกว่า) = แอพที่ผู้ใช้เพิ่งเปิด → ขึ้นหน้าเป็นเต็มจอ
            for (TaskRec t : tasks()) {
                String pkg = t.pkg;
                if (isBackdrop(t)) continue;
                if (c.getPackageName().equals(pkg) || isHome(c, t)) { first = false; continue; }   // หน้า OAKHEN/หน้าหลักอยู่บน = ให้อยู่บนต่อ
                if (t.mode == WINDOWING_MODE_PINNED && sSession.contains(pkg)) {   // แอพในชุดที่ไปอยู่ PiP (เช่น Maps ตอนนำทาง) → ดึงออกมาเต็มจอ
                    setMode(t.id, WINDOWING_MODE_FULLSCREEN, first);
                    Log.i(TAG, "endSession: task " + t.id + " " + pkg + " PiP -> fullscreen");
                    first = false;
                    continue;
                }
                if (t.mode != WINDOWING_MODE_FREEFORM && t.mode != WINDOWING_MODE_FULLSCREEN && t.mode != 0) { first = false; continue; }   // PiP ของแอพอื่น/แบ่งจอระบบ ไม่ยุ่ง
                Rect b = t.bounds != null ? t.bounds : taskBounds(t.id);
                boolean windowed = t.mode == WINDOWING_MODE_FREEFORM
                        || (b != null && !b.isEmpty() && (b.width() < ap.x - 8 || b.height() < ap.y - 8));   // เต็มจอแต่ค้างกรอบครึ่งจอ (เทียบพื้นที่แอพ ไม่ใช่ทั้งจอ: ชุดที่จบแล้วมีกรอบ = พื้นที่แอพพอดี)
                if (windowed) {
                    leaveWindow(t.id, new Rect(0, 0, ap.x, ap.y), first);
                    Log.i(TAG, "endSession: task " + t.id + " " + pkg + " -> fullscreen" + (first ? " (top)" : ""));
                }
                if (t.visible) first = false;
            }
        } catch (Throwable t) { Log.w(TAG, "endSession", t); }
        SplitBackdropActivity.dismiss();
        sSession.clear();
    }

    /**
     * หน้าต่าง freeform → เต็มจอ "สะอาด" (วัดบนเครื่องจำลอง Android 9, probe ที่ relaunch และที่รับ configChanges ต่างกัน):
     *  - เปลี่ยนโหมดอย่างเดียว: task ยังจำกรอบครึ่งจอ (เต็มจอแต่กว้างครึ่งเดียว) · resizeTask(null) ล้างไม่ได้ · ปุ่มขยายของระบบก็ไม่ล้าง
     *  - ขยายกรอบ (พื้นที่แอพ) แล้วเปลี่ยนโหมด: กรอบถูก แต่แถบหัวหน้าต่าง freeform (caption) ค้างบนแอพ ดันเนื้อหาลง 42px
     *    (ไม่หายแม้รอ 700 ms) — เด้งผ่าน freeform กรอบเต็มจออีกรอบแล้วกลับเต็มจอ caption ถึงหาย
     *  ไม่ relaunch เพิ่ม (กรอบไม่เปลี่ยนในรอบที่สอง) · ทำใต้ม่านภาพนิ่ง/ปิดแอนิเมชัน
     */
    private static void leaveWindow(int id, Rect all, boolean toTop) {
        if (!resize(id, all)) {
            // task ค้างจากรุ่นก่อน: อยู่โหมดเต็มจอแล้วแต่ยังจำกรอบครึ่งจอ → resize ไม่ได้ ต้องกลับเป็นหน้าต่างก่อน
            setMode(id, WINDOWING_MODE_FREEFORM, false);
            resize(id, all);
        }
        setMode(id, WINDOWING_MODE_FULLSCREEN, toTop);
        setMode(id, WINDOWING_MODE_FREEFORM, false);
        resize(id, all);
        setMode(id, WINDOWING_MODE_FULLSCREEN, toTop);
    }

    private static Integer runningTaskOf(Context c, String pkg) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            for (ActivityManager.RunningTaskInfo t : am.getRunningTasks(30)) {
                ComponentName base = t.baseActivity != null ? t.baseActivity : t.topActivity;
                if (base != null && pkg.equals(base.getPackageName())) return t.id;
            }
        } catch (Throwable t) { Log.w(TAG, "getRunningTasks", t); }
        return null;
    }

    private static Object iam() throws Exception {
        return ActivityManager.class.getMethod("getService").invoke(null);
    }

    private static boolean setMode(int taskId, int mode) { return setMode(taskId, mode, true); }

    private static boolean setMode(int taskId, int mode, boolean toTop) {
        try {
            Object s = iam();
            Method m = s.getClass().getMethod("setTaskWindowingMode", int.class, int.class, boolean.class);
            Object r = m.invoke(s, taskId, mode, toTop && !reverseNow(null));   // เกียร์ R: เปลี่ยนโหมดได้ แต่ไม่ดึงขึ้นหน้า
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            Log.w(TAG, "setTaskWindowingMode " + taskId, t);
            return false;
        }
    }

    /** ดึง task ขึ้นหน้าสุด — Android 9 stack หน้าต่างอิสระไม่ได้อยู่บน stack เต็มจอเสมอ (พื้นดำที่เปิดทีหลังบังได้) */
    static void toFront(Context c, int taskId) {
        if (reverseNow(c)) { Log.i(TAG, "toFront " + taskId + ": เกียร์ R ข้าม"); return; }
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            am.moveTaskToFront(taskId, 0);
        } catch (Throwable t) { Log.w(TAG, "moveTaskToFront " + taskId, t); }
    }

    /** กรอบปัจจุบันของ task — ว่าง/null = เต็มจอ (ใน Android 9 task เต็มจอมี bounds ว่าง) */
    static Rect taskBounds(int taskId) {
        try {
            Object s = iam();
            return (Rect) s.getClass().getMethod("getTaskBounds", int.class).invoke(s, taskId);
        } catch (Throwable t) { return null; }
    }

    /** ปรับกรอบ task ที่เป็นหน้าต่างอยู่แล้ว (คำสั่งเดียว ไม่กระโดด) */
    static boolean resize(int taskId, Rect bounds) {
        try {
            Object s = iam();
            s.getClass().getMethod("resizeTask", int.class, Rect.class, int.class).invoke(s, taskId, bounds, 0);
            return true;
        } catch (Throwable t) {
            // เคสปกติของ task เต็มจอ ("resizeTask not allowed") — log สั้น ๆ ไม่ต้อง stack
            Log.i(TAG, "resizeTask " + taskId + ": " + (t.getCause() != null ? t.getCause().getMessage() : t));
            return false;
        }
    }

    /**
     * ย้าย task เข้ากรอบ — ทำเท่าที่จำเป็น (วัดจากวิดีโอเครื่องจำลอง: การสั่งซ้ำ/เปลี่ยนโหมด = หน้าต่างกระโดด)
     *  - อยู่ถูกที่แล้ว → ไม่ทำอะไร
     *  - เป็นหน้าต่างอยู่แล้ว → resizeTask อย่างเดียว
     *  - เต็มจอ → ต้อง setTaskWindowingMode ก่อน (resizeTask บน task เต็มจอ = "resizeTask not allowed" ใน Android 9)
     *    จังหวะกลางหน้าต่างจะอยู่ขนาดเริ่มต้นกลางจอ → ปิดแอนิเมชันระบบช่วงนั้น (animOff) ให้แวบสั้นที่สุด
     */
    static boolean moveTask(int taskId, Rect bounds) {
        Rect cur = taskBounds(taskId);
        if (cur != null && cur.equals(bounds)) return true;
        // task เต็มจอบางตัวรายงาน bounds = เต็มจอ (ไม่ใช่ว่าง) → resize จะโดน "not allowed"
        // ลอง resize ก่อน (ถ้าเป็นหน้าต่างอยู่แล้ว = คำสั่งเดียว) ไม่ผ่านค่อยเปลี่ยนโหมด — ไม่ต้อง force-stop แอพ
        if (cur != null && !cur.isEmpty() && resize(taskId, bounds)) return true;
        if (!setMode(taskId, WINDOWING_MODE_FREEFORM)) return false;
        return resize(taskId, bounds);
    }

    // ---------- ปิดแอนิเมชันชั่วคราวระหว่างจัดหน้าต่าง ----------
    static final String[] ANIM = {"window_animation_scale", "transition_animation_scale", "animator_duration_scale"};
    private static String[] sAnimSaved;

    static synchronized void animOff(Context c) {
        if (sAnimSaved != null) return;
        sAnimSaved = new String[ANIM.length];
        android.content.SharedPreferences.Editor ed = Prefs.of(c).edit();
        for (int i = 0; i < ANIM.length; i++) {
            String v = Settings.Global.getString(c.getContentResolver(), ANIM[i]);
            sAnimSaved[i] = v;
            ed.putString("anim_saved_" + i, v == null ? "" : v);   // เผื่อ process ตายกลางทาง → DevService คืนค่า
            Settings.Global.putString(c.getContentResolver(), ANIM[i], "0");
        }
        ed.putBoolean("anim_off", true).apply();
    }

    static synchronized void animRestore(Context c) {
        android.content.SharedPreferences sp = Prefs.of(c);
        if (sAnimSaved == null && !sp.getBoolean("anim_off", false)) return;
        for (int i = 0; i < ANIM.length; i++) {
            String v = sAnimSaved != null ? sAnimSaved[i] : sp.getString("anim_saved_" + i, "");
            Settings.Global.putString(c.getContentResolver(), ANIM[i], (v == null || v.isEmpty()) ? "1" : v);
        }
        sAnimSaved = null;
        sp.edit().putBoolean("anim_off", false).apply();
    }

    // ---------- เปิดชุดแบ่งจอ (ใช้ทั้งหน้าแบ่งจอ และปุ่มในกล่องลอย) ----------
    static final String K_LAST = "split_last";

    static List<ComponentName> parse(String s) {
        List<ComponentName> out = new ArrayList<ComponentName>();
        if (s == null) return out;
        for (String p : s.split("\\|")) {
            if ("_".equals(p)) { out.add(null); continue; }   // ช่องว่าง (ชุด CarPlay)
            ComponentName c = ComponentName.unflattenFromString(p);
            if (c != null) out.add(c);
        }
        return out;
    }

    /** WebDash /api/split · null = สำเร็จ, ไม่ใช่ null = ข้อความผิดพลาด (ตัวอักษร a-z_ เท่านั้น) */
    static String webCommand(final Context app, String apps, String quick, String last, String end) {
        if ("1".equals(end)) { SplitResume.cancel(app); worker().post(new Runnable() { public void run() { endSession(app); } }); return null; }
        if ("1".equals(last)) return resumeLast(app);
        if ("1".equals(quick)) { quickSplit(app, null); return null; }
        if (apps != null && !apps.isEmpty()) {
            List<ComponentName> l = parse(apps);
            if (l.size() < 2) return "need_two";
            launchSet(app, l);
            return null;
        }
        return "bad_args";
    }

    /** แบ่งจอชุดล่าสุด (K_LAST) — API last=1 / เสียง "แบ่งจอเดิม" / ปุ่มลอย / auto กลับมา ใช้ทางเดียวกัน · null = สั่งแล้ว, "no_last" = ยังไม่เคยแบ่งครบชุด */
    static String resumeLast(Context ctx) {
        Context app = ctx.getApplicationContext();
        List<ComponentName> l = parse(Prefs.of(app).getString(K_LAST, ""));
        if (l.size() < 2) return "no_last";
        launchSet(app, l);
        return null;
    }

    /** ชุดแบ่งจอเป็นแบบ 2 ช่องธรรมดา (ไม่มี CarPlay) → ปิดช่องหนึ่ง = อีกแอพเต็มจอ · ไม่ต้องมี backdrop */
    static boolean isSimplePair(List<ComponentName> apps) { return apps.size() == 2 && !isCarPlayLayout(apps); }

    /** เปิดชุดจากรายการที่เลือก (หน้าเลือกแอพ / เสียง / แบ่งจอล่าสุด) */
    static void launchSet(Context ctx, List<ComponentName> picked) {
        if (picked == null || picked.isEmpty()) return;
        final Context app = ctx.getApplicationContext();
        if (!freeformReady(app)) {   // ปิดโหมดนักพัฒนา/รีเซ็ต → เปิดหน้าแบ่งจอ (มีปุ่มตั้งค่า) แทนการพยายามย้ายหน้าต่างที่ย้ายไม่ได้
            try { app.startActivity(new Intent(app, SplitActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
            return;
        }
        List<ComponentName> apps = arrange(picked);
        boolean anyCp = false;
        for (ComponentName c : picked) if (isCarPlay(c)) anyCp = true;
        if (!anyCp && apps.size() < 2) { quickSplit(app, apps.isEmpty() ? null : apps.get(0)); return; }   // ชุดล่าสุดที่เหลือแอพเดียว
        begin(app, apps);
    }

    /**
     * "แบ่งจอ" จากแอพที่อยู่หน้าจอตอนนี้ (☰ / เสียง): แอพนั้นย่อเหลือซ้ายครึ่งจอ ช่องขวาเลื่อนเข้ามาเป็นตารางแอพ
     * left == null → ใช้แอพหน้าจอ (task บนสุดที่ไม่ใช่หน้าหลัก/หน้าของเรา) · ไม่มี = เปิดหน้าเลือก 2 แอพแทน
     * (เรียกจากเธรดไหนก็ได้ — ทำงานบนเธรด split)
     */
    static void quickSplit(Context ctx, final ComponentName right) {
        final Context app = ctx.getApplicationContext();
        if (!freeformReady(app)) {
            try { app.startActivity(new Intent(app, SplitActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
            return;
        }
        SlotPicker.preload(app, null);   // ไอคอนโหลดช้าบนรถ — เริ่มก่อนจัดหน้าต่าง
        worker().post(new Runnable() {
            public void run() {
                if (SplitBackButtons.active() || sFinishing || sBusy) { Log.i(TAG, "quickSplit: แบ่งจออยู่แล้ว"); return; }
                TaskRec fg = null;
                for (TaskRec t : tasks()) {
                    if (isBackdrop(t) || app.getPackageName().equals(t.pkg) || isHome(app, t)) { if (t.visible) break; continue; }
                    if (!t.visible) continue;
                    if (t.mode != WINDOWING_MODE_FULLSCREEN && t.mode != WINDOWING_MODE_FREEFORM && t.mode != 0) continue;
                    fg = t; break;
                }
                if (fg == null) {   // อยู่หน้าหลัก/หน้าของเรา → ไม่มีแอพให้ย่อ → ให้เลือกสองแอพเอง
                    Log.i(TAG, "quickSplit: ไม่มีแอพหน้าจอ → หน้าเลือกแอพ");
                    try { app.startActivity(new Intent(app, SplitActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
                    return;
                }
                ComponentName left = launcherOf(app, fg.pkg, fg.name);
                if (right != null && right.getPackageName().equals(left.getPackageName())) { Log.i(TAG, "quickSplit: แอพเดียวกัน"); return; }
                Log.i(TAG, "quickSplit: ซ้าย=" + left.flattenToShortString() + " task " + fg.id + (right != null ? " ขวา=" + right.flattenToShortString() : " ขวา=ตัวเลือก"));
                List<ComponentName> apps = new ArrayList<ComponentName>();
                if (isCarPlay(left) || isCarPlay(right)) {   // CarPlay ต้องคงสัดส่วนภาพ → จัดแบบชุด CarPlay เดิม (3 ช่อง)
                    apps.add(left); if (right != null) apps.add(right);
                    begin(app, arrange(apps));
                    return;
                }
                apps.add(left); apps.add(right);   // right == null → ช่องว่าง = ตัวเลือกแอพ
                begin(app, apps);
            }
        });
    }

    /** ไอคอนเปิดแอพของแพ็กเกจ (K_LAST ต้องเปิดใหม่ได้ภายหลัง) · ไม่มี → ใช้ชื่อ activity ของ task */
    private static ComponentName launcherOf(Context c, String pkg, String taskName) {
        try {
            Intent li = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (li != null && li.getComponent() != null) return li.getComponent();
        } catch (Throwable ignored) {}
        ComponentName cn = ComponentName.unflattenFromString(taskName);
        return cn != null ? cn : new ComponentName(pkg, pkg);
    }

    /** ช่วงรอแอพวาดหน้าใหม่ตามขนาดใหม่ก่อนเปิดม่าน (แอพที่ไม่รับ configChanges จะ relaunch ใช้เวลา) */
    static final long SETTLE_MS = 350;

    /** แพ็กเกจที่อยู่ในแบ่งจอตอนนี้ (ไว้ดึงออกจาก PiP ตอนจบ) */
    static final java.util.Set<String> sSession = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    /** กำลังจบแบ่งจอแบบนุ่ม (✕) — รอบตรวจ/ปุ่มห้ามจบซ้ำ */
    static volatile boolean sFinishing;
    /** กำลังจัดหน้าต่างชุดใหม่ (ก่อนปุ่ม/ตัวเลือกขึ้น) — ห้ามเริ่มซ้อน */
    static volatile boolean sBusy;

    /**
     * เปิดชุด (apps เรียงซ้าย→ขวา, null = ช่องว่างแสดงตัวเลือกแอพ)
     *  ชุดธรรมดา: ม่านภาพนิ่ง → ย้าย/เปิดทีละแอพ (รอจนเข้ากรอบจริง ไม่ใช้ตัวจับเวลา) → ปุ่ม/ตัวเลือก/เส้นแบ่ง → เปิดม่าน · ไม่มี backdrop
     *  ชุด CarPlay: ลำดับเดิม (backdrop + หน่วงเวลา) เพราะกรอบไม่เต็มพื้นที่ (ต้องมีพื้นดำรอง)
     */
    private static void begin(final Context app, final List<ComponentName> apps) {
        sApp = app;
        SplitResume.cancel(app);   // ชุดใหม่ (รวมที่ auto/ปุ่ม/เสียงเปิดเอง) = เริ่มสถานะรอกลับมาจากศูนย์
        sLaunchAt = System.currentTimeMillis();
        final int gen = ++sGen;
        sFinishing = false;
        sSession.clear();
        int n = 0;
        for (ComponentName c : apps) if (c != null) { n++; sSession.add(c.getPackageName()); }
        if (n >= 2) Prefs.of(app).edit().putString(K_LAST, flatten(apps)).putInt("split_count", Math.min(3, n)).apply();   // ชุดที่ยังมีช่องว่าง ไม่ทับ "ชุดล่าสุด"

        final Rect[] r = layoutFor(app, apps);
        SplitBackButtons.clear(app);
        SplitDividers.clear(app);
        final Handler h = worker();
        if (isCarPlayLayout(apps)) { beginLegacy(app, apps, r, gen); return; }
        sBusy = true;
        h.post(new Runnable() {
            public void run() {
                try { runPair(app, apps, r, gen); }
                catch (Throwable t) { Log.w(TAG, "runPair", t); SplitCurtain.hide(app, false, 0); animRestore(app); }   // ห้ามค้างม่าน/แอนิเมชันปิด
                finally { if (gen == sGen) sBusy = false; }
            }
        });
    }

    /** ลำดับเดิมของชุด CarPlay / 3 ช่อง (พื้นดำ + จับเวลา) */
    private static void beginLegacy(final Context app, final List<ComponentName> apps, final Rect[] r, final int gen) {
        showBackdrop(app);   // พื้นดำเต็มจอข้างหลัง — ไม่เห็นวอลเปเปอร์
        final Handler h = worker();
        h.post(new Runnable() { public void run() { if (gen == sGen) animOff(app); } });
        for (int i = 0; i < apps.size(); i++) {
            final int k = i;
            // ทีละแอพห่างกันเล็กน้อย ให้ WM จัดการ task ก่อนหน้าเสร็จ
            h.postDelayed(new Runnable() {
                public void run() {
                    if (gen != sGen || apps.get(k) == null) return;   // จบ/เปิดชุดใหม่แล้ว · ช่องว่าง → ตัวเลือกแอพ
                    if (!place(app, apps.get(k), r[k])) Log.w(TAG, "เปิด " + apps.get(k) + " ไม่สำเร็จ");
                }
            }, 300L * i + 100);
        }
        // ย้ำกรอบ (ทำเฉพาะแอพที่หลุด — moveTask ข้ามถ้าอยู่ถูกที่แล้ว)
        long t = 300L * apps.size() + 900;
        h.postDelayed(new Runnable() { public void run() { if (gen == sGen) enforce(app, apps, r); } }, t);
        h.postDelayed(new Runnable() { public void run() { if (gen == sGen) enforce(app, apps, r); animRestore(app); } }, t + 1500);
        // ปุ่ม ◀ + เส้นแบ่ง
        h.postDelayed(new Runnable() { public void run() { if (gen == sGen) SplitBackButtons.show(app, apps, r); } }, t + 1700);
    }

    /** ชุดธรรมดา (ทำบนเธรด split) */
    private static void runPair(final Context app, final List<ComponentName> apps, final Rect[] r, final int gen) {
        long t0 = System.currentTimeMillis();
        boolean curtain = SplitCurtain.show(app);
        if (gen != sGen) { SplitCurtain.hide(app, false, 0); return; }
        animOff(app);
        // แอพหนัก (YouTube) วางก่อน + รอให้ resume จบ ก่อนวางตัวถัดไป: บนรถ YouTube ใช้ ~1.5 วิ ใน onRestart/onStart/onResume
        // (log 12-12 16:55:56 resume→โดน pause ทันที 80 ms → pause timeout → onStop ทั้งที่ยังเห็นอยู่ = จอดำ/วิดีโอไม่เล่น)
        List<Integer> order = new ArrayList<Integer>();
        for (int k = 0; k < apps.size(); k++) if (apps.get(k) != null && isHeavy(apps.get(k))) order.add(k);
        for (int k = 0; k < apps.size(); k++) if (apps.get(k) != null && !isHeavy(apps.get(k))) order.add(k);
        for (int oi = 0; oi < order.size(); oi++) {
            int k = order.get(oi);
            if (oi > 0 && isHeavy(apps.get(order.get(oi - 1)))) SystemClock.sleep(HEAVY_SETTLE_MS);
            if (!place(app, apps.get(k), r[k])) Log.w(TAG, "เปิด " + apps.get(k) + " ไม่สำเร็จ");
            if (!waitSlot(app, apps.get(k), r[k], gen, 3000)) {
                Log.w(TAG, "slot " + k + " ไม่เข้ากรอบใน 3 วิ → ย้ำ");
                enforce(app, apps.subList(k, k + 1), new Rect[]{r[k]});
                waitSlot(app, apps.get(k), r[k], gen, 1500);
            }
            if (gen != sGen) { SplitCurtain.hide(app, false, 0); animRestore(app); return; }
        }
        SystemClock.sleep(SETTLE_MS);
        if (gen != sGen) { SplitCurtain.hide(app, false, 0); animRestore(app); return; }
        Rect empty = null;
        for (int k = 0; k < apps.size(); k++) if (apps.get(k) == null) { empty = r[k]; break; }
        if (curtain && empty != null) SplitCurtain.keepOnly(empty);   // แอพที่ย่อแล้วเห็นสด · ช่องว่างยังเป็นภาพเดิมรองรับตัวเลือกแอพที่กำลังเลื่อนเข้า
        SplitBackButtons.show(app, apps, r);
        animRestore(app);
        if (curtain) SplitCurtain.hide(app, empty == null, empty != null ? SlotPicker.SLIDE_MS + 120 : 0);
        Log.i(TAG, "แบ่งจอพร้อมใน " + (System.currentTimeMillis() - t0) + " ms (ม่าน=" + curtain + ")");
    }

    /** แอพที่ main thread ช้าตอนกลับมา (resume หลายร้อย ms–วินาที) — ต้องให้ resume จบก่อนโดนสลับโฟกัส */
    static boolean isHeavy(ComponentName c) { return c != null && "com.google.android.youtube".equals(c.getPackageName()); }
    static final long HEAVY_SETTLE_MS = 2200;

    private static boolean near(Rect a, Rect b) {
        return a != null && b != null && Math.abs(a.left - b.left) <= 8 && Math.abs(a.top - b.top) <= 8
                && Math.abs(a.right - b.right) <= 8 && Math.abs(a.bottom - b.bottom) <= 8;
    }

    /** รอ (ถามสถานะจริงทุก 40 ms) จน task ของแอพมองเห็นและอยู่ในกรอบ · false = หมดเวลา/ถูกยกเลิก */
    static boolean waitSlot(Context app, ComponentName cn, Rect want, int gen, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < end) {
            if (gen != sGen) return false;
            for (TaskRec t : tasks()) {
                if (cn.getPackageName().equals(t.pkg)) {
                    if (t.visible && near(t.bounds, want)) return true;
                    break;
                }
            }
            SystemClock.sleep(40);
        }
        return false;
    }

    /** ปิด task (เหมือนปุ่ม ✕ ของหน้าต่างระบบ: แอพถูกปิด) · IActivityManager.removeTask — uid system ไม่ต้องขอสิทธิ์ */
    static boolean removeTask(int taskId) {
        try {
            Object s = iam();
            Object r = s.getClass().getMethod("removeTask", int.class).invoke(s, taskId);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            Log.w(TAG, "removeTask " + taskId, t);
            return false;
        }
    }

    /**
     * ผู้ใช้ปิดช่องหนึ่งของแบ่งจอ 2 ช่อง → แอพที่เหลือเต็มจอแบบแอพเดี่ยว (ไม่มีเส้นแบ่ง/พื้นดำ/หน้าต่างเล็ก)
     * closeTask ≥ 0 = ปิด task นั้นก่อน (✕ ของช่องแอพ) · −1 = ไม่มีอะไรให้ปิด (✕ ของตัวเลือกแอพ / แอพปิดตัวเองไปแล้ว)
     * smooth = ครอบม่านภาพนิ่ง (ถ้าจอด P) ระหว่างขยาย · ทำบนเธรด split
     */
    static void finishSplit(Context ctx, final int closeTask, final boolean smooth) {
        final Context app = ctx.getApplicationContext();
        if (sFinishing) return;
        sFinishing = true;
        SplitResume.cancel(app);   // ผู้ใช้ปิดช่องเอง (✕ / แอพปิดตัว) = ปิดถาวร ไม่ auto กลับมา
        sGen++;   // ยกเลิกงานค้างของแบ่งจอรอบนี้
        worker().post(new Runnable() {
            public void run() {
                try {
                    boolean curtain = smooth && SplitCurtain.show(app);
                    if (closeTask >= 0) {
                        removeTask(closeTask);
                        long end = SystemClock.uptimeMillis() + 1000;   // รอให้ task หายจริงก่อน ไม่งั้น endSession จะไปขยายหน้าต่างที่กำลังตาย
                        while (SystemClock.uptimeMillis() < end) {
                            boolean there = false;
                            for (TaskRec t : tasks()) if (t.id == closeTask) there = true;
                            if (!there) break;
                            SystemClock.sleep(40);
                        }
                    }
                    final java.util.Set<String> pk = new java.util.HashSet<String>(sSession);
                    endSession(app, true);
                    if (curtain) {
                        waitFullscreen(pk, 1500);
                        SystemClock.sleep(SETTLE_MS);
                        SplitCurtain.hide(app, true, 0);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "finishSplit", t);
                    SplitCurtain.hide(app, false, 0);
                } finally {
                    animRestore(app);
                    sFinishing = false;   // ต้องคืนเสมอ ไม่งั้นแบ่งจอครั้งต่อไปถูกบล็อกถาวร
                }
            }
        });
    }

    /** รอจนแอพของชุดทุกตัวเป็นโหมดเต็มจอ (หรือหมดเวลา) */
    private static void waitFullscreen(java.util.Set<String> pkgs, long timeoutMs) {
        long end = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < end) {
            boolean ok = true;
            for (TaskRec t : tasks()) if (pkgs.contains(t.pkg) && t.mode != WINDOWING_MODE_FULLSCREEN && t.mode != 0) ok = false;
            if (ok) return;
            SystemClock.sleep(40);
        }
    }

}
