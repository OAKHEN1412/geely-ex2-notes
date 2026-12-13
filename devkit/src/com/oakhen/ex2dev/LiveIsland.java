package com.oakhen.ex2dev;

import android.app.ActivityManager;
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.util.List;

/**
 * เกาะสด (Live Activities) — ตัวคำนวณสถานะกิจกรรมที่เล็ก ๆ ข้างเกาะลอย ☰ (FloatingBox) · ไม่มี UI ในไฟล์นี้
 * ลำดับความสำคัญ: สายเข้า/คุย > ทางเลี้ยว (เฉพาะตอนไม่ได้อยู่ใน Maps) > ชาร์จ > เพลง
 *  - Handler ตัวเดียวบน HandlerThread แยก วิ่ง 1 ครั้ง/วินาที เฉพาะตอน start() (เกาะแสดงอยู่) · stop() = removeCallbacks + quit
 *  - binder ทั้งหมด (getRunningTasks, MediaFeed.attach, AudioManager, TelephonyManager.listen) ทำบนเธรดนี้ ไม่แตะ main
 *  - ส่งผลกลับ main (Listener.onSnap) เฉพาะเมื่อ Snap เปลี่ยนจริง · nav/เพลงข้ามการคำนวณถ้า version() ไม่เปลี่ยน
 *  - สายเข้า: PhoneStateListener (ถ้าไม่มีสิทธิ์ → fallback AudioManager.getMode() เฉพาะ RINGTONE/IN_CALL) · อ่านไม่ได้ = ข้ามเงียบ ๆ
 */
final class LiveIsland {
    private LiveIsland() {}

    static final String TAG = "EX2Island";
    static final int NONE = 0, CALL = 1, NAV = 2, CHARGE = 3, MUSIC = 4;
    static final long TICK_MS = 1000, PAUSE_HOLD_MS = 120000;   // เพลงที่หยุดชั่วคราวยังโชว์ต่ออีก 2 นาที (กดเล่นต่อจากเกาะได้)

    /** snapshot immutable ของกิจกรรมที่โชว์ */
    static final class Snap {
        final int kind;
        final String cap;          // ข้อความบนแคปซูล (สั้น)
        final String l1, l2, l3;   // แผงขยาย: บรรทัดใหญ่/รอง/เสริม
        final boolean playing;
        final String key;
        Snap(int kind, String cap, String l1, String l2, String l3, boolean playing) {
            this.kind = kind; this.cap = cap; this.l1 = l1; this.l2 = l2; this.l3 = l3; this.playing = playing;
            key = kind + "|" + cap + "|" + l1 + "|" + l2 + "|" + l3 + "|" + playing;
        }
    }
    static final Snap EMPTY = new Snap(NONE, "", "", "", "", false);

    interface Listener { void onSnap(Snap s); }   // เรียกบน main thread

    private static HandlerThread sThread;
    private static Handler sH, sMain;
    private static Runnable sTick;
    private static Context sApp;
    private static Listener sListener;
    private static boolean sRunning, sPaused;
    private static Snap sLast = EMPTY;
    private static int sTickN;

    // call state (เขียนจากเธรด listener เดียวกับ sH)
    private static volatile int sCall = TelephonyManager.CALL_STATE_IDLE;
    private static boolean sCallOk;
    private static PhoneStateListener sPhoneL;

    // cache ตาม version
    private static int navVer = -1, musVer = -1;
    private static String navTop;
    private static Snap navSnap, musSnap;
    private static long musPlayingAt;

    /** snapshot ล่าสุดที่ส่งให้ UI (อ่านจาก main) */
    static synchronized Snap last() { return sLast; }

    static synchronized void start(Context ctx, Listener l) {
        if (sRunning) { sListener = l; return; }
        sApp = ctx.getApplicationContext();
        sListener = l;
        sMain = new Handler(Looper.getMainLooper());
        sThread = new HandlerThread("ex2dev-island");
        sThread.start();
        sH = new Handler(sThread.getLooper());
        sTick = new Runnable() { public void run() { tick(); } };
        sRunning = true; sPaused = false; sLast = EMPTY; sTickN = 0;
        navVer = -1; musVer = -1; navSnap = null; musSnap = null; musPlayingAt = 0; sCall = TelephonyManager.CALL_STATE_IDLE;
        sH.post(new Runnable() { public void run() { registerPhone(); } });
        sH.post(sTick);
    }

    static synchronized void stop() {
        if (!sRunning) return;
        sRunning = false;
        final Handler h = sH; final HandlerThread t = sThread;
        sListener = null; sLast = EMPTY;
        if (h != null) {
            h.removeCallbacks(sTick);
            h.post(new Runnable() { public void run() {
                unregisterPhone();
                if (t != null) t.quitSafely();
            } });
        }
        sH = null; sThread = null; sTick = null;
    }

    /** จอดับ (backlight) = หยุด tick · resume = เริ่มอ่านใหม่ทันที */
    static synchronized void pause() {
        if (!sRunning || sPaused) return;
        sPaused = true;
        if (sH != null) sH.removeCallbacks(sTick);
    }
    static synchronized void resume() {
        if (!sRunning || !sPaused) return;
        sPaused = false;
        if (sH != null) { sH.removeCallbacks(sTick); sH.post(sTick); }
    }

    private static void tick() {
        final Handler h; final Runnable self;
        synchronized (LiveIsland.class) { if (!sRunning || sPaused) return; h = sH; self = sTick; }
        try {
            Snap s = compute();
            boolean changed;
            final Listener l;
            synchronized (LiveIsland.class) {
                changed = !s.key.equals(sLast.key);
                if (changed) sLast = s;
                l = sListener;
            }
            if (changed && l != null) {
                final Snap fs = s;
                sMain.post(new Runnable() { public void run() {
                    Listener cur;
                    synchronized (LiveIsland.class) { cur = sListener; }
                    if (cur != null) cur.onSnap(fs);
                } });
            }
        } catch (Throwable t) { Log.w(TAG, "tick", t); }
        synchronized (LiveIsland.class) {
            if (sRunning && !sPaused && h != null && h == sH) h.postDelayed(self, TICK_MS);
        }
    }

    // ---------------- คำนวณ ----------------
    private static Snap compute() {
        Context app = sApp;
        int call = callState(app);
        if (call == TelephonyManager.CALL_STATE_RINGING) return new Snap(CALL, "สายเข้า", "สายเข้า", "โทรศัพท์", "", false);
        if (call == TelephonyManager.CALL_STATE_OFFHOOK) return new Snap(CALL, "กำลังคุย", "กำลังคุย", "โทรศัพท์", "", false);

        // ทางเลี้ยว: ซ่อนเมื่ออยู่ใน Maps (Maps โชว์เองอยู่แล้ว) · ไม่รู้แอปหน้าสุด = โชว์
        NavFeed.Nav n = NavFeed.nav();
        if (n.active) {
            String top = topPackage(app);
            if (!NavFeed.MAPS_PKG.equals(top)) {
                int v = NavFeed.version();
                String tk = top == null ? "" : top;
                if (navSnap == null || v != navVer || !tk.equals(navTop)) {
                    navVer = v; navTop = tk;
                    String ins = n.instruction.length() > 0 ? n.instruction : "นำทางอยู่";
                    String cap = n.distance.length() > 0 ? n.distance + "  " + ins : ins;
                    String l2 = n.distance.length() > 0 ? n.distance : "";
                    String l3 = join(n.eta.length() > 0 ? "ถึง " + n.eta : "", n.remaining, n.remainDist);
                    navSnap = new Snap(NAV, cap, ins, l2, l3, false);
                }
                return navSnap;
            }
        }

        if (ChargePanel.isCharging()) {
            if (++sTickN % 5 == 0) ChargePanel.poll(app);   // ให้ tracker ได้ค่าใหม่แม้หน้าหลักไม่ได้เปิด (ส่งงานไป Vhal thread เอง ไม่บล็อก)
            return charge(app);
        }
        if (++sTickN % 5 == 0) ChargePanel.poll(app);

        MediaFeed.Music m = MediaFeed.music(app);
        long now = System.currentTimeMillis();
        if (m.hasSession && m.playing) musPlayingAt = now;
        if (m.hasSession && (m.playing || now - musPlayingAt < PAUSE_HOLD_MS) && musPlayingAt > 0) {
            int v = MediaFeed.version();
            if (musSnap == null || v != musVer || musSnap.playing != m.playing) {
                musVer = v;
                String t = m.title.length() > 0 ? m.title : "เพลง";
                musSnap = new Snap(MUSIC, t, t, m.artist, "", m.playing);
            }
            return musSnap;
        }
        return EMPTY;
    }

    private static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.length() == 0) continue;
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(p);
        }
        return sb.toString();
    }

    // ---------------- ชาร์จ ----------------
    /** อ่านค่า tracker ของ ChargePanel (private static — ไม่มี getter; ใช้ reflection ครั้งเดียว ถ้าไม่ได้ = kW/% เป็น "--") */
    private static Snap charge(Context app) {
        double soc = -1, kw = Double.NaN;
        try { double[] sn = ChargePanel.snapshot(); soc = sn[0]; kw = sn[1]; } catch (Throwable ignored) {}
        String skw = ChargeMath.formatKw(kw), ssoc = soc < 0 ? "--" : String.valueOf(Math.round(soc));
        String eta = "--", tgt = "80%";
        if (soc >= 0) {
            double cap = TripLog.capacity(app);
            double target = soc >= 80 ? 100 : 80;
            tgt = target == 100 ? "100%" : "80%";
            eta = ChargeMath.formatEta(ChargeMath.etaMinutes(soc, target, kw, cap));
        }
        String cap = skw + " kW  " + ssoc + "%  " + eta;
        return new Snap(CHARGE, cap, skw + " kW  ·  " + ssoc + "%", "ถึง " + tgt + "  " + eta, "กำลังชาร์จ", false);
    }

    // ---------------- แอปหน้าสุด (เธรด island เท่านั้น) ----------------
    @SuppressWarnings("deprecation")
    private static String topPackage(Context app) {
        try {
            ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningTaskInfo> l = am.getRunningTasks(1);
            if (l != null && !l.isEmpty() && l.get(0).topActivity != null) return l.get(0).topActivity.getPackageName();
        } catch (Throwable t) { /* ไม่รู้ = โชว์ */ }
        return null;
    }

    // ---------------- สายเข้า ----------------
    private static void registerPhone() {
        try {
            TelephonyManager tm = (TelephonyManager) sApp.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return;
            sPhoneL = new PhoneStateListener() {   // สร้างบนเธรด island → callback มาที่ looper นี้
                @Override public void onCallStateChanged(int state, String number) { sCall = state; }
            };
            tm.listen(sPhoneL, PhoneStateListener.LISTEN_CALL_STATE);
            sCallOk = true;
        } catch (Throwable t) {   // SecurityException ฯลฯ → fallback AudioManager
            sCallOk = false; sPhoneL = null;
            Log.i(TAG, "call listener unavailable, fallback audio mode");
        }
    }

    private static void unregisterPhone() {
        try {
            PhoneStateListener l = sPhoneL; sPhoneL = null;
            if (l != null) {
                TelephonyManager tm = (TelephonyManager) sApp.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null) tm.listen(l, PhoneStateListener.LISTEN_NONE);
            }
        } catch (Throwable ignored) {}
        sCall = TelephonyManager.CALL_STATE_IDLE;
    }

    private static int callState(Context app) {
        if (sCallOk) return sCall;
        try {   // fallback: โหมดเสียงของระบบ (ไม่ต้องสิทธิ์) · ไม่นับ IN_COMMUNICATION (แอป VoIP/ผู้ช่วยเสียงใช้)
            AudioManager a = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            int mode = a.getMode();
            if (mode == AudioManager.MODE_RINGTONE) return TelephonyManager.CALL_STATE_RINGING;
            if (mode == AudioManager.MODE_IN_CALL) return TelephonyManager.CALL_STATE_OFFHOOK;
        } catch (Throwable ignored) {}
        return TelephonyManager.CALL_STATE_IDLE;
    }
}
