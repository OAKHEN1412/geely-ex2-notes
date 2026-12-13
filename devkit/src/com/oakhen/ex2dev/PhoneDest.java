package com.oakhen.ex2dev;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * ปลายทางที่ส่งมาจากมือถือ (Telegram / POST /api/nav) → นำทางบนจอรถ
 *  - แปลงข้อความด้วย {@link MapLinkParse} (+ {@link MapLinkResolve} ตามลิงก์สั้น) → เรียก {@link VoiceCmd#navTo} บนเธรด main
 *  - จอรถดับ/รถหลับ → จำปลายทางไว้ใน pref แล้วเปิดตอนจอติดครั้งถัดไป ถ้าไม่เกิน 2 ชั่วโมง (รับ ACTION_SCREEN_ON)
 *  - ไม่ต้องรอเกียร์ P (ตั้งปลายทางไม่ต้องแตะจอ) · ไม่มีหน้าต่างบังจอ — เกาะลอย (LiveIsland) ไม่มี API ให้ดันข้อความ จึงแจ้งผลทางแชท/เว็บเท่านั้น
 *  - handle*() บล็อกได้ถึง ~20 วิ (ตาม redirect) → ห้ามเรียกบนเธรด main / เธรด VHAL
 */
final class PhoneDest {
    static final String TAG = "EX2PhoneDest";
    static final String K_PENDING = "phone_dest_pending";
    static final long PENDING_MAX_MS = 2 * 3600 * 1000L;
    static final long SCREEN_SETTLE_MS = 4000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean sArmed;

    private PhoneDest() {}

    /** ผลลัพธ์ให้ผู้เรียกแสดง: ok=ได้ปลายทาง (นำทางแล้ว/รอจอติด) · state: "navigating" | "pending" | "error" */
    static final class Result {
        final boolean ok; final String state, name, text;
        Result(boolean ok, String state, String name, String text) { this.ok = ok; this.state = state; this.name = name; this.text = text; }
    }

    /** ข้อความที่ผู้ใช้ส่งมา · null = ไม่ใช่ข้อความนำทาง */
    static Result handleText(Context ctx, String text) {
        MapLinkParse.Outcome o = MapLinkParse.interpret(text, new MapLinkResolve());
        if (o == null) return null;
        if (o.dest == null) return new Result(false, "error", "", "⚠️ " + o.error);
        return go(ctx.getApplicationContext(), o.dest);
    }

    /** หมุดจาก Telegram (location/venue) */
    static Result handlePin(Context ctx, double lat, double lng, String name) {
        MapLinkParse.Dest d = MapLinkParse.fromPin(lat, lng, name);
        if (d == null) return new Result(false, "error", "", "⚠️ พิกัดไม่ถูกต้อง");
        return go(ctx.getApplicationContext(), d);
    }

    static boolean screenOn(Context app) {
        try { return ((PowerManager) app.getSystemService(Context.POWER_SERVICE)).isInteractive(); } catch (Throwable t) { return true; }
    }

    private static Result go(Context app, MapLinkParse.Dest d) {
        arm(app);
        String label = d.label();
        if (!screenOn(app)) {
            try {
                Prefs.of(app).edit().putString(K_PENDING, new JSONObject()
                        .put("t", d.navTarget()).put("n", label).put("at", System.currentTimeMillis()).toString()).apply();
            } catch (Throwable t) { return new Result(false, "error", label, "⚠️ จำปลายทางไม่ได้"); }
            Log.i(TAG, "จอรถดับ → จำปลายทางไว้");
            return new Result(true, "pending", label, "🧭 รับปลายทาง “" + label + "” แล้ว — จะนำทางเมื่อเปิดจอรถ (ภายใน 2 ชม.)");
        }
        String r = navOnMain(app, d.navTarget());
        boolean ok = r != null && r.startsWith("✓");
        Log.i(TAG, "นำทางจากมือถือ → " + ok);
        return ok ? new Result(true, "navigating", label, "🧭 นำทางไป " + label + " แล้ว")
                : new Result(false, "error", label, "⚠️ เปิด Google Maps นำทางไม่ได้");
    }

    /** VoiceCmd.navTo บนเธรด main แล้วรอผล (≤ 4 วิ) */
    private static String navOnMain(final Context app, final String target) {
        if (Looper.myLooper() == Looper.getMainLooper()) return VoiceCmd.navTo(app, target);
        final String[] res = new String[1];
        final CountDownLatch l = new CountDownLatch(1);
        MAIN.post(() -> { try { res[0] = VoiceCmd.navTo(app, target); } catch (Throwable t) { Log.w(TAG, "navTo", t); } finally { l.countDown(); } });
        try { l.await(4, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return res[0];
    }

    // ---------------- ปลายทางที่ค้างไว้ ----------------

    /** ลงทะเบียนรับจอติด (ครั้งเดียว) + ล้างของหมดอายุ · เรียกซ้ำได้ */
    static synchronized void arm(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        expire(app);
        if (sArmed) return;
        sArmed = true;
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) { onScreenOn(app); }
            }, new IntentFilter(Intent.ACTION_SCREEN_ON));
        } catch (Throwable t) { sArmed = false; Log.w(TAG, "arm", t); }
    }

    private static void expire(Context app) {
        JSONObject p = pending(app);
        if (p == null) { if (Prefs.of(app).contains(K_PENDING)) Prefs.of(app).edit().remove(K_PENDING).apply(); return; }
        if (System.currentTimeMillis() - p.optLong("at") > PENDING_MAX_MS) Prefs.of(app).edit().remove(K_PENDING).apply();
    }

    private static JSONObject pending(Context app) {
        String s = Prefs.of(app).getString(K_PENDING, null);
        if (s == null) return null;
        try { return new JSONObject(s); } catch (Throwable t) { return null; }
    }

    private static void onScreenOn(final Context app) {
        if (pending(app) == null) return;
        new Thread(() -> {
            try { Thread.sleep(SCREEN_SETTLE_MS); } catch (InterruptedException ignored) {}   // รอระบบ/Maps พร้อมหลังจอติด
            fire(app);
        }, "ex2-phonedest").start();
    }

    /** เปิดปลายทางที่ค้าง (ถ้ายังไม่หมดอายุและจอติดอยู่) แล้วบอกในแชท */
    static void fire(Context app) {
        JSONObject p;
        synchronized (PhoneDest.class) {
            p = pending(app);
            if (p == null || !screenOn(app)) return;
            Prefs.of(app).edit().remove(K_PENDING).apply();   // ลบก่อนทำ → ไม่ยิงซ้ำ
        }
        if (System.currentTimeMillis() - p.optLong("at") > PENDING_MAX_MS) { Log.i(TAG, "ปลายทางที่ค้างหมดอายุ"); return; }
        String r = navOnMain(app, p.optString("t"));
        boolean ok = r != null && r.startsWith("✓");
        Log.i(TAG, "นำทางปลายทางที่ค้าง → " + ok);
        if (Notify.paired(app))
            Notify.sendNow(app, ok ? "🧭 นำทางไป " + p.optString("n") + " แล้ว (เปิดจอรถแล้ว)" : "⚠️ เปิดจอรถแล้วแต่เปิด Google Maps นำทางไป " + p.optString("n") + " ไม่ได้");
    }
}
