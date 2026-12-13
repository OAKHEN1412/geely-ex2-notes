package com.oakhen.ex2dev;

import java.util.Locale;

/**
 * ประเมินว่า "กำลังชาร์จ" จากแบตที่เพิ่มขึ้นขณะจอดเกียร์ P (Java ล้วน — ทดสอบบนคอม: devkit/test/run_charge_test.sh)
 * ⚠️ ยังไม่มี property สถานะชาร์จที่ยืนยันบนรถ: ในรายการ property ของรถ (dumpsys car_service) มี VEH_CHARGE_STS 0x2140a144,
 *    CHARGE_CONNECTOR_STS 0x2140a143, EV_CHARGE_PORT_CONNECTED 0x1120030b แต่ยังไม่รู้ความหมายของค่า → ไม่ใช้ ใช้การอนุมานแทน
 *  - เริ่มชาร์จ: จอด P แล้วแบตสูงกว่าค่าต่ำสุดตั้งแต่จอด ≥ 1.5%
 *  - ถึงเป้า: ชาร์จอยู่และแบต ≥ เป้า (เป้า 100 = ไม่แจ้งถึงเป้า แจ้งเฉพาะตอนเสร็จ)
 *  - เสร็จ/หยุด: ชาร์จอยู่แล้วแบตไม่เพิ่มเลย 30 นาที (ช่วงท้าย ๆ ใกล้เต็มชาร์จช้า จึงเผื่อนาน)
 *  - ออกจาก P = จบรอบ (ไม่แจ้ง)
 *  - จอ/รถหลับ (ไม่มีตัวอย่างนาน ≥ 5 นาที) แล้วแบตเพิ่มตอนตื่น → แจ้ง "ชาร์จระหว่างจอหลับ X→Y%" ครั้งเดียว (SLEPT) แทนเริ่ม/ถึงเป้าที่เวลาไม่จริง
 */
final class ChargeDetect {
    static final double RISE_START = 1.5;
    static final long STALL_MS = 30 * 60000L;
    static final long GAP_MS = 5 * 60000L;
    static final int NONE = 0, STARTED = 1, TARGET = 2, FINISHED = 3, SLEPT = 4;

    boolean charging, targetSent;
    double baseSoc = -1, maxSoc = -1, startSoc = -1, lastSoc = -1, sleptFrom, sleptTo;
    long riseAt, startAt, lastAt;

    /** ป้อนค่าหนึ่งชุด (ทุก ~1 นาที) · gear null = อ่านไม่ได้ (รถหลับ) ถือว่าจอดอยู่ · คืนเหตุการณ์ (ครั้งละหนึ่ง) */
    int onSample(long now, Double soc, Integer gear, int target) {
        if (soc == null || soc < 0 || soc > 100) return NONE;
        long prevAt = lastAt;
        double prevSoc = lastSoc;
        lastAt = now;
        lastSoc = soc;
        boolean parked = gear == null || gear == TripState.GEAR_P;
        if (!parked) { reset(); return NONE; }
        if (baseSoc < 0) { baseSoc = soc; maxSoc = soc; riseAt = now; return NONE; }
        if (prevAt > 0 && prevSoc >= 0 && now - prevAt >= GAP_MS && soc - prevSoc >= RISE_START) {
            // ตัวอย่างขาดช่วง (จอ/รถหลับ) แล้วแบตเพิ่ม → สรุปครั้งเดียว ไม่ยิง STARTED/TARGET ด้วยเวลาตอนตื่น
            sleptFrom = prevSoc; sleptTo = soc;
            if (!charging) { charging = true; startSoc = prevSoc; startAt = prevAt; }
            baseSoc = Math.min(baseSoc, prevSoc);
            maxSoc = soc; riseAt = now;
            targetSent = target <= 0 || target >= 100 || soc >= target;   // ถึงเป้าระหว่างหลับ = รวมอยู่ในสรุปแล้ว
            return SLEPT;
        }
        if (soc > maxSoc + 0.05) { maxSoc = soc; riseAt = now; }
        if (!charging) {
            if (soc < baseSoc) { baseSoc = soc; maxSoc = soc; }   // แบตลด (เปิดแอร์ตอนจอด) → ฐานใหม่
            if (soc - baseSoc >= RISE_START) {
                charging = true; startSoc = baseSoc; startAt = now;
                targetSent = baseSoc >= target;   // เริ่มชาร์จตอนเกินเป้าอยู่แล้ว → ไม่แจ้งถึงเป้า
                return STARTED;
            }
            return NONE;
        }
        if (!targetSent && target > 0 && target < 100 && soc >= target) { targetSent = true; return TARGET; }
        if (now - riseAt >= STALL_MS) {
            charging = false;
            baseSoc = soc; maxSoc = soc; riseAt = now;   // ถ้าแบตเพิ่มอีก = เริ่มรอบใหม่
            return FINISHED;
        }
        return NONE;
    }

    void reset() { charging = false; targetSent = false; baseSoc = -1; maxSoc = -1; startSoc = -1; riseAt = 0; startAt = 0; }

    String save() {
        return String.format(Locale.US, "%b,%b,%.1f,%.1f,%.1f,%d,%d,%d,%.1f", charging, targetSent, baseSoc, maxSoc, startSoc, riseAt, startAt, lastAt, lastSoc);
    }

    static ChargeDetect load(String s) {
        ChargeDetect d = new ChargeDetect();
        if (s == null || s.isEmpty()) return d;
        try {
            String[] f = s.split(",");
            d.charging = Boolean.parseBoolean(f[0]); d.targetSent = Boolean.parseBoolean(f[1]);
            d.baseSoc = Double.parseDouble(f[2]); d.maxSoc = Double.parseDouble(f[3]); d.startSoc = Double.parseDouble(f[4]);
            d.riseAt = Long.parseLong(f[5]); d.startAt = Long.parseLong(f[6]); d.lastAt = Long.parseLong(f[7]);
            d.lastSoc = f.length > 8 ? Double.parseDouble(f[8]) : -1;
        } catch (Throwable e) { return new ChargeDetect(); }
        return d;
    }
}
