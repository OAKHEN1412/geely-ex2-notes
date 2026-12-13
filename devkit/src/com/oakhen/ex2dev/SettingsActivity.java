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
 * หน้า OAKHEN — ดีไซน์เดียวกับหน้าหลักสไตล์ Tesla (สี/ระยะ/ฟอนต์/ไอคอนจาก OakUi):
 * การ์ดเมนูหมวดซ้าย + เนื้อหาขวาเป็นการ์ดมุม 28 บนพื้นดำ OLED (จอแคบ/แบ่งจอ = แท็บหมวดด้านบน)
 * ปุ่ม/แถว ≥ 64dp สำหรับจอรถ, pressed state จาง 120ms, ไอคอนเส้นสีเดียว, ข้อความสั้น — คำอธิบายยาวอยู่ใต้การ์ด
 * ฟังก์ชันทั้งหมดเหมือนเดิม: กล่องลอย/แบ่งจอ/Wi-Fi/เวลา/เข็มทิศ/หน้าเว็บ/Claude/เสียง/ปุ่มพวงมาลัย/ทริป/อัปเดต/ฟีเจอร์ Geely
 */
public class SettingsActivity extends Activity {

    // ---------- โทเคนธีม (ตั้งค่าใน applyTheme) ----------
    static final String K_THEME = "ui_theme", K_PAGE = "ui_page";   // theme: auto / dark / light
    private int BG, SIDEBAR, SURFACE, SURFACE2, SEP, TEXT, TEXT2, TEXT3, ACCENT, ACCENT_TEXT, ON_ACCENT, PRESSED, TRACK_OFF;
    private static final int GREEN = 0xFF30D158, RED = 0xFFFF453A, ORANGE = 0xFFFF9F0A;
    private boolean dark;

    private static final String CAR_MAIN = "com.geely.ex2.tools.MainActivity";

    private SharedPreferences sp;
    private Context app;
    private final Handler ui = new Handler();
    private LinearLayout content;       // เนื้อหาหน้าขวา
    private ScrollView contentScroll;
    private final List<View> navItems = new ArrayList<View>();
    private final List<IconDrawable> navIcons = new ArrayList<IconDrawable>();   // null = แท็บแบบชิป (จอแคบ)
    private int page;
    private boolean narrow;

    // หมวด: ไอคอน Lucide, ชื่อ, สี (ไม่ใช้แล้ว — ไอคอนสีเดียวตามดีไซน์ Tesla · เก็บไว้ให้ตารางเดิมไม่เปลี่ยน)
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
            // OakUi (Tesla OLED): ตัวหนังสือรอง #A1A1AA บนการ์ด #101113 = 7.6:1 · accent ตัวหนังสือ #8AA6FF = 7.9:1
            BG = OakUi.BG; SIDEBAR = OakUi.SURFACE; SURFACE = OakUi.SURFACE; SURFACE2 = OakUi.FILL; SEP = 0xFF232428;
            TEXT = OakUi.TXT; TEXT2 = OakUi.TXT2; TEXT3 = OakUi.TXT3; ACCENT = OakUi.ACC; ACCENT_TEXT = OakUi.ACC_TXT;
            ON_ACCENT = OakUi.ON_ACC; PRESSED = OakUi.PRESS; TRACK_OFF = OakUi.TRACK_OFF;
        } else {
            // สว่าง: ชุดเดียวกันแบบกลับสี — ตัวหนังสือรอง #52525B = 7.7:1 · accent ตัวหนังสือ #2F55C7 = 6.3:1 บนขาว
            BG = 0xFFF2F2F5; SIDEBAR = 0xFFFFFFFF; SURFACE = 0xFFFFFFFF; SURFACE2 = 0xFFE9E9EE; SEP = 0xFFE4E4E9;
            TEXT = 0xFF111113; TEXT2 = 0xFF52525B; TEXT3 = 0xFF8E8E96; ACCENT = OakUi.ACC; ACCENT_TEXT = 0xFF2F55C7;
            ON_ACCENT = 0xFFFFFFFF; PRESSED = 0xFFDCDCE2; TRACK_OFF = 0xFFC7C7CC;
        }
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
    }

    private void build() {
        narrow = getResources().getDisplayMetrics().widthPixels / getResources().getDisplayMetrics().density < 1100;
        navItems.clear();
        navIcons.clear();
        OakUi.SafeFrame frame = new OakUi.SafeFrame(this);   // เนื้อหาจบที่ y=968 (แถบระบบรถทับ 968–1080)
        frame.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(narrow ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        // ขอบจอ 32 · ขวา 56 เว้นกล่อง ☰ ที่ขอบขวา (y≈360–440) เหมือนหน้าหลัก
        if (!narrow) root.setPadding(dp(OakUi.EDGE), dp(24), dp(56), dp(24));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        if (narrow) root.addView(topTabs(), new LinearLayout.LayoutParams(-1, -2));
        else root.addView(sidebar(), new LinearLayout.LayoutParams(dp(360), -1));

        contentScroll = new ScrollView(this);
        contentScroll.setFillViewport(true);
        contentScroll.setVerticalScrollBarEnabled(false);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int side = narrow ? dp(OakUi.GAP) : 0;
        content.setPadding(side, dp(narrow ? 8 : 8), side, dp(OakUi.EDGE));
        FrameLayout center = new FrameLayout(this);   // จำกัดความกว้างให้อ่านง่าย
        center.addView(content, new FrameLayout.LayoutParams(narrow ? -1 : Math.min(dp(1300), getResources().getDisplayMetrics().widthPixels - dp(360 + OakUi.EDGE + OakUi.GAP + 56)), -2, Gravity.START));
        contentScroll.addView(center);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(narrow ? -1 : 0, narrow ? 0 : -1, 1f);
        if (!narrow) cl.leftMargin = dp(OakUi.GAP);   // ระยะห่างระหว่างการ์ด 16
        root.addView(contentScroll, cl);
        setContentView(frame);
        showPage(page);
    }

    // ================= ส่วนนำทาง =================

    private View sidebar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackground(round(SIDEBAR, OakUi.R_CARD));
        bar.setPadding(dp(16), dp(28), dp(16), dp(16));

        TextView brand = text("OAKHEN", 30, TEXT, true);
        brand.setPadding(dp(16), 0, dp(16), 0);
        bar.addView(brand);
        TextView sub = text("EX2 · build " + AppUpdater.ownBuild(this), 16, TEXT2, false);
        sub.setPadding(dp(16), 0, dp(16), 0);
        bar.addView(sub, lp(-1, -2, 0, dp(6)));

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        bar.addView(sv, lp(-1, 0, 1f, dp(20)));
        for (int i = 0; i < PAGES.length; i++) list.addView(navItem(i), lp(-1, dp(OakUi.BTN_H), 0, i == 0 ? 0 : dp(4)));

        // ทางเข้าหน้าตั้งค่ารถเดิม (CAR_MAIN) — อยู่ล่างสุดของเมนูเสมอ
        LinearLayout carBtn = new LinearLayout(this);
        carBtn.setGravity(Gravity.CENTER_VERTICAL);
        carBtn.setPadding(dp(16), 0, dp(16), 0);
        carBtn.setBackground(pressable(SURFACE2, 20));
        carBtn.addView(icon("car", TEXT, 26));
        TextView ct = text("ตั้งค่ารถเดิม (Geely)", 19, TEXT, true);
        LinearLayout.LayoutParams ctl = lp(0, -2, 1f, 0);
        ctl.leftMargin = dp(16);
        carBtn.addView(ct, ctl);
        carBtn.addView(icon("chevron-right", TEXT2, 24));
        carBtn.setClickable(true);
        carBtn.setOnClickListener(v -> openCar(null));
        bar.addView(carBtn, lp(-1, dp(OakUi.BTN_H), 0, dp(12)));
        return bar;
    }

    private View navItem(final int i) {
        LinearLayout it = new LinearLayout(this);
        it.setGravity(Gravity.CENTER_VERTICAL);
        it.setPadding(dp(16), 0, dp(16), 0);
        IconDrawable ic = new IconDrawable(PAGES[i][0], TEXT2);
        View iv = new View(this);
        iv.setBackground(ic);
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        it.addView(iv, lp(dp(26), dp(26), 0, 0));
        TextView t = text(PAGES[i][1], 19, TEXT, false);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tl = lp(0, -2, 1f, 0);
        tl.leftMargin = dp(16);
        it.addView(t, tl);
        it.setClickable(true);
        it.setOnClickListener(v -> showPage(i));
        it.setTag(t);
        navItems.add(it);
        navIcons.add(ic);
        return it;
    }

    private View topTabs() {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setBackgroundColor(BG);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(dp(OakUi.GAP), dp(12), dp(OakUi.GAP), dp(8));
        hs.addView(row);
        for (int i = 0; i < PAGES.length; i++) {
            final int k = i;
            TextView chip = text(PAGES[i][1], 18, TEXT, false);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(24), 0, dp(24), 0);
            chip.setClickable(true);
            chip.setOnClickListener(v -> showPage(k));
            chip.setTag(chip);
            navItems.add(chip);
            navIcons.add(null);
            LinearLayout.LayoutParams l = lp(-2, dp(OakUi.BTN_H), 0, 0);
            l.rightMargin = dp(8);
            row.addView(chip, l);
        }
        return hs;
    }

    private void highlightNav() {
        for (int i = 0; i < navItems.size(); i++) {
            View v = navItems.get(i);
            boolean sel = i == page;
            IconDrawable ic = i < navIcons.size() ? navIcons.get(i) : null;
            TextView t = (TextView) v.getTag();
            if (ic == null) {   // ชิปบนสุด (จอแคบ): เลือกอยู่ = พื้น accent
                v.setBackground(sel ? round(ACCENT, OakUi.R_PILL) : pressable(SURFACE2, OakUi.R_PILL));
                t.setTextColor(sel ? ON_ACCENT : TEXT);
            } else {            // เมนูซ้าย: เลือกอยู่ = พื้นปุ่ม + ไอคอน accent
                v.setBackground(sel ? round(SURFACE2, 20) : pressable(0x00000000, 20));
                t.setTextColor(sel ? TEXT : TEXT2);
                ic.setColor(sel ? ACCENT_TEXT : TEXT2);
            }
            t.setTypeface(sel ? OakUi.medium() : OakUi.regular());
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
        TextView title = text(PAGES[i][1], narrow ? 30 : 38, TEXT, true);
        title.setPadding(dp(8), 0, 0, 0);
        content.addView(title, lp(-1, -2, 0, dp(16)));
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
        content.addView(tiles, lp(-1, -2, 0, dp(OakUi.GAP + 8)));
        liveSoc = statTile(tiles, "แบตเตอรี่", true);
        liveRange = statTile(tiles, "วิ่งได้อีก", false);
        liveGear = statTile(tiles, "เกียร์", false);
        liveAir = statTile(tiles, "แอร์", false);
        liveNote = text("กำลังอ่านค่าจากรถ…", 16, TEXT2, false);
        liveNote.setPadding(dp(8), 0, dp(8), 0);
        content.addView(liveNote, lp(-1, -2, 0, dp(12)));

        header("ทางลัด");
        LinearLayout r1 = new LinearLayout(this), r2 = new LinearLayout(this);
        content.addView(r1, lp(-1, -2, 0, dp(12)));
        content.addView(r2, lp(-1, -2, 0, dp(OakUi.GAP)));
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
        final Switch master = rowSwitch(g, "แสดงกล่องลอย", "ปุ่ม ☰ ที่ขอบขวาของจอ — เข้าหน้านี้ / สั่งเสียง / แบ่งจอ", Prefs.KEY_FLOATING, true);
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

        LinearLayout tg = group("เสียงตอบกลับ");
        String curVoice = VoiceAssistant.voicePref(app);
        for (int i = 0; i < VoiceAssistant.VOICES.length; i++) {
            final String name = VoiceAssistant.VOICES[i];
            boolean on = name.equals(curVoice) || (curVoice.isEmpty() && i == VoiceAssistant.VOICES.length - 1);
            rowAction(tg, (on ? "✓  " : "     ") + VoiceAssistant.VOICE_LABELS[i], on ? ACCENT_TEXT : TEXT, v -> {
                VoiceAssistant.setVoicePref(app, name, null);
                VoiceAssistant.preview(app, "สวัสดีครับ นี่คือเสียงที่เลือก");
                reload();
            });
        }
        rowSwitch(tg, "พูดตอบเมื่อสั่งจากปุ่มบนจอ", "ปิด = แสดงแค่ข้อความในลูกโป่ง (ปุ่มพวงมาลัยพูดเสมอ)", VoiceCmd.K_SPEAK, true)
                .setOnCheckedChangeListener(saver(VoiceCmd.K_SPEAK));
        rowAction(tg, "ทดลองฟัง", ACCENT_TEXT, v -> VoiceAssistant.preview(app, "สวัสดีครับ แบตเหลือเจ็ดสิบหกเปอร์เซ็นต์"));
        footer("ใช้เสียงไทยของ Google · ไม่มีเน็ตจะใช้เสียงออฟไลน์แบบเดียวกัน");

        header("ปุ่มพวงมาลัย");
        LinearLayout card = surface();
        content.addView(card, lp(-1, -2, 0, dp(8)));
        swcStatus = text("", 16, TEXT2, false);
        swcStatus.setPadding(dp(28), dp(20), dp(28), dp(4));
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
        swcStatus.setText("กดปุ่มบนพวงมาลัย ชื่อปุ่มจะขึ้นสีฟ้า · " + SwcWatch.status());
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
            row.setPadding(dp(28), dp(6), dp(16), dp(6));
            row.setMinimumHeight(dp(OakUi.ROW_H + 8));
            boolean fresh = s != null && System.currentTimeMillis() - s.at < 1500;
            TextView name = text(SwcWatch.name(p) + (fresh ? (s.lastLong ? "  ● กดค้าง" : "  ● กด") : ""), 19, fresh ? ACCENT_TEXT : TEXT, fresh);
            row.addView(name, lp(0, -2, 1f, 0));
            row.addView(swcPill(p, false), lp(dp(240), dp(OakUi.BTN_H), 0, 0));
            LinearLayout.LayoutParams l2 = lp(dp(240), dp(OakUi.BTN_H), 0, 0);
            l2.leftMargin = dp(12);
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
        pill.setBackground(set ? OakUi.pressBg(this, ACCENT, 0xFF3358C0, 20) : pressable(SURFACE2, 20));
        TextView k = text(longPress ? "กดค้าง" : "กดสั้น", 14, set ? 0xE6FFFFFF : TEXT2, false);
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

        LinearLayout m = group("ความจำของ Claude");
        rowAction(m, "ดูสิ่งที่จำไว้", ACCENT_TEXT, v -> new Thread(() -> {
            final String t = ClaudeCode.memoryText(app);
            runOnUiThread(() -> new AlertDialog.Builder(this, dark ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT)
                    .setTitle("Claude จำไว้ว่า")
                    .setMessage(t == null ? "อ่านไม่ได้ (Termux ไม่ตอบ)" : t.isEmpty() ? "ยังไม่มี — พูดว่า “จำไว้ว่า…” ได้เลย" : t)
                    .setPositiveButton("ปิด", null).show());
        }).start());
        rowAction(m, "ล้างความจำทั้งหมด", ORANGE, v -> new AlertDialog.Builder(this, dark ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT)
                .setTitle("ล้างความจำ Claude?")
                .setMessage("ลบสิ่งที่จำไว้และบทสนทนาล่าสุดทั้งหมด ย้อนกลับไม่ได้")
                .setPositiveButton("ล้าง", (d, w) -> new Thread(() -> {
                    final String err = ClaudeCode.clearMemory(app);
                    runOnUiThread(() -> toast(err == null ? "ล้างความจำแล้ว" : "ล้างไม่สำเร็จ: " + err));
                }).start())
                .setNegativeButton("ยกเลิก", null).show());
        footer("พูดว่า “จำไว้ว่า…” ให้ Claude จด · “ลืม…” ให้ลบ · “จำอะไรเกี่ยวกับฉันบ้าง” ให้สรุป · จำบทสนทนา 30 รอบล่าสุดให้เอง");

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
            if (i % cols == 0) { row = new LinearLayout(this); content.addView(row, lp(-1, -2, 0, dp(i == 0 ? 12 : OakUi.GAP))); }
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
        seg.setBackground(round(SURFACE, OakUi.R_PILL));
        seg.setPadding(dp(6), dp(6), dp(6), dp(6));
        content.addView(seg, lp(-1, dp(OakUi.BTN_H + 12), 0, dp(12)));
        String cur = sp.getString(K_THEME, "dark");
        String[][] opts = {{"auto", "ตามระบบรถ"}, {"dark", "มืด"}, {"light", "สว่าง"}};
        for (final String[] o : opts) {
            boolean sel = o[0].equals(cur);
            TextView b = text(o[1], 18, sel ? ON_ACCENT : TEXT, sel);
            b.setGravity(Gravity.CENTER);
            b.setBackground(sel ? round(ACCENT, 32) : pressable(0x00000000, 32));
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
        TextView t = OakUi.text(this, s, size, color, bold ? OakUi.medium() : OakUi.regular());
        t.setIncludeFontPadding(true);   // ภาษาไทยมีสระบน/ล่าง — เผื่อพื้นที่ไม่ให้ตัด
        return t;
    }

    private void header(String s) {
        TextView h = text(s, 17, TEXT2, true);
        h.setPadding(dp(28), 0, dp(28), 0);
        content.addView(h, lp(-1, -2, 0, dp(OakUi.EDGE)));
    }

    private void footer(String s) {
        TextView f = text(s, 15, TEXT2, false);   // TEXT2 ไม่ใช่ TEXT3: ข้อความอ่านต้องคอนทราสต์ ≥ 4.5:1
        f.setPadding(dp(28), 0, dp(28), 0);
        content.addView(f, lp(-1, -2, 0, dp(12)));
    }

    private LinearLayout surface() {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(round(SURFACE, OakUi.R_CARD));
        g.setClipToOutline(true);
        return g;
    }

    /** กลุ่ม: หัวข้อด้านบน + การ์ดมุม 28 */
    private LinearLayout group(String title) {
        if (title != null) header(title);
        LinearLayout g = surface();
        content.addView(g, lp(-1, -2, 0, dp(title == null ? OakUi.GAP + 8 : 12)));
        return g;
    }

    private View sep() {
        View v = new View(this);
        v.setBackgroundColor(SEP);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        l.leftMargin = dp(28);
        v.setLayoutParams(l);
        return v;
    }

    private LinearLayout baseRow(LinearLayout g, String title, String sub) {
        if (g.getChildCount() > 0) g.addView(sep());
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(OakUi.ROW_H));
        row.setPadding(dp(28), dp(14), dp(24), dp(14));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(title, 20, TEXT, false));
        if (sub != null && !sub.isEmpty()) texts.addView(text(sub, 15, TEXT2, false), lp(-1, -2, 0, dp(4)));
        row.addView(texts, lp(0, -2, 1f, 0));
        g.addView(row);
        return row;
    }

    private Switch rowSwitch(LinearLayout g, String title, String sub, String key, boolean def) {
        LinearLayout row = baseRow(g, title, sub);
        final Switch sw = new Switch(this);
        sw.setChecked(sp.getBoolean(key, def));
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{0xFFFFFFFF, dark ? 0xFFD1D1D6 : 0xFFFFFFFF}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{ACCENT, TRACK_OFF}));   // เปิด = ฟ้า Tesla · ปิด = เทาเข้ม (ราง Material โปร่ง ~30% จึงใช้สีทึบ)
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
        View chev = icon("chevron-right", TEXT2, 26);
        ((LinearLayout.LayoutParams) chev.getLayoutParams()).leftMargin = dp(12);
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
        TextView t = text(title, 20, color, true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(dp(OakUi.ROW_H));
        t.setPadding(dp(28), 0, dp(28), 0);
        t.setClickable(true);
        t.setBackground(pressable(0x00000000, 0));
        t.setOnClickListener(l);
        g.addView(t, new LinearLayout.LayoutParams(-1, -2));
    }

    /** ไอคอนเส้นสีเดียวในวงกลมพื้นปุ่ม (แบบปุ่มด่วนของหน้าหลัก) — ตกแต่งข้างข้อความ จึงไม่ต้องมีคำอธิบายสำหรับ screen reader */
    private View iconTile(String icon, String colorUnused, int sizeDp) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(round(SURFACE2, sizeDp / 2f));
        View i = new View(this);
        i.setBackground(new IconDrawable(icon, ACCENT_TEXT));
        int s = dp(sizeDp * 0.5f);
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
        t.setPadding(dp(28), dp(24), dp(28), dp(24));
        t.addView(text(label, 17, TEXT2, false));
        TextView v = OakUi.text(this, "–", 52, TEXT, OakUi.light());   // ตัวเลขใหญ่น้ำหนักบาง
        v.setSingleLine(true);
        t.addView(v, lp(-1, -2, 0, dp(12)));
        LinearLayout.LayoutParams l = lp(0, -2, 1f, 0);
        if (!first) l.leftMargin = dp(OakUi.GAP);
        parent.addView(t, l);
        return v;
    }

    private void bigAction(LinearLayout parent, String glyph, String label, String color, boolean first, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setPadding(dp(24), 0, dp(24), 0);
        b.setBackground(pressable(SURFACE, OakUi.R_CARD));
        b.addView(iconTile(glyph, color, 56), lp(dp(56), dp(56), 0, 0));
        TextView t = text(label, 21, TEXT, true);
        LinearLayout.LayoutParams tl = lp(0, -2, 1f, 0);
        tl.leftMargin = dp(20);
        b.addView(t, tl);
        b.setClickable(true);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams bl = lp(0, dp(112), 1f, 0);
        if (parent.getChildCount() > 0) bl.leftMargin = dp(OakUi.GAP);
        parent.addView(b, bl);
    }

    private void tile(LinearLayout row, String glyph, String label, boolean first, View.OnClickListener l) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setBackground(pressable(SURFACE, OakUi.R_CARD));
        t.addView(icon(glyph, ACCENT_TEXT, 32));
        TextView n = text(label, 18, TEXT, false);
        n.setGravity(Gravity.CENTER);
        t.addView(n, lp(-2, -2, 0, dp(12)));
        t.setClickable(true);
        t.setOnClickListener(l);
        LinearLayout.LayoutParams p = lp(0, dp(136), 1f, 0);
        if (!first) p.leftMargin = dp(OakUi.GAP);
        row.addView(t, p);
    }

    // ---------- ตัวช่วยสไตล์ (ค่ากลางจาก OakUi) ----------

    private GradientDrawable round(int color, float rDp) { return OakUi.round(this, color, rDp); }

    /** พื้นหลังที่มี pressed state (จางออก 120ms) */
    private android.graphics.drawable.Drawable pressable(int color, float rDp) {
        return OakUi.pressBg(this, color, PRESSED, rDp);
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h, weight);
        l.topMargin = top;
        return l;
    }

    private int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
}
