package com.oakhen.ex2dev;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.ImageView;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * ม่านภาพนิ่ง: คลุมจอด้วยภาพแคปของหน้าจอ "ก่อน" สั่งย่อ/ขยายหน้าต่าง แล้วเปิดม่านเมื่อหน้าต่างจริงพร้อม
 * → ไม่เห็นหน้าหลักแวบ / หน้าต่างกระโดดกลางจอ (Android 9 ย้ายหน้าต่างเต็มจอ → freeform ต้องผ่านกรอบกลางจอก่อน)
 *  - ไม่มีงานต่อเฟรมใน Java: ภาพนิ่งหนึ่งภาพ + setClipBounds / alpha (ViewPropertyAnimator ทำบน RenderThread)
 *  - กฎโปรเจกต์ "ซ้อนเต็มจอต้องเฝ้าเกียร์": เปิดม่านเฉพาะตอนเกียร์ P (4) · เธรดเฝ้าเกียร์ทุก 250 ms ถ้าไม่ใช่ P/อ่านไม่ได้ → ปิดทันที
 *    · เพดานเวลา MAX_MS กันค้างถ้างานจัดหน้าต่างพัง
 *  - ภาพแคปใช้ SurfaceControl.screenshot ตัวเดียวกับ AvmCapture (ใช้บนรถแล้ว) · ใช้ไม่ได้ = ไม่มีม่าน (ทำงานต่อได้ แค่เห็นช่วงเปลี่ยน)
 */
final class SplitCurtain {
    static final String TAG = "EX2SplitCurtain";
    static final int GEAR_PARK = 4;           // AOSP VehicleGear: N=1 R=2 P=4 D=8
    private static final long MAX_MS = 6000;

    private static volatile ImageView sView;  // เขียนบน main เท่านั้น (เธรดเฝ้าเกียร์อ่าน)
    private static volatile boolean sOn;
    private static volatile int sToken;
    private static Handler sMain;

    private SplitCurtain() {}

    private static Handler main() {
        if (sMain == null) sMain = new Handler(Looper.getMainLooper());
        return sMain;
    }

    static boolean isOn() { return sOn; }

    /** เกียร์ P จริง ๆ เท่านั้น (อ่านไม่ได้ = ไม่ใช่) */
    static boolean parked(Context app) {
        try {
            Integer g = ReverseWatch.readGear(app);
            return g != null && g == GEAR_PARK;
        } catch (Throwable t) { return false; }
    }

    /** เรียกจากเธรด split/worker เท่านั้น (บล็อกจนม่านขึ้นจอ) · true = ม่านขึ้นแล้ว */
    static boolean show(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (sOn) return true;
        if (!parked(app)) return false;   // ไม่ใช่ P / อ่านไม่ได้ = ไม่ซ้อนอะไรเต็มจอ
        final Point real = new Point(), area = new Point();
        WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealSize(real);
        wm.getDefaultDisplay().getSize(area);   // พื้นที่แอพ (บนรถไม่รวมแถบล่างของรถ → ม่านไม่บังแถบนั้น)
        final Bitmap shot;
        try {
            Object b = Class.forName("android.view.SurfaceControl")
                    .getMethod("screenshot", Rect.class, int.class, int.class, int.class)
                    .invoke(null, new Rect(0, 0, real.x, real.y), real.x, real.y, 0);
            shot = (Bitmap) b;
        } catch (Throwable t) { Log.w(TAG, "screenshot: " + t); return false; }
        if (shot == null) return false;
        final CountDownLatch added = new CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicBoolean gaveUp = new java.util.concurrent.atomic.AtomicBoolean();
        main().post(new Runnable() {
            public void run() {
                try {
                    if (gaveUp.get() || sView != null) return;   // show() หมดเวลารอไปแล้ว / มีม่านอยู่แล้ว
                    final ImageView iv = new ImageView(app);
                    iv.setScaleType(ImageView.ScaleType.MATRIX);   // เมทริกซ์ตรง = ภาพมุมซ้ายบนขนาดจริง (ตัดแถบล่างออกเอง)
                    iv.setImageBitmap(shot);
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(area.x, area.y,
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,   // หน้าต่างลอยจาก Service วาดแบบซอฟต์แวร์ถ้าไม่ขอ → ภาพเต็มจอช้า/กระตุก
                            PixelFormat.TRANSLUCENT);   // ต้องโปร่งใสได้ — ตอนเปิดม่านครึ่งหนึ่งใช้ clip
                    lp.gravity = Gravity.TOP | Gravity.START;
                    ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).addView(iv, lp);
                    sView = iv;
                    sOn = true;
                    // ตัวกันค้างผูกกับ "ม่านแผ่นนี้" และตั้งทันทีที่ขึ้นจอ (ไม่ขึ้นกับว่า show() ยังรออยู่ไหม):
                    // เพดานเวลา + เธรดเฝ้าเกียร์ 250 ms (ไม่ใช่ P / อ่านไม่ได้ = เอาออกทันที)
                    main().postDelayed(new Runnable() {
                        public void run() { if (sView == iv) { Log.w(TAG, "ม่านค้างเกิน " + MAX_MS + " ms → เอาออก"); removeNow(app, false); } }
                    }, MAX_MS);
                    new Thread(new Runnable() {
                        public void run() {
                            while (sView == iv) {
                                SystemClock.sleep(250);
                                if (sView != iv) return;
                                if (!parked(app)) {
                                    Log.i(TAG, "เกียร์ไม่ใช่ P → เปิดม่าน");
                                    main().postAtFrontOfQueue(new Runnable() { public void run() { if (sView == iv) removeNow(app, false); } });
                                    return;
                                }
                            }
                        }
                    }, "ex2-curtain-gear").start();
                } catch (Throwable t) {
                    Log.w(TAG, "addView: " + t);
                } finally {
                    added.countDown();
                }
            }
        });
        boolean in = false;
        try { in = added.await(800, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        if (!in) {   // main ช้า: ยกเลิก — ถ้า runnable กำลังทำอยู่แล้วจนม่านขึ้น ตัวกันค้างของมันเองจะเอาออก (≤ MAX_MS / เกียร์)
            gaveUp.set(true);
            Log.w(TAG, "main ช้า ไม่ใช้ม่านรอบนี้");
            main().post(new Runnable() { public void run() { removeNow(app, false); } });   // FIFO: ถ้าม่านขึ้นช้า ก็ถูกเอาออกต่อท้ายทันที
            return false;
        }
        return sOn;
    }

    /** ให้เห็นภาพนิ่งเฉพาะในกรอบ r (นอกกรอบโปร่งใส เห็นหน้าต่างจริง) — กรอบที่ยังว่างรอตัวเลือกแอพเลื่อนเข้า */
    static void keepOnly(final Rect r) {
        main().post(new Runnable() {
            public void run() { if (sView != null) sView.setClipBounds(r); }
        });
    }

    /** ปิดม่านหลัง delayMs · fade = จางหาย 160 ms (ไม่ fade = หายทันที) — เรียกจากเธรดไหนก็ได้ */
    static void hide(final Context ctx, final boolean fade, long delayMs) {
        final Context app = ctx.getApplicationContext();
        final int token = sToken;
        main().postDelayed(new Runnable() {
            public void run() { if (token == sToken) removeNow(app, fade); }
        }, Math.max(0, delayMs));
    }

    private static void removeNow(Context app, boolean fade) {
        final ImageView v = sView;
        if (v == null) { sOn = false; return; }
        sView = null; sOn = false; sToken++;
        final WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        final Runnable rm = new Runnable() {
            public void run() {
                v.setImageDrawable(null);   // ไม่ recycle ภาพ: removeView ทำงานทีหลัง เฟรมที่ค้างอยู่จะวาดภาพที่ recycle แล้ว = แอพแครช (เจอบนเครื่องจำลอง) → ปล่อยให้ GC เก็บ
                try { wm.removeView(v); } catch (Throwable ignored) {}
            }
        };
        if (fade) v.animate().alpha(0f).setDuration(160).withEndAction(rm).start();
        else rm.run();
    }
}
