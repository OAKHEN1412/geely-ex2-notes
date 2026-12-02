package com.oakhen.ex2dev;

import android.graphics.Bitmap;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * จับภาพกล้องรอบคันจาก "หน้าจอ" ตอนหน้า 360° แสดงอยู่ (docs/19)
 *
 * ทำไมทางนี้: กล้องเข้าได้ทาง EVS อย่างเดียว และทางนั้นอันตราย (เคยทำภาพถอยหลังค้าง — docs/16)
 * แต่ overlay ของ evsapp ถูก screencap/screenrecord จับได้ → อ่านภาพจากจอแทน ไม่แตะ camera engine เลย
 *
 * รัน screencap/screenrecord ตรง ๆ (ไม่ใช้ su — SELinux ห้าม system_app เรียก su: error=13, ทดสอบ 2 ธ.ค.)
 * แอปเป็น uid system อยู่แล้ว → SurfaceFlinger ยอมให้จับหน้าจอ/สร้าง virtual display
 */
public class AvmCapture {
    static final String TAG = "EX2Avm";
    static File DIR = new File("/sdcard/EX2DASH");

    private static boolean sInit;

    static synchronized void ensure(android.content.Context c) {
        if (!sInit) { init(c); display(c); sInit = true; }
    }

    /** เลือกโฟลเดอร์คลิปที่เขียนได้จริง: /sdcard/EX2DASH → external files ของแอป → files ภายใน */
    static synchronized void init(android.content.Context c) {
        File[] cand = {
            new File("/sdcard/EX2DASH"),
            c.getExternalFilesDir(null) == null ? null : new File(c.getExternalFilesDir(null), "EX2DASH"),
            new File(c.getFilesDir(), "EX2DASH"),
        };
        for (File d : cand) {
            if (d == null) continue;
            d.mkdirs();
            File probe = new File(d, ".w");
            try {
                new java.io.FileOutputStream(probe).close();
                probe.delete();
                DIR = d;
                Log.i(TAG, "โฟลเดอร์คลิป: " + d);
                return;
            } catch (Throwable ignored) {}
        }
        Log.w(TAG, "ไม่มีโฟลเดอร์คลิปที่เขียนได้");
    }
    static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;   // เก็บคลิปรวมไม่เกิน 2 GB (ลบเก่าก่อน)
    static final int MAX_SEC = 180;                           // screenrecord บน Android 9 จำกัด 180 วิ

    private static Process sRec;
    private static File sRecFile;
    private static long sRecEnd;
    private static ByteBuffer sPix;   // ใช้ซ้ำทุกเฟรม (~8 MB ที่ 1920×1080)
    private static byte[] sLastJpeg;
    private static String sLastKey;
    private static long sLastAt;

    // ---------- ภาพนิ่ง ----------

    // พิกัดหน้า 360° แบบ "หน้า + มองบน" ที่ 1920×1080 (วัดจากภาพจริง 2 ธ.ค.)
    static final int BAR_H = 144;                    // แถบบน (ปุ่ม/คำเตือน) y 0..143
    static final int DIV_X0 = 1176, DIV_X1 = 1184;   // เส้นคั่นดำ x 1176..1183
    /** view: all = ทั้งจอ · cam = ตัดแถบบน (ค่าเริ่มต้น) · front = มุมหน้า · top = มุมมองบน (bird's-eye) */
    static int[] cropRect(String view, int w, int h) {
        int bar = BAR_H * h / 1080, d0 = DIV_X0 * w / 1920, d1 = DIV_X1 * w / 1920;
        if ("all".equals(view)) return new int[]{0, 0, w, h};
        if ("front".equals(view)) return new int[]{0, bar, d0, h - bar};
        if ("top".equals(view)) return new int[]{d1, bar, w - d1, h - bar};
        return new int[]{0, bar, w, h - bar};
    }

    /** หน้า 360° แสดงอยู่จริงไหม: เส้นคั่นแนวตั้งต้องดำสนิทตลอดแนว และสองข้างต้องมีภาพ (กันจอดำทั้งจอ) */
    static boolean looksLikeAvm(byte[] raw, int hdr, int w, int h) {
        int x = (DIV_X0 + DIV_X1) / 2 * w / 1920, xl = (DIV_X0 - 12) * w / 1920, xr = (DIV_X1 + 12) * w / 1920;
        int lit = 0, n = 0;
        for (int y = h / 5; y < h - 20; y += h / 12, n++) {
            if (sum(raw, hdr + (y * w + x) * 4) > 30) return false;
            if (sum(raw, hdr + (y * w + xl) * 4) > 60 || sum(raw, hdr + (y * w + xr) * 4) > 60) lit++;
        }
        return lit * 2 > n;
    }

    private static int sum(byte[] raw, int o) { return (raw[o] & 0xff) + (raw[o + 1] & 0xff) + (raw[o + 2] & 0xff); }

    static volatile boolean sVisible;   // ผลตรวจของภาพล่าสุด

    // ---------- ทางเร็ว: SurfaceControl.screenshot ในโปรเซสเรา (ให้ SurfaceFlinger ตัด+ย่อบน GPU) ----------
    // screencap ต้อง spawn โปรเซส + ส่งภาพเต็มจอ 8 MB ทุกเฟรม (~0.4 วิ) → ดูสดได้แค่ 2–3 fps กระตุก
    // ทางนี้ขอภาพขนาดที่ต้องการตรง ๆ (เช่น 640 px) · ต้องเป็น uid system (เราเป็น) · ใช้ไม่ได้ → ถอยไป screencap
    private static java.lang.reflect.Method sShot;
    private static volatile boolean sFastBroken;
    private static long sFastBrokenAt;
    static volatile String sMode = "?";
    static volatile long sLastMs;
    private static int sDispW = 1920, sDispH = 1080;
    private static long sVisAt;

    static void display(android.content.Context c) {
        try {
            android.graphics.Point pt = new android.graphics.Point();
            ((android.view.WindowManager) c.getSystemService(android.content.Context.WINDOW_SERVICE)).getDefaultDisplay().getRealSize(pt);
            if (pt.x > 0 && pt.y > 0) { sDispW = pt.x; sDispH = pt.y; }
        } catch (Throwable ignored) {}
    }

    /** ทั้งจอย่อเหลือ w×h (ROM นี้ "ไม่สน" sourceCrop — ทดสอบ 2 ธ.ค.: ขอครอปแล้วได้ทั้งจอบีบมา → ครอปเองทีหลัง) */
    private static Bitmap grab(int w, int h) throws Exception {
        if (sShot == null) sShot = Class.forName("android.view.SurfaceControl")
                .getMethod("screenshot", android.graphics.Rect.class, int.class, int.class, int.class);
        Bitmap b = (Bitmap) sShot.invoke(null, new android.graphics.Rect(0, 0, sDispW, sDispH), w, h, 0);
        if (b == null) throw new IllegalStateException("screenshot=null");
        if (b.getConfig() == Bitmap.Config.HARDWARE) {   // P คืน hardware bitmap → อ่านกลับมาเป็นพิกเซลก่อน
            Bitmap s = b.copy(Bitmap.Config.ARGB_8888, false);
            b.recycle();
            b = s;
        }
        return b;
    }

    /** ตรวจหน้า 360° จากภาพทั้งจอที่ย่อแล้ว (กว้าง ≥ 960 ให้เส้นคั่น 8 px ยังเหลือ ≥ 4 px) */
    private static boolean detect(Bitmap full) {
        int fw = full.getWidth(), fh = full.getHeight();
        int x = (DIV_X0 + DIV_X1) / 2 * fw / 1920, xl = (DIV_X0 - 12) * fw / 1920, xr = (DIV_X1 + 12) * fw / 1920;
        int lit = 0, n = 0;
        for (int y = fh / 5; y < fh - 10; y += Math.max(1, fh / 12), n++) {
            if (rgb(full.getPixel(x, y)) > 30) return false;
            if (rgb(full.getPixel(xl, y)) > 60 || rgb(full.getPixel(xr, y)) > 60) lit++;
        }
        return lit * 2 > n;
    }

    private static int rgb(int c) { return ((c >> 16) & 0xff) + ((c >> 8) & 0xff) + (c & 0xff); }

    /** หน้า 360° อยู่โหมด 3D ไหม: ปุ่มลูกบาศก์ซ้ายบนพื้นน้ำเงิน (19,104,251) ตอน 3D · เทาเข้ม (22,26,32) ตอน 2D
     *  @return 1 = 3D, 0 = 2D, -1 = ไม่ใช่หน้า 360° / จับภาพไม่ได้ */
    static synchronized int is3d() {
        try {
            Bitmap d = grab(960, 960 * sDispH / sDispW);
            try {
                boolean vis = detect(d);
                sVisible = vis; sVisAt = System.currentTimeMillis();
                if (!vis) return -1;
                int blue = 0;
                for (int[] p : new int[][]{{80, 45}, {100, 40}, {85, 30}}) {   // พื้นปุ่ม (160..215, 50..95 ที่ 1920) ย่อครึ่ง
                    int c = d.getPixel(p[0] * d.getWidth() / 960, p[1] * d.getHeight() / 540);
                    if ((c & 0xff) > 200 && ((c >> 16) & 0xff) < 80) blue++;
                }
                return blue >= 2 ? 1 : 0;
            } finally { d.recycle(); }
        } catch (Throwable t) { return -1; }
    }

    private static byte[] fastJpeg(int maxW, int quality, String view) throws Exception {
        int[] c = cropRect(view, sDispW, sDispH);
        int ow = maxW > 0 ? Math.min(maxW, c[2]) : c[2];
        double s = ow / (double) c[2];
        int fw = Math.max(1, (int) Math.round(sDispW * s)), fh = Math.max(1, (int) Math.round(sDispH * s));
        Bitmap full = grab(fw, fh);
        long now = System.currentTimeMillis();
        if (fw >= 960) { sVisible = detect(full); sVisAt = now; }
        else if (now - sVisAt > 700) {   // ภาพเล็กเกินจะตรวจ → จับ 960×540 แยกทุก ~0.7 วิ
            Bitmap d = grab(960, 960 * sDispH / sDispW);
            sVisible = detect(d);
            d.recycle();
            sVisAt = now;
        }
        int x = (int) Math.round(c[0] * s), y = (int) Math.round(c[1] * s);
        int w = Math.min(fw - x, (int) Math.round(c[2] * s)), h = Math.min(fh - y, (int) Math.round(c[3] * s));
        Bitmap b = (x == 0 && y == 0 && w == fw && h == fh) ? full : Bitmap.createBitmap(full, x, y, w, h);
        ByteArrayOutputStream bo = new ByteArrayOutputStream(64 * 1024);
        b.compress(Bitmap.CompressFormat.JPEG, Math.max(30, Math.min(95, quality)), bo);
        if (b != full) b.recycle();
        full.recycle();
        return bo.toByteArray();
    }

    /** ภาพหน้าจอปัจจุบันเป็น JPEG (ตัดตาม view, ย่อกว้างไม่เกิน maxW) · cache สั้น ๆ ให้หลายคนดูพร้อมกันไม่จับซ้ำ */
    static synchronized byte[] snapshot(int maxW, int quality, String view) {
        maxW = Math.max(64, Math.min(1920, maxW));   // Fable M3: w แปลก ๆ (เช่น w=1) เคยทำทางเร็วพังถาวร
        long now = System.currentTimeMillis();
        String key = maxW + "/" + quality + "/" + view;
        if (sLastJpeg != null && key.equals(sLastKey) && now - sLastAt < 60) return sLastJpeg;
        if (sFastBroken && now - sFastBrokenAt > 600_000) sFastBroken = false;   // ไม่ล็อกถาวร: ลองทางเร็วใหม่ทุก 10 นาที
        if (!sFastBroken) {
            try {
                byte[] j = fastJpeg(maxW, quality, view);
                sMode = "surface";
                sLastMs = System.currentTimeMillis() - now;
                sLastJpeg = j; sLastKey = key; sLastAt = System.currentTimeMillis();
                return j;
            } catch (Throwable t) {
                Throwable c = t instanceof java.lang.reflect.InvocationTargetException ? t.getCause() : t;
                Log.w(TAG, "SurfaceControl.screenshot ใช้ไม่ได้ → ใช้ screencap แทน: " + c);
                sFastBroken = true; sFastBrokenAt = now;
            }
        }
        sMode = "screencap";
        byte[] j = viaScreencap(maxW, quality, view, key);
        sLastMs = System.currentTimeMillis() - now;
        return j;
    }

    private static byte[] viaScreencap(int maxW, int quality, String view, String key) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"/system/bin/screencap"});   // raw RGBA เร็วกว่า -p (PNG)
            byte[] raw = readAll(p.getInputStream(), 9 * 1024 * 1024);
            p.waitFor();
            if (raw.length < 16) { Log.w(TAG, "screencap สั้น " + raw.length); return null; }
            ByteBuffer hb = ByteBuffer.wrap(raw, 0, 12).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int w = hb.getInt(), h = hb.getInt(), fmt = hb.getInt();
            long px = (long) w * h * 4;
            int hdr = raw.length - px == 16 ? 16 : 12;   // Android 10+ เพิ่ม dataspace อีก 4 ไบต์
            if (w <= 0 || h <= 0 || raw.length < hdr + px) { Log.w(TAG, "screencap header แปลก w=" + w + " h=" + h + " len=" + raw.length); return null; }
            if (fmt != 1 && fmt != 2) Log.w(TAG, "screencap format=" + fmt + " (คาด RGBA)");
            // ต้องเป็น direct buffer: heap buffer ที่มี offset (ByteBuffer.wrap(raw, hdr, n)) ทำ native crash
            // "Invalid address passed to free" ใน copyPixelsFromBuffer บน Android 9 (เจอ 2 ธ.ค.)
            if (sPix == null || sPix.capacity() < px) sPix = ByteBuffer.allocateDirect((int) px);
            sPix.clear();
            sPix.put(raw, hdr, (int) px);
            sPix.flip();
            sVisible = looksLikeAvm(raw, hdr, w, h);
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(sPix);   // ARGB_8888 ในหน่วยความจำเรียง R,G,B,A = ตรงกับ screencap RGBA
            int[] c = cropRect(view, w, h);
            Bitmap out = bmp;
            if (c[0] != 0 || c[1] != 0 || c[2] != w || c[3] != h) {
                out = Bitmap.createBitmap(bmp, c[0], c[1], c[2], c[3]);
                if (out != bmp) bmp.recycle();
            }
            if (maxW > 0 && out.getWidth() > maxW) {
                Bitmap s = Bitmap.createScaledBitmap(out, maxW, Math.max(1, out.getHeight() * maxW / out.getWidth()), true);
                if (s != out) out.recycle();
                out = s;
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream(256 * 1024);
            out.compress(Bitmap.CompressFormat.JPEG, Math.max(30, Math.min(95, quality)), bo);
            out.recycle();
            sLastJpeg = bo.toByteArray();
            sLastKey = key;
            sLastAt = System.currentTimeMillis();
            return sLastJpeg;
        } catch (Throwable t) {
            Log.w(TAG, "snapshot: " + t);
            return null;
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
    }

    static byte[] readAll(InputStream in, int cap) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(cap);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    // ---------- อัดวิดีโอ ----------

    static synchronized boolean recording() {
        if (sRec == null) return false;
        try { sRec.exitValue(); sRec = null; return false; }   // จบแล้ว (ครบเวลา)
        catch (IllegalThreadStateException stillRunning) { return true; }
    }

    /** เริ่มอัดหน้าจอ sec วิ (5..180) → /sdcard/EX2DASH/avm_YYYYMMDD_HHMMSS.mp4 · คืน null = สำเร็จ, ไม่งั้นข้อความ error */
    static synchronized String startRecord(int sec) {
        if (recording()) return "busy";
        sec = Math.max(5, Math.min(MAX_SEC, sec));
        try {
            prune();
            String name = "avm_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
            DIR.mkdirs();
            File f = new File(DIR, name);
            sRec = new ProcessBuilder("/system/bin/screenrecord", "--time-limit", String.valueOf(sec),
                    "--bit-rate", "6000000", f.getAbsolutePath()).redirectErrorStream(true).start();
            drain(sRec);
            sRecFile = f;
            sRecEnd = System.currentTimeMillis() + sec * 1000L;
            Log.i(TAG, "อัด " + sec + " วิ → " + f);
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "startRecord: " + t);
            sRec = null;
            return String.valueOf(t.getMessage());
        }
    }

    /** หยุดอัด: ส่ง SIGINT ให้ screenrecord ปิดไฟล์ mp4 ให้เรียบร้อย (kill ตรง ๆ ไฟล์จะเล่นไม่ได้) */
    static void stopRecord() {
        Process p;
        synchronized (AvmCapture.class) { p = sRec; }
        if (p == null) return;
        try { Runtime.getRuntime().exec(new String[]{"pkill", "-INT", "screenrecord"}).waitFor(); } catch (Throwable ignored) {}   // uid เดียวกัน ไม่ต้อง su
        for (int i = 0; i < 30 && stillRunning(p); i++) {
            try { Thread.sleep(100); } catch (InterruptedException ignored) {}
        }
        if (stillRunning(p)) try { p.destroy(); } catch (Throwable ignored) {}
        synchronized (AvmCapture.class) { if (sRec == p) sRec = null; }
    }

    private static boolean stillRunning(Process p) {
        try { p.exitValue(); return false; } catch (IllegalThreadStateException e) { return true; }
    }

    static synchronized JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            boolean rec = recording();
            o.put("recording", rec);
            if (rec) {
                o.put("file", sRecFile.getName());
                o.put("left", Math.max(0, (sRecEnd - System.currentTimeMillis()) / 1000));
            }
        } catch (Throwable ignored) {}
        return o;
    }

    // ---------- คลิป ----------

    static File[] files() {
        File[] all = DIR.listFiles();
        if (all == null) return new File[0];
        java.util.ArrayList<File> l = new java.util.ArrayList<File>();
        File rec = recording() ? sRecFile : null;   // Fable M9: ไฟล์ที่กำลังอัด = ยังไม่มี moov → เล่น/โหลดไม่ได้ ไม่แสดง
        for (File f : all) if (f.isFile() && f.getName().endsWith(".mp4") && !f.equals(rec)) l.add(f);
        File[] fs = l.toArray(new File[0]);
        Arrays.sort(fs, new Comparator<File>() {
            public int compare(File a, File b) { return Long.compare(b.lastModified(), a.lastModified()); }
        });
        return fs;
    }

    static JSONObject clips() {
        JSONObject o = status();
        JSONArray a = new JSONArray();
        try {
            for (File f : files()) {
                a.put(new JSONObject().put("f", f.getName()).put("size", f.length()).put("at", f.lastModified()));
            }
            o.put("clips", a);
            o.put("dir", DIR.getAbsolutePath());
        } catch (Throwable ignored) {}
        return o;
    }

    /** ไฟล์คลิปจากชื่อ (กัน path traversal: รับเฉพาะชื่อ avm_*.mp4 ในโฟลเดอร์เรา) */
    static File clip(String name) {
        if (name == null || !name.matches("avm_[0-9_]+\\.mp4")) return null;
        File f = new File(DIR, name);
        if (recording() && f.equals(sRecFile)) return null;   // ยังอัดอยู่ (กันโหลด/ลบไฟล์ครึ่ง ๆ)
        return f.isFile() ? f : null;
    }

    static boolean delete(String name) {
        File f = clip(name);
        if (f == null) return false;
        return f.delete();
    }

    /** อ่าน output ของ screenrecord ทิ้ง (กัน pipe เต็มแล้ว process ค้าง) และ log บรรทัดที่บอกปัญหา */
    private static void drain(final Process p) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
                    String ln;
                    while ((ln = br.readLine()) != null) Log.i(TAG, "screenrecord: " + ln);
                    Log.i(TAG, "screenrecord จบ exit=" + p.waitFor());
                } catch (Throwable ignored) {}
            }
        }, "avm-rec-log");
        t.setDaemon(true);
        t.start();
    }

    /** ลบคลิปเก่าสุดจนรวมไม่เกิน MAX_BYTES */
    static void prune() {
        File[] fs = files();
        long total = 0;
        for (File f : fs) total += f.length();
        for (int i = fs.length - 1; i >= 0 && total > MAX_BYTES; i--) {
            long len = fs[i].length();
            if (delete(fs[i].getName())) total -= len;
        }
    }
}
