package com.oakhen.ex2dev;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * สั่งงานด้วยเสียง: กดปุ่ม (พวงมาลัย/หน้า OAKHEN) → ฟังภาษาไทยผ่านตัวแปลงเสียงของระบบ (Google app 17.6.59.ve บนจอนี้)
 * → VoiceParse → ทำคำสั่ง (แอร์/โหมดขับ/รีเจน/เพลง/เปิดแอป) · แสดงฟองข้อความบนจอ · log tag EX2Voice
 * SpeechRecognizer ต้องสร้าง/ใช้บนเธรด main · กดซ้ำระหว่างฟัง = ยกเลิก
 */
final class VoiceCmd {
    static final String K_SPEAK = "voicecmd_speak";
    static final String TAG = "EX2Voice";
    static final String K_OFFLINE = "voice_offline";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static SpeechRecognizer sRec;
    private static TextView sBubble;
    private static long sSession;

    private VoiceCmd() {}

    /** เรียกจากเธรดไหนก็ได้ */
    static void toggle(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        MAIN.post(new Runnable() { public void run() { if (sRec != null) cancel(app, "ยกเลิก"); else listen(app); } });
    }

    private static ComponentName service(Context app) {
        try {
            String s = Settings.Secure.getString(app.getContentResolver(), "voice_recognition_service");
            if (s != null && !s.isEmpty()) return ComponentName.unflattenFromString(s);
        } catch (Throwable ignored) {}
        return null;
    }

    // ---- อุ่นแอป Google ไว้: ตอนโปรเซสตัวแปลงเสียงเย็น เปิดไมค์ใช้ 8–12 วิ (อุ่นอยู่ ~0.4 วิ) ----
    private static android.content.ServiceConnection sWarm;
    /**
     * อุ่น RecognitionService (Google) เฉพาะตอนขับ (เกียร์ D/R/N ไม่ใช่ P) — จอด P ปล่อยเพื่อคืนแรม ~490 MB
     * เรียกตอนบูต (ซ้ำได้): เริ่มรอบเช็กเกียร์ทุก 2 วิ (ไม่ถี่กว่า 1 ครั้ง/วิ) · อ่านเกียร์ไม่ได้ = ไม่ผูก (fail-safe)
     */
    private static boolean sWarmWatch;
    static synchronized void keepWarm(final Context ctx) {
        if (sWarmWatch) return;
        sWarmWatch = true;
        final Context app = ctx.getApplicationContext();
        android.os.HandlerThread t = new android.os.HandlerThread("ex2-warm");
        t.start();
        final Handler h = new Handler(t.getLooper());
        h.post(new Runnable() { public void run() {
            boolean drive = false;
            try { Integer g = ReverseWatch.readGear(app); drive = g != null && g > 0 && g != 4; } catch (Throwable ignored) {}
            final boolean want = drive;
            MAIN.post(new Runnable() { public void run() { if (want) warmBind(app); else warmUnbind(app); } });
            h.postDelayed(this, 2000);
        } });
    }

    /** เรียกบน main thread */
    private static void warmUnbind(Context app) {
        if (sWarm == null) return;
        try { app.unbindService(sWarm); } catch (Throwable ignored) {}
        sWarm = null;
        Log.i(TAG, "ปล่อยตัวแปลงเสียง (จอด/เกียร์ไม่ทราบ)");
    }

    /** เรียกบน main thread · ผูก RecognitionService ค้างไว้ (ไม่ฟัง ไม่เปิดไมค์) → ระบบไม่ฆ่าโปรเซส Google */
    private static void warmBind(final Context app) {
        if (sWarm != null) return;
        try {
            ComponentName cn = service(app);
            if (cn == null) {
                java.util.List<android.content.pm.ResolveInfo> l = app.getPackageManager().queryIntentServices(new Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0);
                if (l == null || l.isEmpty()) return;
                cn = new ComponentName(l.get(0).serviceInfo.packageName, l.get(0).serviceInfo.name);
            }
            sWarm = new android.content.ServiceConnection() {
                public void onServiceConnected(ComponentName n, android.os.IBinder b) { Log.i(TAG, "อุ่นตัวแปลงเสียงไว้: " + n.flattenToShortString()); }
                public void onServiceDisconnected(ComponentName n) { Log.w(TAG, "ตัวแปลงเสียงหลุด (ระบบจะผูกใหม่เอง)"); }
                public void onBindingDied(ComponentName n) {
                    try { app.unbindService(this); } catch (Throwable ignored) {}
                    if (sWarm == this) sWarm = null;   // รอบเช็กเกียร์ถัดไปผูกใหม่เอง
                }
            };
            if (!app.bindService(new Intent(android.speech.RecognitionService.SERVICE_INTERFACE).setComponent(cn), sWarm, Context.BIND_AUTO_CREATE)) {
                sWarm = null; Log.w(TAG, "อุ่นตัวแปลงเสียงไม่ได้ (bind false)");
            }
        } catch (Throwable t) { sWarm = null; Log.w(TAG, "warmBind", t); }
    }

    private static void listen(final Context app) {
        if (!SpeechRecognizer.isRecognitionAvailable(app)) {
            show(app, "⚠️ เครื่องนี้ไม่มีตัวแปลงเสียง (ต้องลงแอป Google)", 5000);
            Log.w(TAG, "ไม่มี RecognitionService");
            return;
        }
        final long session = ++sSession;
        ClaudeCode.warm(app);   // ปลุก Termux ระหว่างผู้ใช้พูด
        ComponentName cn = service(app);
        try {
            sRec = cn != null ? SpeechRecognizer.createSpeechRecognizer(app, cn) : SpeechRecognizer.createSpeechRecognizer(app);
        } catch (Throwable t) {
            Log.e(TAG, "create", t);
            show(app, "⚠️ เปิดตัวแปลงเสียงไม่ได้", 4000);
            return;
        }
        sRec.setRecognitionListener(new RecognitionListener() {
            public void onReadyForSpeech(Bundle b) { show(app, "🎤 พูดได้เลย…", 0); Log.i(TAG, "พร้อมฟัง"); }
            public void onBeginningOfSpeech() {}
            public void onRmsChanged(float v) {}
            public void onBufferReceived(byte[] b) {}
            public void onEndOfSpeech() { show(app, "⏳ กำลังแปล…", 0); }
            public void onEvent(int t, Bundle b) {}
            public void onPartialResults(Bundle b) {
                List<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (r != null && !r.isEmpty() && !r.get(0).isEmpty()) show(app, "🎤 " + r.get(0), 0);
            }
            public void onResults(Bundle b) {
                if (session != sSession) return;
                List<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                Log.i(TAG, "ได้ยิน: " + r);
                release();
                handle(app, r);
            }
            public void onError(int e) {
                if (session != sSession) return;
                Log.w(TAG, "error " + e + " " + errName(e));
                release();
                show(app, "⚠️ " + errName(e), 4000);
            }
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "th-TH");
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "th-TH");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, app.getPackageName());
        final boolean offline = Prefs.get(app, K_OFFLINE, false);
        if (offline) i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);   // ใช้ชุดภาษาในเครื่อง (ต้องโหลดภาษาไทยออฟไลน์ไว้ก่อน)
        try {
            sRec.startListening(i);
            show(app, "🎤 กำลังเปิดไมค์…", 0);
            Log.i(TAG, "เริ่มฟัง ผ่าน " + cn + (offline ? " (ออฟไลน์)" : ""));
        } catch (Throwable t) {
            Log.e(TAG, "startListening", t);
            release();
            show(app, "⚠️ เปิดไมค์ไม่ได้", 4000);
            return;
        }
        // กันค้าง: 15 วิแล้วยังไม่จบ → ยกเลิก
        MAIN.postDelayed(new Runnable() { public void run() { if (session == sSession && sRec != null) cancel(app, "หมดเวลา"); } }, 15000);
    }

    private static void cancel(Context app, String why) {
        try { if (sRec != null) sRec.cancel(); } catch (Throwable ignored) {}
        release();
        sSession++;
        show(app, why, 1500);
    }

    private static void release() {
        try { if (sRec != null) sRec.destroy(); } catch (Throwable ignored) {}
        sRec = null;
    }

    static String errName(int e) {
        switch (e) {
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "เน็ตช้า (หมดเวลา)";
            case SpeechRecognizer.ERROR_NETWORK: return "ไม่มีเน็ต";
            case SpeechRecognizer.ERROR_AUDIO: return "ไมค์มีปัญหา";
            case SpeechRecognizer.ERROR_SERVER: return "เซิร์ฟเวอร์แปลงเสียงขัดข้อง";
            case SpeechRecognizer.ERROR_CLIENT: return "ตัวแปลงเสียงขัดข้อง (client)";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "ไม่ได้ยินเสียงพูด";
            case SpeechRecognizer.ERROR_NO_MATCH: return "ฟังไม่ออก ลองใหม่";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "ตัวแปลงเสียงไม่ว่าง";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "ไม่มีสิทธิ์ใช้ไมค์";
            case 12: return "ภาษานี้ยังไม่รองรับ (ออฟไลน์)";
            case 13: return "ยังไม่ได้โหลดภาษาไทยแบบออฟไลน์";
            default: return "ผิดพลาด " + e;
        }
    }

    // ---------- ทำคำสั่ง ----------

    /**
     * เส้นทางของคำสั่ง (ตัดสินที่ VoiceRoute — ใช้ชุดเดียวกับ VoiceAssistant):
     *  คำสั้นที่จับคีย์เวิร์ดได้ตรง ๆ → ทำทันที · ที่เหลือ → Claude Code (สมองหลัก) → ล้ม/ช้าเกิน 25 วิ → ClaudeAgent (ถ้ามี key) → ผลจับคีย์เวิร์ด → "ไม่เข้าใจ"
     * ทุกอย่างรันบนเธรดเบื้องหลัง (ห้ามบล็อก main)
     */
    private static void handle(final Context app, List<String> heard) {
        final String said = heard == null || heard.isEmpty() || heard.get(0) == null ? "" : heard.get(0).trim();
        if (said.isEmpty()) { show(app, "⚠️ ไม่ได้ยินเสียง ลองใหม่", 3000); return; }
        final VoiceParse.Cmd c = VoiceParse.parseAny(heard);
        final boolean claudeReady = ClaudeCode.ready(app), agent = ClaudeAgent.enabled(app);
        final List<VoiceRoute.Route> plan = VoiceRoute.plan(said, c != null, c == null ? null : c.kind, claudeReady, agent, false);
        Log.i(TAG, "route " + plan + " ← “" + said + "”");
        if (plan.get(0) == VoiceRoute.Route.CLAUDE) show(app, "🤖 “" + said + "” Claude Code กำลังทำ…", 0);
        else if (plan.get(0) == VoiceRoute.Route.AGENT) show(app, "🤖 “" + said + "” กำลังคิด…", 0);
        else if (c != null && isNav(c)) show(app, c.kind.equals("charger") ? "🔎 กำลังหาที่ชาร์จใกล้สุด…" : c.kind.equals("nav") ? "🗺️ กำลังนำทาง…" : "🗺️ กำลังวางแผนทริปไป " + c.app + "…", 0);
        new Thread(new Runnable() {
            public void run() {
                long t0 = android.os.SystemClock.elapsedRealtime();
                VoiceRoute.Result res = route(app, said, c, plan);
                String m = res.out.text == null ? "✓" : res.out.text;
                Log.i(TAG, "ตอบ via " + res.route + " tried=" + res.tried + " " + (android.os.SystemClock.elapsedRealtime() - t0) + "ms → " + m);
                Log.i(ClaudeCode.TAG, "voice total " + (android.os.SystemClock.elapsedRealtime() - t0) + "ms route=" + res.route + " tried=" + res.tried);
                show(app, m, res.route == VoiceRoute.Route.LOCAL || res.route == VoiceRoute.Route.KEYWORD ? 4000 : Math.max(4000, Math.min(12000, m.length() * 120L)));
                // พูดตอบด้วย (เสียงเดียวกับผู้ช่วยพวงมาลัย — เลือกได้ในหน้า สั่งด้วยเสียง)
                String sp = VoiceRoute.speakable(m.replace("⚠️", "").replace("✓", "")).trim();
                if (!sp.isEmpty() && Prefs.of(app).getBoolean(K_SPEAK, true)) VoiceAssistant.preview(app, sp);
            }
        }, "ex2-voice-route").start();
    }

    /** รันแผน (เธรดเบื้องหลัง) · เรียกจาก handle และจาก debug broadcast */
    static VoiceRoute.Result route(final Context app, final String said, final VoiceParse.Cmd c, List<VoiceRoute.Route> plan) {
        return VoiceRoute.run(plan, new VoiceRoute.Handler() {
            public VoiceRoute.Out run(VoiceRoute.Route r) {
                switch (r) {
                    case LOCAL: case KEYWORD: {
                        if (c == null) return null;
                        String m = execSync(app, c);
                        Log.i(TAG, "คำสั่ง " + c + " → " + m);
                        if (r == VoiceRoute.Route.LOCAL && (c.kind.equals("app") || c.kind.equals("split")) && m.startsWith("⚠️ ไม่เจอแอป")) return null;   // ชื่อแอปไม่ตรง → ให้สมองคิดต่อ
                        return new VoiceRoute.Out(!m.startsWith("⚠️"), m);
                    }
                    case CLAUDE: {
                        ClaudeCode.Res cc = ClaudeCode.askSync(app, said, VoiceRoute.CLAUDE_TIMEOUT_MS + 3000);
                        if (cc.error != null) { Log.w(TAG, "Claude Code ล้ม → สำรอง: " + cc.error); return null; }
                        return new VoiceRoute.Out(true, cc.text.isEmpty() ? "✓" : cc.text);
                    }
                    case AGENT: {
                        String a = ClaudeAgent.askSync(app, said);
                        if (a == null || a.startsWith("⚠️")) { Log.w(TAG, "ClaudeAgent ล้ม: " + a); return null; }
                        return new VoiceRoute.Out(true, a);
                    }
                    case NONE: return new VoiceRoute.Out(false, "🤷 “" + said + "” — ยังไม่รู้จักคำสั่งนี้");
                    default: return null;
                }
            }
        }, VoiceRoute.CLAUDE_TIMEOUT_MS);
    }

    /** debug: ป้อนข้อความแทนเสียง (VhalProbe --es said "...") · ใช้ทดสอบ pipeline บนเครื่องจำลอง */
    static void said(final Context ctx, final String text) {
        final Context app = ctx.getApplicationContext();
        MAIN.post(new Runnable() { public void run() { handle(app, java.util.Collections.singletonList(text)); } });
    }

    /** ทำคำสั่งบนเธรด VHAL (ยกเว้นงานต่อเน็ต) แล้วรอผล · เรียกจากเธรดเบื้องหลัง */
    private static String execSync(final Context app, final VoiceParse.Cmd c) {
        if (isNav(c)) return exec(app, c);
        final String[] res = new String[1];
        final java.util.concurrent.CountDownLatch l = new java.util.concurrent.CountDownLatch(1);
        Vhal.thread().post(new Runnable() {
            public void run() {
                try { res[0] = exec(app, c); } catch (Throwable t) { Log.w(TAG, "exec", t); } finally { l.countDown(); }
            }
        });
        try { l.await(8, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return res[0] == null ? "⚠️ รถไม่ตอบ" : res[0];
    }

    /** ทำคำสั่งหนึ่งข้อ คืนข้อความผล (✓/⚠️) · เรียกบนเธรด Vhal.thread() — ใช้ร่วมกับ ClaudeAgent */
    static boolean isNav(VoiceParse.Cmd c) { return c.kind.equals("charger") || c.kind.equals("plan") || c.kind.equals("nav"); }

    /** ⚠️ kind charger/plan ต่อเน็ต — ห้ามเรียกบนเธรด VHAL/main (ใช้ isNav แยกก่อน) */
    static String exec(Context app, VoiceParse.Cmd c) {
        if (c.kind.equals("charger")) return NavHelper.toNearestCharger(app);
        if (c.kind.equals("plan")) return TripPlanner.planAndGo(app, c.app);
        if (c.kind.equals("nav")) return navTo(app, c.app);
        if (c.kind.equals("app")) return openApp(app, c.app);
        if (c.kind.equals("split")) return VoiceAssistant.splitApps(app, c.app);
        if (c.kind.equals("split_last")) return VoiceAssistant.splitLast(app);
        if (c.kind.equals("split_end")) return VoiceAssistant.splitEnd(app);
        if (c.kind.equals("media")) {
            int code = c.value == VoiceParse.MEDIA_NEXT ? KeyEvent.KEYCODE_MEDIA_NEXT : c.value == VoiceParse.MEDIA_PREV ? KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    : c.value == VoiceParse.MEDIA_PAUSE ? KeyEvent.KEYCODE_MEDIA_PAUSE : KeyEvent.KEYCODE_MEDIA_PLAY;
            SwcWatch.media(code);
            return "✓ " + (c.value == VoiceParse.MEDIA_NEXT ? "เพลงถัดไป" : c.value == VoiceParse.MEDIA_PREV ? "เพลงก่อนหน้า" : c.value == VoiceParse.MEDIA_PAUSE ? "หยุดเพลง" : "เล่นเพลง");
        }
        if (c.kind.equals("climate")) return ClimateKeeper.voice(app, c);
        if (Vhal.cpm(app) == null) return "⚠️ เชื่อมต่อระบบรถไม่ได้";
        if (c.kind.equals("ac")) return Vhal.setAc(app, c.on) ? "✓ " + (c.on ? "เปิดแอร์" : "ปิดแอร์") : "⚠️ สั่งแอร์ไม่ได้";
        if (c.kind.equals("temp")) {
            float to = c.temp;
            if (c.delta != 0) { Float cur = Vhal.getFloat(app, Vhal.HVAC_TEMP, Vhal.TEMP_AREAS); to = (cur == null ? 24f : cur) + c.delta; }
            to = Math.max(16f, Math.min(32f, Math.round(to * 2f) / 2f));
            return Vhal.setFloat(app, Vhal.HVAC_TEMP, to, Vhal.TEMP_AREAS) ? "✓ แอร์ " + to + "°" : "⚠️ ตั้งอุณหภูมิไม่ได้";
        }
        if (c.kind.equals("fan")) {
            int to = c.value;
            if (c.delta != 0) { Integer cur = Vhal.getInt(app, Vhal.HVAC_FAN, Vhal.HVAC_AREAS); to = (cur == null ? 3 : cur) + c.delta; }
            to = Math.max(1, Math.min(7, to));
            return Vhal.setInt(app, Vhal.HVAC_FAN, to, Vhal.HVAC_AREAS) ? "✓ พัดลม " + to : "⚠️ ปรับพัดลมไม่ได้";
        }
        if (c.kind.equals("drive")) {
            int[] v = {Vhal.DRIVE_ECO, Vhal.DRIVE_COMFORT, Vhal.DRIVE_DYNAMIC};
            String[] n = {"ECO", "COMFORT", "SPORT"};
            return Vhal.setInt(app, Vhal.DRIVE_MODE, v[c.value], Vhal.DRIVE_AREAS) ? "✓ โหมด " + n[c.value] : "⚠️ เปลี่ยนโหมดไม่ได้";
        }
        if (c.kind.equals("regen")) {
            int[] v = {Vhal.REGEN_LOW, Vhal.REGEN_MID, Vhal.REGEN_HIGH};
            String[] n = {"ต่ำ", "กลาง", "สูง"};
            return Vhal.setInt(app, Vhal.REGEN, v[c.value], Vhal.REGEN_AREAS) ? "✓ รีเจน " + n[c.value] : "⚠️ ปรับรีเจนไม่ได้";
        }
        return "⚠️ ไม่รู้จักคำสั่ง " + c.kind;
    }

    /** คำสั่งจากข้อความ (คำสั่ง ex2 ใน Termux / API) · ค่าผิด = IllegalArgumentException */
    static VoiceParse.Cmd cmd(String kind, String value) {
        VoiceParse.Cmd c = new VoiceParse.Cmd();
        String v = value == null ? "" : value.trim().toLowerCase(java.util.Locale.US);
        if (kind.equals("ac")) { c.kind = "ac"; if (v.equals("on") || v.equals("1")) c.on = true; else if (v.equals("off") || v.equals("0")) c.on = false; else throw new IllegalArgumentException("ac on|off"); }
        else if (kind.equals("temp")) { c.kind = "temp"; c.temp = Float.parseFloat(v); if (c.temp < 16 || c.temp > 32) throw new IllegalArgumentException("temp 16-32"); }
        else if (kind.equals("fan")) { c.kind = "fan"; c.value = Integer.parseInt(v); if (c.value < 1 || c.value > 7) throw new IllegalArgumentException("fan 1-7"); }
        else if (kind.equals("mode")) { c.kind = "drive"; c.value = pick(v, "eco", "comfort", "sport"); }
        else if (kind.equals("regen")) { c.kind = "regen"; c.value = pick(v, "low", "medium", "high"); }
        else if (kind.equals("media")) { c.kind = "media"; c.value = new int[]{VoiceParse.MEDIA_NEXT, VoiceParse.MEDIA_PREV, VoiceParse.MEDIA_PLAY, VoiceParse.MEDIA_PAUSE}[pick(v, "next", "previous", "play", "pause")]; }
        else if (kind.equals("charger")) { c.kind = "charger"; }
        else if (kind.equals("plan")) { c.kind = "plan"; c.app = value == null ? "" : value.trim(); if (c.app.length() < 2 || c.app.length() > 120) throw new IllegalArgumentException("plan <ปลายทาง>"); }
        else if (kind.equals("nav")) { c.kind = "nav"; c.app = value == null ? "" : value.trim(); if (c.app.length() < 2 || c.app.length() > 160) throw new IllegalArgumentException("nav <สถานที่|lat,lng>"); }
        else if (kind.equals("split") && v.equals("end")) { c.kind = "split_end"; }   // `ex2 split end` = ปิดแบ่งจอ
        else if (kind.equals("split") && v.equals("last")) { c.kind = "split_last"; }   // `ex2 split last` = แบ่งจอเดิม
        else if (kind.equals("split")) { c.kind = "split"; c.app = value == null ? "" : value.trim(); if (c.app.length() > 160) throw new IllegalArgumentException("split <แอป1>|<แอป2>"); }
        else if (kind.equals("open")) { c.kind = "app"; c.app = value == null ? "" : value.trim(); if (c.app.isEmpty() || c.app.length() > 80) throw new IllegalArgumentException("open <ชื่อแอป>"); }
        else throw new IllegalArgumentException("ไม่รู้จัก " + kind);
        return c;
    }

    private static final java.util.regex.Pattern LATLNG = java.util.regex.Pattern.compile("^\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*,\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*$");

    /** `ex2 nav` · "lat,lng" = พิกัด · อย่างอื่น = ชื่อสถานที่/ที่อยู่ ให้ Google Maps ค้นเอง (ใกล้ตำแหน่งปัจจุบัน) */
    static String navTo(Context app, String where) {
        java.util.regex.Matcher m = LATLNG.matcher(where);
        if (m.matches()) {
            double lat = Double.parseDouble(m.group(1)), lng = Double.parseDouble(m.group(2));
            if (Math.abs(lat) > 90 || Math.abs(lng) > 180) return "⚠️ พิกัดไม่ถูกต้อง";
            return NavHelper.navigate(app, new NavHelper.Place(lat, lng, where)) ? "✓ นำทางไป " + where : "⚠️ เปิด Google Maps ไม่ได้";
        }
        return NavHelper.navigateQuery(app, where) ? "✓ นำทางไป " + where : "⚠️ เปิด Google Maps ไม่ได้";
    }

    private static int pick(String v, String... opts) {
        for (int i = 0; i < opts.length; i++) if (opts[i].equals(v)) return i;
        throw new IllegalArgumentException("ต้องเป็น " + java.util.Arrays.toString(opts));
    }

    /** ชื่อแอปที่เปิดได้ทั้งหมด (ให้ Claude เลือก) */
    static List<String> appLabels(Context app) {
        PackageManager pm = app.getPackageManager();
        List<String> out = new ArrayList<String>();
        for (ResolveInfo ri : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String l = String.valueOf(ri.loadLabel(pm));
            if (!out.contains(l)) out.add(l);
        }
        return out;
    }

    static String openApp(Context app, String spoken) {
        if (VoiceParse.alias(spoken).equals("trip")) return start(app, new Intent(app, TripActivity.class), "บันทึกการเดินทาง");
        PackageManager pm = app.getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ResolveInfo best = null; int bestScore = 0; String bestLabel = null;
        for (ResolveInfo ri : pm.queryIntentActivities(q, 0)) {
            String label = String.valueOf(ri.loadLabel(pm));
            int s = VoiceParse.score(spoken, label, ri.activityInfo.packageName);
            if (s > bestScore) { bestScore = s; best = ri; bestLabel = label; }
        }
        if (best == null) { Log.i(TAG, "ไม่เจอแอป " + spoken); return "⚠️ ไม่เจอแอป “" + spoken + "”"; }
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(best.activityInfo.packageName, best.activityInfo.name);
        return start(app, i, bestLabel);
    }

    private static String start(Context app, Intent i, String label) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            app.startActivity(i);
            Log.i(TAG, "เปิดแอป " + label);
            return "✓ เปิด " + label;
        } catch (Throwable t) {
            Log.w(TAG, "start", t);
            return "⚠️ เปิด " + label + " ไม่ได้";
        }
    }

    // ---------- ฟองข้อความบนจอ ----------

    private static final Runnable HIDE = new Runnable() { public void run() { hideBubble(); } };
    private static Context sBubbleCtx;

    private static Runnable sTap;

    /** ฟองข้อความที่แตะแล้วทำ action (เช่น นำทางไปที่ชาร์จ) แทนการเปิดไมค์ */
    static void showAction(final Context app, final String text, final long ms, final Runnable onTap) {
        MAIN.post(() -> { sTap = onTap; show(app, text, ms); });
    }

    /** ms = 0: ค้างไว้จนมีข้อความใหม่ */
    static void show(final Context app, final String text, final long ms) {
        if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(new Runnable() { public void run() { show(app, text, ms); } }); return; }
        MAIN.removeCallbacks(HIDE);
        if (sBubble == null) {
            // ฟองแบบ island (ตระกูลเดียวกับเกาะ ☰): แคปซูล #101113 ขอบบางสว่าง + ไอคอนไมค์ฟ้า · ตัวหนังสือ #F5F5F7
            // ตำแหน่งคงมุมขวาล่าง (ผู้ใช้ย้ายออกจากกลางบนเมื่อ 8 ธ.ค. เพราะบังแผนที่/ทางเลี้ยว)
            TextView t = OakUi.text(app, "", 22, OakUi.TXT, OakUi.regular());
            t.setIncludeFontPadding(true);
            t.setGravity(android.view.Gravity.CENTER_VERTICAL);
            int p = OakUi.dp(app, 20);
            t.setPadding(OakUi.dp(app, 24), p, OakUi.dp(app, 32), p);
            t.setMinHeight(OakUi.dp(app, OakUi.BTN_H + 8));
            t.setMaxWidth(OakUi.dp(app, 720));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xF2101113);
            bg.setCornerRadius(OakUi.dp(app, 40));   // แคปซูล (บรรทัดเดียว = ครึ่งวงกลมสองข้าง)
            bg.setStroke(Math.max(1, OakUi.dp(app, 1)), OakUi.ISLAND_EDGE);
            t.setBackground(bg);
            OakUi.Ic mic = new OakUi.Ic(OakUi.Ic.MIC, OakUi.ACC_TXT);
            mic.setBounds(0, 0, OakUi.dp(app, 28), OakUi.dp(app, 28));
            t.setCompoundDrawablesRelative(mic, null, null, null);
            t.setCompoundDrawablePadding(OakUi.dp(app, 16));
            t.setOnClickListener(new android.view.View.OnClickListener() { public void onClick(android.view.View v) {
                Runnable r = sTap; sTap = null;
                if (r != null) { hideBubble(); r.run(); } else toggle(app);
            } });
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
            // มุมขวาล่าง เหนือแถบเมนูรถ (ผู้ใช้ขอ 8 ธ.ค. — เดิมกลางบนจอ บังแผนที่/ทางเลี้ยว)
            lp.gravity = Gravity.BOTTOM | Gravity.END;
            lp.x = (int) (24 * app.getResources().getDisplayMetrics().density);
            lp.y = (int) (24 * app.getResources().getDisplayMetrics().density);
            try {
                ((WindowManager) app.getSystemService(Context.WINDOW_SERVICE)).addView(t, lp);
                sBubble = t; sBubbleCtx = app;
                // ยืดออกจากมุมขวาล่างครั้งเดียวตอนเกิด (260ms สปริง แล้วหยุด)
                t.setAlpha(0f); t.setScaleX(0.6f); t.setScaleY(0.85f);
                final TextView tv = t;
                t.post(new Runnable() { public void run() {
                    tv.setPivotX(tv.getWidth()); tv.setPivotY(tv.getHeight());
                    tv.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(1.1f)).start();
                } });
            } catch (Throwable e) { Log.w(TAG, "bubble", e); return; }
        }
        sBubble.setText(text);
        if (ms > 0) MAIN.postDelayed(HIDE, ms);
    }

    private static void hideBubble() {
        if (sBubble == null) return;
        try { ((WindowManager) sBubbleCtx.getSystemService(Context.WINDOW_SERVICE)).removeView(sBubble); } catch (Throwable ignored) {}
        sBubble = null;
    }
}
