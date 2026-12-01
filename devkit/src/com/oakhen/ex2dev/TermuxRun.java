package com.oakhen.ex2dev;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * สั่งคำสั่งใน Termux ผ่าน RUN_COMMAND (คำสั่งรันในบริบทของแอป Termux = สิทธิ์แอปธรรมดา ไม่ใช่ root)
 * ต้องมี: ~/.termux/termux.properties allow-external-apps = true · OAKHEN ประกาศ com.termux.permission.RUN_COMMAND
 * ผลกลับทาง PendingIntent (Termux ส่ง Bundle "result": stdout/stderr/exitCode/err/errmsg)
 * ห้ามเรียกบนเธรด main (run() รอผล)
 */
final class TermuxRun {
    static final String TAG = "EX2Termux";
    static final String PKG = "com.termux", BASH = "/data/data/com.termux/files/usr/bin/bash";
    private static final String ACTION = "com.oakhen.ex2dev.TERMUX_RESULT";
    private static final AtomicInteger SEQ = new AtomicInteger((int) (System.currentTimeMillis() & 0xffff));

    static final class Result {
        int exit = -1; String out = "", err = "", fail;
        boolean ok() { return fail == null && exit == 0; }
        public String toString() { return fail != null ? "fail: " + fail : "exit " + exit + (err.isEmpty() ? "" : " stderr: " + err); }
    }

    private TermuxRun() {}

    static boolean installed(Context c) {
        try { c.getPackageManager().getPackageInfo(PKG, 0); return true; } catch (Throwable t) { return false; }
    }

    /** เปิดหน้าจอ Termux พร้อม session ใหม่ที่รัน script (เช่น claude) ให้ผู้ใช้ใช้งานต่อเอง */
    static boolean openSession(Context ctx, String script) {
        Context app = ctx.getApplicationContext();
        if (!installed(app)) return false;
        try {
            Intent i = new Intent("com.termux.RUN_COMMAND").setClassName(PKG, "com.termux.app.RunCommandService")
                    .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
                    .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-lc", script})
                    .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
                    .putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
                    .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0");   // เปิด session ใหม่และสลับไปหน้า Termux
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
            return true;
        } catch (Throwable t) { Log.w(TAG, "openSession", t); return false; }
    }

    /** รัน `bash -c script` (stdin = ข้อความที่ส่งเข้า หรือ null) แล้วรอผลสูงสุด timeoutMs */
    static Result run(Context ctx, String script, String stdin, long timeoutMs) {
        final Context app = ctx.getApplicationContext();
        final Result r = new Result();
        if (!installed(app)) { r.fail = "ยังไม่ได้ลง Termux"; return r; }
        final int id = SEQ.incrementAndGet();
        final CountDownLatch done = new CountDownLatch(1);
        BroadcastReceiver rx = new BroadcastReceiver() {
            public void onReceive(Context c, Intent i) {
                if (i.getIntExtra("id", -1) != id) return;
                Bundle b = i.getBundleExtra("result");
                if (b != null) {
                    r.out = String.valueOf(b.getString("stdout", ""));
                    r.err = String.valueOf(b.getString("stderr", ""));
                    r.exit = b.getInt("exitCode", -1);
                    int e = b.getInt("err", -1);
                    if (e > 0 && e != -1) r.fail = "Termux err " + e + ": " + b.getString("errmsg", "");
                } else r.fail = "ไม่มีผลจาก Termux";
                done.countDown();
            }
        };
        app.registerReceiver(rx, new IntentFilter(ACTION));
        try {
            Intent back = new Intent(ACTION).setPackage(app.getPackageName()).putExtra("id", id);
            PendingIntent pi = PendingIntent.getBroadcast(app, id, back, PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_UPDATE_CURRENT);
            Intent i = new Intent("com.termux.RUN_COMMAND").setClassName(PKG, "com.termux.app.RunCommandService")
                    .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
                    .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"-c", script})
                    .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
                    .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                    .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi);
            if (stdin != null) i.putExtra("com.termux.RUN_COMMAND_STDIN", stdin);
            if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) r.fail = "หมดเวลา (" + timeoutMs / 1000 + " วิ)";
        } catch (Throwable t) {
            r.fail = t.getClass().getSimpleName() + ": " + t.getMessage();
            Log.w(TAG, "run", t);
        } finally {
            try { app.unregisterReceiver(rx); } catch (Throwable ignored) {}
        }
        Log.i(TAG, "รัน #" + id + " → " + r);
        return r;
    }
}
