package com.oakhen.ex2dev;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Claude Code (แพ็กเกจ Pro/Max ของผู้ใช้) ที่ลงใน Termux บนจอรถ — wrapper $PREFIX/bin/claude (proot + musl, ดู memory/HANDOFF)
 *  - token จาก `claude setup-token` วางผ่านหน้าเว็บ → ส่งเข้า Termux ทาง stdin → ~/.config/ex2/claude-token (600)
 *    OAKHEN เก็บแค่ "ตั้งแล้ว" + 4 ตัวท้าย ไม่เก็บ token
 *  - คำสั่ง `ex2` ใน Termux = สั่งรถผ่าน OAKHEN ทาง 127.0.0.1:8088 ด้วย token ภายในเครื่อง (ใช้ได้เฉพาะ loopback)
 *  - permission mode = auto (Claude Code ใน Termux มีสิทธิ์แค่แอปธรรมดา: เรียก su ไม่ได้ — ยืนยันบนรถ 30 พ.ย.)
 *  - เสียง: claude -p ข้อความ (stdin) --permission-mode dontAsk --allowedTools VOICE_TOOLS (สิทธิ์เต็มใน Termux ตั้งแต่ 10 ธ.ค.) → ฟองคำตอบ/พูด
 *    (สมองหลักของคำสั่งเสียงทั้งสองปุ่ม — ดู VoiceRoute · thinking ปิด · log tag EX2CC มีเวลาแยกส่วน)
 *  - เปิด claude ใน Termux เอง: ค่าเริ่ม auto mode (~/.claude/settings.json defaultMode)
 */
final class ClaudeCode {
    static final String TAG = "EX2CC";
    static final String K_SET = "cc_token_set", K_HINT = "cc_token_hint", K_CHECK = "cc_last_check", K_SETUP_VER = "cc_setup_ver";
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();

    private ClaudeCode() {}

    static boolean ready(Context c) { return Prefs.get(c, K_SET, false) && TermuxRun.installed(c); }

    static JSONObject info(Context c) {
        try {
            return new JSONObject().put("termux", TermuxRun.installed(c)).put("configured", Prefs.get(c, K_SET, false))
                    .put("hint", Prefs.of(c).getString(K_HINT, null)).put("lastCheck", Prefs.of(c).getString(K_CHECK, null));
        } catch (Throwable t) { return new JSONObject(); }
    }

    // ข้อความ ex2 / CLAUDE.md / prompt เสียง อยู่ใน ClaudeCodeText (Java ล้วน ทดสอบบนคอมได้)
    static final String VOICE_PROMPT = ClaudeCodeText.VOICE_PROMPT;

    /**
     * ติดตั้ง ex2 + token ภายใน + CLAUDE.md + ค่า auto mode ใน Termux (เรียกซ้ำได้ ไม่ทับ settings อื่นของผู้ใช้)
     * localToken = token ของ WebDash ที่ใช้ได้เฉพาะ 127.0.0.1
     */
    static TermuxRun.Result setup(Context app, String localToken) {
        String script = "set -e; umask 077; mkdir -p ~/.config/ex2 ~/.claude ~/ex2\n"
                + "cat > ~/.config/ex2/oakhen-token\n"     // stdin = token ภายใน
                + "cat > $PREFIX/bin/ex2 <<'EX2EOF'\n" + ClaudeCodeText.EX2 + "EX2EOF\n"
                + "chmod 755 $PREFIX/bin/ex2\n"
                + "cat > ~/ex2/CLAUDE.md <<'MDEOF'\n" + ClaudeCodeText.CLAUDE_MD + "MDEOF\n"
                + "touch ~/ex2/memory.md ~/ex2/recent.md\n"   // ความจำ (CLAUDE.md @import) — ไม่ทับของเดิม
                // auto mode เป็นค่าเริ่มต้นตอนเปิด claude เอง + อนุญาต ex2 ไม่ต้องถาม (รวมกับ settings เดิมถ้ามี)
                + "node -e '\n"
                + "const fs=require(\"fs\"),f=process.env.HOME+\"/.claude/settings.json\";\n"
                + "let s={};try{s=JSON.parse(fs.readFileSync(f,\"utf8\"))}catch(e){}\n"
                + "s.permissions=s.permissions||{};s.permissions.defaultMode=\"auto\";\n"
                + "const a=new Set(s.permissions.allow||[]);a.add(\"Bash(ex2 *)\");s.permissions.allow=[...a];\n"
                + "fs.writeFileSync(f,JSON.stringify(s,null,2));'\n"
                // ข้ามหน้าแรก (เลือกธีม) — แป้นพิมพ์บนจอรถไม่ขึ้นใน Termux (ecarx-keypad = แป้นพิมพ์จริง)
                + "node -e '\n"
                + "const fs=require(\"fs\"),f=process.env.HOME+\"/.claude.json\";\n"
                + "let s={};try{s=JSON.parse(fs.readFileSync(f,\"utf8\"))}catch(e){}\n"
                + "s.hasCompletedOnboarding=true;s.theme=s.theme||\"dark\";\n"
                + "const w=process.env.HOME+\"/ex2\";s.projects=s.projects||{};s.projects[w]=Object.assign(s.projects[w]||{},{hasTrustDialogAccepted:true});\n"
                + "fs.writeFileSync(f,JSON.stringify(s,null,2));'\n"
                + "command -v tmux >/dev/null || pkg install -y tmux >/dev/null 2>&1\n"
                + "grep -q focus-events ~/.tmux.conf 2>/dev/null || echo 'set -g focus-events on' >> ~/.tmux.conf\n"
                + "echo ok\n";
        return TermuxRun.run(app, script, localToken, 120000);
    }

    /** บันทึก token (sk-ant-oat01-…) เข้า Termux แล้วลองเรียก Claude Code จริง · คืนข้อความผล */
    static String saveToken(Context app, String token, String localToken) {
        TermuxRun.Result s = setup(app, localToken);
        if (!s.ok()) return "⚠️ ตั้งค่า Termux ไม่สำเร็จ: " + s;
        TermuxRun.Result r = TermuxRun.run(app, "umask 077; mkdir -p ~/.config/ex2; cat > ~/.config/ex2/claude-token; echo saved", token, 15000);
        if (!r.ok()) return "⚠️ บันทึก token ไม่สำเร็จ: " + r;
        Prefs.of(app).edit().putBoolean(K_SET, true).putString(K_HINT, "…" + token.substring(token.length() - 4)).apply();
        return check(app);
    }

    static void removeToken(Context app) {
        TermuxRun.run(app, "rm -f ~/.config/ex2/claude-token", null, 15000);
        Prefs.of(app).edit().remove(K_SET).remove(K_HINT).remove(K_CHECK).apply();
    }

    /** เรียก Claude Code สั้น ๆ เพื่อยืนยันว่า token ใช้ได้ */
    static String check(Context app) {
        Res r = prompt(app, "ตอบคำว่า พร้อม คำเดียว", false, 90000);
        String msg = r.error != null ? "⚠️ " + r.error : "✓ Claude Code ใช้ได้ (" + r.text + ")";
        // ล็อกอินด้วย /login ใน Claude Code เอง (ไม่ผ่าน setup-token) ก็นับว่าพร้อม — ทดสอบผ่านเมื่อไหร่ เปิดใช้กับไมค์เลย
        if (r.error == null && !Prefs.get(app, K_SET, false)) {
            Prefs.of(app).edit().putBoolean(K_SET, true).putString(K_HINT, "ล็อกอินใน Claude Code").apply();
            try { setup(app, WebDash.localToken(app)); } catch (Throwable ignored) {}
        }
        Prefs.of(app).edit().putString(K_CHECK, new java.text.SimpleDateFormat("d/M HH:mm", java.util.Locale.US).format(new java.util.Date()) + " " + msg).apply();
        return msg;
    }

    // ---------- Claude Code แบบโต้ตอบ (tmux session "cc") — พิมพ์จากมือถือแทนแป้นพิมพ์จอรถ ----------

    static final String START_CC = "tmux has-session -t cc 2>/dev/null || tmux new-session -d -s cc -x 120 -y 40 -c ~/ex2 'claude; exec bash'";

    /** เปิดหน้า Termux บนจอรถ แสดง session cc (สร้างถ้ายังไม่มี) */
    static boolean openOnScreen(Context app) {
        return TermuxRun.openSession(app, START_CC + "; exec tmux attach -t cc");
    }

    /** พิมพ์ข้อความเข้า Claude Code (+ Enter) · null = สำเร็จ */
    static String send(Context app, String text) {
        String t = text.replace('\r', ' ').replace('\n', ' ');
        TermuxRun.Result r = TermuxRun.run(app, START_CC + "; tmux send-keys -t cc -l -- \"$(cat)\" && tmux send-keys -t cc Enter", t, 15000);
        return r.ok() ? null : r.toString();
    }

    private static final String[][] KEYS = {
            {"enter", "Enter"}, {"esc", "Escape"}, {"up", "Up"}, {"down", "Down"}, {"left", "Left"}, {"right", "Right"},
            {"tab", "Tab"}, {"btab", "BTab"}, {"ctrlc", "C-c"}, {"bs", "BSpace"}, {"1", "1"}, {"2", "2"}, {"3", "3"}, {"y", "y"}, {"n", "n"},
    };

    /** ปุ่มพิเศษ (เฉพาะในรายการ) · null = สำเร็จ */
    static String key(Context app, String name) {
        for (String[] k : KEYS) if (k[0].equals(name)) {
            TermuxRun.Result r = TermuxRun.run(app, START_CC + "; tmux send-keys -t cc " + k[1], null, 15000);
            return r.ok() ? null : r.toString();
        }
        return "ไม่รู้จักปุ่ม " + name;
    }

    /** ข้อความบนหน้าจอ Claude Code ตอนนี้ (ตัดบรรทัดว่างท้าย, 45 บรรทัดล่าง) */
    static String screen(Context app) {
        TermuxRun.Result r = TermuxRun.run(app, "tmux capture-pane -p -J -t cc 2>/dev/null || echo '(ยังไม่ได้เปิด Claude Code)'", null, 15000);
        if (r.fail != null) return "(" + r.fail + ")";
        String[] lines = r.out.split("\n", -1);
        int end = lines.length;
        while (end > 0 && lines[end - 1].trim().isEmpty()) end--;
        StringBuilder b = new StringBuilder();
        for (int i = Math.max(0, end - 45); i < end; i++) b.append(lines[i]).append('\n');
        return b.toString();
    }

    static final class Res { String text, error, sessionId; boolean ask; double cost; long totalMs, claudeMs, apiMs; int turns; }

    /** เวลา (วิ) ที่ Claude Code ถูกตัดทิ้งเองใน Termux ตอนสั่งผ่านเสียง — สั้นกว่าเวลารอฝั่งแอปนิดหน่อย กัน process ค้างกินแบต */
    static final int VOICE_TIMEOUT_S = 24;
    /** สิทธิ์เต็ม (ผู้ใช้สั่ง 10 ธ.ค.): ทุก tool ใน Termux โดยไม่ถาม — ยังไม่มี root เพราะ Termux เรียก su ไม่ได้ · ข้อห้ามเรื่องการขับขี่อยู่ใน VOICE_PROMPT */
    static final String VOICE_TOOLS = "Bash,Read,Write,Edit,Glob,Grep,WebSearch,WebFetch";
    /** ตอบเร็ว: ปิด extended thinking + ไม่ยิง telemetry/เช็กอัปเดตตอนเริ่ม (เสียง = คำสั่งสั้น) */
    static final String VOICE_ENV = "MAX_THINKING_TOKENS=0 CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1 ";

    /** คำสั่ง shell ที่รันใน Termux (ข้อความผู้ใช้เข้าทาง stdin) — แยกออกมาให้ทดสอบ/อ่านง่าย */
    static String command(boolean voice) { return command(voice, null); }

    /** resumeId = session id ของ Claude Code (รอบก่อนในบทสนทนาเสียง) → --resume · ไม่ผ่าน VoiceChat.validSessionId = ไม่ใส่ */
    static String command(boolean voice, String resumeId) {
        // ผ่านเสียง: dontAsk + อนุญาตแค่ ex2 และค้นเว็บ (ไม่มีใครกดอนุญาตระหว่างขับ) · auto mode ใช้ตอนผู้ใช้เปิด claude ใน Termux เอง
        // ccms = เวลา claude จริง (วัดในเครื่อง) พิมพ์ลง stderr เพื่อแยกจากเวลา Termux/RUN_COMMAND ที่ใช้ไปเปล่า ๆ
        String claude = "claude -p --output-format json --permission-mode dontAsk --max-turns 8 --model haiku"
                + (voice && VoiceChat.validSessionId(resumeId) ? " --resume " + resumeId : "")
                + (voice ? " --append-system-prompt " + shellQuote(VOICE_PROMPT) + " --allowedTools '" + VOICE_TOOLS + "'" : "");
        return "cd ~/ex2 && S=$(date +%s%N); " + (voice ? VOICE_ENV + "timeout -k 2 " + VOICE_TIMEOUT_S + " " : "") + claude
                + "; R=$?; echo \"ccms=$(( ($(date +%s%N)-S)/1000000 ))\" >&2; exit $R";
    }

    /** claude -p (ข้อความทาง stdin) ใน ~/ex2 · voice=true: ใส่ prompt เสียง + อนุญาต ex2/ค้นเว็บ · log EX2CC มีเวลาแยกส่วน */
    static Res prompt(Context app, String text, boolean voice, long timeoutMs) { return prompt(app, text, voice, timeoutMs, null); }

    static Res prompt(Context app, String text, boolean voice, long timeoutMs, String resumeId) {
        long t0 = SystemClock.elapsedRealtime();
        // เสียง: ถาม Claude Code ที่เปิดค้างไว้ (ccd) ก่อน — ไม่ต้องรอ claude เริ่มใหม่ · ต่อไม่ได้ = ทางเดิม (RUN_COMMAND)
        String ccdOut = voice ? Ccd.ask(app, text, timeoutMs) : null;
        TermuxRun.Result r = ccdOut != null ? null : TermuxRun.run(app, command(voice, resumeId), text, timeoutMs);
        long t1 = SystemClock.elapsedRealtime();
        Res res = new Res();
        res.totalMs = t1 - t0;
        java.util.regex.Matcher cm = java.util.regex.Pattern.compile("ccms=(\\d+)").matcher(r == null || r.err == null ? "" : r.err);
        res.claudeMs = cm.find() ? Long.parseLong(cm.group(1)) : -1;
        if (r != null && r.fail != null) { res.error = r.fail; logTime(res, "FAIL " + r.fail); return res; }
        try {
            String out = (ccdOut != null ? ccdOut : r.out).trim();
            if (ccdOut != null) Log.i(TAG, "via ccd (Claude Code ค้างไว้)");
            JSONObject j = new JSONObject(out.substring(out.indexOf('{')));
            res.text = j.optString("result", "").trim();
            res.sessionId = j.optString("session_id", null);
            if (voice) { VoiceChat.Reply rp = VoiceChat.parseReply(res.text); res.text = rp.text; res.ask = rp.ask; }   // ตัด [[ASK]] ออกเสมอ (ทุกทางที่เรียกด้วยเสียง)
            res.cost = j.optDouble("total_cost_usd", 0);
            res.apiMs = j.optLong("duration_api_ms", -1);
            res.turns = j.optInt("num_turns", 0);
            if (j.optBoolean("is_error")) res.error = res.text.isEmpty() ? "Claude Code ผิดพลาด" : res.text;
        } catch (Throwable t) {
            res.error = r == null ? "อ่านผล ccd ไม่ได้" : r.exit == 124 || r.exit == 137 ? "Claude Code ช้าเกินไป" : "อ่านผล Claude Code ไม่ได้ (exit " + r.exit + ") " + (r.err.length() > 200 ? r.err.substring(0, 200) : r.err);
        }
        logTime(res, res.error != null ? "ERR " + res.error : res.text);
        return res;
    }

    /** EX2CC time: total = ตั้งแต่ส่งเข้า Termux ถึงได้ผล · claude = เวลา claude จริงใน Termux · api = เวลาเรียก API ของ claude · overhead = total-claude (Termux dispatch) */
    private static void logTime(Res r, String what) {
        Log.i(TAG, "time total=" + r.totalMs + "ms claude=" + r.claudeMs + "ms api=" + r.apiMs + "ms turns=" + r.turns
                + (r.claudeMs >= 0 ? " termuxOverhead=" + (r.totalMs - r.claudeMs) + "ms" : "") + " cost=$" + r.cost);
        Log.i(TAG, "prompt → " + what);
    }

    private static volatile long sWarmAt;

    /**
     * อุ่นเครื่องตอนเริ่มฟังเสียง (ระหว่างผู้ใช้พูด ~3-5 วิ): ปลุก Termux + โหลดไฟล์ claude (proot) เข้าแคชหน้า เพื่อให้รอบจริงเริ่มเร็วขึ้น
     * ไม่ใช้ token · ไม่ซ้ำภายใน 3 นาที · ไม่รัน setup (ติดตั้งแล้วจากตอนใส่ token)
     */
    static void warm(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (!ready(app) || SystemClock.elapsedRealtime() - sWarmAt < 180000 && sWarmAt != 0) return;
        sWarmAt = SystemClock.elapsedRealtime();
        POOL.execute(new Runnable() {
            public void run() {
                long t = SystemClock.elapsedRealtime();
                // ex2/CLAUDE.md ใน Termux ไม่อัปเดตเองตอนลง OAKHEN ใหม่ → เนื้อหาเปลี่ยน (เช่นเพิ่ม ex2 split) = ติดตั้งซ้ำครั้งเดียว
                String ver = Integer.toHexString((ClaudeCodeText.EX2 + ClaudeCodeText.CLAUDE_MD).hashCode());
                if (!ver.equals(Prefs.of(app).getString(K_SETUP_VER, null))) {
                    TermuxRun.Result s = setup(app, WebDash.localToken(app));
                    Log.i(TAG, "re-setup ex2 " + ver + " → " + (s.ok() ? "ok" : s.toString()));
                    if (s.ok()) Prefs.of(app).edit().putString(K_SETUP_VER, ver).apply();
                }
                if (Ccd.ensure(app)) { Log.i(TAG, "warm: ccd พร้อม " + (SystemClock.elapsedRealtime() - t) + "ms"); return; }
                TermuxRun.Result r = TermuxRun.run(app, "cd ~/ex2 && timeout 20 claude --version", null, 25000);
                Log.i(TAG, "warm " + (SystemClock.elapsedRealtime() - t) + "ms → " + (r.ok() ? r.out.trim() : r.toString()));
            }
        });
    }

    /** เสียง → Claude Code (บนเธรดผู้เรียก — ห้ามเรียกบน main) · timeoutMs = เวลารอฝั่งแอป */
    static Res askSync(Context app, String said, long timeoutMs) {
        Res r = prompt(app.getApplicationContext(), said, true, timeoutMs);
        logTurn(app, said, r);
        return r;
    }

    /**
     * เสียง → Claude Code แบบมีบริบท (คุยต่อ): มี session เดิม → --resume · ล้ม → ลองใหม่โดยแนบประวัติ 4 รอบล่าสุดใน prompt
     * chat = null → เหมือน askSync ธรรมดา · ผู้เรียกบันทึกรอบลง chat เอง (chat.add) หลังได้คำตอบ
     */
    static Res askSync(Context app, String said, long timeoutMs, VoiceChat.Session chat) {
        Context a = app.getApplicationContext();
        long now = System.currentTimeMillis();
        String sid = chat == null ? null : chat.resumeId(now);
        Res r = prompt(a, said, true, timeoutMs, sid);
        if (r.error != null && chat != null && !chat.recent(now).isEmpty()) {
            Log.w(TAG, "resume ล้ม (" + r.error + ") → แนบประวัติแทน");
            r = prompt(a, VoiceChat.buildPrompt(chat, said, now), true, timeoutMs, null);
        }
        logTurn(a, said, r);
        return r;
    }

    // ---------- ความจำ: ~/ex2/recent.md (บทสนทนาล่าสุด, แอปเขียนเอง) + ~/ex2/memory.md (Claude จดเอง) ----------
    static final int RECENT_LINES = 30;
    private static final ExecutorService MEM = Executors.newSingleThreadExecutor();

    /** บรรทัดบันทึก 1 รอบ (บรรทัดเดียว ตัดยาว) — แยกไว้ทดสอบ */
    static String recentLine(String said, String reply, long now) {
        String t = new java.text.SimpleDateFormat("d/M HH:mm", java.util.Locale.US).format(new java.util.Date(now));
        return "- " + t + " ผู้ใช้: " + oneLine(said, 200) + " → คุณ: " + oneLine(reply, 300);
    }

    private static String oneLine(String s, int n) {
        String t = s == null ? "" : s.replaceAll("[\\r\\n]+", " ").trim();
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }

    /** ต่อท้าย recent.md (เก็บ RECENT_LINES บรรทัดล่าสุด) นอกเส้นทางตอบ — ข้อความเข้าทาง stdin ไม่ผ่าน shell */
    static void logTurn(Context app, final String said, final Res r) {
        if (r == null || r.error != null || said == null || said.trim().isEmpty()) return;
        final Context a = app.getApplicationContext();
        final String line = recentLine(said, r.text, System.currentTimeMillis());
        MEM.execute(new Runnable() { public void run() {
            TermuxRun.Result x = TermuxRun.run(a, "f=~/ex2/recent.md; { cat; echo; } | grep -v '^[[:space:]]*$' >> $f; tail -n " + RECENT_LINES + " $f > $f.t && cat $f.t > $f; rm -f $f.t", line, 15000);
            if (!x.ok()) Log.w(TAG, "recent.md: " + x);
        } });
    }

    /** ล้างความจำทั้งสองไฟล์ · null = สำเร็จ */
    static String clearMemory(Context app) {
        TermuxRun.Result r = TermuxRun.run(app, ": > ~/ex2/memory.md; : > ~/ex2/recent.md; echo ok", null, 15000);
        return r.ok() ? null : r.toString();
    }

    /** จำนวนเรื่องที่จำ (บรรทัดที่ขึ้นต้น -) · -1 = อ่านไม่ได้ */
    static int memoryCount(Context app) {
        TermuxRun.Result r = TermuxRun.run(app, "grep -c '^-' ~/ex2/memory.md 2>/dev/null || echo 0", null, 15000);
        try { return r.ok() ? Integer.parseInt(r.out.trim().split("\\s+")[0]) : -1; } catch (Throwable t) { return -1; }
    }

    /** เนื้อหา memory.md (ไว้แสดงในหน้า OAKHEN) */
    static String memoryText(Context app) {
        TermuxRun.Result r = TermuxRun.run(app, "cat ~/ex2/memory.md 2>/dev/null", null, 15000);
        return r.ok() ? r.out.trim() : null;
    }

    private static String shellQuote(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    /** เสียง → Claude Code → ฟองคำตอบ */
    static void ask(final Context ctx, final String said) {
        final Context app = ctx.getApplicationContext();
        POOL.execute(new Runnable() {
            public void run() {
                Res r = prompt(app, said, true, 120000);
                logTurn(app, said, r);   // (ทางเดิม: ปุ่มอื่นที่ยังเรียก ask() ตรง ๆ)
                String out = r.error != null ? "⚠️ " + r.error : r.text.isEmpty() ? "✓" : r.text;
                VoiceCmd.show(app, out, Math.max(4000, Math.min(12000, out.length() * 120L)));
            }
        });
    }
}
