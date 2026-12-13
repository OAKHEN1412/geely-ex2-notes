package com.oakhen.ex2dev;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.SecureRandom;

/**
 * ccd = Claude Code ที่เปิดค้างไว้ใน Termux (node ~/ex2/ccd.js, ดู devkit/data/termux/ccd.js) — สั่งเสียงไม่ต้องรอ claude เริ่มใหม่ทุกครั้ง
 *  - ask(): POST 127.0.0.1:PORT/ask · ต่อไม่ได้ = null (ผู้เรียกใช้ทางเดิม RUN_COMMAND) แล้วสั่งเปิด ccd เบื้องหลัง
 *  - ensure(): ping แล้วเทียบ ver (hash ของ ccd.js + args + CLAUDE.md) · ไม่ตรง/ไม่ตอบ = เขียนไฟล์ + เปิดใหม่
 *  - ปิดได้ด้วย pref ccd_on=false (กลับไปทางเดิมทั้งหมด)
 */
final class Ccd {
    private Ccd() {}

    static final String TAG = "EX2CC";
    static final int PORT = 8790;
    static final String K_ON = "ccd_on", K_SECRET = "ccd_secret";
    private static volatile long sStartAt;

    static boolean on(Context c) { return Prefs.get(c, K_ON, true) && ClaudeCode.ready(c); }

    /** args ของ claude แบบค้าง (stream-json) — ให้ตรงกับ ClaudeCode.command(voice=true) */
    static JSONArray args() {
        String[] a = {"-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose",
                "--permission-mode", "dontAsk", "--max-turns", "8", "--model", "haiku",
                "--append-system-prompt", ClaudeCode.VOICE_PROMPT, "--allowedTools", ClaudeCode.VOICE_TOOLS};
        JSONArray j = new JSONArray();
        for (String s : a) j.put(s);
        return j;
    }

    static String ver() {
        return Integer.toHexString((CcdJs.JS + args().toString() + ClaudeCodeText.CLAUDE_MD + ClaudeCodeText.EX2).hashCode());
    }

    private static String secret(Context c) {
        String s = Prefs.of(c).getString(K_SECRET, null);
        if (s == null) {
            byte[] b = new byte[18];
            new SecureRandom().nextBytes(b);
            StringBuilder h = new StringBuilder();
            for (byte x : b) h.append(String.format("%02x", x & 0xff));
            s = h.toString();
            Prefs.of(c).edit().putString(K_SECRET, s).apply();
        }
        return s;
    }

    /** ถาม ccd · คืน JSON (ผลแบบ claude -p json) หรือ null = ต่อไม่ได้/ปิดอยู่ */
    static String ask(Context ctx, String text, long timeoutMs) {
        final Context app = ctx.getApplicationContext();
        if (!on(app)) return null;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://127.0.0.1:" + PORT + "/ask").openConnection();
            c.setConnectTimeout(700);
            c.setReadTimeout((int) Math.max(5000, timeoutMs));
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("x-ccd", secret(app));
            c.setRequestProperty("content-type", "text/plain; charset=utf-8");
            byte[] body = text.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(body.length);
            OutputStream o = c.getOutputStream();
            o.write(body);
            o.close();
            if (c.getResponseCode() != 200) { Log.w(TAG, "ccd HTTP " + c.getResponseCode()); kick(app); return null; }
            return read(c.getInputStream());
        } catch (java.net.SocketTimeoutException e) {
            Log.w(TAG, "ccd ไม่ตอบในเวลา");
            return "{\"is_error\":true,\"result\":\"Claude Code ช้าเกินไป\"}";
        } catch (Throwable t) {
            Log.w(TAG, "ccd ต่อไม่ได้ (" + t + ") → ทางเดิม");
            kick(app);
            return null;
        } finally { if (c != null) c.disconnect(); }
    }

    private static void kick(final Context app) {
        if (SystemClock.elapsedRealtime() - sStartAt < 60000 && sStartAt != 0) return;
        new Thread(new Runnable() { public void run() { ensure(app); } }, "ccd-ensure").start();
    }

    /** ccd รันอยู่ด้วย ver ล่าสุดไหม · ไม่ใช่ = เปิดใหม่ · true = พร้อม (หรือเพิ่งสั่งเปิด) */
    static synchronized boolean ensure(Context app) {
        if (!on(app)) return false;
        String v = ver();
        JSONObject p = ping();
        if (p != null && v.equals(p.optString("ver"))) return true;
        sStartAt = SystemClock.elapsedRealtime();
        try {
            JSONObject env = new JSONObject().put("MAX_THINKING_TOKENS", "0").put("CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC", "1");
            JSONObject conf = new JSONObject().put("port", PORT).put("secret", secret(app)).put("args", args()).put("env", env)
                    .put("timeoutS", ClaudeCode.VOICE_TIMEOUT_S).put("idleMs", VoiceChat.IDLE_EXPIRE_MS).put("maxTurns", 12).put("ver", v);
            String script = "set -e; umask 077; mkdir -p ~/ex2; cd ~/ex2\n"
                    + "cat > ccd.conf\n"     // stdin = conf
                    + "cat > ccd.js <<'CCDEOF'\n" + CcdJs.JS + "CCDEOF\n"
                    + "[ -f ccd.pid ] && kill $(cat ccd.pid) 2>/dev/null || true\n"
                    + "sleep 0.5\n"
                    + "[ -f ccd.log ] && [ $(wc -c < ccd.log) -gt 500000 ] && mv -f ccd.log ccd.log.1 || true\n"
                    + "nohup node ccd.js >> ccd.log 2>&1 < /dev/null &\n"
                    + "echo $! > ccd.pid; echo started $!\n";
            TermuxRun.Result r = TermuxRun.run(app, script, conf.toString(), 20000);
            Log.i(TAG, "ccd start " + v + " → " + (r.ok() ? r.out.trim() : r.toString()));
            return r.ok();
        } catch (Throwable t) { Log.w(TAG, "ccd start", t); return false; }
    }

    static JSONObject ping() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://127.0.0.1:" + PORT + "/ping").openConnection();
            c.setConnectTimeout(500);
            c.setReadTimeout(1500);
            if (c.getResponseCode() != 200) return null;
            return new JSONObject(read(c.getInputStream()));
        } catch (Throwable t) { return null; } finally { if (c != null) c.disconnect(); }
    }

    private static String read(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] x = new byte[8192];
        int n;
        while ((n = in.read(x)) > 0) b.write(x, 0, n);
        in.close();
        return b.toString("UTF-8");
    }
}
