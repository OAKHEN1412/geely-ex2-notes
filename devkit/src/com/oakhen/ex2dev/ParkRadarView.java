package com.oakhen.ex2dev;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * รูปรถมองจากด้านบน (หัวรถชี้ขึ้น) + แถบโซนสีโค้ง 4 ช่องหน้า / 4 ช่องหลัง ช่องละ 3 แถบ (นอก = เหลือง · กลาง = ส้ม · ใน = แดง)
 * ระดับ L ติดแถบที่ 1..L นับจากนอก · ระดับ 0 = เทา · ตัวเลข cm ที่ใกล้สุดอยู่ปลายแถบหน้า/หลัง
 * วาดด้วย drawArc/drawPath ไม่กี่สิบคำสั่ง ไม่มีลูปต่อพิกเซล (JIT ปิด) · ไม่มี animation ในตัว — เรียก setData() เมื่อค่าเปลี่ยน
 */
final class ParkRadarView extends View {
    static final int COL_OFF = 0xFF2A2C31, COL_Y = 0xFFFFD60A, COL_O = 0xFFFF9F0A, COL_R = 0xFFFF453A;
    static final int[] BAND_COL = {COL_Y, COL_O, COL_R};     // นอก -> ใน
    // เรขาคณิต (สัดส่วนของความสูง h) — mock บน PC ใช้ค่าชุดเดียวกัน
    static final float CAR_H = 0.42f, CAR_W_PER_H = 0.46f, STEP = 0.045f, GAP = 0.025f, STROKE = 0.032f, GAP_DEG = 4f;
    static final float FRONT_FROM = 205f, FRONT_TO = 335f, REAR_FROM = 25f, REAR_TO = 155f;   // องศา Android (0 = ขวา, ตามเข็ม, 270 = ขึ้น)

    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG), body = new Paint(Paint.ANTI_ALIAS_FLAG),
            glass = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG), txt = new Paint(Paint.ANTI_ALIAS_FLAG),
            unit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF(), tmp = new RectF();
    private final Path bodyPath = new Path(), glassF = new Path(), glassR = new Path();
    private int[] fLv = new int[4], rLv = new int[4];
    private int nearF = -1, nearR = -1;
    private float cx, cy, carH, carW, step, strokeW, ryF, ryR, wheelW, wheelH;

    ParkRadarView(Context c) {
        super(c);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeCap(Paint.Cap.BUTT);
        body.setStyle(Paint.Style.FILL); body.setColor(0xFF3A3F4A);
        glass.setStyle(Paint.Style.FILL); glass.setColor(0xFF14161A);
        edge.setStyle(Paint.Style.STROKE); edge.setColor(0xFF5A6070);
        txt.setColor(OakUi.TXT); txt.setTextAlign(Paint.Align.CENTER); txt.setTypeface(Typeface.DEFAULT_BOLD);
        unit.setColor(OakUi.TXT2); unit.setTextAlign(Paint.Align.CENTER);
    }

    /** ระดับ 0..3 ต่อช่อง (ซ้าย -> ขวา) + ระยะใกล้สุด cm (-1 = ไม่มี) · เรียกบน UI thread */
    void setData(int[] frontLevel, int[] rearLevel, int nearestFront, int nearestRear) {
        boolean same = nearestFront == nearF && nearestRear == nearR;
        for (int i = 0; i < 4 && same; i++) same = lv(frontLevel, i) == fLv[i] && lv(rearLevel, i) == rLv[i];
        if (same) return;
        for (int i = 0; i < 4; i++) { fLv[i] = lv(frontLevel, i); rLv[i] = lv(rearLevel, i); }
        nearF = nearestFront; nearR = nearestRear;
        invalidate();
    }

    private static int lv(int[] a, int i) { return a == null || i >= a.length ? 0 : Math.max(0, Math.min(3, a[i])); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        cx = w / 2f; cy = h / 2f;
        carH = h * CAR_H; carW = carH * CAR_W_PER_H;
        step = h * STEP; strokeW = h * STROKE;
        float top = cy - carH / 2, bot = cy + carH / 2;
        ryF = carH * 0.22f;                      // รัศมีแนวตั้งของวงในแถบหน้า (วงรีจุดศูนย์กลางอยู่ที่ top + ryF → ผ่านปลายจมูกพอดี)
        ryR = carH * 0.22f;
        wheelW = carW * 0.16f; wheelH = carH * 0.20f;
        edge.setStrokeWidth(Math.max(1.5f, h * 0.003f));
        float r = carW * 0.34f;
        bodyPath.reset();
        // ตัวถัง: สี่เหลี่ยมมุมมน หัว-ท้ายโค้งกว่า
        tmp.set(cx - carW / 2, top, cx + carW / 2, bot);
        bodyPath.addRoundRect(tmp, new float[]{r, r * 1.1f, r, r * 1.1f, r * 0.8f, r * 0.8f, r * 0.8f, r * 0.8f}, Path.Direction.CW);
        // กระจกหน้า/หลัง (สี่เหลี่ยมคางหมู)
        float gw = carW * 0.38f, gwn = carW * 0.30f;
        glassF.reset();
        glassF.moveTo(cx - gwn, top + carH * 0.22f); glassF.lineTo(cx + gwn, top + carH * 0.22f);
        glassF.lineTo(cx + gw, top + carH * 0.36f); glassF.lineTo(cx - gw, top + carH * 0.36f); glassF.close();
        glassR.reset();
        glassR.moveTo(cx - gw, bot - carH * 0.30f); glassR.lineTo(cx + gw, bot - carH * 0.30f);
        glassR.lineTo(cx + gwn, bot - carH * 0.18f); glassR.lineTo(cx - gwn, bot - carH * 0.18f); glassR.close();
        txt.setTextSize(h * 0.085f);
        unit.setTextSize(h * 0.03f);
    }

    @Override protected void onDraw(Canvas cv) {
        float top = cy - carH / 2, bot = cy + carH / 2;
        // วงรีศูนย์กลาง: หน้า (cx, top + ryF) · หลัง (cx, bot - ryR) · รัศมีแนวนอนเริ่มจากครึ่งความกว้างรถ + GAP
        float h = getHeight(), gap = h * GAP;
        drawSide(cv, true, top + ryF, ryF + gap, carW / 2 + gap, fLv, FRONT_FROM, FRONT_TO);
        drawSide(cv, false, bot - ryR, ryR + gap, carW / 2 + gap, rLv, REAR_FROM, REAR_TO);
        // ล้อ
        float wx = carW / 2 - wheelW * 0.15f;
        for (int s = -1; s <= 1; s += 2) {
            for (int e = 0; e < 2; e++) {
                float yy = e == 0 ? top + carH * 0.20f : bot - carH * 0.20f;
                tmp.set(cx + s * wx - wheelW / 2, yy - wheelH / 2, cx + s * wx + wheelW / 2, yy + wheelH / 2);
                cv.drawRoundRect(tmp, wheelW * 0.3f, wheelW * 0.3f, glass);
            }
        }
        cv.drawPath(bodyPath, body);
        cv.drawPath(bodyPath, edge);
        cv.drawPath(glassF, glass);
        cv.drawPath(glassR, glass);
        // ตัวเลข
        float outerRy = ryF + gap + 3 * step;
        drawNear(cv, nearF, top + ryF - outerRy - h * 0.045f);
        drawNear(cv, nearR, bot - ryR + outerRy + h * 0.045f + txt.getTextSize() * 0.75f);
    }

    /** front = หน้า (ชี้ขึ้น) / หลัง · ry0/rx0 = รัศมีวงในสุด (ขอบนอกของช่องว่างจากตัวถัง) */
    private void drawSide(Canvas cv, boolean front, float ccy, float ry0, float rx0, int[] lv, float from, float to) {
        float sweep = ((to - from) - 3 * GAP_DEG) / 4f;
        arc.setStrokeWidth(strokeW);
        for (int i = 0; i < 4; i++) {
            float start = front ? from + i * (sweep + GAP_DEG) : to - (i + 1) * sweep - i * GAP_DEG;
            for (int b = 0; b < 3; b++) {                       // b = 0 แถบใน ... แต่ระดับนับจากนอก
                int k = 2 - b;                                   // k = ลำดับจากนอก (0 = นอกสุด)
                float off = step * b + strokeW / 2;
                oval.set(cx - rx0 - off, ccy - ry0 - off, cx + rx0 + off, ccy + ry0 + off);
                // แถบลำดับ k จากนอก ติดเมื่อระดับ > k ; แถบนอก (k=0) = เหลือง, k=1 ส้ม, k=2 แดง
                arc.setColor(lv[i] > k ? BAND_COL[k] : COL_OFF);
                cv.drawArc(oval, start, sweep, false, arc);
            }
        }
    }

    private void drawNear(Canvas cv, int cm, float baseline) {
        String s = cm < 0 ? "--" : String.valueOf(cm);
        txt.setColor(cm < 0 ? OakUi.TXT3 : OakUi.TXT);
        cv.drawText(s, cx, baseline, txt);
        if (cm >= 0) cv.drawText("cm", cx + txt.measureText(s) / 2 + unit.getTextSize() * 1.2f, baseline, unit);
    }
}
