package com.oakhen.ex2dev;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaMetadataRetriever;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * หน้า "กล้องติดรถ" ในหน้า OAKHEN: ดูคลิปย้อนหลังที่ CarCam อัดไว้ (cam_YYYYMMDD_HHMMSS[_lock].mp4 ไฟล์ละ ~1 นาที)
 * จัดกลุ่มคลิปที่ต่อเนื่องกันเป็น "ช่วงขับ" (ห่างกัน > 2 นาที = ช่วงใหม่) → แตะ = เล่นต่อเนื่องทั้งช่วงใน DashCamPlayer
 * ความปลอดภัย: เล่นได้เฉพาะตอนจอด (เกียร์ P + ความเร็ว < 1) — ตัวเล่นปิดเองทันทีถ้าออกจาก P (ไม่บังกล้องถอย)
 */
final class DashCamPage extends LinearLayout {
    static final String TITLE = "กล้องติดรถ";
    private static final Pattern NAME = Pattern.compile("cam_(\\d{8})_(\\d{6})(_lock)?\\.mp4");
    private static final long GAP_MS = 2 * 60_000L;

    private final int SURFACE, SURFACE2, TEXT, TEXT2, TEXT3, ACCENT, ACCENT_TEXT, ON_ACCENT, PRESSED;
    private static final int RED = 0xFFFF453A, GREEN = 0xFF30D158, ORANGE = 0xFFFF9F0A;
    private final boolean dark;
    private final float density;
    private final boolean narrow;

    private TextView recState, storage;
    private LinearLayout list;
    private boolean lockedOnly;
    private TextView chipAll, chipLocked;
    private volatile int gen;   // กันผลโหลดเก่าทับของใหม่

    /** คลิปหนึ่งไฟล์ */
    static final class Clip {
        File file; long start; boolean locked;
        String name() { return file.getName(); }
    }

    /** ช่วงขับ = คลิปต่อเนื่อง (เรียงเก่า→ใหม่) */
    static final class Trip {
        final List<Clip> clips = new ArrayList<Clip>();
        long start() { return clips.get(0).start; }
        long end() { return clips.get(clips.size() - 1).start + 60_000L; }
        boolean anyLocked() { for (Clip c : clips) if (c.locked) return true; return false; }
        long bytes() { long b = 0; for (Clip c : clips) b += c.file.length(); return b; }
    }

    DashCamPage(Context c, boolean dark) {
        super(c);
        this.dark = dark;
        density = c.getResources().getDisplayMetrics().density;
        narrow = c.getResources().getDisplayMetrics().widthPixels / density < 1100;
        if (dark) {
            SURFACE = OakUi.SURFACE; SURFACE2 = OakUi.FILL; TEXT = OakUi.TXT; TEXT2 = OakUi.TXT2; TEXT3 = 0xFF8E8E96;
            ACCENT = OakUi.ACC; ACCENT_TEXT = OakUi.ACC_TXT; ON_ACCENT = 0xFFFFFFFF; PRESSED = 0x26FFFFFF;
        } else {
            SURFACE = 0xFFFFFFFF; SURFACE2 = 0xFFE9EDF1; TEXT = 0xFF0F172A; TEXT2 = 0xFF475569; TEXT3 = 0xFF64748B;
            ACCENT = OakUi.ACC; ACCENT_TEXT = 0xFF2F55C7; ON_ACCENT = 0xFFFFFFFF; PRESSED = 0x14000000;
        }
        setOrientation(VERTICAL);
        build();
    }

    // ---------- โครงหน้า ----------

    private void build() {
        LinearLayout head = new LinearLayout(getContext());
        head.setBackground(round(SURFACE, 18));
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(22), dp(18), dp(22), dp(18));
        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(VERTICAL);
        recState = text("กำลังอ่านสถานะ…", 20, TEXT, true);
        texts.addView(recState);
        storage = text("", 15, TEXT2, false);
        texts.addView(storage, lp(-1, -2, 0, dp(4)));
        head.addView(texts, lp(0, -2, 1f, 0));
        TextView refresh = button("รีเฟรช", false);
        refresh.setOnClickListener(v -> load());
        head.addView(refresh, lp(-2, dp(52), 0, 0));
        addView(head, lp(-1, -2, 0, dp(24)));

        LinearLayout chips = new LinearLayout(getContext());
        chipAll = chip("ทั้งหมด");
        chipLocked = chip("ล็อกไว้เท่านั้น");
        chipAll.setOnClickListener(v -> { lockedOnly = false; load(); });
        chipLocked.setOnClickListener(v -> { lockedOnly = true; load(); });
        chips.addView(chipAll, lp(-2, dp(48), 0, 0));
        LinearLayout.LayoutParams l2 = lp(-2, dp(48), 0, 0);
        l2.leftMargin = dp(10);
        chips.addView(chipLocked, l2);
        addView(chips, lp(-1, -2, 0, dp(18)));

        list = new LinearLayout(getContext());
        list.setOrientation(VERTICAL);
        addView(list, lp(-1, -2, 0, dp(8)));

        TextView foot = text("แตะช่วงขับเพื่อเล่นต่อเนื่องทุกคลิปในช่วงนั้น · ดูได้เฉพาะตอนจอดเกียร์ P (ออกจาก P = ปิดตัวเล่นเอง) · "
                + "คลิปล็อก = ไม่ถูกลบอัตโนมัติเมื่อพื้นที่เต็ม 8 GB (เบรกแรงจะล็อกให้เอง)", 15, TEXT3, false);
        foot.setPadding(dp(20), 0, dp(20), 0);
        addView(foot, lp(-1, -2, 0, dp(16)));
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); load(); }

    void load() {
        styleChips();
        final int g = ++gen;
        final boolean onlyLocked = lockedOnly;
        new Thread(() -> {
            JSONObject st = null;
            try { st = CarCam.status(); } catch (Throwable ignored) {}
            final List<Trip> trips = trips(onlyLocked);
            long total = 0; int n = 0, nl = 0;
            for (File f : CarCam.files()) { total += f.length(); n++; if (f.getName().endsWith("_lock.mp4")) nl++; }
            final JSONObject fst = st;
            final long ft = total; final int fn = n, fnl = nl;
            post(() -> { if (g == gen) render(fst, trips, ft, fn, fnl); });
        }, "ex2-dashcam-list").start();
    }

    /** อ่านไฟล์ → ช่วงขับ (ช่วงใหม่สุดก่อน · ในช่วงเรียงเก่า→ใหม่) */
    static List<Trip> trips(boolean lockedOnly) {
        List<Clip> clips = new ArrayList<Clip>();
        SimpleDateFormat p = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US);
        for (File f : CarCam.files()) {   // ใหม่ → เก่า
            Matcher m = NAME.matcher(f.getName());
            if (!m.matches()) continue;
            Clip c = new Clip();
            c.file = f;
            c.locked = m.group(3) != null;
            if (lockedOnly && !c.locked) continue;
            try { c.start = p.parse(m.group(1) + m.group(2)).getTime(); } catch (Throwable t) { c.start = f.lastModified() - 60_000L; }
            clips.add(c);
        }
        // เรียงตามเวลาในชื่อไฟล์ (ใหม่ → เก่า) — mtime เชื่อไม่ได้ (เปลี่ยนชื่อตอนล็อก/คัดลอกไฟล์)
        java.util.Collections.sort(clips, (a, b) -> Long.compare(b.start, a.start));
        List<Trip> out = new ArrayList<Trip>();
        Trip cur = null;
        for (int i = clips.size() - 1; i >= 0; i--) {   // เก่า → ใหม่
            Clip c = clips.get(i);
            if (cur == null || c.start - cur.clips.get(cur.clips.size() - 1).start > GAP_MS) { cur = new Trip(); out.add(0, cur); }
            cur.clips.add(c);
        }
        return out;
    }

    private void render(JSONObject st, List<Trip> trips, long total, int n, int nl) {
        if (st != null && st.optBoolean("recording")) {
            recState.setText("● กำลังอัด" + (st.optBoolean("pausedR") ? " (พักตอนถอย)" : ""));
            recState.setTextColor(RED);
        } else if (st != null && st.optBoolean("auto")) {
            recState.setText("อัดอัตโนมัติ: เปิด (ยังไม่ได้อัดตอนนี้)");
            recState.setTextColor(TEXT);
        } else {
            recState.setText("ไม่ได้อัดอยู่");
            recState.setTextColor(TEXT);
        }
        storage.setText(String.format(Locale.US, "%d คลิป (ล็อก %d) · ใช้ %.1f / %.0f GB", n, nl,
                total / 1073741824.0, CarCam.MAX_BYTES / 1073741824.0));

        list.removeAllViews();
        if (trips.isEmpty()) {
            TextView e = text(lockedOnly ? "ยังไม่มีคลิปที่ล็อกไว้" : "ยังไม่มีคลิป — เปิดอัดได้จากเว็บ OAKHEN หรือ Telegram", 18, TEXT2, false);
            e.setPadding(dp(20), dp(24), dp(20), dp(24));
            list.addView(e);
            return;
        }
        String lastDay = null;
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        for (int i = 0; i < trips.size(); i++) {
            final Trip t = trips.get(i);
            String day = dayLabel(t.start());
            if (!day.equals(lastDay)) {
                TextView h = text(day, 18, TEXT2, true);
                list.addView(h, lp(-1, -2, 0, lastDay == null ? dp(6) : dp(22)));
                lastDay = day;
            }
            LinearLayout row = new LinearLayout(getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(round(SURFACE, 16));
            row.setPadding(dp(12), dp(12), dp(20), dp(12));
            row.setClickable(true);
            row.setForeground(new RippleDrawable(ColorStateList.valueOf(PRESSED), null, round(0xFFFFFFFF, 16)));

            FrameLayout thumbBox = new FrameLayout(getContext());
            thumbBox.setBackground(round(SURFACE2, 10));
            ImageView thumb = new ImageView(getContext());
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setClipToOutline(true);
            thumb.setBackground(round(SURFACE2, 10));
            thumbBox.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
            row.addView(thumbBox, lp(dp(192), dp(108), 0, 0));
            loadThumb(thumb, t.clips.get(0).file);

            LinearLayout tx = new LinearLayout(getContext());
            tx.setOrientation(VERTICAL);
            tx.setPadding(dp(18), 0, 0, 0);
            long mins = Math.max(1, (t.end() - t.start()) / 60_000L);
            tx.addView(text(hm.format(new Date(t.start())) + " – " + hm.format(new Date(t.end())), 24, TEXT, true));
            tx.addView(text(String.format(Locale.US, "%d นาที · %d คลิป · %.0f MB", mins, t.clips.size(), t.bytes() / 1048576.0),
                    16, TEXT2, false), lp(-2, -2, 0, dp(4)));
            if (t.anyLocked()) {
                TextView b = text("ล็อกไว้", 14, ON_ACCENT, true);
                b.setBackground(round(ORANGE, 8));
                b.setPadding(dp(10), dp(2), dp(10), dp(2));
                tx.addView(b, lp(-2, -2, 0, dp(8)));
            }
            row.addView(tx, lp(0, -2, 1f, 0));
            View play = new View(getContext());
            play.setBackground(new IconDrawable("play", ACCENT_TEXT));
            row.addView(play, lp(dp(36), dp(36), 0, 0));
            row.setOnClickListener(v -> open(t));
            list.addView(row, lp(-1, -2, 0, dp(10)));
        }
    }

    private void open(Trip t) {
        new Thread(() -> {   // อ่าน VHAL นอกเธรด UI
            final String why = DashCamPlayer.notParkedReason(getContext());
            post(() -> {
                if (!isAttachedToWindow()) return;
                if (why != null) Toast.makeText(getContext(), why, Toast.LENGTH_LONG).show();
                else new DashCamPlayer(getContext(), t.clips, 0, this::load).show();
            });
        }, "ex2-dashcam-open").start();
    }

    private void loadThumb(final ImageView iv, final File f) {
        new Thread(() -> {
            Bitmap b = null;
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(f.getAbsolutePath());
                Bitmap full = r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (full != null) {   // ช่องซ้ายบน = กล้องหน้า
                    int w = full.getWidth() / 2, h = full.getHeight() / 2;
                    Bitmap crop = Bitmap.createBitmap(full, 0, 0, w, h);
                    b = Bitmap.createScaledBitmap(crop, w / 2, h / 2, true);
                    if (crop != full) crop.recycle();
                    full.recycle();
                }
            } catch (Throwable ignored) {
            } finally { try { r.release(); } catch (Throwable ignored) {} }
            final Bitmap fb = b;
            if (fb != null) iv.post(() -> iv.setImageBitmap(fb));
        }, "ex2-dashcam-thumb").start();
    }

    private static String dayLabel(long t) {
        Calendar c = Calendar.getInstance(), d = Calendar.getInstance();
        d.setTimeInMillis(t);
        if (c.get(Calendar.YEAR) == d.get(Calendar.YEAR) && c.get(Calendar.DAY_OF_YEAR) == d.get(Calendar.DAY_OF_YEAR)) return "วันนี้";
        c.add(Calendar.DAY_OF_YEAR, -1);
        if (c.get(Calendar.YEAR) == d.get(Calendar.YEAR) && c.get(Calendar.DAY_OF_YEAR) == d.get(Calendar.DAY_OF_YEAR)) return "เมื่อวาน";
        return new SimpleDateFormat("d MMM yyyy", new Locale("th", "TH")).format(new Date(t));
    }

    // ---------- ตัวช่วยสไตล์ ----------

    private void styleChips() {
        if (chipAll == null) return;
        TextView[] cs = {chipAll, chipLocked};
        for (int i = 0; i < 2; i++) {
            boolean sel = (i == 1) == lockedOnly;
            cs[i].setBackground(sel ? round(ACCENT, 24) : round(SURFACE2, 24));
            cs[i].setTextColor(sel ? ON_ACCENT : TEXT);
            cs[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    private TextView chip(String s) {
        TextView t = text(s, 17, TEXT, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(22), 0, dp(22), 0);
        t.setClickable(true);
        return t;
    }

    private TextView button(String s, boolean primary) {
        TextView t = text(s, 17, primary ? ON_ACCENT : TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(22), 0, dp(22), 0);
        t.setBackground(round(primary ? ACCENT : SURFACE2, 14));
        t.setClickable(true);
        t.setForeground(new RippleDrawable(ColorStateList.valueOf(PRESSED), null, round(0xFFFFFFFF, 14)));
        return t;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    private GradientDrawable round(int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, h, weight);
        l.topMargin = top;
        return l;
    }

    private int dp(float v) { return (int) (v * density + 0.5f); }
}
