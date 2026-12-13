package com.oakhen.ex2dev;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * หน้าทดสอบเรดาร์จอดรถ (เต็มจอ ในแอปเท่านั้น — ไม่ใช่ overlay · ไม่แตะกล้อง/AVM)
 *  - ปิดตัวเองทันทีเมื่อเกียร์ R เพื่อให้กล้องถอยของรถขึ้นตามปกติ · อ่านเกียร์ไม่ได้ > 1.5 วิ = ปิดด้วย (fail-closed)
 *  - เธรดเฝ้าเกียร์ 250 ms (แพทเทิร์นเดียวกับ SplitCurtain) · UI อัปเดตทุก 150 ms เฉพาะตอนมองเห็น (onStart..onStop)
 *  - แตะที่ไหนก็ได้ / Back = ปิด
 */
public class ParkRadarActivity extends Activity {
    private static final long WATCH_MS = 250, GEAR_STALE_MS = 1500, UI_MS = 150;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ParkRadarView radar;
    private TextView status;
    private volatile boolean watching;
    private volatile int gen;
    private boolean held;
    private volatile long lastGearOk;

    private final Runnable tick = new Runnable() {
        public void run() {
            ParkRadar.Snap s = ParkRadar.latest();
            if (s != null) {
                radar.setData(s.frontLevel, s.rearLevel, s.nearestFront, s.nearestRear);
                status.setText(s.polled ? "" : "เรดาร์พักอยู่ (ขับเร็วกว่า 10 กม./ชม.)");
            }
            ui.postDelayed(this, UI_MS);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final Context c = this;
        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(OakUi.BG);
        radar = new ParkRadarView(c);
        root.addView(radar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView title = OakUi.text(c, "Park Assist", 22, OakUi.TXT2, OakUi.medium());
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tp.setMargins(OakUi.dp(c, 24), OakUi.dp(c, 16), 0, 0);
        root.addView(title, tp);
        status = OakUi.text(c, "", 20, OakUi.TXT2, OakUi.regular());
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        sp.setMargins(0, OakUi.dp(c, 16), OakUi.dp(c, 24), 0);
        root.addView(status, sp);
        root.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); } });
        setContentView(root);
        hideNav();
    }

    @Override protected void onStart() {
        super.onStart();
        ParkRadar.acquire(this);
        held = true;
        startGearWatch();
        ui.post(tick);
    }

    @Override protected void onStop() {
        super.onStop();
        watching = false;
        ui.removeCallbacks(tick);
        if (held) { held = false; ParkRadar.release(); }
    }

    /** เธรดเฝ้าเกียร์: R = ปิดทันที · อ่านไม่ได้นานเกิน GEAR_STALE_MS = ปิด */
    private void startGearWatch() {
        if (watching) return;
        watching = true;
        final int my = ++gen;
        lastGearOk = SystemClock.elapsedRealtime();
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                while (watching && gen == my) {
                    Integer g = null;
                    try { g = ReverseWatch.readGear(app); } catch (Throwable ignored) {}
                    long now = SystemClock.elapsedRealtime();
                    if (g != null) lastGearOk = now;
                    if (ParkRadarMath.mustClose(g) || now - lastGearOk > GEAR_STALE_MS) {
                        watching = false;
                        ui.postAtFrontOfQueue(new Runnable() { public void run() { finish(); } });
                        return;
                    }
                    SystemClock.sleep(WATCH_MS);
                }
            }
        }, "ex2-parkradar-gear").start();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideNav();
    }

    private void hideNav() {
        try {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } catch (Throwable ignored) {}
    }
}
