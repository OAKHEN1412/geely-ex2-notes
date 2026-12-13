package com.oakhen.ex2dev;

/** ทดสอบ logic ล้วนของ HomeAnim (ไม่พึ่ง android.* ตอนรัน) — main() ล้วน */
public class HomeAnimTest {
    static int fail = 0, n = 0;
    static void check(String name, boolean ok) { n++; if (!ok) { fail++; System.out.println("FAIL " + name); } else System.out.println("ok   " + name); }
    static boolean near(float a, float b) { return Math.abs(a - b) < 1e-3f; }

    public static void main(String[] a) {
        // lerp / clamp
        check("lerpInt กลางทาง", HomeAnim.lerpInt(0, 100, 0.5f) == 50);
        check("lerpInt t เกินช่วงถูกตัด", HomeAnim.lerpInt(10, 20, 2f) == 20 && HomeAnim.lerpInt(10, 20, -1f) == 10);
        check("lerpInt ลดค่า", HomeAnim.lerpInt(100, 0, 0.25f) == 75);
        check("clamp01 NaN = 0", HomeAnim.clamp01(Float.NaN) == 0f);
        check("lerpColor กลาง = ค่าเฉลี่ยต่อช่อง", HomeAnim.lerpColor(0xFFFF0000, 0xFF0000FF, 0.5f) == 0xFF800080);

        // ควร animate ไหม
        check("scale 1.0 = animate", HomeAnim.scaleAllows(1f));
        check("scale 0 = ไม่ animate", !HomeAnim.scaleAllows(0f));
        check("scale ติดลบ/NaN = ไม่ animate", !HomeAnim.scaleAllows(-1f) && !HomeAnim.scaleAllows(Float.NaN));
        check("scale 0.5 = animate", HomeAnim.scaleAllows(0.5f));

        // tween ตัวเลข
        check("tween เริ่ม = from, จบ = to", HomeAnim.tweenValue(10, 50, 0, 300) == 10 && HomeAnim.tweenValue(10, 50, 300, 300) == 50 && HomeAnim.tweenValue(10, 50, 999, 300) == 50);
        float mid = HomeAnim.tweenValue(0, 100, 150, 300);
        check("tween กลางทางอยู่ในช่วงและเกินครึ่ง (ชะลอท้าย)", mid > 50f && mid < 100f);
        check("tween ลดค่าไม่ติดลบ", HomeAnim.tweenValue(80, 20, 100, 300) < 80f && HomeAnim.tweenValue(80, 20, 100, 300) > 20f);
        check("tween dur 0 = ปลายทางทันที", HomeAnim.tweenValue(1, 9, 0, 0) == 9);
        float prev = -1; boolean mono = true;
        for (int t = 0; t <= 300; t += 10) { float v = HomeAnim.tweenValue(0, 100, t, 300); if (v < prev) mono = false; prev = v; }
        check("tween เพิ่มแบบเอกภาพ", mono);

        // ข้าม tween ถ้าเปลี่ยนน้อย
        check("shouldTween Δ0.4 < 1 = ข้าม", !HomeAnim.shouldTween(50f, 50.4f, 1f));
        check("shouldTween Δ1 = tween", HomeAnim.shouldTween(50f, 51f, 1f) && HomeAnim.shouldTween(51f, 50f, 1f));
        check("shouldTween NaN = ไม่ tween", !HomeAnim.shouldTween(Float.NaN, 5f, 1f));

        // NumTween: เริ่มจากค่าที่แสดงอยู่
        HomeAnim.NumTween tw = new HomeAnim.NumTween();
        tw.begin(0, 100, 1000, 300);
        float shown = tw.at(1100);
        tw.begin(shown, 20, 1100, 300);   // เปลี่ยนเป้าระหว่างทาง
        check("NumTween retarget เริ่มจากค่าที่เห็น (ไม่กระโดด)", Math.abs(tw.at(1100) - shown) < 1e-3f && !tw.done(1100) && tw.done(1400) && tw.at(1400) == 20f);

        // อัตราอัปเดต
        HomeAnim.Gate g = new HomeAnim.Gate(30);
        check("Gate ครั้งแรกผ่าน · ถี่เกินไม่ผ่าน · พอแล้วผ่าน", g.allow(1000) && !g.allow(1010) && !g.allow(1029) && g.allow(1030));
        HomeAnim.Gate g2 = new HomeAnim.Gate(1000);
        check("Gate นาฬิกาย้อนไม่ค้าง", g2.allow(5000) && g2.allow(100));

        // ตำแหน่งเพลงคาดการณ์
        check("predictPos เล่น x1", HomeAnim.predictPos(10000, 1000, 3000, 1f, true, 200000) == 12000);
        check("predictPos เล่น x1.5", HomeAnim.predictPos(10000, 1000, 3000, 1.5f, true, 200000) == 13000);
        check("predictPos หยุด = คงที่", HomeAnim.predictPos(10000, 1000, 9000, 1f, false, 200000) == 10000);
        check("predictPos ไม่เกินความยาวเพลง", HomeAnim.predictPos(199000, 0, 5000, 1f, true, 200000) == 200000);
        check("predictPos ไม่ติดลบ", HomeAnim.predictPos(-500, 0, 0, 1f, false, 0) == 0);

        // เวลา/แถบเพลง
        check("secChanged วินาทีเดิม = false", !HomeAnim.secChanged(12100, 12900) && HomeAnim.secChanged(12900, 13000));
        check("secChanged ยังไม่เคยแสดง = true", HomeAnim.secChanged(-1, 0));
        check("barPx ครึ่งเพลง", HomeAnim.barPx(50000, 100000, 600) == 300);
        check("barPx dur 0 / เกินช่วง", HomeAnim.barPx(5, 0, 600) == 0 && HomeAnim.barPx(999999, 100000, 600) == 600 && HomeAnim.barPx(-5, 100000, 600) == 0);
        check("barPx 0.1 วินาทีของเพลง 200s ที่กว้าง 600 ขยับ < 1px", HomeAnim.barPx(100, 200000, 600) == HomeAnim.barPx(0, 200000, 600));

        // entrance
        check("shouldEntrance ครั้งแรก", HomeAnim.shouldEntrance(0, 5000, 1000));
        check("shouldEntrance ซ้ำภายใน 1 วิ = ไม่", !HomeAnim.shouldEntrance(5000, 5800, 1000) && HomeAnim.shouldEntrance(5000, 6000, 1000));
        check("shouldEntrance นาฬิกาย้อน = เล่น", HomeAnim.shouldEntrance(5000, 100, 1000));
        check("stagger: ตัวที่ 3 เริ่มช้ากว่า 120ms", HomeAnim.staggerProgress(100, 3, 40, 320) == 0f && HomeAnim.staggerProgress(120 + 160, 3, 40, 320) == 0.5f);
        check("stagger จบ = 1", HomeAnim.staggerProgress(10000, 3, 40, 320) == 1f);

        // พลิกการ์ด
        check("flipAngle เริ่ม/จบ = 0, กลางทางชน ±90", near(HomeAnim.flipAngle(0f), 0f) && near(HomeAnim.flipAngle(1f), 0f)
                && HomeAnim.flipAngle(0.4999f) > 89f && HomeAnim.flipAngle(0.5f) < -89.9f);
        check("flipAngle ครึ่งแรกบวกเพิ่มขึ้น · ครึ่งหลังติดลบลดเข้าหา 0", HomeAnim.flipAngle(0.25f) > 0 && HomeAnim.flipAngle(0.25f) < HomeAnim.flipAngle(0.45f)
                && HomeAnim.flipAngle(0.6f) < HomeAnim.flipAngle(0.9f) && HomeAnim.flipAngle(0.75f) < 0f);
        check("flipPastMid", !HomeAnim.flipPastMid(0.49f) && HomeAnim.flipPastMid(0.5f));

        // สลับข้อความ
        check("swapAlpha: ต้น 1, กลาง 0, ปลาย 1", near(HomeAnim.swapAlpha(0f), 1f) && near(HomeAnim.swapAlpha(0.4f), 0f) && near(HomeAnim.swapAlpha(1f), 1f));
        check("swapOffset: ปลาย 0 · ขาเข้าเริ่ม +shift", near(HomeAnim.swapOffset(1f, 12f), 0f) && near(HomeAnim.swapOffset(0.4f, 12f), 12f) && HomeAnim.swapOffset(0.2f, 12f) < 0f);

        // พัลส์ชาร์จ
        boolean inRange = true;
        float ph = 0f; float mn = 9, mx = -9;
        for (int i = 0; i < 16; i++) { float v = HomeAnim.pulseAlpha(ph); if (v < 0.75f - 1e-4f || v > 1f + 1e-4f) inRange = false; mn = Math.min(mn, v); mx = Math.max(mx, v); ph = HomeAnim.pulseNextPhase(ph); }
        check("pulseAlpha อยู่ใน 0.75..1.0 ตลอด 1 รอบ (16 ก้าว x100ms) และไปถึงขอบทั้งสอง", inRange && mn < 0.76f && mx > 0.99f);
        check("pulseNextPhase วนกลับ 0 ที่ครบรอบ", near(ph, 0f) || ph < 1e-3f);

        // สีแบต + เกียร์
        check("socColor ขอบ 20/35", HomeAnim.socColor(19.9f, 1, 2, 3) == 1 && HomeAnim.socColor(20f, 1, 2, 3) == 2 && HomeAnim.socColor(34.9f, 1, 2, 3) == 2 && HomeAnim.socColor(35f, 1, 2, 3) == 3);
        check("gearCloseness: ตรงตำแหน่ง=1 · ห่าง 1 ช่อง=0 · กลางทาง=0.5", near(HomeAnim.gearCloseness(2f, 2, 1f), 1f) && near(HomeAnim.gearCloseness(2f, 3, 1f), 0f) && near(HomeAnim.gearCloseness(2.5f, 2, 1f), 0.5f));
        check("gearCloseness คูณ alpha ไฮไลต์", near(HomeAnim.gearCloseness(1f, 1, 0.5f), 0.5f));

        System.out.println(n + " cases, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
