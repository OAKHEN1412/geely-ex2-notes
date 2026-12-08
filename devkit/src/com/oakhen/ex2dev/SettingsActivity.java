package com.oakhen.ex2dev;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * หน้า OAKHEN — แบบหน้า Settings ของ iPad: แถบหมวดซ้าย + เนื้อหาขวา (จอแคบ/แบ่งจอ = แถบหมวดด้านบน)
 * ดีไซน์ตามหลัก apple-ux-ui: โทเคนสีชุดเดียว (มืด/สว่าง/ตามระบบ), กลุ่มแบบ inset, ปุ่ม ≥ 64px สำหรับจอรถ,
 * ข้อความสั้น — คำอธิบายยาวไปอยู่ใต้กลุ่ม (footnote)
 * ฟังก์ชันทั้งหมดเหมือนเดิม: กล่องลอย/แบ่งจอ/Wi-Fi/เวลา/เข็มทิศ/หน้าเว็บ/Claude/เสียง/ปุ่มพวงมาลัย/ทริป/อัปเดต/ฟีเจอร์ Geely
 */
public class SettingsActivity extends Activity {

    // ---------- โทเคนธีม (ตั้งค่าใน applyTheme) ----------
    static final String K_THEME = "ui_theme", K_PAGE = "ui_page";   // theme: auto / dark / light
    private int BG, SIDEBAR, SURFACE, SURFACE2, SEP, TEXT, TEXT2, TEXT3, ACCENT, ACCENT_TEXT, ON_ACCENT, PRESSED;
    private static final int GREEN = 0xFF30D158, RED = 0xFFFF453A, ORANGE = 0xFFFF9F0A;
    private boolean dark;

    private static final String CAR_MAIN = "com.geely.ex2.tools.MainActivity";

    private SharedPreferences sp;
    private Context app;
    private final Handler ui = new Handler();
    private LinearLayout content;       // เนื้อหาหน้าขวา
    private ScrollView contentScroll;
    private final List<View> navItems = new ArrayList<View>();
    private int page;
    private boolean narrow;

    // หมวด: ไอคอน Lucide, ชื่อ, สีพื้นไอคอน (ไอคอนขาวบนสีทึบ — คอนทราสต์ ≥ 4.5:1)
    private static final String[][] PAGES = {
            {"house", "ภาพรวม", "#D9693F"},
            {"monitor", "หน้าจอ & กล่องลอย", "#2563EB"},
            {"mic", "เสียง & ปุ่มพวงมาลัย", "#DB2777"},
            {"sparkles", "ผู้ช่วย AI", "#7C3AED"},
            {"wifi", "การเชื่อมต่อ", "#16A34A"},
            {"compass", "แผนที่ & นำทาง", "#0891B2"},
            {"car", "ระบบรถ", "#475569"},
            {"snowflake", ClimatePage.TITLE, "#0284C7"},
            {"battery-medium", "พลังงาน", "#059669"},
            {"video", DashCamPage.TITLE, "#DC2626"},
            {"refresh-cw", "อัปเดต & ธีม", "#4F46E5"},
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        app = getApplicationContext();
        sp = Prefs.of(this);
        applyTheme();
        page = Math.max(0, Math.min(PAGES.length - 1, getIntent().getIntExtra("page", sp.getInt(K_PAGE, 0))));   // extra "page" = เปิดหมวดตรง ๆ
        build();
    }

    private void applyTheme() {
        String t = sp.getString(K_THEME, "dark");
        boolean sysNight = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        dark = t.equals("dark") || (t.equals("auto") && sysNight);
        if (dark) {
            // ui-ux-pro-max: Digital Signage/Kiosk (high-contrast dark) — ตัวหนังสือรอง #94A3B8 บนการ์ด = 6.6:1
            BG = 0xFF020617; SIDEBAR = 0xFF0B1120; SURFACE = 0xFF111827; SURFACE2 = 0xFF1E293B; SEP = 0xFF334155;
            TEXT = 0xFFF8FAFC; TEXT2 = 0xFF94A3B8; TEXT3 = 0xFF8291A7; ACCENT = 0xFFD9693F; ACCENT_TEXT = 0xFFF08A62;
            ON_ACCENT = 0xFFFFFFFF; PRESSED = 0x26FFFFFF;
        } else {
            // สว่าง: slate — ตัวหนังสือรอง #475569 = 7.5:1, ตัวเล็ก #64748B = 4.8:1, สีแบรนด์ตัวหนังสือ #B4532F = 5:1
            BG = 0xFFF1F5F9; SIDEBAR = 0xFFE2E8F0; SURFACE = 0xFFFFFFFF; SURFACE2 = 0xFFE9EDF1; SEP = 0xFFE2E8F0;
            TEXT = 0xFF0F172A; TEXT2 = 0xFF475569; TEXT3 = 0xFF64748B; ACCENT = 0xFFC2551F; ACCENT_TEXT = 0xFFB4532F;
            ON_ACCENT = 0xFFFFFFFF; PRESSED = 0x14000000;
        }
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
    }

    private void build() {
        narrow = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density < 1100;
        navItems.clear();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(narrow ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        root.setBackgroundColor(BG);

        if (narrow) root.addView(topTabs(), new LinearLayout.LayoutParams(-1, -2));
        else root.addView(sidebar(), new LinearLayout.LayoutParams(dp(380), -1));

        contentScroll = new ScrollView(this);
        contentScroll.setFillViewport(true);
        contentScroll.setVerticalScrollBarEnabled(false);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int side = narrow ? dp(20) : dp(48);
        content.setPadding(side, dp(narrow ? 12 : 36), side, dp(40));   // ชิดซ้ายถัดจากแถบหมวด
        FrameLayout center = new FrameLayout(this);   // จำกัดความกว้างให้อ่านง่าย
        center.addView(content, new FrameLayout.LayoutParams(narrow ? -1 : Math.min(dp(1300), getResources().getDisplayMetrics().widthPixels - dp(380)), -2, Gravity.START));
        contentScroll.addView(center);
        root.addView(contentScroll, new LinearLayout.LayoutParams(narrow ? -1 : 0, narrow ? 0 : -1, 1f));
        setContentView(root);
        showPage(page);
    }

    // ================= ส่วนนำทาง =================

    private View sidebar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(SIDEBAR);
        bar.setPadding(dp(20), dp(28), dp(20), dp(20));

        TextView brand = text("OAKHEN", 30, TEXT, true);
        bar.addView(brand);
        TextView sub = text("EX2 · build " + AppUpdater.ownBuild(this), 15, TEXT2, false);
        bar.addView(sub, lp(-1, -2, 0, dp(2)));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        bar.addView(sv, lp(-1, 0, 1f, dp(24)));
        for (int i = 0; i < PAGES.length; i++) list.addView(navItem(i), lp(-1, dp(64), 0, i == 0 ? 0 : dp(4)));
        return bar;
    }

    private View navItem(final int i) {
        LinearLayout it = new LinearLayout(this);
        it.setGravity(Gravity.CENTER_VERTICAL);
        it.setPadding(dp(12), 0, dp(12), 0);
        it.addView(iconTile(PAGES[i][0], PAGES[i][2], 40), lp(dp(40), dp(40), 0, 0));
        TextView t = text(PAGES[i][1], 19, TEXT, false);
        LinearLayout.LayoutParams tl = lp(0, -2, 1f, 0);
        tl.leftMargin = dp(14);
        it.addView(t, tl);
        it.setClickable(true);
        it.setOnClickListener(v -> showPage(i));
        it.setTag(t);
        navItems.add(it);
        return it;
    }

    private View topTabs() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(SIDEBAR);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        hs.addView(row);
        for (int i = 0; i < PAGES.length; i++) {
            final int k = i;
            TextView chip = text(PAGES[i][1], 17, TEXT, false);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(18), 0, dp(18), 0);
            chip.setClickable(true);
            chip.setOnClickListener(v -> showPage(k));
            chip.setTag(chip);
            navItems.add(chip);
            LinearLayout.LayoutParams l = lp(-2, dp(52), 0, 0);
            l.rightMargin = dp(8);
            row.addView(chip, l);
        }
        return hs;
    }

    private void highlightNav() {
        for (int i = 0; i < navItems.size(); i++) {
            View v = navItems.get(i);
            boolean sel = i == page;
            v.setBackground(sel ? round(ACCENT, 14) : pressable(0x00000000, 14));
            TextView t = (TextView) v.getTag();
            t.setTextColor(sel ? ON_ACCENT : TEXT);
            t.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    private void showPage(int i) {
        page = i;
        sp.edit().putInt(K_PAGE, i).apply();
        ui.removeCallbacks(liveTick);
        ui.removeCallbacks(swcTick);
        swcList = null;
        highlightNav();
        content.removeAllViews();
        content.addView(text(PAGES[i][1], narrow ? 30 : 38, TEXT, true));
        switch (i) {
            case 0: pageOverview(); break;
            case 1: pageDisplay(); break;
            case 2: pageVoice(); break;
            case 3: pageAi(); break;
            case 4: pageConnection(); break;
            case 5: pageMaps(); break;
            case 6: pageCar(); break;
            case 7: ClimatePage.fill(this, content, dark); break;
            case 8: content.addView(new EnergyPage(this, dark)); break;
            case 9: content.addView(new DashCamPage(this, dark)); break;
            default: pageAbout(); break;
        }
        contentScroll.scrollTo(0, 0);
    }

    private void reload() { showPage(page); }

    // ================= หน้า: ภาพรวม =================

    private TextView liveSoc, liveRange, liveGear, liveAir, liveNote;

    private void pageOverview() {
        LinearLayout tiles = new LinearLayout(this);
        content.addView(tiles, lp(-1, -2, 0, dp(24)));
        liveSoc = statTile(tiles, "แบตเตอรี่", true);
        liveRange = statTile(tiles, "วิ่งได้อีก", false);
        liveGear = statTile(tiles, "เกียร์", false);
        liveAir = statTile(tiles, "แอร์", false);
        liveNote = text("กำลังอ่านค่าจากรถ…", 15, TEXT3, false);
        content.addView(liveNote, lp(-1, -2, 0, dp(10)));

        header("ทางลัด");
        LinearLayout r1 = new LinearLayout(this), r2 = new LinearLayout(this);
        content.addView(r1, lp(-1, -2, 0, dp(8)));
        content.addView(r2, lp(-1, -2, 0, dp(12)));
        bigAction(r1, "mic", "สั่งด้วยเสียง", "#DB2777", true, v -> VoiceCmd.toggle(app));
        bigAction(r1, "columns-2", "แบ่งจอ", "#2563EB", false, v -> start(SplitActivity.class, true));
        bigAction(r1, "route", "ทริป & ค่าไฟ", "#16A34A", false, v -> start(TripActivity.class, false));
        bigAction(r2, "bot", "Claude Code", "#7C3AED", true, v -> openClaudeCode());
        bigAction(r2, "download", "อัปเดตแอป", "#4F46E5", false, v -> start(UpdateActivity.class, false));
        bigAction(r2, "car", "แอปรถ Geely", "#475569", false, v -> openCar(null));
        ui.post(liveTick);
    }

    private final Runnable liveTick = new Runnable() {
        public void run() {
            new Thread(() -> {
                String j = WebDash.liveJson(app);
                ui.post(() -> renderLive(j));
            }, "ui-live").start();
            ui.postDelayed(this, 3000);
        }
    };

    private void renderLive(String json) {
        if (liveSoc == null || page != 0) return;
        try {
            JSONObject j = new JSONObject(json);
            if (!j.optBoolean("car")) { liveNote.setText("เชื่อมต่อระบบรถไม่ได้ (รถดับอยู่?)"); return; }
            liveSoc.setText(j.isNull("soc") ? "–" : Math.round(j.getDouble("soc")) + "%");
            liveRange.setText(j.isNull("range") ? "–" : Math.round(j.getDouble("range")) + " km");
            int g = j.optInt("gear", 0);
            liveGear.setText(g == 1 ? "N" : g == 2 ? "R" : g == 4 ? "P" : g == 8 ? "D" : "–");
            boolean ac = j.optBoolean("ac");
            liveAir.setText(j.isNull("temp") ? "–" : (ac ? "" : "ปิด · ") + j.getDouble("temp") + "°");
            String trip = j.optString("trip", "");
            liveNote.setText(trip.isEmpty() ? "อัปเดตทุก 3 วินาที" : trip);
        } catch (Throwable t) { liveNote.setText("อ่านค่าไม่ได้"); }
    }

    // ================= หน้า: หน้าจอ & กล่องลอย =================

    private final List<View> boxChildren = new ArrayList<View>();

    private void pageDisplay() {
        boxChildren.clear();
        LinearLayout g = group("กล่องลอย ☰");
        final Switch master = rowSwitch(g, "แสดงกล่องลอย", "ปุ่ม ☰ ที่ขอบซ้ายของจอ — เข้าหน้านี้ / สั่งเสียง / แบ่งจอ", Prefs.KEY_FLOATING, true);
        master.setOnCheckedChangeListener((b, on) -> {
            sp.edit().putBoolean(Prefs.KEY_FLOATING, on).apply();
            if (on) FloatingBox.show(app); else FloatingBox.hide(app);
            for (View c : boxChildren) setRowEnabled(c, on);
        });
        boxChildren.add(rowParent(rowSwitch(g, "แสดงเองเมื่อสตาร์ทรถ", null, Prefs.KEY_AUTOSTART, true)));
        boxChildren.add(rowParent(rowSwitch(g, "ปุ่ม “ปิดจอ” ในเมนู", "ดับจอทั้งจอ แตะเพื่อปลุก", Prefs.KEY_BTN_OFF, true)));
        boxChildren.add(rowParent(rowSwitch(g, "ปุ่ม “หรี่จอ” ในเมนู", "สำรอง กรณีปิดจอไม่ได้", Prefs.KEY_BTN_DIM, true)));
        for (View c : boxChildren) setRowEnabled(c, master.isChecked());

        boolean ready = SplitScreen.freeformReady(this);
        LinearLayout s = group("แบ่งจอ");
        rowNav(s, "เลือกแอปที่จะแบ่งจอ", ready ? "2–3 แอปพร้อมกัน รองรับ CarPlay" : "ยังไม่ได้เปิดโหมดแบ่งจอ — แตะเพื่อตั้งค่า", null,
                v -> start(SplitActivity.class, true));
        final String last = sp.getString(SplitScreen.K_LAST, "");
        if (ready && last.length() > 0)
            rowAction(s, "เปิดชุดล่าสุดอีกครั้ง", ACCENT_TEXT, v -> {
                List<android.content.ComponentName> set = SplitScreen.parse(sp.getString(SplitScreen.K_LAST, ""));
                if (set.isEmpty()) toast("ไม่มีชุดล่าสุด"); else SplitScreen.launchSet(app, set);
            });
        if (ready)
            rowAction(s, "คืนทุกแอปเป็นเต็มจอ", ACCENT_TEXT, v -> {
                SplitScreen.worker().post(() -> SplitScreen.exitAll(app));
                toast("คืนเต็มจอแล้ว");
            });
    }

    // ================= หน้า: เสียง & ปุ่มพวงมาลัย =================

    private LinearLayout swcList;
    private TextView swcStatus;
    private String swcSig = "";
    private final Runnable swcTick = new Runnable() {
        public void run() { renderSwc(); ui.postDelayed(this, 700); }
    };

    private void pageVoice() {
        LinearLayout g = group("สั่งด้วยเสียง");
        rowAction(g, "แตะแล้วพูดเลย", ACCENT_TEXT, v -> VoiceCmd.toggle(app));
        rowSwitch(g, "แปลงเสียงแบบออฟไลน์", "เร็วกว่า ไม่ใช้เน็ต แต่แม่นน้อยกว่า", VoiceCmd.K_OFFLINE, false)
                .setOnCheckedChangeListener(saver(VoiceCmd.K_OFFLINE));
        footer("ตัวอย่าง: “เปิดแอร์” · “ยี่สิบห้าองศา” · “พัดลม 3” · “โหมดอีโค” · “เปิดยูทูป” · “เพลงถัดไป”\n"
                + "ประโยคยาว/หลายคำสั่ง ส่งให้ Claude ช่วยคิด (ตั้งในหมวดผู้ช่วย AI)");

        header("ปุ่มพวงมาลัย");
        LinearLayout card = surface();
        content.addView(card, lp(-1, -2, 0, dp(8)));
        swcStatus = text("", 15, TEXT2, false);
        swcStatus.setPadding(dp(20), dp(16), dp(20), dp(4));
        card.addView(swcStatus);
        swcList = new LinearLayout(this);
        swcList.setOrientation(LinearLayout.VERTICAL);
        card.addView(swcList);
        footer("แตะปุ่มด้านขวาเพื่อเลือกว่าจะให้ทำอะไร · แนะนำให้ใช้ “กดค้าง” เพราะกดสั้นรถใช้อยู่แล้ว");
        swcSig = "";
        ui.post(swcTick);
    }

    private void renderSwc() {
        if (swcList == null) return;
        List<SwcWatch.Seen> seen = SwcWatch.seen();
        swcStatus.setText("กดปุ่มบนพวงมาลัย ชื่อปุ่มจะขึ้นสีส้ม · " + SwcWatch.status());
        List<Integer> props = new ArrayList<Integer>();
        for (int k : SwcWatch.KNOWN) props.add(k);
        for (SwcWatch.Seen s : seen) if (!props.contains(s.prop)) props.add(s.prop);
        StringBuilder sig = new StringBuilder();
        for (int p : props) {
            SwcWatch.Seen s = find(seen, p);
            sig.append(p).append(':').append(SwcWatch.action(this, p, false)).append(SwcWatch.action(this, p, true))
               .append(s == null ? "" : (s.count + "" + s.lastLong + (System.currentTimeMillis() - s.at < 1500)));
        }
        if (sig.toString().equals(swcSig)) return;
        swcSig = sig.toString();
        swcList.removeAllViews();
        for (int i = 0; i < props.size(); i++) {
            final int p = props.get(i);
            SwcWatch.Seen s = find(seen, p);
            if (i > 0) swcList.addView(sep());
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(20), 0, dp(14), 0);
            row.setMinimumHeight(dp(76));
            boolean fresh = s != null && System.currentTimeMillis() - s.at < 1500;
            TextView name = text(SwcWatch.name(p) + (fresh ? (s.lastLong ? "  ● กดค้าง" : "  ● กด") : ""), 19, fresh ? ACCENT_TEXT : TEXT, fresh);
            row.addView(name, lp(0, -2, 1f, 0));
            row.addView(swcPill(p, false), lp(dp(240), dp(62), 0, 0));
            LinearLayout.LayoutParams l2 = lp(dp(240), dp(62), 0, 0);
            l2.leftMargin = dp(10);
            row.addView(swcPill(p, true), l2);
            swcList.addView(row);
        }
    }

    private SwcWatch.Seen find(List<SwcWatch.Seen> seen, int p) {
        for (SwcWatch.Seen s : seen) if (s.prop == p) return s;
        return null;
    }

    private View swcPill(final int prop, final boolean longPress) {
        String cur = SwcWatch.action(this, prop, longPress);
        int idx = Math.max(0, java.util.Arrays.asList(SwcWatch.ACTIONS).indexOf(cur));
        boolean set = idx != 0;
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.VERTICAL);
        pill.setGravity(Gravity.CENTER);
        pill.setBackground(pressable(set ? ACCENT : SURFACE2, 14));
        TextView k = text(longPress ? "กดค้าง" : "กดสั้น", 15, set ? 0xE6FFFFFF : TEXT2, false);
        k.setGravity(Gravity.CENTER);
        TextView v = text(SwcWatch.ACTION_LABELS[idx], 17, set ? ON_ACCENT : TEXT, true);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        pill.addView(k);
        pill.addView(v);
        pill.setClickable(true);
        pill.setOnClickListener(x -> chooseAction(prop, longPress));
        return pill;
    }

    private void chooseAction(final int prop, final boolean longPress) {
        new AlertDialog.Builder(this, dark ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT)
                .setTitle(SwcWatch.name(prop) + " · " + (longPress ? "กดค้าง" : "กดสั้น"))
                .setItems(SwcWatch.ACTION_LABELS, (d, which) -> {
                    SwcWatch.setAction(this, prop, longPress, SwcWatch.ACTIONS[which]);
                    swcSig = "";
                    renderSwc();
                })
                .setNegativeButton("ยกเลิก", null)
                .show();
    }

    // ================= หน้า: ผู้ช่วย AI =================

    private void pageAi() {
        boolean termux = TermuxRun.installed(app);
        JSONObject cc = ClaudeCode.info(app);
        LinearLayout g = group("Claude Code (แพ็กเกจ Pro/Max)");
        rowValue(g, "สถานะ", !termux ? "ยังไม่ได้ลง Termux" : cc.optBoolean("configured") ? "พร้อมใช้ ✓" : "ยังไม่ได้ล็อกอิน",
                cc.optBoolean("configured") ? GREEN : ORANGE);
        rowNav(g, "เปิด Claude Code บนจอ", "พิมพ์คุยจากมือถือ (แป้นพิมพ์บนจอรถใช้ไม่ได้)", null, v -> openClaudeCode());
        footer("ล็อกอิน/ใส่ token และพิมพ์คุยได้ที่หน้าเว็บในมือถือ → แท็บ “ผู้ช่วย” · สั่งเสียงประโยคยาวจะใช้ Claude Code ก่อน");

        LinearLayout k = group("หรือ Claude API key (จ่ายตามใช้)");
        String hint = ClaudeAgent.keyHint(app);
        rowValue(k, "API key", hint == null ? "ยังไม่ใส่" : "ใส่แล้ว " + hint, hint == null ? TEXT2 : GREEN);
        footer("ใช้ Claude Haiku 5.5 ตอบเร็ว เรื่องยากส่งต่อ Claude Opus 5.5 · ใส่ key ที่หน้าเว็บในมือถือ");
    }

    // ================= หน้า: การเชื่อมต่อ =================

    private void pageConnection() {
        LinearLayout g = group("Wi-Fi & เวลา");
        rowSwitch(g, "Wi-Fi เปิดเสมอ", "เปิดเองตอนสตาร์ทรถ และต่อเครือข่ายที่เคยใช้", Prefs.KEY_WIFI_ON, true)
                .setOnCheckedChangeListener((b, on) -> {
                    sp.edit().putBoolean(Prefs.KEY_WIFI_ON, on).apply();
                    if (on) WifiKeeper.ensureOn();
                });
        rowSwitch(g, "เวลาไทยอัตโนมัติ", "ซิงก์ล่าสุด: " + TimeKeeper.last(), Prefs.KEY_TIME_TH, true)
                .setOnCheckedChangeListener((b, on) -> {
                    sp.edit().putBoolean(Prefs.KEY_TIME_TH, on).apply();
                    if (on) Vhal.thread().post(() -> TimeKeeper.syncNow(app));
                });

        LinearLayout w = group("หน้าเว็บดูข้อมูลรถ (มือถือ)");
        boolean on = Prefs.get(app, WebDash.K_ON, false);
        rowSwitch(w, "เปิดหน้าเว็บ", "ดูแบต/ทริป/ค่าไฟ สั่งแอร์ และใช้ผู้ช่วย AI จากมือถือ", WebDash.K_ON, false)
                .setOnCheckedChangeListener((b, v) -> {
                    sp.edit().putBoolean(WebDash.K_ON, v).apply();
                    WebDash.apply(app);
                    reload();
                });
        if (on) {
            rowValue(w, "ที่อยู่", WebDash.urls().replace("  ·  ", "\n"), TEXT);
            rowValue(w, "PIN จับคู่", WebDash.pin(app), ACCENT_TEXT).setTextSize(26);
            rowValue(w, "มือถือที่จับคู่", WebDash.pairedCount(app) + " เครื่อง · " + (WebDash.running() ? "ทำงานอยู่" : "เปิดพอร์ตไม่ได้"),
                    WebDash.running() ? TEXT2 : RED);
            rowAction(w, "ตั้ง PIN ใหม่ + ยกเลิกมือถือทั้งหมด", RED, v -> {
                WebDash.resetPairing(app);
                toast("ตั้ง PIN ใหม่แล้ว มือถือเดิมต้องจับคู่ใหม่");
                reload();
            });
            footer("มือถือต้องต่อ Wi-Fi วงเดียวกับรถ แล้วเปิดที่อยู่ด้านบนในเบราว์เซอร์ · ใส่ PIN ครั้งแรกครั้งเดียว");
        }
        NotifyPage.build(this, content, SURFACE, SEP, TEXT, TEXT2, TEXT3, ACCENT_TEXT, dark);   // แจ้งเตือน Telegram
    }

    // ================= หน้า: แผนที่ =================

    private void pageMaps() {
        LinearLayout ch = group("ชาร์จ & วางแผนทริป");
        rowAction(ch, "นำทางไปที่ชาร์จใกล้สุดตอนนี้", ACCENT_TEXT, v -> {
            toast("กำลังหาที่ชาร์จใกล้สุด…");
            new Thread(() -> VoiceCmd.show(app, NavHelper.toNearestCharger(app), 8000), "ui-charger").start();
        });
        rowSwitch(ch, "เตือนเมื่อแบตต่ำ", "ฟองเตือนบนจอ แตะแล้วนำทางไปที่ชาร์จใกล้สุด", LowBattery.K_ON, true);
        final int[] opts = {10, 15, 20, 25, 30};
        rowNav(ch, "เตือนเมื่อแบตเหลือ", null, LowBattery.threshold(app) + "%", v -> {
            String[] labels = new String[opts.length];
            for (int i = 0; i < opts.length; i++) labels[i] = opts[i] + "%";
            new AlertDialog.Builder(this, dark ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT)
                    .setTitle("เตือนเมื่อแบตเหลือ")
                    .setItems(labels, (d, w) -> { sp.edit().putInt(LowBattery.K_PCT, opts[w]).apply(); reload(); })
                    .setNegativeButton("ยกเลิก", null).show();
        });
        footer("สั่งด้วยเสียง: “นำทางไปที่ชาร์จใกล้สุด” · “วางแผนทริปไปเชียงใหม่” · “พาไปหัวหิน”\n"
                + "วางแผนทริปคิดจากระยะวิ่งได้จริงของรถ เผื่อสำรอง และเลือกจุดชาร์จ (ชาร์จถึง 80%) แล้วเปิด Google Maps พร้อมจุดแวะ · ข้อมูลที่ชาร์จจาก OpenStreetMap");

        LinearLayout g = group("Google Maps");
        rowSwitch(g, "ลูกศรใช้ทิศจาก GPS", "แก้ลูกศรหมุนไปมา — หันตามทิศที่รถวิ่ง", Prefs.KEY_COMPASS_OFF, true)
                .setOnCheckedChangeListener((b, on) -> {
                    sp.edit().putBoolean(Prefs.KEY_COMPASS_OFF, on).apply();
                    SensorGuard.apply(app);
                    toast(on ? "Maps ใช้ทิศจาก GPS แล้ว" : "คืนเซ็นเซอร์ให้ Play Services แล้ว");
                });
        footer("จอนี้ไม่มีเข็มทิศที่ปรับเทียบ — เปิดสวิตช์นี้เพื่อไม่ส่งเซ็นเซอร์ทิศให้ Play Services (ต้นทางทิศของ Maps)");
    }

    // ================= หน้า: ระบบรถ =================

    private void pageCar() {
        LinearLayout g = group("ทำงานอัตโนมัติ");
        rowValue(g, "กระจกค่อย ๆ ลงตอนเปิดประตู", "ทำงานอยู่", GREEN);
        footer("ลดทีละขั้นจนเหลือ 20% · ปิดประตูกลางทาง = หยุดแล้วปิดกระจกเอง");

        LinearLayout t = group("บันทึก");
        rowNav(t, "บันทึกการเดินทาง & ค่าใช้จ่าย", "ระยะทาง, kWh, ค่าไฟต่อทริป, สรุปรายเดือน", null, v -> start(TripActivity.class, false));

        header("ฟีเจอร์เดิมของรถ (แอป Geely)");
        String[][] feats = {
                {"house", "ภาพรวม", "home"}, {"arrow-up-from-line", "ปิดกระจกอัตโนมัติ", "auto_window"}, {"volume-2", "เสียง AVAS", "avas"},
                {"lightbulb", "ไฟ Ambient", "ambient_light"}, {"battery-medium", "แบตเตอรี่", "battery"}, {"gauge", "การขับขี่", "driving"},
                {"snowflake", "ปรับอากาศ", "hvac"}, {"settings", "ตั้งค่าเดิม", "settings"},
        };
        LinearLayout row = null;
        int cols = narrow ? 2 : 4;
        for (int i = 0; i < feats.length; i++) {
            if (i % cols == 0) { row = new LinearLayout(this); content.addView(row, lp(-1, -2, 0, dp(i == 0 ? 8 : 12))); }
            final String route = feats[i][2];
            tile(row, feats[i][0], feats[i][1], i % cols == 0, v -> openCar(route));
        }
        LinearLayout all = group(null);
        rowAction(all, "เปิดแอปรถทั้งหมด ↗", ACCENT_TEXT, v -> openCar(null));
    }

    // ================= หน้า: อัปเดต & ธีม =================

    private void pageAbout() {
        LinearLayout u = group("อัปเดต");
        rowNav(u, "อัปเดตแอป", "OAKHEN และแอปที่ลงไว้ (YouTube, Maps, SmartTube …) จากจอรถได้เลย",
                "build " + AppUpdater.ownBuild(this), v -> start(UpdateActivity.class, false));

        header("ธีม");
        LinearLayout seg = new LinearLayout(this);
        seg.setBackground(round(SURFACE2, 16));
        seg.setPadding(dp(5), dp(5), dp(5), dp(5));
        content.addView(seg, lp(-1, dp(66), 0, dp(8)));
        String cur = sp.getString(K_THEME, "dark");
        String[][] opts = {{"auto", "ตามระบบรถ"}, {"dark", "มืด"}, {"light", "สว่าง"}};
        for (final String[] o : opts) {
            boolean sel = o[0].equals(cur);
            TextView b = text(o[1], 18, sel ? ON_ACCENT : TEXT, sel);
            b.setGravity(Gravity.CENTER);
            b.setBackground(sel ? round(ACCENT, 12) : pressable(0x00000000, 12));
            b.setClickable(true);
            b.setOnClickListener(v -> {
                sp.edit().putString(K_THEME, o[0]).apply();
                applyTheme();
                build();
            });
            seg.addView(b, lp(0, -1, 1f, 0));
        }
        footer("“ตามระบบรถ” จะเปลี่ยนตามโหมดกลางวัน/กลางคืนของจอ");

        LinearLayout a = group("เกี่ยวกับ");
        rowValue(a, "EX2 BY OAKHEN", "build " + AppUpdater.ownBuild(this), TEXT2);
        rowValue(a, "Termux / Claude Code", TermuxRun.installed(app) ? "ติดตั้งแล้ว" : "ไม่มี", TEXT2);
    }

    // ================= การกระทำ =================

    private void openClaudeCode() {
        if (!TermuxRun.installed(app)) { toast("ยังไม่ได้ลง Termux"); return; }
        if (!ClaudeCode.openOnScreen(app)) toast("เปิด Termux ไม่ได้");
    }

    private void start(Class<?> c, boolean newTask) {
        try {
            Intent i = new Intent(this, c);
            if (newTask) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable e) { toast("เปิดหน้านี้ไม่ได้"); }
    }

    /** เปิด MainActivity ของแอพเดิม + ยิง route extra แบบ best-effort หลาย key (ไม่ตรงก็เปิดหน้าหลัก) */
    private void openCar(String route) {
        try {
            Intent i = new Intent();
            i.setClassName(getPackageName(), CAR_MAIN);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (route != null) for (String k : new String[]{"route", "screen", "destination", "start_destination", "nav_route", "tab"}) i.putExtra(k, route);
            startActivity(i);
        } catch (Throwable t) { toast("เปิดแอปรถไม่ได้"); }
    }

    @Override protected void onResume() {
        super.onResume();
        if (content != null && (page == 3 || page == 4 || page == 1)) reload();   // ค่าที่อาจเปลี่ยนจากที่อื่น (เว็บ/แบ่งจอ)
        else if (page == 0) { ui.removeCallbacks(liveTick); ui.post(liveTick); }
        else if (page == 2) { ui.removeCallbacks(swcTick); ui.post(swcTick); }
    }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(liveTick); ui.removeCallbacks(swcTick); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private CompoundButton.OnCheckedChangeListener saver(final String key) {
        return (b, on) -> sp.edit().putBoolean(key, on).apply();
    }

    // ================= คอมโพเนนต์ =================

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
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
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(round(SURFACE, 18));
        g.setClipToOutline(true);
        return g;
    }

    /** กลุ่มแบบ inset (หัวข้อด้านบน + การ์ดมุมมน) */
    private LinearLayout group(String title) {
        if (title != null) header(title);
        LinearLayout g = surface();
        content.addView(g, lp(-1, -2, 0, dp(title == null ? 24 : 8)));
        return g;
    }

    private View sep() {
        View v = new View(this);
        v.setBackgroundColor(SEP);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2 + 1));
        l.leftMargin = dp(20);
        v.setLayoutParams(l);
        return v;
    }

    private LinearLayout baseRow(LinearLayout g, String title, String sub) {
        if (g.getChildCount() > 0) g.addView(sep());
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(76));
        row.setPadding(dp(20), dp(12), dp(20), dp(12));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(title, 20, TEXT, false));
        if (sub != null && !sub.isEmpty()) texts.addView(text(sub, 15, TEXT2, false), lp(-1, -2, 0, dp(3)));
        row.addView(texts, lp(0, -2, 1f, 0));
        g.addView(row);
        return row;
    }

    private Switch rowSwitch(LinearLayout g, String title, String sub, String key, boolean def) {
        LinearLayout row = baseRow(g, title, sub);
        final Switch sw = new Switch(this);
        sw.setChecked(sp.getBoolean(key, def));
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{0xFFFFFFFF, dark ? 0xFFE5E5EA : 0xFFFFFFFF}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{GREEN, dark ? 0xFF94A3B8 : 0xFF94A3B8}));   // ราง Material โปร่ง ~30% — ใช้สีสว่างให้เห็นตอนปิด
        sw.setScaleX(1.35f); sw.setScaleY(1.35f);
        LinearLayout.LayoutParams l = lp(-2, -2, 0, 0);
        l.leftMargin = dp(24); l.rightMargin = dp(8);
        row.addView(sw, l);
        row.setClickable(true);
        row.setBackground(pressable(0x00000000, 0));
        row.setOnClickListener(v -> { if (sw.isEnabled()) sw.toggle(); });
        sw.setOnCheckedChangeListener(saver(key));
        return sw;
    }

    private View rowParent(Switch sw) { return (View) sw.getParent(); }

    private void setRowEnabled(View row, boolean on) {
        row.setAlpha(on ? 1f : 0.38f);
        row.setEnabled(on);
        if (row instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) row;
            for (int i = 0; i < vg.getChildCount(); i++) if (vg.getChildAt(i) instanceof Switch) vg.getChildAt(i).setEnabled(on);
        }
    }

    private void rowNav(LinearLayout g, String title, String sub, String value, View.OnClickListener l) {
        LinearLayout row = baseRow(g, title, sub);
        if (value != null) {
            LinearLayout.LayoutParams vl = lp(-2, -2, 0, 0);
            vl.leftMargin = dp(16);
            row.addView(text(value, 18, TEXT2, false), vl);
        }
        View chev = icon("chevron-right", TEXT3, 26);
        ((LinearLayout.LayoutParams) chev.getLayoutParams()).leftMargin = dp(14);
        row.addView(chev);
        row.setClickable(true);
        row.setBackground(pressable(0x00000000, 0));
        row.setOnClickListener(l);
    }

    private TextView rowValue(LinearLayout g, String title, String value, int color) {
        LinearLayout row = baseRow(g, title, null);
        TextView v = text(value, 18, color, false);
        v.setGravity(Gravity.END);
        LinearLayout.LayoutParams vl = lp(-2, -2, 0, 0);
        vl.leftMargin = dp(16);
        row.addView(v, vl);
        return v;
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

    /** ไอคอนขาวบนสี่เหลี่ยมมุมมนสีทึบ (แบบหน้า Settings) — ตกแต่งข้างข้อความ จึงไม่ต้องมีคำอธิบายสำหรับ screen reader */
    private View iconTile(String icon, String color, int sizeDp) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(round(android.graphics.Color.parseColor(color), sizeDp * 0.27f));
        View i = new View(this);
        i.setBackground(new IconDrawable(icon, 0xFFFFFFFF));
        int s = dp(sizeDp * 0.55f);
        f.addView(i, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
        f.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return f;
    }

    private View icon(String name, int color, int sizeDp) {
        View i = new View(this);
        i.setBackground(new IconDrawable(name, color));
        i.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return i;
    }

    private TextView statTile(LinearLayout parent, String label, boolean first) {
        LinearLayout t = surface();
        t.setPadding(dp(22), dp(20), dp(22), dp(20));
        t.addView(text(label, 16, TEXT2, false));
        TextView v = text("–", 40, TEXT, true);
        t.addView(v, lp(-1, -2, 0, dp(4)));
        LinearLayout.LayoutParams l = lp(0, -2, 1f, 0);
        if (!first) l.leftMargin = dp(14);
        parent.addView(t, l);
        return v;
    }

    private void bigAction(LinearLayout parent, String glyph, String label, String color, boolean first, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(20), 0, dp(20), 0);
        b.setBackground(pressable(SURFACE, 18));
        b.addView(iconTile(glyph, color, 48), lp(dp(48), dp(48), 0, 0));
        TextView t = text(label, 20, TEXT, true);
        LinearLayout.LayoutParams tl = lp(0, -2, 1f, 0);
        tl.leftMargin = dp(16);
        b.addView(t, tl);
        b.setClickable(true);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams bl = lp(0, dp(96), 1f, 0);
        if (parent.getChildCount() > 0) bl.leftMargin = dp(14);
        parent.addView(b, bl);
    }

    private void tile(LinearLayout row, String glyph, String label, boolean first, View.OnClickListener l) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setBackground(pressable(SURFACE, 18));
        t.addView(icon(glyph, ACCENT_TEXT, 34));
        TextView n = text(label, 17, TEXT, false);
        n.setGravity(Gravity.CENTER);
        t.addView(n, lp(-2, -2, 0, dp(6)));
        t.setClickable(true);
        t.setOnClickListener(l);
        LinearLayout.LayoutParams p = lp(0, dp(124), 1f, 0);
        if (!first) p.leftMargin = dp(14);
        row.addView(t, p);
    }

    // ---------- ตัวช่วยสไตล์ ----------

    private GradientDrawable round(int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    /** พื้นหลังที่มีเอฟเฟกต์ตอนกด (ripple) */
    private android.graphics.drawable.Drawable pressable(int color, float rDp) {
        GradientDrawable mask = round(0xFFFFFFFF, rDp);
        return new RippleDrawable(ColorStateList.valueOf(PRESSED), round(color, rDp), mask);
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h, weight);
        l.topMargin = top;
        return l;
    }

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
