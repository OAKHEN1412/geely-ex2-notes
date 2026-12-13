package com.oakhen.ex2dev;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * อ่านการนำทางของ Google Maps จากแจ้งเตือน (เฉพาะ package com.google.android.apps.maps — กรองก่อนแตะ extras)
 * เก็บใน memory เท่านั้น ไม่เขียนดิสก์/ไม่ log เนื้อหา
 * UI: NavFeed.nav() (snapshot immutable) + NavFeed.version() (เพิ่มเมื่อเปลี่ยน)
 */
public class NavFeed extends NotificationListenerService {
    static final String TAG = "EX2Nav";
    static final String MAPS_PKG = "com.google.android.apps.maps";
    static final long STALE_MS = 90000;
    public static final String ACTION_DEBUG_NAV = "com.oakhen.ex2dev.DEBUG_NAV";
    public static final String ACTION_DEBUG_MUSIC = "com.oakhen.ex2dev.DEBUG_MUSIC";

    /** snapshot นำทาง (immutable) */
    public static final class Nav {
        public final boolean active;
        public final String instruction, distance, eta, remaining, remainDist;
        public final Bitmap icon;
        public final long updatedAt;
        Nav(boolean active, String instruction, String distance, String eta, String remaining, String remainDist, Bitmap icon, long updatedAt) {
            this.active = active;
            this.instruction = instruction == null ? "" : instruction;
            this.distance = distance == null ? "" : distance;
            this.eta = eta == null ? "" : eta;
            this.remaining = remaining == null ? "" : remaining;
            this.remainDist = remainDist == null ? "" : remainDist;
            this.icon = icon;
            this.updatedAt = updatedAt;
        }
        static Nav inactive(long now) { return new Nav(false, "", "", "", "", "", null, now); }
    }

    private static final AtomicInteger VER = new AtomicInteger(1);
    private static volatile Nav real = Nav.inactive(0);
    private static volatile Nav debug = null;
    private static volatile String navKey = null;
    private static boolean debugRegistered = false;

    /** snapshot ปัจจุบัน (เรียกจาก main thread ได้) — เก่ากว่า 90 วิ = inactive */
    public static Nav nav() {
        Nav d = debug;
        if (d != null) return d;
        Nav r = real;
        if (r.active && System.currentTimeMillis() - r.updatedAt > STALE_MS) { expire(r); r = real; }
        return r;
    }

    /** เลขที่เพิ่มเมื่อสถานะเปลี่ยน (นำทาง) */
    public static int version() { nav(); return VER.get(); }

    private static synchronized void expire(Nav r) {
        if (real == r) { real = Nav.inactive(System.currentTimeMillis()); navKey = null; VER.incrementAndGet(); }
    }

    private static synchronized void setReal(Nav n) { real = n; VER.incrementAndGet(); }

    // ---------------- listener ----------------
    @Override public void onListenerConnected() {
        try { MediaFeed.attach(getApplicationContext()); } catch (Throwable t) { Log.w(TAG, "media attach", t); }
        try {
            StatusBarNotification[] all = getActiveNotifications();
            if (all != null) for (StatusBarNotification s : all) handle(s);
        } catch (Throwable t) { Log.w(TAG, "initial scan", t); }
    }

    @Override public void onListenerDisconnected() {
        try { if (android.os.Build.VERSION.SDK_INT >= 24) requestRebind(new ComponentName(this, NavFeed.class)); } catch (Throwable ignored) {}
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) { handle(sbn); }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn == null || !MAPS_PKG.equals(sbn.getPackageName())) return;
        String k = navKey;
        if (k != null && k.equals(sbn.getKey())) { navKey = null; setReal(Nav.inactive(System.currentTimeMillis())); }
    }

    private void handle(StatusBarNotification sbn) {
        try {
            if (sbn == null || !MAPS_PKG.equals(sbn.getPackageName())) return;   // กรอง package ก่อนแตะ extras
            Notification n = sbn.getNotification();
            if (n == null || (n.flags & Notification.FLAG_ONGOING_EVENT) == 0) return;
            Bundle ex = n.extras;
            if (ex == null) return;
            NavParse.NavInfo p = NavParse.parse(str(ex, Notification.EXTRA_TITLE), str(ex, Notification.EXTRA_TEXT),
                    str(ex, Notification.EXTRA_SUB_TEXT), str(ex, Notification.EXTRA_BIG_TEXT));
            if (p.isEmpty()) return;
            Nav prev = real;
            Bitmap icon = (prev.active && prev.icon != null && prev.instruction.equals(p.instruction)) ? prev.icon : null;
            if (icon == null) icon = readIcon(n, ex);
            navKey = sbn.getKey();
            setReal(new Nav(true, p.instruction, p.distance, p.eta, p.remaining, p.remainDist, icon, System.currentTimeMillis()));
        } catch (Throwable t) { Log.w(TAG, "handle " + t.getClass().getSimpleName()); }
    }

    private static String str(Bundle b, String k) {
        CharSequence c = b.getCharSequence(k);
        return c == null ? null : c.toString();
    }

    private Bitmap readIcon(Notification n, Bundle ex) {
        try {
            Object o = ex.get(Notification.EXTRA_LARGE_ICON);
            if (o instanceof Bitmap) return shrink((Bitmap) o, 256);
            Icon ic = (o instanceof Icon) ? (Icon) o : n.getLargeIcon();
            if (ic != null) { Bitmap b = fromDrawable(ic.loadDrawable(this), 256); if (b != null) return b; }
            ic = n.getSmallIcon();
            if (ic != null) return fromDrawable(ic.loadDrawable(this), 128);
        } catch (Throwable t) { /* ไม่มีไอคอนก็ไม่เป็นไร */ }
        return null;
    }

    static Bitmap fromDrawable(Drawable d, int max) {
        if (d == null) return null;
        int w = d.getIntrinsicWidth(), h = d.getIntrinsicHeight();
        if (w <= 0 || h <= 0) { w = max; h = max; }
        float s = Math.min(1f, (float) max / Math.max(w, h));
        w = Math.max(1, Math.round(w * s)); h = Math.max(1, Math.round(h * s));
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, w, h);
        d.draw(c);
        return b;
    }

    static Bitmap shrink(Bitmap b, int max) {
        if (b == null) return null;
        int m = Math.max(b.getWidth(), b.getHeight());
        if (m <= max) return b;
        float s = (float) max / m;
        return Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)), Math.max(1, Math.round(b.getHeight() * s)), true);
    }

    // ---------------- สิทธิ์ listener อัตโนมัติ ----------------
    /** ต่อท้าย component ของเราใน enabled_notification_listeners (ไม่ทับ/ไม่ซ้ำ) · คืน true ถ้ามีอยู่แล้วหรือใส่สำเร็จ */
    public static boolean ensureEnabled(final Context ctx) {
        final String flat = new ComponentName(ctx, NavFeed.class).flattenToString();
        try {
            String cur = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            if (cur != null && !cur.isEmpty() && !"null".equals(cur)) {
                for (String s : cur.split(":")) if (s.equals(flat)) return true;
                cur = cur + ":" + flat;
            } else cur = flat;
            if (Settings.Secure.putString(ctx.getContentResolver(), "enabled_notification_listeners", cur)) return true;
        } catch (Throwable t) { Log.w(TAG, "ensureEnabled settings: " + t.getClass().getSimpleName()); }
        new Thread(new Runnable() {
            public void run() {
                try { Runtime.getRuntime().exec(new String[]{"cmd", "notification", "allow_listener", flat}).waitFor(); }
                catch (Throwable t) { Log.w(TAG, "allow_listener fallback failed"); }
            }
        }, "nav-allow").start();
        return false;
    }

    // ---------------- debug feed (emulator) ----------------
    /** ลงทะเบียน receiver จำลอง nav/เพลง — ใช้ได้เฉพาะ development_settings_enabled=1 · ผู้ส่งต้องมี DUMP (shell มี) */
    public static synchronized void registerDebug(Context ctx) {
        if (debugRegistered) return;
        final Context app = ctx.getApplicationContext();
        IntentFilter f = new IntentFilter();
        f.addAction(ACTION_DEBUG_NAV);
        f.addAction(ACTION_DEBUG_MUSIC);
        try {
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    try {
                        if (Settings.Global.getInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 1) return;
                        if (ACTION_DEBUG_NAV.equals(i.getAction())) debugNav(i);
                        else if (ACTION_DEBUG_MUSIC.equals(i.getAction())) MediaFeed.debugMusic(i);
                    } catch (Throwable t) { Log.w(TAG, "debug recv"); }
                }
            }, f, "android.permission.DUMP", null);
            debugRegistered = true;
        } catch (Throwable t) { Log.w(TAG, "registerDebug failed"); }
    }

    private static synchronized void debugNav(Intent i) {
        if (i.getBooleanExtra("clear", false)) { debug = null; VER.incrementAndGet(); return; }
        debug = new Nav(true, i.getStringExtra("instruction"), i.getStringExtra("distance"), i.getStringExtra("eta"),
                i.getStringExtra("remaining"), i.getStringExtra("remainDist"), null, System.currentTimeMillis());
        VER.incrementAndGet();
    }
}
