package com.oakhen.ex2dev;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * หน้าเว็บดูข้อมูลรถจากมือถือ (วง Wi-Fi เดียวกัน) — http://<IP จอ>:8088
 *  - ทุกข้อมูล (ค่าสด/ทริป/CSV) และการสั่งแอร์ ต้องจับคู่ก่อน: กรอก PIN 6 หลักที่โชว์ในหน้าตั้งค่า OAKHEN → ได้ token เก็บในมือถือ
 *  - สั่งได้เฉพาะแอร์ (เปิด/ปิด A/C, อุณหภูมิ 16–32, พัดลม 1–7) — ไม่มีคำสั่งเกี่ยวกับการขับเคลื่อน
 *  - PIN ผิด 5 ครั้ง → ล็อกการจับคู่ 5 นาที · token ส่งทาง header X-Token (custom header → เว็บอื่นยิงข้ามโดเมนไม่ได้ เพราะเราไม่ตอบ CORS)
 *  - ปิดสวิตช์ = ปิดพอร์ต · ค่าเริ่มต้นปิด
 * VHAL ทุกครั้งเรียกบน Vhal.thread() (รอผลด้วย latch) · ค่าสด cache 1 วิ กันหลายแท็บยิงถี่
 */
final class WebDash {
    static final String TAG = "EX2Web";
    static final int PORT = 8088;
    static final String K_ON = "web_dash_on", K_PIN = "web_dash_pin", K_TOKENS = "web_dash_tokens", K_LOCAL = "web_dash_local_token";
    static final int MAX_TOKENS = 5, MAX_FAILS = 5;
    static final long LOCK_MS = 5 * 60 * 1000;

    // ค่าจากรถเพิ่มเติม (รหัสจาก docs/15-feature-plan.md · หน่วยต้องยืนยันบนรถ)
    static final int RANGE = 0x11400308, AVG_CONS = 0x2140a6f8, PWR_DRIVE = 0x2160a6e9, PWR_BATT = 0x2160a6eb;

    private static ServerSocket sServer, sRemote;
    /** พอร์ตสำหรับ Tailscale (tailscale serve → 127.0.0.1:8089) — bind เฉพาะ loopback แต่ถือเป็น "ระยะไกล" (ไม่ได้สิทธิ์ local ของ ex2 ใน Termux) */
    static final int PORT_REMOTE = 8089;
    private static ExecutorService sPool;
    private static Context sApp;
    private static final SecureRandom RNG = new SecureRandom();
    private static int sFails;
    private static long sLockUntil;
    private static String sLiveJson;
    private static long sLiveAt;

    private WebDash() {}

    static boolean enabled(Context c) { return Prefs.get(c, K_ON, false); }

    /** เรียกตอนบริการเริ่ม และเมื่อสลับสวิตช์ */
    static synchronized void apply(Context ctx) {
        sApp = ctx.getApplicationContext();
        if (enabled(sApp)) start(); else stop();
    }

    private static synchronized void start() {
        if (sServer != null) return;
        pin(sApp);   // สร้าง PIN ครั้งแรก
        try {
            final ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(PORT), 16);
            sServer = ss;
            // Fable H4: เดิม 5 thread ตายตัว → คนต่อค้าง/ดูสดหลายสายกินหมด คำสั่งอื่นรอ
            // ตอนนี้: 4 thread ประจำ ขยายได้ถึง 16 (ไม่มีคิว — เต็มแล้วปฏิเสธทันทีแทนการรอ) + watchdog ตัดสายที่เขียนค้าง
            sPool = new java.util.concurrent.ThreadPoolExecutor(4, 16, 30, TimeUnit.SECONDS,
                    new java.util.concurrent.SynchronousQueue<Runnable>());
            startWatchdog();
            Thread t = new Thread(new Runnable() {
                public void run() {
                    while (!ss.isClosed()) {
                        try {
                            final Socket s = ss.accept();
                            if (!s.getLocalAddress().isLoopbackAddress() && !wifiAddr(s.getLocalAddress())) { closeQuiet(s); continue; }   // เช่น tbox0 (กล่อง telematics) → ไม่รับ · loopback = คำสั่ง ex2 ใน Termux
                            s.setSoTimeout(8000);
                            try {
                                sPool.execute(new Runnable() { public void run() { handle(s, false); } });
                            } catch (Throwable rejected) { closeQuiet(s); }
                        } catch (Throwable e) {
                            if (!ss.isClosed()) Log.w(TAG, "accept: " + e);
                        }
                    }
                }
            }, "ex2-web");
            t.setDaemon(true);
            t.start();
            Log.i(TAG, "เปิดหน้าเว็บที่พอร์ต " + PORT + " · " + urls());
            startRemote();
        } catch (Throwable e) {
            Log.e(TAG, "เปิดพอร์ตไม่ได้", e);
            sServer = null;
        }
    }

    private static void startRemote() {
        try {
            final ServerSocket rs = new ServerSocket();
            rs.setReuseAddress(true);
            rs.bind(new InetSocketAddress(java.net.InetAddress.getByName("127.0.0.1"), PORT_REMOTE), 16);
            sRemote = rs;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    while (!rs.isClosed()) {
                        try {
                            final Socket s = rs.accept();
                            s.setSoTimeout(15000);
                            try { sPool.execute(new Runnable() { public void run() { handle(s, true); } }); }
                            catch (Throwable rejected) { closeQuiet(s); }
                        } catch (Throwable e) { if (!rs.isClosed()) Log.w(TAG, "accept remote: " + e); }
                    }
                }
            }, "ex2-web-remote");
            t.setDaemon(true);
            t.start();
            Log.i(TAG, "พอร์ตระยะไกล (Tailscale) 127.0.0.1:" + PORT_REMOTE);
        } catch (Throwable e) { Log.w(TAG, "เปิดพอร์ตระยะไกลไม่ได้: " + e); sRemote = null; }
    }

    private static synchronized void stop() {
        if (sServer == null) return;
        try { sServer.close(); } catch (Throwable ignored) {}
        try { if (sRemote != null) sRemote.close(); } catch (Throwable ignored) {}
        sRemote = null;
        if (sPool != null) sPool.shutdownNow();
        sServer = null; sPool = null;
        Log.i(TAG, "ปิดหน้าเว็บแล้ว");
    }

    static synchronized boolean running() { return sServer != null; }

    // ---------- PIN / token ----------

    static String pin(Context c) {
        SharedPreferences sp = Prefs.of(c);
        String p = sp.getString(K_PIN, null);
        if (p == null || p.length() != 6) {
            p = String.format(Locale.US, "%06d", RNG.nextInt(1000000));
            sp.edit().putString(K_PIN, p).apply();
        }
        return p;
    }

    /** PIN ใหม่ + ยกเลิกมือถือที่จับคู่ไว้ทั้งหมด */
    static void resetPairing(Context c) {
        Prefs.of(c).edit().remove(K_PIN).remove(K_TOKENS).apply();
        pin(c);
        synchronized (WebDash.class) { sFails = 0; sLockUntil = 0; }
    }

    static int pairedCount(Context c) { return tokens(c).size(); }

    private static List<String> tokens(Context c) {
        String s = Prefs.of(c).getString(K_TOKENS, "");
        List<String> out = new ArrayList<String>();
        for (String t : s.split(",")) if (t.length() == 64) out.add(t);
        return out;
    }

    /** เก็บเฉพาะ hash ของ token (ไฟล์ prefs หลุดก็เอาไปใช้ไม่ได้) */
    private static String sha(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"));
            StringBuilder b = new StringBuilder();
            for (byte x : h) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Throwable e) { return ""; }
    }

    private static synchronized String pair(String given) {
        long now = System.currentTimeMillis();
        if (now < sLockUntil) return null;
        String want = pin(sApp);
        if (given == null || !MessageDigest.isEqual(given.trim().getBytes(), want.getBytes())) {
            if (++sFails >= MAX_FAILS) { sLockUntil = now + LOCK_MS; sFails = 0; Log.w(TAG, "PIN ผิดหลายครั้ง → ล็อก 5 นาที"); }
            return null;
        }
        sFails = 0;
        byte[] r = new byte[24];
        RNG.nextBytes(r);
        StringBuilder tok = new StringBuilder();
        for (byte x : r) tok.append(String.format("%02x", x));
        List<String> list = tokens(sApp);
        list.add(sha(tok.toString()));
        while (list.size() > MAX_TOKENS) list.remove(0);
        StringBuilder joined = new StringBuilder();
        for (String t : list) { if (joined.length() > 0) joined.append(','); joined.append(t); }
        Prefs.of(sApp).edit().putString(K_TOKENS, joined.toString()).apply();
        Log.i(TAG, "จับคู่มือถือใหม่ (รวม " + list.size() + ")");
        return tok.toString();
    }

    /** token สำหรับโปรแกรมในเครื่องเอง (ex2 ใน Termux) — ใช้ได้เฉพาะการเชื่อมต่อทาง 127.0.0.1 · ไม่ถูกยกเลิกตอนรีเซ็ต PIN */
    static synchronized String localToken(Context c) {
        String t = Prefs.of(c).getString(K_LOCAL, null);
        if (t == null || t.length() != 48) {
            byte[] r = new byte[24];
            RNG.nextBytes(r);
            StringBuilder b = new StringBuilder();
            for (byte x : r) b.append(String.format("%02x", x));
            t = b.toString();
            Prefs.of(c).edit().putString(K_LOCAL, t).apply();
        }
        return t;
    }

    private static boolean authed(String token, boolean local) {
        if (local && token != null && MessageDigest.isEqual(token.getBytes(), localToken(sApp).getBytes())) return true;
        return authed(token);
    }

    private static boolean authed(String token) {
        if (token == null || token.length() != 48) return false;
        String h = sha(token);
        for (String t : tokens(sApp)) if (MessageDigest.isEqual(t.getBytes(), h.getBytes())) return true;
        return false;
    }

    // ---------- ช่องทาง BLE (BleServer) — ใช้ route เดียวกับ HTTP ----------

    /** ตรวจ HMAC-SHA256(key = sha256hex(token), msg) กับ token ที่จับคู่ไว้ทุกตัว (จอเก็บแค่ hash อยู่แล้ว → token ไม่ต้องวิ่งทาง BLE) */
    static boolean bleVerify(Context c, String msg, String macHex) {
        if (macHex == null || macHex.length() != 64) return false;
        if (sApp == null) sApp = c.getApplicationContext();
        try {
            for (String h : tokens(sApp)) {
                javax.crypto.Mac m = javax.crypto.Mac.getInstance("HmacSHA256");
                m.init(new javax.crypto.spec.SecretKeySpec(h.getBytes("UTF-8"), "HmacSHA256"));
                byte[] d = m.doFinal(msg.getBytes("UTF-8"));
                StringBuilder b = new StringBuilder();
                for (byte x : d) b.append(String.format("%02x", x));
                if (MessageDigest.isEqual(b.toString().getBytes(), macHex.toLowerCase(Locale.US).getBytes())) return true;
            }
        } catch (Throwable t) { Log.w(TAG, "bleVerify: " + t); }
        return false;
    }

    /** เรียก route ภายใน (ไม่ผ่าน socket) → {status, body} · trusted = ผ่าน bleVerify แล้ว · ห้ามเรียกบนเธรด main/VHAL */
    static String[] dispatch(Context c, String method, String path, String qs, String body, boolean trusted) {
        if (sApp == null) sApp = c.getApplicationContext();
        Req r = new Req();
        r.method = method == null ? "GET" : method.toUpperCase(Locale.US);
        r.path = path == null ? "/" : path;
        r.trusted = trusted;
        if (qs != null && !qs.isEmpty()) parseForm(qs, r.query);
        if (body != null && !body.isEmpty()) parseForm(body, r.form);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try { route(r, bo); } catch (Throwable t) { Log.w(TAG, "dispatch " + path, t); return new String[]{"500", "{\"error\":\"internal\"}"}; }
        byte[] all = bo.toByteArray();
        int status = 500, start = 0;
        for (int i = 0; i + 3 < all.length; i++)
            if (all[i] == 13 && all[i + 1] == 10 && all[i + 2] == 13 && all[i + 3] == 10) { start = i + 4; break; }   // CRLF CRLF
        try {
            String head = new String(all, 0, Math.max(0, start), "UTF-8");
            int eol = head.indexOf(13);
            String[] first = (eol >= 0 ? head.substring(0, eol) : head).split(" ");
            if (first.length > 1) status = Integer.parseInt(first[1]);
            return new String[]{String.valueOf(status), new String(all, start, all.length - start, "UTF-8")};
        } catch (Throwable t) { return new String[]{"500", "{\"error\":\"parse\"}"}; }
    }

    // ---------- IP สำหรับโชว์บนจอ ----------

    /** รับเฉพาะ Wi-Fi (wlan0 = ต่อ Wi-Fi/hotspot มือถือ, ap/swlan = จอปล่อย hotspot เอง) — จอมี tbox0 ต่อกล่อง telematics ด้วย */
    private static boolean wifiIface(String name) {
        return name != null && (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap"));
    }

    private static boolean wifiAddr(InetAddress a) {
        try {
            NetworkInterface ni = NetworkInterface.getByInetAddress(a);
            return ni != null && wifiIface(ni.getName());
        } catch (Throwable e) { return false; }
    }

    static String urls() {
        StringBuilder b = new StringBuilder();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback() || !wifiIface(ni.getName())) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    if (b.length() > 0) b.append("  ·  ");
                    b.append("http://").append(a.getHostAddress()).append(':').append(PORT);
                }
            }
        } catch (Throwable ignored) {}
        return b.length() == 0 ? "ยังไม่ได้ต่อ Wi-Fi" : b.toString();
    }

    // ---------- HTTP ----------

    private static final class Req {
        boolean local, trusted;   // trusted = ยืนยันตัวแล้วทางอื่น (BLE: HMAC ด้วย hash ของ token)
        Socket sock;              // null = มาทาง BLE
        boolean remote;           // มาทาง Tailscale (พอร์ต 8089)
        String method, path; Map<String, String> query = new HashMap<String, String>(), headers = new HashMap<String, String>();
        Map<String, String> form = new HashMap<String, String>();
    }

    // ---- watchdog: Java socket ไม่มี write timeout → ผู้รับไม่อ่าน (มือถือหลุดสัญญาณ/จงใจค้าง) = thread ค้างตลอดไป ----
    private static final java.util.concurrent.ConcurrentHashMap<Socket, WatchedOut> sActive = new java.util.concurrent.ConcurrentHashMap<Socket, WatchedOut>();
    private static final long WRITE_STALL_MS = 20000, HEAD_DEADLINE_MS = 5000;
    private static Thread sWatchdog;

    /** นับเวลาที่ write() ค้างอยู่ (0 = ไม่ได้เขียน) · ต้อง override write(byte[],int,int) ไม่งั้น FilterOutputStream เขียนทีละ byte */
    static final class WatchedOut extends java.io.FilterOutputStream {
        volatile long writingSince;
        WatchedOut(OutputStream o) { super(o); }
        @Override public void write(int b) throws java.io.IOException { writingSince = System.currentTimeMillis(); try { out.write(b); } finally { writingSince = 0; } }
        @Override public void write(byte[] b, int off, int len) throws java.io.IOException { writingSince = System.currentTimeMillis(); try { out.write(b, off, len); } finally { writingSince = 0; } }
        @Override public void flush() throws java.io.IOException { writingSince = System.currentTimeMillis(); try { out.flush(); } finally { writingSince = 0; } }
    }

    private static synchronized void startWatchdog() {
        if (sWatchdog != null && sWatchdog.isAlive()) return;
        sWatchdog = new Thread(new Runnable() { public void run() {
            while (true) {
                try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                long now = System.currentTimeMillis();
                for (Map.Entry<Socket, WatchedOut> e : sActive.entrySet()) {
                    long w = e.getValue().writingSince;
                    if (w > 0 && now - w > WRITE_STALL_MS) { Log.w(TAG, "ตัดสายที่เขียนค้าง " + (now - w) + " ms"); closeQuiet(e.getKey()); }
                }
            }
        } }, "ex2-web-watchdog");
        sWatchdog.setDaemon(true);
        sWatchdog.start();
    }

    private static void handle(Socket s, boolean remote) {
        try {
            InputStream in = s.getInputStream();
            WatchedOut out = new WatchedOut(s.getOutputStream());
            sActive.put(s, out);
            Req r = parse(in);
            if (r == null) { send(out, 400, "text/plain", "bad request".getBytes("UTF-8"), null); return; }
            r.local = !remote && s.getInetAddress().isLoopbackAddress() && s.getLocalAddress().isLoopbackAddress();
            r.sock = s;
            r.remote = remote;
            route(r, out);
        } catch (Throwable e) {
            Log.w(TAG, "handle: " + e);
        } finally {
            sActive.remove(s);
            closeQuiet(s);
        }
    }

    /** อ่าน request แบบจำกัดขนาด: หัว ≤ 8 KB, body ≤ 8 KB · ทั้งหัวต้องมาครบใน 5 วิ (กันส่งทีละ byte ถือ thread ไว้) */
    private static Req parse(InputStream in) throws Exception {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int c, state = 0;
        long deadline = System.currentTimeMillis() + HEAD_DEADLINE_MS;
        while ((c = in.read()) != -1) {
            head.write(c);
            if (head.size() > 8192 || System.currentTimeMillis() > deadline) return null;
            state = (c == '\r' && (state == 0 || state == 2)) ? state + 1 : (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) break;
        }
        if (state != 4) return null;
        String[] lines = head.toString("UTF-8").split("\r\n");
        String[] first = lines[0].split(" ");
        if (first.length < 2) return null;
        Req r = new Req();
        r.method = first[0];
        String target = first[1];
        int q = target.indexOf('?');
        r.path = q >= 0 ? target.substring(0, q) : target;
        if (q >= 0) parseForm(target.substring(q + 1), r.query);
        for (int i = 1; i < lines.length; i++) {
            int k = lines[i].indexOf(':');
            if (k > 0) r.headers.put(lines[i].substring(0, k).trim().toLowerCase(Locale.US), lines[i].substring(k + 1).trim());
        }
        int len = 0;
        try { len = Integer.parseInt(r.headers.containsKey("content-length") ? r.headers.get("content-length") : "0"); } catch (Throwable ignored) {}
        if (len < 0 || len > 8192) return null;
        if (len > 0) {
            byte[] body = new byte[len];
            int got = 0;
            while (got < len) { int n = in.read(body, got, len - got); if (n < 0) break; got += n; }
            parseForm(new String(body, 0, got, "UTF-8"), r.form);
        }
        return r;
    }

    private static void parseForm(String s, Map<String, String> into) {
        for (String kv : s.split("&")) {
            int e = kv.indexOf('=');
            if (e <= 0) continue;
            try { into.put(URLDecoder.decode(kv.substring(0, e), "UTF-8"), URLDecoder.decode(kv.substring(e + 1), "UTF-8")); }
            catch (Throwable ignored) {}
        }
    }

    private static void route(Req r, OutputStream out) throws Exception {
        String p = r.path;
        if (r.method.equals("GET") && (p.equals("/") || p.equals("/index.html"))) {
            send(out, 200, "text/html; charset=utf-8", WebDashPage.HTML.getBytes("UTF-8"), null);
            return;
        }
        if (r.method.equals("POST") && p.equals("/api/pair")) {
            long wait;
            synchronized (WebDash.class) { wait = sLockUntil - System.currentTimeMillis(); }
            if (wait > 0) { json(out, 429, "{\"error\":\"locked\",\"wait\":" + (wait / 1000 + 1) + "}"); return; }
            String tok = pair(r.form.get("pin"));
            if (tok == null) json(out, 403, "{\"error\":\"bad_pin\"}");
            else json(out, 200, "{\"token\":\"" + tok + "\"}");
            return;
        }
        // ตั้งแต่นี้ต้องจับคู่แล้ว · CSV โหลดผ่านลิงก์ จึงรับ token ทาง query ได้เฉพาะ GET /trips.csv
        String tok = r.headers.get("x-token");
        if (tok == null && r.method.equals("GET") && (p.equals("/trips.csv")
                || p.equals("/api/avm/snap") || p.equals("/api/avm/live") || p.equals("/api/avm/clip")
                || p.equals("/api/cam/snap") || p.equals("/api/cam/live") || p.equals("/api/cam/clip")
                || p.equals("/api/ai/live.mjpg"))) tok = r.query.get("t");   // <img>/<video> ส่ง header ไม่ได้
        if (!r.trusted && !authed(tok, r.local)) { json(out, 401, "{\"error\":\"unpaired\"}"); return; }

        if (p.startsWith("/api/climate")) { int[] code = {200}; String body = ClimateApi.handle(sApp, r.method, p, r.form, code); json(out, code[0], body); return; }
        if (r.method.equals("GET") && p.equals("/api/live")) { json(out, 200, live()); return; }
        if (r.method.equals("GET") && p.equals("/api/trips")) { json(out, 200, trips()); return; }
        if (r.method.equals("GET") && p.equals("/api/energy")) { json(out, 200, EnergyApi.json(sApp)); return; }
        if (r.method.equals("GET") && p.equals("/api/parkradar")) { json(out, 200, ParkRadarApi.json(sApp).toString()); return; }   // เรดาร์จอด 8 ตัว (อ่านอย่างเดียว)
        if (r.method.equals("GET") && p.equals("/trips.csv")) { csv(out); return; }
        if (p.startsWith("/api/evmap")) { evmap(r, p, out); return; }   // แผนที่ตู้ชาร์จสด (EvLive: EA สด + จุดคงที่)
        if (r.method.equals("POST") && p.equals("/api/hvac")) {
            String err = hvac(r.form);
            if (err != null) { json(out, 400, "{\"error\":\"" + err + "\"}"); return; }
            synchronized (WebDash.class) { sLiveAt = 0; }
            json(out, 200, live());
            return;
        }
        if (r.method.equals("GET") && p.equals("/api/alerts")) {   // แอป iPhone ดึงแจ้งเตือน (ไม่มี push)
            long since = 0;
            try { since = Long.parseLong(String.valueOf(r.query.get("since"))); } catch (Throwable ignored) {}
            json(out, 200, Alerts.since(sApp, since));
            return;
        }
        if (p.equals("/api/usb")) {   // ไฟช่อง USB (ชาร์จพ็อกเก็ต Wi-Fi) · POST on=1|0
            if (r.method.equals("POST") && r.form.get("auto") != null) {
                UsbPower.setAuto(sApp, "1".equals(String.valueOf(r.form.get("auto"))));
            } else if (r.method.equals("POST")) {
                Object v = r.form.get("on");
                final boolean on = "1".equals(String.valueOf(v));
                if (!"1".equals(String.valueOf(v)) && !"0".equals(String.valueOf(v))) { json(out, 400, "{\"error\":\"on=1|0\"}"); return; }
                String ok = onVhal(new Job() { public String run() { return UsbPower.set(sApp, on) ? "ok" : null; } });
                if (ok == null) { json(out, 500, "{\"error\":\"car\"}"); return; }
                try { Thread.sleep(4000); } catch (InterruptedException ignored) {}   // ให้พ็อกเก็ต Wi-Fi อัปเดตสถานะชาร์จ
            }
            json(out, 200, UsbPower.status(sApp));
            return;
        }
        if (r.method.equals("POST") && p.equals("/api/camera")) {   // เปิดกล้องรอบคัน 360 บนจอรถ (ปิดที่จอรถเอง)
            if (!parked()) { json(out, 409, "{\"error\":\"moving\"}"); return; }
            boolean ok = Camera.open360(sApp);
            json(out, ok ? 200 : 500, ok ? "{\"ok\":true}" : "{\"error\":\"camera\"}");
            return;
        }
        if (r.method.equals("POST") && p.equals("/api/split")) {   // แบ่งจอจากมือถือ/ทดสอบ: apps=pkg/cls|pkg/cls · quick=1 (แอพหน้าจอ+ตัวเลือก) · last=1 · end=1
            if (!parked()) { json(out, 409, "{\"error\":\"moving\"}"); return; }
            String res = SplitScreen.webCommand(sApp, r.form.get("apps"), r.form.get("quick"), r.form.get("last"), r.form.get("end"));
            json(out, res == null ? 200 : 400, res == null ? "{\"ok\":true}" : "{\"error\":\"" + res + "\"}");
            return;
        }
        if (p.startsWith("/api/avm/")) { avm(r, p, out); return; }   // จับภาพ/อัดกล้องรอบคันจากหน้าจอ (docs/19)
        if (p.startsWith("/api/cam/")) { cam(r, p, out); return; }
        if (p.startsWith("/api/ai/")) { ai(r, p, out); return; }   // ภาพ AI สด: proxy แอป com.oakhen.perception (127.0.0.1:47811)   // กล้องติดรถจากกล้องตัวรถ ไม่ขึ้นจอ (CarCam, docs/19 เฟส 5)
        if (r.method.equals("GET") && p.equals("/api/summary")) {
            try { json(out, 200, ClaudeAgent.tripSummary(sApp)); } catch (Throwable t) { json(out, 500, "{\"error\":\"summary\"}"); }
            return;
        }
        if (r.method.equals("GET") && p.equals("/api/apps")) { json(out, 200, new org.json.JSONArray(VoiceCmd.appLabels(sApp)).toString()); return; }
        if (r.method.equals("POST") && p.equals("/api/nav")) {   // ส่งปลายทางจากมือถือ (iOS Shortcut/curl): form url=|text=|q= → ลิงก์ Google/Apple Maps · ชื่อ · lat,lng · ผ่านด่าน token ด้านบนแล้ว
            String u = r.form.get("url"), tx = r.form.get("text"), q = r.form.get("q");
            String in = ((tx == null ? "" : tx.trim()) + "\n" + (u == null ? "" : u.trim()) + "\n" + (q == null ? "" : q.trim())).trim();
            if (in.isEmpty()) { json(out, 400, "{\"error\":\"empty\"}"); return; }
            PhoneDest.Result pr = PhoneDest.handleText(sApp, in);
            if (pr == null) pr = PhoneDest.handleText(sApp, "/nav " + in.replace('\n', ' '));   // ข้อความล้วน ๆ = ชื่อสถานที่
            if (pr == null) { json(out, 400, "{\"error\":\"no_dest\"}"); return; }
            Log.i(TAG, "POST /api/nav → " + pr.state);
            json(out, pr.ok ? 200 : pr.name.isEmpty() ? 400 : 502,
                    new org.json.JSONObject().put(pr.ok ? "state" : "error", pr.ok ? pr.state : pr.name.isEmpty() ? "no_dest" : "maps").put("name", pr.name).put("message", pr.text).toString());
            return;
        }
        if (r.method.equals("POST") && p.equals("/api/cmd")) {
            final VoiceParse.Cmd c;
            try { c = VoiceCmd.cmd(String.valueOf(r.form.get("kind")), r.form.get("value")); }
            catch (Throwable t) { json(out, 400, new org.json.JSONObject().put("error", String.valueOf(t.getMessage())).toString()); return; }
            if ((c.kind.equals("split") || c.kind.equals("split_last") || c.kind.equals("split_end")) && !r.local && !parked()) { json(out, 409, "{\"error\":\"moving\"}"); return; }   // แบ่งจอจากมือถือขณะขับ = ห้าม (เหมือน /api/split)
            String res = VoiceCmd.isNav(c) ? VoiceCmd.exec(sApp, c)   // ต่อเน็ต: รันในเธรดของ request เอง
                    : onVhal(new Job() { public String run() { return VoiceCmd.exec(sApp, c); } });
            Log.i(TAG, "คำสั่ง " + c + (r.local ? " (ex2)" : "") + " → " + res);
            synchronized (WebDash.class) { sLiveAt = 0; }
            json(out, 200, new org.json.JSONObject().put("result", res == null ? "⚠️ รถไม่ตอบ" : res).toString());
            return;
        }
        if (p.startsWith("/api/cc/")) {   // Claude Code บนจอรถ: มือถือเป็นแป้นพิมพ์ (tmux session cc)
            if (r.local) { json(out, 403, "{\"error\":\"local\"}"); return; }
            String err = null, screen = null;
            if (r.method.equals("GET") && p.equals("/api/cc/screen")) screen = ClaudeCode.screen(sApp);
            else if (r.method.equals("POST") && p.equals("/api/cc/send")) {
                String t = r.form.get("text");
                if (t == null || t.isEmpty() || t.length() > 2000) { json(out, 400, "{\"error\":\"bad_text\"}"); return; }
                err = ClaudeCode.send(sApp, t);
            } else if (r.method.equals("POST") && p.equals("/api/cc/key")) err = ClaudeCode.key(sApp, String.valueOf(r.form.get("key")));
            else if (r.method.equals("POST") && p.equals("/api/cc/open")) err = ClaudeCode.openOnScreen(sApp) ? null : "เปิด Termux ไม่ได้";
            else { json(out, 404, "{\"error\":\"not_found\"}"); return; }
            org.json.JSONObject j = new org.json.JSONObject();
            if (err != null) j.put("error", err);
            if (screen != null) j.put("screen", screen);
            json(out, err == null ? 200 : 500, j.toString());
            return;
        }
        if (r.method.equals("GET") && p.equals("/api/claudecode")) { json(out, 200, ClaudeCode.info(sApp).toString()); return; }
        if (r.method.equals("POST") && p.equals("/api/claudecode")) {
            if (r.local) { json(out, 403, "{\"error\":\"local\"}"); return; }   // Termux ตั้ง token ให้ตัวเองไม่ได้
            String t = r.form.get("token"), msg;
            if ("1".equals(r.form.get("remove"))) { ClaudeCode.removeToken(sApp); msg = "ลบ token แล้ว"; }
            else if ("1".equals(r.form.get("check"))) msg = ClaudeCode.check(sApp);
            else {
                // token ยาว → terminal ตัดขึ้นบรรทัดใหม่ตอนคัดลอก: ตัดช่องว่าง/ขึ้นบรรทัด/อักขระล่องหนทิ้ง
                if (t != null) t = t.replaceAll("[\\s\\u200B-\\u200D\\uFEFF\\u00A0]+", "");
                if (t != null && t.startsWith("CLAUDE_CODE_OAUTH_TOKEN=")) t = t.substring("CLAUDE_CODE_OAUTH_TOKEN=".length());
                if (t != null) t = t.replaceAll("^[\"']|[\"']$", "");
                if (t == null || !t.startsWith("sk-ant-oat") || t.length() > 600 || !t.matches("[A-Za-z0-9_-]+")) {
                    // บอกแค่ต้นข้อความ 10 ตัว + ความยาว (ไม่ส่ง token กลับ) ให้รู้ว่าวางอะไรมา
                    String head = t == null ? "" : t.substring(0, Math.min(10, t.length()));
                    String bad = t == null ? "" : t.replaceAll("[A-Za-z0-9_-]", "");
                    json(out, 400, new org.json.JSONObject().put("error", "bad_token").put("head", head).put("length", t == null ? 0 : t.length())
                            .put("badChars", bad.length() > 5 ? bad.substring(0, 5) : bad).toString());
                    return;
                }
                msg = ClaudeCode.saveToken(sApp, t, localToken(sApp));
                Log.i(TAG, "ตั้ง Claude Code token: " + msg);
            }
            json(out, 200, ClaudeCode.info(sApp).put("message", msg).toString());
            return;
        }
        if (r.method.equals("GET") && p.equals("/api/claude")) { json(out, 200, claudeInfo()); return; }
        if (r.method.equals("POST") && p.equals("/api/claude")) {
            String k = r.form.get("key");
            if (k == null) { json(out, 400, "{\"error\":\"no_key\"}"); return; }
            k = k.trim();
            if (!k.isEmpty() && (!k.startsWith("sk-ant-") || k.startsWith("sk-ant-oat") || k.length() > 300 || !k.matches("[A-Za-z0-9_-]+"))) { json(out, 400, "{\"error\":\"bad_key\"}"); return; }
            ClaudeAgent.setKey(sApp, k);
            Log.i(TAG, k.isEmpty() ? "ลบ Claude API key" : "ตั้ง Claude API key ใหม่");
            json(out, 200, claudeInfo());
            return;
        }
        if (r.method.equals("POST") && p.equals("/api/ask")) {
            String q = r.form.get("text");
            if (q == null || q.trim().isEmpty() || q.length() > 500) { json(out, 400, "{\"error\":\"bad_text\"}"); return; }
            if (!ClaudeAgent.enabled(sApp)) { json(out, 400, "{\"error\":\"no_key\"}"); return; }
            StringBuilder b = new StringBuilder("{");
            kv(b, "answer", ClaudeAgent.askSync(sApp, q.trim()));
            b.setLength(b.length() - 1);
            json(out, 200, b.append('}').toString());
            return;
        }
        if (p.startsWith("/api/tg")) { String[] tg = TelegramApi.handle(sApp, r.method, p, r.form, r.local); json(out, Integer.parseInt(tg[0]), tg[1]); return; }   // แจ้งเตือน Telegram
        json(out, 404, "{\"error\":\"not_found\"}");
    }

    // ---------- แผนที่ตู้ชาร์จสด (EvLive) ----------

    /** ผลค้นตู้ชาร์จรอบตำแหน่งรถ (JSON เดียวกับ /api/evmap) · null = ไม่รู้ตำแหน่ง */
    private static org.json.JSONObject evQuery(double km) throws Exception {
        android.location.Location loc = NavHelper.location(sApp);
        if (loc == null) return null;
        return new org.json.JSONObject(EvLive.json(sApp, loc.getLatitude(), loc.getLongitude(), km));
    }

    private static double qd(Req r, String k) {
        try { return Double.parseDouble(String.valueOf(r.query.get(k))); } catch (Throwable t) { return Double.NaN; }
    }

    /**
     * GET  /api/evmap?lat&lng&km        → ตู้ชาร์จรอบจุด (ไม่ใส่ lat/lng = ตำแหน่ง GPS ของรถ · km ปริยาย 25 สูงสุด 80)
     * GET  /api/evmap/station?src=ea&id → รายละเอียดสถานี EA
     * POST /api/evmap/nav  lat,lng      → เปิด Google Maps นำทางบนจอรถ
     * ต่อเน็ตหลายแหล่ง/อ่าน GPS ได้นานถึง ~15 วิ → รันด้วยความสำคัญต่ำเหมือนงานกล้อง ไม่แย่ง CPU จากจอรถ
     */
    private static void evmap(Req r, String p, OutputStream out) throws Exception {
        int tid = android.os.Process.myTid(), old = android.os.Process.getThreadPriority(tid);
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            if (r.method.equals("GET") && p.equals("/api/evmap")) {
                double lat = qd(r, "lat"), lng = qd(r, "lng"), km = qd(r, "km");
                if (Double.isNaN(km)) km = 25;
                km = Math.max(1, Math.min(80, km));
                if (Double.isNaN(lat) || Double.isNaN(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) {
                    android.location.Location loc = NavHelper.location(sApp);
                    if (loc == null) { json(out, 409, "{\"error\":\"no_location\"}"); return; }
                    lat = loc.getLatitude(); lng = loc.getLongitude();
                }
                try { json(out, 200, EvLive.json(sApp, lat, lng, km)); }
                catch (Throwable t) { Log.w(TAG, "evmap", t); json(out, 500, "{\"error\":\"evmap\"}"); }
                return;
            }
            if (r.method.equals("GET") && p.equals("/api/evmap/station")) {
                if (!"ea".equals(r.query.get("src"))) { json(out, 400, "{\"error\":\"src\"}"); return; }
                try { json(out, 200, EvLive.detail(sApp, r.query.get("id"))); }
                catch (Throwable t) {
                    boolean bad = "bad_id".equals(t.getMessage());
                    json(out, bad ? 400 : 500, new org.json.JSONObject().put("error", bad ? "bad_id" : "detail").toString());
                }
                return;
            }
            if (r.method.equals("GET") && p.equals("/api/evmap/list")) {   // ข้อความสั้น ๆ ให้ `ex2 chargers` (เรียงสดว่างก่อน)
                try {
                    double km = qd(r, "km"); if (Double.isNaN(km)) km = 25;
                    org.json.JSONObject q = evQuery(Math.max(1, Math.min(80, km)));
                    if (q == null) { json(out, 409, "{\"error\":\"no_location\"}"); return; }
                    double lim = qd(r, "limit");
                    String txt = EvPick.list(EvPick.rank(q, "1".equals(r.query.get("available")), "1".equals(r.query.get("dc")), 0), Double.isNaN(lim) ? 8 : (int) Math.max(1, Math.min(30, lim)));
                    send(out, 200, "text/plain; charset=utf-8", txt.getBytes("UTF-8"), null);
                } catch (Throwable t) { Log.w(TAG, "evmap list", t); json(out, 500, "{\"error\":\"evmap\"}"); }
                return;
            }
            if (r.method.equals("POST") && p.equals("/api/evmap/pick")) {   // `ex2 charger-nav <id|nearest-available|nearest-dc>`
                try {
                    String which = String.valueOf(r.form.get("which"));
                    if (!which.matches("nearest-available|nearest-dc|[A-Za-z0-9_-]{1,64}")) { json(out, 400, "{\"error\":\"which\"}"); return; }
                    org.json.JSONObject q = evQuery(80);
                    if (q == null) { json(out, 409, "{\"error\":\"no_location\"}"); return; }
                    EvPick.Row row = EvPick.pick(q, which);
                    if (row == null) { json(out, 404, "{\"error\":\"no_station\"}"); return; }
                    boolean ok = NavHelper.navigate(sApp, new NavHelper.Place(row.lat, row.lng, row.name));
                    Log.i(TAG, "นำทางไปตู้ชาร์จ " + which + " → " + row.name + " " + ok);
                    json(out, ok ? 200 : 500, new org.json.JSONObject().put(ok ? "result" : "error", ok ? EvPick.line(row) : "maps").toString());
                } catch (Throwable t) { Log.w(TAG, "evmap pick", t); json(out, 500, "{\"error\":\"evmap\"}"); }
                return;
            }
            if (r.method.equals("POST") && p.equals("/api/evmap/nav")) {
                double lat, lng;
                try { lat = Double.parseDouble(r.form.get("lat")); lng = Double.parseDouble(r.form.get("lng")); }
                catch (Throwable t) { json(out, 400, "{\"error\":\"lat_lng\"}"); return; }
                if (Double.isNaN(lat) || Double.isNaN(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) { json(out, 400, "{\"error\":\"lat_lng\"}"); return; }
                boolean ok = NavHelper.navigate(sApp, new NavHelper.Place(lat, lng, "charger"));
                Log.i(TAG, "นำทางไปตู้ชาร์จจากเว็บ " + lat + "," + lng + " → " + ok);
                json(out, ok ? 200 : 500, ok ? "{\"ok\":true}" : "{\"error\":\"maps\"}");
                return;
            }
            json(out, 404, "{\"error\":\"not_found\"}");
        } finally {
            try { android.os.Process.setThreadPriority(old); } catch (Throwable ignored) {}   // thread ใน pool ใช้ซ้ำ
        }
    }

    private static String claudeInfo() {
        StringBuilder b = new StringBuilder("{");
        kv(b, "configured", ClaudeAgent.enabled(sApp));
        kv(b, "hint", ClaudeAgent.keyHint(sApp));
        b.append("\"usage\":").append(ClaudeAgent.usageThisMonth(sApp).toString());
        return b.append('}').toString();
    }

    // ---------- ข้อมูลรถ ----------

    private interface Job { String run(); }

    /** รันบนเธรด VHAL แล้วรอผล (สูงสุด 4 วิ) */
    private static String onVhal(final Job j) {
        final String[] res = new String[1];
        final CountDownLatch l = new CountDownLatch(1);
        Vhal.thread().post(new Runnable() {
            public void run() { try { res[0] = j.run(); } catch (Throwable t) { Log.w(TAG, "vhal job", t); } finally { l.countDown(); } }
        });
        try { l.await(4, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return res[0];
    }

    /** float ก่อน ไม่ได้ค่อย int (บางรหัสชนิดไม่ตรงเอกสาร) */
    private static Double num(int prop, int... areas) {
        Float f = Vhal.getFloat(sApp, prop, areas);
        if (f != null) return (double) f;
        Integer i = Vhal.getInt(sApp, prop, areas);
        return i == null ? null : (double) i;
    }

    /** ค่าสด/ทริปเป็น JSON ให้ ClaudeAgent ใช้ (เรียกนอกเธรด VHAL เท่านั้น — live() รอผลจากเธรด VHAL) */
    static String liveJson(Context c) { if (sApp == null) sApp = c.getApplicationContext(); return live(); }
    static String tripsJson(Context c) { if (sApp == null) sApp = c.getApplicationContext(); return trips(); }

    private static String live() {
        synchronized (WebDash.class) {
            if (sLiveJson != null && System.currentTimeMillis() - sLiveAt < 1000) return sLiveJson;
        }
        String j = onVhal(new Job() {
            public String run() {
                boolean car = Vhal.cpm(sApp) != null;
                Double spd = num(TripLog.SPEED, TripLog.GLOBAL);
                Integer gear = Vhal.getInt(sApp, TripLog.GEAR, TripLog.GLOBAL);
                Double soc = TripLog.socPct(sApp);
                Double odo = num(TripLog.ODO, TripLog.GLOBAL);
                Double range = num(RANGE, TripLog.GLOBAL);
                Double cons = num(AVG_CONS, TripLog.GLOBAL);
                Double pDrive = num(PWR_DRIVE, TripLog.GLOBAL);
                Double pBatt = num(PWR_BATT, TripLog.GLOBAL);
                Boolean ac = Vhal.getBool(sApp, Vhal.HVAC_AC_ON, Vhal.HVAC_AREAS);
                Float temp = Vhal.getFloat(sApp, Vhal.HVAC_TEMP, Vhal.TEMP_AREAS);
                Integer fan = Vhal.getInt(sApp, Vhal.HVAC_FAN, Vhal.HVAC_AREAS);
                StringBuilder b = new StringBuilder("{");
                kv(b, "car", car); kv(b, "now", System.currentTimeMillis());
                kv(b, "speed", spd == null ? null : Math.abs(spd)); kv(b, "gear", gear);
                kv(b, "soc", soc); kv(b, "odo", odo); kv(b, "range", range); kv(b, "cons", cons);
                kv(b, "pDrive", pDrive); kv(b, "pBatt", pBatt);
                kv(b, "ac", ac); kv(b, "temp", temp == null ? null : (double) temp); kv(b, "fan", fan);
                kv(b, "trip", TripLog.live());
                b.setLength(b.length() - 1);
                return b.append('}').toString();
            }
        });
        if (j == null) return "{\"car\":false,\"error\":\"timeout\"}";
        synchronized (WebDash.class) { sLiveJson = j; sLiveAt = System.currentTimeMillis(); }
        return j;
    }

    private static String trips() {
        List<Object> all = TripLog.readAll(sApp);
        double price = TripLog.price(sApp), cap = TripLog.capacity(sApp);
        StringBuilder b = new StringBuilder("{");
        kv(b, "price", (double) price); kv(b, "capacity", (double) cap);
        b.append("\"trips\":[");
        int n = 0;
        for (Object o : all) {
            if (!(o instanceof TripState.Trip)) continue;
            TripState.Trip t = (TripState.Trip) o;
            b.append('{');
            kv(b, "start", t.start); kv(b, "end", t.end); kv(b, "km", t.km);
            kv(b, "socStart", t.socStart < 0 ? null : t.socStart); kv(b, "socEnd", t.socEnd < 0 ? null : t.socEnd);
            kv(b, "maxKmh", t.maxKmh); kv(b, "avgKmh", t.avgKmh());
            kv(b, "kwh", TripState.kwh(t, cap)); kv(b, "cost", TripState.cost(t, cap, price)); kv(b, "manualCost", t.cost >= 0);
            b.setLength(b.length() - 1);
            b.append("},");
            n++;
        }
        if (n > 0) b.setLength(b.length() - 1);
        b.append("],\"charges\":[");
        n = 0;
        for (Object o : all) {
            if (!(o instanceof TripState.Charge)) continue;
            TripState.Charge c = (TripState.Charge) o;
            b.append('{'); kv(b, "at", c.at); kv(b, "from", c.from); kv(b, "to", c.to);
            b.setLength(b.length() - 1);
            b.append("},");
            n++;
        }
        if (n > 0) b.setLength(b.length() - 1);
        return b.append("]}").toString();
    }

    /** null = สำเร็จ · สั่งได้เฉพาะแอร์ ค่าถูกบีบให้อยู่ในช่วงที่ปลอดภัย */
    private static String hvac(final Map<String, String> f) {
        final Boolean ac = f.containsKey("ac") ? "1".equals(f.get("ac")) || "true".equals(f.get("ac")) : null;
        Float temp = null; Integer fan = null;
        try { if (f.containsKey("temp")) temp = Math.max(16f, Math.min(32f, Math.round(Float.parseFloat(f.get("temp")) * 2f) / 2f)); }
        catch (Throwable e) { return "bad_temp"; }
        try { if (f.containsKey("fan")) fan = Math.max(1, Math.min(7, Integer.parseInt(f.get("fan")))); }
        catch (Throwable e) { return "bad_fan"; }
        if (ac == null && temp == null && fan == null) return "nothing";
        final Float t = temp; final Integer fn = fan;
        String r = onVhal(new Job() {
            public String run() {
                if (Vhal.cpm(sApp) == null) return "no_car";
                boolean ok = true;
                if (ac != null) ok &= Vhal.setAc(sApp, ac);
                if (t != null) ok &= Vhal.setFloat(sApp, Vhal.HVAC_TEMP, t, Vhal.TEMP_AREAS);
                if (fn != null) ok &= Vhal.setInt(sApp, Vhal.HVAC_FAN, fn, Vhal.HVAC_AREAS);
                Log.i(TAG, "สั่งแอร์จากเว็บ ac=" + ac + " temp=" + t + " fan=" + fn + " → " + ok);
                return ok ? "" : "rejected";
            }
        });
        if (r == null) return "timeout";
        return r.isEmpty() ? null : r;
    }

    private static void csv(OutputStream out) throws Exception {
        File f = TripLog.file(sApp);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write("type,start,end,km,soc_start,soc_end,max_kmh,moving_ms,cost\n".getBytes("UTF-8"));
        if (f.exists()) {
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            in.close();
        }
        send(out, 200, "text/csv; charset=utf-8", b.toByteArray(), "attachment; filename=\"ex2-trips.csv\"");
    }

    // ---------- JSON / ส่ง ----------

    private static void kv(StringBuilder b, String k, Object v) {
        b.append('"').append(k).append("\":");
        if (v == null) b.append("null");
        else if (v instanceof Boolean || v instanceof Integer || v instanceof Long) b.append(v);
        else if (v instanceof Double) {
            double d = (Double) v;
            b.append(Double.isNaN(d) || Double.isInfinite(d) ? "null" : String.format(Locale.US, "%.3f", d));
        } else {
            b.append('"');
            for (char ch : v.toString().toCharArray()) {
                if (ch == '"' || ch == '\\') b.append('\\').append(ch);
                else if (ch < 0x20) b.append(String.format("\\u%04x", (int) ch));
                else b.append(ch);
            }
            b.append('"');
        }
        b.append(',');
    }

    // ---------- กล้องรอบคัน: ภาพนิ่ง / ดูสด / อัด (docs/19) ----------

    private static final java.util.concurrent.atomic.AtomicInteger sLiveGen = new java.util.concurrent.atomic.AtomicInteger();

    /** รถวิ่งเกิน 10 km/h → ห้ามเปิดหน้า 360° จากรีโมท (จะเด้งทับแผนที่คนขับ) · อ่านไม่ได้ = ถือว่าจอด */
    private static boolean moving() {
        try { return new org.json.JSONObject(live()).optDouble("speed", 0) > 10; } catch (Throwable t) { return false; }
    }

    /**
     * จอดจริง = มีรถ + ความเร็ว < 1 + เกียร์ P (4) · อ่านไม่ได้ = ไม่จอด (fail-closed)
     * ใช้กับทุกอย่างที่ "เปลี่ยนจอรถ" (เปิด 360°, สลับมุม, อัดหน้าจอ) — ถอย R / ติดไฟแดงเกียร์ D ห้ามเด้งอะไรทับจอ
     */
    private static boolean parked() {
        try {
            org.json.JSONObject j = new org.json.JSONObject(live());
            return j.optBoolean("car") && !j.isNull("speed") && j.optDouble("speed", 99) < 1 && j.optInt("gear", -1) == 4;
        } catch (Throwable t) { return false; }
    }

    /** ให้หน้า 360° ขึ้นจอ: ขึ้นอยู่แล้ว → ไม่ต้องสั่งซ้ำ/รอ · ไม่งั้นสั่งเปิดแล้วรอ (สูงสุด ~3 วิ) · false = ไม่ได้จอด P */
    private static boolean ensure360() throws Exception {
        AvmCapture.snapshot(320, 50, "all");
        if (AvmCapture.sVisible) return true;
        if (!parked()) return false;
        Camera.open360(sApp);
        for (int i = 0; i < 6; i++) {
            Thread.sleep(500);
            AvmCapture.snapshot(320, 50, "all");
            if (AvmCapture.sVisible) break;
        }
        return true;
    }

    /** งานกล้องทั้งหมดรันด้วยความสำคัญต่ำ (THREAD_PRIORITY_BACKGROUND) → จอรถ/แผนที่/คำสั่งอื่นได้ CPU ก่อนเสมอ */
    private static void avm(Req r, String p, OutputStream out) throws Exception {
        int tid = android.os.Process.myTid(), old = android.os.Process.getThreadPriority(tid);
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            sCors.set(Boolean.TRUE);   // แอป iPhone โหลดภาพข้าม origin → error ต้องมี CORS ด้วย ไม่งั้นอ่านข้อความผิดพลาดไม่ได้ (Fable M7)
            avmRoute(r, p, out);
        } finally {
            sCors.remove();
            try { android.os.Process.setThreadPriority(old); } catch (Throwable ignored) {}   // thread ใน pool ใช้ซ้ำกับคำสั่งอื่น
        }
    }

    private static void avmRoute(Req r, String p, OutputStream out) throws Exception {
        boolean get = r.method.equals("GET"), post = r.method.equals("POST");
        AvmCapture.ensure(sApp);
        if (get && (p.equals("/api/avm/snap") || p.equals("/api/avm/live")) && "1".equals(r.query.get("open"))) {
            if (!ensure360()) { json(out, 409, "{\"error\":\"moving\"}"); return; }
        }
        if (get && p.equals("/api/avm/base")) {
            // แอป iPhone โหลดหน้าเว็บจากไฟล์ในเครื่อง และส่ง fetch ผ่าน native เป็น "ข้อความ" → ภาพ/วิดีโอต้องโหลดตรงจาก
            // URL ของรถ · Host ที่ native ส่งมา = ที่อยู่ที่แอปใช้ต่อรถอยู่จริง (Wi-Fi :8088 หรือ Tailscale :8089) · BLE ไม่มี Host
            String host = r.headers.get("host");
            boolean ok = host != null && host.matches("[A-Za-z0-9.\\-]+(:[0-9]{1,5})?") && !host.startsWith("127.") && !host.startsWith("localhost");
            json(out, 200, new org.json.JSONObject().put("base", ok ? "http://" + host : org.json.JSONObject.NULL).toString());
            return;
        }
        if (get && p.equals("/api/avm/snap")) {
            byte[] j = AvmCapture.snapshot(qi(r, "w", 1280), qi(r, "q", 80), view(r));
            if (j == null) { json(out, 500, "{\"error\":\"screencap\"}"); return; }
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + j.length
                    + "\r\nX-Avm-Visible: " + (AvmCapture.sVisible ? 1 : 0)   // 0 = จอไม่ได้แสดงหน้า 360° (ภาพนี้ไม่ใช่กล้อง)
                    + "\r\nX-Avm-Mode: " + AvmCapture.sMode + "\r\nX-Avm-Ms: " + AvmCapture.sLastMs   // วินิจฉัย: ทางที่ใช้จับภาพ + เวลา
                    // หน้าในแอป iPhone เป็น file:// → fetch ข้ามต้นทาง ต้องมี CORS (ไม่มี cookie, token อยู่ใน ?t= อยู่แล้ว)
                    + "\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Expose-Headers: X-Avm-Visible"
                    + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            out.write(j);
            out.flush();
            return;
        }
        if (get && p.equals("/api/avm/live")) {
            int gen = sLiveGen.incrementAndGet();   // สายดูสดใหม่แทนที่สายเก่า (สลับมุม/เปิดซ้ำ) → ถือ thread ไม่เกิน 1 สาย
            // send buffer เล็ก → เน็ตไม่ทัน write จะค้างทันที → mjpeg ลดคุณภาพได้เร็ว (ไม่สะสมภาพเก่าค้างท่อหลายวินาที)
            if (r.sock != null) try { r.sock.setSendBufferSize(48 * 1024); r.sock.setTcpNoDelay(true); } catch (Throwable ignored) {}
            int lf = qi(r, "fps", 8), lw = qi(r, "w", 640), lq = qi(r, "q", 60);
            if (r.remote) { lf = Math.min(lf, 6); lw = Math.min(lw, 480); lq = Math.min(lq, 55); }   // Tailscale/เน็ตมือถือ: ~0.9 Mbit/s เหลือที่ให้คำสั่งอื่น
            mjpeg(out, lf, qi(r, "sec", 300), lw, lq, view(r), gen);
            return;
        }
        if (post && p.equals("/api/avm/rec")) {
            if ("0".equals(String.valueOf(r.form.get("on")))) { AvmCapture.stopRecord(); json(out, 200, AvmCapture.clips().toString()); return; }
            if (!parked()) { json(out, 409, "{\"error\":\"moving\"}"); return; }
            if (AvmCapture.recording()) { json(out, 409, "{\"error\":\"busy\"}"); return; }
            if (!"0".equals(String.valueOf(r.form.get("open"))) && !ensure360()) { json(out, 409, "{\"error\":\"moving\"}"); return; }
            int sec;
            try { sec = Integer.parseInt(String.valueOf(r.form.get("sec"))); } catch (Throwable t) { sec = 30; }
            String err = AvmCapture.startRecord(sec);
            if (err != null) { json(out, "busy".equals(err) ? 409 : 500, new org.json.JSONObject().put("error", err).toString()); return; }
            json(out, 200, AvmCapture.clips().toString());
            return;
        }
        if (post && p.equals("/api/avm/view")) {   // สลับมุมกล้องบนจอรถ (ยิงท่านิ้วให้ evsapp — AvmTouch)
            String v = String.valueOf(r.form.get("v"));
            // ปิด (แตะ X) ทำได้เสมอ = เอาหน้า 360° ออกจากจอคนขับ · เปิด/สลับมุม เฉพาะจอด P จริง
            if (!"close".equals(v) && !parked()) { json(out, 409, "{\"error\":\"moving\"}"); return; }
            if (!"close".equals(v) && !"0".equals(String.valueOf(r.form.get("open")))) ensure360();
            String err = AvmTouch.view(sApp, v);
            if (err != null) { json(out, "bad_view".equals(err) ? 400 : 409, new org.json.JSONObject().put("error", err).toString()); return; }
            Thread.sleep(400);   // ให้ evsapp วาดมุมใหม่ก่อนตอบ (ภาพถัดไปของผู้ใช้จะเป็นมุมใหม่)
            json(out, 200, new org.json.JSONObject().put("ok", true).put("mode3d", AvmCapture.is3d() == 1).toString());
            return;
        }
        if (get && p.equals("/api/avm/clips")) { json(out, 200, AvmCapture.clips().toString()); return; }
        if (get && p.equals("/api/avm/clip")) {
            File f = AvmCapture.clip(r.query.get("f"));
            if (f == null) { json(out, 404, "{\"error\":\"not_found\"}"); return; }
            sendFile(out, f, r.headers.get("range"), "video/mp4", "1".equals(r.query.get("dl")) ? f.getName() : null);
            return;
        }
        if (post && p.equals("/api/avm/del")) {
            boolean ok = AvmCapture.delete(String.valueOf(r.form.get("f")));
            json(out, ok ? 200 : 404, AvmCapture.clips().toString());
            return;
        }
        json(out, 404, "{\"error\":\"not_found\"}");
    }

    // ---------- กล้องติดรถ: เฟรมดิบ 4 กล้องจาก evsengine (ไม่ขึ้นจอ ใช้ได้แม้ขณะขับ — CarCam) ----------

    private static final java.util.concurrent.atomic.AtomicInteger sCamGen = new java.util.concurrent.atomic.AtomicInteger();

    private static void cam(Req r, String p, OutputStream out) throws Exception {
        int tid = android.os.Process.myTid(), old = android.os.Process.getThreadPriority(tid);
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            sCors.set(Boolean.TRUE);   // แอป iPhone โหลดภาพข้าม origin → error ต้องมี CORS ด้วย ไม่งั้นอ่านข้อความผิดพลาดไม่ได้ (Fable M7)
            camRoute(r, p, out);
        } finally {
            sCors.remove();
            try { android.os.Process.setThreadPriority(old); } catch (Throwable ignored) {}
        }
    }

    private static String camView(Req r) {
        String v = r.query.get("view");
        for (String c : CarCam.CAMS) if (c.equals(v)) return v;
        return "grid";
    }

    /** ให้มีเฟรมสด: ยังไม่รัน → เปิดแบบไม่อัด (ปิดเองเมื่อไม่มีคนใช้ 20 วิ) แล้วรอเฟรมแรก */
    private static boolean ensureCam() {
        CarCam.touch();
        if (!CarCam.camOn()) return false;   // รถดับ/หลับ กล้องปิด → ตอบทันที ไม่ต้องรอ
        if (!CarCam.running()) CarCam.start(sApp, false, 0);
        return CarCam.waitFrame(9000);
    }

    private static void camRoute(Req r, String p, OutputStream out) throws Exception {
        boolean get = r.method.equals("GET"), post = r.method.equals("POST");
        AvmCapture.ensure(sApp);
        boolean media = p.equals("/api/cam/snap") || p.equals("/api/cam/live") || p.equals("/api/cam/clip");
        if (media && r.sock == null) { json(out, 400, "{\"error\":\"need_http\"}"); return; }   // BLE สะสมทั้งก้อนในหน่วยความจำ
        String cors = "\r\nAccess-Control-Allow-Origin: *";
        if (get && (p.equals("/api/cam/status") || p.equals("/api/cam/clips"))) { json(out, 200, CarCam.clips().toString()); return; }
        if (post && p.equals("/api/cam/start")) {
            int fps;
            try { fps = Integer.parseInt(String.valueOf(r.form.get("fps"))); } catch (Throwable t) { fps = 0; }
            String err = CarCam.start(sApp, !"0".equals(String.valueOf(r.form.get("rec"))), fps);
            if (err != null) { json(out, 500, new org.json.JSONObject().put("error", err).toString()); return; }
            json(out, 200, CarCam.status().toString());
            return;
        }
        if (post && p.equals("/api/cam/stop")) {
            if ("1".equals(String.valueOf(r.form.get("recOnly")))) CarCam.stopRec(); else CarCam.stop();
            json(out, 200, CarCam.status().toString());
            return;
        }
        if (post && p.equals("/api/cam/lock")) {   // ล็อก = ไม่ถูกลบอัตโนมัติ · f=current = ไฟล์ที่กำลังอัด
            String f = String.valueOf(r.form.get("f"));
            boolean on = !"0".equals(String.valueOf(r.form.get("on")));
            boolean ok = "current".equals(f) ? CarCam.lockCurrent() : CarCam.setLocked(CarCam.clip(f), on) != null;
            if (!ok) { json(out, 404, "{\"error\":\"not_found\"}"); return; }
            json(out, 200, CarCam.clips().toString());
            return;
        }
        if (post && p.equals("/api/cam/tg")) {   // ถ่ายแล้วส่งเข้า Telegram (use case 1 ของ Fable)
            String v = "grid", fv = r.form.get("view");
            for (String c : CarCam.CAMS) if (c.equals(fv)) v = c;
            String err = CarCam.sendTelegram(sApp, v);
            json(out, err == null ? 200 : 503, err == null ? "{\"ok\":true}" : new org.json.JSONObject().put("error", "tg").put("message", err).toString());
            return;
        }
        if (post && p.equals("/api/cam/auto")) {
            CarCam.prefs(sApp).edit().putBoolean(CarCam.PREF_AUTO, "1".equals(String.valueOf(r.form.get("on")))).apply();
            json(out, 200, CarCam.status().toString());
            return;
        }
        if (get && p.equals("/api/cam/snap")) {
            byte[] j = ensureCam() ? CarCam.jpeg(camView(r), Math.max(160, Math.min(5120, qi(r, "w", 1536))), qi(r, "q", 80)) : null;
            if (j == null) { json(out, 503, new org.json.JSONObject().put("error", "no_frame").put("status", CarCam.status()).toString()); return; }
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + j.length + cors
                    + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            out.write(j);
            out.flush();
            return;
        }
        if (get && p.equals("/api/cam/live")) {
            int gen = sCamGen.incrementAndGet();
            if (r.sock != null) try { r.sock.setSendBufferSize(48 * 1024); r.sock.setTcpNoDelay(true); } catch (Throwable ignored) {}
            int fps = Math.max(1, Math.min(10, qi(r, "fps", 5))), w = qi(r, "w", 960), q = qi(r, "q", 60);
            if (r.remote) { fps = Math.min(fps, 5); w = Math.min(w, 640); q = Math.min(q, 55); }   // Tailscale: เหลือแบนด์วิดท์ให้คำสั่งอื่น
            if (!ensureCam()) { json(out, 503, new org.json.JSONObject().put("error", "no_frame").put("status", CarCam.status()).toString()); return; }
            String view = camView(r);
            long end = System.currentTimeMillis() + Math.max(5, Math.min(600, qi(r, "sec", 300))) * 1000L;
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=ex2frame" + cors
                    + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            while (System.currentTimeMillis() < end && sCamGen.get() == gen && CarCam.running()) {
                long t0 = System.currentTimeMillis();
                CarCam.touch();
                byte[] j = CarCam.jpeg(view, w, q);
                if (j != null) {
                    out.write(("--ex2frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + j.length + "\r\n\r\n").getBytes("UTF-8"));
                    out.write(j);
                    out.write("\r\n".getBytes("UTF-8"));
                    out.flush();
                }
                long left = 1000 / fps - (System.currentTimeMillis() - t0);
                if (left > 0) Thread.sleep(left);
            }
            return;
        }
        if (get && p.equals("/api/cam/clip")) {
            File f = CarCam.clip(r.query.get("f"));
            if (f == null) { json(out, 404, "{\"error\":\"not_found\"}"); return; }
            sendFile(out, f, r.headers.get("range"), "video/mp4", "1".equals(r.query.get("dl")) ? f.getName() : null);
            return;
        }
        if (post && p.equals("/api/cam/del")) {
            File f = CarCam.clip(String.valueOf(r.form.get("f")));
            if (f != null && f.getName().endsWith("_lock.mp4")) { json(out, 409, "{\"error\":\"locked\"}"); return; }   // ปลดล็อกก่อน
            boolean ok = f != null && f.delete();
            json(out, ok ? 200 : 404, CarCam.clips().toString());
            return;
        }
        json(out, 404, "{\"error\":\"not_found\"}");
    }

    // ---------- ภาพ AI สด: แอป perception (กล้องหน้า → YOLO → กล่อง+ระยะ) เสิร์ฟที่ 127.0.0.1:47811 · ที่นี่แค่ proxy ให้มือถือ/Tailscale ----------

    private static final java.util.concurrent.atomic.AtomicInteger sAiGen = new java.util.concurrent.atomic.AtomicInteger();

    private static void ai(Req r, String p, OutputStream out) throws Exception {
        int tid = android.os.Process.myTid(), old = android.os.Process.getThreadPriority(tid);
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            sCors.set(Boolean.TRUE);
            aiRoute(r, p, out);
        } finally {
            sCors.remove();
            try { android.os.Process.setThreadPriority(old); } catch (Throwable ignored) {}
        }
    }

    private static void aiRoute(Req r, String p, OutputStream out) throws Exception {
        boolean get = r.method.equals("GET");
        if (get && p.equals("/api/ai/status")) {
            org.json.JSONObject o = new org.json.JSONObject().put("tap", LiveTap.status());
            String s = LiveTap.perceptionGet("/status", 2000);
            org.json.JSONObject ai = null;
            try { ai = s == null ? null : new org.json.JSONObject(s); } catch (Throwable ignored) {}
            o.put("ai", ai == null ? org.json.JSONObject.NULL : ai);
            if (ai == null) o.put("error", "perception_down");
            json(out, 200, o.toString());
            return;
        }
        if (get && p.equals("/api/ai/live.mjpg")) {
            if (r.sock == null) { json(out, 400, "{\"error\":\"need_http\"}"); return; }
            int gen = sAiGen.incrementAndGet();
            try { r.sock.setSendBufferSize(64 * 1024); r.sock.setTcpNoDelay(true); } catch (Throwable ignored) {}
            int fps = Math.max(1, Math.min(5, qi(r, "fps", 4))), q = Math.max(30, Math.min(90, qi(r, "q", 70)));
            int sec = Math.max(5, Math.min(600, qi(r, "sec", 300)));
            if (r.remote) { fps = Math.min(fps, 3); q = Math.min(q, 60); }   // Tailscale: เหลือแบนด์วิดท์ให้คำสั่งอื่น
            Socket up = new Socket();
            try {
                up.connect(new java.net.InetSocketAddress("127.0.0.1", 47811), 2000);
                up.setSoTimeout(6000);   // perception ส่งภาพซ้ำทุก ≤ 1 วิแม้หยุดชั่วคราว → เงียบ 6 วิ = ตาย
                up.getOutputStream().write(("GET /live.mjpg?fps=" + fps + "&q=" + q + "&sec=" + sec + " HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n").getBytes("UTF-8"));
                InputStream in = new java.io.BufferedInputStream(up.getInputStream(), 16 * 1024);
                ByteArrayOutputStream hb = new ByteArrayOutputStream();
                int c, st = 0;
                while (st < 4 && hb.size() < 4096 && (c = in.read()) != -1) {
                    hb.write(c);
                    st = (c == '\r' && (st == 0 || st == 2)) ? st + 1 : (c == '\n' && (st == 1 || st == 3)) ? st + 1 : 0;
                }
                String head = hb.toString("UTF-8"), type = null;
                String[] hl = head.split("\r\n");
                for (String ln : hl) if (ln.toLowerCase(Locale.US).startsWith("content-type:")) type = ln.substring(13).trim();
                if (st < 4 || !hl[0].startsWith("HTTP/1.") || !hl[0].contains(" 200") || type == null || !type.startsWith("multipart/")) {
                    json(out, 503, "{\"error\":\"perception_down\"}");
                    return;
                }
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nAccess-Control-Allow-Origin: *"
                        + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                long end = System.currentTimeMillis() + sec * 1000L;
                byte[] buf = new byte[16 * 1024];
                for (int n; System.currentTimeMillis() < end && sAiGen.get() == gen && (n = in.read(buf)) > 0; ) { out.write(buf, 0, n); out.flush(); }
            } catch (java.io.IOException e) {
                if (!up.isConnected()) json(out, 503, "{\"error\":\"perception_down\"}");
            } finally { closeQuiet(up); }
            return;
        }
        json(out, 404, "{\"error\":\"not_found\"}");
    }

    /** MJPEG (multipart/x-mixed-replace) — ใช้ใน <img> ได้ และโปรแกรมอื่นดึงเฟรมไปทำต่อได้ · จบเองเมื่อครบ sec หรือคนดูปิด */
    private static String view(Req r) {
        String v = r.query.get("view");
        return "all".equals(v) || "front".equals(v) || "top".equals(v) ? v : "cam";
    }

    /**
     * MJPEG แบบ "ไม่รบกวน": ปรับตัวเองตามเน็ตและสถานะรถ
     * - เน็ตช้า (ส่งเฟรมนานกว่าช่วงเฟรม) → ลดขนาด/คุณภาพทีละขั้น · เน็ตโล่งนาน ๆ → ค่อยเพิ่มกลับ (ไม่เกินที่ขอ)
     *   กันสตรีมกินแบนด์วิดท์จนคำสั่งอื่นจากมือถือ (แอร์ ฯลฯ) ต้องรอคิว — โดยเฉพาะผ่าน Tailscale/เน็ตมือถือ
     * - จอไม่ได้แสดงหน้า 360° (ส่วนใหญ่ = กำลังขับ ดูแผนที่อยู่) → เหลือ 1 fps
     * - รถวิ่ง > 10 km/h → ไม่เกิน 5 fps
     */
    private static void mjpeg(OutputStream out, int fps, int sec, int w, int q, String view, int gen) throws Exception {
        fps = Math.max(1, Math.min(15, fps));
        sec = Math.max(5, Math.min(600, sec));
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=ex2frame\r\n"
                + "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
        long end = System.currentTimeMillis() + sec * 1000L, notVisibleSince = 0, movingAt = 0;
        boolean moving = false;
        int level = 0, slow = 0, fast = 0;   // level 0 = ตามที่ขอ · 1..3 = ลดลงทีละขั้น
        while (System.currentTimeMillis() < end && sLiveGen.get() == gen) {
            long t0 = System.currentTimeMillis();
            if (t0 - movingAt > 3000) { moving = moving(); movingAt = t0; }
            int f = moving ? Math.min(fps, 5) : fps;
            if (notVisibleSince > 0 && t0 - notVisibleSince > 5000) f = 1;
            long gap = 1000 / f;
            int lw = Math.max(320, (int) (w * Math.pow(0.75, level))), lq = Math.max(35, q - 10 * level);
            byte[] j = AvmCapture.snapshot(lw, lq, view);
            if (j != null) {
                if (AvmCapture.sVisible) notVisibleSince = 0; else if (notVisibleSince == 0) notVisibleSince = t0;
                long tw = System.currentTimeMillis();
                out.write(("--ex2frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + j.length
                        + "\r\nX-Avm-Visible: " + (AvmCapture.sVisible ? 1 : 0) + "\r\n\r\n").getBytes("UTF-8"));
                out.write(j);
                out.write("\r\n".getBytes("UTF-8"));
                out.flush();
                long wrote = System.currentTimeMillis() - tw;   // TCP เต็ม = write ค้าง → เน็ตไม่พอ
                if (wrote > gap) { fast = 0; if (++slow >= 3 && level < 3) { level++; slow = 0; } }
                else if (wrote < gap / 4) { slow = 0; if (++fast >= 30 && level > 0) { level--; fast = 0; } }
            }
            long left = gap - (System.currentTimeMillis() - t0);
            if (left > 0) Thread.sleep(left);
        }
    }

    /** ส่งไฟล์แบบสตรีม + รองรับ Range (Safari/iPhone เล่น <video> ต้องได้ 206) */
    private static void sendFile(OutputStream out, File f, String range, String type, String dlName) throws Exception {
        long len = f.length(), start = 0, end = len - 1;
        boolean part = false;
        if (range != null && range.startsWith("bytes=")) {
            try {
                String[] se = range.substring(6).split(",")[0].trim().split("-", -1);
                if (se[0].isEmpty()) start = Math.max(0, len - Long.parseLong(se[1]));
                else {
                    start = Long.parseLong(se[0]);
                    if (se.length > 1 && !se[1].isEmpty()) end = Math.min(len - 1, Long.parseLong(se[1]));
                }
                part = true;
            } catch (Throwable ignored) { start = 0; end = len - 1; part = false; }
            if (start > end || start >= len) {
                out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + len + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                out.flush();
                return;
            }
        }
        long n = end - start + 1;
        StringBuilder h = new StringBuilder(part ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(n).append("\r\n");
        h.append("Accept-Ranges: bytes\r\n");
        if (part) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n");
        if (dlName != null) h.append("Content-Disposition: attachment; filename=\"").append(dlName).append("\"\r\n");
        h.append("Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n");
        out.write(h.toString().getBytes("UTF-8"));
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
        try {
            raf.seek(start);
            byte[] buf = new byte[65536];
            long left = n;
            int k;
            while (left > 0 && (k = raf.read(buf, 0, (int) Math.min(buf.length, left))) > 0) { out.write(buf, 0, k); left -= k; }
        } finally { raf.close(); }
        out.flush();
    }

    static int qi(Req r, String k, int dflt) {
        try { return Integer.parseInt(String.valueOf(r.query.get(k))); } catch (Throwable t) { return dflt; }
    }
    private static void json(OutputStream out, int code, String body) throws Exception {
        send(out, code, "application/json; charset=utf-8", body.getBytes("UTF-8"), null);
    }

    private static final ThreadLocal<Boolean> sCors = new ThreadLocal<Boolean>();

    private static void send(OutputStream out, int code, String type, byte[] body, String disposition) throws Exception {
        String reason = code == 200 ? "OK" : code == 401 ? "Unauthorized" : code == 403 ? "Forbidden" : code == 404 ? "Not Found"
                : code == 409 ? "Conflict" : code == 429 ? "Too Many Requests" : code == 500 ? "Internal Server Error"
                : code == 503 ? "Service Unavailable" : "Bad Request";
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(body.length).append("\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("X-Content-Type-Options: nosniff\r\n");
        h.append("X-Frame-Options: DENY\r\n");
        h.append("Referrer-Policy: no-referrer\r\n");
        if (Boolean.TRUE.equals(sCors.get())) h.append("Access-Control-Allow-Origin: *\r\n");
        if (disposition != null) h.append("Content-Disposition: ").append(disposition).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    private static void closeQuiet(Socket s) { try { s.close(); } catch (Throwable ignored) {} }
}
