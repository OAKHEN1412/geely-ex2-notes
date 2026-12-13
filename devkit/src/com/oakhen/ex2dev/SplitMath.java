package com.oakhen.ex2dev;

/**
 * สัดส่วนแบ่งจอเมื่อมีแอพนำทาง (Google Maps / Waze) — pure ไม่แตะ Android · ทดสอบ: devkit/test/run_splitmath_test.sh
 * ค่าคงที่ที่เดียว: NAV_PKGS (รายชื่อแอพนำทาง) + NAV_NUM/NAV_DEN (สัดส่วนกว้างของแมพ = 1/3)
 *  มีแมพ 1 ใน 2 แอพ → แอพอื่นกว้าง 2/3 · แมพแคบ 1/3 (จอ 1920 → รอยต่อ x=1280) · ไม่มีแมพ/แมพทั้งคู่ = 50/50 เดิม
 *  กรอบทุกอันสูงเต็มพื้นที่เหมือนเดิม · ⇆ สลับข้าง: SplitDividers.swap ย้ายความกว้างตามแอพ → แมพยังแคบ 1/3
 */
final class SplitMath {
    private SplitMath() {}

    static final String[] NAV_PKGS = {"com.google.android.apps.maps", "com.waze"};
    static final int NAV_NUM = 1, NAV_DEN = 3;

    static boolean isNav(String pkg) {
        if (pkg == null) return false;
        for (String p : NAV_PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    /** ใช้สัดส่วนแมพไหม: มีแอพนำทางพอดี 1 ใน 2 (ช่องว่าง = ไม่ใช่แมพ) */
    static boolean navLayout(boolean leftNav, boolean rightNav) { return leftNav != rightNav; }

    /** กรอบ 2 ช่อง [ซ้าย, ขวา] = {left, top, right, bottom} ในพื้นที่ [l,t,r,b] · ติดกัน ไม่มีร่อง */
    static int[][] pair(int l, int t, int r, int b, boolean leftNav, boolean rightNav) {
        int w = r - l, mid;
        if (!navLayout(leftNav, rightNav)) mid = l + w / 2;
        else {
            int navW = Math.round(w * (float) NAV_NUM / NAV_DEN);
            mid = leftNav ? l + navW : r - navW;
        }
        return new int[][]{{l, t, mid, b}, {mid, t, r, b}};
    }
}
