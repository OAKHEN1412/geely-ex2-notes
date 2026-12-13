package com.oakhen.ex2dev;

/**
 * สถานะ หด/ขยาย ของป้ายกิจกรรมสดข้างเกาะ ☰ — pure ไม่แตะ Android · ทดสอบ: devkit/test/run_islandmode_test.sh
 *  ค่าปกติ = COLLAPSED (แท็บแนวตั้งบาง ชิดขอบ) · EXPANDED (แคปซูลแนวนอนเดิม) เฉพาะเมื่อมีเหตุการณ์ใหม่แล้วหดเองหลัง AUTO_MS
 *  เหตุการณ์: กิจกรรมใหม่โผล่ (ชนิดเปลี่ยน) · เพลง: เปลี่ยนเพลง/เริ่ม-หยุดเล่น · นำทาง: เข้าใกล้จุดเลี้ยว ≤ NEAR_M ม. (ข้ามเส้น) หรือคำสั่งเลี้ยวเปลี่ยนตอนใกล้
 *  แตะแท็บ = ขยาย TAP_MS · ไม่มีกิจกรรม = หดเสมอ · เรียกจากเธรดเดียว (เธรด island ของ LiveIsland) — ไม่มีนาฬิกาในตัว ผู้เรียกส่ง now
 */
final class IslandMode {
    static final int COLLAPSED = 0, EXPANDED = 1;
    static final long AUTO_MS = 4000, TAP_MS = 6000;
    static final int NEAR_M = 300;
    static final int KIND_NONE = 0, KIND_NAV = 2, KIND_MUSIC = 4;   // ตรงกับ LiveIsland.NONE/NAV/MUSIC

    int mode = COLLAPSED;
    long until;
    private int lastKind;
    private String lastId = "";
    private boolean lastPlaying, lastNear;

    /**
     * ป้อนสถานะล่าสุด 1 ครั้ง/tick · id = ตัวระบุเหตุการณ์ (เพลง: ชื่อเพลง · นำทาง: คำสั่งเลี้ยว) · distM = ระยะถึงจุดเลี้ยว (ม.) หรือ -1
     * allowExpand=false (เกียร์ R) = ไม่ขยายเพราะเหตุการณ์ · หมดเวลาแล้วหด · คืน true ถ้า mode เปลี่ยน
     */
    boolean update(long now, int kind, String id, boolean playing, int distM, boolean allowExpand) {
        int before = mode;
        if (id == null) id = "";
        if (kind == KIND_NONE) { mode = COLLAPSED; until = 0; lastKind = kind; lastId = ""; lastPlaying = false; lastNear = false; return before != mode; }
        boolean near = distM >= 0 && distM <= NEAR_M;
        boolean ev;
        if (kind != lastKind) ev = true;
        else if (kind == KIND_MUSIC) ev = !id.equals(lastId) || playing != lastPlaying;
        else if (kind == KIND_NAV) ev = near && (!lastNear || !id.equals(lastId));
        else ev = false;
        lastKind = kind; lastId = id; lastPlaying = playing; lastNear = near;
        if (ev && allowExpand) { mode = EXPANDED; until = Math.max(until, now + AUTO_MS); }
        if (mode == EXPANDED && now >= until) mode = COLLAPSED;
        return before != mode;
    }

    /** แตะแท็บ: ขยายอย่างน้อย TAP_MS · คืน true ถ้า mode เปลี่ยน */
    boolean expandForTap(long now) {
        int before = mode;
        mode = EXPANDED; until = Math.max(until, now + TAP_MS);
        return before != mode;
    }

    boolean expanded() { return mode == EXPANDED; }

    // ---------- แปลงข้อความระยะ ----------
    /** "300 ม." / "1.2 กม." / "300 m" / "1.2 km" / "500 ft" / "0.3 mi" → เมตร · อ่านไม่ได้ = -1 */
    static int parseMeters(String s) {
        if (s == null) return -1;
        int i = 0, n = s.length();
        while (i < n && !(Character.isDigit(s.charAt(i)))) i++;
        if (i >= n) return -1;
        int j = i;
        while (j < n && (Character.isDigit(s.charAt(j)) || s.charAt(j) == '.' || s.charAt(j) == ',')) j++;
        double v;
        try { v = Double.parseDouble(s.substring(i, j).replace(",", "")); } catch (NumberFormatException e) { return -1; }
        String u = s.substring(j).trim().toLowerCase(java.util.Locale.ROOT);
        double m;
        if (u.startsWith("กม") || u.startsWith("km")) m = v * 1000;
        else if (u.startsWith("ม") || u.startsWith("m") && !u.startsWith("mi")) m = v;
        else if (u.startsWith("ft") || u.startsWith("feet")) m = v * 0.3048;
        else if (u.startsWith("mi")) m = v * 1609.34;
        else return -1;
        return (int) Math.round(m);
    }

    /** ข้อความสั้นสำหรับแท็บแนวตั้ง: "300ม" / "1.2กม" (≥ 1 กม.) · ไม่รู้ = "" */
    static String shortDist(int m) {
        if (m < 0) return "";
        if (m >= 1000) {
            double km = m / 1000.0;
            return (km >= 10 ? String.valueOf(Math.round(km)) : String.format(java.util.Locale.US, "%.1f", km)) + "กม";
        }
        return m + "ม";
    }

    /** ความคืบหน้าถึงจุดเลี้ยว 0..1 (เติมเมื่อเข้าใกล้ ≤ NEAR_M) · ไกลกว่า/ไม่รู้ = 0 */
    static float turnProgress(int distM) {
        if (distM < 0 || distM > NEAR_M) return 0f;
        return 1f - distM / (float) NEAR_M;
    }

    /** ปัดความคืบหน้า 0..1 เป็นขั้น 5% (กัน Snap เปลี่ยนทุกวินาทีโดยไม่จำเป็น) · ไม่รู้ = -1 */
    static float quantize(long pos, long dur) {
        if (dur <= 0 || pos < 0) return -1f;
        float f = Math.min(1f, pos / (float) dur);
        return Math.round(f * 20f) / 20f;
    }
}
