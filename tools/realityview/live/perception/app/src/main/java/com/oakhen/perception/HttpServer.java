package com.oakhen.perception;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 127.0.0.1:47811 (loopback only, peer uid must be 1000 (OAKHEN, proxies it to the phone with its own token auth) / 2000 (adb shell) / 0, else 403):
 *   GET /status      JSON (fps, inference ms, delegate, objects, last error ...)
 *   GET /live.mjpg   annotated MJPEG (boundary "aiframe", ?fps=1..5 &sec=5..600 &q=30..90); re-sends the last image every <= 1 s while paused
 *   GET /snap.jpg    one annotated JPEG
 *   GET /            tiny page with the stream (adb forward debugging)
 */
final class HttpServer {
    static final int PORT = 47811;
    private final Pipeline p;
    private ServerSocket ss;
    private final AtomicInteger clients = new AtomicInteger();

    HttpServer(Pipeline p) { this.p = p; }

    void start() throws Exception {
        ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 8);
        Thread t = new Thread(this::accept, "perception-http");
        t.setDaemon(true);
        t.start();
    }

    void stop() { try { if (ss != null) ss.close(); } catch (Throwable ignored) {} }

    private void accept() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        while (ss != null && !ss.isClosed()) {
            try {
                Socket s = ss.accept();
                if (clients.get() >= 6) { s.close(); continue; }
                clients.incrementAndGet();
                Thread t = new Thread(() -> { try { handle(s); } finally { clients.decrementAndGet(); try { s.close(); } catch (Throwable ignored) {} } }, "perception-http-c");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                if (ss.isClosed()) return;
            }
        }
    }

    private void handle(Socket s) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        try {
            s.setSoTimeout(5000);
            int uid = PeerUid.lookup(s.getPort(), PORT);          // loopback peer owner; unknown -> reject (fail closed)
            if (!PeerUid.allowed(uid)) {
                Log.w("PerceptionHttp", "rejected peer uid " + uid + " port " + s.getPort());
                send(s.getOutputStream(), 403, "application/json", "{\"error\":\"forbidden\"}".getBytes("UTF-8"));
                return;
            }
            InputStream in = new BufferedInputStream(s.getInputStream(), 2048);
            String first = null, ln;
            int lines = 0;
            while ((ln = line(in)) != null && !ln.isEmpty() && lines++ < 50) if (first == null) first = ln;
            if (first == null) return;
            String[] parts = first.split(" ");
            if (parts.length < 2 || !parts[0].equals("GET")) { send(s.getOutputStream(), 405, "text/plain", "GET only".getBytes("UTF-8")); return; }
            String target = parts[1], path = target, qs = "";
            int q = target.indexOf('?');
            if (q >= 0) { path = target.substring(0, q); qs = target.substring(q + 1); }
            OutputStream out = s.getOutputStream();
            switch (path) {
                case "/status": send(out, 200, "application/json; charset=utf-8", p.statusJson().getBytes("UTF-8")); break;
                case "/snap.jpg": {
                    p.wantPreview(5000);
                    byte[] j = p.waitJpeg(0, 1500);
                    if (j == null) send(out, 503, "application/json", "{\"error\":\"no_image\"}".getBytes("UTF-8"));
                    else send(out, 200, "image/jpeg", j);
                    break;
                }
                case "/live.mjpg": mjpeg(s, out, qs); break;
                case "/": send(out, 200, "text/html; charset=utf-8",
                        ("<!doctype html><meta name=viewport content='width=device-width'><title>AI live</title><body style='margin:0;background:#000'>"
                        + "<img src='/live.mjpg' style='width:100%'><pre id=s style='color:#0f0'></pre><script>setInterval(function(){fetch('/status').then(r=>r.text()).then(t=>s.textContent=t)},1000)</script>").getBytes("UTF-8"));
                    break;
                default: send(out, 404, "application/json", "{\"error\":\"not_found\"}".getBytes("UTF-8"));
            }
        } catch (Throwable t) {
            Log.d("PerceptionHttp", "client: " + t);
        }
    }

    private void mjpeg(Socket s, OutputStream out, String qs) throws Exception {
        int fps = clamp(qi(qs, "fps", 4), 1, 5), sec = clamp(qi(qs, "sec", 300), 5, 600), q = clamp(qi(qs, "q", 70), 30, 90);
        s.setSendBufferSize(64 * 1024);
        s.setTcpNoDelay(true);
        p.setJpegQuality(q);
        out.write(("HTTP/1.0 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=aiframe\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
        long end = System.currentTimeMillis() + sec * 1000L, gap = 1000 / fps, seq = 0;
        while (System.currentTimeMillis() < end) {
            long t0 = System.currentTimeMillis();
            p.wantPreview(4000);
            byte[] j = p.waitJpeg(seq, 1000);          // new image, or after 1 s the last one again (keeps proxies alive while paused)
            if (j == null) j = p.placeholderJpeg();
            seq = p.jpegSeq();
            out.write(("--aiframe\r\nContent-Type: image/jpeg\r\nContent-Length: " + j.length + "\r\n\r\n").getBytes("UTF-8"));
            out.write(j);
            out.write("\r\n".getBytes("UTF-8"));
            out.flush();
            long left = gap - (System.currentTimeMillis() - t0);
            if (left > 0) Thread.sleep(left);
        }
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws Exception {
        String reason = code == 200 ? "OK" : code == 403 ? "Forbidden" : code == 404 ? "Not Found" : code == 503 ? "Service Unavailable" : "Error";
        out.write(("HTTP/1.0 " + code + " " + reason + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    private static String line(InputStream in) throws Exception {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != -1; ) {
            if (c == '\n') { int n = b.length(); if (n > 0 && b.charAt(n - 1) == '\r') b.setLength(n - 1); return b.toString(); }
            if (b.length() < 2048) b.append((char) c);
        }
        return b.length() == 0 ? null : b.toString();
    }

    static int qi(String qs, String k, int d) {
        for (String kv : qs.split("&")) {
            int e = kv.indexOf('=');
            if (e > 0 && kv.substring(0, e).equals(k)) try { return Integer.parseInt(kv.substring(e + 1)); } catch (Throwable ignored) {}
        }
        return d;
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
}
