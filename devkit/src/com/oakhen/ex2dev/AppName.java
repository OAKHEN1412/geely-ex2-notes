package com.oakhen.ex2dev;

import java.util.Locale;

/**
 * จับคู่ชื่อแอปที่พูด → ชื่อมาตรฐาน + กันแอปที่ห้ามเปิดด้วยคำสั่งเสียง — Java ล้วน ทดสอบบนคอมได้
 * เหตุ: พูด "เปิด Google Maps" แล้วบางทีได้แอป Google (googlequicksearchbox) เพราะชื่อ "Google" เป็นส่วนหนึ่งของคำพูด
 * ใช้ร่วมกัน VoiceParse.score/alias (VoiceCmd.openApp · ex2 open) และ VoiceIntent.matchApp (VoiceAssistant)
 * หมายเหตุ: แอป Google ยังเป็นตัวฟังเสียงของระบบ (RecognitionService) — ที่นี่กันแค่ "เปิดเป็นแอป" ไม่แตะตัวฟังเสียง
 */
final class AppName {
    private AppName() {}

    static final String GOOGLE_APP_PKG = "com.google.android.googlequicksearchbox";
    static final String MAPS_PKG = "com.google.android.apps.maps";
    static final String MAPS = "maps";

    /** แพ็กเกจที่ห้ามเปิดผ่านคำสั่งเปิดแอป */
    static boolean blocked(String pkg) { return GOOGLE_APP_PKG.equals(pkg); }

    /** ตัดวรรณยุกต์/ไม้ไต่คู้/การันต์ + ช่องว่าง/เครื่องหมาย → เทียบง่าย ("กูเกิ้ล แม็ป" → "กูเกิลแมป") */
    static String squash(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.US).replaceAll("[\\u0E47-\\u0E4C]", "").replaceAll("[\\s.,!?'\"_\\-/]+", "");
    }

    private static final String[] GOOGLE = {"google", "gogle", "googl", "กูเกิล", "กูเกล", "กูเกิ้ล", "กูเกิ", "กูเก็ล", "กูเกอ", "กูเกิ๊ล"};
    private static final String[] MAPWORD = {"maps", "map", "แมพ", "แมป", "แมบ", "แมพส์", "แมปส์", "แผนที"};
    private static final String[] FILLER = {"แอปพลิเคชัน", "แอพพลิเคชั่น", "แอพพลิเคชัน", "application", "แอพ", "แอป", "app", "ของ", "ใน", "the"};

    private static String stripAll(String s, String[] words) {
        for (String w : words) s = s.replace(w, "");
        return s;
    }

    /**
     * พูดถึงแผนที่ไหม → "maps" · ไม่ใช่ → null
     *  - google/กูเกิล + map/แมพ/แม็ป/แผนที่ (สะกดเพี้ยน/เว้นวรรค) → maps เสมอ
     *  - "แมพ"/"แผนที่"/"map(s)" เดี่ยว ๆ (อาจมีคำว่าแอป) → maps
     */
    static String canon(String spoken) {
        String s = squash(spoken);
        if (s.isEmpty()) return null;
        boolean google = false;
        for (String g : GOOGLE) if (s.contains(squash(g))) { google = true; break; }
        String rest = stripAll(s, FILLER);
        if (google) {
            for (String g : GOOGLE) rest = rest.replace(squash(g), "");
            for (String m : MAPWORD) if (rest.contains(squash(m))) return MAPS;
            return null;
        }
        for (String m : MAPWORD) if (rest.equals(squash(m))) return MAPS;
        return null;
    }

    /** พูดแค่ "กูเกิล"/"google"/"แอปกูเกิล" (ไม่มีชื่อบริการต่อท้าย) = หมายถึงแอป Google ที่ห้ามเปิด → ไม่จับคู่อะไรเลย (กันไปติด google ในชื่อแพ็กเกจของแอปอื่น เช่น YouTube) */
    static boolean bareGoogle(String spoken) {
        String s = stripAll(squash(spoken), FILLER);
        if (s.isEmpty()) return false;
        for (String g : GOOGLE) s = s.replace(squash(g), "");
        for (String w : new String[]{"search", "ค้นหา", "assistant", "เสิร์ช"}) s = s.replace(w, "");
        return s.isEmpty();
    }

    /** คะแนนพิเศษของแอปแผนที่ของ Google (ให้ชนะ "Maps" ตัวอื่นที่ชื่อซ้ำ) */
    static boolean isGoogleMaps(String pkg) { return MAPS_PKG.equals(pkg); }
}
