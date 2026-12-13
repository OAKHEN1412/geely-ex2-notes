package com.oakhen.ex2dev;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * อ่าน energy.csv แบบเพิ่มทีละส่วน (Java ล้วน — ทดสอบบนคอม: devkit/test/run_energytail_test.sh)
 * เดิม EnergyApi.summary() อ่าน+แยกไฟล์ทั้งก้อน (≤ ~1.8 MB) ทุก 15 วิ → ตอนนี้จำตัวอย่างที่แยกแล้ว + ตำแหน่งไบต์ที่อ่านถึง
 * แล้วอ่านเฉพาะส่วนที่ต่อท้ายมา (เฉพาะบรรทัดที่จบด้วย \n แล้ว) · ไฟล์หดลง/ถูกตัด (gen เปลี่ยน) = อ่านใหม่ทั้งไฟล์
 */
final class EnergyTail {
    private final List<EnergyMath.Sample> all = new ArrayList<EnergyMath.Sample>();
    private long offset, gen = Long.MIN_VALUE, lastT;
    long fullReads, bytesRead;   // สถิติ (ใช้ในเทส)

    /** ตัวอย่างตั้งแต่ sinceMs (เรียงตามเวลา · บรรทัดเสีย/เวลาถอยหลัง/เกินอนาคต 1 วัน ถูกข้าม) · gen = ตัวนับที่เปลี่ยนเมื่อไฟล์ถูกเขียนทับ (compact) */
    synchronized List<EnergyMath.Sample> read(File f, long gen, long sinceMs, long nowMs, long keepMs) {
        try {
            refresh(f, gen, nowMs, keepMs);
        } catch (Throwable t) {
            reset();   // อ่านพลาด → ครั้งหน้าเริ่มใหม่
            return new ArrayList<EnergyMath.Sample>();
        }
        List<EnergyMath.Sample> out = new ArrayList<EnergyMath.Sample>();
        for (EnergyMath.Sample s : all) if (s.t >= sinceMs) out.add(s);
        return out;
    }

    private void reset() { all.clear(); offset = 0; lastT = 0; gen = Long.MIN_VALUE; }

    private void refresh(File f, long g, long nowMs, long keepMs) throws Exception {
        if (!f.exists()) { reset(); return; }
        long len = f.length();
        if (g != gen || len < offset) { reset(); gen = g; fullReads++; }
        if (len == offset) return;
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        byte[] buf;
        try {
            raf.seek(offset);
            buf = new byte[(int) (len - offset)];
            raf.readFully(buf);
        } finally { raf.close(); }
        bytesRead += buf.length;
        int end = -1;
        for (int i = buf.length - 1; i >= 0; i--) if (buf[i] == '\n') { end = i; break; }
        if (end < 0) return;   // ยังไม่มีบรรทัดที่จบสมบูรณ์
        String text = new String(buf, 0, end, "UTF-8");
        long future = nowMs + 24 * 3600000L;
        for (String line : text.split("\n", -1)) {
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            EnergyMath.Sample x = EnergyMath.Sample.parse(line);
            if (x == null || x.t > future || x.t < lastT) continue;
            all.add(x); lastT = x.t;
        }
        offset += end + 1;
        long cut = nowMs - keepMs - 24 * 3600000L;   // ทิ้งของเก่าเกิน (ไม่ให้โตไม่จำกัดถ้าไม่มี compact)
        int drop = 0;
        while (drop < all.size() && all.get(drop).t < cut) drop++;
        if (drop > 0) all.subList(0, drop).clear();
    }
}
