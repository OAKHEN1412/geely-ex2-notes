package com.oakhen.ex2dev;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * แถบเลือกโหมดขับแนวตั้ง 3 ขั้น (SPORT บน / COMFORT กลาง / ECO ล่าง) ในแผงเมนู ☰ · สไตล์ OakUi
 *  กดค้างแล้วลาก = ไฮไลต์ขั้นที่นิ้วอยู่ · ปล่อย = onCommit(ขั้น) · แตะเฉย ๆ ไม่เปลี่ยน (logic ใน DriveSlider — pure + เทสแล้ว)
 *  ขั้นปัจจุบันของรถ = กรอบ/พื้นอ่อนสีฟ้า · ไม่มี animation วนซ้ำ (วาดใหม่เฉพาะตอนนิ้วขยับ/ค่าเปลี่ยน)
 */
final class DriveBar extends View {
    interface Commit { void onCommit(int step); }

    private final DriveSlider g = new DriveSlider();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), tx = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float rad, inset;
    private int current = -1, hot = -1;
    private Commit commit;

    DriveBar(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        rad = OakUi.R_BTN * d * 0.8f; inset = 4 * d;
        line.setStyle(Paint.Style.STROKE); line.setStrokeWidth(Math.max(1.5f, 2 * d)); line.setColor(OakUi.ACC_TXT);
        tx.setTextAlign(Paint.Align.CENTER); tx.setTypeface(OakUi.medium()); tx.setTextSize(13 * d);
        setContentDescription("โหมดขับ: ลากเลือก SPORT / COMFORT / ECO แล้วปล่อย");
    }

    void setCommit(Commit c) { commit = c; }

    /** ขั้นปัจจุบันของรถ (-1 = ไม่ทราบ) · main thread */
    void setCurrent(int step) { if (step != current) { current = step; invalidate(); } }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        fill.setColor(OakUi.FILL);
        r.set(0, 0, w, h); c.drawRoundRect(r, rad, rad, fill);
        float sh = h / DriveSlider.STEPS;
        for (int i = 0; i < DriveSlider.STEPS; i++) {
            boolean isHot = i == hot, isCur = i == current;
            r.set(inset, i * sh + inset, w - inset, (i + 1) * sh - inset);
            if (isHot) { fill.setColor(OakUi.ACC); c.drawRoundRect(r, rad - inset, rad - inset, fill); }
            else if (isCur) { fill.setColor(OakUi.ACC_SOFT); c.drawRoundRect(r, rad - inset, rad - inset, fill); c.drawRoundRect(r, rad - inset, rad - inset, line); }
            tx.setColor(isHot ? OakUi.ON_ACC : isCur ? OakUi.TXT : OakUi.TXT2);
            float cy = DriveSlider.centerY(i, h) - (tx.ascent() + tx.descent()) / 2f;
            c.drawText(DriveSlider.LABELS[i], w / 2f, cy, tx);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float h = getHeight();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                g.down(e.getY()); return true;
            case MotionEvent.ACTION_MOVE: {
                int s = g.move(e.getY(), h);
                if (s != hot) { hot = s; invalidate(); }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                int s = g.up(e.getY(), h, current);
                hot = -1; invalidate();
                if (s >= 0 && commit != null) commit.onCommit(s);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                g.cancel(); hot = -1; invalidate(); return true;
        }
        return false;
    }
}
