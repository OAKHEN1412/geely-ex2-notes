package com.oakhen.ex2dev;

/** ทดสอบ SplitMath: bash devkit/test/run_splitmath_test.sh */
public class SplitMathTest {
    static int fail = 0;
    static void check(boolean ok, String what) { System.out.println((ok ? "  ok   " : "  FAIL ") + what); if (!ok) fail++; }
    static boolean eq(int[] a, int... b) { return java.util.Arrays.equals(a, b); }

    public static void main(String[] x) {
        check(SplitMath.isNav("com.google.android.apps.maps") && SplitMath.isNav("com.waze"), "Maps/Waze = แอพนำทาง");
        check(!SplitMath.isNav("com.google.android.youtube") && !SplitMath.isNav(null) && !SplitMath.isNav(""), "แอพอื่น/null ไม่ใช่");
        int[][] r = SplitMath.pair(0, 0, 1920, 968, false, false);
        check(eq(r[0], 0, 0, 960, 968) && eq(r[1], 960, 0, 1920, 968), "ไม่มีแมพ = 50/50 เดิม");
        r = SplitMath.pair(0, 0, 1920, 968, false, true);
        check(eq(r[0], 0, 0, 1280, 968) && eq(r[1], 1280, 0, 1920, 968), "แมพขวา = ซ้าย 2/3 · ขวา 1/3 รอยต่อ 1280");
        r = SplitMath.pair(0, 0, 1920, 968, true, false);
        check(eq(r[0], 0, 0, 640, 968) && eq(r[1], 640, 0, 1920, 968), "แมพซ้าย (หลังสลับ) = แคบ 1/3 ยังคง");
        r = SplitMath.pair(0, 0, 1920, 968, true, true);
        check(eq(r[0], 0, 0, 960, 968), "แมพทั้งคู่ = 50/50");
        r = SplitMath.pair(0, 48, 1921, 968, false, true);
        check(r[0][3] == 968 && r[1][3] == 968 && r[0][1] == 48 && r[0][2] == r[1][0] && r[0][0] == 0 && r[1][2] == 1921, "สูงเต็มพื้นที่ ติดกัน ไม่เหลื่อม (กว้างเลขคี่)");
        check(SplitMath.NAV_NUM == 1 && SplitMath.NAV_DEN == 3 && SplitMath.NAV_PKGS.length == 2, "ค่าคงที่");
        System.out.println(fail == 0 ? "ALL OK" : fail + " FAILED");
        System.exit(fail == 0 ? 0 : 1);
    }
}
