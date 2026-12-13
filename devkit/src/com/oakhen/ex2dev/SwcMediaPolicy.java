package com.oakhen.ex2dev;

/**
 * ตัดสินว่าปุ่ม next/prev บนพวงมาลัยควรสั่งข้ามคลิปของแอปที่เล่นอยู่ไหม — Java ล้วน ทดสอบบนคอมได้
 * ข้อมูลจากรถ (logcat): ปุ่มมาเป็น VHAL 0x41020200 = ถัดไป · 0x41020400 = ก่อนหน้า (ค่า 1 กด / 2 ปล่อย)
 * ฝั่งรถ (com.flyme.auto.keyserver → mediacenter) ส่ง next/prev ไป session เพลงบลูทูธ (com.flyme.auto.localmusic.bluetooth) เสมอ
 * → เราส่ง skip ให้ session อื่นที่กำลังเล่น (PLAYING) เพิ่มเอง · ไม่มีอะไรเล่น = ไม่ทำอะไร (รถทำตามเดิม)
 */
final class SwcMediaPolicy {
    private SwcMediaPolicy() {}

    static final int PROP_NEXT = 0x41020200, PROP_PREV = 0x41020400;
    static final int VAL_RELEASE = 2;
    /** android.media.session.PlaybackState.STATE_PLAYING */
    static final int STATE_PLAYING = 3;
    static final String CAR_BT_PKG = "com.flyme.auto.localmusic.bluetooth";
    static final long DEBOUNCE_MS = 300;

    static final int NONE = 0, NEXT = 1, PREV = 2;

    /** session นี้เป็นเป้าหมายได้ไหม: กำลังเล่น + ไม่ใช่เพลงบลูทูธของรถ (รถจัดการเองอยู่แล้ว) */
    static boolean eligible(int state, String pkg) {
        return state == STATE_PLAYING && pkg != null && !pkg.isEmpty() && !CAR_BT_PKG.equals(pkg);
    }

    /** ปุ่มนี้ (ค่านี้) = สั่งข้ามไหม · ไม่ใช่ปุ่ม next/prev หรือไม่ใช่จังหวะปล่อย = NONE */
    static int keyAction(int prop, int value) {
        if (value != VAL_RELEASE) return NONE;
        return prop == PROP_NEXT ? NEXT : prop == PROP_PREV ? PREV : NONE;
    }

    /** ตัดสินรวม: prop+value+state+pkg+เวลา → NONE/NEXT/PREV (lastAt = เวลาที่สั่งข้ามครั้งก่อน, 0 = ไม่เคย) */
    static int decide(int prop, int value, int state, String pkg, long now, long lastAt) {
        int a = keyAction(prop, value);
        if (a == NONE || !eligible(state, pkg)) return NONE;
        return debounceOk(now, lastAt) ? a : NONE;
    }

    static boolean debounceOk(long now, long lastAt) { return lastAt == 0 || now - lastAt >= DEBOUNCE_MS; }
}
