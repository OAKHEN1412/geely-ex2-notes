package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * สั่งเสียงแบบคุยต่อได้ — ตัดสินใจ "ฟังต่อไหม/จบไหม" + เก็บบริบทบทสนทนา · Java ล้วน ทดสอบบนคอมได้ (VoiceChatTest)
 * Claude ตอบเป็นคำถามกลับ/ต้องการข้อมูล → พูดจบแล้วเปิดไมค์ฟังต่อ → ส่งคำพูดถัดไปพร้อมบริบทเดิม
 *  - สัญญาณ "ฟังต่อ": บรรทัดท้าย [[ASK]] (ตัดออกก่อนพูด) หรือคำตอบลงท้าย ? / ไหม / มั้ย / หรือเปล่า
 *  - จบเมื่อ: เงียบ LISTEN_SILENCE_MS · ผู้ใช้พูด พอ/จบ/ไม่เป็นไร/โอเคแค่นี้ · ครบ MAX_ROUNDS รอบ
 *  - บริบทหมดอายุหลังเงียบ IDLE_EXPIRE_MS
 */
final class VoiceChat {
    private VoiceChat() {}

    static final String ASK_MARK = "[[ASK]]";
    static final int MAX_ROUNDS = 6;
    static final int HISTORY_TURNS = 4;
    static final long LISTEN_SILENCE_MS = 6000;
    static final long IDLE_EXPIRE_MS = 600000;   // 10 นาที: --resume คุยต่อได้ · เก่ากว่านี้ใช้ recent.md/memory.md แทน

    // ---------- คำตอบของ Claude ----------

    static final class Reply {
        final String text; final boolean ask;
        Reply(String text, boolean ask) { this.text = text; this.ask = ask; }
        public String toString() { return (ask ? "ASK:" : "END:") + text; }
    }

    private static final Pattern MARK = Pattern.compile("\\s*\\[\\[\\s*ASK\\s*\\]\\]\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern PARTICLE_TAIL = Pattern.compile("(ครับ|คับ|ค่ะ|คะ|นะครับ|นะคะ|นะ|จ๊ะ|จ้ะ|ฮะ|เหรอ|หรอ|ล่ะ|ละ|ๆ|\\s)+$");
    private static final String[] Q_TAIL = {"ไหม", "มั้ย", "มัย", "หรือเปล่า", "รึเปล่า", "หรือไม่", "ใช่ไหม", "ใช่มั้ย", "ดีไหม", "ดีมั้ย"};

    /** คำตอบลงท้ายแบบคำถามไหม (? / ไหม / มั้ย / หรือเปล่า ...) · ลงท้าย ครับ/ค่ะ/คะ ได้ */
    static boolean looksLikeQuestion(String t) {
        if (t == null) return false;
        String s = t.trim();
        if (s.isEmpty()) return false;
        char last = s.charAt(s.length() - 1);
        if (last == '?' || last == '？') return true;
        String core = PARTICLE_TAIL.matcher(s).replaceFirst("").trim();
        if (core.endsWith("?") || core.endsWith("？")) return true;
        for (String q : Q_TAIL) if (core.endsWith(q)) return true;
        return false;
    }

    /** แยก marker ออกจากคำตอบ · ask = มี [[ASK]] หรือเข้าลักษณะคำถาม · text ไม่มี marker */
    static Reply parseReply(String raw) {
        if (raw == null) return new Reply("", false);
        boolean marked = MARK.matcher(raw).find();
        String text = MARK.matcher(raw).replaceAll(" ").trim();
        return new Reply(text, marked || looksLikeQuestion(text));
    }

    // ---------- ผู้ใช้พูดจบ ----------

    private static final Pattern END_PARTICLE = Pattern.compile("(ครับ|คับ|ค่ะ|คะ|นะครับ|นะคะ|นะ|จ้า|จ้ะ|แล้ว|ละ|แหละ|เลย|ก็ได้|ล่ะ|\\s)+$");
    private static final String[] END_EXACT = {"พอ", "จบ", "พอแล้ว", "จบแล้ว", "พอก่อน", "จบก่อน", "พอได้", "แค่นี้", "แค่นั้น", "stop", "enough", "thanks", "no", "done"};
    private static final String[] END_CONTAINS = {"ไม่เป็นไร", "โอเคแค่นี้", "โอเคแค่นั้น", "เอาแค่นี้", "ไม่ต้องแล้ว", "ไม่มีแล้ว", "ไม่มีอะไรแล้ว", "ไม่เอาแล้ว", "ขอบคุณแค่นี้"};

    /** ผู้ใช้สั่งจบการคุย (พอ/จบ/ไม่เป็นไร/โอเคแค่นี้) */
    static boolean isEnd(String said) {
        if (said == null) return false;
        String c = said.toLowerCase(Locale.US).replaceAll("[\\s.,!?'\"_\\-/]+", "");
        if (c.isEmpty()) return false;
        String core = END_PARTICLE.matcher(c).replaceFirst("");
        for (String e : END_EXACT) if (c.equals(e) || core.equals(e)) return true;
        for (String e : END_CONTAINS) if (c.contains(e)) return true;
        return false;
    }

    // ---------- ฟังต่อไหม ----------

    /** @param rounds จำนวนรอบที่ Claude ตอบแล้วในสายนี้ (รอบแรก = 1) */
    static boolean listenAgain(boolean ask, int rounds) { return ask && rounds < MAX_ROUNDS; }

    /** เงียบเกินเวลา = จบ · เริ่มพูดแล้วไม่นับ */
    static boolean silenceTimedOut(long listenStartedAt, long speechStartedAt, long now) {
        return speechStartedAt <= 0 && now - listenStartedAt >= LISTEN_SILENCE_MS;
    }

    // ---------- บริบท ----------

    private static final Pattern SID = Pattern.compile("^[0-9A-Za-z\\-]{8,64}$");
    static boolean validSessionId(String id) { return id != null && SID.matcher(id).matches(); }

    static final class Session {
        private final List<String[]> turns = new ArrayList<String[]>();
        private long lastAt;
        private String sid;

        synchronized boolean active(long now) { return lastAt != 0 && !turns.isEmpty() && now - lastAt < IDLE_EXPIRE_MS; }
        synchronized void reset() { turns.clear(); lastAt = 0; sid = null; }
        synchronized int size() { return turns.size(); }

        /** บันทึกรอบ (ผู้ใช้พูด/Claude ตอบ) · บริบทเก่าหมดอายุ = เริ่มใหม่ */
        synchronized void add(String said, String reply, String sessionId, long now) {
            if (!active(now)) { turns.clear(); sid = null; }
            turns.add(new String[]{said == null ? "" : said, reply == null ? "" : reply});
            while (turns.size() > 8) turns.remove(0);
            if (validSessionId(sessionId)) sid = sessionId;
            lastAt = now;
        }

        /** session id ของ Claude Code สำหรับ --resume · null = ไม่มี/หมดอายุ */
        synchronized String resumeId(long now) { return active(now) ? sid : null; }

        /** สำเนาประวัติ HISTORY_TURNS รอบล่าสุด (ว่างถ้าหมดอายุ) */
        synchronized List<String[]> recent(long now) {
            List<String[]> out = new ArrayList<String[]>();
            if (!active(now)) return out;
            for (int i = Math.max(0, turns.size() - HISTORY_TURNS); i < turns.size(); i++) out.add(turns.get(i));
            return out;
        }
    }

    private static String clip(String s, int n) { return s.length() <= n ? s : s.substring(0, n) + "…"; }

    /** ใช้เมื่อ --resume ไม่ได้: แนบประวัติล่าสุดเข้าไปใน prompt · ไม่มีประวัติ = ส่งคำพูดตรง ๆ */
    static String buildPrompt(Session s, String said, long now) {
        List<String[]> h = s == null ? new ArrayList<String[]>() : s.recent(now);
        if (h.isEmpty()) return said;
        StringBuilder b = new StringBuilder("[บทสนทนาก่อนหน้า (สั้น ๆ) — ผู้ใช้กำลังตอบต่อจากนี้]\n");
        for (String[] t : h) b.append("ผู้ใช้: ").append(clip(t[0], 300)).append("\nคุณ: ").append(clip(t[1], 300)).append('\n');
        b.append("[ผู้ใช้พูดต่อ]\n").append(said);
        return b.toString();
    }
}
