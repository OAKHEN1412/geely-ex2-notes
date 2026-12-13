package com.oakhen.ex2dev;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * แปลงประโยคพูด (ไทย/อังกฤษ) → คำสั่ง · Java ล้วน ทดสอบบนคอมได้ (devkit/test/.../VoiceParseTest.java)
 * ลำดับสำคัญ: แอร์/อุณหภูมิ/พัดลม/โหมด/รีเจน/เพลง ก่อน "เปิด <แอป>" (กัน "เปิดแอร์" กลายเป็นเปิดแอป)
 * สั่งได้เฉพาะของที่ไม่เกี่ยวกับการขับเคลื่อนโดยตรง: แอร์, โหมดขับ/รีเจน (มีปุ่มเดิมในรถอยู่แล้ว), เพลง, เปิดแอป
 */
final class VoiceParse {

    static final class Cmd {
        String kind;      // ac, temp, fan, drive, regen, media, app, charger, plan (app = ปลายทาง), split, split_last, split_end
        boolean on;       // ac
        float temp;       // temp
        int value;        // fan level / drive index (0 eco 1 comfort 2 sport) / regen index (0 ต่ำ 1 กลาง 2 สูง) / media keycode tag
        int delta;        // fan/temp แบบ +1/-1 (value ไม่ใช้)
        String app;       // ชื่อแอปที่ผู้ใช้พูด (หลังคำว่า เปิด)
        public String toString() {
            return kind + (kind.equals("ac") ? (on ? " on" : " off") : kind.equals("temp") ? " " + (delta != 0 ? (delta > 0 ? "+" : "-") : String.valueOf(temp))
                    : kind.equals("app") || kind.equals("plan") ? " " + app : kind.equals("charger") ? ""  : " " + (delta != 0 ? (delta > 0 ? "+" : "-") : String.valueOf(value)));
        }
    }

    static final int MEDIA_NEXT = 1, MEDIA_PREV = 2, MEDIA_PLAY = 3, MEDIA_PAUSE = 4;

    private VoiceParse() {}

    static String norm(String s) {
        return s.toLowerCase(Locale.US).replaceAll("\\s+", " ").trim();
    }

    private static boolean has(String s, String... words) {
        for (String w : words) if (s.contains(w)) return true;
        return false;
    }

    /** "วางแผนทริปไปเชียงใหม่" "นำทางไปสยาม" "พาไปหัวหิน" "อยากไปพัทยา" → กลุ่ม 2 = ปลายทาง */
    private static final Pattern PLAN = Pattern.compile("^(วางแผน(?:ทริป|การเดินทาง|เส้นทาง)?\\s*(?:ไป)?|นำทาง\\s*ไป|พา\\s*ไป|ขับ\\s*ไป|เดินทาง\\s*ไป|อยาก\\s*ไป|navigate to|plan (?:a )?trip to)\\s*(?:ที่)?\\s*(.+)$");
    private static final Pattern OFF = Pattern.compile("(?<!เ)ปิด");
    private static final Pattern NUM =Pattern.compile("(\\d{1,2}(?:[.,]5)?)");

    /** ตัวเลขในประโยค: ตัวเลขอารบิก หรือคำไทย สิบหก..สามสิบสอง / หนึ่ง..เจ็ด · ไม่มี = -1 */
    static float number(String s) {
        Matcher m = NUM.matcher(s);
        if (m.find()) return Float.parseFloat(m.group(1).replace(',', '.'));
        String[] units = {"", "หนึ่ง", "สอง", "สาม", "สี่", "ห้า", "หก", "เจ็ด", "แปด", "เก้า"};
        for (int tens = 3; tens >= 1; tens--) {
            String t = tens == 1 ? "สิบ" : tens == 2 ? "ยี่สิบ" : "สามสิบ";
            int at = s.indexOf(t);
            if (at < 0) continue;
            if (tens == 1 && at > 0 && (s.startsWith("ยี่", at - 3) || s.startsWith("สาม", at - 3))) continue;
            String rest = s.substring(at + t.length());
            int u = 0;
            if (rest.startsWith("เอ็ด")) u = 1;
            else for (int i = 9; i >= 1; i--) if (rest.startsWith(units[i])) { u = i; break; }
            float v = tens * 10 + u;
            if (rest.startsWith(u == 0 ? "ครึ่ง" : (u == 1 && rest.startsWith("เอ็ด") ? "เอ็ด" : units[u]) + "ครึ่ง")) v += 0.5f;
            return v;
        }
        for (int i = 9; i >= 1; i--) if (s.contains(units[i])) return i;
        return -1;
    }

    /** ลองทีละผลลัพธ์ที่ตัวแปลงเสียงเดามา → คำสั่งแรกที่เข้าใจได้ หรือ null */
    static Cmd parseAny(List<String> candidates) {
        if (candidates == null) return null;
        for (String c : candidates) { Cmd r = parse(c); if (r != null) return r; }
        return null;
    }

    static Cmd parse(String raw) {
        if (raw == null) return null;
        String s = norm(raw);
        if (s.isEmpty()) return null;
        Cmd c = new Cmd();
        VoiceIntent vi = VoiceIntent.parse(raw);   // แบ่งจอ ("เปิด YouTube และแบ่งหน้าจอเปิด Map") — ตัวจับเดียวกับ VoiceAssistant
        if (vi.kind == VoiceIntent.Kind.SPLIT) {
            StringBuilder b = new StringBuilder();
            for (String a : vi.apps) b.append(b.length() > 0 ? "|" : "").append(a);
            c.kind = "split"; c.app = b.toString(); return c;
        }
        if (vi.kind == VoiceIntent.Kind.SPLIT_END) { c.kind = "split_end"; return c; }   // ปิดแบ่งจอ
        if (vi.kind == VoiceIntent.Kind.SPLIT_LAST) { c.kind = "split_last"; return c; }   // แบ่งจอเดิม
        // "เปิด" มีตัว "ปิด" อยู่ข้างใน → ปิด ต้องไม่ตามหลัง เ
        boolean off = OFF.matcher(s).find() || has(s, "off");
        boolean openWord = s.startsWith("เปิด") || s.startsWith("open") || s.startsWith("launch") || s.startsWith("ขอ");

        // --- นำทาง: ที่ชาร์จใกล้สุด / วางแผนทริป (ก่อนหมวดอื่น — "ชาร์จคืน" เป็นของรีเจน) ---
        if (!has(s, "ชาร์จคืน") && (has(s, "ที่ชาร์จ", "สถานีชาร์จ", "จุดชาร์จ", "ชาร์จไฟ", "charging", "charger")
                || (has(s, "ชาร์จ") && has(s, "ใกล้", "หา", "นำทาง", "ไป", "แบตใกล้หมด", "แบตหมด")))) {
            c.kind = "charger"; return c;
        }
        Matcher pm = PLAN.matcher(s);
        if (pm.find()) {
            String dest = pm.group(2).replaceFirst("\\s*(หน่อย|ให้หน่อย|ที|ครับ|ค่ะ|คะ|นะ|please)+$", "").trim();
            if (dest.length() >= 2) { c.kind = "plan"; c.app = dest; return c; }
        }

        // --- แอร์ล่วงหน้า / โหมดสัตว์เลี้ยง / โหมดแคมป์ (ClimateKeeper) · value 0 ล่วงหน้า 1 สัตว์เลี้ยง 2 แคมป์ · temp = นาที · on=false หยุด ---
        if (has(s, "ล่วงหน้า", "สัตว์เลี้ยง", "โหมดหมา", "โหมดสุนัข", "โหมดแมว", "โหมดแคมป์", "dog mode", "pet mode", "camp mode", "precool", "pre-cool")) {
            c.kind = "climate"; c.on = !off && !has(s, "หยุด", "เลิก", "stop"); c.value = has(s, "สัตว์เลี้ยง", "โหมดหมา", "โหมดสุนัข", "โหมดแมว", "dog", "pet mode") ? 1 : has(s, "แคมป์", "camp") ? 2 : 0;
            float n = has(s, "องศา", "°") ? 0 : number(s.replace("ล่วงหน้า", "")); c.temp = n >= 1 && n <= 60 ? n : 0; return c;   // "…24 องศา" ไม่ใช่นาที   // "ล่วงหน้า" มีคำว่า ห้า
        }

        // --- อุณหภูมิ ---
        if (has(s, "องศา", "อุณหภูมิ", "degree", "temperature", "temp")) {
            float n = number(s);
            if (n >= 16 && n <= 32) { c.kind = "temp"; c.temp = Math.round(n * 2f) / 2f; return c; }
            if (has(s, "เพิ่ม", "ขึ้น", "ร้อน", "up", "warmer")) { c.kind = "temp"; c.delta = 1; return c; }
            if (has(s, "ลด", "ลง", "เย็น", "down", "cooler")) { c.kind = "temp"; c.delta = -1; return c; }
        }
        if (has(s, "หนาว")) { c.kind = "temp"; c.delta = 1; return c; }
        if (has(s, "ร้อนจัง", "ร้อนมาก", "ร้อนไป")) { c.kind = "temp"; c.delta = -1; return c; }

        // --- พัดลม ---
        if (has(s, "พัดลม", "แรงลม", "fan")) {
            float n = number(s);
            if (n >= 1 && n <= 7) { c.kind = "fan"; c.value = (int) n; return c; }
            if (has(s, "แรงขึ้น", "เพิ่ม", "ขึ้น", "up", "more")) { c.kind = "fan"; c.delta = 1; return c; }
            if (has(s, "เบาลง", "ลด", "ลง", "down", "less")) { c.kind = "fan"; c.delta = -1; return c; }
        }

        // --- แอร์ ---
        if (has(s, "แอร์", "เอซี", "a/c", "ac ", "air con", "aircon") || s.equals("ac") || s.endsWith(" ac")) {
            c.kind = "ac"; c.on = !off; return c;
        }

        // --- โหมดขับ ---
        if (has(s, "อีโค", "eco")) { c.kind = "drive"; c.value = 0; return c; }
        if (has(s, "คอมฟอร์ต", "คอมฟอท", "comfort", "ปกติ")) { if (has(s, "โหมด", "mode") || !has(s, "ปกติ")) { c.kind = "drive"; c.value = 1; return c; } }
        if (has(s, "สปอร์ต", "สปอต", "sport", "ไดนามิก", "dynamic")) { c.kind = "drive"; c.value = 2; return c; }

        // --- รีเจน ---
        if (has(s, "รีเจน", "regen", "ชาร์จคืน", "หน่วง")) {
            if (has(s, "ต่ำ", "น้อย", "low")) { c.kind = "regen"; c.value = 0; return c; }
            if (has(s, "กลาง", "medium", "mid")) { c.kind = "regen"; c.value = 1; return c; }
            if (has(s, "สูง", "มาก", "high")) { c.kind = "regen"; c.value = 2; return c; }
        }

        // --- เพลง ---
        if (has(s, "เพลงถัดไป", "ถัดไป", "ข้ามเพลง", "next")) { c.kind = "media"; c.value = MEDIA_NEXT; return c; }
        if (has(s, "เพลงก่อนหน้า", "ย้อนเพลง", "previous", "เพลงที่แล้ว")) { c.kind = "media"; c.value = MEDIA_PREV; return c; }
        if (has(s, "หยุดเพลง", "พักเพลง", "pause", "หยุดเล่น")) { c.kind = "media"; c.value = MEDIA_PAUSE; return c; }
        if (has(s, "เล่นเพลง", "เล่นต่อ", "play music", "resume")) { c.kind = "media"; c.value = MEDIA_PLAY; return c; }

        // --- เปิดแอป ---
        if (openWord && !off) {
            String app = s.replaceFirst("^(เปิดแอป|เปิดแอพ|เปิด|open app|open|launch|ขอ)\\s*", "").replaceFirst("\\s*(หน่อย|ให้หน่อย|ที|ครับ|ค่ะ|คะ|นะ|please)+$", "").trim();
            if (!app.isEmpty()) { c.kind = "app"; c.app = app; return c; }
        }
        return null;
    }

    // ---------- จับคู่ชื่อแอป ----------

    /** คำพูดไทย → คำที่น่าจะอยู่ในชื่อแอป/แพ็กเกจ */
    private static final String[][] ALIAS = {
            {"ยูทูป", "youtube"}, {"ยูทูบ", "youtube"}, {"สมาร์ททูป", "smarttube"}, {"สมาร์ททูบ", "smarttube"},
            {"แผนที่", "maps"}, {"กูเกิลแมพ", "maps"}, {"กูเกิ้ลแมพ", "maps"}, {"แมพ", "maps"}, {"เวซ", "waze"}, {"เวส", "waze"},
            {"เน็ตฟลิกซ์", "netflix"}, {"เน็ตฟลิก", "netflix"}, {"สปอติฟาย", "spotify"}, {"จูกซ์", "joox"}, {"จู๊กซ์", "joox"},
            {"เพลย์สโตร์", "play store"}, {"ไลน์", "line"}, {"เฟซบุ๊ก", "facebook"}, {"เฟสบุ๊ค", "facebook"},
            {"วีแอลซี", "vlc"}, {"นิวไพพ์", "newpipe"}, {"เจลลีฟิน", "jellyfin"}, {"มูนไลท์", "moonlight"},
            {"คล็อด", "claude"}, {"คลอด", "claude"}, {"โครม", "chrome"}, {"โครเมียม", "cromite"}, {"ตั้งค่า", "settings"},
            {"บันทึกการเดินทาง", "trip"}, {"ทริป", "trip"}, {"แบ่งจอ", "split"}, {"กล้อง", "camera"}, {"วิทยุ", "radio"},
    };

    static String alias(String spoken) {
        if (AppName.canon(spoken) != null) return AppName.MAPS;
        String s = norm(spoken).replace(" ", "");
        for (String[] a : ALIAS) if (s.contains(a[0])) return a[1];
        return norm(spoken);
    }

    /** คะแนนความเหมือนชื่อแอป (0 = ไม่ใช่) — ใช้ label + แพ็กเกจ */
    static int score(String spoken, String label, String pkg) {
        if (AppName.blocked(pkg) || AppName.bareGoogle(spoken)) return 0;   // แอป Google ห้ามเปิดด้วยคำสั่ง
        String want = alias(spoken).replace(" ", "");
        String l = norm(label).replace(" ", ""), p = pkg.toLowerCase(Locale.US);
        if (want.isEmpty()) return 0;
        if (AppName.MAPS.equals(want) && AppName.isGoogleMaps(pkg)) return 101;
        if (l.equals(want)) return 100;
        if (l.startsWith(want)) return 80;
        if (l.contains(want)) return 60;
        if (p.contains(want)) return 50;
        if (want.contains(l) && l.length() >= 3) return 40;
        return 0;
    }
}
