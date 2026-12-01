package com.oakhen.ex2dev;

import android.content.Context;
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
 *  - เสียง: claude -p ข้อความ (stdin) --permission-mode dontAsk --allowedTools "Bash(ex2 *)" → ฟองคำตอบ (ใช้ได้แค่ ex2)
 *  - เปิด claude ใน Termux เอง: ค่าเริ่ม auto mode (~/.claude/settings.json defaultMode)
 */
final class ClaudeCode {
    static final String TAG = "EX2CC";
    static final String K_SET = "cc_token_set", K_HINT = "cc_token_hint", K_CHECK = "cc_last_check";
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();

    private ClaudeCode() {}

    static boolean ready(Context c) { return Prefs.get(c, K_SET, false) && TermuxRun.installed(c); }

    static JSONObject info(Context c) {
        try {
            return new JSONObject().put("termux", TermuxRun.installed(c)).put("configured", Prefs.get(c, K_SET, false))
                    .put("hint", Prefs.of(c).getString(K_HINT, null)).put("lastCheck", Prefs.of(c).getString(K_CHECK, null));
        } catch (Throwable t) { return new JSONObject(); }
    }

    private static final String EX2 =
            "#!/data/data/com.termux/files/usr/bin/bash\n"
            + "# ex2 — สั่งรถ Geely EX2 ผ่าน OAKHEN (สร้างโดย OAKHEN · แก้มือจะถูกเขียนทับ)\n"
            + "T=$(cat \"$HOME/.config/ex2/oakhen-token\" 2>/dev/null) || { echo 'ex2: ยังไม่ได้ตั้งค่า (เปิดสวิตช์หน้าเว็บใน OAKHEN)'; exit 1; }\n"
            + "U=http://127.0.0.1:8088\n"
            + "g(){ curl -s -m 15 -H \"X-Token: $T\" \"$U$1\"; echo; }\n"
            + "c(){ curl -s -m 15 -H \"X-Token: $T\" --data-urlencode \"kind=$1\" --data-urlencode \"value=$2\" \"$U/api/cmd\"; echo; }\n"
            + "case \"$1\" in\n"
            + "  status) g /api/live ;;\n"
            + "  trips) g /api/summary ;;\n"
            + "  apps) g /api/apps ;;\n"
            + "  ac|temp|fan|mode|regen|media) c \"$1\" \"$2\" ;;\n"
            + "  open) shift; c open \"$*\" ;;\n"
            + "  charger) c charger x ;;\n"
            + "  plan) shift; c plan \"$*\" ;;\n"
            + "  *) cat <<'EOF'\n"
            + "ex2 status              สถานะรถ (ความเร็ว เกียร์ 1=N 2=R 4=P 8=D แบต% ระยะวิ่งได้ ไมล์ แอร์ อุณหภูมิ พัดลม)\n"
            + "ex2 trips               สรุปเดือนนี้ + 10 ทริปล่าสุด (km, kWh, บาท)\n"
            + "ex2 ac on|off           แอร์\n"
            + "ex2 temp 16-32          อุณหภูมิแอร์ (ทีละ 0.5)\n"
            + "ex2 fan 1-7             พัดลม\n"
            + "ex2 mode eco|comfort|sport\n"
            + "ex2 regen low|medium|high\n"
            + "ex2 media next|previous|play|pause\n"
            + "ex2 apps                รายชื่อแอปบนจอ\n"
            + "ex2 open <ชื่อแอป>       เปิดแอป\n"
            + "ex2 charger             นำทางไปที่ชาร์จใกล้สุด (Google Maps)\n"
            + "ex2 plan <ปลายทาง>      วางแผนทริป + จุดแวะชาร์จตามแบตจริง แล้วเปิด Maps\n"
            + "EOF\n"
            + "  ;;\n"
            + "esac\n";

    private static final String CLAUDE_MD =
            "# รถ Geely EX2 (จอ IHU629G, Android 9) — Claude Code ใน Termux\n\n"
            + "- สั่งรถด้วยคำสั่ง `ex2` เท่านั้น (ดู `ex2 help`) ห้ามเดาค่ารถ ให้อ่านจาก `ex2 status` / `ex2 trips`\n"
            + "- แบต 39.4 kWh · ช่วงค่าที่สั่งได้: อุณหภูมิ 16–32 °C, พัดลม 1–7\n"
            + "- เครื่องนี้คือจอรถ: ห้ามลบ/แก้ไฟล์นอก ~ และห้ามติดตั้งอะไรเพิ่มถ้าผู้ใช้ไม่ได้ขอ\n";

    static final String VOICE_PROMPT =
            "ผู้ใช้พูดสั่งผ่านไมค์ระหว่างขับรถ ข้อความมาจากระบบแปลงเสียงอาจสะกดเพี้ยน ให้ตีความตามบริบทรถ "
            + "ใช้คำสั่ง ex2 เพื่อสั่งหรืออ่านค่ารถ ทำให้ครบทุกอย่างที่ขอ "
            + "คำตอบสุดท้ายแสดงเป็นฟองข้อความบนจอ: ภาษาไทยสั้นมาก 1–2 ประโยค ไม่ใช้ markdown";

    /**
     * ติดตั้ง ex2 + token ภายใน + CLAUDE.md + ค่า auto mode ใน Termux (เรียกซ้ำได้ ไม่ทับ settings อื่นของผู้ใช้)
     * localToken = token ของ WebDash ที่ใช้ได้เฉพาะ 127.0.0.1
     */
    static TermuxRun.Result setup(Context app, String localToken) {
        String script = "set -e; umask 077; mkdir -p ~/.config/ex2 ~/.claude ~/ex2\n"
                + "cat > ~/.config/ex2/oakhen-token\n"     // stdin = token ภายใน
                + "cat > $PREFIX/bin/ex2 <<'EX2EOF'\n" + EX2 + "EX2EOF\n"
                + "chmod 755 $PREFIX/bin/ex2\n"
                + "cat > ~/ex2/CLAUDE.md <<'MDEOF'\n" + CLAUDE_MD + "MDEOF\n"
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

    static final class Res { String text, error; double cost; }

    /** claude -p (ข้อความทาง stdin) ใน ~/ex2 · voice=true: ใส่ prompt เสียง + อนุญาต ex2 */
    static Res prompt(Context app, String text, boolean voice, long timeoutMs) {
        // ผ่านเสียง: dontAsk + อนุญาตแค่ ex2 (ไม่มีใครกดอนุญาตระหว่างขับ) · auto mode ใช้ตอนผู้ใช้เปิด claude ใน Termux เอง
        String cmd = "cd ~/ex2 && claude -p --output-format json --permission-mode dontAsk --max-turns 10 --model haiku"
                + (voice ? " --append-system-prompt " + shellQuote(VOICE_PROMPT) + " --allowedTools 'Bash(ex2 *)'" : "");
        TermuxRun.Result r = TermuxRun.run(app, cmd, text, timeoutMs);
        Res res = new Res();
        if (r.fail != null) { res.error = r.fail; return res; }
        try {
            String out = r.out.trim();
            JSONObject j = new JSONObject(out.substring(out.indexOf('{')));
            res.text = j.optString("result", "").trim();
            res.cost = j.optDouble("total_cost_usd", 0);
            if (j.optBoolean("is_error")) res.error = res.text.isEmpty() ? "Claude Code ผิดพลาด" : res.text;
        } catch (Throwable t) {
            res.error = "อ่านผล Claude Code ไม่ได้ (exit " + r.exit + ") " + (r.err.length() > 200 ? r.err.substring(0, 200) : r.err);
        }
        Log.i(TAG, "prompt → " + (res.error != null ? "ERR " + res.error : res.text));
        return res;
    }

    private static String shellQuote(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    /** เสียง → Claude Code → ฟองคำตอบ */
    static void ask(final Context ctx, final String said) {
        final Context app = ctx.getApplicationContext();
        POOL.execute(new Runnable() {
            public void run() {
                Res r = prompt(app, said, true, 120000);
                String out = r.error != null ? "⚠️ " + r.error : r.text.isEmpty() ? "✓" : r.text;
                VoiceCmd.show(app, out, Math.max(4000, Math.min(12000, out.length() * 120L)));
            }
        });
    }
}
