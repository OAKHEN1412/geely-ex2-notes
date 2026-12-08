package com.oakhen.perception;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

/**
 * Foreground service hosting the live pipeline + the 47811 status/MJPEG server.
 * Start: BOOT_COMPLETED, the launcher activity, or
 *   adb shell am start-foreground-service -n com.oakhen.perception/.PerceptionService
 * Extras: --ez retry_gpu true (forget a crashed GPU attempt) · --es tap_host 10.0.2.2 (emulator tests)
 *         --es selftest /path/raw_frame.yuyv (GPU remap vs Java reference, result in logcat "PerceptionSelfTest" + files/selftest.json)
 */
public class PerceptionService extends Service {
    static final String TAG = "Perception";
    static volatile Pipeline sPipe;
    private HttpServer http;
    private BroadcastReceiver screen;

    @Override public void onCreate() {
        super.onCreate();
        foreground();
        Pipeline p = new Pipeline(this);
        p.screenOn = ((PowerManager) getSystemService(POWER_SERVICE)).isInteractive();
        screen = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                Pipeline q = sPipe;
                if (q != null) q.screenOn = Intent.ACTION_SCREEN_ON.equals(i.getAction());
                Log.i(TAG, "screen " + i.getAction());
            }
        };
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(screen, f);
        sPipe = p;
        http = new HttpServer(p);
        try { http.start(); } catch (Throwable t) { Log.w(TAG, "http :" + HttpServer.PORT + " " + t); }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        foreground();
        Pipeline p = sPipe;
        if (intent != null && p != null) {
            if (intent.getBooleanExtra("retry_gpu", false)) p.retryGpu = true;
            String host = intent.getStringExtra("tap_host");
            if (host != null && !host.isEmpty()) p.tapHost = host;
            final String st = intent.getStringExtra("selftest");
            if (st != null) new Thread(() -> SelfTest.run(getApplicationContext(), st), "perception-selftest").start();
        }
        if (p != null && !started) { started = true; p.start(); }
        return START_STICKY;
    }

    private boolean started;

    @Override public void onDestroy() {
        Pipeline p = sPipe;
        if (p != null) p.stop();
        sPipe = null;
        if (http != null) http.stop();
        try { unregisterReceiver(screen); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void foreground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("ai", "AI กล้องหน้า", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "ai")
                .setContentTitle("AI กล้องหน้า")
                .setContentText("ตรวจจับรถ/คนจากกล้องหน้า")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true)
                .build();
        startForeground(4712, n);
    }
}
