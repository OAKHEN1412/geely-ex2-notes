package com.oakhen.ex2dev;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * ตัวเล่นคลิปกล้องติดรถเต็มจอ (Dialog — ไม่ต้องเพิ่ม activity ใน manifest)
 * คลิป = ตาราง 2×2 (หน้า|หลัง / ซ้าย|ขวา) → เลือกดูทั้ง 4 หรือกล้องเดียว (ซูมช่องนั้นด้วย matrix ของ TextureView ไม่ต้องถอดรหัสใหม่)
 * เล่นต่อเนื่องข้ามคลิปในช่วงขับ · เร่ง 1/2/4 เท่า · ล็อก/ปลดล็อก · ลบ (เฉพาะคลิปที่ไม่ล็อก)
 * ความปลอดภัย: ตรวจทุก 1 วิ — ไม่ได้จอด P (หรืออ่านค่าไม่ได้) = หยุดและปิดทันที ให้จอกลับไปเป็นของรถ/กล้องถอย
 */
final class DashCamPlayer extends Dialog {
    private static final String[] VIEWS = {"ทั้ง 4", "หน้า", "หลัง", "ซ้าย", "ขวา"};
    private static final int[][] QUAD = {null, {0, 0}, {1, 0}, {0, 1}, {1, 1}};   // ช่อง (คอลัมน์, แถว)
    private static final float[] SPEEDS = {1f, 2f, 4f};
    private static final int ACCENT = OakUi.ACC, BAR = 0xCC000000, BTN = OakUi.FILL, TEXT = OakUi.TXT, TEXT2 = OakUi.TXT2,
            ORANGE = 0xFFFF9F0A, RED = 0xFFFF453A;

    private final List<DashCamPage.Clip> clips;
    private final Runnable onClosed;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final float density;
    private int idx, view, speedIdx;
    private MediaPlayer mp;
    private Surface surface;
    private TextureView tv;
    private SeekBar seek;
    private TextView clock, pos, playBtn, speedBtn, lockBtn, delBtn, clipInfo;
    private final List<TextView> viewChips = new ArrayList<TextView>();
    private View topBar, bottomBar;
    private boolean prepared, userSeeking, closing, checking;

    DashCamPlayer(Context c, List<DashCamPage.Clip> clips, int start, Runnable onClosed) {
        super(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        this.clips = new ArrayList<DashCamPage.Clip>(clips);
        this.idx = Math.max(0, Math.min(start, clips.size() - 1));
        this.onClosed = onClosed;
        density = c.getResources().getDisplayMetrics().density;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        build();
        setOnDismissListener(d -> {
            closing = true;
            ui.removeCallbacksAndMessages(null);
            releasePlayer();
            if (surface != null) { surface.release(); surface = null; }
            if (onClosed != null) onClosed.run();
        });
    }

    /** null = จอดอยู่ ดูได้ · ไม่งั้นข้อความเหตุผล (อ่านค่าไม่ได้ = ไม่ให้ดู) */
    static String notParkedReason(Context c) {
        try {
            JSONObject j = new JSONObject(WebDash.liveJson(c.getApplicationContext()));
            if (!j.optBoolean("car") || j.isNull("speed") || j.isNull("gear")) return "อ่านเกียร์/ความเร็วจากรถไม่ได้ — ดูคลิปได้เฉพาะตอนจอด";
            if (j.optDouble("speed", 99) >= 1 || j.optInt("gear", -1) != ClimateKeeper.GEAR_P) return "ดูคลิปย้อนหลังได้เฉพาะตอนจอด (เกียร์ P)";
            return null;
        } catch (Throwable t) { return "อ่านสถานะรถไม่ได้ — ดูคลิปได้เฉพาะตอนจอด"; }
    }

    // ---------- โครงหน้าจอ ----------

    private void build() {
        Window w = getWindow();
        if (w != null) {
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
        Context c = getContext();
        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(0xFF000000);

        tv = new TextureView(c);
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture st, int wd, int ht) { surface = new Surface(st); applyView(); play(idx, 0); }
            public void onSurfaceTextureSizeChanged(SurfaceTexture st, int wd, int ht) { applyView(); }
            public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { releasePlayer(); if (surface != null) { surface.release(); surface = null; } return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
        tv.setOnClickListener(v -> toggleBars());
        root.addView(tv, new FrameLayout.LayoutParams(-1, -1));

        // ---- แถบบน: ปิด · เวลา · เลือกกล้อง ----
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(BAR);
        top.setPadding(dp(16), dp(10), dp(16), dp(10));
        TextView close = btn("✕  ปิด");
        close.setOnClickListener(v -> dismiss());
        top.addView(close, lp(-2, dp(56)));
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(20), 0, dp(12), 0);
        clock = txt("--:--:--", 28, TEXT, true);
        titles.addView(clock);
        clipInfo = txt("", 15, TEXT2, false);
        titles.addView(clipInfo);
        top.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        for (int i = 0; i < VIEWS.length; i++) {
            final int k = i;
            TextView ch = btn(VIEWS[i]);
            ch.setOnClickListener(v -> { view = k; applyView(); });
            viewChips.add(ch);
            LinearLayout.LayoutParams l = lp(-2, dp(56));
            l.leftMargin = dp(8);
            top.addView(ch, l);
        }
        topBar = top;
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // ---- แถบล่าง: ปุ่มเล่น · แถบเลื่อน · ความเร็ว · ล็อก · ลบ ----
        LinearLayout bottom = new LinearLayout(c);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setBackgroundColor(BAR);
        bottom.setPadding(dp(16), dp(10), dp(16), dp(10));
        TextView prev = btn("⏮"), back = btn("−10 วิ"), fwd = btn("+10 วิ"), next = btn("⏭");
        playBtn = btn("หยุด");
        playBtn.setMinWidth(dp(84));
        prev.setOnClickListener(v -> { if (mp != null && prepared && mp.getCurrentPosition() > 3000) mp.seekTo(0); else if (idx > 0) play(idx - 1, 0); });
        next.setOnClickListener(v -> { if (idx < clips.size() - 1) play(idx + 1, 0); });
        back.setOnClickListener(v -> skip(-10_000));
        fwd.setOnClickListener(v -> skip(10_000));
        playBtn.setOnClickListener(v -> togglePlay());
        for (TextView b : new TextView[]{prev, back, playBtn, fwd, next}) {
            LinearLayout.LayoutParams l = lp(-2, dp(60));
            l.rightMargin = dp(8);
            bottom.addView(b, l);
        }
        seek = new SeekBar(c);
        seek.setMax(1000);
        seek.setProgressTintList(ColorStateList.valueOf(ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(ACCENT));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) { if (fromUser) showPos(p * duration() / 1000); }
            public void onStartTrackingTouch(SeekBar s) { userSeeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                userSeeking = false;
                if (mp != null && prepared) mp.seekTo((int) ((long) s.getProgress() * duration() / 1000));
            }
        });
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, dp(60), 1f);
        bottom.addView(seek, sl);
        pos = txt("0:00", 17, TEXT2, false);
        pos.setPadding(dp(8), 0, dp(12), 0);
        bottom.addView(pos);
        speedBtn = btn("1x");
        speedBtn.setMinWidth(dp(72));
        speedBtn.setOnClickListener(v -> { speedIdx = (speedIdx + 1) % SPEEDS.length; applySpeed(); });
        lockBtn = btn("ล็อก");
        lockBtn.setOnClickListener(v -> toggleLock());
        delBtn = btn("ลบ");
        delBtn.setOnClickListener(v -> confirmDelete());
        for (TextView b : new TextView[]{speedBtn, lockBtn, delBtn}) {
            LinearLayout.LayoutParams l = lp(-2, dp(60));
            l.leftMargin = dp(8);
            bottom.addView(b, l);
        }
        bottomBar = bottom;
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        setContentView(root);
        styleChips();
        ui.post(tick);
        ui.postDelayed(parkCheck, 250);
    }

    // ---------- เล่น ----------

    private void play(int i, int atMs) {
        if (closing || surface == null || i < 0 || i >= clips.size()) return;
        idx = i;
        releasePlayer();
        final DashCamPage.Clip clip = clips.get(i);
        try {
            mp = new MediaPlayer();
            mp.setSurface(surface);
            mp.setDataSource(clip.file.getAbsolutePath());
            mp.setOnPreparedListener(p -> {
                prepared = true;
                if (atMs > 0) p.seekTo(atMs);
                p.start();
                applySpeed();
                playBtn.setText("หยุด");
            });
            mp.setOnCompletionListener(p -> {
                if (idx < clips.size() - 1) play(idx + 1, 0);
                else { playBtn.setText("เล่น"); clipInfo.setText(info() + " · จบช่วงขับ"); }
            });
            mp.setOnErrorListener((p, what, extra) -> {
                clipInfo.setText("เล่นคลิปนี้ไม่ได้ (" + what + "/" + extra + ") — ข้ามไปคลิปถัดไป");
                if (idx < clips.size() - 1) ui.postDelayed(() -> play(idx + 1, 0), 1200);
                return true;
            });
            mp.prepareAsync();
        } catch (Throwable t) {
            clipInfo.setText("เปิดคลิปไม่ได้: " + t.getMessage());
        }
        styleLock();
        clipInfo.setText(info());
    }

    private String info() {
        DashCamPage.Clip c = clips.get(idx);
        return "คลิป " + (idx + 1) + "/" + clips.size() + " · " + new SimpleDateFormat("d MMM HH:mm", new Locale("th", "TH")).format(new Date(c.start))
                + (c.locked ? " · ล็อกไว้" : "");
    }

    private void releasePlayer() {
        prepared = false;
        if (mp != null) { try { mp.release(); } catch (Throwable ignored) {} mp = null; }
    }

    private void togglePlay() {
        if (mp == null || !prepared) return;
        if (mp.isPlaying()) { mp.pause(); playBtn.setText("เล่น"); }
        else { mp.start(); applySpeed(); playBtn.setText("หยุด"); }
    }

    private void skip(int ms) {
        if (mp == null || !prepared) return;
        int t = mp.getCurrentPosition() + ms;
        if (t < 0) { if (idx > 0) { play(idx - 1, Math.max(0, 60_000 + t)); return; } t = 0; }
        if (t >= duration()) { if (idx < clips.size() - 1) { play(idx + 1, Math.max(0, t - duration())); return; } t = duration() - 500; }
        mp.seekTo(t);
    }

    private void applySpeed() {
        speedBtn.setText((int) SPEEDS[speedIdx] + "x");
        if (mp == null || !prepared || !mp.isPlaying()) return;   // ตั้งตอนหยุดอยู่ = รถบางรุ่นเล่นต่อเอง
        try { mp.setPlaybackParams(new PlaybackParams().setSpeed(SPEEDS[speedIdx])); } catch (Throwable ignored) {}
    }

    private int duration() {
        try { return mp != null && prepared ? Math.max(1, mp.getDuration()) : 60_000; } catch (Throwable t) { return 60_000; }
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            if (closing) return;
            if (mp != null && prepared && !userSeeking) {
                try {
                    int p = mp.getCurrentPosition();
                    seek.setProgress((int) ((long) p * 1000 / duration()));
                    showPos(p);
                } catch (Throwable ignored) {}
            }
            ui.postDelayed(this, 250);
        }
    };

    private void showPos(long p) {
        DashCamPage.Clip c = clips.get(idx);
        clock.setText(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(c.start + p)));
        pos.setText(String.format(Locale.US, "%d:%02d", p / 60000, (p / 1000) % 60));
    }

    /**
     * เฝ้าเกียร์ทุก 250ms (แบบ ClimateOverlay): เข้า R/D/N = ปิดทันที ไม่บังภาพกล้องถอย
     * + ทุก 2 วิ ตรวจเต็ม (ความเร็ว/อ่านค่าไม่ได้) ด้วย notParkedReason
     */
    private int parkTicks;
    /** เดิม new Thread ทุก 250 ms ตลอดที่ตัวเล่นเปิด → ใช้เธรดเดิมซ้ำ (checking กันซ้อนอยู่แล้ว) · หมดอายุเองใน 20 วิ */
    private static final java.util.concurrent.ExecutorService PARK_POOL = new java.util.concurrent.ThreadPoolExecutor(0, 4, 20, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.SynchronousQueue<Runnable>(), new java.util.concurrent.ThreadFactory() {
                public Thread newThread(Runnable r) { Thread t = new Thread(r, "ex2-dashcam-park"); t.setDaemon(true); return t; }
            });
    private final Runnable parkCheck = new Runnable() {
        public void run() {
            if (closing) return;
            if (!checking) {
                checking = true;
                final boolean full = parkTicks++ % 8 == 0;
                final Runnable job = () -> {
                    String why = null;
                    try {
                        Integer g = ReverseWatch.readGear(getContext().getApplicationContext());
                        if (g != null && g != ClimateKeeper.GEAR_P) why = "ออกจากเกียร์ P";
                    } catch (Throwable ignored) {}
                    try { if (why == null && full) why = notParkedReason(getContext()); } catch (Throwable ignored) {}   // โยนข้อผิดพลาด → ยังรีเซ็ต checking ด้านล่าง ไม่ให้การตรวจตายถาวร
                    final String fw = why;
                    ui.post(() -> {
                        checking = false;
                        if (closing || fw == null) return;
                        releasePlayer();
                        Toast.makeText(getContext(), "ปิดตัวเล่นคลิป: " + fw, Toast.LENGTH_LONG).show();
                        dismiss();
                    });
                };
                // pool เต็ม (RejectedExecutionException) ต้องไม่ทำให้ตัวตรวจ "ออกจาก P แล้วปิดตัวเล่น" ตาย → สำรองด้วยเธรดใหม่
                try { PARK_POOL.execute(job); }
                catch (Throwable e) { try { new Thread(job, "ex2-dashcam-park").start(); } catch (Throwable e2) { checking = false; } }
            }
            ui.postDelayed(this, 250);
        }
    };

    // ---------- มุมกล้อง ----------

    /** ซูมช่องของกล้องที่เลือกให้เต็มพื้นที่แบบคงสัดส่วน (วิดีโอทั้งตารางและช่องเดียวเป็น 16:10 เท่ากัน) */
    private void applyView() {
        styleChips();
        float W = tv.getWidth(), H = tv.getHeight();
        if (W <= 0 || H <= 0) return;
        float aspect = (float) CarCam.OW / CarCam.OH;
        float dw = W, dh = W / aspect;
        if (dh > H) { dh = H; dw = H * aspect; }
        Matrix m = new Matrix();
        int[] q = QUAD[view];
        if (q == null) {
            m.setScale(dw / W, dh / H);
            m.postTranslate((W - dw) / 2, (H - dh) / 2);
        } else {
            m.setScale(2 * dw / W, 2 * dh / H);
            m.postTranslate((W - dw) / 2 - q[0] * dw, (H - dh) / 2 - q[1] * dh);
        }
        tv.setTransform(m);
        tv.invalidate();
    }

    private void toggleBars() {
        int v = topBar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE;
        topBar.setVisibility(v);
        bottomBar.setVisibility(v);
    }

    // ---------- ล็อก / ลบ ----------

    private void toggleLock() {
        DashCamPage.Clip c = clips.get(idx);
        File to = CarCam.setLocked(c.file, !c.locked);
        if (to == null) { Toast.makeText(getContext(), "เปลี่ยนสถานะล็อกไม่ได้", Toast.LENGTH_SHORT).show(); return; }
        c.file = to;
        c.locked = to.getName().endsWith("_lock.mp4");
        styleLock();
        clipInfo.setText(info());
    }

    private void confirmDelete() {
        final DashCamPage.Clip c = clips.get(idx);
        if (c.locked) { Toast.makeText(getContext(), "คลิปนี้ล็อกอยู่ — ปลดล็อกก่อนถึงจะลบได้", Toast.LENGTH_LONG).show(); return; }
        new AlertDialog.Builder(getContext())
                .setTitle("ลบคลิปนี้?")
                .setMessage(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(c.start)) + " · ลบแล้วกู้คืนไม่ได้")
                .setNegativeButton("ยกเลิก", null)
                .setPositiveButton("ลบ", (d, w) -> {
                    releasePlayer();
                    if (!c.file.delete()) { Toast.makeText(getContext(), "ลบไม่ได้", Toast.LENGTH_SHORT).show(); play(idx, 0); return; }
                    clips.remove(idx);
                    if (clips.isEmpty()) { dismiss(); return; }
                    play(Math.min(idx, clips.size() - 1), 0);
                })
                .show();
    }

    private void styleLock() {
        boolean l = clips.get(idx).locked;
        lockBtn.setText(l ? "ปลดล็อก" : "ล็อก");
        lockBtn.setBackground(round(l ? ORANGE : BTN, 14));
        delBtn.setTextColor(l ? TEXT2 : RED);
    }

    private void styleChips() {
        for (int i = 0; i < viewChips.size(); i++) {
            boolean sel = i == view;
            TextView t = viewChips.get(i);
            t.setBackground(round(sel ? ACCENT : BTN, 14));
            t.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    // ---------- ตัวช่วย ----------

    private TextView btn(String s) {
        TextView t = txt(s, 19, TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(18), 0, dp(18), 0);
        t.setBackground(round(BTN, 14));
        t.setClickable(true);
        t.setForeground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, round(0xFFFFFFFF, 14)));
        return t;
    }

    private TextView txt(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable round(int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    private LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    private int dp(float v) { return (int) (v * density + 0.5f); }
}
