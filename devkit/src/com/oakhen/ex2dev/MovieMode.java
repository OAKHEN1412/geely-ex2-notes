package com.oakhen.ex2dev;

import android.app.ActivityManager;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.util.List;

/**
 * Movie mode: while Netflix / Disney+ / YouTube is on screen, turn the head unit's Bluetooth off so Wi-Fi gets the
 * 2.4 GHz radio to itself, and turn it back on ~10 s after leaving the app.
 *
 * Why (measured 2026-12-07): the MediaTek combo chip time-shares 2.4 GHz between Wi-Fi and Bluetooth. With the phone
 * connected over BT, ping car -> pocket Wi-Fi averaged 146 ms (max 406); with BT off 4 ms (max 16). Video apps then
 * get ~85 KB/s and drop to low resolution / stall. A 5 GHz access point avoids this entirely.
 *
 * Never turns BT off during a call (AudioManager mode != NORMAL). If the user turns BT back on while the video app is
 * open, we leave it alone until they leave the app. State survives an app restart (pref) so BT is never left off.
 */
final class MovieMode {
    static final String TAG = "EX2Movie";
    static final String PREF_ON = "movie_bt_off";          // feature switch, default on
    private static final String PREF_WE_OFF = "movie_bt_we_off";
    static final String[] VIDEO = {"com.netflix.mediaclient", "com.disney.disneyplus", "com.google.android.youtube"};
    private static final long EVERY = 3_000, RESTORE_AFTER = 10_000;

    private static Handler sH;
    private static long sLastVideo;
    private static boolean sUserOverride;

    private MovieMode() {}

    static synchronized void boot(Context ctx) {
        if (sH != null) return;
        final Context app = ctx.getApplicationContext();
        HandlerThread t = new HandlerThread("ex2-movie");
        t.start();
        sH = new Handler(t.getLooper());
        sH.postDelayed(new Runnable() {
            public void run() {
                try { tick(app); } catch (Throwable e) { Log.w(TAG, "tick", e); }
                sH.postDelayed(this, EVERY);
            }
        }, 20_000);
    }

    private static void tick(Context app) {
        SharedPreferences p = Prefs.of(app);
        boolean weOff = p.getBoolean(PREF_WE_OFF, false);
        boolean video = isVideo(topPackage(app));
        long now = System.currentTimeMillis();

        if (video) {
            sLastVideo = now;
            if (!p.getBoolean(PREF_ON, true) || sUserOverride) return;
            Boolean on = btOn(app);
            if (on == null) return;
            if (weOff && on) {   // user switched BT back on inside the video app: respect it until they leave
                sUserOverride = true;
                p.edit().putBoolean(PREF_WE_OFF, false).apply();
                return;
            }
            if (!weOff && on && !inCall(app)) {
                if (setBt(app, false)) {
                    p.edit().putBoolean(PREF_WE_OFF, true).apply();
                    toast(app, "ปิดบลูทูธระหว่างดูวิดีโอ ให้ Wi‑Fi ลื่นขึ้น · ออกจากแอปแล้วจะเปิดคืนเอง");
                    Log.i(TAG, "BT off for video");
                }
            }
            return;
        }
        sUserOverride = false;
        if (weOff && now - sLastVideo >= RESTORE_AFTER) {
            if (setBt(app, true)) {
                p.edit().putBoolean(PREF_WE_OFF, false).apply();
                toast(app, "เปิดบลูทูธคืนแล้ว");
                Log.i(TAG, "BT restored");
            }
        }
    }

    static boolean isVideo(String pkg) {
        if (pkg == null) return false;
        for (String v : VIDEO) if (v.equals(pkg)) return true;
        return false;
    }

    @SuppressWarnings("deprecation")
    private static String topPackage(Context app) {
        try {
            ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningTaskInfo> l = am.getRunningTasks(1);
            if (l != null && !l.isEmpty() && l.get(0).topActivity != null) return l.get(0).topActivity.getPackageName();
        } catch (Throwable t) { Log.w(TAG, "top", t); }
        return null;
    }

    private static boolean inCall(Context app) {
        try {
            AudioManager a = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            return a.getMode() != AudioManager.MODE_NORMAL;
        } catch (Throwable t) { return true; }   // unsure -> treat as in call (do nothing)
    }

    private static Boolean btOn(Context app) {
        try {
            BluetoothAdapter b = BluetoothAdapter.getDefaultAdapter();
            if (b != null) return b.isEnabled();
        } catch (Throwable ignored) {}
        TermuxRun.Result r = RootAdb.run(app, "service call bluetooth_manager 5; echo FIX_DONE", 10_000);
        String o = r.out == null ? "" : r.out;
        if (o.contains("00000000 00000001")) return true;
        if (o.contains("00000000 00000000")) return false;
        return null;
    }

    /** Framework API first (needs BLUETOOTH_ADMIN), else root through adbd (same call as `service call bluetooth_manager`). */
    private static boolean setBt(Context app, boolean on) {
        try {
            BluetoothAdapter b = BluetoothAdapter.getDefaultAdapter();
            if (b != null && (on ? b.enable() : b.disable())) return true;
        } catch (Throwable t) { Log.i(TAG, "adapter " + (on ? "enable" : "disable") + ": " + t); }
        String cmd = on ? "service call bluetooth_manager 6 s16 com.android.shell"
                        : "service call bluetooth_manager 8 s16 com.android.shell i32 0";
        TermuxRun.Result r = RootAdb.run(app, cmd + "; echo FIX_DONE", 15_000);
        boolean ok = RootAdb.ok(r, "FIX_DONE");
        if (!ok) Log.w(TAG, "root bt " + on + ": " + r);
        return ok;
    }

    private static void toast(final Context app, final String m) {
        new Handler(Looper.getMainLooper()).post(() -> {
            try { Toast.makeText(app, "OAKHEN: " + m, Toast.LENGTH_LONG).show(); } catch (Throwable ignored) {}
        });
    }
}
