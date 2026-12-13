package com.oakhen.ex2dev;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * หน้า "อัปเดตแอป": EX2 BY OAKHEN (GitHub Releases) + แอปที่ลงไว้ (APKPure, เลือกเวอร์ชันที่ลงเครื่องนี้ได้)
 * ตรวจเมื่อกดเท่านั้น (ไม่โหลดเองเบื้องหลัง — ใช้เน็ตจากมือถือ) · โหลดทีละแอป
 * หน้าตาตาม OakUi (ดีไซน์หน้าหลัก Tesla): พื้นดำ การ์ดมุม 28 ปุ่มแคปซูล 64dp
 */
public class UpdateActivity extends Activity {
    private static final int BG = OakUi.BG, CARD = OakUi.SURFACE, CLAY = OakUi.ACC_TXT, CREAM = OakUi.TXT, MUTED = OakUi.TXT2;
    private LinearLayout list;
    private TextView checkAll;
    private volatile boolean busy;

    private final class Row {
        String pkg, label; TextView name, status, btn; AppUpdater.Candidate cand;
    }
    private final java.util.List<Row> rows = new java.util.ArrayList<Row>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        OakUi.SafeFrame frame = new OakUi.SafeFrame(this);   // เนื้อหาจบที่ y=968 (แถบระบบรถ)
        frame.setBackgroundColor(BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setVerticalScrollBarEnabled(false);
        frame.addView(scroll, new android.widget.FrameLayout.LayoutParams(-1, -1));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(OakUi.EDGE), dp(24), dp(56), dp(OakUi.EDGE));   // ขวา 56 เว้นกล่อง ☰
        scroll.addView(root);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = OakUi.text(this, "อัปเดตแอป", 38, CREAM, OakUi.medium());
        title.setIncludeFontPadding(true);
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        checkAll = pill("ตรวจอัปเดตทั้งหมด", true);
        checkAll.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { checkAll(); } });
        head.addView(checkAll, new LinearLayout.LayoutParams(-2, dp(OakUi.BTN_H)));
        root.addView(head);
        TextView note = OakUi.text(this, "แอปทั่วไปโหลดจาก APKPure — เลือกเวอร์ชันใหม่สุดที่ลง Android 9 ได้ และติดตั้งเฉพาะไฟล์ที่ลายเซ็นตรงกับแอปที่ลงอยู่ · ไฟล์ใหญ่ ใช้เน็ตมือถือ", 16, MUTED, OakUi.regular());
        note.setIncludeFontPadding(true);
        root.addView(note, top(12));

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list, top(OakUi.GAP));
        addRow(getPackageName(), "EX2 BY OAKHEN");
        for (String[] a : AppUpdater.apps(this)) if (AppUpdater.installed(this, a[0]) != null) addRow(a[0], a[1]);
        setContentView(frame);
    }

    private void addRow(String pkg, String label) {
        final Row r = new Row();
        r.pkg = pkg; r.label = label;
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(bg(CARD));
        card.setMinimumHeight(dp(96));
        card.setPadding(dp(24), dp(16), dp(24), dp(16));
        ImageView ic = new ImageView(this);
        try { Drawable d = getPackageManager().getApplicationIcon(pkg); ic.setImageDrawable(d); } catch (Throwable ignored) {}
        card.addView(ic, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(20), 0, dp(16), 0);
        PackageInfo pi = AppUpdater.installed(this, pkg);
        r.name = OakUi.text(this, "", 20, CREAM, OakUi.medium());
        r.name.setIncludeFontPadding(true);
        texts.addView(r.name);
        refreshName(r);
        r.status = OakUi.text(this, "กด \"ตรวจอัปเดตทั้งหมด\"", 16, MUTED, OakUi.regular());
        r.status.setIncludeFontPadding(true);
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(-2, -2);
        stl.topMargin = dp(4);
        texts.addView(r.status, stl);
        card.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        r.btn = pill("อัปเดต", true);
        r.btn.setVisibility(View.GONE);
        r.btn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { update(r); } });
        card.addView(r.btn, new LinearLayout.LayoutParams(-2, dp(OakUi.BTN_H)));
        list.addView(card, top(12));
        rows.add(r);
    }

    private void refreshName(Row r) {
        PackageInfo pi = AppUpdater.installed(this, r.pkg);
        r.name.setText(r.label + "   " + (r.pkg.equals(getPackageName()) ? "build " + AppUpdater.ownBuild(this) : (pi != null ? pi.versionName : "")));
    }

    private void checkAll() {
        if (busy) return;
        busy = true;
        checkAll.setText("กำลังตรวจ…");
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            public void run() {
                for (final Row r : rows) {
                    ui(r, "กำลังตรวจ…", false);
                    String[] msg = {""};
                    r.cand = r.pkg.equals(getPackageName()) ? AppUpdater.checkOakhen(app, msg) : AppUpdater.check(app, r.pkg, r.label, msg);
                    ui(r, msg[0], r.cand != null);
                }
                busy = false;
                runOnUiThread(new Runnable() { public void run() { checkAll.setText("ตรวจอีกครั้ง"); } });
            }
        }, "ex2-update-check").start();
    }

    private void update(final Row r) {
        if (busy || r.cand == null) return;
        busy = true;
        final Context app = getApplicationContext();
        ui(r, r.cand.oakhen ? "กำลังโหลด… (แอปนี้จะปิดแล้วเปิดใหม่เองตอนติดตั้ง)" : "กำลังโหลด…", false);
        new Thread(new Runnable() {
            public void run() {
                String[] msg = {""};
                boolean ok = AppUpdater.update(app, r.cand, new AppUpdater.Progress() {
                    public void on(String m) { ui(r, m, false); }
                }, msg);
                if (ok) r.cand = null;
                ui(r, msg[0], !ok && r.cand != null);
                busy = false;
            }
        }, "ex2-update").start();
    }

    private void ui(final Row r, final String msg, final boolean showBtn) {
        runOnUiThread(new Runnable() {
            public void run() {
                r.status.setText(msg);
                refreshName(r);
                r.status.setTextColor(showBtn ? CLAY : MUTED);
                r.btn.setVisibility(showBtn ? View.VISIBLE : View.GONE);
            }
        });
    }

    private TextView pill(String s, boolean primary) {
        TextView t = OakUi.text(this, s, 19, primary ? OakUi.ON_ACC : CREAM, OakUi.medium());
        t.setIncludeFontPadding(true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(primary ? OakUi.primary(this, OakUi.R_PILL) : OakUi.button(this, OakUi.R_PILL));
        t.setPadding(dp(32), 0, dp(32), 0);
        return t;
    }

    private GradientDrawable bg(int color) {
        return OakUi.round(this, color, OakUi.R_CARD);
    }

    private LinearLayout.LayoutParams top(int m) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(m);
        return lp;
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
