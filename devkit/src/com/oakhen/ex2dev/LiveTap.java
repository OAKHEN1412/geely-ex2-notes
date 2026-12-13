package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * "ก๊อกเฟรมดิบ" ให้แอป AI ในเครื่อง (com.oakhen.perception) — TCP 127.0.0.1:47810 เท่านั้น
 *
 * โปรโตคอล (ทุกบรรทัดจบด้วย \n):
 *   client → "EX2LIVE 1 -"                  ยืนยันตัว: ผ่านเฉพาะ uid ของปลายทาง (ดูจาก /proc/net/tcp* แถว ESTABLISHED) = uid ของแอป perception
 *                                           (field key ยังมีในสาย แต่ถูกเมิน · ไม่มีไฟล์ key แล้ว · หา uid ไม่ได้ = ปฏิเสธ) · ต้องส่งครบใน 2 วิ
 *   server → {"ok":true,"proto":1,"auth":"uid","w":1280,"h":800,"fmt":"yuyv422","cams":[...]}   หรือ {"ok":false,"error":"auth"} แล้วปิด
 *   client → "GET <cam 0..3> <ts เฟรมล่าสุดที่ได้ไปแล้ว>"   (ไม่มี = 0 = หน้า, 0)
 *   client → "GET -1 <ts>"                  header-only: ตอบหัว JSON ปกติ (ts=0, cam=-1, state="header", gear, speed, pdc, len=0) ไม่มี payload
 *                                           และ ไม่แตะ CarCam (ไม่ touch/start) → ใช้ poll เกียร์/ความเร็วเฉย ๆ ได้โดยไม่เปิดกล้อง
 *                                           gear/speed เป็น null ถ้าอ่านล่าสุดเก่ากว่า 1.5 วิ (ผู้รับต้องถือว่าไม่ปลอดภัย)
 *   server → หัว JSON 1 บรรทัด {"ts","seq","cam","w","h","fmt","state","gear","speed","pdc":{"front","rear"},"len"} แล้วตามด้วย len ไบต์ YUYV
 *            state ≠ "ok" (reverse / yield / cam_off / no_frame / header) → len = 0 (ยังได้ gear/speed/pdc ทุกครั้ง)
 *            fail-closed: cam ≥ 0 จะไม่ touch/start CarCam และไม่ส่งภาพ (state "reverse") เมื่อเกียร์ไม่รู้/เก่า > 1.5 วิ/เป็น R
 *            และ (state "yield") เมื่อความเร็วไม่รู้/เก่า/< 12 km/h หรือจอ 360 (VIDEO_REQUEST_AVM ≠ 0) เปิดอยู่
 *   client → "BYE"
 * ความปลอดภัยถอยหลัง: เกียร์ R ไม่ส่งภาพเลย (CarCam หยุดอ่านเองอยู่แล้ว ไม่ dump → ภาพถอยหลังไม่สะดุด)
 * ภาระ: client ดึงเองทีละเฟรม (perception ≤ 4 fps) · ทุกคำขอภาพที่ผ่านเงื่อนไขความปลอดภัย = CarCam.touch() (เปิดแบบไม่อัดถ้ายังไม่รัน) · เธรดทั้งหมด BACKGROUND
 */
final class LiveTap {
    static final String TAG = "EX2LiveTap";
    static final int PORT = 47810;
    static final String PREF = "live_ai";                     // สวิตช์ฟีเจอร์ · ค่าเริ่มปิด (9 ธ.ค. ผู้ใช้ถอดแอป AI ออก — หนักรถ)
    static final String PKG = "com.oakhen.perception";
    static final File OLD_KEY_FILE = new File("/sdcard/EX2DASH/live.key");   // เลิกใช้แล้ว · ลบทิ้งตอนเริ่ม
    static final long CAR_STALE_MS = 1500;
    static final double MIN_KMH = 12.0;
    private static final int MAX_PENDING = 4;
    private static final long HELLO_MS = 2000, WRITE_STALL_MS = 3000;
    static final int PDC_NEAREST = 0x2140a669, PDC_FRONT = 5, PDC_REAR = 6;   // cm · 511 = ไม่มีสิ่งกีดขวาง · 65535 = ใช้ไม่ได้
    private static final int MAX_CLIENTS = 2, SEG_BYTES = CarCam.SEG * CarCam.RH * 2;

    private static Context sApp;
    private static ServerSocket sServer;
    private static final AtomicInteger sClients = new AtomicInteger(), sPending = new AtomicInteger();
    private static final ConcurrentHashMap<Socket, WebDash.WatchedOut> sActive = new ConcurrentHashMap<Socket, WebDash.WatchedOut>();
    private static Thread sWatchdog;
    private static volatile long sServed, sLastReqAt, sLastStartTry;
    private static volatile String sErr, sLastAuth;
    // ค่ารถล่าสุด (อ่านทุก 500 ms ขณะมี client)
    private static volatile Integer sGear, sPdcF, sPdcR;
    private static volatile Double sSpeed;
    private static volatile long sCarAt, sGearAt, sSpeedAt;
    private static Thread sCarThread;

    private LiveTap() {}

    static synchronized void boot(Context c) {
        sApp = c.getApplicationContext();
        if (!Prefs.get(sApp, PREF, false)) { Log.i(TAG, "ปิดอยู่ (pref " + PREF + ")"); return; }
        if (sServer != null) return;
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 4);
            sServer = ss;
        } catch (Throwable t) { sErr = "bind: " + t.getMessage(); Log.w(TAG, "เปิดพอร์ตไม่ได้", t); return; }
        try { OLD_KEY_FILE.delete(); } catch (Throwable ignored) {}   // เศษจากรุ่นเก่า
        Thread t = new Thread(new Runnable() { public void run() { acceptLoop(); } }, "ex2-livetap");
        t.setDaemon(true);
        t.start();
        Log.i(TAG, "รอแอป AI ที่ 127.0.0.1:" + PORT);
    }

    /** เปิด/ปิดตาม pref (เผื่อหน้าตั้งค่า/คำสั่งในอนาคต) */
    static synchronized void apply(Context c) {
        sApp = c.getApplicationContext();
        if (Prefs.get(sApp, PREF, false)) boot(sApp);
        else if (sServer != null) { try { sServer.close(); } catch (Throwable ignored) {} sServer = null; }
    }

    static JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("on", sServer != null).put("port", PORT).put("clients", sClients.get()).put("served", sServed)
             .put("gear", sGear == null ? JSONObject.NULL : sGear).put("auth", sLastAuth == null ? JSONObject.NULL : sLastAuth);
            if (sLastReqAt > 0) o.put("lastReqAgoMs", System.currentTimeMillis() - sLastReqAt);
            if (sErr != null) o.put("error", sErr);
        } catch (Throwable ignored) {}
        return o;
    }

    private static void acceptLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        ServerSocket ss = sServer;
        while (ss != null && !ss.isClosed()) {
            try {
                final Socket s = ss.accept();
                if (sPending.get() >= MAX_PENDING) { closeQuiet(s); continue; }   // กันถือ thread ด้วยการต่อค้างไม่ยืนยันตัว
                sPending.incrementAndGet();
                Thread t = new Thread(new Runnable() { public void run() {
                    boolean[] counted = {false};
                    try { serve(s, counted); } finally { sPending.decrementAndGet(); if (counted[0]) sClients.decrementAndGet(); sActive.remove(s); closeQuiet(s); }
                } }, "ex2-livetap-c");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                if (!ss.isClosed()) { sErr = "accept: " + t.getMessage(); try { Thread.sleep(1000); } catch (InterruptedException e) { return; } }
            }
        }
    }

    private static void serve(Socket s, boolean[] counted) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        try {
            s.setSoTimeout((int) HELLO_MS);  // ช่วง hello: เส้นตายแข็ง 2 วิ (readLine ตรวจเวลารวมด้วย กันส่งทีละ byte)
            s.setTcpNoDelay(true);
            s.setSendBufferSize(512 * 1024);
            InputStream in = new BufferedInputStream(s.getInputStream(), 512);
            WebDash.WatchedOut wo = new WebDash.WatchedOut(s.getOutputStream());
            sActive.put(s, wo);
            startWatchdog();
            OutputStream out = new BufferedOutputStream(wo, 64 * 1024);
            String hello = readLine(in, System.currentTimeMillis() + HELLO_MS);
            String[] h = hello == null ? new String[0] : hello.trim().split(" ");
            if (h.length < 2 || !"EX2LIVE".equals(h[0])) { line(out, "{\"ok\":false,\"error\":\"proto\"}"); return; }
            String how = auth(s);
            sLastAuth = how == null ? "rejected" : how;
            if (how == null) { Log.w(TAG, "ปฏิเสธ client port " + s.getPort()); line(out, "{\"ok\":false,\"error\":\"auth\"}"); return; }
            if (sClients.incrementAndGet() > MAX_CLIENTS) { sClients.decrementAndGet(); line(out, "{\"ok\":false,\"error\":\"busy\"}"); return; }
            counted[0] = true;
            s.setSoTimeout(30000);           // ยืนยันตัวแล้ว: client เงียบ 30 วิ → ปิด
            startCarPoll();
            readCarSync();                   // อ่านเกียร์/ความเร็วสดก่อนตอบ client แรกเสมอ (ไม่พึ่งแค่ poll แบบ async)
            JSONObject ok = new JSONObject().put("ok", true).put("proto", 1).put("auth", how).put("w", CarCam.SEG).put("h", CarCam.RH)
                    .put("fmt", "yuyv422").put("cams", new org.json.JSONArray(java.util.Arrays.asList(CarCam.CAMS)));
            line(out, ok.toString());
            Log.i(TAG, "client ต่อแล้ว (" + how + ")");
            byte[] buf = new byte[SEG_BYTES];
            String req;
            while ((req = readLine(in)) != null) {
                String[] q = req.trim().split(" ");
                if (q.length == 0 || "BYE".equals(q[0])) break;
                if (!"GET".equals(q[0])) { line(out, "{\"state\":\"bad_request\",\"len\":0}"); continue; }
                int cam = q.length > 1 ? parseInt(q[1], 0) : 0;
                if (cam != -1 && (cam < 0 || cam >= CarCam.CAMS.length)) cam = 0;
                long since = q.length > 2 ? parseLong(q[2], 0) : 0;
                sLastReqAt = System.currentTimeMillis();
                respond(out, cam, since, buf);
            }
        } catch (java.net.SocketTimeoutException e) {
            Log.i(TAG, "client เงียบ → ปิด");
        } catch (Throwable t) {
            Log.i(TAG, "client หลุด: " + t);
        }
    }

    private static void respond(OutputStream out, int cam, long since, byte[] buf) throws Exception {
        long ts = 0;
        String state;
        if (System.currentTimeMillis() - Math.min(sGearAt, sSpeedAt) > CAR_STALE_MS) readCarSync();   // poll เก่า → อ่านสดตอนนี้
        if (cam < 0) state = "header";                      // header-only: ไม่แตะ CarCam
        else if ((state = unsafe()) != null) { /* reverse | yield — ไม่ touch/start CarCam */ }
        else {
            CarCam.touch();
            if (!CarCam.camOn()) state = "cam_off";
            else {
                long now = System.currentTimeMillis();
                if (!CarCam.running() && now - sLastStartTry > 10000) { sLastStartTry = now; CarCam.start(sApp, false, 0); }
                // รอเฟรมที่ใหม่กว่าที่ client มีแล้ว (สูงสุด 1.5 วิ) · CarCam ~5 fps · ระหว่างรอเช็กเกียร์ทุก 40 ms (ถูก)
                long end = now + 1500;
                while (CarCam.latestAt() <= since && System.currentTimeMillis() < end && gearUnsafe() == null) Thread.sleep(40);
                state = unsafe();                            // เช็กเต็ม (ความเร็ว/AVM ด้วย) อีกครั้งก่อนหยิบเฟรม
                if (state == null) {
                    ts = CarCam.copyCam(cam, buf);
                    state = gearUnsafe() != null ? "reverse" : ts > 0 ? "ok" : "no_frame";
                }
                if (!"ok".equals(state)) ts = 0;
            }
        }
        Integer g = freshGear(); Double v = freshSpeed();
        JSONObject hd = new JSONObject();
        hd.put("ts", ts).put("seq", CarCam.frameCount()).put("cam", cam).put("w", CarCam.SEG).put("h", CarCam.RH).put("fmt", "yuyv422")
          .put("state", state).put("gear", g == null ? JSONObject.NULL : g).put("speed", v == null ? JSONObject.NULL : v)
          .put("pdc", new JSONObject().put("front", sPdcF == null ? JSONObject.NULL : sPdcF).put("rear", sPdcR == null ? JSONObject.NULL : sPdcR))
          .put("len", ts > 0 ? buf.length : 0);
        line(out, hd.toString());
        if (ts > 0) { out.write(buf); sServed++; }
        out.flush();
    }

    private static Integer freshGear() { Integer g = sGear; return g != null && System.currentTimeMillis() - sGearAt <= CAR_STALE_MS ? g : null; }
    private static Double freshSpeed() { Double v = sSpeed; return v != null && System.currentTimeMillis() - sSpeedAt <= CAR_STALE_MS ? v : null; }

    /** เกียร์ไม่รู้/เก่า/R หรือ CarCam หยุดเพราะถอย → "reverse" (fail-closed) · ปลอดภัย → null */
    private static String gearUnsafe() {
        Integer g = freshGear();
        return g == null || g == 2 || CarCam.pausedR() ? "reverse" : null;
    }

    /** ห้ามแตะกล้อง/ส่งภาพ: เกียร์ (ดูบน) · ความเร็วไม่รู้/เก่า/< 12 km/h · จอ 360 (VIDEO_REQUEST_AVM ไม่ว่างและ ≠ "0") → "yield" */
    private static String unsafe() {
        String r = gearUnsafe();
        if (r != null) return r;
        Double v = freshSpeed();
        if (v == null || v < MIN_KMH) return "yield";
        String avm = CarCam.sysprop("VIDEO_REQUEST_AVM");
        if (avm != null && avm.trim().length() > 0 && !"0".equals(avm.trim())) return "yield";
        return null;
    }

    // ---------------- ค่ารถ: เกียร์ ความเร็ว เรดาร์ (อ่านบนเธรด VHAL ทุก 500 ms ขณะมี client) ----------------

    private static synchronized void startCarPoll() {
        if (sCarThread != null && sCarThread.isAlive()) return;
        sCarThread = new Thread(new Runnable() { public void run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            while (sClients.get() > 0) {
                try { readCar(); Thread.sleep(500); } catch (InterruptedException e) { return; } catch (Throwable t) { Log.w(TAG, "car", t); }
            }
        } }, "ex2-livetap-car");
        sCarThread.setDaemon(true);
        sCarThread.start();
    }

    /** อ่านสดแบบ block (≤ 2 วิ) */
    private static void readCarSync() { try { readCar(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }

    private static void readCar() throws InterruptedException {
        final CountDownLatch l = new CountDownLatch(1);
        Vhal.thread().post(new Runnable() { public void run() {
            try {
                Integer gr = Vhal.getInt(sApp, TripLog.GEAR, TripLog.GLOBAL);
                sGear = gr;
                if (gr != null) sGearAt = System.currentTimeMillis();
                Double kmh = null;
                Float f = Vhal.getFloat(sApp, TripLog.SPEED, TripLog.GLOBAL);
                if (f != null) kmh = (double) Math.abs(f);
                else { Integer i = Vhal.getInt(sApp, TripLog.SPEED_DISP, TripLog.GLOBAL); if (i != null) kmh = Math.abs(i) / 18.0; }
                sSpeed = kmh == null ? null : Math.round(kmh * 10) / 10.0;
                if (kmh != null) sSpeedAt = System.currentTimeMillis();
                sPdcF = pdc(Vhal.getInt(sApp, PDC_NEAREST, PDC_FRONT));
                sPdcR = pdc(Vhal.getInt(sApp, PDC_NEAREST, PDC_REAR));
                sCarAt = System.currentTimeMillis();
            } catch (Throwable t) { Log.w(TAG, "vhal", t); }
            finally { l.countDown(); }
        } });
        l.await(2, TimeUnit.SECONDS);
    }

    /** 65535 = ใช้ไม่ได้ → null · 511 = ไม่มีสิ่งกีดขวาง (ส่งตามจริง ผู้รับตีความเอง) */
    static Integer pdc(Integer v) { return v == null || v < 0 || v == 65535 ? null : v; }

    // ---------------- ยืนยันตัว ----------------

    /** "uid" / null = ปฏิเสธ (ไม่มีทางสำรอง: หา uid ไม่ได้ = ปฏิเสธ) */
    private static String auth(Socket s) {
        int want = -1;
        try { want = sApp.getPackageManager().getPackageUid(PKG, 0); } catch (Throwable ignored) {}
        Integer got = peerUid(s.getPort(), PORT);
        if (got == null) return null;
        if (want >= 0 && got == want) return "uid";
        if (got == android.os.Process.myUid()) return "uid";   // ตัวเอง (ทดสอบ)
        return null;
    }

    /** uid เจ้าของ socket ฝั่ง client (local port = peerPort, remote port = serverPort) จาก /proc/net/tcp6 + tcp · null = หาไม่เจอ/อ่านไม่ได้ */
    static Integer peerUid(int peerPort, int serverPort) {
        for (String f : new String[]{"/proc/net/tcp6", "/proc/net/tcp"}) {
            BufferedReader r = null;
            try {
                r = new BufferedReader(new FileReader(f), 8192);
                Integer u = findUid(r, peerPort, serverPort);
                if (u != null) return u;
            } catch (Throwable ignored) {
            } finally { try { if (r != null) r.close(); } catch (Throwable ignored) {} }
        }
        return null;
    }

    /** แยกจาก peerUid เพื่อทดสอบ: แถว "sl local rem st ... uid" (st ต้อง 01 = ESTABLISHED) · ที่อยู่เป็น HEX:PORT */
    static Integer findUid(BufferedReader r, int localPort, int remPort) throws java.io.IOException {
        String ln;
        String lp = String.format(Locale.US, ":%04X", localPort), rp = String.format(Locale.US, ":%04X", remPort);
        while ((ln = r.readLine()) != null) {
            String[] c = ln.trim().split("\\s+");
            if (c.length < 8 || !"01".equals(c[3]) || !c[1].endsWith(lp) || !c[2].endsWith(rp)) continue;   // เฉพาะ ESTABLISHED
            try { return Integer.parseInt(c[7]); } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    // ---------------- watchdog: Java socket ไม่มี write timeout → write ค้าง > 3 วิ (client ไม่อ่าน) = ปิด socket ----------------

    private static synchronized void startWatchdog() {
        if (sWatchdog != null && sWatchdog.isAlive()) return;
        sWatchdog = new Thread(new Runnable() { public void run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            while (true) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                long now = System.currentTimeMillis();
                for (java.util.Map.Entry<Socket, WebDash.WatchedOut> e : sActive.entrySet()) {
                    long w = e.getValue().writingSince;
                    if (w > 0 && now - w > WRITE_STALL_MS) { Log.w(TAG, "ตัดสาย client ที่เขียนค้าง " + (now - w) + " ms"); closeQuiet(e.getKey()); }
                }
            }
        } }, "ex2-livetap-wd");
        sWatchdog.setDaemon(true);
        sWatchdog.start();
    }

    // ---------------- เครื่องมือ ----------------

    /** GET http://127.0.0.1:47811<path> ของแอป perception → body หรือ null (ไม่ทำงาน) · ใช้ใน WebDash /api/ai/status */
    static String perceptionGet(String path, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", 47811), timeoutMs);
            s.setSoTimeout(timeoutMs);
            s.getOutputStream().write(("GET " + path + " HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n").getBytes("UTF-8"));
            InputStream in = s.getInputStream();
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0 && b.size() < 256 * 1024; ) b.write(buf, 0, n);
            String all = b.toString("UTF-8");
            int k = all.indexOf("\r\n\r\n");
            if (!all.startsWith("HTTP/1.") || !all.contains(" 200 ") || k < 0) return null;
            return all.substring(k + 4);
        } catch (Throwable t) {
            return null;
        } finally { closeQuiet(s); }
    }

    private static String readLine(InputStream in) throws Exception { return readLine(in, 0); }

    /** deadline > 0 = เวลา (ms epoch) ที่ต้องได้ครบบรรทัด ไม่งั้น SocketTimeoutException */
    private static String readLine(InputStream in, long deadline) throws Exception {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != -1; ) {
            if (deadline > 0 && System.currentTimeMillis() > deadline) throw new java.net.SocketTimeoutException("hello deadline");
            if (c == '\n') return b.toString();
            if (b.length() < 512) b.append((char) c);
        }
        return b.length() > 0 ? b.toString() : null;
    }

    private static void line(OutputStream out, String s) throws Exception {
        out.write((s + "\n").getBytes("UTF-8"));
        out.flush();
    }

    private static int parseInt(String s, int d) { try { return Integer.parseInt(s); } catch (Throwable t) { return d; } }
    private static long parseLong(String s, long d) { try { return Long.parseLong(s); } catch (Throwable t) { return d; } }
    private static void closeQuiet(Socket s) { try { s.close(); } catch (Throwable ignored) {} }
}
