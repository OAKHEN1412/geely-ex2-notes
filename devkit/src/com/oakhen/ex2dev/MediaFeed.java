package com.oakhen.ex2dev;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * เพลงที่กำลังเล่น (MediaSession) แบบ event — ไม่ poll · เก็บใน memory เท่านั้น
 * ต้องได้สิทธิ์ notification listener ของ NavFeed (ไม่ได้ = hasSession=false)
 */
public final class MediaFeed {
    private MediaFeed() {}
    static final String TAG = "EX2Media";

    /** snapshot เพลง (immutable) · ตำแหน่งปัจจุบันเรียก positionMs() (คำนวณจาก position + elapsed*speed) */
    public static final class Music {
        public final boolean hasSession, playing;
        public final String title, artist, packageName;
        public final Bitmap art;
        public final long durationMs;
        final long basePos, baseTime;   // baseTime = SystemClock.elapsedRealtime()
        final float speed;
        Music(boolean has, String title, String artist, Bitmap art, long basePos, long baseTime, float speed, long dur, boolean playing, String pkg) {
            this.hasSession = has;
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.art = art; this.basePos = basePos; this.baseTime = baseTime; this.speed = speed;
            this.durationMs = dur; this.playing = playing;
            this.packageName = pkg == null ? "" : pkg;
        }
        public long positionMs() {
            long p = basePos;
            if (playing) p += (long) ((SystemClock.elapsedRealtime() - baseTime) * speed);
            if (durationMs > 0 && p > durationMs) p = durationMs;
            return p < 0 ? 0 : p;
        }
    }

    private static final Music NONE = new Music(false, "", "", null, 0, 0, 1f, 0, false, "");
    private static final AtomicInteger VER = new AtomicInteger(1);
    private static volatile Music cur = NONE;
    private static volatile Music debug = null;
    private static volatile MediaController chosen = null;
    private static Context app;
    private static boolean attached = false;
    private static final List<MediaController> ctrls = new ArrayList<MediaController>();
    private static final List<MediaController.Callback> cbs = new ArrayList<MediaController.Callback>();
    private static Bitmap lastArtSrc, lastArt;

    public static Music music(Context ctx) {
        Music d = debug;
        if (d != null) return d;
        attach(ctx);
        return cur;
    }

    public static int version() { return VER.get(); }

    /** ผูก listener (ครั้งเดียว · เรียกซ้ำได้) — SecurityException = ยังไม่ได้สิทธิ์ ลองใหม่รอบหน้า */
    public static synchronized void attach(Context ctx) {
        if (attached) return;
        try {
            app = ctx.getApplicationContext();
            final MediaSessionManager msm = (MediaSessionManager) app.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return;
            final ComponentName cn = new ComponentName(app, NavFeed.class);
            final Handler h = new Handler(Looper.getMainLooper());
            msm.addOnActiveSessionsChangedListener(new MediaSessionManager.OnActiveSessionsChangedListener() {
                public void onActiveSessionsChanged(List<MediaController> list) { rebuild(list); }
            }, cn, h);
            attached = true;
            rebuild(msm.getActiveSessions(cn));
        } catch (SecurityException e) {
            attached = false;
        } catch (Throwable t) {
            attached = false; Log.w(TAG, "attach " + t.getClass().getSimpleName());
        }
    }

    private static synchronized void rebuild(List<MediaController> list) {
        for (int i = 0; i < ctrls.size(); i++) { try { ctrls.get(i).unregisterCallback(cbs.get(i)); } catch (Throwable ignored) {} }
        ctrls.clear(); cbs.clear();
        if (list != null) {
            Handler h = new Handler(Looper.getMainLooper());
            for (MediaController c : list) {
                MediaController.Callback cb = new MediaController.Callback() {
                    @Override public void onPlaybackStateChanged(PlaybackState s) { refresh(); }
                    @Override public void onMetadataChanged(MediaMetadata m) { refresh(); }
                    @Override public void onSessionDestroyed() { refresh(); }
                };
                try { c.registerCallback(cb, h); ctrls.add(c); cbs.add(cb); } catch (Throwable ignored) {}
            }
        }
        refresh();
    }

    private static synchronized void refresh() {
        MediaController pick = null;
        for (MediaController c : ctrls) {
            PlaybackState s = c.getPlaybackState();
            if (s != null && s.getState() == PlaybackState.STATE_PLAYING) { pick = c; break; }
        }
        if (pick == null) for (MediaController c : ctrls) { if (c.getMetadata() != null) { pick = c; break; } }
        chosen = pick;
        Music m = NONE;
        if (pick != null) {
            try {
                MediaMetadata md = pick.getMetadata();
                PlaybackState s = pick.getPlaybackState();
                String title = md == null ? null : text(md, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                String artist = md == null ? null : text(md, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
                long dur = md == null ? 0 : md.getLong(MediaMetadata.METADATA_KEY_DURATION);
                Bitmap art = null;
                if (md != null) {
                    Bitmap src = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                    if (src == null) src = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    if (src == null) src = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
                    if (src != null) {
                        if (src != lastArtSrc) { lastArtSrc = src; lastArt = NavFeed.shrink(src, 512); }
                        art = lastArt;
                    }
                }
                boolean playing = s != null && s.getState() == PlaybackState.STATE_PLAYING;
                long pos = s == null ? 0 : s.getPosition();
                long at = s == null ? SystemClock.elapsedRealtime() : s.getLastPositionUpdateTime();
                if (at <= 0) at = SystemClock.elapsedRealtime();
                float sp = s == null ? 1f : s.getPlaybackSpeed();
                m = new Music(true, title, artist, art, pos, at, sp == 0 ? 1f : sp, dur, playing, pick.getPackageName());
            } catch (Throwable t) { m = NONE; }
        }
        cur = m;
        VER.incrementAndGet();
    }

    private static String text(MediaMetadata md, String... keys) {
        for (String k : keys) { CharSequence c = md.getText(k); if (c != null && c.length() > 0) return c.toString(); }
        return null;
    }

    // ---------------- คำสั่ง ----------------
    public static void playPause(Context ctx) {
        Music d = debug;
        if (d != null) { setDebug(d.title, d.artist, !d.playing, d.positionMs(), d.durationMs); return; }
        try {
            MediaController c = chosen; if (c == null) return;
            PlaybackState s = c.getPlaybackState();
            if (s != null && s.getState() == PlaybackState.STATE_PLAYING) c.getTransportControls().pause();
            else c.getTransportControls().play();
        } catch (Throwable t) { Log.w(TAG, "playPause"); }
    }
    /**
     * ปุ่มพวงมาลัย: ข้ามคลิปของ session ที่กำลังเล่น (PLAYING) และไม่ใช่เพลงบลูทูธของรถ (SwcMediaPolicy.eligible)
     * ใช้ตัวเดียวกับการ์ดเพลง (ctrls จาก MediaSessionManager) · true = สั่งแล้ว · false = ไม่มีอะไรเล่น/ยังไม่ได้สิทธิ์
     */
    public static synchronized boolean skipActive(Context ctx, boolean next) {
        if (debug != null) return false;
        attach(ctx);
        for (MediaController c : ctrls) {
            try {
                PlaybackState s = c.getPlaybackState();
                if (s == null || !SwcMediaPolicy.eligible(s.getState(), c.getPackageName())) continue;
                if (next) c.getTransportControls().skipToNext(); else c.getTransportControls().skipToPrevious();
                return true;
            } catch (Throwable t) { Log.w(TAG, "skipActive " + t.getClass().getSimpleName()); }
        }
        return false;
    }
    public static void next(Context ctx) { if (debug != null) return; try { MediaController c = chosen; if (c != null) c.getTransportControls().skipToNext(); } catch (Throwable t) { Log.w(TAG, "next"); } }
    public static void prev(Context ctx) { if (debug != null) return; try { MediaController c = chosen; if (c != null) c.getTransportControls().skipToPrevious(); } catch (Throwable t) { Log.w(TAG, "prev"); } }
    public static void seekTo(Context ctx, long ms) {
        Music d = debug;
        if (d != null) { setDebug(d.title, d.artist, d.playing, ms, d.durationMs); return; }
        try { MediaController c = chosen; if (c != null) c.getTransportControls().seekTo(ms); } catch (Throwable t) { Log.w(TAG, "seek"); }
    }
    public static void openPlayer(Context ctx) {
        if (debug != null) return;
        try {
            MediaController c = chosen; if (c == null) return;
            PendingIntent pi = c.getSessionActivity();
            if (pi != null) { pi.send(); return; }
            Intent li = ctx.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            if (li != null) { li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); ctx.startActivity(li); }
        } catch (Throwable t) { Log.w(TAG, "openPlayer"); }
    }

    // ---------------- debug ----------------
    private static synchronized void setDebug(String title, String artist, boolean playing, long pos, long dur) {
        debug = new Music(true, title, artist, null, pos, SystemClock.elapsedRealtime(), 1f, dur, playing, "debug");
        VER.incrementAndGet();
    }

    static void debugMusic(Intent i) {
        if (i.getBooleanExtra("clear", false)) { synchronized (MediaFeed.class) { debug = null; VER.incrementAndGet(); } return; }
        setDebug(i.getStringExtra("title"), i.getStringExtra("artist"), i.getBooleanExtra("playing", true),
                i.getLongExtra("pos", 0), i.getLongExtra("dur", 0));
    }
}
