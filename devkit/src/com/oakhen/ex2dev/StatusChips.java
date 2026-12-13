package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * logic ล้วน (ไม่พึ่ง android.*) สร้างรายการ "ชิป" สถานะรถจาก VehicleStatus.Snapshot สำหรับแถวเหนือแถวแบตในการ์ดรถ
 * ปกติ/unknown = ไม่มีชิป · เรียงตามความรุนแรง (BAD ก่อน WARN ก่อน INFO) · เกิน MAX_CHIPS = ตัดแล้วต่อด้วยชิป "+N" (level NONE)
 */
final class StatusChips {
    private StatusChips() {}

    static final int MAX_CHIPS = 4;
    static final String[] POS = {"หน้าซ้าย", "หน้าขวา", "หลังซ้าย", "หลังขวา"};

    static final class Chip {
        final String text;
        final int level;   // VehicleStatus.LV_* (LV_NONE = ชิป "+N" สีกลาง)
        Chip(String text, int level) { this.text = text; this.level = level; }
        @Override public boolean equals(Object o) { return o instanceof Chip && ((Chip) o).level == level && ((Chip) o).text.equals(text); }
        @Override public int hashCode() { return text.hashCode() * 31 + level; }
        @Override public String toString() { return level + ":" + text; }
    }

    /** kPa → psi ปัดจำนวนเต็ม */
    static int psi(float kpa) { return Math.round(kpa / 6.895f); }

    /** ชิปทั้งหมดที่ต้องแสดง (ยังไม่ตัด) เรียงตามความรุนแรง · ภายในระดับเดียวกัน: ประตู → ยาง → หน้าต่าง */
    static List<Chip> all(VehicleStatus.Snapshot s) {
        List<Chip> out = new ArrayList<Chip>();
        if (s == null) return out;
        for (int lv = VehicleStatus.LV_BAD; lv >= VehicleStatus.LV_INFO; lv--) {
            for (int i = 0; i < VehicleStatus.DOORS; i++) {
                if (s.doorLevel(i) != lv) continue;
                String t = i < 4 ? "ประตู" + POS[i] + "เปิด" : i == VehicleStatus.D_TRUNK ? "ท้ายเปิด" : "ฝากระโปรงเปิด";
                out.add(new Chip(t, lv));
            }
            for (int i = 0; i < VehicleStatus.TIRES; i++) {
                if (s.tireLevel(i) != lv) continue;
                out.add(new Chip(String.format(Locale.US, "ยาง %s %d psi", POS[i], psi(s.tireKpa[i])), lv));
            }
            for (int i = 0; i < VehicleStatus.WINDOWS; i++) {
                if (s.windowLevel(i) != lv) continue;
                out.add(new Chip("หน้าต่าง" + POS[i] + "เปิด", lv));
            }
        }
        return out;
    }

    /** ชิปที่แสดงจริง: ไม่เกิน MAX_CHIPS + "+N" ถ้าเหลือ */
    static List<Chip> chips(VehicleStatus.Snapshot s) {
        List<Chip> a = all(s);
        if (a.size() <= MAX_CHIPS) return a;
        List<Chip> out = new ArrayList<Chip>(a.subList(0, MAX_CHIPS));
        out.add(new Chip("+" + (a.size() - MAX_CHIPS), VehicleStatus.LV_NONE));
        return out;
    }

    /** key สำหรับเทียบว่าต้องสร้างชิปใหม่ไหม */
    static String key(List<Chip> l) {
        StringBuilder b = new StringBuilder();
        for (Chip c : l) b.append(c.level).append(':').append(c.text).append('|');
        return b.toString();
    }
}
