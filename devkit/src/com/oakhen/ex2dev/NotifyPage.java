package com.oakhen.ex2dev;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * ส่วน "แจ้งเตือน Telegram" ในหน้า การเชื่อมต่อ ของ SettingsActivity (เรียกบรรทัดเดียวท้าย pageConnection)
 * สร้าง view เองด้วยสีธีมที่ส่งมา (หน้าตาเหมือน group/row ของ SettingsActivity) — ตั้ง token/จับคู่ทำที่หน้าเว็บในมือถือ
 */
final class NotifyPage {
    private static final int GREEN = 0xFF30D158, RED = 0xFFFF453A, ORANGE = 0xFFFF9F0A;

    private final Activity a;
    private final Context app;
    private final LinearLayout content;
    private final int surface, sep, text, text2, text3, accentText;
    private final boolean dark;

    private NotifyPage(Activity a, LinearLayout content, int surface, int sep, int text, int text2, int text3, int accentText, boolean dark) {
        this.a = a; this.app = a.getApplicationContext(); this.content = content;
        this.surface = surface; this.sep = sep; this.text = text; this.text2 = text2; this.text3 = text3; this.accentText = accentText; this.dark = dark;
    }

    static void build(Activity a, LinearLayout content, int surface, int sep, int text, int text2, int text3, int accentText, boolean dark) {
        try { new NotifyPage(a, content, surface, sep, text, text2, text3, accentText, dark).build(); }
        catch (Throwable t) { android.util.Log.w(Notify.TAG, "NotifyPage", t); }
    }

    private void build() {
        LinearLayout bl = group("แอป iPhone (Bluetooth)");
        final boolean adOn = BleServer.adapterOn(app);
        LinearLayout row = row(bl, "เปิดให้แอป iPhone เชื่อมต่อ", "สถานะ: " + BleServer.status());
        final Switch sw = new Switch(a);
        sw.setChecked(BleServer.enabled(app));
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{0xFFFFFFFF, dark ? 0xFFE5E5EA : 0xFFFFFFFF}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{OakUi.ACC, OakUi.TRACK_OFF}));
        sw.setScaleX(1.35f); sw.setScaleY(1.35f);
        LinearLayout.LayoutParams sl = lp(-2, -2, 0, 0);
        sl.leftMargin = dp(24); sl.rightMargin = dp(8);
        row.addView(sw, sl);
        row.setClickable(true);
        row.setBackground(pressable());
        row.setOnClickListener(v -> sw.toggle());
        sw.setOnCheckedChangeListener((b, on) -> { BleServer.setEnabled(app, on); toast(on ? "เปิดแล้ว · " + BleServer.status() : "ปิดแล้ว"); });
        if (!adOn) action(bl, "เปิด Bluetooth ของ Android", accentText, v -> toast(BleServer.enableAdapter(app) ? "กำลังเปิด… เช็กว่าโทรศัพท์/CarPlay ยังต่อได้ปกติ" : "เปิดไม่ได้"));
        footer("แอป iPhone สั่งแอร์/ดูแบตได้โดยไม่ต้องมี Wi-Fi หรือเน็ต (ระยะ ~10 m) · จับคู่ด้วย PIN 6 หลักด้านบน · Bluetooth ของ Android แยกจากชิปโทรศัพท์ของรถ — เปิดครั้งแรกให้เช็กว่าโทรศัพท์/CarPlay ยังปกติ");

        LinearLayout tsg = group("เข้ารถจากทุกที่ (Tailscale)");
        value(tsg, "สถานะ", TailscaleCar.enabled(app) ? "เปิดอยู่ · แอป iPhone ใช้ http://<IP Tailscale ของรถ>:" + WebDash.PORT_REMOTE : "ปิดอยู่", TailscaleCar.enabled(app) ? GREEN : text2);
        String tsu = TailscaleCar.lastLoginUrl();
        if (tsu != null) value(tsg, "ลิงก์ล็อกอิน", tsu, ORANGE);
        footer("ตั้งจากคอมผ่าน adb (ติดตั้งใน Termux) · ใช้ได้เมื่อรถมีเน็ต (Wi-Fi T-Box) และจอยังไม่ดับสนิท");

        LinearLayout g = group("แจ้งเตือน Telegram");
        boolean conf = Notify.configured(app), paired = Notify.paired(app);
        String bot = Notify.botName(app);
        value(g, "บอท", conf ? "@" + (bot == null ? "?" : bot) : "ยังไม่ได้ตั้ง", conf ? text : ORANGE);
        value(g, "ห้องคุย", paired ? Notify.chatName(app) : "ยังไม่ได้จับคู่", paired ? GREEN : ORANGE);
        long last = Notify.lastSent(app);
        int q = Notify.queueSize(app);
        value(g, "ส่งล่าสุด", (last > 0 ? new java.text.SimpleDateFormat("d MMM HH:mm", new java.util.Locale("th")).format(new java.util.Date(last)) : "–")
                + (q > 0 ? " · ค้างส่ง " + q : ""), q > 0 ? ORANGE : text2);
        String err = Notify.lastError(app);
        if (err != null) value(g, "ปัญหาล่าสุด", err, RED);
        if (paired) action(g, "ส่งข้อความทดสอบ", accentText, v -> {
            toast("กำลังส่ง…");
            new Thread(() -> {
                final String e = Notify.sendNow(app, "🔔 ข้อความทดสอบจากจอรถ EX2 · " + Notify.time(System.currentTimeMillis()));
                new Handler(Looper.getMainLooper()).post(() -> toast(e == null ? "ส่งแล้ว ✓" : e));
            }, "ex2-tg-test").start();
        });
        footer("ตั้งบอท: หน้าเว็บในมือถือ → การ์ด “แจ้งเตือน Telegram” → วาง token จาก @BotFather → กดตรวจหา chat → พิมพ์ /start ตามด้วยรหัสที่ได้ในแชตบอท → กดตรวจหาอีกครั้ง · token เก็บในจอรถเท่านั้น");

        LinearLayout e = group("แจ้งเตือนเมื่อ");
        toggle(e, "ชาร์จเสร็จ / ถึงเป้า", "ประเมินจากแบตที่เพิ่มขึ้นตอนจอด P (รถยังไม่มีค่าสถานะชาร์จที่ยืนยัน)", Notify.K_EV_CHARGE);
        stepper(e);
        toggle(e, "แบตต่ำ", "ตามเกณฑ์เตือนแบตต่ำ (" + LowBattery.threshold(app) + "%)", Notify.K_EV_LOWBAT);
        toggle(e, "จบทริป", "สรุประยะ เวลา แบต kWh ค่าไฟ", Notify.K_EV_TRIP);
        toggle(e, "Sentry-lite · ทดลอง", "ประตูถูกเปิด/ปลดล็อกตอนจอดดับเครื่อง · " + Notify.sentryStatus(app), Notify.K_EV_SENTRY);
        footer("Sentry-lite ใช้ค่าประตู/ล็อกที่ยังไม่ได้ยืนยันบนรถ และทำงานได้เฉพาะตอนจอรถยังไม่หลับ — อาจไม่แจ้งหรือแจ้งผิด");

        LinearLayout r = group("สั่งรถผ่าน Telegram");
        toggle(r, "รับคำสั่งจาก Telegram", "/status /ac /temp /fan /charger · เฉพาะห้องคุยที่จับคู่ · " + TelegramRemote.state(app), Notify.K_REMOTE);
        footer("สั่งได้เฉพาะแอร์ (ไม่มีโหมดขับ/รีเจน) · คำสั่งที่ค้างเกิน 2 นาทีจะไม่ทำ · ใช้เน็ตตลอดเวลาที่เปิด");
    }

    // ---------- คอมโพเนนต์ (เลียนแบบ SettingsActivity) ----------

    private LinearLayout group(String title) {
        TextView h = tv(title, 16, text2, true);
        h.setPadding(dp(20), 0, dp(20), 0);
        content.addView(h, lp(-1, -2, 0, dp(30)));
        LinearLayout g = new LinearLayout(a);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(round(surface, 18));
        g.setClipToOutline(true);
        content.addView(g, lp(-1, -2, 0, dp(8)));
        return g;
    }

    private void footer(String s) {
        TextView f = tv(s, 15, text3, false);
        f.setPadding(dp(20), 0, dp(20), 0);
        content.addView(f, lp(-1, -2, 0, dp(8)));
    }

    private LinearLayout row(LinearLayout g, String title, String sub) {
        if (g.getChildCount() > 0) {
            View v = new View(a);
            v.setBackgroundColor(sep);
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2 + 1));
            l.leftMargin = dp(20);
            g.addView(v, l);
        }
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(76));
        row.setPadding(dp(20), dp(12), dp(20), dp(12));
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(tv(title, 20, text, false));
        if (sub != null && !sub.isEmpty()) texts.addView(tv(sub, 15, text2, false), lp(-1, -2, 0, dp(3)));
        row.addView(texts, lp(0, -2, 1f, 0));
        g.addView(row);
        return row;
    }

    private void value(LinearLayout g, String title, String v, int color) {
        LinearLayout row = row(g, title, null);
        TextView t = tv(v, 18, color, false);
        t.setGravity(Gravity.END);
        LinearLayout.LayoutParams l = lp(-2, -2, 0, 0);
        l.leftMargin = dp(16);
        row.addView(t, l);
    }

    private void toggle(LinearLayout g, String title, String sub, final String key) {
        LinearLayout row = row(g, title, sub);
        final Switch sw = new Switch(a);
        sw.setChecked(Notify.ev(app, key));
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{0xFFFFFFFF, dark ? 0xFFE5E5EA : 0xFFFFFFFF}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{OakUi.ACC, OakUi.TRACK_OFF}));
        sw.setScaleX(1.35f); sw.setScaleY(1.35f);
        LinearLayout.LayoutParams l = lp(-2, -2, 0, 0);
        l.leftMargin = dp(24); l.rightMargin = dp(8);
        row.addView(sw, l);
        row.setClickable(true);
        row.setBackground(pressable());
        row.setOnClickListener(v -> sw.toggle());
        sw.setOnCheckedChangeListener((b, on) -> Notify.setEv(app, key, on));
    }

    private void stepper(LinearLayout g) {
        LinearLayout row = row(g, "เป้าชาร์จ", "แจ้งเมื่อแบตถึงค่านี้ (100% = แจ้งตอนเต็ม)");
        final TextView val = tv(Notify.target(app) + "%", 22, text, true);
        val.setGravity(Gravity.CENTER);
        row.addView(stepBtn("−", -5, val), lp(dp(64), dp(56), 0, 0));
        row.addView(val, lp(dp(84), -2, 0, 0));
        row.addView(stepBtn("+", 5, val), lp(dp(64), dp(56), 0, 0));
    }

    private View stepBtn(String label, final int delta, final TextView val) {
        TextView b = tv(label, 26, accentText, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(pressable());
        b.setClickable(true);
        b.setContentDescription(delta > 0 ? "เพิ่มเป้าชาร์จ" : "ลดเป้าชาร์จ");
        b.setOnClickListener(v -> { Notify.setTarget(app, Notify.target(app) + delta); val.setText(Notify.target(app) + "%"); });
        return b;
    }

    private void action(LinearLayout g, String title, int color, View.OnClickListener l) {
        if (g.getChildCount() > 0) {
            View v = new View(a);
            v.setBackgroundColor(sep);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2 + 1));
            p.leftMargin = dp(20);
            g.addView(v, p);
        }
        TextView t = tv(title, 20, color, false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(76));
        t.setPadding(dp(20), 0, dp(20), 0);
        t.setClickable(true);
        t.setBackground(pressable());
        t.setOnClickListener(l);
        g.addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    private TextView tv(String s, float size, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    private void toast(String s) { Toast.makeText(a, s, Toast.LENGTH_SHORT).show(); }

    private GradientDrawable round(int color, float rDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(rDp));
        return d;
    }

    private android.graphics.drawable.Drawable pressable() {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x26FFFFFF : 0x14000000), round(0x00000000, 0), round(0xFFFFFFFF, 0));
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h, weight);
        l.topMargin = top;
        return l;
    }

    private int dp(float v) { return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f); }
}
