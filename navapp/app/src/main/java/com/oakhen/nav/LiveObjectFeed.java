package com.oakhen.nav;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Live "nearby objects" feed: a TCP server on 127.0.0.1:47820 that another app on the head unit
 * (camera perception) pushes newline-delimited JSON frames into:
 * {"t":epochMs,"objs":[{"id":"7","cls":"car","x":-1.8,"y":12.4,"h":3.0}, ...]}
 * One client at a time (a new client replaces the old). Frames reach the {@link Sink} on the main
 * thread, at most {@link #MAX_HZ} per second (newest wins); after {@link #TIMEOUT_MS} without a frame
 * the sink is told to clear.
 */
public final class LiveObjectFeed {
    public static final int PORT = 47820;
    public static final int MAX_OBJECTS = 64;
    public static final int MAX_LINE_BYTES = 64 * 1024;
    public static final long TIMEOUT_MS = 1000;
    public static final int MAX_HZ = 15;
    private static final long MIN_INTERVAL_MS = 1000 / MAX_HZ;
    private static final long RETRY_MS = 5000;
    private static final long LOG_EVERY_MS = 10_000;
    private static final String TAG = "LiveObjectFeed";

    public interface Sink {
        /** Main thread. */
        void onFrame(List<NearbyObject> objects);
        /** Main thread, right before onFrame: the full frame incl. optional pdc/gear/speed. */
        default void onFrameData(Frame frame) { }
        /** Main thread: no frame for TIMEOUT_MS (or the feed stopped) after at least one frame. */
        void onTimeout();
    }

    // ---------------------------------------------------------------- parser (pure, unit-tested)

    /** A parsed frame: objects plus optional vehicle state (null = absent). */
    public static final class Frame {
        public final List<NearbyObject> objects;
        public final Integer pdcFront, pdcRear; // cm; null = absent / nothing (511 kept as given)
        public final Integer gear;              // P=4 R=2 N=0 D=8
        public final Double speedKmh;

        public Frame(List<NearbyObject> objects, Integer pdcFront, Integer pdcRear, Integer gear, Double speedKmh) {
            this.objects = objects;
            this.pdcFront = pdcFront;
            this.pdcRear = pdcRear;
            this.gear = gear;
            this.speedKmh = speedKmh;
        }
    }

    /**
     * Parses one frame line. Returns null if the line is malformed (not JSON, no "objs" array).
     * Individual objects missing id-independent required fields (x, y numeric) are skipped; a missing
     * id gets a positional one, missing cls = "car", missing h = 0. At most MAX_OBJECTS are kept.
     */
    public static List<NearbyObject> parseLine(String line) {
        Frame f = parseFrame(line);
        return f == null ? null : f.objects;
    }

    /** Like {@link #parseLine} plus the optional "pdc", "gear", "speed" fields. */
    public static Frame parseFrame(String line) {
        if (line == null) return null;
        String s = line.trim();
        if (s.isEmpty() || s.charAt(0) != '{') return null;
        try {
            JSONObject root = new JSONObject(s);
            JSONArray arr = root.optJSONArray("objs");
            if (arr == null) return null;
            List<NearbyObject> out = new ArrayList<>();
            for (int i = 0; i < arr.length() && out.size() < MAX_OBJECTS; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                double x = o.optDouble("x", Double.NaN), y = o.optDouble("y", Double.NaN);
                if (!isFinite(x) || !isFinite(y)) continue;
                double h = o.optDouble("h", 0);
                if (!isFinite(h)) h = 0;
                String id = o.isNull("id") ? "" : o.optString("id", "");
                if (id.isEmpty()) id = "o" + i;
                String cls = o.isNull("cls") ? "" : o.optString("cls", "");
                if (cls.isEmpty()) cls = "car";
                out.add(new NearbyObject(id, cls, x, y, h));
            }
            Integer front = null, rear = null;
            JSONObject pdc = root.optJSONObject("pdc");
            if (pdc != null) {
                front = optInt(pdc, "front");
                rear = optInt(pdc, "rear");
            }
            Integer gear = optInt(root, "gear");
            double sp = root.optDouble("speed", Double.NaN);
            Double speed = isFinite(sp) ? sp : null;
            return new Frame(out, front, rear, gear, speed);
        } catch (Exception e) {
            return null;
        }
    }

    private static Integer optInt(JSONObject o, String key) {
        if (o.isNull(key)) return null; // absent or JSON null
        double d = o.optDouble(key, Double.NaN);
        return isFinite(d) ? Integer.valueOf((int) Math.round(d)) : null;
    }

    private static boolean isFinite(double d) {
        return !Double.isNaN(d) && !Double.isInfinite(d);
    }

    // ---------------------------------------------------------------- server

    private final Sink sink;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<Frame> pending = new AtomicReference<>();
    private final Object lock = new Object();
    private ServerSocket server;   // guarded by lock
    private Socket client;         // guarded by lock
    private volatile int generation;
    private boolean running;       // main thread
    private boolean scheduled;     // main thread
    private boolean live;          // main thread: a frame arrived within TIMEOUT_MS
    private long lastDeliver;      // main thread
    private volatile long malformed, lastLog; // counters

    public LiveObjectFeed(Sink sink) {
        this.sink = sink;
    }

    /** True while frames are arriving (used to suppress the fake source). Main thread. */
    public boolean isLive() {
        return live;
    }

    /** Main thread. Idempotent. */
    public void start() {
        if (running) return;
        running = true;
        final int gen = ++generation;
        Thread t = new Thread(() -> serve(gen), "LiveObjectFeed-accept");
        t.setDaemon(true);
        t.start();
    }

    /** Main thread. Idempotent; closes all sockets, and clears the overlay if it was live. */
    public void stop() {
        if (!running) return;
        running = false;
        generation++;
        closeSockets();
        main.removeCallbacksAndMessages(null);
        pending.set(null);
        scheduled = false;
        if (live) { live = false; sink.onTimeout(); }
    }

    private void closeSockets() {
        synchronized (lock) {
            closeQuietly(client);
            client = null;
            closeQuietly(server);
            server = null;
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }

    private void serve(int gen) {
        while (gen == generation) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket(PORT, 1, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
                synchronized (lock) {
                    if (gen != generation) { ss.close(); return; }
                    server = ss;
                }
                Log.i(TAG, "listening on 127.0.0.1:" + PORT);
                while (gen == generation) {
                    Socket c = ss.accept();
                    synchronized (lock) {
                        if (gen != generation) { c.close(); return; }
                        closeQuietly(client); // new client replaces the old one
                        client = c;
                    }
                    Thread r = new Thread(() -> read(gen, c), "LiveObjectFeed-read");
                    r.setDaemon(true);
                    r.start();
                }
            } catch (IOException e) {
                if (gen != generation) return;
                Log.w(TAG, "server error on port " + PORT + ": " + e + " (retry in 5 s)");
            } finally {
                closeQuietly(ss);
            }
            try { Thread.sleep(RETRY_MS); } catch (InterruptedException e) { return; }
        }
    }

    private void read(int gen, Socket c) {
        byte[] buf = new byte[8192];
        byte[] line = new byte[MAX_LINE_BYTES];
        int len = 0;
        try {
            InputStream in = c.getInputStream();
            int n;
            while (gen == generation && (n = in.read(buf)) > 0) {
                for (int i = 0; i < n; i++) {
                    byte b = buf[i];
                    if (b == '\n') {
                        handleLine(new String(line, 0, len, StandardCharsets.UTF_8));
                        len = 0;
                    } else {
                        if (len >= MAX_LINE_BYTES) {
                            Log.w(TAG, "line > 64 KB, dropping connection");
                            return;
                        }
                        line[len++] = b;
                    }
                }
            }
        } catch (IOException ignored) {
            // closed / reset
        } finally {
            closeQuietly(c);
            synchronized (lock) { if (client == c) client = null; }
        }
    }

    private void handleLine(String s) {
        if (s.trim().isEmpty()) return;
        Frame objs = parseFrame(s);
        if (objs == null) {
            malformed++;
            long now = System.currentTimeMillis();
            if (now - lastLog >= LOG_EVERY_MS) {
                lastLog = now;
                Log.w(TAG, "malformed lines skipped so far: " + malformed);
            }
            return;
        }
        pending.set(objs);
        main.post(this::schedule);
    }

    // ---------------------------------------------------------------- main-thread delivery

    private void schedule() {
        if (!running || scheduled) return;
        scheduled = true;
        long wait = Math.max(0, MIN_INTERVAL_MS - (System.currentTimeMillis() - lastDeliver));
        main.postDelayed(this::deliver, wait);
    }

    private void deliver() {
        scheduled = false;
        if (!running) return;
        Frame objs = pending.getAndSet(null);
        if (objs == null) return;
        lastDeliver = System.currentTimeMillis();
        live = true;
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, TIMEOUT_MS);
        sink.onFrameData(objs);
        sink.onFrame(objs.objects);
    }

    private final Runnable timeout = new Runnable() {
        @Override public void run() {
            if (!live) return;
            live = false;
            sink.onTimeout();
        }
    };
}
