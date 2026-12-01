package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * บันทึกพลังงานแบบละเอียด (files/energy.csv) — เกาะ tick ของ TripLog (ไม่มีลูปอ่าน VHAL ของตัวเอง)
 *  - ขับอยู่: เก็บทุก 30 วิ + ทันทีเมื่อเลขแบตเปลี่ยน/เริ่ม-จบทริป (จับ "ขอบ" ของ % แบตให้แม่น)
 *  - จอดอยู่ (จอเปิด): ทุก 10 นาที หรือเมื่อแบตเปลี่ยน (ห่างกัน ≥ 1 นาที) · จอดับ = ไม่เก็บ
 *  - อ่านระยะที่รถบอก/แอร์/อุณหภูมิ เฉพาะตอนจะเขียน (ไม่เพิ่ม binder call ทุก 5 วิ)
 *  - เขียนทีละบรรทัดแบบ append (ไฟดับกลางบรรทัด → บรรทัดเสียถูกข้ามตอนอ่าน + ขึ้นบรรทัดใหม่ก่อนเขียนต่อ)
 *  - เก็บ 30 วัน · ไฟล์ไม่เกิน ~1.8 MB (ตัดของเก่าวันละครั้ง ผ่านไฟล์ .tmp แล้ว rename)
 *  ไม่สั่งรถ (อ่านอย่างเดียว) · ทุกเมธอดที่อ่าน VHAL เรียกจาก tick บน Vhal.thread() เท่านั้น
 */
final class EnergyLog {
    static final String TAG = "EX2Energy";
    static final long DRIVE_EVERY_MS = 30000, PARK_EVERY_MS = 600000, PARK_SOC_MIN_MS = 60000;
    static final long KEEP_MS = 30L * 24 * 3600 * 1000, COMPACT_EVERY_MS = 6L * 3600 * 1000;
    static final long MAX_BYTES = 1800000;

    private static long sLastWrite, sLastCompact;
    private static double sLastSoc = Double.NaN;
    private static boolean sLastActive, sTailChecked;

    // ค่าล่าสุดในหน่วยความจำ (EnergyApi ใช้แทนการอ่าน VHAL ซ้ำ)
    static volatile double liveSoc = Double.NaN, liveRange = Double.NaN;
    static volatile long liveAt, rangeAt;

    private EnergyLog() {}

    static File file(Context c) { return new File(c.getFilesDir(), "energy.csv"); }

    /** hook จาก TripLog.tick (จอเปิด) · ไม่ throw */
    static void onTick(Context app, Double kmh, Float odo, Double soc, boolean active) {
        try {
            long now = System.currentTimeMillis();
            if (soc != null) { liveSoc = soc; liveAt = now; }
            boolean driving = active || (kmh != null && kmh > 3);
            boolean socChanged = soc != null && (Double.isNaN(sLastSoc) || Math.abs(soc - sLastSoc) >= 0.05);
            long since = now - sLastWrite;
            boolean due = since >= (driving ? DRIVE_EVERY_MS : PARK_EVERY_MS)
                    || active != sLastActive
                    || (socChanged && (driving || since >= PARK_SOC_MIN_MS));
            if (!due) return;

            EnergyMath.Sample s = new EnergyMath.Sample();
            s.t = now;
            if (odo != null) s.odo = odo;
            if (soc != null) s.soc = soc;
            if (kmh != null) s.kmh = kmh;
            s.drive = active;
            Integer r = Vhal.getInt(app, WebDash.RANGE, TripLog.GLOBAL);
            if (r != null) s.range = r;
            else { Float rf = Vhal.getFloat(app, WebDash.RANGE, TripLog.GLOBAL); if (rf != null) s.range = rf; }
            if (!Double.isNaN(s.range) && s.range >= 0 && s.range < 2000) { liveRange = s.range; rangeAt = now; } else s.range = Double.NaN;
            Boolean ac = Vhal.getBool(app, Vhal.HVAC_AC_ON, Vhal.HVAC_AREAS);
            if (ac != null) s.ac = ac ? 1 : 0;
            Float temp = Vhal.getFloat(app, Vhal.HVAC_TEMP, Vhal.TEMP_AREAS);
            if (temp != null && temp > 10 && temp < 40) s.temp = temp;

            append(app, s.csv());
            sLastWrite = now; sLastActive = active;
            if (soc != null) sLastSoc = soc;
            if (now - sLastCompact > COMPACT_EVERY_MS) { sLastCompact = now; compactIfNeeded(app, now); }
        } catch (Throwable t) { Log.w(TAG, "tick", t); }
    }

    private static synchronized void append(Context c, String line) {
        File f = file(c);
        try {
            String prefix = "";
            if (!sTailChecked) {   // บรรทัดท้ายค้างจากไฟดับ → ขึ้นบรรทัดใหม่ก่อน ไม่ให้ต่อกันเป็นบรรทัดเสียสองบรรทัด
                sTailChecked = true;
                if (f.length() > 0) {
                    RandomAccessFile raf = new RandomAccessFile(f, "r");
                    try { raf.seek(f.length() - 1); if (raf.read() != '\n') prefix = "\n"; } finally { raf.close(); }
                }
            }
            FileOutputStream o = new FileOutputStream(f, true);
            try { o.write((prefix + line + "\n").getBytes("UTF-8")); } finally { o.close(); }
        } catch (Throwable t) { Log.w(TAG, "append", t); }
    }

    /** ตัดของเก่ากว่า 30 วัน / ไฟล์ใหญ่เกิน — อ่านบรรทัดแรกก่อน ถ้ายังไม่ถึงเกณฑ์ก็ไม่ทำอะไร */
    private static synchronized void compactIfNeeded(Context c, long now) {
        File f = file(c);
        if (!f.exists()) return;
        long cut = now - KEEP_MS;
        boolean old = false;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String s;
                while ((s = r.readLine()) != null) {
                    EnergyMath.Sample x = EnergyMath.Sample.parse(s);
                    if (x != null) { old = x.t < cut - 24 * 3600000L; break; }   // เผื่อ 1 วัน → ตัดวันละครั้ง
                }
            } finally { r.close(); }
        } catch (Throwable t) { Log.w(TAG, "compact check", t); return; }
        if (!old && f.length() <= MAX_BYTES) return;
        List<String> keep = new ArrayList<String>();
        long bytes = 0;
        for (EnergyMath.Sample x : read(c, cut)) { String l = x.csv(); keep.add(l); bytes += l.length() + 1; }
        int from = 0;
        while (bytes > MAX_BYTES * 3 / 4 && from < keep.size()) bytes -= keep.get(from++).length() + 1;
        try {
            File tmp = new File(c.getFilesDir(), "energy.csv.tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            try {
                StringBuilder b = new StringBuilder();
                for (int i = from; i < keep.size(); i++) b.append(keep.get(i)).append('\n');
                o.write(b.toString().getBytes("UTF-8"));
                o.getFD().sync();
            } finally { o.close(); }
            if (!tmp.renameTo(f)) Log.w(TAG, "rename failed");
            Log.i(TAG, "ตัดบันทึกพลังงาน เหลือ " + (keep.size() - from) + " แถว");
        } catch (Throwable t) { Log.w(TAG, "compact", t); }
    }

    /** ตัวอย่างตั้งแต่ sinceMs (เรียงตามเวลา) · บรรทัดเสียถูกข้าม */
    static synchronized List<EnergyMath.Sample> read(Context c, long sinceMs) {
        List<EnergyMath.Sample> out = new ArrayList<EnergyMath.Sample>();
        File f = file(c);
        if (!f.exists()) return out;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String s;
                long lastT = 0, future = System.currentTimeMillis() + 24 * 3600000L;
                while ((s = r.readLine()) != null) {
                    EnergyMath.Sample x = EnergyMath.Sample.parse(s);
                    if (x == null || x.t < sinceMs || x.t > future || x.t < lastT) continue;   // นาฬิกาเพี้ยน/ถอยหลัง (ตั้งเวลาใหม่) = ข้าม
                    out.add(x); lastT = x.t;
                }
            } finally { r.close(); }
        } catch (Throwable t) { Log.w(TAG, "read", t); }
        return out;
    }

    static long sizeBytes(Context c) { File f = file(c); return f.exists() ? f.length() : 0; }
}
