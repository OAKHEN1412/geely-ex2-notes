package com.oakhen.perception;

import android.util.Log;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Pushes NDJSON frames to navapp's LiveObjectFeed (127.0.0.1:47820). Own thread + one-slot mailbox (newest frame wins),
 * so a slow / absent navapp never blocks the perception loop. Reconnects quietly (every 3 s) when navapp is not running.
 */
final class NavFeed {
    static final int PORT = 47820;
    private final Object lock = new Object();
    private String pending;
    private volatile boolean run = true, connected;
    private volatile long sent;
    private Thread thread;

    void start() {
        thread = new Thread(this::loop, "nav-feed");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() { run = false; synchronized (lock) { lock.notifyAll(); } if (thread != null) thread.interrupt(); }

    boolean connected() { return connected; }
    long sent() { return sent; }

    void offer(String line) { synchronized (lock) { pending = line; lock.notifyAll(); } }

    private void loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        Socket s = null; OutputStream out = null;
        long nextTry = 0;
        while (run) {
            String line;
            synchronized (lock) {
                while (run && pending == null) { try { lock.wait(1000); } catch (InterruptedException e) { return; } }
                line = pending; pending = null;
            }
            if (line == null) continue;
            if (s == null) {
                if (System.currentTimeMillis() < nextTry) continue;      // navapp not there: drop frames quietly
                try {
                    s = new Socket();
                    s.connect(new InetSocketAddress("127.0.0.1", PORT), 300);
                    s.setTcpNoDelay(true);
                    out = s.getOutputStream();
                    connected = true;
                    Log.i("PerceptionNav", "connected to navapp :" + PORT);
                } catch (Throwable t) {
                    close(s); s = null; out = null; connected = false; nextTry = System.currentTimeMillis() + 3000;
                    continue;
                }
            }
            try {
                out.write((line + "\n").getBytes("UTF-8"));
                out.flush();
                sent++;
            } catch (Throwable t) {
                close(s); s = null; out = null; connected = false; nextTry = System.currentTimeMillis() + 1000;
            }
        }
        close(s);
        connected = false;
    }

    private static void close(Socket s) { try { if (s != null) s.close(); } catch (Throwable ignored) {} }
}
