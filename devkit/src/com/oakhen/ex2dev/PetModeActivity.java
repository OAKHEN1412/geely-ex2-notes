package com.oakhen.ex2dev;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.Locale;

/**
 * หน้าจอเต็มของโหมดสัตว์เลี้ยง (แบบ Tesla Dog Mode): พื้นดำ อุณหภูมิตัวใหญ่ ข้อความถึงคนเดินผ่าน แบต
 *  - แตะที่ไหนก็ได้ = ขอยืนยันปิด ("ปิดโหมดสัตว์เลี้ยง?" [ปิดโหมด] [ยกเลิก]) · ไม่ยืนยันใน 8 วิ กลับเป็นปกติ · Back = เหมือนแตะ
 *  - อัปเดตวินาทีละครั้ง (หยุดตอน onPause) · ไม่มี animation · ถ้าโหมดถูกปิดจากที่อื่น ปิดตัวเองใน ≤ 2 วิ
 */
public class PetModeActivity extends Activity {
    private static final long CONFIRM_MS = 8000;
    private static WeakReference<PetModeActivity> sCur;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView tvTemp, tvSub, tvBatt, tvTime;
    private View confirm;
    private boolean confirming;

    private final Runnable tick = new Runnable() {
        public void run() {
            if (!PetMode.isOn(PetModeActivity.this)) { finish(); return; }
            refresh();
            ui.postDelayed(this, 1000);
        }
    };
    private final Runnable hideConfirm = new Runnable() { public void run() { setConfirm(false); } };

    static void finishIfOpen() {
        PetModeActivity a = sCur == null ? null : sCur.get();
        if (a != null) a.finish();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sCur = new WeakReference<PetModeActivity>(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = PetMode.SCREEN_BRIGHTNESS;
        getWindow().setAttributes(lp);
        setContentView(build());
        hideNav();
    }

    private View build() {
        final Context c = this;
        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(OakUi.BG);
        root.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { setConfirm(true); } });

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(new DogView(c, OakUi.ACC_TXT), new LinearLayout.LayoutParams(OakUi.dp(c, 96), OakUi.dp(c, 96)));
        tvTemp = OakUi.text(c, "--°", 150, OakUi.TXT, OakUi.light());
        tvTemp.setGravity(Gravity.CENTER);
        col.addView(tvTemp, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView msg = OakUi.text(c, "สัตว์เลี้ยงของฉันปลอดภัยดี", 40, OakUi.TXT, OakUi.medium());
        msg.setGravity(Gravity.CENTER);
        col.addView(msg);
        tvSub = OakUi.text(c, "แอร์เปิดอยู่ เจ้าของจะกลับมาเร็ว ๆ นี้", 26, OakUi.TXT2, OakUi.regular());
        tvSub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = OakUi.dp(c, 8);
        col.addView(tvSub, sp);
        root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        tvBatt = OakUi.text(c, "แบต –", 28, OakUi.TXT2, OakUi.regular());
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        bp.topMargin = OakUi.dp(c, 24); bp.rightMargin = OakUi.dp(c, 32);
        root.addView(tvBatt, bp);
        tvTime = OakUi.text(c, "", 24, OakUi.TXT2, OakUi.regular());
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        tp.topMargin = OakUi.dp(c, 24); tp.leftMargin = OakUi.dp(c, 32);
        root.addView(tvTime, tp);

        // แถบยืนยัน (ซ่อนไว้) — อยู่เหนือแถบระบบรถ (SAFE_H)
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(OakUi.round(c, OakUi.SURFACE, OakUi.R_CARD));
        bar.setPadding(OakUi.dp(c, 32), OakUi.dp(c, 16), OakUi.dp(c, 32), OakUi.dp(c, 16));
        bar.setClickable(true);   // กันแตะทะลุ
        TextView q = OakUi.text(c, "ปิดโหมดสัตว์เลี้ยง?", 30, OakUi.TXT, OakUi.medium());
        bar.addView(q, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(button("ปิดโหมด", true, new View.OnClickListener() {
            public void onClick(View v) { PetMode.stop(PetModeActivity.this); finish(); }
        }));
        View gap = new View(c);
        bar.addView(gap, new LinearLayout.LayoutParams(OakUi.dp(c, 16), 1));
        bar.addView(button("ยกเลิก", false, new View.OnClickListener() { public void onClick(View v) { setConfirm(false); } }));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        cp.leftMargin = OakUi.dp(c, 64); cp.rightMargin = OakUi.dp(c, 64); cp.bottomMargin = OakUi.dp(c, 160);
        bar.setVisibility(View.GONE);
        confirm = bar;
        root.addView(bar, cp);
        return root;
    }

    private TextView button(String label, boolean primary, View.OnClickListener l) {
        TextView t = OakUi.text(this, label, 26, primary ? OakUi.ON_ACC : OakUi.TXT, OakUi.medium());
        t.setGravity(Gravity.CENTER);
        t.setMinWidth(OakUi.dp(this, 160));
        t.setMinHeight(OakUi.dp(this, OakUi.BTN_H));
        t.setBackground(primary ? OakUi.primary(this, OakUi.R_BTN) : OakUi.button(this, OakUi.R_BTN));
        t.setClickable(true);
        t.setOnClickListener(l);
        return t;
    }

    private void setConfirm(boolean on) {
        confirming = on;
        confirm.setVisibility(on ? View.VISIBLE : View.GONE);
        ui.removeCallbacks(hideConfirm);
        if (on) ui.postDelayed(hideConfirm, CONFIRM_MS);
    }

    private void refresh() {
        tvTemp.setText(String.format(Locale.US, "%s°", ClimateKeeper.fmtT(Math.round(PetMode.displayTemp() * 10f) / 10f)));
        Boolean ac = ClimateKeeper.ac();
        tvSub.setText(Boolean.FALSE.equals(ac) ? "แอร์ดับชั่วครู่ ระบบกำลังเปิดให้ใหม่" : "แอร์เปิดอยู่ เจ้าของจะกลับมาเร็ว ๆ นี้");
        tvSub.setTextColor(Boolean.FALSE.equals(ac) ? OakUi.WARN : OakUi.TXT2);
        Double soc = ClimateKeeper.soc();
        tvBatt.setText(soc == null ? "แบต –" : String.format(Locale.US, "แบต %.0f%%", soc));
        tvBatt.setTextColor(soc != null && soc < PetAlerts.LOW_SOC ? OakUi.BAD_TXT : OakUi.TXT2);
        long min = Math.max(0, (System.currentTimeMillis() - ClimateKeeper.startAt()) / 60000);
        tvTime.setText("จอดมา " + Notify.dur(min));
    }

    /** Back = เหมือนแตะ (ขอยืนยัน) ไม่ออกตรง ๆ */
    @Override public void onBackPressed() { setConfirm(true); }

    @Override protected void onResume() {
        super.onResume();
        hideNav();
        ui.removeCallbacks(tick);
        tick.run();
    }

    @Override protected void onPause() {
        ui.removeCallbacks(tick);
        ui.removeCallbacks(hideConfirm);
        super.onPause();
    }

    @Override protected void onNewIntent(android.content.Intent i) { super.onNewIntent(i); hideNav(); }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (sCur != null && sCur.get() == this) sCur = null;
        super.onDestroy();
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

    /** ไอคอนสุนัข (นั่งมองด้านข้าง) วาดเส้นด้วย Path ในกรอบ 100x100 */
    static final class DogView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path head = new Path(), ear = new Path(), body = new Path();

        DogView(Context c, int color) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setColor(color);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onDraw(Canvas cv) {
            float s = Math.min(getWidth(), getHeight()) / 100f;
            if (s <= 0) return;
            p.setStrokeWidth(5f * s);
            head.reset(); ear.reset(); body.reset();
            // หัว + จมูกยื่น (หันขวา)
            head.moveTo(30 * s, 40 * s);
            head.cubicTo(32 * s, 22 * s, 52 * s, 16 * s, 64 * s, 28 * s);
            head.lineTo(88 * s, 40 * s);
            head.cubicTo(92 * s, 44 * s, 90 * s, 52 * s, 84 * s, 52 * s);
            head.lineTo(66 * s, 54 * s);
            head.cubicTo(60 * s, 70 * s, 40 * s, 70 * s, 34 * s, 56 * s);
            head.cubicTo(30 * s, 50 * s, 29 * s, 45 * s, 30 * s, 40 * s);
            // หูตก
            ear.moveTo(40 * s, 26 * s);
            ear.cubicTo(24 * s, 24 * s, 16 * s, 44 * s, 22 * s, 62 * s);
            ear.cubicTo(30 * s, 62 * s, 38 * s, 50 * s, 40 * s, 38 * s);
            // คอ/ตัว
            body.moveTo(40 * s, 68 * s);
            body.cubicTo(34 * s, 80 * s, 30 * s, 88 * s, 28 * s, 94 * s);
            body.moveTo(60 * s, 68 * s);
            body.cubicTo(66 * s, 80 * s, 70 * s, 88 * s, 72 * s, 94 * s);
            cv.drawPath(head, p); cv.drawPath(ear, p); cv.drawPath(body, p);
            p.setStyle(Paint.Style.FILL);
            cv.drawCircle(62 * s, 36 * s, 3 * s, p);    // ตา
            cv.drawCircle(88 * s, 42 * s, 3.2f * s, p); // จมูก
            p.setStyle(Paint.Style.STROKE);
        }
    }
}
