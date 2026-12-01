package com.oakhen.ex2dev;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

import java.lang.reflect.Method;

/**
 * วาดไอคอน Lucide (เส้น 2/24 ของขนาด, ปลายมน) ด้วยสีเดียว — เวกเตอร์คมทุกขนาด เปลี่ยนสีตามธีมได้
 * แปลง path data ด้วย android.util.PathParser (hidden API — แอปเราเซ็นด้วย platform key จึงเรียกได้)
 */
final class IconDrawable extends Drawable {
    private static Method sParse;
    private static boolean sTried;
    private final Path path = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path scaled = new Path();
    private final Matrix m = new Matrix();

    IconDrawable(String name, int color) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(color);
        String[] ds = LucideIcons.get(name);
        if (ds != null) for (String d : ds) {
            Path p = parse(d);
            if (p != null) path.addPath(p);
        }
    }

    private static synchronized Path parse(String d) {
        if (!sTried) {
            sTried = true;
            try { sParse = Class.forName("android.util.PathParser").getMethod("createPathFromPathData", String.class); }
            catch (Throwable t) { android.util.Log.w("EX2Icon", "PathParser ใช้ไม่ได้: " + t); }
        }
        if (sParse == null) return null;
        try { return (Path) sParse.invoke(null, d); } catch (Throwable t) { return null; }
    }

    void setColor(int c) { paint.setColor(c); invalidateSelf(); }

    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height()) / 24f;
        m.setScale(s, s);
        m.postTranslate(b.left + (b.width() - 24 * s) / 2f, b.top + (b.height() - 24 * s) / 2f);
        path.transform(m, scaled);
        paint.setStrokeWidth(2f * s);
        c.drawPath(scaled, paint);
    }

    @Override public void setAlpha(int a) { paint.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
