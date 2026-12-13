package com.oakhen.ex2dev;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * แบ่งจอ "รอกลับมา" (resume) — แบ่งจอถูกแอพอื่นทับ/ถูกหน้าหลักปิด แล้วผู้ใช้กลับมา → แบ่งจอชุดเดิมให้
 *
 * ===== DESIGN NOTE (12-12) =====
 * เริ่ม (arm) — เฉพาะเมื่อมีแบ่งจอ "ครบชุด" (2+ แอพ ไม่มีช่องว่าง) อยู่จริง แล้วเสียไปโดยผู้ใช้ไม่ได้สั่งปิด:
 *   · ended   = หน้าหลักขึ้นบนสุด → SplitBackButtons จบแบ่งจอ (endSession) แล้วเรียก arm(ended=true) · แอพในชุดกลับเป็นเต็มจอแบบเดี่ยว
 *   · overlaid = แอพอื่น (ไม่ใช่ในชุด) ขึ้นเต็มจอทับ >1.5 วิ (แบ่งจอยังอยู่ข้างหลัง) → arm(ended=false)
 * หยุด/ล้าง (cancel) — ไม่มีสถานะค้างเหลือให้ทำงานต่อ:
 *   · ผู้ใช้ปิดเอง: ✕ / ✕ ตัวเลือกแอพ / แอพในช่องปิดตัวเอง (finishSplit) · exitAll / end=1 / ปุ่มคืนเต็มจอ → cancel
 *   · เปิดชุดใหม่ (begin ทุกทาง: เสียง/ปุ่ม/ปุ่มลอย/auto) → cancel (สถานะใหม่เริ่มจากศูนย์)
 *   · แบ่งจอกลับมาเด่นเอง (overlaid → ผู้ใช้กลับเข้าแอพในชุด) → poll ล้างเอง (ทุกช่องมองเห็นครบ)
 *   · เกิน 10 นาทีนับจาก arm → หมดอายุ (ปุ่มหาย ไม่ auto)
 *   ผู้ใช้ปิดเองจึงเป็นถาวร: ไม่มี arm จนกว่าจะเปิดแบ่งจอใหม่แล้วถูกทับอีก
 * ทำอะไรเมื่อ pending:
 *   1) เกาะ "แบ่งจอเดิม" (Dynamic Island ตระกูลเดียวกับ ☰) งอกจากขอบเดียวกับเกาะ ☰ ใต้เกาะ ☰ (ผู้ใช้เลือก 12-12 · เดิมมุมซ้ายล่าง) (เหนือแถบล่างรถ; ☰ อยู่ขอบขวา y 360, ปุ่ม Maps อยู่ขวาบน) แตะ = แบ่งจอชุดล่าสุด (K_LAST)
 *   2) auto (เฉพาะ ended): เห็นแอพในชุดขึ้นเต็มจอเป็นบนสุดจริง ≥ ~0.4 วิ (ยืนยัน 2 ครั้ง) และ
 *        เกียร์ P เท่านั้น (อ่านไม่ได้/R/N/D = ไม่ auto — ปุ่มยังแตะเองได้ถ้าไม่ใช่ R) · จอเปิดอยู่ · ไม่กำลังจัด/จบแบ่งจอ · ไม่มีแบ่งจออยู่
 *        · ไม่เกิน 3 ครั้ง/90 วิ (กันวน: เปิดแล้วถูกปิดซ้ำ ๆ) → launchSet() ท่อเดียวกับแบ่งจอปกติ (ม่านเฉพาะ P, place() เช็ก R ซ้ำ)
 *      overlaid: แบ่งจอยังอยู่ (ผู้ใช้เปิดแอพ C เต็มจอ → ช่องที่เหลือจมใต้ C; กลับเข้าแอพ A = A ขึ้นหน้าต่างเดิมแต่อีกช่องยังจมใต้ C)
 *        → ผู้ใช้กลับเข้าแอพในชุดแล้วมีช่องจมอยู่ = auto แบ่งจอชุดเดิมให้ (launchSet ดึงทุกช่องขึ้น) · ทุกช่องมองเห็นเอง = ล้าง pending
 * ต้นทุน: เธรด "ex2-split-resume" มีเฉพาะตอน pending · อ่านเกียร์ทุก 250 ms (ซ่อนปุ่มทันทีเมื่อ R/อ่านไม่ได้ = fail closed)
 *   · อ่าน tasks() ทุก 1 วิ (ไม่ถี่กว่า) · pending หมด = เธรดจบ
 */
final class SplitResume {
    static final String TAG = "EX2SplitResume";
    static final long WINDOW_MS = 10 * 60 * 1000L;
    static final int GEAR_PARK = 4;
    static final int AUTO_MAX = 3;
    static final long AUTO_WINDOW_MS = 90 * 1000L;
    static final long POLL_MS = 1000, GEAR_MS = 250, CONFIRM_MS = 400, MIN_AFTER_END_MS = 1200;

    private SplitResume() {}

    private static boolean sPending, sEnded;
    private static long sSince, sEndedAt;   // SystemClock.elapsedRealtime()
    private static Set<String> sPkgs = new HashSet<String>();
    private static volatile int sTok;
    private static final List<Long> sAuto = new ArrayList<Long>();

    private static Handler sMain;
    private static View sBtn;
    private static WindowManager.LayoutParams sBtnLp;
    private static boolean sBtnRight;
    private static boolean sShown;
    private static volatile boolean sGearBad = true;

    private static Handler main() {
        if (sMain == null) sMain = new Handler(Looper.getMainLooper());
        return sMain;
    }

    static synchronized boolean pending() { return sPending; }

    /** ชุดครบ (2+ แอพ ไม่มีช่องว่าง) */
    static boolean complete(List<ComponentName> apps) {
        if (apps == null || apps.size() < 2) return false;
        for (ComponentName c : apps) if (c == null) return false;
        return true;
    }

    /** แบ่งจอเสียไปโดยผู้ใช้ไม่ได้ปิดเอง · ended = จบแล้ว (แอพกลับเป็นเต็มจอ) / ไม่ใช่ = ถูกทับอยู่ · เรียกจากเธรดไหนก็ได้ */
    static void arm(final Context ctx, List<ComponentName> apps, boolean ended) {
        if (!complete(apps)) return;
        final Context app = ctx.getApplicationContext();
        boolean start;
        synchronized (SplitResume.class) {
            long now = SystemClock.elapsedRealtime();
            start = !sPending;
            if (start) {
                sPending = true; sSince = now;
                sPkgs = new HashSet<String>();
                for (ComponentName c : apps) sPkgs.add(c.getPackageName());
                Prefs.of(app).edit().putString(SplitScreen.K_LAST, SplitScreen.flatten(apps)).apply();   // ปุ่ม/เสียง = ชุดนี้
            }
            if (ended && !sEnded) { sEnded = true; sEndedAt = now; }
        }
        if (start) {
            Log.i(TAG, "pending " + SplitScreen.flatten(apps) + (ended ? " (จบแล้ว)" : " (ถูกทับ)"));
            startLoop(app);
        }
    }

    /** ล้างทุกอย่าง (ผู้ใช้ปิดเอง / เปิดชุดใหม่ / ออก) */
    static void cancel(Context ctx) {
        final Context app = ctx.getApplicationContext();
        boolean was;
        synchronized (SplitResume.class) {
            was = sPending;
            sPending = false; sEnded = false; sPkgs = new HashSet<String>();
            sTok++;
        }
        if (was) Log.i(TAG, "cancel");
        main().post(new Runnable() { public void run() { hideBtn(app); } });
    }

    // ---------- วนตรวจ ----------
    private static void startLoop(final Context app) {
        final int tok = ++sTok;
        sGearBad = true;   // ยังไม่เคยอ่านเกียร์ = ไม่แสดง (fail closed)
        new Thread(new Runnable() {
            public void run() {
                int n = 0;
                while (tok == sTok) {
                    Integer g = null;
                    try { g = ReverseWatch.readGear(app); } catch (Throwable ignored) {}
                    boolean bad = g == null || ReverseWatch.isReverse(g);
                    sGearBad = bad;
                    if (tok != sTok) break;
                    main().post(new Runnable() { public void run() { updateBtn(app); } });
                    if (n % (int) (POLL_MS / GEAR_MS) == 0) {
                        try { poll(app, tok, g); } catch (Throwable t) { Log.w(TAG, "poll", t); }
                    }
                    n++;
                    SystemClock.sleep(GEAR_MS);
                }
            }
        }, "ex2-split-resume").start();
    }

    private static boolean interactive(Context app) {
        try { return ((PowerManager) app.getSystemService(Context.POWER_SERVICE)).isInteractive(); } catch (Throwable t) { return true; }
    }

    /** หน้าต่างบนสุดที่มองเห็น (ไม่นับพื้นดำ/PiP) */
    private static SplitScreen.TaskRec topVisible(List<SplitScreen.TaskRec> ts) {
        for (SplitScreen.TaskRec t : ts) {
            if (!t.visible || SplitScreen.isBackdrop(t) || t.mode == SplitScreen.WINDOWING_MODE_PINNED) continue;
            return t;
        }
        return null;
    }

    private static void poll(Context app, int tok, Integer gear) {
        boolean ended; Set<String> pkgs; long since, endedAt;
        synchronized (SplitResume.class) {
            if (!sPending || tok != sTok) return;
            ended = sEnded; pkgs = sPkgs; since = sSince; endedAt = sEndedAt;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - since > WINDOW_MS) { Log.i(TAG, "หมดเวลา 10 นาที"); cancel(app); return; }
        if (!interactive(app) || SplitScreen.sBusy || SplitScreen.sFinishing) return;
        List<SplitScreen.TaskRec> ts = SplitScreen.tasks();
        SplitScreen.TaskRec top = topVisible(ts);
        if (top == null || !pkgs.contains(top.pkg)) return;   // ผู้ใช้ยังอยู่แอพอื่น/หน้าหลัก
        if (ended) {   // แบ่งจอจบไปแล้ว: แอพในชุดต้องขึ้นเต็มจอ
            if (SplitBackButtons.active() || now - endedAt < MIN_AFTER_END_MS) return;
            if (top.mode != SplitScreen.WINDOWING_MODE_FULLSCREEN && top.mode != 0) return;
        } else {   // แบ่งจอยังอยู่ แต่ถูกแอพอื่นทับ: ผู้ใช้กลับเข้าแอพในชุดแล้ว (แอพนั้นอยู่หน้าต่างเดิม แต่อีกช่องยังจมอยู่ใต้แอพที่ทับ)
            if (!SplitBackButtons.active()) return;
            boolean allVisible = true;
            for (String pk : pkgs) {
                SplitScreen.TaskRec t = null;
                for (SplitScreen.TaskRec x : ts) if (pk.equals(x.pkg)) { t = x; break; }
                if (t == null) return;   // ช่องหนึ่งปิดไปแล้ว — SplitBackButtons จัดการเอง (ไม่ไปเปิดใหม่)
                if (!t.visible) allVisible = false;
            }
            if (allVisible) { Log.i(TAG, "แบ่งจอกลับมาเด่นเอง"); cancel(app); return; }
        }
        if (gear == null || gear != GEAR_PARK) return;   // auto เฉพาะเกียร์ P (ปุ่มลอยกดเองได้ทุกเกียร์ยกเว้น R)
        if (!autoAllowed()) return;
        SystemClock.sleep(CONFIRM_MS);   // ยืนยันอีกครั้ง — กันแอพแวบผ่านตอนเปลี่ยนหน้า
        if (tok != sTok) return;
        SplitScreen.TaskRec again = topVisible(SplitScreen.tasks());
        if (again == null || again.id != top.id) return;   // (overlaid: ยังอยู่หน้าเดิม ช่องอื่นยังจม — fire ต่อได้)
        Integer g2 = null;
        try { g2 = ReverseWatch.readGear(app); } catch (Throwable ignored) {}
        if (g2 == null || g2 != GEAR_PARK || SplitScreen.reverseNow(app)) return;
        synchronized (SplitResume.class) {
            if (!sPending || tok != sTok) return;
            sAuto.add(SystemClock.elapsedRealtime());
        }
        Log.i(TAG, "auto: กลับมาที่ " + top.pkg + " → แบ่งจอชุดเดิม");
        String r = SplitScreen.resumeLast(app);
        if (r != null) { Log.w(TAG, "auto ไม่ได้: " + r); cancel(app); }
    }

    private static synchronized boolean autoAllowed() {
        long now = SystemClock.elapsedRealtime();
        for (int i = sAuto.size() - 1; i >= 0; i--) if (now - sAuto.get(i) > AUTO_WINDOW_MS) sAuto.remove(i);
        if (sAuto.size() >= AUTO_MAX) { Log.w(TAG, "auto เกิน " + AUTO_MAX + " ครั้งใน 90 วิ → รอผู้ใช้กดปุ่มเอง"); return false; }
        return true;
    }

    // ---------- ปุ่มลอย ----------
    private static int dp(Context c, int v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    /** main thread */
    private static void updateBtn(Context app) {
        boolean want;
        synchronized (SplitResume.class) {
            want = sPending && !sGearBad && SystemClock.elapsedRealtime() - sSince <= WINDOW_MS;
        }
        if (want && sShown && sBtn != null && sBtnLp != null) {   // เกาะ ☰ ขยับ/สูงขึ้น (แท็บแนวตั้ง) → ป้ายตามไป ไม่ทับ
            try {
                int[] pl = placement(app, sBtnLp.height);
                if ((pl[0] == 1) != sBtnRight) { hideBtn(app); showBtn(app); return; }
                if (pl[1] != sBtnLp.y) { sBtnLp.y = pl[1]; ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).updateViewLayout(sBtn, sBtnLp); }
            } catch (Throwable t) { Log.w(TAG, "reposition", t); }
            return;
        }
        if (want == sShown) return;
        if (want) showBtn(app); else hideBtn(app);
    }

    /**
     * ด้าน + y ของป้าย: anchor = กรอบ "จริงบนจอ" ของเกาะ ☰ (getLocationOnScreen · อ่านใหม่ทุกครั้ง — เดิมคำนวณครั้งเดียวจาก LayoutParams แล้วเพี้ยนจนทับกับป้ายนำทาง)
     * จัดด้วย IslandLayout.stack: ใต้เกาะ + ช่องห่าง · ไม่พอที่ใต้ = ขึ้นไปเหนือเกาะ · ไม่ทับปุ่ม ☰
     */
    private static int[] placement(Context app, int h) {
        WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        Point real = new Point(), area = new Point();
        wm.getDefaultDisplay().getRealSize(real);
        wm.getDefaultDisplay().getSize(area);   // พื้นที่แอพ (ไม่รวมแถบล่างรถ)
        boolean right = true;
        int aTop = dp(app, 360), aBot = aTop + dp(app, OakUi.ISLAND_BODY_H + OakUi.ISLAND_FILLET * 2);   // ไม่มีเกาะ ☰ = ช่วงมาตรฐาน y 360–440
        View box = FloatingBox.sBox;
        if (box != null && box.isAttachedToWindow() && box.getWidth() > 0) {
            int[] loc = new int[2];
            box.getLocationOnScreen(loc);
            right = loc[0] + box.getWidth() / 2 > real.x / 2;
            aTop = loc[1]; aBot = loc[1] + box.getHeight();
        }
        int[] ys = IslandLayout.stack(aTop, aBot, new int[]{h}, dp(app, 8), 0, area.y);
        return new int[]{right ? 1 : 0, ys[0]};
    }

    private static void showBtn(final Context app) {
        if (sShown) return;
        try {
            WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
            // ---- ตำแหน่ง: ขอบเดียวกับเกาะ ☰ ใต้เกาะ ☰ (ไม่มีกล่อง ☰ = ขอบขวา ใต้ช่วง y 360–440) ----
            int h = dp(app, OakUi.ISLAND_BODY_H + OakUi.ISLAND_FILLET * 2);   // body 56 + โค้งเว้า 12 บน/ล่าง
            int[] pl = placement(app, h);   // {ด้าน(1=ขวา), y} จากกรอบจริงบนจอของเกาะ ☰ (IslandLayout) — ไม่ซ้อนทับกับเกาะ ☰/แท็บนำทาง
            boolean right = pl[0] == 1;
            // เกาะ: ไอคอนแบ่งจอ + "แบ่งจอเดิม" · กดแล้วพื้นสว่างขึ้น
            FrameLayout v = new FrameLayout(app);
            v.setContentDescription("แบ่งจอเดิม");
            OakUi.Island isl = new OakUi.Island(app);
            isl.setRight(right);
            v.setBackground(isl);
            LinearLayout row = new LinearLayout(app);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int fil = (int) isl.fillet();
            row.setPadding(dp(app, right ? 18 : 14), fil, dp(app, right ? 14 : 18), fil);
            row.addView(OakUi.icon(app, OakUi.Ic.SPLIT, OakUi.ACC_TXT), new LinearLayout.LayoutParams(dp(app, 26), dp(app, 26)));
            TextView label = OakUi.text(app, "แบ่งจอเดิม", 17, OakUi.TXT, OakUi.medium());
            label.setIncludeFontPadding(true);
            label.setSingleLine(true);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(-2, -2);
            ll.leftMargin = dp(app, 12);
            row.addView(label, ll);
            v.addView(row, new FrameLayout.LayoutParams(-2, -1));
            v.setOnClickListener(new View.OnClickListener() {
                public void onClick(View x) {
                    Log.i(TAG, "แตะปุ่มแบ่งจอเดิม");
                    SplitScreen.worker().post(new Runnable() { public void run() { SplitScreen.resumeLast(app); } });
                }
            });
            v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
            int w = v.getMeasuredWidth();
            isl.setBody(w, fil, h - fil, dp(app, OakUi.ISLAND_R));
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | (right ? Gravity.END : Gravity.START);
            lp.x = 0;
            lp.y = pl[1];
            sBtnLp = lp; sBtnRight = right;
            wm.addView(v, lp);
            sBtn = v; sShown = true;
        } catch (Throwable t) { Log.w(TAG, "show btn", t); sBtn = null; sShown = false; }
    }

    /** main thread */
    private static void hideBtn(Context app) {
        if (!sShown) return;
        try { ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).removeView(sBtn); } catch (Throwable ignored) {}
        sBtn = null; sBtnLp = null; sShown = false;
    }
}
