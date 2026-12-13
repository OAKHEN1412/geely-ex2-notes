package com.oakhen.ex2dev;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * หน้าชาร์จในการ์ดรถ (วาด Canvas ครั้งเดียวต่อการเปลี่ยนค่า) · ขนาดแนะนำ 640 x 420 dp (wrap = 640x420dp)
 *
 * การใช้งาน (หัวหน้า): ทุก ~1 วิ บน UI thread เรียก {@link #update()} (ไม่บล็อก — ส่งงานอ่าน Vhal ไป Vhal.thread() เอง)
 * แล้วใช้ {@link #isCharging()} (อ่านค่า cache ไม่บล็อก) ตัดสินใจสลับการ์ดรถ <-> หน้าชาร์จ
 * ถ้า poll() ของหน้าหลักอ่าน soc/gear อยู่แล้ว ใช้ {@link #feed(Context, Double, Integer)} แทนเพื่อไม่อ่านซ้ำ (เรียกเธรดไหนก็ได้ ไม่ใช่ binder)
 *
 * ค่ามาจาก:
 *  - SOC %      : TripLog.socPct (Vhal 0x2140a6ed, int 0.1%)
 *  - เกียร์      : Vhal 0x11400401 (P = ชาร์จได้) 
 *  - kW สด      : ประเมินจากอัตรา SOC เพิ่ม × ความจุ (TripLog.capacity) เฉลี่ย 4 นาที — ยังไม่มี property กำลังชาร์จที่ยืนยันบนรถ
 *  - "กำลังชาร์จ": อนุมานจากแบตเพิ่ม ≥ 0.3% ขณะจอด P (property เสียบสาย 0x1120030b / VEH_CHARGE_STS 0x2140a144 ยังไม่รู้ความหมายค่า → ไม่ใช้ตัดสิน)
 *  - ค่าไฟ      : kWh เข้า × TripLog.price (ราคา ฿/kWh ตัวเดียวกับหน้าบันทึกทริป/พลังงาน)
 */
final class ChargePanel extends View {
    private static final ChargeMath.Tracker TRACKER = new ChargeMath.Tracker();
    private static volatile boolean sCharging;
    private static volatile boolean sPosted;

    /** ป้อนค่าที่อ่านมาแล้ว (soc % / gear int ของรถ) · เธรดไหนก็ได้ */
    static void feed(Context c, Double soc, Integer gear) {
        double cap = TripLog.capacity(c);
        synchronized (TRACKER) { TRACKER.feed(System.currentTimeMillis(), soc, gear, null, cap); sCharging = TRACKER.charging; }
    }

    /** อ่าน Vhal แล้ว feed — บล็อก (binder) ต้องเรียกบน Vhal.thread() เท่านั้น */
    static void sample(Context c) {
        Context app = c.getApplicationContext();
        feed(app, TripLog.socPct(app), Vhal.getInt(app, TripLog.GEAR, TripLog.GLOBAL));
    }

    /** ส่งงานอ่านไป Vhal thread (ไม่บล็อก เรียกบน main ได้) · ไม่ซ้อนคิว */
    static void poll(final Context c) {
        if (sPosted) return;
        sPosted = true;
        final Context app = c.getApplicationContext();
        Vhal.thread().post(new Runnable() { public void run() {
            try { sample(app); } catch (Throwable ignored) {} finally { sPosted = false; }
        } });
    }

    /** กำลังชาร์จอยู่ไหม (ค่า cache จาก sample/feed ล่าสุด ไม่บล็อก) */
    static boolean isCharging() { return sCharging; }

    // ---------- วาด ----------
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float d;
    private double soc = -1, kw = Double.NaN, kwh, baht;
    private boolean charging;
    private String sKw = "--", sSoc = "--", e80 = "--", e100 = "--", sKwh = "0.0", sBaht = "0";

    ChargePanel(Context c) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
    }

    /** เรียกบน UI thread ทุก ~1 วิ: ขอข้อมูลใหม่ + รีเฟรชภาพเมื่อค่าเปลี่ยนเท่านั้น */
    /** snapshot {soc, kw} สำหรับเกาะสด (soc=-1 / kw=NaN = ยังไม่รู้) */
    static double[] snapshot() {
        synchronized (TRACKER) { return new double[]{TRACKER.soc, TRACKER.kw}; }
    }

    void update() {
        Context c = getContext();
        poll(c);
        double cap = TripLog.capacity(c), price = TripLog.price(c);
        double nSoc, nKw, nKwh; boolean ch;
        synchronized (TRACKER) {
            ch = TRACKER.charging; nSoc = TRACKER.soc; nKw = TRACKER.kw;
            nKwh = ch ? ChargeMath.energyIn(TRACKER.startSoc, TRACKER.soc, cap) : 0;
        }
        String a = ChargeMath.formatKw(nKw), b = nSoc < 0 ? "--" : String.valueOf(Math.round(nSoc));
        String c80 = nSoc < 0 ? "--" : ChargeMath.formatEta(ChargeMath.etaMinutes(nSoc, 80, nKw, cap));
        String c100 = nSoc < 0 ? "--" : ChargeMath.formatEta(ChargeMath.etaMinutes(nSoc, 100, nKw, cap));
        String k = String.format(java.util.Locale.US, "%.1f", nKwh);
        String t = String.format(java.util.Locale.US, "%.0f", ChargeMath.cost(nKwh, price));
        if (ch == charging && Math.abs(nSoc - soc) < 0.05 && a.equals(sKw) && b.equals(sSoc) && c80.equals(e80) && c100.equals(e100) && k.equals(sKwh) && t.equals(sBaht)) return;
        charging = ch; soc = nSoc; kw = nKw; sKw = a; sSoc = b; e80 = c80; e100 = c100; sKwh = k; sBaht = t;
        invalidate();
    }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(resolveSize((int) (640 * d), w), resolveSize((int) (420 * d), h));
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
        text(c, charging ? "กำลังชาร์จ" : "เสียบสายชาร์จ", pad, 52 * d, 20, charging ? OakUi.OK : OakUi.TXT2, false, Paint.Align.LEFT);
        // kW ใหญ่
        text(c, sKw, pad, 160 * d, 88, OakUi.TXT, true, Paint.Align.LEFT);
        float kwW = p.measureText(sKw);
        text(c, "kW", pad + kwW + 10 * d, 160 * d, 28, OakUi.TXT2, false, Paint.Align.LEFT);
        text(c, sSoc, w - pad - 36 * d, 160 * d, 88, OakUi.TXT, true, Paint.Align.RIGHT);
        text(c, "%", w - pad, 160 * d, 28, OakUi.TXT2, false, Paint.Align.RIGHT);
        // แถบ SOC
        float by = 190 * d, bh = 14 * d;
        p.setColor(OakUi.FILL); r.set(pad, by, w - pad, by + bh); c.drawRoundRect(r, bh / 2, bh / 2, p);
        if (soc > 0) { p.setColor(OakUi.ACC); r.set(pad, by, pad + (w - 2 * pad) * (float) Math.min(1, soc / 100), by + bh); c.drawRoundRect(r, bh / 2, bh / 2, p); }
        // เวลาถึง 80% / 100%
        float cw = (w - 2 * pad - 16 * d) / 2, top = 232 * d, ch = 76 * d;
        cell(c, pad, top, cw, ch, "ถึง 80%", e80);
        cell(c, pad + cw + 16 * d, top, cw, ch, "ถึง 100%", e100);
        cell(c, pad, top + ch + 16 * d, cw, ch, "พลังงานเข้า (kWh)", sKwh);
        cell(c, pad + cw + 16 * d, top + ch + 16 * d, cw, ch, "ค่าไฟรอบนี้ (บาท)", sBaht);
    }

    private void cell(Canvas c, float x, float y, float w, float h, String label, String val) {
        p.setColor(OakUi.FILL); r.set(x, y, x + w, y + h); c.drawRoundRect(r, 20 * d, 20 * d, p);
        text(c, label, x + 20 * d, y + 28 * d, 16, OakUi.TXT2, false, Paint.Align.LEFT);
        text(c, val, x + 20 * d, y + 62 * d, 28, OakUi.TXT, true, Paint.Align.LEFT);
    }
}
