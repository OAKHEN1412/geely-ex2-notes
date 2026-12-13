package com.oakhen.ex2dev;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * ช่องแบ่งจอที่ว่าง (กดแบ่งจอใหม่ / แอพในช่องถูกปิด/crash/เปิดไม่ขึ้น) → แสดงตารางแอพในกรอบของช่องนั้น
 * แตะแอพ = เปิดแอพนั้นเข้าช่องเดิม — ตัวเลือกค้างอยู่จนผู้เรียกปิดเอง (หน้าต่างแอพขึ้นแล้ว) ไม่ให้เห็นหน้าหลักแวบ
 * ✕ = ผู้เรียกตัดสิน (แบ่งจอ 2 ช่อง: จบแบ่งจอ อีกแอพเต็มจอ · ชุดหลายช่อง: ปิดแค่ตัวเลือก)
 * เลื่อนเข้าจากขอบขวาด้วย ViewPropertyAnimator (RenderThread ไม่มีงาน Java ต่อเฟรม) · เป้าแตะใหญ่ (จอรถ)
 * หน้าตาตาม OakUi (ดีไซน์หน้าหลัก Tesla): พื้นดำ OLED, หัวข้อ + ปุ่มปิดแคปซูล 64dp, ช่องแอปโปร่งใสกดแล้วเป็นพื้นปุ่ม
 * รายชื่อ+ไอคอนโหลดเบื้องหลังครั้งเดียวแล้วเก็บไว้ (บนรถโหลด ~5 วิ → preload ตอนเปิดเมนู ☰ / เริ่มแบ่งจอ)
 */
final class SlotPicker {
    interface OnPick { void pick(int slot, ComponentName cn); void close(int slot); }
    static final long SLIDE_MS = 260;

    private static final class Entry {
        final ComponentName cn; final Drawable icon; final String label;
        Entry(ComponentName cn, Drawable icon, String label) { this.cn = cn; this.icon = icon; this.label = label; }
    }

    private static volatile List<Entry> sCache;
    private static boolean sLoading;
    private static final List<Runnable> sWaiting = new ArrayList<Runnable>();
    private static final SparseArray<View> sViews = new SparseArray<View>();
    private static Handler sMain;

    private SlotPicker() {}

    private static Handler main() {
        if (sMain == null) sMain = new Handler(Looper.getMainLooper());
        return sMain;
    }

    /** โหลดรายชื่อแอพล่วงหน้า (เรียกตอนเริ่มแบ่งจอ) — ไม่ใช้เธรด split เพื่อไม่ถ่วงการจัดหน้าต่าง */
    private static long sLoadedAt;

    static synchronized void preload(final Context app, final Runnable done) {
        if (sCache != null) {
            if (done != null) main().post(done);
            if (sLoading || System.currentTimeMillis() - sLoadedAt < 60000) return;
            // มีรายการเดิมใช้ไปก่อน แล้วโหลดใหม่เบื้องหลัง (แอพที่ลงใหม่/ลบไป)
        } else if (done != null) sWaiting.add(done);   // โหลดค้างอยู่ก็รอผลรอบเดียวกัน
        if (sLoading) return;
        sLoading = true;
        new Thread(new Runnable() {
            public void run() {
                PackageManager pm = app.getPackageManager();
                List<Entry> out = new ArrayList<Entry>();
                try {
                    for (ResolveInfo r : SplitScreen.launchables(app)) {
                        out.add(new Entry(new ComponentName(r.activityInfo.packageName, r.activityInfo.name),
                                r.loadIcon(pm), String.valueOf(r.loadLabel(pm))));
                    }
                } catch (Throwable ignored) {}
                List<Runnable> w;
                synchronized (SlotPicker.class) {
                    sCache = out; sLoading = false; sLoadedAt = System.currentTimeMillis();
                    w = new ArrayList<Runnable>(sWaiting); sWaiting.clear();
                }
                for (Runnable r : w) main().post(r);
            }
        }, "ex2-slot-load").start();
    }

    static boolean showing(int slot) { return sViews.get(slot) != null; }

    /** เรียกบน main thread · exclude = แพ็กเกจที่อยู่ในช่องอื่นแล้ว (ไม่ให้เลือกซ้ำ — จะไปดึงหน้าต่างเดิมมา) */
    static void show(final Context app, final int slot, final Rect r, final Set<String> exclude, final OnPick cb, boolean slideIn) {
        remove(app, slot);
        final WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        final FrameLayout root = new FrameLayout(app);   // โปร่งใส — ตัว panel ข้างในเลื่อนเข้า
        final LinearLayout col = new LinearLayout(app);
        col.setBackgroundColor(OakUi.BG);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(app, OakUi.EDGE), dp(app, 24), dp(app, OakUi.EDGE), dp(app, 16));
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout head = new LinearLayout(app);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(app);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = OakUi.text(app, "เลือกแอปฝั่งนี้", 26, OakUi.TXT, OakUi.medium());
        title.setIncludeFontPadding(true);
        titles.addView(title);
        TextView sub = OakUi.text(app, "แตะแอปเพื่อเปิดในช่องนี้", 16, OakUi.TXT2, OakUi.regular());
        sub.setIncludeFontPadding(true);
        LinearLayout.LayoutParams subl = new LinearLayout.LayoutParams(-2, -2);
        subl.topMargin = dp(app, 4);
        titles.addView(sub, subl);
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));
        View x = OakUi.pill(app, OakUi.Ic.CLOSE, "ปิด", false, new View.OnClickListener() { public void onClick(View v) { cb.close(slot); } });
        head.addView(x, new LinearLayout.LayoutParams(-2, dp(app, OakUi.BTN_H)));
        col.addView(head);

        final ScrollView scroll = new ScrollView(app);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, 0, 1);
        sl.topMargin = dp(app, OakUi.GAP);
        col.addView(scroll, sl);

        final int cellW = dp(app, 160);
        final int cols = Math.max(1, (r.width() - dp(app, OakUi.EDGE * 2)) / (cellW + dp(app, 8)));
        final Runnable fill = new Runnable() {
            public void run() {
                scroll.removeAllViews();
                List<Entry> list = sCache;
                if (list == null) {
                    TextView t = OakUi.text(app, "กำลังโหลดรายชื่อแอป…", 18, OakUi.TXT2, OakUi.regular());
                    t.setIncludeFontPadding(true);
                    scroll.addView(t);
                    return;
                }
                GridLayout grid = new GridLayout(app);
                grid.setColumnCount(cols);
                for (final Entry e : list) {
                    if (exclude != null && exclude.contains(e.cn.getPackageName())) continue;
                    View cell = cell(app, e);
                    cell.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            if (sPicked) return;   // กันแตะซ้ำระหว่างรอแอพขึ้น
                            sPicked = true;
                            v.setAlpha(0.5f);
                            cb.pick(slot, e.cn);   // ตัวเลือกยังค้างอยู่ — ผู้เรียกปิดเมื่อหน้าต่างแอพพร้อม
                        }
                    });
                    GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
                    lp.width = cellW;
                    lp.setMargins(dp(app, 4), dp(app, 4), dp(app, 4), dp(app, 4));
                    grid.addView(cell, lp);
                }
                scroll.addView(grid);
            }
        };
        fill.run();
        if (sCache == null) preload(app, new Runnable() { public void run() { if (showing(slot)) fill.run(); } });

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(r.width(), r.height(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,   // ตารางแอพ+แอนิเมชันเลื่อนเข้า: ต้องวาดด้วย GPU (ซอฟต์แวร์ = กระตุกบนรถ)
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = r.left;
        lp.y = r.top;
        sPicked = false;
        if (slideIn) col.setTranslationX(r.width());   // เริ่มนอกกรอบขวา (ถูกตัดโดยขอบหน้าต่าง = เลื่อนเข้าจากขอบจอ)
        try {
            wm.addView(root, lp); sViews.put(slot, root); TapExclude.apply(root, lp);
            if (slideIn) col.animate().translationX(0).setDuration(SLIDE_MS)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
        } catch (Throwable ignored) {}
    }

    private static volatile boolean sPicked;

    /** ผู้เรียกให้เลือกใหม่ได้อีก (เปิดแอพที่เลือกไม่สำเร็จ) */
    static void rearm() {
        sPicked = false;
        for (int i = 0; i < sViews.size(); i++) fadeBack(sViews.valueAt(i));
    }

    private static void fadeBack(View v) {
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) fadeBack(g.getChildAt(i)); }
        else v.setAlpha(1f);
    }

    /** เรียกบน main thread */
    static void remove(Context app, int slot) {
        View v = sViews.get(slot);
        if (v == null) return;
        sViews.remove(slot);
        try { ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).removeView(v); } catch (Throwable ignored) {}
    }

    /** เรียกบน main thread */
    static void clearAll(Context app) {
        WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        for (int i = 0; i < sViews.size(); i++) { try { wm.removeView(sViews.valueAt(i)); } catch (Throwable ignored) {} }
        sViews.clear();
    }

    /** ซ่อน/แสดงทั้งหมดชั่วคราว (เช่น กดหน้าหลักทับแบ่งจอ) */
    static void setVisible(boolean on) {
        for (int i = 0; i < sViews.size(); i++) sViews.valueAt(i).setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private static View cell(Context app, Entry e) {
        LinearLayout c = new LinearLayout(app);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(app, 8), dp(app, 16), dp(app, 8), dp(app, 14));
        c.setBackground(OakUi.pressBg(app, 0, OakUi.FILL, OakUi.R_BTN));   // โปร่งใส กดแล้วเป็นพื้นปุ่ม (จาง 120ms)
        ImageView iv = new ImageView(app);
        iv.setImageDrawable(e.icon);
        c.addView(iv, new LinearLayout.LayoutParams(dp(app, 76), dp(app, 76)));
        TextView tv = OakUi.text(app, e.label, 17, OakUi.TXT, OakUi.regular());
        tv.setIncludeFontPadding(true);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(2);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, -2);
        tl.topMargin = dp(app, 10);
        c.addView(tv, tl);
        return c;
    }

    private static int dp(Context c, int v) { return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f); }
}
