package com.oakhen.ex2dev;

/** ทดสอบ IslandLayout: bash devkit/test/run_islandlayout_test.sh */
public class IslandLayoutTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }

    public static void main(String[] a) {
        int aTop = 360, aBot = 440, gap = 8, area0 = 0, area1 = 968;
        // ไม่มีป้ายอื่น
        check(IslandLayout.stack(aTop, aBot, new int[0], gap, area0, area1).length == 0, "ไม่มีป้าย = ว่าง");
        // ป้ายเดียว: ใต้ anchor เว้น gap · ไม่ทับ
        int[] y = IslandLayout.stack(aTop, aBot, new int[]{80}, gap, area0, area1);
        check(y[0] == 448, "ป้ายเดียวอยู่ใต้ anchor + gap (" + y[0] + ")");
        check(!IslandLayout.overlaps(y[0], y[0] + 80, aTop, aBot), "ป้ายเดียวไม่ทับ anchor");
        // สองป้าย: เรียงต่อกันมี gap
        y = IslandLayout.stack(aTop, aBot, new int[]{80, 80}, gap, area0, area1);
        check(y[0] == 448 && y[1] == 536, "สองป้ายเรียงต่อใต้ anchor (" + y[0] + "," + y[1] + ")");
        check(!IslandLayout.overlaps(y[0], y[0] + 80, y[1], y[1] + 80), "สองป้ายไม่ทับกัน");
        // anchor เลื่อน (ผู้ใช้ลากเกาะ) → ป้ายตามไปด้วย
        y = IslandLayout.stack(600, 680, new int[]{80}, gap, area0, area1);
        check(y[0] == 688, "anchor เลื่อน ป้ายตาม");
        // ใกล้ขอบล่าง: ไม่พอที่ใต้ → ขึ้นไปเหนือ anchor
        y = IslandLayout.stack(860, 940, new int[]{80}, gap, area0, area1);
        check(y[0] == 860 - gap - 80 && !IslandLayout.overlaps(y[0], y[0] + 80, 860, 940), "ล้นล่าง → ขึ้นเหนือ anchor ไม่ทับ (" + y[0] + ")");
        // สองป้ายใกล้ล่าง: ตัวแรกยังพอใต้ (ถ้าพอ) ตัวสองขึ้นเหนือ — ไม่ทับกัน ไม่ทับ anchor
        y = IslandLayout.stack(760, 840, new int[]{80, 80}, gap, area0, area1);
        boolean ok = !IslandLayout.overlaps(y[0], y[0] + 80, y[1], y[1] + 80)
                && !IslandLayout.overlaps(y[0], y[0] + 80, 760, 840) && !IslandLayout.overlaps(y[1], y[1] + 80, 760, 840);
        check(ok && y[0] == 848 && y[1] == 672, "สองป้ายใกล้ล่าง: ตัวแรกใต้ ตัวสองเหนือ (" + y[0] + "," + y[1] + ")");
        // อยู่ในพื้นที่เสมอเมื่อมีที่
        for (int top = 0; top <= 880; top += 20) {
            int[] ys = IslandLayout.stack(top, top + 80, new int[]{80, 56}, gap, area0, area1);
            int[] hs = {80, 56};
            boolean good = true;
            for (int i = 0; i < 2; i++) {
                if (ys[i] < area0 || ys[i] + hs[i] > area1) good = false;
                if (IslandLayout.overlaps(ys[i], ys[i] + hs[i], top, top + 80)) good = false;
            }
            if (ys[0] + 80 > ys[1] && ys[1] + 56 > ys[0]) good = false;
            if (!good) { check(false, "สแกน anchor top=" + top + " ys=" + ys[0] + "," + ys[1]); break; }
        }
        check(true, "สแกน anchor 0..880 ทุก 20px: อยู่ในพื้นที่ ไม่ทับ anchor ไม่ทับกัน");
        // ไม่มีที่เลย: ยัดในพื้นที่ (ไม่หลุดจอ)
        y = IslandLayout.stack(0, 100, new int[]{80}, gap, 0, 150);
        check(y[0] >= 0 && y[0] + 80 <= 150, "ไม่มีที่ = ยัดในพื้นที่ (" + y[0] + ")");
        System.out.println(fail == 0 ? "ALL OK" : fail + " FAILED");
        System.exit(fail == 0 ? 0 : 1);
    }
}
