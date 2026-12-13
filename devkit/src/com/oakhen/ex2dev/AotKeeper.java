package com.oakhen.ex2dev;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * AotKeeper: the head unit has JIT off (dalvik.vm.usejit=false), so an app left at speed-profile / run-from-apk after an
 * install or update runs interpreted and is very slow. After a package is added/replaced (and at most once a day as a
 * sweep) this compiles AOT, ONE package at a time, via /data/local/tmp/aot_keep.sh (devkit/data/root, pushed by
 * tools/deploy_car.sh) which runs as root through RootAdb. Only while parked in P.
 *
 * Idle costs nothing: no root / Termux call unless something is dirty or the daily sweep is due ({@link #decide}).
 * A compile takes up to ~4 min (8 on failure) so `next` is started detached (setsid nohup) and we poll `last` every 60 s.
 * Missing script -> give up until the process restarts (like RootFix.sCodecGiveUp).
 */
final class AotKeeper {
    static final String TAG = "EX2Aot";
    static final String KEY_ENABLED = "aot_keep";            // pref (default true)
    private static final String KEY_DIRTY_AT = "aot_dirty_at";       // ms of the last PACKAGE_ADDED/REPLACED, 0 = clean
    private static final String KEY_LAST_SWEEP = "aot_last_sweep";   // ms of the last AOT_NONE (everything compiled)
    static final String SCRIPT = "/data/local/tmp/aot_keep.sh";

    static final long FIRST_MS = 5 * 60_000;       // first tick after boot
    static final long DISABLED_MS = 15 * 60_000;   // switch off: look at the switch again later
    static final long IDLE_MS = 30 * 60_000;       // nothing to do
    static final long WAIT_MS = 2 * 60_000;        // not parked in P / gear unreadable / adbd not listening
    static final long POLL_MS = 60_000;            // while a compile runs
    static final long DIRTY_DEBOUNCE_MS = 2 * 60_000;   // after a package broadcast
    static final long SWEEP_EVERY_MS = 24L * 60 * 60_000;
    static final long NO_RESULT_MS = 3 * 60_000;   // launched, no lock and no new result -> script exited silently (e.g. system dex2oat busy)
    static final long RETRY_MS = 5 * 60_000;
    static final int GEAR_P = 4;
    static final long GEAR_WATCH_MS = 2_000;       // while a compile runs: look at the gear this often
    static final long ABORT_UNREADABLE_MS = 10_000;   // gear unreadable for longer than this while compiling -> stop

    /**
     * While a compile we started is running: stop it when the car leaves P, or when the gear has been unreadable for
     * more than ABORT_UNREADABLE_MS (unreadableSinceMs = when we first failed to read it, 0 = readable now).
     */
    static boolean shouldAbort(Integer gear, long unreadableSinceMs, long nowMs) {
        if (gear != null) return gear != GEAR_P;
        return unreadableSinceMs > 0 && nowMs - unreadableSinceMs > ABORT_UNREADABLE_MS;
    }

    /** decide() result meaning "start a compile now"; every other value is the delay in ms until the next check. */
    static final long RUN = 0;

    /** parseResult() kinds */
    static final int R_PENDING = 0, R_BUSY = 1, R_DONE = 2, R_FAIL = 3, R_NONE = 4, R_MISSING = 5;

    private static Handler sH;
    private static Runnable sTick;
    private static volatile String sLast = "ยังไม่ได้ตรวจ";
    private static boolean sGaveUp;
    private static long sLaunchMs;   // 0 = no compile started by us that we are still waiting for

    private AotKeeper() {}

    /** Short Thai status for the settings page. */
    static String status() { return sLast; }

    /**
     * Pure decision, no I/O. Returns {@link #RUN} or the delay in ms before looking again.
     * gear: null = unreadable. Order matters: switch, then idle (must not touch gear/root), then P/adbd, then run.
     */
    static long decide(boolean dirty, long nowMs, long lastSweepMs, Integer gear, boolean adbd, boolean enabled) {
        if (!enabled) return DISABLED_MS;
        if (!due(dirty, nowMs, lastSweepMs)) return IDLE_MS;
        if (gear == null || gear != GEAR_P || !adbd) return WAIT_MS;
        return RUN;
    }

    /** Something to compile: a package changed, or the last full sweep is >= 24 h old (or the clock went backwards). */
    static boolean due(boolean dirty, long nowMs, long lastSweepMs) {
        return dirty || lastSweepMs > nowMs || nowMs - lastSweepMs >= SWEEP_EVERY_MS;
    }

    /**
     * Reads the output of `aot_keep.sh last` (+ AOT_END). Log lines look like `epoch|date|AOT_DONE pkg speed 12s`.
     * A result only counts when it was written at/after launchMs (the log still holds the previous run's last line).
     */
    static int parseResult(String out, long launchMs) {
        if (out == null) return R_PENDING;
        if (out.contains("AOT_MISSING")) return R_MISSING;
        int kind = R_PENDING;
        boolean busy = false;
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.equals("AOT_BUSY")) { busy = true; continue; }
            int a = line.indexOf('|');
            int b = a < 0 ? -1 : line.indexOf('|', a + 1);
            if (a <= 0 || b < 0) continue;
            long ts;
            try { ts = Long.parseLong(line.substring(0, a)); } catch (NumberFormatException e) { continue; }
            String tail = line.substring(b + 1);
            kind = R_PENDING;
            if ((ts + 1) * 1000 <= launchMs) continue;   // older than our launch (seconds floor)
            if (tail.startsWith("AOT_DONE")) kind = R_DONE;
            else if (tail.startsWith("AOT_FAIL")) kind = R_FAIL;
            else if (tail.startsWith("AOT_NONE")) kind = R_NONE;
        }
        return busy ? R_BUSY : kind;
    }

    static synchronized void boot(Context ctx) {
        if (sH != null) return;
        final Context app = ctx.getApplicationContext();
        HandlerThread t = new HandlerThread("ex2-aot");
        t.start();
        sH = new Handler(t.getLooper());
        sTick = new Runnable() {
            public void run() {
                long next;
                try { next = tick(app); } catch (Throwable e) { Log.w(TAG, "tick", e); next = RETRY_MS; }
                if (next > 0) sH.postDelayed(this, next);
            }
        };
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_PACKAGE_ADDED);
            f.addAction(Intent.ACTION_PACKAGE_REPLACED);
            f.addDataScheme("package");
            app.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    try {
                        String pkg = i.getData() == null ? "?" : i.getData().getSchemeSpecificPart();
                        Prefs.of(app).edit().putLong(KEY_DIRTY_AT, System.currentTimeMillis()).apply();
                        Log.i(TAG, "package " + i.getAction() + " " + pkg + " -> dirty");
                        sH.post(new Runnable() { public void run() { onDirty(); } });
                    } catch (Throwable e) { Log.w(TAG, "receiver", e); }
                }
            }, f, null, sH);
        } catch (Throwable e) { Log.w(TAG, "register", e); }
        sH.postDelayed(sTick, FIRST_MS);
    }

    /** On the handler thread: look again soon (debounced) unless a compile is already running / we gave up. */
    private static void onDirty() {
        if (sGaveUp || sLaunchMs != 0) return;
        sH.removeCallbacks(sTick);
        sH.postDelayed(sTick, DIRTY_DEBOUNCE_MS);
    }

    /** One check; returns the delay until the next one (<= 0: stop). */
    private static long tick(Context app) {
        if (sGaveUp) return -1;
        SharedPreferences p = Prefs.of(app);
        long now = System.currentTimeMillis();

        if (sLaunchMs != 0) {   // a compile we started: look at its result
            if (!adbdListening()) {
                if (now - sLaunchMs > 15 * 60_000) sLaunchMs = 0;
                return POLL_MS;
            }
            TermuxRun.Result r = RootAdb.run(app, "if [ -f " + SCRIPT + " ]; then sh " + SCRIPT + " last; else echo AOT_MISSING; fi; echo AOT_END", 20_000);
            if (!RootAdb.ok(r, "AOT_END")) {
                Log.w(TAG, "last: " + r);
                if (now - sLaunchMs > 15 * 60_000) sLaunchMs = 0;
                return POLL_MS;
            }
            String out = r.out == null ? "" : r.out;
            int k = parseResult(out, sLaunchMs);
            String line = lastLine(out);
            if (k == R_MISSING) return giveUp();
            if (k == R_BUSY) { sLast = "กำลังคอมไพล์ AOT"; return POLL_MS; }
            if (k == R_PENDING) {
                if (now - sLaunchMs < NO_RESULT_MS) return POLL_MS;
                Log.i(TAG, "no result after launch (system dex2oat busy?), retry later");
                sLaunchMs = 0;
                sLast = "รอระบบคอมไพล์อื่นจบ";
                return RETRY_MS;
            }
            long launched = sLaunchMs;
            sLaunchMs = 0;
            Log.i(TAG, "result: " + line);
            if (k == R_NONE) {
                SharedPreferences.Editor e = p.edit().putLong(KEY_LAST_SWEEP, now);
                if (p.getLong(KEY_DIRTY_AT, 0) <= launched) e.putLong(KEY_DIRTY_AT, 0);   // keep it if a package arrived meanwhile
                e.apply();
                sLast = "AOT ครบทุกแอปแล้ว";
                return IDLE_MS;
            }
            sLast = (k == R_DONE ? "คอมไพล์เสร็จ: " : "คอมไพล์ไม่สำเร็จ: ") + line.substring(line.lastIndexOf('|') + 1);
            // fall through: still parked in P -> next package
        }

        boolean enabled = p.getBoolean(KEY_ENABLED, true);
        boolean dirty = p.getLong(KEY_DIRTY_AT, 0) > 0;
        long lastSweep = p.getLong(KEY_LAST_SWEEP, 0);
        Integer gear = null;
        boolean adbd = false;
        if (enabled && due(dirty, now, lastSweep)) {   // only look at gear / adbd when there is something to do
            gear = ReverseWatch.readGear(app);
            adbd = adbdListening();
        }
        long d = decide(dirty, now, lastSweep, gear, adbd, enabled);
        if (d != RUN) {
            if (!enabled) sLast = "ปิดอยู่";
            else if (d == IDLE_MS) { if (sLast.startsWith("ยังไม่ได้ตรวจ")) sLast = "ไม่มีแอปให้คอมไพล์"; }
            else sLast = "รอจอดเกียร์ P" + (adbd ? "" : " / ปุ่ม ADB");
            return d;
        }

        TermuxRun.Result r = RootAdb.run(app, "if [ -f " + SCRIPT + " ]; then setsid nohup sh " + SCRIPT
                + " next </dev/null >/dev/null 2>&1 & echo AOT_LAUNCHED; else echo AOT_MISSING; fi; echo AOT_END", 20_000);
        if (!RootAdb.ok(r, "AOT_END")) { Log.w(TAG, "launch: " + r); sLast = "เริ่มคอมไพล์ไม่ได้"; return RETRY_MS; }
        if (r.out.contains("AOT_MISSING")) return giveUp();
        sLaunchMs = System.currentTimeMillis();
        sLast = "เริ่มคอมไพล์ AOT";
        Log.i(TAG, "launched next");
        startGearWatch(app);
        return POLL_MS;
    }

    /** Handler thread: every GEAR_WATCH_MS while sLaunchMs != 0, abort the compile as soon as shouldAbort(). */
    private static void startGearWatch(final Context app) {
        final long launch = sLaunchMs;
        sH.postDelayed(new Runnable() {
            long unreadableSince = 0;
            public void run() {
                try {
                    if (sLaunchMs != launch) return;   // finished / replaced by a newer launch
                    Integer g = ReverseWatch.readGear(app);
                    long now = System.currentTimeMillis();
                    if (g == null) { if (unreadableSince == 0) unreadableSince = now; } else unreadableSince = 0;
                    if (shouldAbort(g, unreadableSince, now)) {
                        TermuxRun.Result r = RootAdb.run(app, "if [ -f " + SCRIPT + " ]; then sh " + SCRIPT + " abort; fi; echo AOT_END", 20_000);
                        Log.i(TAG, "gear " + g + " while compiling -> abort: " + r);
                        sLaunchMs = 0;
                        sLast = g == null ? "หยุดคอมไพล์ (อ่านเกียร์ไม่ได้)" : "หยุดคอมไพล์ (ออกจากเกียร์ P)";
                        return;
                    }
                } catch (Throwable e) { Log.w(TAG, "gear watch", e); }
                if (sLaunchMs == launch) sH.postDelayed(this, GEAR_WATCH_MS);
            }
        }, GEAR_WATCH_MS);
    }

    private static long giveUp() {
        sGaveUp = true;
        sLaunchMs = 0;
        sLast = "ไม่มี " + SCRIPT + " (ต้องลงจากคอมก่อน)";
        Log.w(TAG, "script missing: giving up until restart");
        return -1;
    }

    private static String lastLine(String out) {
        String best = "";
        for (String l : out.split("\n")) if (l.indexOf('|') > 0 && l.contains("AOT_")) best = l.trim();
        return best;
    }

    private static boolean adbdListening() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", 5555), 800);
            return true;
        } catch (Throwable t) { return false; }
    }
}
