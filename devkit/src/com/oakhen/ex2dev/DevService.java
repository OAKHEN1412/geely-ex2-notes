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

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundSafe();
        if (!started) {
            started = true;
            final android.content.Context app = getApplicationContext();
            // กู้ backlight เผื่อค้างดำจากรอบก่อน (process ตายตอนปิดจอ)
            try { FloatingBox.recoverBacklight(app); } catch (Throwable ignored) {}
            // Wi-Fi เปิดเสมอ + สแกนหาเครือข่ายเดิม (ตามสวิตช์ในหน้าตั้งค่า)
            try { WifiKeeper.start(app); } catch (Throwable t) { Log.e(TAG, "WifiKeeper", t); }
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
            // หน้าเว็บดูข้อมูลรถจากมือถือ (ตามสวิตช์ · ค่าเริ่มปิด)
            try { WebDash.apply(app); } catch (Throwable t) { Log.e(TAG, "WebDash", t); }
            try { Notify.start(app); } catch (Throwable t) { Log.e(TAG, "Notify", t); }   // แจ้งเตือน/คำสั่ง Telegram
            try { BleServer.boot(app); } catch (Throwable t) { Log.e(TAG, "BleServer", t); }   // แอป iPhone ทาง BLE (ค่าเริ่มปิด)
            try { UsbPower.boot(app); } catch (Throwable t) { Log.e(TAG, "UsbPower", t); }   // ชาร์จพ็อกเก็ต Wi-Fi อัตโนมัติ (ค่าเริ่มเปิด)
            try { TailscaleCar.boot(app); } catch (Throwable t) { Log.e(TAG, "Tailscale", t); }   // เข้ารถจากทุกที่ผ่าน tailnet (ค่าเริ่มปิด)
            // หลังรีบูตเต็ม: กดปุ่ม ADB ใน Dialer แล้วเปิด stub แบต (Google Maps) + Widevine L3 คืนเอง
            try { RootFix.boot(app); } catch (Throwable t) { Log.e(TAG, "RootFix", t); }
            try { MovieMode.boot(app); } catch (Throwable t) { Log.e(TAG, "MovieMode", t); }
            try { VoiceCmd.keepWarm(app); } catch (Throwable t) { Log.e(TAG, "VoiceWarm", t); }   // แอป Google อุ่นไว้ → กดไมค์แล้วพร้อมฟังเร็ว
            try { LiveTap.boot(app); } catch (Throwable t) { Log.e(TAG, "LiveTap", t); }   // เฟรมกล้องหน้าให้แอป AI ในเครื่อง (pref live_ai · ค่าเริ่มเปิด)
            // ล็อกอิน Claude Code ด้วย /login ใน Termux เอง (ไม่ผ่านหน้าเว็บ) → แอปไม่รู้ว่าพร้อม คำสั่งเสียงเลยไม่ส่งให้ Claude
            // หลังบูต 90 วิ ถ้ายังไม่ได้ตั้งค่า: ลองเรียก Claude สั้น ๆ ครั้งเดียว ผ่าน = เปิดใช้กับไมค์ (ClaudeCode.check ตั้ง cc_token_set ให้)
            new Handler(Looper.getMainLooper()).postDelayed(() -> new Thread(() -> {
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
