package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * แปลงข้อความแจ้งเตือนนำทางของ Google Maps (ไทย/อังกฤษ) เป็นข้อมูลแยกฟิลด์ — logic ล้วน ไม่พึ่ง android.*
 * หลักการ: ตัดแต่ละบรรทัดเป็นท่อนด้วยตัวคั่น (· • | - – — ( ) ขึ้นบรรทัด) แล้วจัดประเภทแต่ละท่อน "ทั้งท่อน":
 *   ETA (เวลาถึง) / ระยะเวลา / ระยะทาง / อื่น ๆ (= คำสั่งเลี้ยว)
 * บรรทัดที่มี ETA หรือระยะเวลา = บรรทัดสรุปทริป → ระยะทางในบรรทัดนั้น = ระยะทางที่เหลือ
 * บรรทัดอื่น → ระยะทางแรก = ระยะถึงทางเลี้ยวถัดไป
 */
public final class NavParse {
    private NavParse() {}

    /** ผลแยกข้อความ (ทุกฟิลด์ไม่เป็น null · ว่าง = ไม่มีข้อมูล) */
    public static final class NavInfo {
        public final String instruction, distance, eta, remaining, remainDist;
        public NavInfo(String instruction, String distance, String eta, String remaining, String remainDist) {
            this.instruction = instruction == null ? "" : instruction;
            this.distance = distance == null ? "" : distance;
            this.eta = eta == null ? "" : eta;
            this.remaining = remaining == null ? "" : remaining;
            this.remainDist = remainDist == null ? "" : remainDist;
        }
        public boolean isEmpty() {
            return instruction.isEmpty() && distance.isEmpty() && eta.isEmpty() && remaining.isEmpty() && remainDist.isEmpty();
        }
        @Override public String toString() {
            return "NavInfo{instr=" + instruction + ", dist=" + distance + ", eta=" + eta + ", rem=" + remaining + ", remDist=" + remainDist + "}";
        }
    }

    private static final String DIST_UNIT = "(?:กม\\.?|กิโลเมตร|ม\\.?|เมตร|km|kilometers?|kilometres?|m|meters?|metres?|mi|miles?|ft|feet|foot|yd|yards?)";
    private static final Pattern DIST = Pattern.compile("^(\\d+(?:[.,]\\d+)?)\\s*(" + DIST_UNIT + ")$", Pattern.CASE_INSENSITIVE);
    private static final String HR = "(?:ชม\\.?|ชั่วโมง|hours?|hrs?|h)";
    private static final String MIN = "(?:นาที|minutes?|mins?)";
    private static final Pattern DUR = Pattern.compile(
        "^(?:(\\d+)\\s*" + HR + ")?\\s*(?:(\\d+)\\s*" + MIN + ")?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ETA = Pattern.compile(
        "^(?:ถึง|ถึงเวลา|eta|arrive(?:s)?(?:\\s+(?:by|at))?|arriving(?:\\s+at)?|arrival)?[:\\s]*"
        + "(\\d{1,2}[:.]\\d{2})\\s*(น\\.?|[ap]\\.?\\s?m\\.?)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEP = Pattern.compile("\\s*[·•|–—()\\[\\]\\r\\n]+\\s*|\\s+-\\s+");
    private static final String[] JUNK = { "google maps", "กำลังนำทาง", "navigating", "แตะเพื่อกลับ", "tap to return", "ออกจากการนำทาง", "exit navigation" };
    private static final int MAX_INSTR = 120;

    /** ประเภทท่อน */
    private static final int T_OTHER = 0, T_ETA = 1, T_DUR = 2, T_DIST = 3;

    public static NavInfo parse(String title, String text, String subText, String bigText) {
        String[] srcs = { title, text, subText, bigText };
        String instr = "", dist = "", eta = "", rem = "", remDist = "";
        for (String src : srcs) {
            if (src == null || src.trim().isEmpty()) continue;
            // แต่ละบรรทัดจริง (\n) ประเมินแยก แล้วแต่ละบรรทัดค่อยตัดท่อน
            for (String line : src.split("[\\r\\n]+")) {
                List<String> frags = new ArrayList<String>();
                for (String f : SEP.split(line)) {
                    f = clean(f);
                    if (!f.isEmpty()) frags.add(f);
                }
                if (frags.isEmpty()) continue;
                boolean summary = false;
                for (String f : frags) { int t = kind(f); if (t == T_ETA || t == T_DUR) { summary = true; break; } }
                boolean distTaken = false;
                for (String f : frags) {
                    switch (kind(f)) {
                        case T_ETA: if (eta.isEmpty()) eta = etaOf(f); break;
                        case T_DUR: if (rem.isEmpty()) rem = f; break;
                        case T_DIST:
                            if (summary) { if (remDist.isEmpty()) remDist = f; }
                            else if (!distTaken) { distTaken = true; if (dist.isEmpty()) dist = f; }
                            break;
                        default:
                            if (instr.isEmpty() && !isJunk(f)) instr = f.length() > MAX_INSTR ? f.substring(0, MAX_INSTR) : f;
                    }
                }
            }
        }
        return new NavInfo(instr, dist, eta, rem, remDist);
    }

    private static String clean(String s) {
        if (s == null) return "";
        s = s.replace(' ', ' ').replace(' ', ' ').replaceAll("[\\u200b-\\u200f\\u2066-\\u2069]", "");
        return s.replaceAll("\\s+", " ").trim();
    }

    private static boolean isJunk(String f) {
        String l = f.toLowerCase();
        for (String j : JUNK) if (l.equals(j) || l.startsWith(j)) return true;
        return !hasLetterOrDigit(f);
    }

    private static boolean hasLetterOrDigit(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isLetterOrDigit(s.charAt(i))) return true;
        return false;
    }

    private static int kind(String f) {
        if (ETA.matcher(f).matches()) return T_ETA;
        if (DIST.matcher(f).matches()) return T_DIST;
        Matcher m = DUR.matcher(f);
        if (m.matches() && (m.group(1) != null || m.group(2) != null)) return T_DUR;
        return T_OTHER;
    }

    /** ตัดคำนำหน้า (ถึง/ETA/Arrive) ออก เหลือเวลาล้วน เช่น "14:32" / "2:32 PM" */
    private static String etaOf(String f) {
        Matcher m = ETA.matcher(f);
        if (!m.matches()) return f;
        String t = m.group(1);
        String suf = m.group(2);
        if (suf != null) {
            String u = suf.replace(".", "").replace(" ", "");
            if (u.equalsIgnoreCase("am") || u.equalsIgnoreCase("pm")) t = t + " " + u.toUpperCase();
        }
        return t;
    }
}
