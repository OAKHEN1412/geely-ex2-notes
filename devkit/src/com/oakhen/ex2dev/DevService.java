package com.oakhen.ex2dev;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

/**
 * OakhenService (คงชื่อคลาส DevService ให้ manifest เดิมชี้ได้) — foreground service เล็ก ๆ
 * หน้าที่: คงโปรเซสให้ overlay กล่องลอยอยู่ + โชว์กล่องตอนบูต (ตามสวิตช์ในหน้าตั้งค่า) + กู้จอถ้า backlight ค้างดำ
 * ⚠️ ถอด socket/DexClassLoader/RCE ออกทั้งหมดตามผล /scrutinize (กล่องลอย baked ในแอปแล้ว ไม่ต้องใช้ push)
 */
public class DevService extends Service {
    static final String TAG = "EX2Dev";
    static final String CH = "ex2dev";
    private boolean started = false;
    private volatile boolean waitingUnlock = false;

    private boolean userUnlocked() {
        try {
            android.os.UserManager um = (android.os.UserManager) getSystemService(USER_SERVICE);
            return um == null || um.isUserUnlocked();
        } catch (Throwable t) { return true; }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundSafe();
        // directBootAware: ตอนบูตอาจถูกสตาร์ทก่อนผู้ใช้ปลดล็อก → SharedPreferences (CE storage) ยังใช้ไม่ได้ = crash (เห็น 13 ธ.ค. 00:41)
        // → รอ ACTION_USER_UNLOCKED แล้วค่อยเริ่มระบบย่อย
        if (!started && !userUnlocked()) {
            if (!waitingUnlock) {
                waitingUnlock = true;
                try {
                    getApplicationContext().registerReceiver(new android.content.BroadcastReceiver() {
                        @Override public void onReceive(android.content.Context c, Intent i) {
                            try { c.unregisterReceiver(this); } catch (Throwable ignored) {}
                            waitingUnlock = false;
                            onStartCommand(null, 0, 0);
                        }
                    }, new android.content.IntentFilter(Intent.ACTION_USER_UNLOCKED));
                } catch (Throwable t) { Log.e(TAG, "wait unlock", t); waitingUnlock = false; }
                Log.i(TAG, "user ยังไม่ปลดล็อก → รอ USER_UNLOCKED");
            }
            return START_STICKY;
        }
        if (!started) {
            started = true;
            final android.content.Context app = getApplicationContext();
            // กู้ backlight เผื่อค้างดำจากรอบก่อน (process ตายตอนปิดจอ)
            try { FloatingBox.recoverBacklight(app); } catch (Throwable ignored) {}
            // Wi-Fi เปิดเสมอ + สแกนหาเครือข่ายเดิม (ตามสวิตช์ในหน้าตั้งค่า)
            try { WifiKeeper.start(app); } catch (Throwable t) { Log.e(TAG, "WifiKeeper", t); }
            // อ่านนำทาง Maps + เพลง: ให้สิทธิ์ notification listener เอง (ต่อท้าย ไม่ทับ) + receiver จำลองสำหรับ emulator
            try { NavFeed.ensureEnabled(app); NavFeed.registerDebug(app); } catch (Throwable t) { Log.e(TAG, "NavFeed", t); }
            // กัน Play Services crash วน (PhoneHub → CrossProfileApps ที่จอไม่มี)
            try { GmsGuard.start(app); } catch (Throwable t) { Log.e(TAG, "GmsGuard", t); }
            // เข็มทิศ Maps ใช้ทิศ GPS (ค่า override ของ sensorservice หายเมื่อรีบูต → สั่งใหม่ทุกครั้ง)
            try { SensorGuard.apply(app); } catch (Throwable t) { Log.e(TAG, "SensorGuard", t); }
            // ปุ่มพวงมาลัย (ดักรหัส + ทำตามที่ตั้งไว้ในหน้า OAKHEN)
            try { SwcWatch.start(app); } catch (Throwable t) { Log.e(TAG, "SwcWatch", t); }
            // บันทึกการเดินทาง (อ่านค่ารถทุก 5 วิตอนจอเปิด)
            try { TripLog.start(app); } catch (Throwable t) { Log.e(TAG, "TripLog", t); }
            // แอร์ล่วงหน้า/โหมดจอด (คืนโหมดที่ค้าง + ตั้งปลุกตารางเวลาใหม่หลังรีบูต) + โหมด Valet
            try { ClimateKeeper.boot(app); } catch (Throwable t) { Log.e(TAG, "ClimateKeeper", t); }
            // ระบบย่อยที่ไม่ต้องพร้อมในไม่กี่วิแรก (ส่วนใหญ่มี delay ภายในอยู่แล้ว 15-30 วิ หรือค่าเริ่มปิด) → ทยอยเริ่มทีละตัวหลัง 1.5 วิ
            // แทนที่จะอัดทั้งหมดบน main thread ก้อนเดียวตอนบูต (ช่วง CPU load สูงสุด) — ลำดับเดิมคงไว้
            final Handler mh = new Handler(Looper.getMainLooper());
            long at = 1500;
            at = later(mh, at, "WebDash", () -> WebDash.apply(app));   // หน้าเว็บดูข้อมูลรถจากมือถือ (ตามสวิตช์ · ค่าเริ่มปิด)
            at = later(mh, at, "Notify", () -> Notify.start(app));   // แจ้งเตือน/คำสั่ง Telegram
            at = later(mh, at, "BleServer", () -> BleServer.boot(app));   // แอป iPhone ทาง BLE (ค่าเริ่มปิด)
            at = later(mh, at, "UsbPower", () -> UsbPower.boot(app));   // ชาร์จพ็อกเก็ต Wi-Fi อัตโนมัติ (ค่าเริ่มเปิด)
            at = later(mh, at, "Tailscale", () -> TailscaleCar.boot(app));   // เข้ารถจากทุกที่ผ่าน tailnet (ค่าเริ่มปิด)
            // หลังรีบูตเต็ม: กดปุ่ม ADB ใน Dialer แล้วเปิด stub แบต (Google Maps) + Widevine L3 คืนเอง
            at = later(mh, at, "RootFix", () -> RootFix.boot(app));
            at = later(mh, at, "AotKeeper", () -> AotKeeper.boot(app));   // คอมไพล์ AOT ให้แอปที่เพิ่งลง/อัปเดต (เฉพาะจอด P)
            at = later(mh, at, "MovieMode", () -> MovieMode.boot(app));
            at = later(mh, at, "VoiceWarm", () -> VoiceCmd.keepWarm(app));   // แอป Google อุ่นไว้ → กดไมค์แล้วพร้อมฟังเร็ว
            try { LiveTap.boot(app); } catch (Throwable t) { Log.e(TAG, "LiveTap", t); }   // เฟรมกล้องหน้าให้แอป AI ในเครื่อง (pref live_ai · ค่าเริ่มเปิด)
            // ล็อกอิน Claude Code ด้วย /login ใน Termux เอง (ไม่ผ่านหน้าเว็บ) → แอปไม่รู้ว่าพร้อม คำสั่งเสียงเลยไม่ส่งให้ Claude
            // หลังบูต 90 วิ ถ้ายังไม่ได้ตั้งค่า: ลองเรียก Claude สั้น ๆ ครั้งเดียว ผ่าน = เปิดใช้กับไมค์ (ClaudeCode.check ตั้ง cc_token_set ให้)
            new Handler(Looper.getMainLooper()).postDelayed(() -> new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);   // งานเบื้องหลังล้วน ไม่แย่ง CPU จาก UI/กล้อง
                try {
                    if (TermuxRun.installed(app) && !ClaudeCode.ready(app)) Log.i(TAG, "Claude Code auto-check: " + ClaudeCode.check(app));
                } catch (Throwable t) { Log.w(TAG, "Claude Code auto-check", t); }
            }, "cc-autocheck").start(), 90000);
            ClimateKeeper.setListener(m -> Notify.send(app, "❄️ " + m));   // เหตุการณ์แอร์/โหมดจอด → มือถือ (send ไม่บล็อก)
            // ฐานข้อมูลที่ชาร์จ (อัปเดตทุก 7 วันเมื่อมีเน็ต)
            new Handler(Looper.getMainLooper()).postDelayed(() -> { try { ChargerDb.refreshIfStale(app); } catch (Throwable ignored) {} }, 120000);
            // เวลาไทย + ซิงก์เวลาจากเน็ต (จอเดิมใช้โซนจีน นาฬิกาเร็ว 1 ชม.)
            try { TimeKeeper.start(app); } catch (Throwable t) { Log.e(TAG, "TimeKeeper", t); }
            try { CarCam.boot(app); } catch (Throwable t) { Log.e(TAG, "CarCam", t); }
            // แบ่งจอปิดแอนิเมชันชั่วคราว — ถ้า process ตายก่อนคืนค่า ให้คืนตอนนี้
            try { SplitScreen.animRestore(app); } catch (Throwable t) { Log.e(TAG, "animRestore", t); }
            // task ที่ค้างโหมดหน้าต่างจากแบ่งจอรอบก่อน (process ตาย/อัปเดตแอพ) → คืนเต็มจอ ไม่งั้นเปิดจากหน้าหลักแล้วได้ครึ่งจอ
            SplitScreen.worker().post(new Runnable() {
                public void run() { try { SplitScreen.endSession(app); } catch (Throwable t) { Log.e(TAG, "endSession", t); } }
            });
            // โผล่กล่องตอนบูตเฉพาะเมื่อ เปิดกล่องลอย + เปิด "เริ่มอัตโนมัติหลังบูต" (สวิตช์แยกในหน้าตั้งค่า)
            if (Prefs.get(app, Prefs.KEY_FLOATING, true) && Prefs.get(app, Prefs.KEY_AUTOSTART, true)) {
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    public void run() { try { FloatingBox.show(app); } catch (Throwable ignored) {} }
                }, 4000);
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    /** เริ่มระบบย่อยบน main thread หลัง delay ms (กันตัวหนึ่งพังไม่ให้ตัวอื่นไม่ถูกเริ่ม) · คืนเวลาของตัวถัดไป (+250 ms) */
    private static long later(Handler h, long ms, final String name, final Runnable r) {
        h.postDelayed(new Runnable() { public void run() { try { r.run(); } catch (Throwable t) { Log.e(TAG, name, t); } } }, ms);
        return ms + 250;
    }

    private void startForegroundSafe() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                NotificationChannel c = new NotificationChannel(CH, "EX2 BY OAKHEN", NotificationManager.IMPORTANCE_MIN);
                if (nm != null) nm.createNotificationChannel(c);
                Notification n = new Notification.Builder(this, CH)
                        .setContentTitle("EX2 BY OAKHEN")
                        .setContentText("กล่องลอยทำงาน")
                        .setSmallIcon(android.R.drawable.stat_notify_sync)
                        .setOngoing(true)
                        .build();
                startForeground(4711, n);
            }
        } catch (Throwable t) {
            Log.e(TAG, "startForeground failed", t);
            // ต้องเรียก startForeground ให้ได้ ไม่งั้น system ฆ่า service + START_STICKY วนลูป -> fallback ขั้นต่ำ / stopSelf
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                    if (nm != null) nm.createNotificationChannel(new NotificationChannel(CH, "EX2", NotificationManager.IMPORTANCE_MIN));
                    Notification n = new Notification.Builder(this, CH)
                            .setSmallIcon(android.R.drawable.stat_notify_sync).build();
                    startForeground(4711, n);
                }
            } catch (Throwable t2) {
                Log.e(TAG, "fallback foreground failed, stopping", t2);
                try { stopSelf(); } catch (Throwable ignored) {}
            }
        }
    }
}
