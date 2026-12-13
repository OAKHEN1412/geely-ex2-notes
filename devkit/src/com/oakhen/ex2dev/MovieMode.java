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
    static final String PREF_PROFILE = "movie_profile";            // movie profile (MovieProfile.KNOBS) switch, default on
    private static final String PREF_PROFILE_ACTIVE = "movie_profile_active";
    static final String PREF_CAM_PAUSE = "movie_cam_pause";        // pause the dashcam while parked + video, default on
    private static final String PREF_CAM_PAUSED = "movie_cam_paused", PREF_CAM_REC = "movie_cam_rec", PREF_CAM_FPS = "movie_cam_fps";
    static final String[] VIDEO = MovieProfile.VIDEO;
    private static final long EVERY = 3_000, RESTORE_AFTER = 10_000;

    private static Handler sH;
    private static long sLastVideo;
    private static boolean sUserOverride;
    private static MovieProfile.Fsm sFsm;
    private static boolean sExitPending;
    private static volatile boolean sCamHold;   // true = MovieMode หยุด dashcam ไว้ (ในหน่วยความจำ ไม่ใช้ pref) → carcam-auto ห้ามเปิดซ้ำ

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
        // ไม่มีอะไรต้องทำ: ไม่ได้ปิด BT/หยุดกล้อง/ใช้โปรไฟล์ค้างอยู่ และ (จอดับ หรือ ทั้งสองฟีเจอร์ปิด) → ข้ามการอ่าน task (binder) ทุก 3 วิ
        if (!weOff && !sCamHold && !sExitPending && !p.getBoolean(PREF_PROFILE_ACTIVE, false) && !p.getBoolean(PREF_CAM_PAUSED, false)
                && (!screenOn(app) || (!p.getBoolean(PREF_ON, true) && !p.getBoolean(PREF_PROFILE, true)))) { sUserOverride = false; return; }
        boolean video = videoOnScreen(app);
        try { profileTick(app, p, video); } catch (Throwable e) { Log.w(TAG, "profile", e); }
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

    private static boolean screenOn(Context app) {
        try { return ((android.os.PowerManager) app.getSystemService(Context.POWER_SERVICE)).isInteractive(); } catch (Throwable t) { return true; }
    }

    static boolean camHold() { return sCamHold; }

    static boolean isVideo(String pkg) { return MovieProfile.isVideo(pkg); }

    /** Movie profile: apply MovieProfile.KNOBS on entering a video app, restore on leaving; dashcam pause while parked. */
    private static void profileTick(Context app, SharedPreferences p, boolean video) {
        if (sFsm == null) sFsm = new MovieProfile.Fsm(p.getBoolean(PREF_PROFILE_ACTIVE, false));
        boolean on = p.getBoolean(PREF_PROFILE, true);
        Integer g = ReverseWatch.readGear(app);
        boolean parked = g != null && g == 4;   // unknown gear = not parked (never pause the camera on a guess)
        MovieProfile.Action a = sFsm.tick(video && on, parked, System.currentTimeMillis());
        if (!(video && on && parked)) sCamHold = false;   // ไม่จอด/ไม่ใช่วิดีโอ → ปล่อย (กัน hold ค้าง)
        if (a != MovieProfile.Action.NONE) Log.i(TAG, "profile " + a + " parked=" + parked);
        switch (a) {
            case ENTER:
                if (MovieProfile.KNOBS.length > 0) {
                    TermuxRun.Result r = RootAdb.run(app, MovieProfile.enterScript(MovieProfile.KNOBS) + "; echo FIX_DONE", 20_000);
                    Log.i(TAG, "profile enter: " + r);
                }
                if (parked && p.getBoolean(PREF_CAM_PAUSE, true) && CarCam.running()) {
                    p.edit().putBoolean(PREF_CAM_PAUSED, true).putBoolean(PREF_CAM_REC, CarCam.recording())
                            .putInt(PREF_CAM_FPS, CarCam.fps()).apply();
                    sCamHold = true;
                    CarCam.stop();
                    Log.i(TAG, "dashcam paused for video");
                }
                break;
            case EXIT:
                exitProfile(app);
                resumeCam(app, p);
                break;
            case CAM_RESUME:
                resumeCam(app, p);
                break;
            default:
                if (sExitPending && !sFsm.active()) exitProfile(app);
        }
        boolean act = sFsm.active();
        if (act != p.getBoolean(PREF_PROFILE_ACTIVE, false)) p.edit().putBoolean(PREF_PROFILE_ACTIVE, act).apply();
    }

    /** Restores from the state file only (independent of the current table); retried on later ticks if it fails. */
    private static void exitProfile(Context app) {
        TermuxRun.Result r = RootAdb.run(app, MovieProfile.exitScript() + "; echo FIX_DONE", 20_000);
        boolean ok = RootAdb.ok(r, "MOVIE_OFF") || RootAdb.ok(r, "MOVIE_NOSTATE");
        sExitPending = !ok;
        Log.i(TAG, "profile exit ok=" + ok + ": " + r);
    }

    private static void resumeCam(Context app, SharedPreferences p) {
        sCamHold = false;
        if (!p.getBoolean(PREF_CAM_PAUSED, false)) return;
        p.edit().putBoolean(PREF_CAM_PAUSED, false).apply();
        if (CarCam.running()) return;
        String e = CarCam.start(app, p.getBoolean(PREF_CAM_REC, false), p.getInt(PREF_CAM_FPS, 5));
        Log.i(TAG, "dashcam resumed: " + e);
    }

    /** Any visible task is a video app (split screen YouTube|Maps counts); tasks() empty = unreadable -> old top-task check. */
    private static boolean videoOnScreen(Context app) {
        try {
            List<SplitScreen.TaskRec> ts = SplitScreen.tasks();
            if (!ts.isEmpty()) {
                List<String> vis = new java.util.ArrayList<String>();
                for (SplitScreen.TaskRec t : ts) if (t.visible) vis.add(t.pkg);
                return MovieProfile.anyVideo(vis);
            }
        } catch (Throwable t) { Log.w(TAG, "tasks", t); }
        return isVideo(topPackage(app));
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
