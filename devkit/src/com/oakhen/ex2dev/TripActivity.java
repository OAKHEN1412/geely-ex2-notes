package com.oakhen.ex2dev;

import android.app.Activity;
import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * หน้า "บันทึกการเดินทาง": สรุปเดือนนี้ + รายการทริป/การชาร์จ (ใหม่ → เก่า)
 * ค่าใช้จ่าย = kWh ที่ใช้ (แบตที่ลด × ความจุ) × ราคาต่อหน่วย · แตะทริป = ใส่ค่าใช้จ่ายจริงเอง
 * หน้าตาตาม OakUi (ดีไซน์หน้าหลัก Tesla): พื้นดำ การ์ดมุม 28 ตัวเลขสรุปใหญ่น้ำหนักบาง
 */
public class TripActivity extends Activity {
    private static final int BG = OakUi.BG, CARD = OakUi.SURFACE, CLAY = OakUi.ACC_TXT, CREAM = OakUi.TXT, MUTED = OakUi.TXT2;
    private LinearLayout list;
    private TextView live, summary, settings;
    private final Handler ui = new Handler();
    private final Runnable liveTick = new Runnable() {
        public void run() { live.setText(TripLog.live().isEmpty() ? "กำลังเริ่มอ่านค่าจากรถ…" : TripLog.live()); ui.postDelayed(this, 2000); }
    };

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

        TextView title = OakUi.text(this, "บันทึกการเดินทาง", 38, CREAM, OakUi.medium());
        title.setIncludeFontPadding(true);
        root.addView(title);
        live = text("", 16, MUTED);
        root.addView(live, top(6));

        summary = OakUi.text(this, "", 30, CREAM, OakUi.light());   // ตัวเลขสรุปใหญ่น้ำหนักบาง
        summary.setIncludeFontPadding(true);
        summary.setLineSpacing(0, 1.25f);
        summary.setBackground(bg(CARD));
        summary.setPadding(dp(28), dp(24), dp(28), dp(24));
        root.addView(summary, top(OakUi.GAP + 4));

        settings = OakUi.text(this, "", 18, CLAY, OakUi.medium());
        settings.setIncludeFontPadding(true);
        settings.setGravity(Gravity.CENTER_VERTICAL);
        settings.setMinHeight(dp(OakUi.BTN_H));
        settings.setPadding(dp(28), 0, dp(28), 0);
        settings.setBackground(OakUi.pressBg(this, 0, OakUi.FILL, OakUi.R_PILL));
        settings.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { editSettings(); } });
        root.addView(settings, top(8));

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list, top(8));
        setContentView(frame);
    }

    @Override protected void onResume() { super.onResume(); render(); ui.post(liveTick); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(liveTick); }

    private void render() {
        final float cap = TripLog.capacity(this), price = TripLog.price(this);
        settings.setText(String.format(Locale.US, "ค่าไฟ %.2f ฿/kWh · แบต %.1f kWh  (แตะเพื่อแก้)", price, cap));
        List<Object> all = TripLog.readAll(this);
        Calendar c = Calendar.getInstance();
        int month = c.get(Calendar.MONTH), year = c.get(Calendar.YEAR);
        int n = 0; double km = 0, kwh = 0, baht = 0;
        for (Object o : all) {
            if (!(o instanceof TripState.Trip)) continue;
            TripState.Trip t = (TripState.Trip) o;
            c.setTimeInMillis(t.start);
            if (c.get(Calendar.MONTH) != month || c.get(Calendar.YEAR) != year) continue;
            n++; km += t.km; kwh += TripState.kwh(t, cap); baht += TripState.cost(t, cap, price);
        }
        summary.setText(n == 0 ? "เดือนนี้ยังไม่มีทริป — ขับรถแล้วทริปจะบันทึกเอง (จอด P 2 นาทีหรือดับรถ = จบทริป)"
                : String.format(Locale.US, "เดือนนี้  %d ทริป · %.1f km · %.1f kWh · ฿%.0f\nเฉลี่ย %.1f kWh/100 km · ฿%.2f/km",
                    n, km, kwh, baht, km > 0 ? kwh / km * 100 : 0, km > 0 ? baht / km : 0));

        list.removeAllViews();
        List<Object> rev = new ArrayList<Object>(all);
        Collections.reverse(rev);
        SimpleDateFormat day = new SimpleDateFormat("EEE d MMM HH:mm", new Locale("th", "TH"));
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        int shown = 0;
        for (Object o : rev) {
            if (++shown > 200) break;
            if (o instanceof TripState.Charge) {
                TripState.Charge ch = (TripState.Charge) o;
                TextView t = text(String.format(Locale.US, "ชาร์จ  %.0f%% → %.0f%%  (+%.1f kWh)  ก่อน %s",
                        ch.from, ch.to, (ch.to - ch.from) / 100 * cap, day.format(new Date(ch.at))), 16, MUTED);
                OakUi.Ic bolt = new OakUi.Ic(OakUi.Ic.BOLT, OakUi.OK);   // ไอคอนเส้นแทน emoji ⚡
                bolt.setBounds(0, 0, dp(20), dp(20));
                t.setCompoundDrawablesRelative(bolt, null, null, null);
                t.setCompoundDrawablePadding(dp(10));
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(dp(28), dp(14), dp(28), dp(6));
                list.addView(t);
                continue;
            }
            final TripState.Trip t = (TripState.Trip) o;
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(OakUi.pressBg(this, CARD, OakUi.PRESS, OakUi.R_CARD));
            card.setPadding(dp(28), dp(20), dp(28), dp(20));
            long mins = Math.max(1, (t.end - t.start) / 60000);
            card.addView(text(day.format(new Date(t.start)) + " – " + hm.format(new Date(t.end)) + "  (" + mins + " นาที)", 19, CREAM));
            double k = TripState.kwh(t, cap), cost = TripState.cost(t, cap, price);
            String soc = t.socStart >= 0 && t.socEnd >= 0 ? String.format(Locale.US, "แบต %.0f%% → %.0f%%", t.socStart, t.socEnd) : "แบต ?";
            card.addView(text(String.format(Locale.US, "%.1f km · %s · %.1f kWh · เฉลี่ย %.0f km/h · สูงสุด %.0f",
                    t.km, soc, k, t.avgKmh(), t.maxKmh), 16, MUTED), top(6));
            card.addView(text(String.format(Locale.US, "฿%.0f%s", cost, t.cost >= 0 ? "  (ใส่เอง)" : "  (คำนวณ · แตะเพื่อใส่ค่าจริง)"), 17, CLAY), top(6));
            card.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { editCost(t); } });
            list.addView(card, top(12));
        }
    }

    private void editCost(final TripState.Trip t) {
        final EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        in.setHint("บาท");
        if (t.cost >= 0) in.setText(String.valueOf(t.cost));
        OakUi.dialog(this)
                .setTitle("ค่าใช้จ่ายจริงของทริปนี้")
                .setView(in)
                .setPositiveButton("บันทึก", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        try { TripLog.setCost(TripActivity.this, t.start, Double.parseDouble(in.getText().toString().trim())); } catch (Throwable ignored) {}
                        render();
                    }
                })
                .setNeutralButton("ใช้ค่าคำนวณ", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { TripLog.setCost(TripActivity.this, t.start, -1); render(); }
                })
                .setNegativeButton("ยกเลิก", null)
                .show();
    }

    private void editSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText price = new EditText(this), cap = new EditText(this);
        price.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        cap.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        price.setText(String.valueOf(TripLog.price(this)));
        cap.setText(String.valueOf(TripLog.capacity(this)));
        TextView l1 = new TextView(this); l1.setText("ค่าไฟ บาท/kWh (บ้าน ~4–5 · ตู้ชาร์จเร็ว ~7–9)");
        TextView l2 = new TextView(this); l2.setText("ความจุแบต kWh");
        box.addView(l1); box.addView(price); box.addView(l2); box.addView(cap);
        OakUi.dialog(this)
                .setTitle("ตั้งค่าการคำนวณ")
                .setView(box)
                .setPositiveButton("บันทึก", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        try {
                            float p = Float.parseFloat(price.getText().toString().trim());
                            float c = Float.parseFloat(cap.getText().toString().trim());
                            if (p >= 0 && c > 5 && c < 200) Prefs.of(TripActivity.this).edit().putFloat(TripLog.K_PRICE, p).putFloat(TripLog.K_CAP, c).apply();
                        } catch (Throwable ignored) {}
                        render();
                    }
                })
                .setNegativeButton("ยกเลิก", null)
                .show();
    }

    private TextView text(String s, int sp, int color) {
        TextView t = OakUi.text(this, s, sp, color, OakUi.regular());
        t.setIncludeFontPadding(true);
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
