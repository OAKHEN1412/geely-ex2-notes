package com.oakhen.ex2dev;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * พื้นหลังดำเต็มจอใต้หน้าต่างแบ่งจอ — ไม่ให้เห็นวอลเปเปอร์ตามช่อง/แถบบน
 * หน้าต่าง freeform อยู่เหนือ stack fullscreen เสมอ → activity นี้ (fullscreen) อยู่ข้างหลังพอดี
 * ถ้าปิดหน้าต่างหมดจะเห็นหน้านี้: แตะ = กลับหน้าหลัก
 *
 * ตอนนี้ใช้เฉพาะชุด CarPlay (กรอบไม่เต็มพื้นที่ ต้องมีพื้นรอง) · ชุดแบ่งจอธรรมดา/quick split ไม่เปิดหน้านี้แล้ว:
 * เปิดเต็มจอทับแอพที่กำลังย่อ = แอพโดน onStop (เพลงหยุด) — ดู DESIGN NOTE ใน SplitScreen
 */
public class SplitBackdropActivity extends Activity {
    private static WeakReference<SplitBackdropActivity> sCurrent;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sCurrent = new WeakReference<SplitBackdropActivity>(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        TextView t = new TextView(this);
        t.setText("แตะเพื่อกลับหน้าหลัก");
        t.setTextColor(0xFF5F6368);
        t.setTextSize(16);
        root.addView(t, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP
                        && !SplitBackButtons.onBackdropTap(SplitBackdropActivity.this, e.getRawX(), e.getRawY())) goHome();
                return true;
            }
        });
        setContentView(root);
    }

    private static volatile boolean sVisible;

    /** พื้นดำยังมองเห็นอยู่ = แบ่งจอยังอยู่บนจอ (ไม่ถูกหน้าหลัก/แอพเต็มจอบัง) */
    static boolean isVisible() { return sVisible; }

    @Override protected void onStart() { super.onStart(); sVisible = true; }
    /** ได้โฟกัส = ถูกดึงขึ้นบนสุด (แตะตัวเลือกแอพ/ร่องที่ทับพื้นดำ) → ดันหน้าต่างแบ่งจอกลับขึ้นไป */
    @Override protected void onResume() { super.onResume(); SplitBackButtons.raise(this); }
    @Override protected void onStop() {
        super.onStop();
        sVisible = false;
        if (isFinishing() || isChangingConfigurations()) return;
        // ถูกบัง → ให้รอบตรวจของแบ่งจอตัดสินจากลำดับหน้าต่างจริงทันที
        // (หน้าหลัก = จบแบ่งจอ · กล้องถอย/สายเข้า/แอพอื่น = แค่ซ่อนปุ่ม · จอดับ = ไม่ทำอะไร)
        SplitBackButtons.checkNow(this);
    }

    private void goHome() {
        final Context app = getApplicationContext();   // จบแบ่งจอ: หน้าต่างกลับเต็มจอ ปุ่ม/ตัวเลือกแอพไม่ลอยค้าง
        SplitScreen.worker().post(new Runnable() { public void run() { SplitScreen.endSession(app); } });
        finish();
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {}
    }

    /** ปิดพื้นหลัง (ตอนคืนเต็มจอ) */
    static void dismiss() {
        final SplitBackdropActivity a = sCurrent != null ? sCurrent.get() : null;
        if (a != null && !a.isFinishing()) {   // อาจถูกเรียกจากเธรดเบื้องหลัง (exitAll) → ปิดบน UI thread
            a.runOnUiThread(new Runnable() { public void run() { if (!a.isFinishing()) a.finish(); } });
        }
    }
}
