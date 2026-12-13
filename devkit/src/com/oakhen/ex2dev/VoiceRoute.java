package com.oakhen.ex2dev;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * ตัดสินใจเส้นทางของคำสั่งเสียง — ใช้ร่วมกันทั้ง VoiceCmd (ปุ่มบนจอ) และ VoiceAssistant (ปุ่มพวงมาลัย)
 * Java ล้วน ไม่มี Android → ทดสอบบนคอมด้วย fake (devkit/test/run_voice_route_test.sh)
 *
 *   คำสั้นที่ตัวจับคีย์เวิร์ดเข้าใจตรง ๆ  → LOCAL (ทันที ไม่ใช้เน็ต · ถ้า LOCAL ทำไม่ได้แบบ "ไม่เจอแอป" → ตกไปสายสมองข้างล่าง)
 *   ที่เหลือทั้งหมด                       → CLAUDE (Claude Code ใน Termux เป็นสมองหลัก, เกิน CLAUDE_TIMEOUT_MS = ล้ม)
 *   Claude ไม่พร้อม/ผิดพลาด/ช้าไป         → AGENT (Claude API ถ้าใส่ key) หรือ LLM (VoiceLlm) → KEYWORD (ผลจับคีย์เวิร์ดถ้ามี) → NONE ("ไม่เข้าใจ")
 */
final class VoiceRoute {
    /** คำสั้นที่ทำทันทีได้ (ตัวอักษรไม่นับเว้นวรรค) */
    static final int FAST_MAX_CHARS = 16;
    /** Claude Code เกินเวลานี้ = ถือว่าล้ม แล้วตกไปสายสำรอง */
    static final long CLAUDE_TIMEOUT_MS = 25000;

    enum Route { LOCAL, CLAUDE, AGENT, LLM, KEYWORD, NONE }

    /** ผลของหนึ่งขั้น: text = คำตอบที่จะแสดง/พูด (null = ขั้นนั้นแสดงผลเองแล้ว) */
    static final class Out {
        final boolean ok; final String text;
        Out(boolean ok, String text) { this.ok = ok; this.text = text; }
        public String toString() { return (ok ? "ok:" : "err:") + text; }
    }

    interface Handler {
        /** คืน null = ทำไม่ได้/ล้มเหลว → ลองขั้นถัดไป · ห้ามโยน exception ทิ้งออกนอก (ถ้าโยน ถือว่าล้ม) */
        Out run(Route r) throws Exception;
    }

    static final class Result {
        final Route route; final Out out; final List<Route> tried;
        Result(Route route, Out out, List<Route> tried) { this.route = route; this.out = out; this.tried = tried; }
        public String toString() { return route + " " + out + " tried=" + tried; }
    }

    private VoiceRoute() {}

    // ---------- คำสั้นตรง ๆ ----------

    /** คำขยายที่ทำให้ "ที่ชาร์จ" ไม่ใช่คำสั่งง่าย ๆ อีกต่อไป (ว่าง/เร็ว/ระยะ) → ให้ Claude คิด */
    private static final String[] QUALIFIERS = {"ว่าง", "เร็ว", "dc", "kw", "กิโล", "กม", "แถว", "available", "free", "ใกล้บ้าน", "ใกล้ที่"};
    /** "เปิดเพลง…" ที่มีชื่อเพลง/แนวต่อท้าย = ต้องให้ Claude เลือกแอป/ค้นหา · เฉพาะคำเดี่ยวเหล่านี้ที่ทำทันที */
    private static final String[] MUSIC_PLAIN = {"เปิดเพลง", "เล่นเพลง", "เล่นเพลงต่อ", "เปิดเพลงต่อ", "เล่นต่อ", "ฟังเพลง"};

    static String compact(String s) { return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.US); }

    /**
     * ทำทันทีในเครื่องได้ไหม
     * @param matched     ตัวจับคีย์เวิร์ด (VoiceParse/VoiceIntent) จับได้ — ไม่ใช่ UNKNOWN
     * @param kind        ชนิดคำสั่งที่จับได้ (VoiceParse.Cmd.kind หรือชื่อ VoiceIntent.Kind ตัวพิมพ์เล็ก) ใช้กรองกรณีต้องคิด
     */
    static boolean isFast(String said, boolean matched, String kind) {
        if (!matched) return false;
        if (kind != null && (kind.equalsIgnoreCase("split") || kind.equalsIgnoreCase("split_last") || kind.equalsIgnoreCase("split_end"))) return true;   // แบ่งจอ/แบ่งจอเดิม: ทำในเครื่องได้เสมอ ไม่จำกัดความยาว (ไม่เจอแอป → ตกไป Claude)
        String c = compact(said);
        if (c.isEmpty() || c.length() > FAST_MAX_CHARS) return false;
        String k = kind == null ? "" : kind.toLowerCase(Locale.US);
        // บ่นว่า "ร้อนจัง/หนาว" ไม่ใช่คำสั่งตรง ๆ (ไม่รู้ว่าแอร์เปิดอยู่ไหม/ควรปรับเท่าไร) → ให้ Claude อ่านสถานะแล้วตัดสินใจ
        if ((c.contains("ร้อน") || c.contains("หนาว")) && !c.matches(".*(\\d|องศา|อุณหภูมิ|temp).*")) return false;
        if (k.equals("charger")) {
            for (String q : QUALIFIERS) if (c.contains(q)) return false;
        }
        if (k.equals("app") || k.equals("media_search") || k.equals("open_app")) {
            if (c.startsWith("เปิดเพลง") || c.startsWith("เล่นเพลง") || c.startsWith("ฟังเพลง")) return false;   // "เปิดเพลงสบายๆ" ไม่ใช่ชื่อแอป
        }
        if (k.equals("media") || k.startsWith("media_")) {
            boolean plain = false;
            for (String m : MUSIC_PLAIN) if (c.equals(m)) plain = true;
            if (!plain && (c.startsWith("เปิดเพลง") || c.startsWith("เล่นเพลง") || c.startsWith("ฟังเพลง"))) return false;
        }
        return true;
    }

    /**
     * ลำดับเส้นทางที่จะลอง
     * @param claudeReady  ClaudeCode.ready()
     * @param agentEnabled ClaudeAgent.enabled()
     * @param llmAvailable VoiceLlm.available() (ใช้เมื่อไม่มี agent)
     * @param matched      ตัวจับคีย์เวิร์ดจับได้ (ใช้เป็นสายสำรองสุดท้าย)
     */
    static List<Route> plan(String said, boolean matched, String kind, boolean claudeReady, boolean agentEnabled, boolean llmAvailable) {
        List<Route> r = new ArrayList<Route>();
        boolean fast = isFast(said, matched, kind);
        if (fast) r.add(Route.LOCAL);   // ทำไม่ได้แบบ "ไม่เจอแอป" (LOCAL คืน null) → ตกไปสายสมองเหมือนคำยาว
        if (claudeReady) r.add(Route.CLAUDE);
        if (agentEnabled) r.add(Route.AGENT);
        else if (llmAvailable) r.add(Route.LLM);
        if (matched && !fast) r.add(Route.KEYWORD);
        r.add(Route.NONE);
        return r;
    }

    // ---------- รันตามแผน ----------

    private static final ExecutorService POOL = Executors.newCachedThreadPool(new ThreadFactory() {
        public Thread newThread(Runnable x) { Thread t = new Thread(x, "ex2-voice-route"); t.setDaemon(true); return t; }
    });

    /** ลองทีละขั้นตามแผน · ขั้นแรกที่คืนค่าไม่ null = จบ · CLAUDE ถูกจับเวลา (ล้ม = ไปขั้นต่อไป) · NONE ต้องคืนค่าเสมอ */
    static Result run(List<Route> plan, Handler h, long claudeTimeoutMs) {
        List<Route> tried = new ArrayList<Route>();
        for (final Route r : plan) {
            tried.add(r);
            Out o = null;
            try {
                o = r == Route.CLAUDE ? timed(r, h, claudeTimeoutMs) : h.run(r);
            } catch (Throwable ignored) { /* ล้ม → ขั้นต่อไป */ }
            if (o != null) return new Result(r, o, tried);
        }
        return new Result(Route.NONE, new Out(false, "ขอโทษ ไม่เข้าใจคำสั่ง ลองพูดใหม่นะ"), tried);
    }

    private static Out timed(final Route r, final Handler h, long ms) throws Exception {
        Future<Out> f = POOL.submit(new java.util.concurrent.Callable<Out>() { public Out call() throws Exception { return h.run(r); } });
        try {
            return f.get(ms, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            return null;
        } catch (ExecutionException e) {
            return null;
        }
    }

    // ---------- ข้อความสำหรับพูด/แสดง ----------

    /** ทำคำตอบของ Claude ให้พูดได้ (TTS): ตัด markdown/อีโมจิ/สัญลักษณ์ และเว้นวรรคซ้ำ */
    static String speakable(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i); i += Character.charCount(cp);
            if (cp == '*' || cp == '#' || cp == '`' || cp == '_' || cp == '>' || cp == '|' || cp == '~') continue;
            boolean emoji = cp >= 0x1F000 || (cp >= 0x2600 && cp <= 0x27BF) || (cp >= 0x2B00 && cp <= 0x2BFF) || cp == 0xFE0F || cp == 0x200D || cp == 0x20E3;
            if (emoji || Character.getType(cp) == Character.PRIVATE_USE) continue;   // เก็บ ° % ฯลฯ ไว้ให้ TTS อ่าน
            b.appendCodePoint(cp == '\n' || cp == '\r' ? ' ' : cp);
        }
        return b.toString().replaceAll("\\s{2,}", " ").trim();
    }
}
