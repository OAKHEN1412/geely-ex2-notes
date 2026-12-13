package com.oakhen.ex2dev;

/** ทดสอบ AotKeeper.decide / due / parseResult บนคอม: bash devkit/test/run_aot_test.sh */
public class AotKeeperTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static final long M = 60_000, H = 60 * M, NOW = 1_800_000_000_000L;
    static final Integer P = 4, D = 1, R = 2, N = 3;

    public static void main(String[] a) {
        long fresh = NOW - 2 * H;        // sweep เมื่อ 2 ชม. ก่อน
        long old = NOW - 25 * H;         // sweep เก่ากว่า 24 ชม.

        System.out.println("1) ปิดสวิตช์ -> ไม่ทำ (ไม่ว่าอย่างอื่นจะเป็นอะไร)");
        check(AotKeeper.decide(true, NOW, 0, P, true, false) == AotKeeper.DISABLED_MS, "dirty + P + adbd แต่ปิดสวิตช์");
        check(AotKeeper.decide(false, NOW, fresh, null, false, false) == AotKeeper.DISABLED_MS, "ปิดสวิตช์ idle");
        check(AotKeeper.DISABLED_MS != AotKeeper.RUN, "DISABLED ไม่ใช่ RUN");

        System.out.println("2) ไม่ dirty และ sweep < 24 ชม. -> idle 30 นาที (ไม่แคร์เกียร์/adbd)");
        check(AotKeeper.decide(false, NOW, fresh, P, true, true) == AotKeeper.IDLE_MS, "จอด P ก็ยัง idle");
        check(AotKeeper.decide(false, NOW, fresh, D, false, true) == AotKeeper.IDLE_MS, "เกียร์ D ก็ idle (ไม่ใช่ WAIT)");
        check(AotKeeper.decide(false, NOW, fresh, null, false, true) == AotKeeper.IDLE_MS, "อ่านเกียร์ไม่ได้ก็ idle");
        check(AotKeeper.decide(false, NOW, NOW - 24 * H + 1, P, true, true) == AotKeeper.IDLE_MS, "ขอบ: 23:59:59.999 ยัง idle");
        check(AotKeeper.IDLE_MS == 30 * M, "idle = 30 นาที");

        System.out.println("3) dirty หรือ sweep >= 24 ชม. แต่ไม่ใช่ P / อ่านไม่ได้ / adbd ไม่ฟัง -> รอ 2 นาที");
        check(AotKeeper.decide(true, NOW, fresh, D, true, true) == AotKeeper.WAIT_MS, "dirty เกียร์ D");
        check(AotKeeper.decide(true, NOW, fresh, R, true, true) == AotKeeper.WAIT_MS, "dirty เกียร์ R");
        check(AotKeeper.decide(true, NOW, fresh, N, true, true) == AotKeeper.WAIT_MS, "dirty เกียร์ N");
        check(AotKeeper.decide(true, NOW, fresh, null, true, true) == AotKeeper.WAIT_MS, "dirty อ่านเกียร์ไม่ได้");
        check(AotKeeper.decide(true, NOW, fresh, P, false, true) == AotKeeper.WAIT_MS, "dirty P แต่ adbd ไม่ฟัง");
        check(AotKeeper.decide(false, NOW, old, D, true, true) == AotKeeper.WAIT_MS, "sweep เก่า เกียร์ D");
        check(AotKeeper.decide(false, NOW, old, P, false, true) == AotKeeper.WAIT_MS, "sweep เก่า P adbd ไม่ฟัง");
        check(AotKeeper.WAIT_MS == 2 * M, "wait = 2 นาที");

        System.out.println("4) สั่งรัน");
        check(AotKeeper.decide(true, NOW, fresh, P, true, true) == AotKeeper.RUN, "dirty + P + adbd");
        check(AotKeeper.decide(false, NOW, old, P, true, true) == AotKeeper.RUN, "sweep เก่า + P + adbd");
        check(AotKeeper.decide(false, NOW, 0, P, true, true) == AotKeeper.RUN, "ไม่เคย sweep (0) + P");
        check(AotKeeper.decide(false, NOW, NOW - 24 * H, P, true, true) == AotKeeper.RUN, "ขอบ: ครบ 24 ชม. พอดี");
        check(AotKeeper.decide(true, NOW, 0, P, true, true) == AotKeeper.RUN, "dirty + ไม่เคย sweep");

        System.out.println("5) นาฬิกาถอยหลัง (lastSweep อยู่อนาคต) -> ถือว่าถึงเวลา ไม่ค้าง idle");
        check(AotKeeper.decide(false, NOW, NOW + 3 * H, P, true, true) == AotKeeper.RUN, "lastSweep > now");
        check(AotKeeper.due(false, NOW, NOW + 1), "due(lastSweep>now)");
        check(!AotKeeper.due(false, NOW, NOW), "ไม่ due ทันทีหลัง sweep");

        System.out.println("6) parseResult: ผลต้องใหม่กว่าตอนสั่ง");
        long L = NOW;                     // ms ตอนสั่ง
        long ts = L / 1000;               // วินาที
        String done = ts + "|2026-12-12 10:00:00|AOT_DONE com.x speed 12s\nAOT_END\n";
        check(AotKeeper.parseResult(done, L) == AotKeeper.R_DONE, "DONE ใหม่");
        check(AotKeeper.parseResult((ts + 30) + "|d|AOT_FAIL com.x\nAOT_END", L) == AotKeeper.R_FAIL, "FAIL ใหม่");
        check(AotKeeper.parseResult((ts + 30) + "|d|AOT_NONE\nAOT_END", L) == AotKeeper.R_NONE, "NONE ใหม่");
        check(AotKeeper.parseResult((ts - 100) + "|d|AOT_DONE com.x speed 1s\nAOT_END", L) == AotKeeper.R_PENDING, "ผลเก่า (ก่อนสั่ง) = ยังไม่มีผลใหม่");
        check(AotKeeper.parseResult((ts - 100) + "|d|AOT_NONE\nAOT_BUSY\nAOT_END", L) == AotKeeper.R_BUSY, "ผลเก่า + lock = BUSY");
        check(AotKeeper.parseResult(done + "AOT_BUSY\n", L) == AotKeeper.R_BUSY, "BUSY ชนะผลใหม่ (มีรอบอื่นรันอยู่)");
        check(AotKeeper.parseResult("AOT_MISSING\nAOT_END\n", L) == AotKeeper.R_MISSING, "ไม่มีสคริปต์");
        check(AotKeeper.parseResult("AOT_END\n", L) == AotKeeper.R_PENDING, "log ว่าง");
        check(AotKeeper.parseResult(null, L) == AotKeeper.R_PENDING, "null");
        check(AotKeeper.parseResult("ADB_START\r\n" + ts + "|d|AOT_DONE p speed 3s\r\nAOT_END\r\n", L) == AotKeeper.R_DONE, "CRLF + ADB_START");
        check(AotKeeper.parseResult("xx|d|AOT_DONE p\n", L) == AotKeeper.R_PENDING, "epoch เพี้ยน");
        check(AotKeeper.parseResult((ts) + "|d|AOT_DONE p speed 3s", (ts) * 1000 + 999) == AotKeeper.R_DONE, "ขอบ: วินาทีเดียวกับตอนสั่ง ยังนับ");
        check(AotKeeper.parseResult((ts) + "|d|AOT_DONE p speed 3s", (ts + 1) * 1000) == AotKeeper.R_PENDING, "ขอบ: วินาทีก่อนตอนสั่ง ไม่นับ");

        System.out.println("shouldAbort: ออกจาก P ระหว่างคอมไพล์ -> หยุด");
        check(!AotKeeper.shouldAbort(4, 0, NOW), "P = ไม่หยุด");
        check(AotKeeper.shouldAbort(8, 0, NOW) && AotKeeper.shouldAbort(2, 0, NOW) && AotKeeper.shouldAbort(1, 0, NOW), "D/R/N = หยุดทันที");
        check(!AotKeeper.shouldAbort(null, NOW - 9_999, NOW), "อ่านไม่ได้ 9.9 วิ ยังไม่หยุด");
        check(AotKeeper.shouldAbort(null, NOW - 10_001, NOW), "อ่านไม่ได้เกิน 10 วิ = หยุด");
        check(!AotKeeper.shouldAbort(null, 0, NOW), "เพิ่งอ่านไม่ได้ครั้งแรก (since=0) ไม่หยุด");
        check(AotKeeper.GEAR_WATCH_MS == 2000, "เช็กทุก 2 วิ");

        System.out.println();
        System.out.println(fail == 0 ? "ผ่านทั้งหมด" : "ล้มเหลว " + fail + " ข้อ");
        if (fail > 0) System.exit(1);
    }
}
