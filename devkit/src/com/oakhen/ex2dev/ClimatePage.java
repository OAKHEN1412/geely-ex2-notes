package com.oakhen.ex2dev;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * หน้า "แอร์ & โหมดจอด" ในหน้า OAKHEN (SettingsActivity เรียก fill() จากหมวดเดียว) — แยกไฟล์เพื่อให้ merge ง่าย
 * สไตล์/โทเคนสีเหมือน SettingsActivity ทุกค่า (สำเนามา เพราะของเดิมเป็น private) · ปุ่ม ≥ 64px
 * แป้นพิมพ์บนจอรถใช้ไม่ได้ → ตัวเลขทั้งหมดใช้ปุ่ม −/+ หรือแป้น PIN บนจอของเราเอง
 * หน้ารีเฟรชสถานะทุก 2 วิขณะแสดงอยู่ (อ่านจาก ClimateKeeper/ValetMode เท่านั้น ไม่เรียก VHAL บน main)
 */
final class ClimatePage {
    static final String TITLE = "แอร์ & โหมดจอด";

    private int SURFACE, SURFACE2, SEP, TEXT, TEXT2, TEXT3, ACCENT, ACCENT_TEXT, ON_ACCENT, PRESSED;
    private static final int GREEN = 0xFF30D158, RED = 0xFFFF453A;

    private final Activity a;
    private final Context app;
    private final LinearLayout content;
    private final SharedPreferences sp;
    private final boolean dark;
    private final int keep;                 // จำนวน view ของหน้าหลัก (หัวเรื่อง) ที่ไม่ลบตอนสร้างใหม่
    private final Handler ui = new Handler();
    private TextView statusBig, statusSub, valetLive;
    private int shownMode = -1;
    private boolean shownValet;

    /** เรียกจาก SettingsActivity.showPage — เติมเนื้อหาต่อจากหัวเรื่อง */
    static void fill(Activity a, LinearLayout content, boolean dark) { new ClimatePage(a, content, dark).build(); }

    private ClimatePage(Activity a, LinearLayout content, boolean dark) {
        this.a = a; this.app = a.getApplicationContext(); this.content = content; this.dark = dark;
        this.sp = Prefs.of(a);
        this.keep = content.getChildCount();
        if (dark) {
            SURFACE = OakUi.SURFACE; SURFACE2 = OakUi.FILL; SEP = 0xFF232428;
            TEXT = OakUi.TXT; TEXT2 = OakUi.TXT2; TEXT3 = 0xFF8E8E96; ACCENT = OakUi.ACC; ACCENT_TEXT = OakUi.ACC_TXT;
            ON_ACCENT = 0xFFFFFFFF; PRESSED = 0x26FFFFFF;
        } else {
            SURFACE = 0xFFFFFFFF; SURFACE2 = 0xFFE9EDF1; SEP = 0xFFE2E8F0;
            TEXT = 0xFF0F172A; TEXT2 = 0xFF475569; TEXT3 = 0xFF64748B; ACCENT = OakUi.ACC; ACCENT_TEXT = 0xFF2F55C7;
            ON_ACCENT = 0xFFFFFFFF; PRESSED = 0x14000000;
        }
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            int m = ClimateKeeper.mode();
            boolean v = ValetMode.on(app);
            if (m != shownMode || v != shownValet) { rebuild(); return; }
            renderStatus();
            ui.postDelayed(this, 2000);
        }
    };

    private void rebuild() {
        while (content.getChildCount() > keep) content.removeViewAt(content.getChildCount() - 1);
        build();
    }

    private void build() {
        shownMode = ClimateKeeper.mode();
        shownValet = ValetMode.on(app);

        // ---------- สถานะ ----------
        LinearLayout st = surface();
        st.setPadding(dp(22), dp(18), dp(22), dp(18));
        statusBig = text("", 24, TEXT, true);
        statusSub = text("", 15, TEXT2, false);
        st.addView(statusBig);
        st.addView(statusSub, lp(-1, -2, 0, dp(4)));
        content.addView(st, lp(-1, -2, 0, dp(24)));
        st.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) { ui.removeCallbacks(tick); ui.postDelayed(tick, 2000); }
            public void onViewDetachedFromWindow(View v) { ui.removeCallbacks(tick); }
        });
        renderStatus();

        pagePrecool();
        pageSchedules();
        pagePark();
        pageValet();
    }

    private void renderStatus() {
        if (statusBig == null) return;
        int m = ClimateKeeper.mode();
        statusBig.setText(m == ClimateKeeper.MODE_NONE ? "แอร์ทำงานตามปกติ" : ClimateKeeper.status());
        statusBig.setTextColor(m == ClimateKeeper.MODE_NONE ? TEXT : ACCENT_TEXT);
        String ev = ClimateKeeper.lastEvent();
        statusSub.setText((ev.isEmpty() ? "" : "ล่าสุด: " + ev + "\n") + ClimateSchedule.nextText(app));
        if (valetLive != null) valetLive.setText(ValetMode.on(app) ? ValetMode.live() : "ปิดอยู่");
    }

    // ================= แอร์ล่วงหน้า =================

    private void pagePrecool() {
        LinearLayout g = group("เปิดแอร์ล่วงหน้า");
        stepRow(g, "อุณหภูมิ", () -> ClimateKeeper.fmtT(ClimateKeeper.preTemp(app)) + "°",
                () -> sp.edit().putFloat(ClimateKeeper.K_PRE_TEMP, ClimateKeeper.clampTemp(ClimateKeeper.preTemp(app) - 0.5f)).apply(),
                () -> sp.edit().putFloat(ClimateKeeper.K_PRE_TEMP, ClimateKeeper.clampTemp(ClimateKeeper.preTemp(app) + 0.5f)).apply());
        chipRow(g, "นาน (นาที)", new int[]{5, 10, 15, 20, 30}, ClimateKeeper.preMinutes(app),
                v -> sp.edit().putInt(ClimateKeeper.K_PRE_MIN, v).apply());
        if (ClimateKeeper.mode() == ClimateKeeper.MODE_PRECOOL)
            rowAction(g, "หยุดแอร์ล่วงหน้า", RED, v -> ClimateKeeper.stopAsync(app, "ผู้ใช้สั่ง"));
        else
            rowAction(g, "เปิดแอร์เลย แล้วปิดเองเมื่อครบเวลา", ACCENT_TEXT, v ->
                    ClimateKeeper.startAsync(app, ClimateKeeper.MODE_PRECOOL, ClimateKeeper.preTemp(app), 0, ClimateKeeper.preMinutes(app), "สั่งที่จอ"));
        footer("ครบเวลาแล้วปิดแอร์ให้ (ยกเว้นออกรถไปแล้ว หรือแอร์เปิดอยู่ก่อนเริ่ม) · สั่งด้วยเสียง: “เปิดแอร์ล่วงหน้า 10 นาที”");
    }

    // ================= ตารางเวลา =================

    private void pageSchedules() {
        final List<ClimateSchedule.Item> list = ClimateSchedule.load(app);
        LinearLayout g = group("ตั้งเวลาเปิดแอร์");
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            final ClimateSchedule.Item it = list.get(i);
            LinearLayout row = baseRow(g, it.timeText() + " · " + it.daysText(), it.detailText());
            final Switch sw = makeSwitch(it.on);
            LinearLayout.LayoutParams l = lp(-2, -2, 0, 0);
            l.leftMargin = dp(24); l.rightMargin = dp(8);
            row.addView(sw, l);
            sw.setOnCheckedChangeListener((b, on) -> {
                List<ClimateSchedule.Item> cur = ClimateSchedule.load(app);
                if (idx < cur.size()) { cur.get(idx).on = on; ClimateSchedule.save(app, cur); renderStatus(); }
            });
            row.setClickable(true);
            row.setBackground(pressable(0x00000000, 0));
            row.setOnClickListener(v -> editSchedule(idx));
        }
        if (list.size() < ClimateSchedule.MAX) rowAction(g, "+ เพิ่มเวลา", ACCENT_TEXT, v -> editSchedule(-1));
        footer("⚠️ ตอนดับรถ จอรถจะหลับ แอปสั่งแอร์ไม่ได้ — ตารางเวลาทำงานเฉพาะเมื่อจอรถเปิดอยู่ตอนถึงเวลา "
                + "(เช่น นั่งรอในรถ/ยังไม่ดับรถ) · ถ้าจอเพิ่งตื่นหลังเลยเวลาเกิน 10 นาที จะข้ามรอบนั้น · สูงสุด " + ClimateSchedule.MAX + " รายการ");
    }

    private void editSchedule(final int idx) {
        final List<ClimateSchedule.Item> list = ClimateSchedule.load(app);
        final ClimateSchedule.Item it = idx >= 0 && idx < list.size() ? list.get(idx) : new ClimateSchedule.Item();
        if (idx < 0) { it.temp = ClimateKeeper.preTemp(app); }
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), dp(8));

        LinearLayout time = new LinearLayout(a);
        time.setGravity(Gravity.CENTER);
        time.addView(stepper(() -> String.format(java.util.Locale.US, "%02d", it.h), () -> it.h = (it.h + 23) % 24, () -> it.h = (it.h + 1) % 24, 34));
        time.addView(text(":", 34, TEXT, true));
        time.addView(stepper(() -> String.format(java.util.Locale.US, "%02d", it.m), () -> it.m = (it.m + 55) % 60 / 5 * 5, () -> it.m = (it.m / 5 * 5 + 5) % 60, 34));
        box.addView(time);

        // วัน: จ อ พ พฤ ศ ส อา
        LinearLayout days = new LinearLayout(a);
        days.setGravity(Gravity.CENTER);
        for (int d = 1; d <= 7; d++) {
            final int bit = d % 7;
            final TextView c = text(ClimateSchedule.DAY_SHORT[bit], 18, TEXT, true);
            c.setGravity(Gravity.CENTER);
            final Runnable paint = () -> {
                boolean sel = (it.days & (1 << bit)) != 0;
                c.setBackground(sel ? round(ACCENT, 14) : pressable(SURFACE2, 14));
                c.setTextColor(sel ? ON_ACCENT : TEXT);
            };
            paint.run();
            c.setClickable(true);
            c.setOnClickListener(v -> { it.days ^= (1 << bit); paint.run(); });
            LinearLayout.LayoutParams l = lp(dp(64), dp(64), 0, 0);
            if (d > 1) l.leftMargin = dp(8);
            days.addView(c, l);
        }
        box.addView(days, lp(-1, -2, 0, dp(16)));

        LinearLayout opts = new LinearLayout(a);
        opts.setGravity(Gravity.CENTER);
        opts.addView(labeled("อุณหภูมิ", stepper(() -> ClimateKeeper.fmtT(it.temp) + "°",
                () -> it.temp = ClimateKeeper.clampTemp(it.temp - 0.5f), () -> it.temp = ClimateKeeper.clampTemp(it.temp + 0.5f), 24)));
        opts.addView(labeled("พัดลม", stepper(() -> it.fan == 0 ? "เดิม" : String.valueOf(it.fan),
                () -> it.fan = Math.max(0, it.fan - 1), () -> it.fan = Math.min(7, it.fan + 1), 24)));
        opts.addView(labeled("นาน (นาที)", stepper(() -> String.valueOf(it.min),
                () -> it.min = Math.max(5, it.min - 5), () -> it.min = Math.min(ClimateKeeper.MAX_PRE_MIN, it.min + 5), 24)));
        box.addView(opts, lp(-1, -2, 0, dp(16)));

        AlertDialog.Builder b = dialog().setTitle(idx < 0 ? "เพิ่มเวลาเปิดแอร์" : "แก้เวลาเปิดแอร์").setView(box)
                .setPositiveButton("บันทึก", (d, w) -> {
                    if (it.days == 0) it.days = 0x7F;
                    List<ClimateSchedule.Item> cur = ClimateSchedule.load(app);
                    if (idx >= 0 && idx < cur.size()) cur.set(idx, it); else cur.add(it);
                    ClimateSchedule.save(app, cur);
                    toast("บันทึกแล้ว · " + ClimateSchedule.nextText(app));
                    rebuild();
                })
                .setNegativeButton("ยกเลิก", null);
        if (idx >= 0) b.setNeutralButton("ลบ", (d, w) -> {
            List<ClimateSchedule.Item> cur = ClimateSchedule.load(app);
            if (idx < cur.size()) cur.remove(idx);
            ClimateSchedule.save(app, cur);
            rebuild();
        });
        b.show();
    }

    // ================= โหมดจอด =================

    private void pagePark() {
        header("โหมดจอด (เกียร์ P เท่านั้น)");
        final int m = ClimateKeeper.mode();
        LinearLayout r = new LinearLayout(a);
        content.addView(r, lp(-1, -2, 0, dp(8)));
        parkTile(r, "🐶", "โหมดสัตว์เลี้ยง", "จอโชว์ว่าแอร์เปิดอยู่", ClimateKeeper.MODE_DOG, m);
        parkTile(r, "⛺", "โหมดแคมป์", "แอร์ค้าง จอหรี่ ฟังเพลงได้", ClimateKeeper.MODE_CAMP, m);

        LinearLayout g = group(null);
        stepRow(g, "อุณหภูมิโหมดจอด", () -> ClimateKeeper.fmtT(ClimateKeeper.parkTemp(app)) + "°",
                () -> sp.edit().putFloat(ClimateKeeper.K_PARK_TEMP, ClimateKeeper.clampTemp(ClimateKeeper.parkTemp(app) - 0.5f)).apply(),
                () -> sp.edit().putFloat(ClimateKeeper.K_PARK_TEMP, ClimateKeeper.clampTemp(ClimateKeeper.parkTemp(app) + 0.5f)).apply());
        final int[] socs = {10, 15, 20, 25, 30, 40};
        rowNav(g, "หยุดเองเมื่อแบตต่ำกว่า", "หยุดแล้วปิดแอร์ กันแบตหมด", ClimateKeeper.minSoc(app) + "%", v -> {
            String[] labels = new String[socs.length];
            for (int i = 0; i < socs.length; i++) labels[i] = socs[i] + "%";
            dialog().setTitle("หยุดเองเมื่อแบตต่ำกว่า")
                    .setItems(labels, (d, w) -> { sp.edit().putInt(ClimateKeeper.K_MIN_SOC, socs[w]).apply(); rebuild(); })
                    .setNegativeButton("ยกเลิก", null).show();
        });
        footer("แอปตรวจทุก 5 วินาที: แอร์ดับ → เปิดให้ใหม่ · เปลี่ยนเกียร์ออกจาก P หรือแบตต่ำกว่าเกณฑ์ → หยุดเองพร้อมขึ้นข้อความบนจอ · จอติดตลอด\n"
                + "⚠️ เป็นตัวช่วยเท่านั้น ห้ามทิ้งเด็กหรือสัตว์เลี้ยงไว้ในรถตามลำพังนาน ๆ — ถ้าจอรถหลับหรือรถตัดไฟ แอร์จะหยุด");
    }

    private void parkTile(LinearLayout parent, String emoji, String label, String sub, final int mode, int active) {
        boolean on = active == mode;
        LinearLayout b = new LinearLayout(a);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(20), 0, dp(20), 0);
        b.setBackground(pressable(on ? ACCENT : SURFACE, 18));
        TextView e = text(emoji, 34, TEXT, false);
        b.addView(e);
        LinearLayout t = new LinearLayout(a);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(text(on ? label + " · ทำงานอยู่" : label, 20, on ? ON_ACCENT : TEXT, true));
        t.addView(text(on ? "แตะเพื่อหยุด (แอร์ยังเปิดอยู่)" : sub, 15, on ? 0xE6FFFFFF : TEXT2, false));
        LinearLayout.LayoutParams tl = lp(0, -2, 1f, 0);
        tl.leftMargin = dp(16);
        b.addView(t, tl);
        b.setClickable(true);
        b.setOnClickListener(v -> {
            if (on) ClimateKeeper.stopAsync(app, "ผู้ใช้สั่ง");
            else ClimateKeeper.startAsync(app, mode, ClimateKeeper.parkTemp(app), 0, 0, "สั่งที่จอ");
        });
        LinearLayout.LayoutParams bl = lp(0, dp(104), 1f, 0);
        if (parent.getChildCount() > 0) bl.leftMargin = dp(14);
        parent.addView(b, bl);
    }

    // ================= Valet =================

    private void pageValet() {
        final boolean on = ValetMode.on(app);
        LinearLayout g = group("โหมดคนขับแทน (Valet / Chill)");
        LinearLayout row = baseRow(g, "เปิดโหมด Valet", null);
        valetLive = text(on ? ValetMode.live() : "ปิดอยู่", 15, on ? GREEN : TEXT2, false);
        ((LinearLayout) row.getChildAt(0)).addView(valetLive, lp(-1, -2, 0, dp(3)));
        final Switch sw = makeSwitch(on);
        LinearLayout.LayoutParams l = lp(-2, -2, 0, 0);
        l.leftMargin = dp(24); l.rightMargin = dp(8);
        row.addView(sw, l);
        row.setClickable(true);
        row.setBackground(pressable(0x00000000, 0));
        row.setOnClickListener(v -> sw.toggle());
        final CompoundButton.OnCheckedChangeListener[] h = new CompoundButton.OnCheckedChangeListener[1];
        h[0] = (b, want) -> {
            b.setOnCheckedChangeListener(null);
            b.setChecked(!want);   // คืนก่อน — สลับจริงหลังผ่านขั้นตอน (ยกเลิกกลางทาง = สวิตช์ไม่เปลี่ยน)
            b.setOnCheckedChangeListener(h[0]);
            if (want) {
                if (!ValetMode.hasPin(app)) newPinFlow(null, () -> { ValetMode.enable(app); rebuild(); });
                else { ValetMode.enable(app); rebuild(); }
            } else pinPad("ใส่ PIN เพื่อปิดโหมด Valet", pin -> {
                String err = ValetMode.disable(app, pin);
                if (err != null) toast(err);
                rebuild();
            });
        };
        sw.setOnCheckedChangeListener(h[0]);

        final int[] speeds = {60, 70, 80, 90, 100, 110, 120};
        rowNavEnabled(g, "เตือนเมื่อเร็วเกิน", "เสียงเตือน + ข้อความบนจอ", ValetMode.speedLimit(app) + " km/h", !on, v -> {
            String[] labels = new String[speeds.length];
            for (int i = 0; i < speeds.length; i++) labels[i] = speeds[i] + " km/h";
            dialog().setTitle("เตือนเมื่อเร็วเกิน")
                    .setItems(labels, (d, w) -> { sp.edit().putInt(ValetMode.K_SPEED, speeds[w]).apply(); rebuild(); })
                    .setNegativeButton("ยกเลิก", null).show();
        });
        int rg = ValetMode.regen(app);
        rowNavEnabled(g, "ล็อกรีเจน", null, rg < 0 ? "ไม่ล็อก" : ValetMode.REGEN_NAMES[Math.min(2, rg)], !on, v -> {
            final String[] labels = {"ต่ำ", "กลาง", "สูง", "ไม่ล็อก"};
            dialog().setTitle("ล็อกรีเจน")
                    .setItems(labels, (d, w) -> { sp.edit().putInt(ValetMode.K_REGEN, w == 3 ? -1 : w).apply(); rebuild(); })
                    .setNegativeButton("ยกเลิก", null).show();
        });
        if (!on) rowAction(g, ValetMode.hasPin(app) ? "เปลี่ยน PIN" : "ตั้ง PIN 4 หลัก", ACCENT_TEXT, v -> {
            if (!ValetMode.hasPin(app)) { newPinFlow(null, this::rebuild); return; }
            pinPad("ใส่ PIN เดิม", old -> {
                if (!ValetMode.check(app, old)) { toast(ValetMode.lockedMsg()); return; }
                newPinFlow(old, this::rebuild);
            });
        });
        footer("เปิดแล้ว: คงโหมดขับ ECO + รีเจนที่เลือก (ถ้ามีคนเปลี่ยน แอปดึงกลับภายในไม่กี่วินาที) และเตือนเมื่อเร็วเกิน · ปิดโหมดต้องใส่ PIN\n"
                + "ไม่ได้จำกัดความเร็วจริง — แค่เตือน · ระหว่างเปิด แก้ค่าด้านบนไม่ได้");
    }

    private void newPinFlow(final String old, final Runnable done) {
        pinPad("ตั้ง PIN ใหม่ 4 หลัก", p1 -> pinPad("ใส่ PIN ใหม่อีกครั้ง", p2 -> {
            if (!p1.equals(p2)) { toast("PIN สองครั้งไม่ตรงกัน"); return; }
            String err = ValetMode.setPin(app, old, p1);
            if (err != null) { toast(err); return; }
            toast("ตั้ง PIN แล้ว");
            done.run();
        }));
    }

    /** แป้น PIN บนจอ (แป้นพิมพ์ระบบใช้ไม่ได้บนจอรถ) · ครบ 4 หลัก = ส่งทันที */
    private void pinPad(String title, final Consumer<String> onPin) {
        final StringBuilder pin = new StringBuilder();
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(24), dp(8), dp(24), dp(16));
        final TextView dots = text("○ ○ ○ ○", 34, TEXT, true);
        dots.setGravity(Gravity.CENTER);
        box.addView(dots, lp(-1, -2, 0, 0));
        GridLayout grid = new GridLayout(a);
        grid.setColumnCount(3);
        box.addView(grid, lp(-2, -2, 0, dp(12)));
        final AlertDialog dlg = dialog().setTitle(title).setView(box).setNegativeButton("ยกเลิก", null).create();
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", ""};
        for (final String k : keys) {
            TextView b = text(k, 28, TEXT, true);
            b.setGravity(Gravity.CENTER);
            if (!k.isEmpty()) {
                b.setBackground(pressable(SURFACE2, 16));
                b.setClickable(true);
                b.setOnClickListener(v -> {
                    if (k.equals("⌫")) { if (pin.length() > 0) pin.setLength(pin.length() - 1); }
                    else if (pin.length() < 4) pin.append(k);
                    StringBuilder d = new StringBuilder();
                    for (int i = 0; i < 4; i++) d.append(i < pin.length() ? "● " : "○ ");
                    dots.setText(d.toString().trim());
                    if (pin.length() == 4) { dlg.dismiss(); onPin.accept(pin.toString()); }
                });
            }
            GridLayout.LayoutParams gl = new GridLayout.LayoutParams();
            gl.width = dp(96); gl.height = dp(72);
            gl.setMargins(dp(5), dp(5), dp(5), dp(5));
            grid.addView(b, gl);
        }
        dlg.show();
    }

    // ================= คอมโพเนนต์ (สำเนาสไตล์จาก SettingsActivity) =================

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(a, dark ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT);
    }

    private void toast(String s) { Toast.makeText(a, s, Toast.LENGTH_SHORT).show(); }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    private void header(String s) {
        TextView h = text(s, 16, TEXT2, true);
        h.setPadding(dp(20), 0, dp(20), 0);
        content.addView(h, lp(-1, -2, 0, dp(30)));
    }

    private void footer(String s) {
        TextView f = text(s, 15, TEXT3, false);
        f.setPadding(dp(20), 0, dp(20), 0);
        content.addView(f, lp(-1, -2, 0, dp(8)));
    }

    private LinearLayout surface() {
        LinearLayout g = new LinearLayout(a);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(round(SURFACE, 18));
        g.setClipToOutline(true);
        return g;
    }

    private LinearLayout group(String title) {
        if (title != null) header(title);
        LinearLayout g = surface();
        content.addView(g, lp(-1, -2, 0, dp(title == null ? 14 : 8)));
        return g;
    }

    private View sep() {
        View v = new View(a);
        v.setBackgroundColor(SEP);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2 + 1));
        l.leftMargin = dp(20);
        v.setLayoutParams(l);
        return v;
    }

    private LinearLayout baseRow(LinearLayout g, String title, String sub) {
        if (g.getChildCount() > 0) g.addView(sep());
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(76));
        row.setPadding(dp(20), dp(12), dp(20), dp(12));
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(title, 20, TEXT, false));
        if (sub != null && !sub.isEmpty()) texts.addView(text(sub, 15, TEXT2, false), lp(-1, -2, 0, dp(3)));
        row.addView(texts, lp(0, -2, 1f, 0));
        g.addView(row);
        return row;
    }

    private Switch makeSwitch(boolean checked) {
        Switch sw = new Switch(a);
        sw.setChecked(checked);
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{0xFFFFFFFF, dark ? 0xFFE5E5EA : 0xFFFFFFFF}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{OakUi.ACC, OakUi.TRACK_OFF}));
        sw.setScaleX(1.35f); sw.setScaleY(1.35f);
        return sw;
    }

    private void rowNav(LinearLayout g, String title, String sub, String value, View.OnClickListener l) {
        rowNavEnabled(g, title, sub, value, true, l);
    }

    private void rowNavEnabled(LinearLayout g, String title, String sub, String value, boolean enabled, View.OnClickListener l) {
        LinearLayout row = baseRow(g, title, sub);
        if (value != null) {
            LinearLayout.LayoutParams vl = lp(-2, -2, 0, 0);
            vl.leftMargin = dp(16);
            row.addView(text(value, 18, TEXT2, false), vl);
        }
        View chev = new View(a);
        chev.setBackground(new IconDrawable("chevron-right", TEXT3));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(dp(26), dp(26));
        cl.leftMargin = dp(14);
        row.addView(chev, cl);
        if (!enabled) { row.setAlpha(0.38f); return; }
        row.setClickable(true);
        row.setBackground(pressable(0x00000000, 0));
        row.setOnClickListener(l);
    }

    private void rowAction(LinearLayout g, String title, int color, View.OnClickListener l) {
        if (g.getChildCount() > 0) g.addView(sep());
        TextView t = text(title, 20, color, false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(76));
        t.setPadding(dp(20), 0, dp(20), 0);
        t.setClickable(true);
        t.setBackground(pressable(0x00000000, 0));
        t.setOnClickListener(l);
        g.addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    /** แถว: ชื่อ + ปุ่ม − ค่า + (ค่าบันทึกเองใน minus/plus) */
    private void stepRow(LinearLayout g, String title, Supplier<String> value, Runnable minus, Runnable plus) {
        LinearLayout row = baseRow(g, title, null);
        row.addView(stepper(value, minus, plus, 22));
    }

    private LinearLayout stepper(final Supplier<String> value, final Runnable minus, final Runnable plus, float size) {
        LinearLayout s = new LinearLayout(a);
        s.setGravity(Gravity.CENTER_VERTICAL);
        final TextView v = text(value.get(), size, TEXT, true);
        v.setGravity(Gravity.CENTER);
        TextView m = stepBtn("−"), p = stepBtn("+");
        m.setOnClickListener(x -> { minus.run(); v.setText(value.get()); });
        p.setOnClickListener(x -> { plus.run(); v.setText(value.get()); });
        s.addView(m, lp(dp(64), dp(64), 0, 0));
        s.addView(v, lp(dp(size > 30 ? 84 : 96), -2, 0, 0));
        s.addView(p, lp(dp(64), dp(64), 0, 0));
        return s;
    }

    private TextView stepBtn(String s) {
        TextView b = text(s, 28, TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(pressable(SURFACE2, 32));
        b.setClickable(true);
        return b;
    }

    private LinearLayout labeled(String label, View v) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setPadding(dp(10), 0, dp(10), 0);
        c.addView(text(label, 15, TEXT2, false));
        c.addView(v, lp(-2, -2, 0, dp(4)));
        return c;
    }

    /** แถวตัวเลือกแบบ segmented (แตะ = บันทึกทันที) */
    private void chipRow(LinearLayout g, String title, final int[] vals, int cur, final java.util.function.IntConsumer pick) {
        LinearLayout row = baseRow(g, title, null);
        LinearLayout seg = new LinearLayout(a);
        seg.setBackground(round(SURFACE2, 16));
        seg.setPadding(dp(5), dp(5), dp(5), dp(5));
        final TextView[] chips = new TextView[vals.length];
        for (int i = 0; i < vals.length; i++) {
            final int k = i;
            chips[i] = text(String.valueOf(vals[i]), 17, TEXT, false);
            chips[i].setGravity(Gravity.CENTER);
            chips[i].setPadding(dp(12), 0, dp(12), 0);
            chips[i].setMinWidth(dp(64));
            chips[i].setClickable(true);
            chips[i].setOnClickListener(v -> {
                pick.accept(vals[k]);
                for (int j = 0; j < chips.length; j++) paintChip(chips[j], j == k);
            });
            paintChip(chips[i], vals[i] == cur);
            seg.addView(chips[i], lp(-2, dp(56), 0, 0));
        }
        row.addView(seg);
    }

    private void paintChip(TextView c, boolean sel) {
        c.setBackground(sel ? round(ACCENT, 12) : pressable(0x00000000, 12));
        c.setTextColor(sel ? ON_ACCENT : TEXT);
        c.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private GradientDrawable round(int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    private android.graphics.drawable.Drawable pressable(int color, float rDp) {
        return new RippleDrawable(ColorStateList.valueOf(PRESSED), round(color, rDp), round(0xFFFFFFFF, rDp));
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h, weight);
        l.topMargin = top;
        return l;
    }

    private int dp(float v) { return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f); }
}
