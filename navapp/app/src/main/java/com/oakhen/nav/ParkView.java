package com.oakhen.nav;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import java.util.List;

/**
 * Tesla-style top-down parking panel: ego car in the centre, front/rear radar arcs coloured by
 * distance, detected objects as boxes. Plain Canvas; only invalidates when a frame arrives (<=15 Hz).
 * Visibility is driven by {@link ParkLogic#shouldShow}; hidden on timeout.
 */
public final class ParkView extends View implements OverlayDriver.FrameListener {
    public static final int SIZE_PX = 360;

    private static final double EGO_L = 4.3, EGO_W = 1.85; // EX2 approx, metres
    private static final float MARGIN = 14f;

    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ego = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint egoLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path path = new Path();

    private List<NearbyObject> objs;
    private Integer pdcFront, pdcRear;

    public ParkView(Context c) { this(c, null); }

    public ParkView(Context c, AttributeSet a) {
        super(c, a);
        bg.setColor(0xD9101419);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(0x33FFFFFF);
        ring.setStrokeWidth(1.5f);
        ego.setColor(0xFFCFD6E0);
        egoLine.setStyle(Paint.Style.STROKE);
        egoLine.setColor(0xFF4FC3F7);
        egoLine.setStrokeWidth(3f);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeWidth(14f);
        arc.setStrokeCap(Paint.Cap.ROUND);
        box.setColor(0xCC4FC3F7);
        boxLine.setStyle(Paint.Style.STROKE);
        boxLine.setColor(0xFFFFFFFF);
        boxLine.setStrokeWidth(2f);
        txt.setColor(0xFFFFFFFF);
        txt.setTextSize(30f);
        txt.setFakeBoldText(true);
        txt.setTextAlign(Paint.Align.CENTER);
        setVisibility(GONE);
    }

    @Override protected void onMeasure(int w, int h) { setMeasuredDimension(SIZE_PX, SIZE_PX); }

    // ---- FrameListener (main thread) ----
    @Override public void onLiveFrame(LiveObjectFeed.Frame f) {
        if (ParkLogic.shouldShow(f.gear, f.speedKmh, f.pdcFront, f.pdcRear, f.objects)) {
            objs = f.objects;
            pdcFront = f.pdcFront;
            pdcRear = f.pdcRear;
            if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
            invalidate();
        } else {
            hide();
        }
    }

    @Override public void onLiveTimeout() { hide(); }

    public void hide() {
        objs = null;
        if (getVisibility() != GONE) setVisibility(GONE);
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
        float s = ParkLogic.pxPerMetre(Math.min(w, h), MARGIN);
        rect.set(0, 0, w, h);
        c.drawRoundRect(rect, 28f, 28f, bg);
        path.rewind();
        path.addRoundRect(rect, 28f, 28f, Path.Direction.CW);
        c.save();
        c.clipPath(path); // boxes (a truck is 9 m long) must not spill outside the card
        // range rings at 2/4/8 m
        for (int m : new int[]{2, 4, 8}) c.drawCircle(cx, cy, m * s, ring);

        // objects (ahead = up)
        List<NearbyObject> list = objs;
        if (list != null) {
            for (NearbyObject o : list) {
                double hr = Math.toRadians(o.headingDeg), sn = Math.sin(hr), cs = Math.cos(hr);
                double hl = o.length() / 2, hw = o.width() / 2;
                // keep the whole box inside the card: shrink if too big, clamp the centre
                float lim = Math.min(cx, cy) - MARGIN;
                float he = (float) Math.hypot(hl, hw) * s;
                float k = he > lim ? lim / he : 1f;
                he *= k;
                float px = Math.max(cx - lim + he, Math.min(cx + lim - he, cx + (float) o.x * s));
                float py = Math.max(cy - lim + he, Math.min(cy + lim - he, cy - (float) o.y * s));
                double[][] loc = {{-hw, hl}, {hw, hl}, {hw, -hl}, {-hw, -hl}};
                path.rewind();
                for (int i = 0; i < 4; i++) {
                    // rotate clockwise by heading: right' = r*cos + a*sin ; ahead' = -r*sin + a*cos
                    double rx = loc[i][0] * cs + loc[i][1] * sn, ay = -loc[i][0] * sn + loc[i][1] * cs;
                    float qx = px + (float) rx * s * k, qy = py - (float) ay * s * k;
                    if (i == 0) path.moveTo(qx, qy); else path.lineTo(qx, qy);
                }
                path.close();
                c.drawPath(path, box);
                c.drawPath(path, boxLine);
            }
        }

        // ego car
        float hl = (float) (EGO_L / 2) * s, hw = (float) (EGO_W / 2) * s;
        rect.set(cx - hw, cy - hl, cx + hw, cy + hl);
        c.drawRoundRect(rect, hw * 0.5f, hw * 0.5f, ego);
        c.drawRoundRect(rect, hw * 0.5f, hw * 0.5f, egoLine);

        // radar arcs: front above the car, rear below
        drawRadar(c, cx, cy - hl, pdcFront, true);
        drawRadar(c, cx, cy + hl, pdcRear, false);
        c.restore();
    }

    private void drawRadar(Canvas c, float cx, float edgeY, Integer cm, boolean front) {
        if (!ParkLogic.validPdc(cm)) return;
        int col = ParkLogic.colorForCm(cm);
        float r = 30f + 50f * Math.min(cm, 200) / 200f; // nearer reading -> arc closer to the car
        arc.setColor(col);
        float cy = edgeY;
        rect.set(cx - r, cy - r, cx + r, cy + r);
        c.drawArc(rect, front ? 225f : 45f, 90f, false, arc);
        txt.setColor(col);
        float ty = front ? cy - r - 12f : cy + r + 36f;
        c.drawText(cm + " cm", cx, ty, txt);
    }
}
