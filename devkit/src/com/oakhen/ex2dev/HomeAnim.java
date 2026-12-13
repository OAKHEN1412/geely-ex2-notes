package com.oakhen.ex2dev;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.TextView;

/**
 * ตัวช่วย animation หน้าหลัก (TeslaHomeActivity) — จอรถ GPU อ่อน (Mali แชร์กับกล้อง 360) จึงมีกติกา:
 *  - ไม่มี animation วนไม่รู้จบ (ข้อยกเว้นเดียว: {@link Pulse} ตอนชาร์จ · ขยับทีละ 100ms · หยุดเองเมื่อ view ไม่แสดง)
 *  - แตะเฉพาะ transform/alpha (ไม่แตะ LayoutParams) · layer HARDWARE เฉพาะระหว่าง animation แล้วคืน NONE
 *  - ValueAnimator ทุกตัวเมื่อ cancel() จะ "snap ไปค่าปลายทาง" เสมอ (ผ่าน AnimatorListenerAdapter.onAnimationEnd) → ไม่ค้างค่ากลางทาง
 *  - Settings.Global.ANIMATOR_DURATION_SCALE == 0 → {@link #enabled} คืน false → ผู้เรียกตั้งค่าปลายทางทันที
 *
 * ส่วนบน = logic ล้วน (ไม่แตะ android.* ตอนทำงาน → เทสบนคอมได้ HomeAnimTest) · ส่วนล่าง = ตัวช่วยฝั่ง android
 * ห้ามมี static initializer ที่แตะ android (ไม่งั้น HomeAnimTest พัง) → Handler/Interpolator สร้างแบบ lazy
 */
final class HomeAnim {
    private HomeAnim() {}

    // ---------- ค่าคงที่ ----------
    static final long ENTRANCE_DUR = 320, ENTRANCE_STEP = 40, ENTRANCE_GAP = 1000;
    static final long NUM_DUR = 300, NUM_FAST_DUR = 180, BAR_DUR = 350, GEAR_DUR = 220, FLIP_DUR = 400, SWAP_DUR = 280, FADE_DUR = 260, ART_DUR = 300;
    static final long PRESS_DOWN = 180, PRESS_UP = 280, PULSE_STEP = 100, PULSE_PERIOD = 1600, SEEK_STEP = 100;
    static final float PRESS_SCALE = 0.96f, PRESS_DIM = 0.14f, PULSE_MIN = 0.75f;

    // =====================================================================================
    // logic ล้วน (ไม่พึ่ง android)
    // =====================================================================================
    static float clamp01(float x) { return x != x ? 0f : x < 0f ? 0f : x > 1f ? 1f : x; }
    static float lerp(float a, float b, float t) { return a + (b - a) * clamp01(t); }
    static int lerpInt(int a, int b, float t) { return Math.round(a + (b - a) * clamp01(t)); }

    /** ผสมสี ARGB ทีละช่อง */
    static int lerpColor(int a, int b, float t) {
        t = clamp01(t);
        int ra = (a >>> 24) & 255, rb = (b >>> 24) & 255;
        int r = lerpInt((a >> 16) & 255, (b >> 16) & 255, t), g = lerpInt((a >> 8) & 255, (b >> 8) & 255, t), bl = lerpInt(a & 255, b & 255, t);
        return (lerpInt(ra, rb, t) << 24) | (r << 16) | (g << 8) | bl;
    }

    /** ชะลอท้าย (decelerate แรง ใกล้เคียง PathInterpolator(0.2,0,0,1)) */
    static float easeOut(float t) { float u = 1f - clamp01(t); return 1f - u * u * u * u; }
    static float easeIn(float t) { t = clamp01(t); return t * t; }

    /** scale ของระบบ (ANIMATOR_DURATION_SCALE) อนุญาตให้ animate ไหม: 0 / ติดลบ / NaN = ไม่ */
    static boolean scaleAllows(float scale) { return scale > 0f; }

    /** ค่าเปลี่ยนมากพอจะ tween ไหม (น้อยกว่า minDelta = ข้าม ตั้งค่าปลายทางเลย) */
    static boolean shouldTween(float from, float to, float minDelta) {
        if (from != from || to != to) return false;
        return Math.abs(to - from) >= minDelta - 1e-6f;
    }

    /** ค่า ณ เวลา elapsed ของ tween from→to ยาว dur (ชะลอท้าย) */
    static float tweenValue(float from, float to, long elapsed, long dur) {
        if (dur <= 0 || elapsed >= dur) return to;
        if (elapsed <= 0) return from;
        return lerp(from, to, easeOut(elapsed / (float) dur));
    }

    /** ความคืบหน้า 0..1 ของวิวลำดับที่ index ในเอฟเฟกต์เหลื่อมกัน (เริ่มช้ากว่าตัวก่อน stepMs) */
    static float staggerProgress(long elapsed, int index, long stepMs, long durMs) {
        if (durMs <= 0) return 1f;
        return clamp01((elapsed - index * stepMs) / (float) durMs);
    }

    /** มุม rotationY ของการพลิก t=0..1: ครึ่งแรก 0→90 (เร่ง) · ครึ่งหลัง -90→0 (ชะลอ) */
    static float flipAngle(float t) {
        t = clamp01(t);
        if (t < 0.5f) return 90f * easeIn(t * 2f);
        return -90f * (1f - easeOut((t - 0.5f) * 2f));
    }
    static boolean flipPastMid(float t) { return t >= 0.5f; }

    /** สลับข้อความ: จางออก (0..0.4) → เปลี่ยนข้อความ → เลื่อนขึ้นจางเข้า (0.4..1) */
    static float swapAlpha(float t) {
        t = clamp01(t);
        return t < 0.4f ? 1f - t / 0.4f : easeOut((t - 0.4f) / 0.6f);
    }
    /** translationY (หน่วยเดียวกับ shift) ระหว่างสลับ: ออก 0→-shift/2 · เข้า +shift→0 */
    static float swapOffset(float t, float shift) {
        t = clamp01(t);
        return t < 0.4f ? -shift * 0.5f * (t / 0.4f) : shift * (1f - easeOut((t - 0.4f) / 0.6f));
    }
    static boolean swapPastMid(float t) { return t >= 0.4f; }

    /** alpha ของแถบชาร์จ phase 0..1 (หนึ่งรอบ) → 0.75..1.0 */
    static float pulseAlpha(float phase) {
        double s = 0.5 + 0.5 * Math.cos(2 * Math.PI * phase);   // 1 ที่ phase 0 → 0 ที่ 0.5
        return (float) (PULSE_MIN + (1f - PULSE_MIN) * s);
    }
    static float pulseNextPhase(float phase) { float p = phase + PULSE_STEP / (float) PULSE_PERIOD; return p >= 1f ? p - 1f : p; }

    /** ตำแหน่งเพลงคาดการณ์ (ms) = basePos + (now-baseTime)*speed ตอนเล่น · ไม่เกิน dur · ไม่ติดลบ */
    static long predictPos(long basePos, long baseTime, long now, float speed, boolean playing, long dur) {
        long p = basePos;
        if (playing) p += (long) ((now - baseTime) * speed);
        if (dur > 0 && p > dur) p = dur;
        return p < 0 ? 0 : p;
    }

    /** วินาทีของตำแหน่งเปลี่ยนไหม (prev < 0 = ยังไม่เคยแสดง) — กันอัปเดตตัวเลขเวลาเกิน 1 ครั้ง/วิ */
    static boolean secChanged(long prevMs, long nowMs) { return prevMs < 0 || prevMs / 1000 != Math.max(0, nowMs) / 1000; }

    /** ตำแหน่งปลายแถบเป็นพิกเซล — redraw เมื่อพิกเซลขยับเท่านั้น */
    static int barPx(long pos, long dur, int width) {
        if (dur <= 0 || width <= 0) return 0;
        long p = Math.max(0, Math.min(pos, dur));
        return (int) Math.round(width * (double) p / dur);
    }

    /** onResume ควรเล่น entrance ไหม: ไม่เคยเล่น / ห่างจากครั้งก่อน >= gapMs / นาฬิกาย้อน */
    static boolean shouldEntrance(long lastAt, long now, long gapMs) { return lastAt <= 0 || now < lastAt || now - lastAt >= gapMs; }

    /** สีแถบแบต: แดง < 20 · เหลือง < 35 · เขียว */
    static int socColor(float v, int bad, int warn, int ok) { return v < 20 ? bad : v < 35 ? warn : ok; }

    /** ความ "ใกล้" ของตัวอักษรลำดับ i กับไฮไลต์ที่ตำแหน่ง hx (0..1) คูณ alpha ไฮไลต์ */
    static float gearCloseness(float hx, int i, float alpha) { return clamp01(1f - Math.abs(hx - i)) * clamp01(alpha); }

    /** จำกัดอัตราอัปเดต: allow() true ได้อย่างมากทุก minMs */
    static final class Gate {
        private final long min;
        private long last = -1;
        Gate(long minMs) { min = minMs; }
        boolean allow(long now) {
            if (last < 0 || now < last || now - last >= min) { last = now; return true; }
            return false;
        }
        void reset() { last = -1; }
    }

    /** สถานะ tween ตัวเลข (ไม่พึ่ง android) */
    static final class NumTween {
        float from, to;
        long start, dur;
        boolean active;
        void begin(float from, float to, long now, long dur) { this.from = from; this.to = to; this.start = now; this.dur = dur; active = true; }
        float at(long now) { return tweenValue(from, to, now - start, dur); }
        boolean done(long now) { return !active || now - start >= dur; }
    }

    // =====================================================================================
    // ฝั่ง android
    // =====================================================================================
    private static Handler sH;
    private static PathInterpolator sEase;
    private static long sEnAt;
    private static boolean sEn = true;

    static Handler h() { if (sH == null) sH = new Handler(Looper.getMainLooper()); return sH; }
    static TimeInterpolator ease() { if (sEase == null) sEase = new PathInterpolator(0.2f, 0f, 0f, 1f); return sEase; }

    /** เปิด animation อยู่ไหม — อ่าน ANIMATOR_DURATION_SCALE (cache ~1 วิ) */
    static boolean enabled(Context c) {
        long now = SystemClock.uptimeMillis();
        if (sEnAt != 0 && now - sEnAt < 1000 && now >= sEnAt) return sEn;
        float s = 1f;
        try { s = Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f); } catch (Throwable ignored) {}
        sEn = scaleAllows(s);
        sEnAt = now;
        return sEn;
    }

    interface Frame { void at(float t); }

    /** ValueAnimator 0→1 (ยังไม่ start) · จบ/ยกเลิก = เรียก f.at(1) แล้ว end (snap ปลายทางเสมอ) */
    static ValueAnimator tween(long dur, TimeInterpolator ip, final Frame f, final Runnable end) {
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(dur);
        a.setInterpolator(ip);
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            public void onAnimationUpdate(ValueAnimator x) { f.at(((Float) x.getAnimatedValue()).floatValue()); }
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator x) { f.at(1f); if (end != null) end.run(); }
        });
        return a;
    }

    static void cancel(ValueAnimator a) { if (a != null) a.cancel(); }

    /** คืนวิวสู่ค่าปกติ (alpha/translation/scale/rotationY/layer) */
    static void settle(View... vs) {
        for (View v : vs) {
            if (v == null) continue;
            v.setAlpha(1f); v.setTranslationX(0f); v.setTranslationY(0f);
            v.setScaleX(1f); v.setScaleY(1f); v.setRotationY(0f);
            if (v.getLayerType() != View.LAYER_TYPE_NONE) v.setLayerType(View.LAYER_TYPE_NONE, null);
        }
    }

    private static void layer(View[] vs, boolean on) {
        for (View v : vs) if (v != null) v.setLayerType(on ? View.LAYER_TYPE_HARDWARE : View.LAYER_TYPE_NONE, null);
    }

    // ---------- 1) entrance ----------
    /** การ์ดค่อย ๆ ลอยขึ้น (fade + เลื่อนขึ้น liftPx) เหลื่อมกัน 40ms · hero (ภาพรถ) fade + scale 1.04→1 · ยังไม่ start */
    static ValueAnimator entrance(final View[] cards, final View hero, final float liftPx) {
        final int n = cards.length + (hero != null ? 1 : 0);
        long total = ENTRANCE_DUR + ENTRANCE_STEP * Math.max(0, n - 1);
        final long totalMs = total;
        final View[] all = new View[cards.length + 1];
        System.arraycopy(cards, 0, all, 0, cards.length);
        all[cards.length] = hero;
        layer(cards, true);
        final Frame f = new Frame() { public void at(float t) {
            long el = (long) (t * totalMs);
            for (int i = 0; i < cards.length; i++) {
                float p = easeOut(staggerProgress(el, i, ENTRANCE_STEP, ENTRANCE_DUR));
                cards[i].setAlpha(p);
                cards[i].setTranslationY(liftPx * (1f - p));
            }
            if (hero != null) {
                float p = easeOut(staggerProgress(el, 1, ENTRANCE_STEP, ENTRANCE_DUR));
                hero.setAlpha(p);
                float s = 1f + 0.04f * (1f - p);
                hero.setScaleX(s); hero.setScaleY(s);
            }
        } };
        f.at(0f);   // ซ่อนทันที กันวาบเต็มก่อนเฟรมแรก
        return tween(total, new LinearInterpolator(), f, new Runnable() { public void run() { settle(all); } });
    }

    /** ภาพรถโผล่ทีหลัง (โหลดเสร็จ): fade + scale 1.04→1 · ยังไม่ start */
    static ValueAnimator heroIn(final View v) {
        v.setAlpha(0f);
        return tween(ENTRANCE_DUR, ease(), new Frame() { public void at(float t) {
            v.setAlpha(t);
            float s = 1.04f - 0.04f * t;
            v.setScaleX(s); v.setScaleY(s);
        } }, new Runnable() { public void run() { settle(v); } });
    }

    // ---------- 5) พลิกการ์ด ----------
    /** พลิก rotationY รวม dur: ครึ่งแรก 0→90 ถึงกลางจึงเรียก swap แล้ว -90→0 · done เรียกตอนจบ/ยกเลิก (หลัง snap rotationY=0) · ยังไม่ start */
    static ValueAnimator flip(final View v, long dur, final Runnable swap, final Runnable done) {
        v.setCameraDistance(v.getResources().getDisplayMetrics().density * 8000f);
        v.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        final boolean[] sw = {false};
        return tween(dur, new LinearInterpolator(), new Frame() { public void at(float t) {
            if (!sw[0] && flipPastMid(t)) { sw[0] = true; swap.run(); }
            v.setRotationY(flipAngle(t));
        } }, new Runnable() { public void run() {
            if (!sw[0]) { sw[0] = true; swap.run(); }
            v.setRotationY(0f);
            v.setLayerType(View.LAYER_TYPE_NONE, null);
            if (done != null) done.run();
        } });
    }

    // ---------- 8) crossfade กลุ่มวิว ----------
    /** in = แสดง (alpha 0→1) · out = จางออกแล้ว GONE · ยังไม่ start · cancel = snap (in แสดงเต็ม, out GONE) */
    static ValueAnimator crossfade(final View[] in, final View[] out, long dur) {
        for (View v : in) { v.setAlpha(0f); v.setVisibility(View.VISIBLE); }
        layer(in, true); layer(out, true);
        return tween(dur, ease(), new Frame() { public void at(float t) {
            for (View v : in) v.setAlpha(t);
            for (View v : out) v.setAlpha(1f - t);
        } }, new Runnable() { public void run() {
            for (View v : out) { v.setVisibility(View.GONE); v.setAlpha(1f); }
            for (View v : in) v.setAlpha(1f);
            layer(in, false); layer(out, false);
        } });
    }

    // ---------- 6) press feedback ----------
    /** กดแล้วย่อ 0.96 + เข้มลง · ปล่อยคืนแบบเด้งเล็กน้อย · listener คืน false เสมอ (click/long-click/split-pick ทำงานตามเดิม) */
    static Press pressable(View v) { return pressable(v, true); }
    static Press pressable(View v, boolean dim) { Press p = new Press(v, dim); v.setOnTouchListener(p); return p; }

    static final class Press implements View.OnTouchListener {
        final View v;
        private final boolean dim;
        private ValueAnimator a;
        private float cur;   // 0 = ปกติ · 1 = กดเต็ม (เกินได้เล็กน้อยตอนเด้ง)
        private int gen;
        Press(View v, boolean dim) { this.v = v; this.dim = dim; }
        public boolean onTouch(View view, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: go(1f, PRESS_DOWN, false); break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: go(0f, PRESS_UP, true); break;
                default: break;
            }
            return false;
        }
        private void go(final float to, long dur, boolean spring) {
            gen++;
            final int g = gen;
            if (a != null) { ValueAnimator o = a; a = null; o.cancel(); }
            if (!enabled(v.getContext())) { apply(to); return; }
            final float from = cur;
            ValueAnimator n = ValueAnimator.ofFloat(0f, 1f);
            n.setDuration(dur);
            n.setInterpolator(spring ? new OvershootInterpolator(4f) : ease());
            n.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                public void onAnimationUpdate(ValueAnimator x) { if (g == gen) apply(from + (to - from) * ((Float) x.getAnimatedValue()).floatValue()); }
            });
            n.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator x) { if (g == gen) { apply(to); a = null; } }
            });
            a = n;
            n.start();
        }
        private void apply(float x) {
            cur = x;
            float s = 1f - (1f - PRESS_SCALE) * x;
            v.setScaleX(s); v.setScaleY(s);
            if (dim) v.setAlpha(Math.max(0f, Math.min(1f, 1f - PRESS_DIM * x)));
        }
        /** คืนค่าปกติทันที (เรียกตอน onPause) */
        void reset() {
            gen++;
            if (a != null) { ValueAnimator o = a; a = null; o.cancel(); }
            apply(0f);
        }
    }

    // ---------- 2) ตัวเลขนับขึ้น/ลง ----------
    /** tween ตัวเลขใน TextView ด้วย Handler ~30fps (ไม่ใช้ ValueAnimator 60fps) · null = แสดง none ทันที */
    static final class Counter implements Runnable {
        interface Fmt { String f(float v); }
        private final TextView tv;
        private final Fmt fmt;
        private final String none;
        private final long dur, fastDur;
        private final float minDelta;
        private final NumTween tw = new NumTween();
        private final Gate gate = new Gate(30);
        private float shown = Float.NaN, target = Float.NaN;
        private long lastChange;
        private boolean active;
        Counter(TextView tv, Fmt fmt, String none, long dur, long fastDur, float minDelta) {
            this.tv = tv; this.fmt = fmt; this.none = none; this.dur = dur; this.fastDur = fastDur; this.minDelta = minDelta;
            try { tv.setFontFeatureSettings("tnum"); } catch (Throwable ignored) {}   // ตัวเลขกว้างเท่ากัน ไม่แกว่งตอนนับ
        }
        void set(Float v) {
            if (v == null) { stop(); shown = Float.NaN; target = Float.NaN; put(none); return; }
            float to = v.floatValue();
            if (active && to == target) return;
            if (!active && to == shown) return;
            long now = SystemClock.uptimeMillis();
            float cur = shown;
            boolean can = !Float.isNaN(cur) && enabled(tv.getContext()) && tv.isShown() && shouldTween(cur, to, minDelta);
            if (!can) { stop(); shown = to; target = to; lastChange = now; put(fmt.f(to)); return; }
            long d = now - lastChange < 1500 ? fastDur : dur;
            lastChange = now;
            tw.begin(cur, to, now, d);
            target = to;
            active = true;
            gate.reset();
            h().removeCallbacks(this);
            h().postDelayed(this, 33);
        }
        public void run() {
            if (!active) return;
            long now = SystemClock.uptimeMillis();
            if (tw.done(now)) { finishNow(); return; }
            if (gate.allow(now)) { shown = tw.at(now); put(fmt.f(shown)); }
            h().postDelayed(this, 33);
        }
        private void finishNow() { active = false; shown = target; put(fmt.f(target)); }
        private void stop() { active = false; h().removeCallbacks(this); }
        /** จบทันทีที่ค่าปลายทาง (onPause) */
        void finish() { if (active) finishNow(); h().removeCallbacks(this); }
        /** จบ + ลืมค่าที่แสดง → ค่าถัดไปขึ้นทันทีไม่นับ (กลับมาจากแอปอื่น) */
        void reset() { finish(); shown = Float.NaN; target = Float.NaN; }
        private void put(String s) { if (!TextUtils.equals(tv.getText(), s)) tv.setText(s); }
    }

    // ---------- 8) สลับข้อความ/รูป: จางออก → เปลี่ยน → เลื่อนขึ้นจางเข้า ----------
    static final class Swap {
        interface Setter { void apply(Object o); }
        private final View v;
        private final Setter setter;
        private final Gate gate;
        private final float shift;
        private ValueAnimator a;
        private Object last;
        private boolean has;
        private int gen;
        /** minGapMs = ห่างกันอย่างน้อยเท่านี้จึง animate (ถี่กว่า = เปลี่ยนทันที) · shiftPx = ระยะเลื่อน (12dp) */
        Swap(View v, Setter s, long minGapMs, float shiftPx) { this.v = v; this.setter = s; this.gate = new Gate(minGapMs); this.shift = shiftPx; }
        void to(Object val) {
            if (has && (val == null ? last == null : val.equals(last))) return;
            has = true; last = val;
            boolean anim = enabled(v.getContext()) && v.isShown() && gate.allow(SystemClock.uptimeMillis());
            gen++;
            if (a != null) { ValueAnimator o = a; a = null; o.cancel(); }
            if (!anim) { setter.apply(val); settle(v); return; }
            final int g = gen;
            final Object target = val;
            final boolean[] done = {false};
            a = tween(SWAP_DUR, new LinearInterpolator(), new Frame() { public void at(float t) {
                if (g != gen) return;
                if (!done[0] && swapPastMid(t)) { done[0] = true; setter.apply(target); }
                v.setAlpha(swapAlpha(t));
                v.setTranslationY(swapOffset(t, shift));
            } }, new Runnable() { public void run() {
                if (g != gen) return;
                if (!done[0]) { done[0] = true; setter.apply(target); }
                settle(v);
            } });
            a.start();
        }
        void finish() { if (a != null) { ValueAnimator o = a; a = null; o.cancel(); } }
    }

    // ---------- พัลส์แถบชาร์จ (ข้อยกเว้นเดียวของ animation ต่อเนื่อง) ----------
    /** alpha 0.75↔1.0 รอบละ 1.6 วิ ขยับทีละ 100ms ด้วย Handler · หยุดเองเมื่อ view ไม่แสดง · want(false)/stop() คืน alpha 1 */
    static final class Pulse implements Runnable {
        private final View v;
        private boolean on;
        private float phase;
        Pulse(View v) { this.v = v; }
        void want(boolean w) { if (w) start(); else stop(); }
        private void start() {
            if (on || !enabled(v.getContext()) || !v.isShown()) return;
            on = true; phase = 0f;
            h().postDelayed(this, PULSE_STEP);
        }
        void stop() {
            h().removeCallbacks(this);
            if (on || v.getAlpha() != 1f) v.setAlpha(1f);
            on = false;
        }
        public void run() {
            if (!on) return;
            if (!v.isShown()) { stop(); return; }
            phase = pulseNextPhase(phase);
            v.setAlpha(pulseAlpha(phase));
            h().postDelayed(this, PULSE_STEP);
        }
    }
}
