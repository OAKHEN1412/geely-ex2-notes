package com.oakhen.ex2dev;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * View โปร่งใสวางทับภาพรถ (มุมบน หัวรถชี้ขวา เหมือน TeslaHomeActivity.CarView) แสดงสถานะจาก VehicleStatus
 * พิกัดทั้งหมดเป็นสัดส่วน 0..1 ของ view (ค่าคงที่ด้านล่าง ปรับตามภาพรถได้) · วาดเมื่อ snapshot เปลี่ยนเท่านั้น ไม่มี animation
 * ทุกอย่าง unknown = ไม่วาดอะไรเลย · ด้านซ้ายของรถ (ในภาพ) = ด้านบนของจอ
 *
 * ใช้: addView(new CarStatusView(ctx), MATCH_PARENT) ทับภาพรถ · เรียก VehicleStatus.refresh(ctx) จาก timer ≥3 วิ แล้วเรียก update()
 */
final class CarStatusView extends View {
    private static final int OK = 0xFF30D158, WARN = 0xFFFFB020, BAD = 0xFFFF453A, INFO = 0xFF64B5F6;

    // ตำแหน่งล้อ (x,y) ตามลำดับ FL FR RL RR · label วางนอกตัวรถ (บน/ล่าง)
    static final float[][] WHEEL = {{0.68f, 0.21f}, {0.68f, 0.79f}, {0.31f, 0.21f}, {0.31f, 0.79f}};
    // ประตู: [x กลางประตู, y ขอบตัวถัง, ครึ่งความยาวตามแนวตัวรถ] ตามลำดับ FL FR RL RR
    static final float[][] DOOR = {{0.52f, 0.30f, 0.07f}, {0.52f, 0.70f, 0.07f}, {0.41f, 0.30f, 0.06f}, {0.41f, 0.70f, 0.06f}};
    // ท้ายรถ (ซ้ายของภาพ) และฝากระโปรง (ขวาของภาพ): [x, y กลาง, ครึ่งความสูง]
    static final float[] TRUNK = {0.185f, 0.50f, 0.09f}, HOOD = {0.835f, 0.50f, 0.09f};
    // หน้าต่าง: [x กลาง, y, ครึ่งความยาว] FL FR RL RR (อยู่ในตัวรถเยื้องเข้ามาจากประตู)
    static final float[][] WIN = {{0.52f, 0.355f, 0.055f}, {0.52f, 0.645f, 0.055f}, {0.41f, 0.355f, 0.045f}, {0.41f, 0.645f, 0.045f}};

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float dp;
    private VehicleStatus.Snapshot snap = VehicleStatus.Snapshot.empty();

    CarStatusView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
    }

    /** ดึง VehicleStatus.get() · วาดใหม่เฉพาะเมื่อต่างจากที่แสดงอยู่ (เรียกจาก main thread) */
    void update() {
        VehicleStatus.Snapshot s = VehicleStatus.get();
        if (s.equals(snap)) return;
        snap = s;
        invalidate();
    }

    private static int color(int level) {
        switch (level) {
            case VehicleStatus.LV_BAD: return BAD;
            case VehicleStatus.LV_WARN: return WARN;
            case VehicleStatus.LV_INFO: return INFO;
            default: return OK;
        }
    }

    @Override protected void onDraw(Canvas c) {
        VehicleStatus.Snapshot s = snap;
        if (!s.anyKnown()) return;
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        // หน้าต่างเปิด (ฟ้า) — ขีดบางในตัวรถ
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(4 * dp);
        for (int i = 0; i < VehicleStatus.WINDOWS; i++) {
            int lv = s.windowLevel(i);
            if (lv == VehicleStatus.LV_NONE) continue;
            p.setColor(color(lv));
            c.drawLine((WIN[i][0] - WIN[i][2]) * w, WIN[i][1] * h, (WIN[i][0] + WIN[i][2]) * w, WIN[i][1] * h, p);
        }
        // ประตู/ท้าย/ฝากระโปรงที่เปิด — ขีดหนาตามขอบตัวถัง
        p.setStrokeWidth(6 * dp);
        for (int i = 0; i < 4; i++) {
            int lv = s.doorLevel(i);
            if (lv == VehicleStatus.LV_NONE) continue;
            p.setColor(color(lv));
            c.drawLine((DOOR[i][0] - DOOR[i][2]) * w, DOOR[i][1] * h, (DOOR[i][0] + DOOR[i][2]) * w, DOOR[i][1] * h, p);
        }
        edge(c, w, h, TRUNK, s.doorLevel(VehicleStatus.D_TRUNK));
        edge(c, w, h, HOOD, s.doorLevel(VehicleStatus.D_HOOD));
        // ยาง: จุดสีที่ล้อ + ป้ายแรงดัน (bar) นอกตัวรถ
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setFakeBoldText(true);
        p.setTextSize(15 * dp);
        for (int i = 0; i < VehicleStatus.TIRES; i++) {
            String t = s.tireBarText(i);
            if (t == null) continue;
            int lv = s.tireLevel(i);
            int col = color(lv);
            float x = WHEEL[i][0] * w, y = WHEEL[i][1] * h;
            boolean top = WHEEL[i][1] < 0.5f;
            float tw = p.measureText(t) + 14 * dp, th = 22 * dp;
            float cy = top ? y - 20 * dp : y + 20 * dp;   // ป้ายอยู่ถัดออกจากล้อ
            r.set(x - tw / 2f, cy - th / 2f, x + tw / 2f, cy + th / 2f);
            p.setColor(0xCC101113);
            c.drawRoundRect(r, th / 2f, th / 2f, p);
            p.setColor(col);
            c.drawCircle(x, y, 4 * dp, p);
            p.setColor(lv == VehicleStatus.LV_OK ? 0xFFFFFFFF : col);
            c.drawText(t, x, cy + 5.5f * dp, p);
        }
        p.setFakeBoldText(false);
    }

    private void edge(Canvas c, float w, float h, float[] e, int lv) {
        if (lv == VehicleStatus.LV_NONE) return;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(6 * dp);
        p.setColor(color(lv));
        c.drawLine(e[0] * w, (e[1] - e[2]) * h, e[0] * w, (e[1] + e[2]) * h, p);
    }
}
