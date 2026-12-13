package com.oakhen.ex2dev;

/**
 * จัดตำแหน่งแนวตั้ง (y) ของป้ายลอยที่งอกจากขอบเดียวกับเกาะ ☰ (FloatingBox) — ฟังก์ชัน pure ไม่แตะ Android · ทดสอบ: devkit/test/run_islandlayout_test.sh
 *
 * ปัญหาเดิม (13-12 ถ่ายจากรถ): ป้ายนำทาง (แคปซูลสถานะในเกาะ ☰ เอง) กับป้าย "แบ่งจอเดิม" (SplitResume) ซ้อนทับกัน
 *   เพราะต่างคนต่างคำนวณ y เองตอนสร้าง (ครั้งเดียว) จากค่าใน WindowManager.LayoutParams ซึ่งไม่ตรงกับตำแหน่งที่เห็นจริงบนจอ
 *   (หน้าต่างเกาะ ☰ ไม่มี FLAG_LAYOUT_IN_SCREEN → วัดจากใต้แถบสถานะ · ลากย้ายเกาะ/ขนาดเกาะเปลี่ยนตามข้อความ → ตำแหน่งที่จำไว้เก่า)
 * ตอนนี้: anchor = กรอบจริงบนจอของเกาะ ☰ (getLocationOnScreen) อ่านใหม่ทุกรอบ → ป้ายอื่นเรียงต่อใต้ anchor เว้น gap · ไม่พอที่ใต้ → ขึ้นไปเรียงเหนือ anchor
 * ไม่มีทางทับ anchor (ปุ่ม ☰) ตราบใดที่พื้นที่ [areaTop, areaBottom] ยังมีที่ว่างพอ
 */
final class IslandLayout {
    private IslandLayout() {}

    /**
     * @param anchorTop/anchorBottom กรอบเกาะ ☰ (px, พิกัดจอ — ห้ามทับ)
     * @param heights ความสูงของป้ายที่ "มองเห็นอยู่" เรียงตามความสำคัญ (ตัวแรกชิด anchor ที่สุด)
     * @param gap ช่องห่างระหว่างป้าย/ระหว่างป้ายกับ anchor (px)
     * @param areaTop/areaBottom พื้นที่ที่วางได้ (px) — ใต้แถบบน / เหนือแถบล่างรถ
     * @return y บนสุดของแต่ละป้าย (ลำดับเดียวกับ heights) · ที่ใต้ anchor ก่อน ไม่พอค่อยขึ้นไปเหนือ anchor · ไม่มีที่เลย = ยัดให้ใกล้ที่สุดในพื้นที่ (ยอมทับกันดีกว่าหลุดจอ)
     */
    static int[] stack(int anchorTop, int anchorBottom, int[] heights, int gap, int areaTop, int areaBottom) {
        int[] ys = new int[heights.length];
        int below = anchorBottom + gap;   // ขอบบนที่ว่างถัดไป (ใต้ anchor)
        int above = anchorTop - gap;      // ขอบล่างที่ว่างถัดไป (เหนือ anchor)
        for (int i = 0; i < heights.length; i++) {
            int h = heights[i];
            if (below + h <= areaBottom) { ys[i] = below; below += h + gap; }
            else if (above - h >= areaTop) { ys[i] = above - h; above = ys[i] - gap; }
            else ys[i] = Math.max(areaTop, Math.min(areaBottom - h, below));
        }
        return ys;
    }

    /** ช่วง [aTop,aBottom) กับ [bTop,bBottom) ซ้อนกันไหม */
    static boolean overlaps(int aTop, int aBottom, int bTop, int bBottom) {
        return aTop < bBottom && bTop < aBottom;
    }
}
