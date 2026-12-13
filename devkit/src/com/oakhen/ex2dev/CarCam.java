package com.oakhen.ex2dev;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * กล้องติดรถจาก "กล้องตัวรถ" ทั้ง 4 ตัว โดยไม่ขึ้นอะไรบนจอรถ (docs/19 เฟส 5)
 *
 * ที่มา: evsengine สตรีมกล้อง 4 ตัวตลอดเวลา (5120×800 YUYV = 4 × 1280×800) แม้หน้า 360° ปิด และมีสวิตช์ debug
 * `vendor.video.evs.dump_avm=1` → เธรด Avm_Render เขียน 1 เฟรมดิบลง /data/hal_dump_camera.yuv แล้วรีเซ็ตสวิตช์เอง
 * SELinux ให้ evsengine เขียนได้เฉพาะ type update_file → root สร้าง tmpfs /mnt/ex2cam (ไม่เปลือง eMMC) ไฟล์ติดป้าย
 * update_file แล้ว bind-mount ทับ path นั้น · ไม่แตะ setPreviewParam/เป้าวาดของภาพถอยหลังเลย (ต่างจากเหตุการณ์ docs/16)
 *
 * ทางข้อมูล: สคริปต์ root (ผ่าน RootAdb) สั่ง dump ตามจังหวะ fps → cat เฟรม | toybox nc เข้า TCP 127.0.0.1 ของแอป
 * (บรรทัดแรก = รหัสลับต่อครั้ง · ไม่ใช้ FIFO: SELinux ห้าม system_app สร้าง fifo_file) → เธรดเราอ่าน
 * → แปลงเป็นตาราง 4 ช่อง NV12 1536×960 → MediaCodec H.264 (ฮาร์ดแวร์) → mp4 ไฟล์ละ 1 นาทีใน DIR/cam
 * ความปลอดภัย: เกียร์ R = หยุดอ่าน (สคริปต์ root ค้างที่ cat → ไม่ dump) ไม่ให้ภาพถอยหลังสะดุดแม้แต่นิดเดียว
 */
final class CarCam {
    static final String TAG = "EX2CarCam";
    static final int RW = 5120, RH = 800, SEG = 1280, FRAME = RW * RH * 2;
    /** ลำดับกล้องในเฟรมดิบ (ดูจากภาพจริง 2 ธ.ค.): 0 หน้า, 1 หลัง, 2 ซ้าย, 3 ขวา */
    static final String[] CAMS = {"front", "rear", "left", "right"};
    static final int CW = 768, CH = 480, OW = CW * 2, OH = CH * 2;   // วิดีโอ = ตาราง 2×2 (หน้า|หลัง / ซ้าย|ขวา)
    static final long MAX_BYTES = 8L * 1024 * 1024 * 1024;           // คลิปกล้องติดรถรวมไม่เกิน 8 GB (~6 ชม.)
    static final long SEG_US = 60_000_000L;
    static final String PREF_AUTO = "carcam_auto";
    /** คลิปปกติ cam_<เวลา>.mp4 · คลิปล็อก (ไม่ถูกลบอัตโนมัติ) cam_<เวลา>_lock.mp4 */
    static final String CLIP_RE = "cam_[0-9_]+(_lock)?\\.mp4";
    private static volatile boolean sLockCur, sLockNext;   // ล็อกไฟล์ที่กำลังอัด / ไฟล์ถัดไป (เบรกแรงใกล้ท้ายไฟล์)
    private static volatile String sLastEvent;

    private static Context sApp;
    private static volatile boolean sRun, sRec;
    private static volatile int sFps = 5;
    private static Thread sThread;
    private static long sPrRead, sPrReadCpu, sPrEnc, sPrEncCpu;
    private static CarCamGl sGl;               // แปลงด้วย GPU (ดู CarCamGl) · ใช้เฉพาะในเธรด carcam
    private static android.view.Surface sInSurf;
    private static boolean sGlBroken;
    private static java.net.ServerSocket sServer;
    private static volatile java.net.Socket sConn;
    private static volatile String sErr;
    private static volatile long sFrames, sLastFrameAt, sStartAt, sLastUse;
    private static volatile boolean sPausedR;
    private static long sLastKnownGearAt;   // เวลาที่เห็นเกียร์ non-R ล่าสุด (เธรด loop เท่านั้น)
    private static final Object LOCK = new Object();
    private static byte[] sLatest = new byte[0];   // เฟรมดิบล่าสุดที่สมบูรณ์ (สลับบัฟเฟอร์กับตัวที่กำลังอ่าน)
    private static long sLatestAt;

    // encoder
    private static MediaCodec sCodec;
    private static MediaMuxer sMux;
    private static int sTrack = -1, sColor;
    private static long sSegStartNs;
    private static File sSegFile;
    private static byte[] sNv;

    private CarCam() {}

    static File dir() { File d = new File(AvmCapture.DIR, "cam"); d.mkdirs(); return d; }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("ex2dev", Context.MODE_PRIVATE); }

    // ---------------- เริ่ม/หยุด ----------------

    /** เริ่มรับเฟรม (rec = อัดลงไฟล์ด้วย) · คืน null = สำเร็จ */
    static synchronized String start(Context c, boolean rec, int fps) {
        sApp = c.getApplicationContext();
        AvmCapture.ensure(sApp);
        sLastUse = System.currentTimeMillis();
        if (rec) sRec = true;
        if (sRun) return null;   // รันอยู่แล้ว (fps เดิม) — แค่เปิดโหมดอัดถ้าขอ
        sFps = Math.max(1, Math.min(10, fps > 0 ? fps : sFps));
        sRec = rec || sRec;
        sErr = null; sFrames = 0; sStartAt = System.currentTimeMillis();
        final File sh = new File(sApp.getFilesDir(), "ex2cam.sh");
        final String secret = Long.toHexString(new java.security.SecureRandom().nextLong() & Long.MAX_VALUE);
        final java.net.ServerSocket ss;
        try {
            ss = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
            ss.setSoTimeout(20000);
            writeScript(sh);
        } catch (Throwable t) { sErr = "socket: " + t.getMessage(); return sErr; }
        sServer = ss;
        sRun = true;
        sThread = new Thread(new Runnable() { public void run() { loop(ss, secret); } }, "carcam");
        sThread.setPriority(Thread.MIN_PRIORITY);
        sThread.start();
        // สคริปต์ root รันค้างเบื้องหลัง (setsid) — จบเองเมื่อเราปิด socket (nc ออก → pipe ขาด)
        final int f = sFps, port = ss.getLocalPort();
        new Thread(new Runnable() { public void run() {
            TermuxRun.Result r = RootAdb.run(sApp, "setsid sh " + sh.getAbsolutePath() + " " + f + " " + port + " " + secret
                    + " >/dev/null 2>&1 < /dev/null & echo LAUNCHED", 15000);
            if (!RootAdb.ok(r, "LAUNCHED")) { sErr = "root: " + r; Log.w(TAG, "เปิดสคริปต์ไม่ได้ " + r); stop(); }
        } }, "carcam-launch").start();
        Log.i(TAG, "เริ่ม fps=" + sFps + " rec=" + sRec);
        return null;
    }

    static void stopRec() { sRec = false; }

    static synchronized void stop() {
        if (!sRun) return;
        sRun = false; sRec = false;
        try { if (sServer != null) sServer.close(); } catch (Throwable ignored) {}   // ปลุก accept()
        try { if (sConn != null) sConn.close(); } catch (Throwable ignored) {}       // ปลุก read() · nc ฝั่ง root ออก → สคริปต์จบ
        if (sThread != null) sThread.interrupt();
        final Context c = sApp;
        new Thread(new Runnable() { public void run() {
            RootAdb.run(c, "pkill -f \"[e]x2cam\\.sh\"; setprop vendor.video.evs.dump_avm 0; echo STOPPED", 10000);
        } }, "carcam-stop").start();
        Log.i(TAG, "หยุด");
    }

    static boolean running() { return sRun; }
    static boolean recording() { return sRec; }
    static int fps() { return sFps; }

    /** ผู้ใช้ดูสด/ขอภาพ → ต่ออายุ (โหมดไม่อัด ปิดเองเมื่อไม่มีคนใช้ 20 วิ) */
    static void touch() { sLastUse = System.currentTimeMillis(); }

    private static void writeScript(File sh) throws Exception {
        String s = "#!/system/bin/sh\n"
                + "# ex2cam.sh FPS PORT KEY — รันเป็น root ผ่าน adbd (สร้างโดย CarCam.java)\n"
                + "FPS=$1; PORT=$2; KEY=$3; M=/mnt/ex2cam; F=/data/hal_dump_camera.yuv; P=vendor.video.evs.dump_avm\n"
                + "for o in $(pgrep -f \"[e]x2cam\\.sh\"); do [ $o != $$ ] && kill $o 2>/dev/null; done\n"
                + "mkdir -p $M\n"
                + "grep -q \" $M \" /proc/mounts || mount -t tmpfs -o size=16m,mode=0755 tmpfs $M || exit 2\n"
                + "[ -f $M/f.yuv ] || touch $M/f.yuv\n"
                + "chcon u:object_r:update_file:s0 $M/f.yuv; chmod 666 $M/f.yuv\n"
                + "[ -e $F ] || touch $F\n"
                + "grep -q \" $F \" /proc/mounts || mount --bind $M/f.yuv $F || exit 3\n"
                + "trap 'setprop $P 0' EXIT\n"
                + "{ echo $KEY\n"
                + "  while :; do\n"
                + "    [ \"$(getprop evs.camera.power)\" = 0 ] && { sleep 2; continue; }\n"   // รถหลับ กล้องดับ → รอเงียบ ๆ
                + "    setprop $P 1; i=0\n"
                + "    while [ \"$(getprop $P)\" = 1 ]; do i=$((i+1)); [ $i -gt 60 ] && break; sleep 0.01; done\n"   // พัก 10 ms ต่อรอบ: เดิม fork getprop รัวไม่พัก กิน CPU (Fable 12 ธ.ค.)
                + "    if [ $i -gt 60 ]; then setprop $P 0; sleep 1; continue; fi\n"
                + "    sleep 0.02\n"
                + "    cat $M/f.yuv || break\n"
                + "  done; } | toybox nc 127.0.0.1 $PORT\n";
        FileOutputStream o = new FileOutputStream(sh);
        o.write(s.getBytes("UTF-8"));
        o.close();
        sh.setReadable(true, false);
    }

    // ---------------- ลูปอ่านเฟรม ----------------

    private static void loop(java.net.ServerSocket ss, String secret) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        byte[] buf = new byte[FRAME];
        long lastGear = 0, nextAt = 0;
        sLastKnownGearAt = 0;
        InputStream in = null;
        try {
            java.net.Socket c = ss.accept();   // รอสคริปต์ root ต่อเข้ามา (≤ 20 วิ)
            sConn = c;
            try { ss.close(); } catch (Throwable ignored) {}
            c.setReceiveBufferSize(1 << 20);
            in = new java.io.BufferedInputStream(c.getInputStream(), 1 << 16);
            StringBuilder key = new StringBuilder();   // บรรทัดแรก = รหัสลับ (กันโปรเซสอื่นในเครื่องยัดภาพปลอม)
            for (int ch; (ch = in.read()) != -1 && ch != '\n' && key.length() < 64; ) key.append((char) ch);
            if (!secret.equals(key.toString().trim())) { sErr = "รหัสไม่ตรง"; return; }
            while (sRun) {
                long now = System.currentTimeMillis();
                if (now - lastGear > 1000) {
                    lastGear = now;
                    JSONObject lv = live();
                    // fail-closed แต่ไม่หยุดอัดตลอดไป: R = หยุดทันที · เกียร์ไม่รู้ (live()==null/ไม่มี gear/-1) = ถือว่าอาจถอยอยู่ หยุดเมื่อไม่รู้เกินไป 3 วิ
                    // (ช่วงสั้นๆ ที่ car service ไม่ตอบยังอัดต่อได้ · ถ้าไม่รู้นานกว่านั้นหยุดอ่านเพื่อไม่ให้รบกวนภาพถอย · กลับมารู้เกียร์ non-R เมื่อไหร่ก็เดินต่อ)
                    int g = lv == null ? -1 : lv.optInt("gear", -1);
                    if (g >= 0 && g != 2) sLastKnownGearAt = now;
                    else if (sLastKnownGearAt == 0) sLastKnownGearAt = now;   // เริ่มรอบนี้ ให้เวลา 3 วิก่อนตัดสิน
                    sPausedR = g == 2 || (g < 0 && now - sLastKnownGearAt > 3000);
                    if (sRec && lv != null && !lv.isNull("speed")) brakeCheck(lv.optDouble("speed", 0), now);
                    if (!sRec && now - sLastUse > 20000) { Log.i(TAG, "ไม่มีคนใช้ → ปิด"); break; }
                }
                if (sPausedR) { Thread.sleep(300); continue; }   // ถอยหลัง: ไม่อ่าน → root ค้างที่ cat → ไม่ dump
                // คุมจังหวะฝั่งแอป: ยังไม่ถึงเวลาเฟรมถัดไป → ยังไม่อ่าน (สคริปต์ root ค้างที่ cat เอง ไม่ dump ถี่เกิน)
                long wait = nextAt - System.currentTimeMillis();
                if (wait > 0) Thread.sleep(wait);
                nextAt = Math.max(nextAt + 1000 / sFps, System.currentTimeMillis());
                long r0 = System.nanoTime(), c0 = android.os.SystemClock.currentThreadTimeMillis();
                if (!readFully(in, buf)) { if (sRun) sErr = "สตรีมจบ"; break; }
                long tNs = System.nanoTime();
                sPrRead += tNs - r0; sPrReadCpu += android.os.SystemClock.currentThreadTimeMillis() - c0;
                synchronized (LOCK) {
                    byte[] t = sLatest.length == FRAME ? sLatest : new byte[FRAME];
                    sLatest = buf; sLatestAt = System.currentTimeMillis();
                    buf = t;
                }
                sFrames++; sLastFrameAt = System.currentTimeMillis();
                long e0 = System.nanoTime(), ec0 = android.os.SystemClock.currentThreadTimeMillis();
                if (sRec) encode(tNs); else endSegment();
                sPrEnc += System.nanoTime() - e0; sPrEncCpu += android.os.SystemClock.currentThreadTimeMillis() - ec0;
                if (sFrames % 25 == 0) {   // วัดว่าเวลาไปหมดที่ไหน (อ่านเฟรม vs แปลง+เข้ารหัส)
                    Log.i(TAG, "prof/25f read " + sPrRead / 25_000_000 + "ms (cpu " + sPrReadCpu / 25 + ") · conv+enc " + sPrEnc / 25_000_000 + "ms (cpu " + sPrEncCpu / 25 + ")");
                    sPrRead = sPrReadCpu = sPrEnc = sPrEncCpu = 0;
                }
            }
        } catch (java.net.SocketTimeoutException e) {
            sErr = "สคริปต์ root ไม่ต่อเข้ามา (Termux/adb?)";
        } catch (InterruptedException ignored) {
        } catch (Throwable t) {
            if (sRun) { sErr = t.getClass().getSimpleName() + ": " + t.getMessage(); Log.w(TAG, "loop", t); }
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            try { if (sConn != null) sConn.close(); } catch (Throwable ignored) {}
            try { ss.close(); } catch (Throwable ignored) {}
            endSegment();
            synchronized (CarCam.class) { if (sRun) stop(); }
        }
    }

    private static boolean readFully(InputStream in, byte[] b) throws Exception {
        int o = 0;
        while (o < b.length) {
            int n = in.read(b, o, b.length - o);
            if (n < 0) return false;
            o += n;
        }
        return true;
    }

    private static double sPrevSpeed = -1;
    private static long sPrevSpeedAt;

    /** เบรกแรง: ความเร็วลด ≥ 20 กม./ชม. ใน 1 วิ (≈ 0.57 g) → ล็อกคลิปช่วงนั้น (+ไฟล์ก่อนหน้า/ถัดไปถ้าใกล้รอยต่อ) */
    private static void brakeCheck(double speed, long now) {
        double prev = sPrevSpeed; long dt = now - sPrevSpeedAt;
        sPrevSpeed = speed; sPrevSpeedAt = now;
        if (prev < 0 || dt <= 0 || dt > 1600) return;
        double drop = (prev - speed) * 1000.0 / dt;   // กม./ชม. ต่อวินาที
        if (drop < 20) return;
        long segAgeS = (System.nanoTime() - sSegStartNs) / 1_000_000_000L;
        sLockCur = true;
        if (segAgeS > 45) sLockNext = true;            // หลังเหตุการณ์จะไปอยู่ไฟล์ถัดไป
        if (segAgeS < 20) lockNewestFinished();          // ก่อนเหตุการณ์อยู่ไฟล์ก่อนหน้า
        sLastEvent = String.format(Locale.US, "เบรกแรง %.0f→%.0f กม./ชม. %s", prev, speed,
                new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(now)));
        Log.i(TAG, sLastEvent + " → ล็อกคลิป");
    }

    private static void lockNewestFinished() {
        for (File f : files()) { if (!f.getName().endsWith("_lock.mp4")) setLocked(f, true); return; }
    }

    /** ล็อก/ปลดล็อกคลิป (เปลี่ยนชื่อ) · คืนไฟล์ใหม่ หรือ null ถ้าไม่สำเร็จ */
    static File setLocked(File f, boolean lock) {
        if (f == null) return null;
        String n = f.getName(), base = n.replace("_lock.mp4", ".mp4").replace(".mp4", "");
        File to = new File(f.getParentFile(), base + (lock ? "_lock.mp4" : ".mp4"));
        if (to.equals(f)) return f;
        return f.renameTo(to) ? to : null;
    }

    /** ล็อกไฟล์ที่กำลังอัดอยู่ (จะได้ชื่อ _lock ตอนปิดไฟล์) */
    static boolean lockCurrent() { if (sSegFile == null) return false; sLockCur = true; return true; }

    private static JSONObject live() {
        try { return new JSONObject(WebDash.liveJson(sApp)); } catch (Throwable t) { return null; }
    }

    static int gear() {
        try { return new JSONObject(WebDash.liveJson(sApp)).optInt("gear", -1); } catch (Throwable t) { return -1; }
    }

    // ---------------- แปลงภาพ ----------------

    /**
     * ตัดกล้องจากเฟรมดิบ YUYV → NV12 (nv21=false) หรือ NV21 (true) ขนาด cols×cellW × rows×cellH
     * layout[i] = เลขกล้องของช่องที่ i (เรียงซ้าย→ขวา บน→ล่าง) · ย่อแบบ nearest (เร็ว พอสำหรับกล้องติดรถ)
     */
    static void toNv(byte[] raw, int[] layout, int cols, int cellW, int cellH, boolean nv21, byte[] out) {
        int ow = cols * cellW, rows = layout.length / cols, oh = rows * cellH;
        int[] sx = new int[cellW];
        for (int x = 0; x < cellW; x++) sx[x] = x * SEG / cellW;
        int uvBase = ow * oh;
        for (int cell = 0; cell < layout.length; cell++) {
            int segX = layout[cell] * SEG, ox0 = (cell % cols) * cellW, oy0 = (cell / cols) * cellH;
            for (int y = 0; y < cellH; y++) {
                int srow = (y * RH / cellH) * RW * 2, yo = (oy0 + y) * ow + ox0;
                for (int x = 0; x < cellW; x++) out[yo + x] = raw[srow + (segX + sx[x]) * 2];
                if ((y & 1) == 0) {
                    int uvo = uvBase + ((oy0 + y) / 2) * ow + ox0;
                    for (int x = 0; x < cellW; x += 2) {
                        int p = srow + ((segX + sx[x]) & ~1) * 2;
                        byte u = raw[p + 1], v = raw[p + 3];
                        out[uvo + x] = nv21 ? v : u;
                        out[uvo + x + 1] = nv21 ? u : v;
                    }
                }
            }
        }
    }

    static final int[] GRID = {0, 1, 2, 3};

    static int[] layoutOf(String view) {
        for (int i = 0; i < CAMS.length; i++) if (CAMS[i].equals(view)) return new int[]{i};
        return GRID;
    }

    /** JPEG ของเฟรมล่าสุด (view = grid|front|rear|left|right, กว้างไม่เกิน maxW) · null = ยังไม่มีเฟรม */
    static byte[] jpeg(String view, int maxW, int q) {
        byte[] raw; long at;
        synchronized (LOCK) { raw = sLatest; at = sLatestAt; }
        if (raw.length != FRAME || System.currentTimeMillis() - at > 5000) return null;
        int[] lay = layoutOf(view);
        int cols = lay.length == 1 ? 1 : 2;
        int cw = Math.min(SEG, Math.max(160, maxW / cols)) & ~15, ch = (cw * RH / SEG) & ~1;
        byte[] nv = new byte[cols * cw * (lay.length / cols) * ch * 3 / 2];
        toNv(raw, lay, cols, cw, ch, true, nv);
        YuvImage yi = new YuvImage(nv, ImageFormat.NV21, cols * cw, (lay.length / cols) * ch, null);
        ByteArrayOutputStream bo = new ByteArrayOutputStream(96 * 1024);
        yi.compressToJpeg(new Rect(0, 0, cols * cw, (lay.length / cols) * ch), Math.max(30, Math.min(95, q)), bo);
        return bo.toByteArray();
    }

    /** LiveTap: สำเนาภาพกล้อง cam (SEG×RH YUYV) จากเฟรมดิบล่าสุดลง out (SEG*RH*2 ไบต์) · คืนเวลาเฟรม หรือ 0 = ไม่มี/เก่ากว่า 3 วิ */
    static long copyCam(int cam, byte[] out) {
        synchronized (LOCK) {
            if (sLatest.length != FRAME || System.currentTimeMillis() - sLatestAt > 3000) return 0;
            int row = SEG * 2, off = cam * row;
            for (int y = 0; y < RH; y++) System.arraycopy(sLatest, y * RW * 2 + off, out, y * row, row);
            return sLatestAt;
        }
    }

    static long latestAt() { synchronized (LOCK) { return sLatest.length == FRAME ? sLatestAt : 0; } }
    static long frameCount() { return sFrames; }
    static boolean pausedR() { return sPausedR; }

    /** รอเฟรมแรก (หลัง start) สูงสุด ms */
    /** ภาพสดหนึ่งภาพ (เปิดตัวรับเฟรมให้ถ้ายังไม่เปิด — ปิดเองเมื่อไม่มีคนใช้ 20 วิ) · null = กล้องปิด/ยังไม่มีเฟรม */
    static byte[] grab(Context c, String view, int maxW, int q) {
        if (sApp == null) sApp = c.getApplicationContext();
        touch();
        if (!camOn()) return null;
        if (!sRun) start(sApp, false, 0);
        return waitFrame(9000) ? jpeg(view, maxW, q) : null;
    }

    /** ถ่าย 4 มุมส่งเข้า Telegram ห้องที่จับคู่ไว้ · null = สำเร็จ (ใช้จากหน้าเว็บและคำสั่ง /cam) */
    static String sendTelegram(Context c, String view) {
        byte[] j = grab(c, view, "grid".equals(view) ? 1536 : 1280, 80);
        if (j == null) return camOn() ? "ยังไม่ได้ภาพจากกล้อง (Termux/adb บนรถไม่พร้อม?)" : "กล้องปิดอยู่ (รถดับ/หลับ) — ติดเครื่องก่อน";
        String when = new SimpleDateFormat("d MMM HH:mm", new Locale("th", "TH")).format(new Date());
        String what = "grid".equals(view) ? "หน้า | หลัง / ซ้าย | ขวา"
                : "front".equals(view) ? "กล้องหน้า" : "rear".equals(view) ? "กล้องหลัง" : "left".equals(view) ? "กล้องซ้าย" : "กล้องขวา";
        return Notify.sendPhotoNow(c, j, "📷 รอบรถ " + when + " · " + what);
    }

    static boolean waitFrame(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            synchronized (LOCK) { if (sLatest.length == FRAME && System.currentTimeMillis() - sLatestAt < 3000) return true; }
            if (!sRun) return false;
            try { Thread.sleep(100); } catch (InterruptedException e) { return false; }
        }
        return false;
    }

    // ---------------- อัดวิดีโอ ----------------

    private static void encode(long tNs) throws Exception {
        if (sCodec != null && (tNs - sSegStartNs) / 1000 >= SEG_US) endSegment();
        if (sCodec == null) beginSegment(tNs);
        byte[] raw;
        synchronized (LOCK) { raw = sLatest; }
        if (sGl != null) {   // ทาง GPU: อัปโหลดเฟรมดิบ → shader วาดตาราง 2×2 ลง Surface ของ encoder
            sGl.draw(ByteBuffer.wrap(raw), tNs - sSegStartNs);
            drain(false);
            return;
        }
        if (sNv == null) sNv = new byte[OW * OH * 3 / 2];
        toNv(raw, GRID, 2, CW, CH, false, sNv);
        if (sColor == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) nv12ToI420(sNv);
        int ix = sCodec.dequeueInputBuffer(200_000);
        if (ix >= 0) {
            ByteBuffer ib = sCodec.getInputBuffer(ix);
            ib.clear();
            ib.put(sNv);
            sCodec.queueInputBuffer(ix, 0, sNv.length, (tNs - sSegStartNs) / 1000, 0);
        }
        drain(false);
    }

    private static byte[] sTmpUv;

    private static void nv12ToI420(byte[] nv) {
        int ys = OW * OH, q = ys / 4;
        if (sTmpUv == null) sTmpUv = new byte[q * 2];
        for (int i = 0; i < q; i++) { sTmpUv[i] = nv[ys + 2 * i]; sTmpUv[q + i] = nv[ys + 2 * i + 1]; }
        System.arraycopy(sTmpUv, 0, nv, ys, q * 2);
    }

    private static int pickColor(MediaCodec c) {
        int[] fs = c.getCodecInfo().getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).colorFormats;
        for (int f : fs) if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) return f;
        for (int f : fs) if (f == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) return f;
        return MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar;
    }

    private static void beginSegment(long tNs) throws Exception {
        prune();
        sSegStartNs = tNs;
        sSegFile = new File(dir(), "cam_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4.part");
        sCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        boolean gl = !sGlBroken;
        sColor = gl ? MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface : pickColor(sCodec);
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, OW, OH);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, sColor);
        f.setInteger(MediaFormat.KEY_BIT_RATE, 3_000_000);
        f.setInteger(MediaFormat.KEY_FRAME_RATE, sFps);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        sCodec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        if (gl) {
            try {
                sInSurf = sCodec.createInputSurface();
                sGl = new CarCamGl(sInSurf, OW, OH);
            } catch (Throwable t) {   // GPU ใช้ไม่ได้ → กลับไปทาง CPU (ช้า แต่ใช้ได้)
                Log.w(TAG, "GL ใช้ไม่ได้ → แปลงด้วย CPU: " + t);
                sGlBroken = true;
                if (sGl != null) sGl.release();
                sGl = null;
                if (sInSurf != null) sInSurf.release();
                sInSurf = null;
                sCodec.release();
                sCodec = null;
                beginSegment(tNs);
                return;
            }
        }
        sCodec.start();
        sMux = new MediaMuxer(sSegFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        sTrack = -1;
        Log.i(TAG, "ไฟล์ใหม่ " + sSegFile.getName() + " color=" + sColor);
    }

    private static final MediaCodec.BufferInfo BI = new MediaCodec.BufferInfo();

    private static void drain(boolean eos) {
        while (true) {
            int ox = sCodec.dequeueOutputBuffer(BI, eos ? 100_000 : 0);
            if (ox == MediaCodec.INFO_TRY_AGAIN_LATER) { if (!eos) return; else continue; }
            if (ox == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                sTrack = sMux.addTrack(sCodec.getOutputFormat());
                sMux.start();
                continue;
            }
            if (ox < 0) continue;
            ByteBuffer ob = sCodec.getOutputBuffer(ox);
            if ((BI.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) BI.size = 0;
            if (BI.size > 0 && sTrack >= 0) { ob.position(BI.offset); ob.limit(BI.offset + BI.size); sMux.writeSampleData(sTrack, ob, BI); }
            sCodec.releaseOutputBuffer(ox, false);
            if ((BI.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
        }
    }

    /** ปิดไฟล์ปัจจุบันให้เล่นได้ (.part → .mp4) */
    private static void endSegment() {
        if (sCodec == null) return;
        try {
            if (sGl != null) sCodec.signalEndOfInputStream();
            else {
                int ix = sCodec.dequeueInputBuffer(200_000);
                if (ix >= 0) sCodec.queueInputBuffer(ix, 0, 0, (System.nanoTime() - sSegStartNs) / 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            }
            drain(true);
        } catch (Throwable t) { Log.w(TAG, "endSegment drain: " + t); }
        if (sGl != null) { sGl.release(); sGl = null; }
        if (sInSurf != null) { sInSurf.release(); sInSurf = null; }
        try { sCodec.stop(); } catch (Throwable ignored) {}
        try { sCodec.release(); } catch (Throwable ignored) {}
        sCodec = null;
        boolean ok = sTrack >= 0;
        try { if (ok) sMux.stop(); } catch (Throwable t) { ok = false; }
        try { sMux.release(); } catch (Throwable ignored) {}
        sMux = null; sTrack = -1;
        if (sSegFile != null) {
            File done = new File(sSegFile.getParentFile(), sSegFile.getName().replace(".mp4.part", sLockCur ? "_lock.mp4" : ".mp4"));
            sLockCur = sLockNext; sLockNext = false;
            if (ok && sSegFile.length() > 0) sSegFile.renameTo(done); else sSegFile.delete();
            Log.i(TAG, "ปิดไฟล์ " + done.getName() + " ok=" + ok);
            sSegFile = null;
        }
    }

    // ---------------- อัตโนมัติ: อัดเมื่อขับ ----------------

    /** เรียกจาก DevService: ถ้าเปิด "อัดอัตโนมัติ" → กล้องตัวรถเปิด (ติดเครื่อง) ก็อัด · รถดับ → ปิดไฟล์ */
    static void boot(Context c) {
        sApp = c.getApplicationContext();
        Thread t = new Thread(new Runnable() { public void run() {
            long offSince = 0, lastTry = 0;
            while (true) {
                try {
                    Thread.sleep(3000);
                    long now = System.currentTimeMillis();
                    // ดูสด/ขอภาพแบบไม่อัด แล้วไม่มีใครใช้ 20 วิ → ปิด (เธรดอ่านอาจค้างรอเฟรมตอนกล้องดับ เลยเช็กจากตรงนี้)
                    if (sRun && !sRec && now - sLastUse > 20000) { Log.i(TAG, "ไม่มีคนใช้ → ปิด"); stop(); }
                    if (!prefs(sApp).getBoolean(PREF_AUTO, false)) continue;
                    // ผู้ใช้เลือก (2 ธ.ค.): ติดเครื่อง (กล้องตัวรถเปิด) ก็อัด · อัดไปจนรถดับ
                    if (camOn()) {
                        offSince = 0;
                        if (MovieMode.camHold()) continue;   // MovieMode หยุดกล้องไว้ให้ดูวิดีโอตอนจอด → อย่าเปิดซ้ำ
                        // เปิดไม่ติด (Termux/adb) → ลองใหม่ทุก 60 วิ ไม่ถี่กว่านั้น
                        if ((!sRun || !sRec) && now - lastTry > 60_000) { lastTry = now; start(sApp, true, sFps); }
                    } else if (sRun && sRec) {
                        // รถดับ/หลับ: ปิดไฟล์ให้เรียบร้อย (ไม่งั้นค้างเป็น .part เล่นไม่ได้) · 10 วิ กันกะพริบ
                        if (offSince == 0) offSince = now;
                        else if (now - offSince > 10_000) { Log.i(TAG, "กล้องปิด (รถดับ) → ปิดไฟล์"); stop(); offSince = 0; }
                    }
                } catch (Throwable t) { Log.w(TAG, "auto", t); }
            }
        } }, "carcam-auto");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    // ---------------- สถานะ/คลิป ----------------

    static String sysprop(String k) {
        try {
            return (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, k);
        } catch (Throwable t) { return ""; }
    }

    /** กล้องตัวรถเปิดอยู่ไหม (รถดับ/หลับ → MCU สั่งปิด, evsapp ขอปิดกล้อง → evs.camera.power=0 (instantcam.running ใช้ไม่ได้ เป็น 0 แม้กล้องทำงาน)) */
    static boolean camOn() { return !"0".equals(sysprop("evs.camera.power")); }

    static JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("running", sRun).put("recording", sRun && sRec).put("fps", sFps).put("frames", sFrames)
             .put("pausedR", sPausedR).put("lockCur", sRun && sRec && sLockCur).put("event", sLastEvent).put("auto", sApp != null && prefs(sApp).getBoolean(PREF_AUTO, false))
             .put("camOn", !"0".equals(sysprop("evs.camera.power")));   // รถดับ/หลับ = กล้องปิด ไม่มีภาพ
            if (sLastFrameAt > 0) o.put("lastFrameAgoMs", System.currentTimeMillis() - sLastFrameAt);
            if (sRun && sStartAt > 0 && sFrames > 0) o.put("realFps", Math.round(sFrames * 10000.0 / Math.max(1, System.currentTimeMillis() - sStartAt)) / 10.0);
            if (sSegFile != null) o.put("file", sSegFile.getName().replace(".part", ""));
            if (sErr != null) o.put("error", sErr);
        } catch (Throwable ignored) {}
        return o;
    }

    static File[] files() {
        File[] all = dir().listFiles();
        if (all == null) return new File[0];
        java.util.ArrayList<File> l = new java.util.ArrayList<File>();
        for (File f : all) if (f.isFile() && f.getName().matches(CLIP_RE)) l.add(f);
        File[] fs = l.toArray(new File[0]);
        Arrays.sort(fs, new Comparator<File>() { public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); } });
        return fs;
    }

    static JSONObject clips() {
        JSONObject o = status();
        try {
            JSONArray a = new JSONArray();
            long total = 0;
            for (File f : files()) { a.put(new JSONObject().put("f", f.getName()).put("size", f.length()).put("at", f.lastModified()).put("locked", f.getName().endsWith("_lock.mp4"))); total += f.length(); }
            o.put("clips", a).put("total", total).put("max", MAX_BYTES);
        } catch (Throwable ignored) {}
        return o;
    }

    static File clip(String name) {
        if (name == null || !name.matches(CLIP_RE)) return null;
        File f = new File(dir(), name);
        return f.isFile() ? f : null;
    }

    static void prune() {
        File[] fs = files();
        long total = 0;
        for (File f : fs) total += f.length();
        // ลบเก่าสุดก่อน ข้ามคลิปที่ล็อก (ล็อกไว้ = ผู้ใช้/เบรกแรงสั่งเก็บ)
        for (int i = fs.length - 1; i >= 0 && total > MAX_BYTES; i--) {
            if (fs[i].getName().endsWith("_lock.mp4")) continue;
            total -= fs[i].length(); fs[i].delete();
        }
    }
}
