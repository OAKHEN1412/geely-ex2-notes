package com.oakhen.ex2dev;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * หน้าจอของโหมดจอด (overlay ไม่ใช่ Activity → ไม่ต้องแก้ manifest) · เรียกบนเธรด main เท่านั้น
 *  - DOG: เต็มจอ อุณหภูมิตัวใหญ่ + ข้อความถึงคนเดินผ่าน · ปุ่ม −/+ · หยุด = กดค้าง 1.5 วิ (กันสัตว์/เด็กเหยียบโดน)
 *  - CAMP: แถบเล็กด้านบน (แอปอื่น/เพลงยังใช้ได้) + หรี่จอผ่าน screenBrightness ของหน้าต่าง (แบบ FloatingBox) · แตะ ☀ = สว่างชั่วคราว
 *  ทั้งสองแบบใส่ FLAG_KEEP_SCREEN_ON กันจอดับ
 */
final class ClimateOverlay {
    private static final int BG = 0xFF05070D, CARD = 0xF21B1C1E, CREAM = 0xFFF2EFE9, MUTED = 0xFF9AA0A6, ACCENT = 0xFFD97757,
            OK = 0xFF30D158, WARN = 0xFFFF9F0A, RED = 0xFFFF453A;
    private static final float CAMP_DIM = 0.12f;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static View sView;
    private static int sMode;
    private static Context sApp;
    private static WindowManager.LayoutParams sLp;
    private static TextView sTemp, sMsg, sInfo, sStop;
    private static boolean sBright;

    private ClimateOverlay() {}

    static void show(Context ctx, int mode) {
        Context app = ctx.getApplicationContext();
        if (sView != null && sMode != mode) hide();
        if (sView == null) {
            sApp = app; sMode = mode; sBright = false;
            try {
                if (mode == ClimateKeeper.MODE_DOG) buildDog(app); else buildCamp(app);
                ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).addView(sView, sLp);
            } catch (Throwable t) { Log.w(ClimateKeeper.TAG, "overlay", t); sView = null; return; }
            startGearWatch(app);
        }
        update();
    }

    // ---- เฝ้าเกียร์เร็ว 250ms ระหว่างที่ overlay แสดง: เข้า R/D = ถอด overlay ทันที ไม่บังภาพกล้องถอย ----
    private static java.util.concurrent.ScheduledExecutorService sGearExec;
    private static java.util.concurrent.ScheduledFuture<?> sGearTask;

    private static void startGearWatch(final Context app) {
        stopGearWatch();
        if (sGearExec == null) sGearExec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        sGearTask = sGearExec.scheduleWithFixedDelay(new Runnable() {
            public void run() {
                Integer g = null;
                try { g = ReverseWatch.readGear(app); } catch (Throwable ignored) {}
                if (g == null || g == ClimateKeeper.GEAR_P) return;   // อ่านไม่ได้/0 = ไม่ตัดสิน (tick 5 วิของ ClimateKeeper ดูต่อ)
                Log.i(ClimateKeeper.TAG, "เกียร์ " + g + " ระหว่าง overlay → ถอดทันที");
                stopGearWatch();
                MAIN.post(new Runnable() { public void run() { hide(); } });
                ClimateKeeper.onGearLeftPark(app);
            }
        }, 250, 250, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private static void stopGearWatch() {
        java.util.concurrent.ScheduledFuture<?> t = sGearTask;
        if (t != null) t.cancel(false);
        sGearTask = null;
    }

    static void hide() {
        stopGearWatch();
        if (sView == null) return;
        try { ((WindowManager) sApp.getSystemService(Context.WINDOW_SERVICE)).removeView(sView); } catch (Throwable ignored) {}
        sView = null; sTemp = sMsg = sInfo = sStop = null;
    }

    private static void update() {
        if (sView == null) return;
        String t = ClimateKeeper.fmtT(ClimateKeeper.target());
        Boolean ac = ClimateKeeper.ac();
        Double soc = ClimateKeeper.soc();
        long mins = (System.currentTimeMillis() - ClimateKeeper.startAt()) / 60000;
        String batt = soc == null ? "แบต –" : String.format(Locale.US, "แบต %.0f%%", soc);
        if (sMode == ClimateKeeper.MODE_DOG) {
            sTemp.setText(t + "°");
            boolean off = Boolean.FALSE.equals(ac);
            sMsg.setText(off ? "แอร์ดับชั่วครู่ — ระบบกำลังเปิดให้ใหม่"
                    : ac == null ? "เจ้าของจะกลับมาในไม่ช้า\n(ไม่ทราบสถานะแอร์ขณะนี้)"
                    : "เจ้าของจะกลับมาในไม่ช้า\nแอร์เปิดอยู่ · ตั้งไว้ " + t + "°C");
            sMsg.setTextColor(off || ac == null ? WARN : CREAM);
            sInfo.setText("🐶 โหมดสัตว์เลี้ยง · " + batt + " · เปิดมาแล้ว " + mins + " นาที");
        } else {
            sTemp.setText(t + "°");
            sInfo.setText("⛺ แคมป์ · แอร์" + (ac == null ? "?" : ac ? "เปิด" : "ดับ") + " · " + batt + " · " + mins + " นาที");
        }
    }

    // ---------- DOG: เต็มจอ ----------

    private static void buildDog(final Context app) {
        float d = app.getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(app);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(BG);
        root.setPadding(px(d, 40), px(d, 30), px(d, 40), px(d, 30));

        TextView icon = label(app, "🐾", 64, CREAM, false);
        root.addView(icon);

        LinearLayout tempRow = new LinearLayout(app);
        tempRow.setGravity(Gravity.CENTER);
        tempRow.addView(roundBtn(app, "−", v -> ClimateKeeper.nudgeAsync(app, -0.5f)), new LinearLayout.LayoutParams(px(d, 96), px(d, 96)));
        sTemp = label(app, "–", 190, CREAM, true);
        sTemp.setGravity(Gravity.CENTER);
        sTemp.setIncludeFontPadding(false);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(px(d, 560), -2);
        tempRow.addView(sTemp, tl);
        tempRow.addView(roundBtn(app, "+", v -> ClimateKeeper.nudgeAsync(app, 0.5f)), new LinearLayout.LayoutParams(px(d, 96), px(d, 96)));
        root.addView(tempRow);

        sMsg = label(app, "", 44, CREAM, true);
        sMsg.setGravity(Gravity.CENTER);
        root.addView(sMsg, lp(-2, -2, px(d, 10)));
        sInfo = label(app, "", 22, MUTED, false);
        sInfo.setGravity(Gravity.CENTER);
        root.addView(sInfo, lp(-2, -2, px(d, 26)));

        sStop = label(app, "แตะค้าง 1.5 วินาทีเพื่อหยุด", 22, CREAM, true);
        sStop.setGravity(Gravity.CENTER);
        sStop.setPadding(px(d, 36), 0, px(d, 36), 0);
        sStop.setBackground(round(0xFF2A2B2E, 20 * d, 0));
        holdToStop(app, sStop);
        root.addView(sStop, lp(-2, px(d, 84), px(d, 30)));

        sView = root;
        sLp = new WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE);
        sLp.gravity = Gravity.TOP | Gravity.START;
    }

    private static void holdToStop(final Context app, final TextView b) {
        final Runnable fire = () -> {
            b.setText("กำลังหยุด…");
            ClimateKeeper.stopAsync(app, "ผู้ใช้สั่ง");
        };
        b.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                b.setBackground(round(RED, 20 * app.getResources().getDisplayMetrics().density, 0));
                b.setText("กดค้างไว้…");
                MAIN.postDelayed(fire, 1500);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                MAIN.removeCallbacks(fire);
                if (sView != null && b.getText().toString().equals("กดค้างไว้…")) {
                    b.setBackground(round(0xFF2A2B2E, 20 * app.getResources().getDisplayMetrics().density, 0));
                    b.setText(sMode == ClimateKeeper.MODE_DOG ? "แตะค้าง 1.5 วินาทีเพื่อหยุด" : "หยุด (กดค้าง)");
                }
            }
            return true;
        });
    }

    // ---------- CAMP: แถบด้านบน + หรี่จอ ----------

    private static void buildCamp(final Context app) {
        float d = app.getResources().getDisplayMetrics().density;
        LinearLayout bar = new LinearLayout(app);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(px(d, 18), px(d, 8), px(d, 10), px(d, 8));
        bar.setBackground(round(CARD, 26 * d, ACCENT));

        sInfo = label(app, "", 18, MUTED, false);
        bar.addView(sInfo);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(px(d, 64), px(d, 64));
        gap.leftMargin = px(d, 14);
        bar.addView(roundBtn(app, "−", v -> ClimateKeeper.nudgeAsync(app, -0.5f)), gap);
        sTemp = label(app, "–", 30, CREAM, true);
        sTemp.setGravity(Gravity.CENTER);
        bar.addView(sTemp, new LinearLayout.LayoutParams(px(d, 100), -2));
        bar.addView(roundBtn(app, "+", v -> ClimateKeeper.nudgeAsync(app, 0.5f)), new LinearLayout.LayoutParams(px(d, 64), px(d, 64)));
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(px(d, 64), px(d, 64));
        g2.leftMargin = px(d, 10);
        bar.addView(roundBtn(app, "☀", v -> toggleBright()), g2);
        sStop = label(app, "หยุด (กดค้าง)", 18, CREAM, true);
        sStop.setGravity(Gravity.CENTER);
        sStop.setPadding(px(d, 18), 0, px(d, 18), 0);
        sStop.setBackground(round(0xFF2A2B2E, 20 * d, 0));
        holdToStop(app, sStop);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, px(d, 64));
        sl.leftMargin = px(d, 10);
        bar.addView(sStop, sl);

        sView = bar;
        sLp = new WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT);
        sLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        sLp.y = px(d, 12);
        sLp.screenBrightness = CAMP_DIM;
    }

    /** แคมป์: สลับ หรี่ ↔ สว่างตามระบบ (สว่างค้าง 60 วิแล้วหรี่กลับ) */
    private static void toggleBright() {
        if (sView == null || sMode != ClimateKeeper.MODE_CAMP) return;
        sBright = !sBright;
        applyBright();
        MAIN.removeCallbacks(REDIM);
        if (sBright) MAIN.postDelayed(REDIM, 60000);
    }

    private static final Runnable REDIM = () -> { if (sBright) { sBright = false; applyBright(); } };

    private static void applyBright() {
        if (sView == null) return;
        sLp.screenBrightness = sBright ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : CAMP_DIM;
        try { ((WindowManager) sApp.getSystemService(Context.WINDOW_SERVICE)).updateViewLayout(sView, sLp); } catch (Throwable ignored) {}
    }

    // ---------- ชิ้นส่วน ----------

    private static TextView label(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private static TextView roundBtn(Context c, String s, View.OnClickListener l) {
        TextView b = label(c, s, 34, CREAM, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(round(0xFF2A2B2E, 999, 0));
        b.setClickable(true);
        b.setOnClickListener(l);
        return b;
    }

    private static GradientDrawable round(int color, float r, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(r);
        if (stroke != 0) g.setStroke(2, stroke);
        return g;
    }

    private static LinearLayout.LayoutParams lp(int w, int h, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h);
        l.topMargin = top;
        return l;
    }

    private static int px(float density, float dp) { return (int) (dp * density + 0.5f); }
}
