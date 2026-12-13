package com.oakhen.ex2dev;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * ดีไซน์ซิสเต็มกลางของ OAKHEN (ชุดเดียวกับหน้าหลักสไตล์ Tesla — devkit/tesla/TeslaHomeActivity.java)
 * ทุกจอ (หน้า OAKHEN, แบ่งจอ, กล่อง ☰, ฟองผู้ช่วยเสียง, ทริป, อัปเดต) ดึงสี/ระยะ/ฟอนต์/ปุ่ม/ไอคอนจากที่นี่ที่เดียว
 *  - Dark (OLED): พื้น #000 · การ์ด #101113 · ปุ่ม #1C1D21 · ตอนกด #2C2E33 · ตัวหนังสือ #F5F5F7 / #A1A1AA · accent #3E6AE1
 *  - ตาราง 8dp · ขอบจอ 32dp · ระยะการ์ด 16dp · มุมการ์ด 28dp · ปุ่มสูง ≥ 64dp · pressed state จาง 120ms
 *  - ฟอนต์ระบบ Roboto (ภาษาไทย fallback เป็น Noto Sans Thai) · ตัวเลขใหญ่ใช้น้ำหนักบาง (sans-serif-light)
 *  - ไอคอนเส้นแนว Lucide (เส้น 2/24 ปลายมน) วาดด้วย Canvas ล้วน ไม่ใช้ emoji/ฟอนต์ · ไม่มีแอนิเมชันวนตลอด
 * ไฟล์นี้มีแต่หน้าตา ไม่มี logic การทำงาน
 */
final class OakUi {
    private OakUi() {}

    // ---------- สี ----------
    static final int BG = 0xFF000000, SURFACE = 0xFF101113, FILL = 0xFF1C1D21, PRESS = 0xFF2C2E33, HAIR = 0xFF1F2024;
    static final int TXT = 0xFFF5F5F7, TXT2 = 0xFFA1A1AA, TXT3 = 0xFF5E616A;   // TXT3 = ตกแต่งเท่านั้น (คอนทราสต์ < 4.5:1 ห้ามใช้กับข้อความอ่าน)
    static final int ACC = 0xFF3E6AE1, ACC_TXT = 0xFF8AA6FF, ACC_SOFT = 0x333E6AE1, ON_ACC = 0xFFFFFFFF;
    static final int OK = 0xFF30D158, WARN = 0xFFFFB020, BAD = 0xFFFF453A, BAD_TXT = 0xFFFF6961;
    static final int TRACK_OFF = 0xFF3A3C42;   // รางสวิตช์ตอนปิด

    // ---------- ระยะ (dp) ----------
    static final int GRID = 8, EDGE = 32, GAP = 16, R_CARD = 28, R_BTN = 24, R_PILL = 36, BTN_H = 64, ROW_H = 76;
    static final int PRESS_MS = 120;
    static final int SAFE_H = 968, SCREEN_H = 1080;   // แถบระบบรถกิน y 968–1080 (พื้นที่แอป 1920x968)

    // ---------- ฟอนต์ ----------
    private static Typeface sLight, sRegular, sMedium;
    static Typeface light() { if (sLight == null) sLight = Typeface.create("sans-serif-light", Typeface.NORMAL); return sLight; }
    static Typeface regular() { if (sRegular == null) sRegular = Typeface.create("sans-serif", Typeface.NORMAL); return sRegular; }
    static Typeface medium() { if (sMedium == null) sMedium = Typeface.create("sans-serif-medium", Typeface.NORMAL); return sMedium; }

    static int dp(Context c, float v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }

    // ---------- พื้น/ปุ่ม ----------
    static GradientDrawable round(Context c, int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, rDp));
        return g;
    }

    static GradientDrawable outline(Context c, int fill, float rDp, int strokeDp, int stroke) {
        GradientDrawable g = round(c, fill, rDp);
        g.setStroke(dp(c, strokeDp), stroke);
        return g;
    }

    /** พื้นที่มี pressed state (จางออก 120ms ตอนปล่อย) — normal = 0 คือโปร่งใสตอนไม่กด */
    static Drawable pressBg(Context c, int normal, int pressed, float rDp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, round(c, pressed, rDp));
        s.addState(new int[]{-android.R.attr.state_enabled}, round(c, normal, rDp));
        s.addState(new int[]{}, round(c, normal, rDp));
        s.setEnterFadeDuration(0);
        s.setExitFadeDuration(PRESS_MS);
        return s;
    }

    /** ปุ่มทั่วไป: พื้น FILL กดแล้ว PRESS */
    static Drawable button(Context c, float rDp) { return pressBg(c, FILL, PRESS, rDp); }

    /** ปุ่มหลัก (accent) */
    static Drawable primary(Context c, float rDp) { return pressBg(c, ACC, 0xFF3358C0, rDp); }

    static TextView text(Context c, String s, float sp, int color, Typeface tf) {
        TextView v = new TextView(c);
        v.setText(s);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setTypeface(tf);
        v.setIncludeFontPadding(false);
        v.setLineSpacing(0, 1.12f);
        return v;
    }

    /** การ์ด: พื้น SURFACE มุม 28 ตัดขอบลูก */
    static LinearLayout card(Context c, int padDp) {
        LinearLayout g = new LinearLayout(c);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(round(c, SURFACE, R_CARD));
        g.setClipToOutline(true);
        if (padDp > 0) g.setPadding(dp(c, padDp), dp(c, padDp), dp(c, padDp), dp(c, padDp));
        return g;
    }

    static View icon(Context c, int kind, int color) {
        View v = new View(c);
        v.setBackground(new Ic(kind, color));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    /** ปุ่มไอคอน (bg = 0 → โปร่งใส กดแล้วเป็น FILL) · label = คำอธิบายสำหรับ screen reader */
    static FrameLayout iconBtn(Context c, int kind, int color, int iconDp, int bg, String label, View.OnClickListener l) {
        FrameLayout b = new FrameLayout(c);
        b.setBackground(pressBg(c, bg, bg == 0 ? FILL : PRESS, R_BTN));
        b.addView(icon(c, kind, color), new FrameLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp), Gravity.CENTER));
        if (label != null) b.setContentDescription(label);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    /** ปุ่มแคปซูล ไอคอน + ข้อความ (สูงตามที่ผู้เรียกกำหนด ≥ 64dp) */
    static LinearLayout pill(Context c, int kind, String label, boolean primary, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(c, kind >= 0 ? 24 : 32), 0, dp(c, 32), 0);
        b.setBackground(primary ? primary(c, R_PILL) : button(c, R_PILL));
        if (kind >= 0) b.addView(icon(c, kind, primary ? ON_ACC : TXT), new LinearLayout.LayoutParams(dp(c, 28), dp(c, 28)));
        TextView t = text(c, label, 20, primary ? ON_ACC : TXT, medium());
        t.setSingleLine(true);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        if (kind >= 0) tl.leftMargin = dp(c, 12);
        b.addView(t, tl);
        if (l != null) b.setOnClickListener(l);
        return b;
    }

    /** กล่องโต้ตอบธีมมืด (ตรงกับดีไซน์) */
    static AlertDialog.Builder dialog(Context c) { return new AlertDialog.Builder(c, AlertDialog.THEME_DEVICE_DEFAULT_DARK); }

    /** กรอบหลักของ Activity: เว้นขอบล่างให้เนื้อหาจบที่ y=968 บนจอเสมอ (แถบระบบรถทับ 968–1080) ไม่ว่าหน้าต่างจะสูงเท่าไร */
    static final class SafeFrame extends FrameLayout {
        private final int[] loc = new int[2];
        SafeFrame(Context c) { super(c); }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            getLocationOnScreen(loc);
            DisplayMetrics dm = new DisplayMetrics();
            try { ((WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dm); }
            catch (Throwable e) { return; }
            int limit = Math.round(dm.heightPixels * (float) SAFE_H / SCREEN_H);
            final int pad = Math.max(0, loc[1] + (b - t) - limit);
            if (pad != getPaddingBottom()) post(new Runnable() { public void run() { setPadding(getPaddingLeft(), getPaddingTop(), getPaddingRight(), pad); } });
        }
    }

    // ---------- Dynamic Island ----------
    static final int ISLAND_W = 44, ISLAND_BODY_H = 56, ISLAND_FILLET = 12, ISLAND_R = 20;   // dp · หน้าต่างพักขอบ = 44 x (56 + 12*2)
    static final int ISLAND_FILL = SURFACE, ISLAND_EDGE = 0x47FFFFFF;

    /** แคปซูลลอย (ไม่ติดขอบ) ตระกูลเดียวกับ island: พื้น #101113 ขอบบางสว่าง */
    static GradientDrawable capsule(Context c, float rDp) { return outline(c, ISLAND_FILL, rDp, 1, ISLAND_EDGE); }

    /**
     * รูปทรง "Dynamic Island" ที่งอกออกจากขอบจอ:
     *  ตัวเกาะ (body) ชิดขอบ · มุมด้านนอกมน R · รอยต่อกับขอบจอบน/ล่างเป็นโค้งเว้า (fillet) r ให้ดูไหลออกจากขอบ ไม่ใช่กล่องแปะ
     *  พื้น #101113 + เส้นขอบบาง 1dp ไล่ความสว่างจากบนลงล่าง (แยกจากแอปพื้นดำ) — ไม่มี blur/เงา (GPU รถอ่อน)
     *  หน้าต่างต้องสูงกว่า body อย่างน้อย r ทั้งบนและล่าง (ที่ของโค้งเว้า)
     *  morph(f): 0 = ร่างพักขอบ (rest*) · 1 = แผงเต็ม (full*) · ค่าเกิน 1 (spring) ถูกจำกัดไม่ให้ล้นกรอบ
     *  attached=false (ระหว่างลากกลางจอ) = แคปซูลลอยธรรมดา
     */
    static final class Island extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF o = new RectF();
        private final float fillet, density;
        private boolean right = true, attached = true, pressed;
        private float w, top, bottom, radius;   // body ปัจจุบัน (px, พิกัดภายในกรอบ drawable)
        float restW, restTop, restBottom, restR, fullW, fullTop, fullBottom, fullR;

        Island(Context c) {
            density = c.getResources().getDisplayMetrics().density;
            fillet = ISLAND_FILLET * density;
            fill.setColor(ISLAND_FILL);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(Math.max(1f, density));
        }

        float fillet() { return fillet; }
        boolean right() { return right; }
        void setRight(boolean r) { if (r != right) { right = r; invalidateSelf(); } }
        void setAttached(boolean a) { if (a != attached) { attached = a; invalidateSelf(); } }

        /** body: กว้าง wPx จากขอบ, บน/ล่าง (พิกัดในกรอบ) · rPx = มุมด้านนอก */
        void setBody(float wPx, float topPx, float bottomPx, float rPx) {
            w = wPx; top = topPx; bottom = bottomPx; radius = rPx; invalidateSelf();
        }

        /** เปลี่ยนรูประหว่างร่างพัก ↔ แผงเต็ม (ValueAnimator ตัวเดียวเรียกทุกเฟรม — แค่คำนวณ path ใหม่) */
        private float lastF;
        float lastMorph() { return lastF; }
        void morph(float f) {
            lastF = f;
            setBody(restW + (fullW - restW) * f, restTop + (fullTop - restTop) * f,
                    restBottom + (fullBottom - restBottom) * f, restR + (fullR - restR) * Math.min(1f, Math.max(0f, f)));
        }

        /** กรอบ body ปัจจุบัน (พิกัดในกรอบ drawable) — ใช้ตัดเนื้อหาให้อยู่ในเกาะระหว่างแอนิเมชัน */
        Rect bodyRect(Rect out) {
            Rect b = getBounds();
            float ww = Math.min(w, b.width());
            int l = right ? Math.round(b.width() - ww) : 0;
            out.set(l, Math.max(0, Math.round(top)), right ? b.width() : Math.round(ww), Math.min(b.height(), Math.round(bottom)));
            return out;
        }

        @Override protected boolean onStateChange(int[] state) {
            boolean p = false;
            for (int s : state) if (s == android.R.attr.state_pressed) p = true;
            if (p == pressed) return false;
            pressed = p;
            fill.setColor(p ? PRESS : ISLAND_FILL);
            invalidateSelf();
            return true;
        }
        @Override public boolean isStateful() { return true; }

        @Override protected void onBoundsChange(Rect b) {
            edge.setShader(new android.graphics.LinearGradient(0, 0, 0, Math.max(1, b.height()),
                    0x66FFFFFF, 0x1AFFFFFF, android.graphics.Shader.TileMode.CLAMP));   // ประกายบาง ๆ ด้านบน (สร้างครั้งเดียวต่อขนาด)
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float W = b.width(), H = b.height();
            float ww = Math.max(0, Math.min(w, W));
            float t = Math.max(attached ? fillet : 0, top), bt = Math.min(attached ? H - fillet : H, bottom);
            if (bt - t < 2 || ww < 2) return;
            float r = attached ? Math.min(fillet, ww / 2f) : 0;
            float R = Math.max(0, Math.min(radius, Math.min((bt - t) / 2f, attached ? ww - r : ww / 2f)));
            c.save();
            c.translate(b.left, b.top);
            if (!right) { c.translate(W, 0); c.scale(-1, 1); }   // ขอบซ้าย = กลับด้านรูปเดียวกัน
            float L = W - ww;
            path.reset();
            if (attached) {
                path.moveTo(W, t - r);
                o.set(W - 2 * r, t - 2 * r, W, t);                 // โค้งเว้าบน (ศูนย์กลาง W-r, t-r)
                path.arcTo(o, 0, 90, false);
                path.lineTo(L + R, t);
                o.set(L, t, L + 2 * R, t + 2 * R); path.arcTo(o, 270, -90, false);
                path.lineTo(L, bt - R);
                o.set(L, bt - 2 * R, L + 2 * R, bt); path.arcTo(o, 180, -90, false);
                path.lineTo(W - r, bt);
                o.set(W - 2 * r, bt, W, bt + 2 * r);               // โค้งเว้าล่าง (ศูนย์กลาง W-r, bt+r)
                path.arcTo(o, 270, 90, false);
                // ไม่ปิดเส้นตามขอบจอ: เติมสีปิดเอง · เส้นขอบไม่วาดทับขอบจอ
            } else {
                o.set(L, t, W, bt);
                path.addRoundRect(o, R, R, Path.Direction.CW);
            }
            c.drawPath(path, fill);
            c.drawPath(path, edge);
            c.restore();
        }
        @Override public void setAlpha(int a) { fill.setAlpha(a); edge.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { fill.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** ไอคอนเส้น (แนว Lucide: viewBox 24 เส้น 2 ปลายมน) วาดด้วย Path ล้วน — ไม่พึ่งฟอนต์/hidden API */
    static final class Ic extends Drawable {
        static final int SNOW = 0, MINUS = 1, PLUS = 2, PREV = 3, PLAYPAUSE = 4, NEXT = 5, GRID = 6, SEARCH = 7,
                HOME = 8, WORK = 9, BOLT = 10, CLOSE = 11, GEAR = 12, NAV = 13, SPLIT = 14,
                BACK = 15, CHEVRON_R = 16, CHEVRON_D = 17, MENU = 18, SWAP = 19, MIC = 20, MOON = 21, POWER = 22,
                CAR = 23, PLAY = 24, BOT = 25, RESUME = 26, CHECK = 27, PAUSE = 28;
        private final int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path t = new Path();
        private final RectF o = new RectF();
        Ic(int kind, int color) {
            this.kind = kind;
            p.setColor(color);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }
        void setColor(int c) { if (p.getColor() != c) { p.setColor(c); invalidateSelf(); } }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float s = Math.min(b.width(), b.height()) / 24f;
            if (s <= 0) return;
            c.save();
            c.translate(b.left + (b.width() - 24 * s) / 2f, b.top + (b.height() - 24 * s) / 2f);
            c.scale(s, s);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            t.reset();
            switch (kind) {
                case SNOW:
                    c.drawLine(2, 12, 22, 12, p); c.drawLine(12, 2, 12, 22, p);
                    poly(c, 20, 16, 16, 12, 20, 8); poly(c, 4, 8, 8, 12, 4, 16);
                    poly(c, 16, 4, 12, 8, 8, 4); poly(c, 8, 20, 12, 16, 16, 20);
                    break;
                case MINUS: c.drawLine(5, 12, 19, 12, p); break;
                case PLUS: c.drawLine(5, 12, 19, 12, p); c.drawLine(12, 5, 12, 19, p); break;
                case PREV:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(19, 5); t.lineTo(8.5f, 12); t.lineTo(19, 19); t.close(); c.drawPath(t, p);
                    c.drawRoundRect(5, 5, 7.6f, 19, 1, 1, p);
                    break;
                case NEXT:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(5, 5); t.lineTo(15.5f, 12); t.lineTo(5, 19); t.close(); c.drawPath(t, p);
                    c.drawRoundRect(16.4f, 5, 19, 19, 1, 1, p);
                    break;
                case PLAYPAUSE:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(2, 5); t.lineTo(12.5f, 12); t.lineTo(2, 19); t.close(); c.drawPath(t, p);
                    c.drawRoundRect(15, 5, 17.6f, 19, 1, 1, p);
                    c.drawRoundRect(19.4f, 5, 22, 19, 1, 1, p);
                    break;
                case GRID:
                    c.drawRoundRect(3, 3, 10, 10, 1.5f, 1.5f, p); c.drawRoundRect(14, 3, 21, 10, 1.5f, 1.5f, p);
                    c.drawRoundRect(3, 14, 10, 21, 1.5f, 1.5f, p); c.drawRoundRect(14, 14, 21, 21, 1.5f, 1.5f, p);
                    break;
                case SEARCH: c.drawCircle(11, 11, 7, p); c.drawLine(16.2f, 16.2f, 21, 21, p); break;
                case HOME:
                    poly(c, 3, 10.5f, 12, 3.5f, 21, 10.5f);
                    poly(c, 5, 9, 5, 20.5f, 19, 20.5f, 19, 9);
                    poly(c, 10, 20.5f, 10, 14.5f, 14, 14.5f, 14, 20.5f);
                    break;
                case WORK:
                    c.drawRoundRect(2.5f, 7, 21.5f, 20.5f, 2, 2, p);
                    poly(c, 9, 7, 9, 4.5f, 15, 4.5f, 15, 7);
                    c.drawLine(2.5f, 13, 21.5f, 13, p);
                    break;
                case BOLT:
                    t.moveTo(13, 2); t.lineTo(4, 14); t.lineTo(12, 14); t.lineTo(11, 22); t.lineTo(20, 10); t.lineTo(12, 10); t.close();
                    c.drawPath(t, p);
                    break;
                case CLOSE: c.drawLine(6, 6, 18, 18, p); c.drawLine(18, 6, 6, 18, p); break;
                case GEAR:
                    c.drawCircle(12, 12, 3, p);
                    c.drawCircle(12, 12, 7, p);
                    for (int i = 0; i < 8; i++) {
                        double a = Math.PI / 4 * i;
                        c.drawLine(12 + 7 * (float) Math.cos(a), 12 + 7 * (float) Math.sin(a), 12 + 10 * (float) Math.cos(a), 12 + 10 * (float) Math.sin(a), p);
                    }
                    break;
                case NAV:
                    p.setStyle(Paint.Style.FILL);
                    t.moveTo(3, 11); t.lineTo(22, 2); t.lineTo(13, 21); t.lineTo(11, 13); t.close();
                    c.drawPath(t, p);
                    break;
                case SPLIT:
                    c.drawRoundRect(3, 4, 21, 20, 2, 2, p);
                    c.drawLine(12, 4, 12, 20, p);
                    break;
                case BACK: poly(c, 15, 18, 9, 12, 15, 6); break;
                case CHEVRON_R: poly(c, 9, 18, 15, 12, 9, 6); break;
                case CHEVRON_D: poly(c, 6, 9, 12, 15, 18, 9); break;
                case MENU: c.drawLine(4, 6, 20, 6, p); c.drawLine(4, 12, 20, 12, p); c.drawLine(4, 18, 20, 18, p); break;
                case SWAP:   // lucide arrow-left-right
                    poly(c, 8, 3, 4, 7, 8, 11); c.drawLine(4, 7, 20, 7, p);
                    poly(c, 16, 21, 20, 17, 16, 13); c.drawLine(20, 17, 4, 17, p);
                    break;
                case MIC:
                    c.drawRoundRect(9, 2, 15, 15, 3, 3, p);
                    o.set(5, 5, 19, 19);
                    t.moveTo(19, 10); t.lineTo(19, 12); t.arcTo(o, 0, 180, false); t.lineTo(5, 10);
                    c.drawPath(t, p);
                    c.drawLine(12, 19, 12, 22, p);
                    break;
                case MOON:   // lucide moon
                    o.set(16.5f - 6.364f, 7.5f - 6.364f, 16.5f + 6.364f, 7.5f + 6.364f);
                    t.moveTo(12, 3); t.arcTo(o, 225, -180, false);
                    o.set(3, 3, 21, 21);
                    t.arcTo(o, 0, 270, false); t.close();
                    c.drawPath(t, p);
                    break;
                case POWER:
                    c.drawLine(12, 2, 12, 12, p);
                    o.set(3.5f, 4.5f, 20.5f, 21.5f);
                    t.arcTo(o, -50, 280, true);
                    c.drawPath(t, p);
                    break;
                case CAR:
                    t.moveTo(5, 17); t.lineTo(3, 17); t.lineTo(3, 12.5f); t.lineTo(5.5f, 7.5f); t.lineTo(17, 7.5f);
                    t.lineTo(20.5f, 11.5f); t.lineTo(21, 17); t.lineTo(19, 17);
                    c.drawPath(t, p);
                    c.drawLine(9, 17, 15, 17, p);
                    c.drawCircle(7, 17, 2, p); c.drawCircle(17, 17, 2, p);
                    c.drawLine(3, 12.5f, 20.5f, 12.5f, p);
                    break;
                case PLAY:
                    t.moveTo(7, 4); t.lineTo(19, 12); t.lineTo(7, 20); t.close();
                    c.drawPath(t, p);
                    break;
                case BOT:
                    c.drawRoundRect(4, 8, 20, 20, 2, 2, p);
                    poly(c, 12, 8, 12, 4, 8, 4);
                    c.drawLine(2, 14, 4, 14, p); c.drawLine(20, 14, 22, 14, p);
                    c.drawLine(9, 13, 9, 15, p); c.drawLine(15, 13, 15, 15, p);
                    break;
                case RESUME:   // lucide rotate-ccw
                    o.set(3, 3, 21, 21);
                    t.moveTo(3, 12); t.arcTo(o, 180, -315, false); t.lineTo(3, 8);
                    c.drawPath(t, p);
                    poly(c, 3, 3, 3, 8, 8, 8);
                    break;
                case CHECK: poly(c, 20, 6, 9, 17, 4, 12); break;
                case PAUSE: c.drawLine(8, 5, 8, 19, p); c.drawLine(16, 5, 16, 19, p); break;
            }
            c.restore();
        }
        private void poly(Canvas c, float... xy) {
            t.reset();
            t.moveTo(xy[0], xy[1]);
            for (int i = 2; i < xy.length; i += 2) t.lineTo(xy[i], xy[i + 1]);
            c.drawPath(t, p);
            t.reset();
        }
        @Override public void setAlpha(int a) { p.setAlpha(a); }
        @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
