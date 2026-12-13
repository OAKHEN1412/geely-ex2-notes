package com.oakhen.ex2dev;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * FloatingBox — กล่องลอย (ฝังในแอป EX2 BY OAKHEN, DevService เรียก show() ตอนบูต)
 *   ปิดจอ = ดับ backlight ผ่าน sysfs (มืดทั้งจอรวมแถบ) + จอยัง Awake -> แตะปลุก, Wi-Fi ไม่ดับ
 *   หรี่จอ = overlay ดำ + brightness (สำรอง) แตะปลุก
 * หน้าตา "Dynamic Island" (OakUi.Island): พักเป็นเกาะเล็กงอกจากขอบจอ (รอยต่อโค้งเว้าบน/ล่าง) มีไอคอน ☰
 *   แตะ = เกาะยืดออกเป็นแผงมุม 28 แบบสปริง (ValueAnimator ตัวเดียวเปลี่ยนแค่รูปทรง+ตัดขอบเนื้อหา 280ms แล้วหยุด)
 *   แตะนอกแผง / แตะหัวแผง = หดกลับเข้าขอบ · ลาก/แตะ/ชิดขอบ logic เดิมทุกอย่าง
 *   แถวเมนูสูง 64dp ไอคอนเส้นวาดเอง (ไม่ใช้ emoji) · ไม่มี blur/เงา (GPU รถอ่อน)
 * แก้ตาม /scrutinize bug-hunt: การเขียน backlight ทั้งหมด serialize บน executor เดียว (guard+restore ไม่แข่งกัน,
 * restore เป็นคำสั่งสุดท้ายเสมอ, ไม่ block main thread=ไม่ ANR), watchdog เดี่ยวไม่ผูก view, คืน brightness mode.
 */
public class FloatingBox {

    static View sBox, sPanel, sBlack;
    static Context sApp;
    static int sPrevBrightness = -1, sPrevMode = -1;   // dim path (หรี่จอ)

    // backlight (ปิดจอ)
    static String sBlNode = null;
    static int sBlSaved = -1;
    static int sBlPrevMode = -1;
    static volatile boolean sBlOff = false;
    static boolean sChmodTried = false;
    static ScheduledExecutorService sBlSched;   // single-thread: serialize ทุกการเขียน backlight
    static Handler sMainH;
    static Runnable sWatchdog;

    // เกาะสด (Live Activities): ตัวคำนวณอยู่ใน LiveIsland · ที่นี่มีแต่ UI (แคปซูลสถานะข้างไอคอน + แผงของกิจกรรม)
    static final String ACTION_DEBUG_ISLAND = "com.oakhen.ex2dev.DEBUG_ISLAND";
    static LiveIsland.Snap sSnap = LiveIsland.EMPTY;
    static WindowManager.LayoutParams sBoxLp;
    static OakUi.Island sBoxIsl;
    static View sStatus, sStatusIc, sMenuIc;
    static TextView sStatusTx, sCl1, sCl2, sCl3;
    static int sPanelKind = -1;   // ชนิดกิจกรรมที่แผงโชว์อยู่ (-1 = แผงเมนูปกติ)
    // แท็บแนวตั้งบาง (ค่าปกติตอนมีกิจกรรม): ไอคอน + ข้อความสั้น + แถบ progress แนวตั้ง · ขยายเป็นแคปซูลแนวนอนชั่วคราวตาม IslandMode
    static View sTab, sTabIc, sTabFill;
    static TextView sTabTx;
    static int sTabKind = -1, sTabIcon = -1;
    static float sTabProg = -2f;
    static android.content.BroadcastReceiver sDbgRecv;

    private static int overlayType() {
        return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
    }
    private static Handler mainH() {
        if (sMainH == null) sMainH = new Handler(Looper.getMainLooper());
        return sMainH;
    }
    private static ScheduledExecutorService bl() {
        if (sBlSched == null) sBlSched = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            public Thread newThread(Runnable r) { Thread t = new Thread(r, "ex2dev-bl"); t.setDaemon(true); return t; }
        });
        return sBlSched;
    }

    public static void show(final Context ctx) { post(ctx, false); }
    public static void hide(final Context ctx) { post(ctx, true); }

    // แอพ system_app เขียน /sys/class/leds ไม่ได้ (SELinux) -> set system_prop "sys.ex2bl"
    // ให้ init (u:r:init:s0 เขียน sysfs_leds ได้) เขียน node ผ่าน trigger ใน ex2_backlight.rc
    //   on property:sys.ex2bl=*  ->  write /sys/class/leds/lcd-backlight/brightness ${sys.ex2bl}
    // system_app set system_prop ได้ (allow system_app system_prop set) · sys.* = system_prop (volatile, reset ตอนบูต)
    static final String PROP = "sys.ex2bl";
    static void setProp(String key, String val) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = sp.getMethod("set", String.class, String.class);
            m.invoke(null, key, val);
        } catch (Throwable ignored) {}
    }

    /** กู้จอถ้า backlight ค้างดับ — เรียกตอน service start (sys.ex2bl เป็น volatile รีเซ็ตตอนบูตอยู่แล้ว แต่กันเหนียว) */
    public static void recoverBacklight(Context ctx) {
        sApp = ctx.getApplicationContext();
        sBlOff = false;
        int b = 120;
        try { b = android.provider.Settings.System.getInt(sApp.getContentResolver(), "screen_brightness", 120); } catch (Throwable ignored) {}
        if (b <= 0) b = 120;
        setProp(PROP, Integer.toString(b));   // ถ้าค้าง "0" -> คืนค่าปกติ
        prewarmReverse(sApp);
    }

    private static void post(final Context ctx, final boolean hide) {
        final Context app = ctx.getApplicationContext();
        sApp = app;
        mainH().post(new Runnable() {
            public void run() {
                try {
                    WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                    removeAll(wm);
                    if (!hide) addBox(app, wm);
                } catch (Throwable t) {
                    android.util.Log.e("EX2Dev", "FloatingBox", t);
                }
            }
        });
    }

    private static void removeAll(WindowManager wm) {
        if (sBlOff) screenOnBacklight();    // คืน backlight + ลบ overlay ดำ กัน hide ตอนจอดำ
        restoreBrightness();                // dim path
        stopLive();                         // หยุด Handler เกาะสด + ถอด receiver debug (ไม่รั่วเมื่อเกาะถูกถอด)
        for (View v : new View[]{sBlack, sPanel, sBox}) {
            try { if (v != null) wm.removeView(v); } catch (Throwable ignored) {}
        }
        sBlack = null; sPanel = null; sBox = null;
        sBoxLp = null; sBoxIsl = null; sStatus = null; sStatusIc = null; sMenuIc = null; sStatusTx = null;
        sTab = null; sTabIc = null; sTabFill = null; sTabTx = null; sTabKind = -1; sTabIcon = -1; sTabProg = -2f;
        sCl1 = null; sCl2 = null; sCl3 = null; sPanelKind = -1; sSnap = LiveIsland.EMPTY;
    }

    private static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static void addBox(final Context ctx, final WindowManager wm) {
        // เกาะ ☰ พักขอบ: หน้าต่าง 44x80 = body 44x56 + ที่ของโค้งเว้า 12 บน/ล่าง → y 360–440 (ช่วงเดิมของกล่อง ☰) · body y 372–428
        final FrameLayout box = new FrameLayout(ctx);
        box.setContentDescription("เมนู OAKHEN");
        final OakUi.Island isl = new OakUi.Island(ctx);
        isl.setBody(dp(ctx, OakUi.ISLAND_W), isl.fillet(), isl.fillet() + dp(ctx, OakUi.ISLAND_BODY_H), dp(ctx, OakUi.ISLAND_R));
        isl.setRight(false);   // เริ่มที่ x=0 จนกว่า post ด้านล่างย้ายไปขอบขวา
        box.setBackground(isl);
        final View menuIc = OakUi.icon(ctx, OakUi.Ic.MENU, OakUi.TXT);
        box.addView(menuIc, new FrameLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22), Gravity.CENTER));
        initLive(ctx, box, isl, menuIc);   // แคปซูลสถานะสด (ซ่อนอยู่จนมีกิจกรรม = หน้าตาเดิม 100%)
        box.setMinimumWidth(dp(ctx, OakUi.ISLAND_W));
        box.setMinimumHeight(dp(ctx, OakUi.ISLAND_BODY_H + OakUi.ISLAND_FILLET * 2));

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        // เริ่มที่ขอบขวา (ผู้ใช้ขอ 8 ธ.ค.) · y 360 = ใต้ปุ่มของ Google Maps มุมขวาบน · ลากย้ายได้เหมือนเดิม
        lp.x = 0; lp.y = dp(ctx, 360);
        sBoxLp = lp; sBoxIsl = isl;
        box.post(new Runnable() { public void run() {
            try {
                android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(dm);
                lp.x = dm.widthPixels - box.getWidth();
                isl.setRight(true);   // รูปทรงงอกจากขอบขวา
                liveSide(ctx);
                wm.updateViewLayout(box, lp);
            } catch (Throwable ignored) {}
        } });

        box.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy; int sx, sy; boolean moved;
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        // ต้อง return true เพื่อ "กิน" gesture — ไม่งั้นไม่ได้ ACTION_UP (togglePanel ไม่ทำงาน)
                        // และทัชจะทะลุไปโดน UI รถข้างหลัง (เคยเปิดกล้อง 360 โดยไม่ตั้งใจ)
                        dx = e.getRawX(); dy = e.getRawY(); sx = lp.x; sy = lp.y; moved = false; v.setPressed(true); return true;
                    case MotionEvent.ACTION_MOVE:
                        int nx = sx + (int) (e.getRawX() - dx), ny = sy + (int) (e.getRawY() - dy);
                        if (Math.abs(nx - sx) > 8 || Math.abs(ny - sy) > 8) moved = true;
                        if (moved) isl.setAttached(false);   // ระหว่างลาก = แคปซูลลอย (หน้าตาเท่านั้น)
                        lp.x = nx; lp.y = ny;
                        try { wm.updateViewLayout(box, lp); } catch (Throwable ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                        v.setPressed(false);   // pressed state ของแท็บ (หน้าตาเท่านั้น)
                        if (!moved) {
                            // แท็บแนวตั้งตอนหด: แตะ = ขยาย 6 วิ (แตะอีกทีตอนขยาย/ไม่มีกิจกรรม = ทำงานเดิม)
                            if (sPanel == null && sSnap.kind != LiveIsland.NONE && !sSnap.expanded) LiveIsland.tapExpand();
                            else togglePanel(ctx, wm, lp);
                        } else snapToEdge(wm, box, lp);
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        return false;
                }
                return false;
            }
        });
        wm.addView(box, lp);
        sBox = box;
        startLive(ctx, wm);
    }

    private static void togglePanel(final Context ctx, final WindowManager wm, WindowManager.LayoutParams boxLp) {
        togglePanel(ctx, wm, boxLp, false);
    }

    /** menuOnly=false และมีกิจกรรมสด = แผงของกิจกรรม (มีปุ่ม "เมนู" เข้าเมนูเดิม) · ไม่มีกิจกรรม/menuOnly = แผงเมนูเดิม */
    private static void togglePanel(final Context ctx, final WindowManager wm, WindowManager.LayoutParams boxLp, boolean menuOnly) {
        if (sPanel != null) { collapse(wm); return; }   // หดกลับเข้าขอบ (แอนิเมชัน) แล้วเอาออก
        final LiveIsland.Snap live = menuOnly ? LiveIsland.EMPTY : sSnap;
        sPanelKind = live.kind == LiveIsland.NONE ? -1 : live.kind;
        sCl1 = null; sCl2 = null; sCl3 = null;
        SlotPicker.preload(ctx, null);   // ผู้ใช้เปิดเมนู ☰ → โหลดไอคอนแอพรอไว้ (บนรถ ~5 วิ) ตัวเลือกแบ่งจอจะขึ้นทันที
        LinearLayout panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(ctx, 8); panel.setPadding(dp(ctx, 12), pad, dp(ctx, 12), pad);   // พื้นแผง = เกาะ (shell ด้านล่าง)

        if (live.kind != LiveIsland.NONE) {
            addLiveRows(ctx, wm, panel, live, boxLp);
        } else {
        // โชว์ปุ่มตามสวิตช์ในหน้าตั้งค่า (default เปิดทั้งคู่)
        boolean showOff = Prefs.get(ctx, Prefs.KEY_BTN_OFF, true);
        boolean showDim = Prefs.get(ctx, Prefs.KEY_BTN_DIM, true);
        if (showOff) {
            View off = mkBtn(ctx, OakUi.Ic.POWER, "ปิดจอ (แตะปลุก)");
            off.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { screenOffBacklight(ctx, wm); collapse(wm); }
            });
            panel.addView(off);
        }
        if (showDim) {
            View dim = mkBtn(ctx, OakUi.Ic.MOON, "หรี่จอ (สำรอง)");
            dim.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { screenDim(ctx, wm); collapse(wm); }
            });
            panel.addView(dim);
        }
        View car = mkBtn(ctx, OakUi.Ic.CAR, "ควบคุมรถ (โหมดขับ/แอร์)");
        car.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { collapse(wm); QuickPanel.toggle(ctx); }
        });
        panel.addView(car);
        View split = mkBtn(ctx, OakUi.Ic.SPLIT, "แบ่งจอ");
        split.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                collapse(wm);
                // แอพหน้าจอย่อเหลือซ้าย + ตัวเลือกแอพเลื่อนเข้าทางขวา (ไม่มีแอพหน้าจอ → หน้าเลือก 2 แอพ)
                try { SplitScreen.quickSplit(ctx, null); } catch (Throwable t) { android.util.Log.w("EX2Dev", "quick split", t); }
            }
        });
        panel.addView(split);
        final String last = Prefs.of(ctx).getString(SplitScreen.K_LAST, "");
        if (last.length() > 0) {
            View again = mkBtn(ctx, OakUi.Ic.RESUME, "แบ่งจอล่าสุด");
            again.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    collapse(wm);
                    SplitScreen.launchSet(ctx, SplitScreen.parse(last));
                }
            });
            panel.addView(again);
        }
        if (!showOff && !showDim) {
            TextView hint = OakUi.text(ctx, "เปิดปุ่มได้ในหน้าตั้งค่า", 15, OakUi.TXT2, OakUi.regular());
            hint.setIncludeFontPadding(true);
            int hp = dp(ctx, 16); hint.setPadding(hp, dp(ctx, 10), hp, dp(ctx, 10));
            panel.addView(hint);
        }
        View voice = mkBtn(ctx, OakUi.Ic.MIC, "สั่งเสียง");
        voice.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { collapse(wm); VoiceCmd.toggle(ctx); }
        });
        panel.addView(voice);
        if (TermuxRun.installed(ctx)) {
            View cc = mkBtn(ctx, OakUi.Ic.BOT, "Claude Code");
            cc.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { collapse(wm); ClaudeCode.openOnScreen(ctx); }
            });
            panel.addView(cc);
        }
        // ไอคอนบนหน้าหลักของรถเปิดแอพ Geely เดิม (launcher โชว์ไอคอนเดียวต่อแอพ) → ทางเข้าหน้า OAKHEN ที่แน่นอนคือปุ่มนี้
        View settings = mkBtn(ctx, OakUi.Ic.GEAR, "หน้า OAKHEN");
        settings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                collapse(wm);
                try {
                    ctx.startActivity(new android.content.Intent(ctx, SettingsActivity.class)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable t) { android.util.Log.w("EX2Dev", "open settings", t); }
            }
        });
        panel.addView(settings);
        }
        View min = islandHeader(ctx, wm, boxLp);   // "ย่อ" = หัวแผงตรงตำแหน่งเกาะเดิม (แตะ = หดกลับเข้าขอบ)
        min.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { collapse(wm); }
        });
        panel.addView(min, 0);

        // shell = เกาะที่ยืดออก: พื้น/ขอบจาก OakUi.Island · เว้นบน/ล่างให้โค้งเว้า · ด้านในจอเว้นที่ให้สปริงเกินได้
        final FrameLayout shell = new FrameLayout(ctx);
        final OakUi.Island isl = new OakUi.Island(ctx);
        final int fil = (int) isl.fillet(), slack = dp(ctx, 10);
        shell.setBackground(isl);
        // แถบโหมดขับ (SPORT/COMFORT/ECO ลากเลือก) อยู่ข้างแผง ด้านในจอ · outer = เนื้อหาเดียวของ shell (islandAnimate ตัด/จางที่ child 0)
        final LinearLayout outer = new LinearLayout(ctx);
        outer.setOrientation(LinearLayout.HORIZONTAL);
        View driveCol = buildDriveColumn(ctx);
        boolean colFirst = sBoxIsl == null || sBoxIsl.right();
        if (colFirst) outer.addView(driveCol);
        outer.addView(panel, new LinearLayout.LayoutParams(-2, -2));
        if (!colFirst) outer.addView(driveCol);
        shell.addView(outer, new FrameLayout.LayoutParams(-2, -2));
        shell.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { collapse(wm); } });   // แตะขอบเกาะ = หด
        shell.setOnTouchListener(new View.OnTouchListener() {   // แตะนอกแผง = หดกลับเข้าขอบ
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) { collapse(wm); return true; }
                return false;
            }
        });

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH      // รับ ACTION_OUTSIDE (แตะนอกแผง = หด) · ทัชยังทะลุไปแอปตามปกติ
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,   // แอนิเมชันรูปทรงวาดด้วย GPU (overlay จาก Service = ซอฟต์แวร์ถ้าไม่ขอ)
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        // แผงงอกออกจากขอบเดียวกับเกาะ ☰ · body บนสุดตรงกับ body ของเกาะ (หน้าต่างเริ่มที่ y เดียวกัน)
        lp.x = boxLp.x; lp.y = boxLp.y;
        boolean right = true;
        try {   // ปุ่ม ☰ อยู่ครึ่งขวา → ชิดขอบขวาแทน (ไม่ล้นจอ) · ล้นล่าง (เหนือแถบเมนูรถ 112px) → ยกขึ้น
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            right = boxLp.x > dm.widthPixels / 2;
            if (right) { lp.gravity = Gravity.TOP | Gravity.END; lp.x = 0; }
            shell.setPadding(right ? slack : 0, fil, right ? 0 : slack, fil);
            shell.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            int maxY = dm.heightPixels - dp(ctx, 112) - shell.getMeasuredHeight();
            if (lp.y > maxY) lp.y = Math.max(0, maxY);
        } catch (Throwable ignored) {}
        // รูปทรงเริ่ม = เกาะพักขอบ (ตรงตำแหน่งเกาะ ☰ บนจอ) · รูปทรงจบ = แผงเต็ม มุม 28
        isl.setRight(right);
        int W = shell.getMeasuredWidth(), H = shell.getMeasuredHeight();
        isl.restW = sBox != null && sBox.getWidth() > 0 ? sBox.getWidth() : dp(ctx, OakUi.ISLAND_W);
        isl.restTop = boxLp.y + fil - lp.y;
        isl.restBottom = isl.restTop + (sBox != null && sBox.getHeight() > 0 ? sBox.getHeight() - 2 * fil : dp(ctx, OakUi.ISLAND_BODY_H));   // แท็บแนวตั้งสูงกว่าเกาะ ☰
        isl.restR = dp(ctx, OakUi.ISLAND_R);
        isl.fullW = W - slack; isl.fullTop = fil; isl.fullBottom = H - fil; isl.fullR = dp(ctx, OakUi.R_CARD);
        isl.morph(0);
        outer.setAlpha(0f);
        wm.addView(shell, lp);
        sPanel = shell;
        islandAnimate(shell, true, null);
    }

    // ---------- เกาะสด (Live Activities) ----------
    // LiveIsland (Handler เดียว ≤1 ครั้ง/วิ บนเธรดแยก) ส่ง Snap มาที่ main เฉพาะตอนเปลี่ยน → ที่นี่แค่ setText/สลับมุมมอง (ไม่ animate วนตลอด)
    // ไม่มีกิจกรรม = แคปซูลซ่อน (GONE) พฤติกรรมเดิม 100% · มีกิจกรรม = แคปซูลยืดไปทางด้านในจอ ≤ ~300dp x 80dp (body 56dp)
    private static int sStatusKind = -1;

    private static void initLive(final Context ctx, final FrameLayout box, final OakUi.Island isl, View menuIc) {
        sMenuIc = menuIc;
        LinearLayout st = new LinearLayout(ctx);
        st.setOrientation(LinearLayout.HORIZONTAL);
        st.setGravity(Gravity.CENTER_VERTICAL);
        st.setVisibility(View.GONE);
        View ic = new View(ctx);
        st.addView(ic, new LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20)));
        TextView tx = OakUi.text(ctx, "", 17, OakUi.TXT, OakUi.medium());
        tx.setIncludeFontPadding(true);
        tx.setSingleLine(true);
        tx.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tx.setMaxWidth(dp(ctx, 200));
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = dp(ctx, 8);
        st.addView(tx, tl);
        box.addView(st, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL | Gravity.START));
        sStatus = st; sStatusIc = ic; sStatusTx = tx; sStatusKind = -1;
        // แท็บแนวตั้ง (หด): กว้างเท่าเกาะ ☰ (44dp) ชิดขอบ · ไม่ยื่นเข้าจอ · บน/ล่างเว้นที่โค้งเว้า (fillet) ให้ตัวเกาะสูงตามเนื้อหา
        LinearLayout tab = new LinearLayout(ctx);
        tab.setOrientation(LinearLayout.VERTICAL);
        tab.setGravity(Gravity.CENTER_HORIZONTAL);
        int fp = (int) isl.fillet();
        tab.setPadding(0, fp + dp(ctx, 8), 0, fp + dp(ctx, 8));
        tab.setVisibility(View.GONE);
        View tic = new View(ctx);
        tab.addView(tic, new LinearLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22)));
        TextView ttx = OakUi.text(ctx, "", 13, OakUi.TXT, OakUi.medium());
        ttx.setIncludeFontPadding(false);
        ttx.setSingleLine(true);
        ttx.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ttl = new LinearLayout.LayoutParams(dp(ctx, 42), -2);
        ttl.topMargin = dp(ctx, 4);
        tab.addView(ttx, ttl);
        FrameLayout track = new FrameLayout(ctx);   // แถบ progress แนวตั้ง: รางบาง 4dp สูง 30dp · เติมจากล่างขึ้นบน
        track.setBackground(OakUi.round(ctx, OakUi.TRACK_OFF, 2));
        View tfill = new View(ctx);
        tfill.setBackground(OakUi.round(ctx, OakUi.ACC_TXT, 2));
        track.addView(tfill, new FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM));
        LinearLayout.LayoutParams trl = new LinearLayout.LayoutParams(dp(ctx, 4), dp(ctx, 30));
        trl.topMargin = dp(ctx, 6);
        tab.addView(track, trl);
        box.addView(tab, new FrameLayout.LayoutParams(dp(ctx, OakUi.ISLAND_W), -2, Gravity.CENTER_VERTICAL | Gravity.END));
        sTab = tab; sTabIc = tic; sTabTx = ttx; sTabFill = tfill; sTabKind = -1; sTabIcon = -1; sTabProg = -2f;
        liveSide(ctx);
        // กว้างเปลี่ยน (แคปซูลโผล่/หาย/ข้อความเปลี่ยน) → ขยายตัว body ตาม + คงชิดขอบขวาถ้าเดิมชิดขอบอยู่
        box.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                final int nw = r - l, ow = or - ol, nh = b - t, oh = ob - ot;
                if (nw <= 0 || (nw == ow && nh == oh)) return;
                // body สูงตามหน้าต่าง (เว้นโค้งเว้าบน/ล่าง): แท็บแนวตั้งสูงกว่าเกาะ ☰ เดิม (80dp → body 56dp)
                isl.setBody(nw, isl.fillet(), Math.max(isl.fillet() + dp(ctx, OakUi.ISLAND_BODY_H), nh - isl.fillet()), dp(ctx, OakUi.ISLAND_R));
                if (nw == ow) return;
                final WindowManager.LayoutParams lp = sBoxLp;
                if (ow <= 0 || lp == null || sBox != box) return;
                try {
                    android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                    WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                    wm.getDefaultDisplay().getRealMetrics(dm);
                    if (isl.right() && lp.x + ow >= dm.widthPixels - 2) {
                        lp.x = dm.widthPixels - nw;
                        final WindowManager fwm = wm;
                        box.post(new Runnable() { public void run() { try { if (sBox == box) fwm.updateViewLayout(box, lp); } catch (Throwable ignored) {} } });
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    /** ไอคอน ☰ ชิดขอบเกาะ · แคปซูลสถานะอยู่ด้านในจอ (เรียกซ้ำเมื่อเกาะสลับซ้าย/ขวา) */
    private static void liveSide(Context ctx) {
        if (sStatus == null || sMenuIc == null || sBoxIsl == null) return;
        boolean right = sBoxIsl.right();
        FrameLayout.LayoutParams ml = new FrameLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22), Gravity.CENTER_VERTICAL | (right ? Gravity.END : Gravity.START));
        if (right) ml.rightMargin = dp(ctx, 11); else ml.leftMargin = dp(ctx, 11);
        sMenuIc.setLayoutParams(ml);
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL | (right ? Gravity.START : Gravity.END));
        if (right) { sl.leftMargin = dp(ctx, 14); sl.rightMargin = dp(ctx, OakUi.ISLAND_W); }
        else { sl.rightMargin = dp(ctx, 14); sl.leftMargin = dp(ctx, OakUi.ISLAND_W); }
        sStatus.setLayoutParams(sl);
        if (sTab != null) sTab.setLayoutParams(new FrameLayout.LayoutParams(dp(ctx, OakUi.ISLAND_W), -2, Gravity.CENTER_VERTICAL | (right ? Gravity.END : Gravity.START)));
    }

    private static void startLive(final Context ctx, final WindowManager wm) {
        LiveIsland.start(ctx, new LiveIsland.Listener() {
            public void onSnap(LiveIsland.Snap s) { applyLive(ctx, wm, s); }
        });
        registerDebugIsland(ctx);
    }

    private static void stopLive() {
        LiveIsland.stop();
        if (sDbgRecv != null && sApp != null) {
            try { sApp.unregisterReceiver(sDbgRecv); } catch (Throwable ignored) {}
        }
        sDbgRecv = null;
    }

    /** main thread · เรียกเฉพาะเมื่อ Snap เปลี่ยน */
    private static void applyLive(Context ctx, WindowManager wm, LiveIsland.Snap s) {
        View box = sBox;
        if (box == null || sStatus == null) return;
        sSnap = s;
        if (s.kind == LiveIsland.NONE) {
            sStatus.setVisibility(View.GONE);
            if (sTab != null) sTab.setVisibility(View.GONE);
            if (sMenuIc != null) sMenuIc.setVisibility(View.VISIBLE);
            box.setContentDescription("เมนู OAKHEN");
        } else {
            if (s.kind != sStatusKind) {
                sStatusKind = s.kind;
                LinearLayout.LayoutParams il = (LinearLayout.LayoutParams) sStatusIc.getLayoutParams();
                if (s.kind == LiveIsland.CALL) {
                    sStatusIc.setBackground(OakUi.round(ctx, OakUi.OK, 6));   // จุดเขียว
                    il.width = dp(ctx, 12); il.height = dp(ctx, 12);
                } else {
                    sStatusIc.setBackground(new OakUi.Ic(s.kind == LiveIsland.NAV ? OakUi.Ic.NAV : s.kind == LiveIsland.CHARGE ? OakUi.Ic.BOLT : OakUi.Ic.PLAY,
                            s.kind == LiveIsland.CHARGE ? OakUi.OK : OakUi.ACC_TXT));
                    il.width = dp(ctx, 20); il.height = dp(ctx, 20);
                }
                sStatusIc.setLayoutParams(il);
            }
            if (!s.cap.equals(sStatusTx.getText().toString())) sStatusTx.setText(s.cap);
            // หด = แท็บแนวตั้งบาง (☰ ถูกแทนด้วยแท็บ · แตะแท็บ = ขยาย แล้วแตะอีกที = แผง) · ขยาย = แคปซูลแนวนอนเดิม
            boolean tabMode = !s.expanded && sTab != null;
            sStatus.setVisibility(tabMode ? View.GONE : View.VISIBLE);
            if (sMenuIc != null) sMenuIc.setVisibility(tabMode ? View.GONE : View.VISIBLE);
            if (sTab != null) sTab.setVisibility(tabMode ? View.VISIBLE : View.GONE);
            if (tabMode) updateTab(ctx, s);
            box.setContentDescription("เมนู OAKHEN · " + s.cap);
        }
        if (sPanel != null && sPanelKind >= 0) {   // แผงของกิจกรรมเปิดอยู่: ชนิดเปลี่ยน/หมด = หด · ชนิดเดิม = อัปเดตตัวหนังสือ
            if (s.kind != sPanelKind) collapse(wm); else updateCard(s);
        }
    }

    /** เนื้อแท็บแนวตั้ง: ไอคอน (▷/⏸ · ลูกศรเลี้ยวของ Maps · ⚡ · จุดเขียว) + ข้อความสั้น (300ม) + แถบ progress */
    private static void updateTab(Context ctx, LiveIsland.Snap s) {
        if (sTab == null) return;
        android.graphics.drawable.Drawable ic;
        int w = 22, h = 22;
        if (s.kind == LiveIsland.CALL) { ic = OakUi.round(ctx, OakUi.OK, 6); w = 12; h = 12; }
        else if (s.kind == LiveIsland.NAV) {
            android.graphics.Bitmap bm = null;
            try { NavFeed.Nav n = NavFeed.nav(); if (n != null) bm = n.icon; } catch (Throwable ignored) {}
            ic = bm != null && !bm.isRecycled() ? new android.graphics.drawable.BitmapDrawable(ctx.getResources(), bm) : new OakUi.Ic(OakUi.Ic.NAV, OakUi.ACC_TXT);
        }
        else if (s.kind == LiveIsland.CHARGE) ic = new OakUi.Ic(OakUi.Ic.BOLT, OakUi.OK);
        else ic = new OakUi.Ic(s.playing ? OakUi.Ic.PLAY : OakUi.Ic.PAUSE, OakUi.ACC_TXT);   // เพลง: ▷ กำลังเล่น · ⏸ หยุด
        sTabIc.setBackground(ic);
        LinearLayout.LayoutParams il = (LinearLayout.LayoutParams) sTabIc.getLayoutParams();
        il.width = dp(ctx, w); il.height = dp(ctx, h); sTabIc.setLayoutParams(il);
        boolean hasTx = s.tab != null && s.tab.length() > 0;
        sTabTx.setVisibility(hasTx ? View.VISIBLE : View.GONE);
        if (hasTx && !s.tab.equals(sTabTx.getText().toString())) sTabTx.setText(s.tab);
        View track = (View) sTabFill.getParent();
        track.setVisibility(s.prog < 0f ? View.GONE : View.VISIBLE);
        if (s.prog >= 0f) {
            FrameLayout.LayoutParams fl = (FrameLayout.LayoutParams) sTabFill.getLayoutParams();
            int fh = Math.round(dp(ctx, 30) * Math.max(0f, Math.min(1f, s.prog)));
            if (fl.height != fh) { fl.height = fh; sTabFill.setLayoutParams(fl); }
        }
    }

    private static void updateCard(LiveIsland.Snap s) {
        if (sCl1 != null && !s.l1.equals(sCl1.getText().toString())) sCl1.setText(s.l1);
        if (sCl2 != null) {
            if (!s.l2.equals(sCl2.getText().toString())) sCl2.setText(s.l2);
            sCl2.setVisibility(s.l2.length() > 0 ? View.VISIBLE : View.GONE);
        }
        if (sCl3 != null) {
            if (!s.l3.equals(sCl3.getText().toString())) sCl3.setText(s.l3);
            sCl3.setVisibility(s.l3.length() > 0 ? View.VISIBLE : View.GONE);
        }
    }

    /** แผงของกิจกรรม: การ์ดข้อมูล + ปุ่มเฉพาะกิจกรรม + "เมนู" (เข้าเมนูเดิมเสมอ) */
    private static void addLiveRows(final Context ctx, final WindowManager wm, LinearLayout panel, LiveIsland.Snap s, final WindowManager.LayoutParams boxLp) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(OakUi.round(ctx, OakUi.FILL, 20));
        card.setPadding(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 14));
        sCl1 = OakUi.text(ctx, s.l1, 22, OakUi.TXT, OakUi.medium());
        sCl1.setIncludeFontPadding(true); sCl1.setMaxLines(2); sCl1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sCl2 = OakUi.text(ctx, s.l2, 18, OakUi.TXT2, OakUi.regular());
        sCl2.setIncludeFontPadding(true); sCl2.setSingleLine(true); sCl2.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sCl3 = OakUi.text(ctx, s.l3, 16, OakUi.TXT2, OakUi.regular());
        sCl3.setIncludeFontPadding(true); sCl3.setMaxLines(2); sCl3.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(sCl1);
        card.addView(sCl2);
        card.addView(sCl3);
        updateCard(s);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(dp(ctx, 300), -2);
        cl.topMargin = dp(ctx, 4); cl.bottomMargin = dp(ctx, 4);
        panel.addView(card, cl);

        if (s.kind == LiveIsland.MUSIC) {
            LinearLayout tr = new LinearLayout(ctx);
            tr.setOrientation(LinearLayout.HORIZONTAL);
            int[] ks = {OakUi.Ic.PREV, OakUi.Ic.PLAYPAUSE, OakUi.Ic.NEXT};
            String[] labels = {"เพลงก่อนหน้า", "เล่น/หยุด", "เพลงถัดไป"};
            for (int i = 0; i < 3; i++) {
                final int k = i;
                tr.addView(OakUi.iconBtn(ctx, ks[i], OakUi.TXT, 28, 0, labels[i], new View.OnClickListener() {
                    public void onClick(View v) {
                        if (k == 0) MediaFeed.prev(ctx); else if (k == 1) MediaFeed.playPause(ctx); else MediaFeed.next(ctx);
                    }
                }), new LinearLayout.LayoutParams(0, dp(ctx, OakUi.BTN_H), 1f));
            }
            panel.addView(tr, new LinearLayout.LayoutParams(dp(ctx, 300), dp(ctx, OakUi.BTN_H)));
        } else if (s.kind == LiveIsland.NAV) {
            panel.addView(OakUi.pill(ctx, OakUi.Ic.NAV, "เปิด Maps", true, new View.OnClickListener() {
                public void onClick(View v) {
                    collapse(wm);
                    try {
                        android.content.Intent i = ctx.getPackageManager().getLaunchIntentForPackage(NavFeed.MAPS_PKG);
                        if (i != null) ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Throwable t) { android.util.Log.w("EX2Dev", "open maps", t); }
                }
            }), new LinearLayout.LayoutParams(dp(ctx, 300), dp(ctx, OakUi.BTN_H)));
        } else if (s.kind == LiveIsland.CHARGE) {
            panel.addView(OakUi.pill(ctx, OakUi.Ic.BOLT, "หน้าชาร์จ", true, new View.OnClickListener() {
                public void onClick(View v) {
                    collapse(wm);
                    try {   // หน้าหลัก (TeslaHomeActivity) สลับเป็นหน้าชาร์จเองเมื่อกำลังชาร์จ · อ้างด้วยชื่อคลาส ไม่ผูกซอร์ส
                        android.content.Intent i = new android.content.Intent().setClassName(ctx, "com.oakhen.ex2dev.TeslaHomeActivity");
                        ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Throwable t) { android.util.Log.w("EX2Dev", "open charge page", t); }
                }
            }), new LinearLayout.LayoutParams(dp(ctx, 300), dp(ctx, OakUi.BTN_H)));
        }

        View menu = mkBtn(ctx, OakUi.Ic.MENU, "เมนู");   // ทางเข้าเมนูเดิมเสมอ: แทนแผงนี้ด้วยแผงเมนูเดิมทันที
        menu.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                View p = sPanel;
                sPanel = null; sPanelKind = -1; sCl1 = null; sCl2 = null; sCl3 = null;
                if (p != null) { Object a = p.getTag(); if (a instanceof android.animation.ValueAnimator) ((android.animation.ValueAnimator) a).cancel(); try { wm.removeView(p); } catch (Throwable ignored) {} }
                togglePanel(ctx, wm, boxLp, true);
            }
        });
        panel.addView(menu);
    }

    /** debug: broadcast com.oakhen.ex2dev.DEBUG_ISLAND --ez expand true|false [--ez menu true] — ใช้ได้เมื่อ development_settings_enabled=1 · ต้องมี DUMP (adb shell มี) */
    private static void registerDebugIsland(final Context ctx) {
        if (sDbgRecv != null) return;
        sDbgRecv = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, android.content.Intent i) {
                try {
                    if (android.provider.Settings.Global.getInt(c.getContentResolver(), android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 1) return;
                    if (sBox == null || sBoxLp == null) return;
                    WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                    if (i.getBooleanExtra("expand", false)) {
                        if (sPanel == null) togglePanel(ctx, wm, sBoxLp, i.getBooleanExtra("menu", false));
                    } else collapse(wm);
                } catch (Throwable t) { android.util.Log.w("EX2Dev", "debug island", t); }
            }
        };
        try {
            ctx.registerReceiver(sDbgRecv, new android.content.IntentFilter(ACTION_DEBUG_ISLAND), "android.permission.DUMP", null);
        } catch (Throwable t) { sDbgRecv = null; android.util.Log.w("EX2Dev", "register debug island failed"); }
    }

    /** หดแผงกลับเข้าขอบ (แอนิเมชัน) แล้วเอาหน้าต่างออก — การกระทำของปุ่มทำทันทีไม่รอแอนิเมชัน */
    private static void collapse(final WindowManager wm) {
        if (sPanel != null) {
            final View p = sPanel;
            sPanel = null; sPanelKind = -1; sCl1 = null; sCl2 = null; sCl3 = null;
            islandAnimate(p, false, new Runnable() { public void run() { try { wm.removeView(p); } catch (Throwable ignored) {} } });
        }
    }

    // ---------- Dynamic Island: ยืด/หด (หน้าตาเท่านั้น) ----------
    // ValueAnimator ตัวเดียวต่อครั้ง: เปลี่ยน path ของเกาะ + clipBounds + alpha ของเนื้อหา · จบแล้วหยุด ไม่มีอะไรวนต่อ
    private static void islandAnimate(final View shell, final boolean open, final Runnable end) {
        final OakUi.Island isl = shell.getBackground() instanceof OakUi.Island ? (OakUi.Island) shell.getBackground() : null;
        final View content = shell instanceof android.view.ViewGroup && ((android.view.ViewGroup) shell).getChildCount() > 0
                ? ((android.view.ViewGroup) shell).getChildAt(0) : null;
        if (isl == null || content == null) { if (end != null) end.run(); return; }
        Object old = shell.getTag();
        if (old instanceof android.animation.ValueAnimator) ((android.animation.ValueAnimator) old).cancel();
        final android.graphics.Rect clip = new android.graphics.Rect();
        final android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(open ? 0f : Math.min(1f, isl.lastMorph()), open ? 1f : 0f);   // หดจากรูปทรงปัจจุบัน (กดหดกลางทางได้)
        a.setDuration(open ? 280 : 200);
        a.setInterpolator(open ? new android.view.animation.OvershootInterpolator(0.9f) : new android.view.animation.AccelerateInterpolator(1.4f));
        a.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(android.animation.ValueAnimator v) {
                float f = (Float) v.getAnimatedValue();
                isl.morph(f);
                content.setAlpha(Math.max(0f, Math.min(1f, (f - (open ? 0.45f : 0.55f)) / 0.4f)));
                isl.bodyRect(clip);
                clip.offset(-content.getLeft(), -content.getTop());
                content.setClipBounds(clip);
            }
        });
        a.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator x) {
                shell.setTag(null);
                if (open) { content.setClipBounds(null); content.setAlpha(1f); }
                if (end != null) end.run();
            }
        });
        shell.setTag(a);
        a.start();
    }

    /** หัวแผง (แทนแถว "ย่อ" เดิม): ชื่อ + ลูกศรชี้กลับเข้าขอบ อยู่ตรงตำแหน่งเกาะ ☰ */
    private static View islandHeader(Context ctx, WindowManager wm, WindowManager.LayoutParams boxLp) {
        boolean right = true;
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            right = boxLp.x > dm.widthPixels / 2;
        } catch (Throwable ignored) {}
        LinearLayout h = new LinearLayout(ctx);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(dp(ctx, 16), 0, dp(ctx, 16), 0);
        h.setBackground(OakUi.pressBg(ctx, 0, OakUi.FILL, 20));
        h.setContentDescription("ย่อเมนู");
        TextView t = OakUi.text(ctx, "OAKHEN", 18, OakUi.TXT2, OakUi.medium());
        t.setIncludeFontPadding(true);
        View chev = OakUi.icon(ctx, right ? OakUi.Ic.CHEVRON_R : OakUi.Ic.BACK, OakUi.TXT);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(dp(ctx, 26), dp(ctx, 26));
        if (right) { h.addView(t, new LinearLayout.LayoutParams(0, -2, 1f)); h.addView(chev, cl); }
        else { h.addView(chev, cl); LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f); tl.leftMargin = dp(ctx, 16); h.addView(t, tl); }
        h.setClickable(true);
        h.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 300), dp(ctx, OakUi.BTN_H)));
        return h;
    }

    private static void snapToEdge(WindowManager wm, View box, WindowManager.LayoutParams lp) {
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            int w = box.getWidth();
            int center = lp.x + w / 2;
            lp.x = (center < dm.widthPixels / 2) ? 0 : (dm.widthPixels - w);
            if (box.getBackground() instanceof OakUi.Island) {   // เกาะกลับมางอกจากขอบที่ชิด (หน้าตาเท่านั้น)
                ((OakUi.Island) box.getBackground()).setRight(lp.x > 0);
                ((OakUi.Island) box.getBackground()).setAttached(true);
                liveSide(box.getContext());
            }
            if (lp.y < 0) lp.y = 0;
            int maxY = dm.heightPixels - box.getHeight();
            if (lp.y > maxY) lp.y = maxY;
            wm.updateViewLayout(box, lp);
        } catch (Throwable ignored) {}
    }

    // ---------- แถบโหมดขับ (SPORT บน / COMFORT กลาง / ECO ล่าง) ----------
    // กดค้างลาก ไฮไลต์ ปล่อย = สั่ง · แตะเฉย ๆ ไม่เปลี่ยน · เรียก Vhal บนเธรด VHAL · หลังสั่งอ่านกลับยืนยัน (ไม่เปลี่ยน = "เปลี่ยนไม่ได้") · ไม่แตะรีเจน
    private static final int[] DRIVE_VALS = {Vhal.DRIVE_DYNAMIC, Vhal.DRIVE_COMFORT, Vhal.DRIVE_ECO};   // บน→ล่าง ตรง DriveSlider

    private static View buildDriveColumn(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(ctx, 6), dp(ctx, 8 + OakUi.BTN_H + 4), dp(ctx, 6), dp(ctx, 8));
        TextView lab = OakUi.text(ctx, "โหมดขับ", 14, OakUi.TXT2, OakUi.medium());
        lab.setIncludeFontPadding(true);
        col.addView(lab, new LinearLayout.LayoutParams(-2, -2));
        final DriveBar bar = new DriveBar(ctx);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(dp(ctx, 84), dp(ctx, 168));
        bl.topMargin = dp(ctx, 6);
        col.addView(bar, bl);
        final TextView st = OakUi.text(ctx, "", 13, OakUi.TXT2, OakUi.regular());
        st.setIncludeFontPadding(true);
        st.setSingleLine(true);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.topMargin = dp(ctx, 4);
        col.addView(st, sl);
        bar.setCommit(new DriveBar.Commit() {
            public void onCommit(final int step) {
                st.setTextColor(OakUi.TXT2); st.setText("กำลังสั่ง…");
                Vhal.thread().post(new Runnable() { public void run() {
                    try { Vhal.setInt(app, Vhal.DRIVE_MODE, DRIVE_VALS[step], Vhal.DRIVE_AREAS); } catch (Throwable t) { android.util.Log.w("EX2Dev", "drive set", t); }
                } });
                driveRead(app, bar, st, step, 500);
            }
        });
        driveRead(app, bar, st, -1, 0);   // เปิดแผง = อ่านโหมดปัจจุบันจากรถ
        return col;
    }

    /** อ่านโหมดขับจากรถ (เธรด VHAL) แล้วแสดงบน main · wanted >= 0 = เพิ่งสั่ง → ไม่ตรง = "เปลี่ยนไม่ได้" */
    private static void driveRead(final Context app, final DriveBar bar, final TextView st, final int wanted, long delayMs) {
        Vhal.thread().postDelayed(new Runnable() { public void run() {
            Integer v = null;
            try { v = Vhal.getInt(app, Vhal.DRIVE_MODE, Vhal.DRIVE_AREAS); } catch (Throwable t) { android.util.Log.w("EX2Dev", "drive get", t); }
            final int cur = DriveSlider.stepOfValue(v, DRIVE_VALS);
            mainH().post(new Runnable() { public void run() {
                if (!bar.isAttachedToWindow()) return;
                bar.setCurrent(cur);
                if (wanted >= 0 && !DriveSlider.confirmed(wanted, cur)) { st.setTextColor(OakUi.WARN); st.setText("เปลี่ยนไม่ได้"); }
                else if (cur < 0) { st.setTextColor(OakUi.TXT2); st.setText("ไม่ทราบ"); }
                else { st.setTextColor(OakUi.TXT2); st.setText(DriveSlider.LABELS[cur]); }
            } });
        } }, delayMs);
    }

    /** แถวเมนู: ไอคอนเส้น + ข้อความ สูง 64dp · พื้นโปร่งใส กดแล้วเป็นพื้นปุ่ม (จาง 120ms) */
    private static View mkBtn(Context ctx, int icon, String text) {
        LinearLayout b = new LinearLayout(ctx);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(ctx, 16), 0, dp(ctx, 20), 0);
        b.setBackground(OakUi.pressBg(ctx, 0, OakUi.FILL, 20));
        b.addView(OakUi.icon(ctx, icon, OakUi.ACC_TXT), new LinearLayout.LayoutParams(dp(ctx, 26), dp(ctx, 26)));
        TextView t = OakUi.text(ctx, text, 19, OakUi.TXT, OakUi.regular());
        t.setIncludeFontPadding(true);
        t.setSingleLine(true);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = dp(ctx, 16);
        b.addView(t, tl);
        b.setClickable(true);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(ctx, 300), dp(ctx, OakUi.BTN_H));
        b.setLayoutParams(p);
        return b;
    }

    // ---------- ปิดจอ ผ่าน flag file -> root daemon (ex2_backlight.sh) เขียน sysfs ----------
    // แอพ system_app แตะ /sys/class/leds ไม่ได้ (SELinux search denied) จึงสั่งผ่าน flag ให้ daemon แทน

    // overlay ดำตอนปิดจอ — ต้อง "แตะตรงไหนก็ปลุก" (เช็กกับซอร์ส AOSP 9 แล้ว):
    //  - TYPE_SYSTEM_ERROR (layer 26) อยู่เหนือ status bar (17) / nav bar-dock (23) — TYPE_APPLICATION_OVERLAY (12)
    //    อยู่ใต้แถบพวกนี้ แตะโดนแถบ = ไม่ถึง overlay = ไม่ปลุก · uid system ได้ ADD_OKAY (PhoneWindowManager.checkAddPermission)
    //  - FLAG_WATCH_OUTSIDE_TOUCH: แตะนอกกรอบ overlay (ส่วนที่ WM ไม่ให้ขยายทับ) ได้ ACTION_OUTSIDE (InputDispatcher)
    //  - FLAG_KEEP_SCREEN_ON: กัน PowerManager timeout พาจอ sleep จริง — ถ้า sleep ทัชจะไม่ถูกส่งเข้าแอพเลย
    //  - ปลุกที่ ACTION_DOWN (ไม่รอ click/UP)
    // ทัชสกรีนไม่ถูกแตะเลย: ดับแค่ node lcd-backlight, จอยัง Awake
    private static final int TYPE_SYSTEM_ERROR = 2010;   // WindowManager.LayoutParams.TYPE_SYSTEM_ERROR (deprecated)

    private static WindowManager.LayoutParams blackLp(WindowManager wm, int type) {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                dm.widthPixels, dm.heightPixels, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE);
        lp.gravity = Gravity.TOP | Gravity.START; lp.x = 0; lp.y = 0;
        return lp;
    }

    // process ตายตอนจอดับ = overlay หายไปด้วย แต่ backlight ค้าง 0 -> คืนแสงก่อนตาย (DevService START_STICKY กู้ซ้ำอีกชั้น)
    private static boolean sCrashGuard = false;
    private static void installCrashGuard() {
        if (sCrashGuard) return;
        sCrashGuard = true;
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                try { if (sBlOff) setProp(PROP, Integer.toString(sBlSaved > 0 ? sBlSaved : 120)); } catch (Throwable ignored) {}
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
    }

    private static void screenOffBacklight(final Context ctx, final WindowManager wm) {
        if (sBlOff) return;
        installCrashGuard();
        try { sBlSaved = android.provider.Settings.System.getInt(ctx.getContentResolver(), "screen_brightness", 120); }
        catch (Throwable t) { sBlSaved = 120; }
        if (sBlSaved <= 0) sBlSaved = 120;

        final View black = new View(ctx);
        black.setBackgroundColor(Color.BLACK);
        black.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_OUTSIDE) screenOnBacklight();
                return true;   // กิน gesture — ไม่ให้ทัชทะลุไปกดปุ่มรถข้างหลังตอนมืด
            }
        });
        // overlay ต้องขึ้นให้ได้ "ก่อน" ดับไฟ — ถ้าดับก่อนแล้ว addView พัง = จอมืดโดยไม่มีตัวรับแตะปลุก
        boolean added = false;
        try { wm.addView(black, blackLp(wm, TYPE_SYSTEM_ERROR)); added = true; }
        catch (Throwable t) { android.util.Log.w("EX2Dev", "SYSTEM_ERROR overlay failed, fallback", t); }
        if (!added) {
            try { wm.addView(black, blackLp(wm, overlayType())); added = true; }
            catch (Throwable t) { android.util.Log.e("EX2Dev", "black overlay failed — ไม่ดับจอ", t); }
        }
        if (!added) return;
        sBlack = black;
        sBlOff = true;
        // ไม่มีตัวรับ property ของ init = ไฟจอไม่ดับจริง (เหลือแค่ทับดำ) -> เตือน แต่ยังทำงานต่อ
        if (!new File(BL_RC).exists()) {
            try { android.widget.Toast.makeText(ctx, "⚠️ ยังไม่ได้ติดตั้งตัวดับไฟจอ (ex2_backlight.rc) — จอจะแค่ทับดำ ไฟยังติด", android.widget.Toast.LENGTH_LONG).show(); } catch (Throwable ignored) {}
        }
        setProp(PROP, "0");   // init เขียน node=0 (คงอยู่เอง ไม่ต้อง re-write ถ้าไม่แตะ Settings)
        LiveIsland.pause();   // จอดับ = หยุดอ่านกิจกรรมสด
        startReverseWatch(ctx);

        // watchdog เดี่ยว (ไม่ผูก view) — คืนจอเองใน 10 นาทีถ้าไม่ถูกแตะ
        if (sWatchdog == null) sWatchdog = new Runnable() {
            public void run() { if (sBlOff) screenOnBacklight(); }
        };
        mainH().removeCallbacks(sWatchdog);
        mainH().postDelayed(sWatchdog, 600000);
    }

    static final String BL_RC = "/system/etc/init/ex2_backlight.rc";

    // ---------- เกียร์ R ตอนจอดับ = เปิดจอทันที (กล้องถอย) ----------
    // อ่านเกียร์ทุก 250ms บน bl thread เฉพาะตอนจอดับ (binder call ไม่ทำบน main)
    static java.util.concurrent.ScheduledFuture<?> sRevTask;

    /** เชื่อมต่อ car service ไว้ล่วงหน้า (เรียกตอน service start) ให้กดปิดจอแล้วอ่านเกียร์ได้ทันที */
    static void prewarmReverse(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        for (long d : new long[]{0, 2000, 5000}) {   // connect เป็น async — ลองซ้ำให้ทันต่อเสร็จ
            bl().schedule(new Runnable() {
                public void run() { try { ReverseWatch.readGear(app); } catch (Throwable ignored) {} }
            }, d, TimeUnit.MILLISECONDS);
        }
    }

    private static void startReverseWatch(Context ctx) {
        final Context app = ctx.getApplicationContext();
        stopReverseWatch();
        final long t0 = System.currentTimeMillis();
        sRevTask = bl().scheduleWithFixedDelay(new Runnable() {
            boolean warned = false;
            public void run() {
                if (!sBlOff) return;
                Integer g = null;
                try { g = ReverseWatch.readGear(app); } catch (Throwable ignored) {}
                if (ReverseWatch.isReverse(g)) {
                    android.util.Log.i(ReverseWatch.TAG, "เกียร์ R -> เปิดจอ");
                    mainH().post(new Runnable() { public void run() { if (sBlOff) screenOnBacklight(); } });
                } else if (g == null && !warned && System.currentTimeMillis() - t0 > 3000) {
                    warned = true;
                    android.util.Log.w(ReverseWatch.TAG, "อ่านเกียร์ไม่ได้ >3s — เข้า R จะไม่เปิดจอเอง");
                }
            }
        }, 0, 250, TimeUnit.MILLISECONDS);
    }

    private static void stopReverseWatch() {
        java.util.concurrent.ScheduledFuture<?> f = sRevTask; sRevTask = null;
        if (f != null) f.cancel(false);
    }

    private static void screenOnBacklight() {
        sBlOff = false;
        stopReverseWatch();
        if (sBox != null) LiveIsland.resume();
        // สั่ง init คืน backlight = ค่าที่บันทึกไว้ (property เปลี่ยนจาก "0" -> trigger เขียน node)
        setProp(PROP, Integer.toString(sBlSaved > 0 ? sBlSaved : 120));
        if (sWatchdog != null) mainH().removeCallbacks(sWatchdog);
        // ลบ overlay ดำตัวปัจจุบัน
        View b = sBlack; sBlack = null;
        if (b != null && sApp != null) {
            try { ((WindowManager) sApp.getSystemService(Context.WINDOW_SERVICE)).removeView(b); } catch (Throwable ignored) {}
        }
    }

    private static String detectBL() {
        if (sBlNode != null && new File(sBlNode).exists()) return sBlNode;
        String[] cands = {
            "/sys/class/leds/lcd-backlight/brightness",
            "/sys/class/leds/lcd_backlight/brightness"
        };
        for (String c : cands) if (new File(c).exists()) { sBlNode = c; return c; }
        File d = new File("/sys/class/backlight");
        File[] subs = d.listFiles();
        if (subs != null) for (File s : subs) {
            File b = new File(s, "brightness");
            if (b.exists()) { sBlNode = b.getAbsolutePath(); return sBlNode; }
        }
        return null;
    }

    private static int readBL(String node) {
        try {
            BufferedReader r = new BufferedReader(new FileReader(node));
            String line = r.readLine(); r.close();
            return Integer.parseInt(line.trim());
        } catch (Throwable t) { return 120; }
    }

    // เขียน backlight — เรียกจาก bl executor thread เท่านั้น (ไม่ block main = ไม่ ANR)
    private static void writeBL(String node, int v) {
        try { FileWriter w = new FileWriter(node); w.write(Integer.toString(v)); w.close(); return; }
        catch (Throwable ignored) {}
        if (!sChmodTried) {   // chmod 666 ครั้งเดียว แล้วเขียนตรงต่อ (เลิก su ทุก tick)
            sChmodTried = true;
            try { Runtime.getRuntime().exec(new String[]{"su", "-c", "chmod 666 " + node}).waitFor(); } catch (Throwable ignored) {}
            try { FileWriter w = new FileWriter(node); w.write(Integer.toString(v)); w.close(); return; } catch (Throwable ignored) {}
        }
        try { Runtime.getRuntime().exec(new String[]{"su", "-c", "echo " + v + " > " + node}).waitFor(); } catch (Throwable ignored) {}
    }

    // ---------- หรี่จอ (สำรอง): overlay ดำ + brightness, แตะปลุก ----------
    private static void screenDim(final Context ctx, final WindowManager wm) {
        if (sBlack != null) return;
        final View black = new View(ctx);
        black.setBackgroundColor(Color.BLACK);
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                dm.widthPixels, dm.heightPixels, overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE);
        lp.screenBrightness = 0.0f;
        lp.gravity = Gravity.TOP | Gravity.START; lp.x = 0; lp.y = 0;
        killBrightness(ctx);
        black.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                restoreBrightness();
                try { wm.removeView(black); } catch (Throwable ignored) {}
                sBlack = null;
            }
        });
        wm.addView(black, lp);
        sBlack = black;
    }

    private static void killBrightness(Context ctx) {
        try {
            android.content.ContentResolver cr = ctx.getContentResolver();
            sPrevMode = android.provider.Settings.System.getInt(cr, "screen_brightness_mode", 1);
            sPrevBrightness = android.provider.Settings.System.getInt(cr, "screen_brightness", 120);
            android.provider.Settings.System.putInt(cr, "screen_brightness_mode", 0);
            android.provider.Settings.System.putInt(cr, "screen_brightness", 0);
        } catch (Throwable ignored) {}
    }

    private static void restoreBrightness() {
        try {
            if (sApp != null && sPrevBrightness >= 0) {
                android.content.ContentResolver cr = sApp.getContentResolver();
                android.provider.Settings.System.putInt(cr, "screen_brightness_mode", sPrevMode < 0 ? 1 : sPrevMode);
                android.provider.Settings.System.putInt(cr, "screen_brightness", sPrevBrightness);
            }
        } catch (Throwable ignored) {}
        sPrevBrightness = -1; sPrevMode = -1;
    }
}
