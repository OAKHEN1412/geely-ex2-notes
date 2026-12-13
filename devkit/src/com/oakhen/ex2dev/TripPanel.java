package com.oakhen.ex2dev;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * สรุปทริปวันนี้ + กราฟแท่งพลังงาน 7 วัน (วาด Canvas ครั้งเดียวต่อ set) · ขนาดแนะนำ 640 x 330 dp (wrap = 640x330dp)
 * การใช้งาน: {@link #load(Context)} บน background thread (อ่านไฟล์ trips.csv) → {@link #set(TripSummary.Result)} บน UI thread
 * ควรโหลดซ้ำเมื่อหน้าแสดง/ทุก ~1 นาที (ทริปเก็บลงไฟล์ตอนจบทริปเท่านั้น) — ไม่ต้อง poll ถี่
 */
final class TripPanel extends View {
    /** อ่าน trips.csv + ราคา/ความจุ → สรุป · เรียกนอก UI thread (อ่านไฟล์) · ไม่ throw */
    static TripSummary.Result load(Context c) {
        try {
            double cap = TripLog.capacity(c), price = TripLog.price(c);
            List<TripSummary.Rec> recs = new ArrayList<TripSummary.Rec>();
            for (Object o : TripLog.readAll(c)) {
                if (!(o instanceof TripState.Trip)) continue;
                TripState.Trip t = (TripState.Trip) o;
                recs.add(new TripSummary.Rec(t.start, t.km, TripState.kwh(t, cap), t.cost));
            }
            return TripSummary.compute(recs, System.currentTimeMillis(), TimeZone.getDefault(), price);
        } catch (Throwable e) {
            return TripSummary.compute(null, System.currentTimeMillis(), TimeZone.getDefault(), 0);
        }
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float d;
    private TripSummary.Result res;

    TripPanel(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
    }

    /** UI thread · invalidate เฉพาะเมื่อค่าเปลี่ยน */
    void set(TripSummary.Result n) {
        if (n == null || n.same(res)) return;
        res = n;
        invalidate();
    }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(resolveSize((int) (640 * d), w), resolveSize((int) (330 * d), h));
    }

    private void text(Canvas c, String s, float x, float y, float sp, int color, boolean light, Paint.Align al) {
        p.setTextSize(sp * d); p.setColor(color); p.setTextAlign(al);
        p.setTypeface(light ? OakUi.light() : OakUi.regular());
        c.drawText(s, x, y, p);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), pad = 32 * d;
        p.setStyle(Paint.Style.FILL);
        p.setColor(OakUi.SURFACE); r.set(0, 0, w, h); c.drawRoundRect(r, 28 * d, 28 * d, p);
        TripSummary.Result x = res;
        if (x == null || !x.hasToday()) {
            text(c, "ยังไม่มีทริปวันนี้", w / 2, h * 0.30f, 22, OakUi.TXT2, false, Paint.Align.CENTER);
            if (x != null) bars(c, x, w, h, pad);
            return;
        }
        float cw = (w - 2 * pad) / 3;
        stat(c, pad, cw, TripSummary.fmtKm(x), "กม.วันนี้");
        stat(c, pad + cw, cw, TripSummary.fmtPer100(x), "kWh/100 กม.");
        stat(c, pad + 2 * cw, cw, TripSummary.fmtCost(x), "ค่าไฟ (บาท)");
        bars(c, x, w, h, pad);
    }

    private void stat(Canvas c, float x, float cw, String v, String label) {
        text(c, v, x, 84 * d, 44, OakUi.TXT, true, Paint.Align.LEFT);
        text(c, label, x, 112 * d, 16, OakUi.TXT2, false, Paint.Align.LEFT);
    }

    private void bars(Canvas c, TripSummary.Result x, float w, float h, float pad) {
        float top = 140 * d, base = h - 44 * d, slot = (w - 2 * pad) / 7, bw = slot * 0.5f;
        double max = 0.1;
        for (double v : x.dayKwh) if (v > max) max = v;
        for (int i = 0; i < 7; i++) {
            float cx = pad + slot * i + slot / 2;
            float bh = Math.max(x.dayKwh[i] > 0 ? 4 * d : 0, (float) (x.dayKwh[i] / max) * (base - top - 20 * d));
            p.setColor(i == 6 ? OakUi.ACC : OakUi.PRESS);
            r.set(cx - bw / 2, base - bh, cx + bw / 2, base);
            c.drawRoundRect(r, 6 * d, 6 * d, p);
            if (x.dayKwh[i] > 0) text(c, String.format(java.util.Locale.US, "%.1f", x.dayKwh[i]), cx, base - bh - 6 * d, 14, i == 6 ? OakUi.ACC_TXT : OakUi.TXT2, false, Paint.Align.CENTER);
            text(c, x.dayLabel[i], cx, base + 28 * d, 16, i == 6 ? OakUi.TXT : OakUi.TXT2, false, Paint.Align.CENTER);
        }
    }
}
