package com.oakhen.ex2dev;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * ผู้ช่วยในรถผ่าน Claude API (HTTPS ตรง — แอปคอมไพล์เป็น dex เองไม่มี Gradle จึงไม่ใช้ Java SDK)
 *  - Claude Haiku 5.5 (effort low) รับทุกคำสั่ง · ถ้าเรื่องยาก Haiku เรียกเครื่องมือ ask_opus → ส่งให้ Claude Opus 5.5 ตอบแทน
 *  - Claude สั่งได้เฉพาะเครื่องมือในรายการนี้ ค่าถูกบีบช่วงซ้ำในโค้ดเรา (VoiceCmd.exec) · ไม่มี shell / ไม่มีคำสั่งขับเคลื่อน
 *  - API key เก็บใน Prefs ของแอป (uid system อ่านได้คนเดียว) ใส่ผ่านหน้าเว็บที่จับคู่ PIN แล้ว — ไม่อยู่ใน APK/repo
 *  - log tag EX2Claude: ข้อความที่ได้ยิน, เครื่องมือที่เรียก, token ที่ใช้ (สะสมรายเดือนใน Prefs ให้หน้าเว็บแสดง)
 */
final class ClaudeAgent {
    static final String TAG = "EX2Claude";
    static final String K_KEY = "claude_api_key", K_USAGE = "claude_usage";
    static final String FAST = "claude-haiku-5-5", SMART = "claude-opus-5-5";
    static final String API = "https://api.anthropic.com/v1/messages", VERSION = "2026-10-21";
    private static final int MAX_STEPS = 6;
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();

    private ClaudeAgent() {}

    static boolean enabled(Context c) { String k = key(c); return k != null && k.startsWith("sk-ant-"); }
    static String key(Context c) { return Prefs.of(c).getString(K_KEY, null); }

    static void setKey(Context c, String k) {
        SharedPreferences.Editor e = Prefs.of(c).edit();
        if (k == null || k.trim().isEmpty()) e.remove(K_KEY); else e.putString(K_KEY, k.trim());
        e.apply();
    }

    /** "…abcd" ให้หน้าเว็บแสดงว่าใส่ key ไหนไว้ (ไม่ส่ง key เต็มออกไปไหน) */
    static String keyHint(Context c) { String k = key(c); return k == null || k.length() < 8 ? null : "…" + k.substring(k.length() - 4); }

    // ---------- เครื่องมือ ----------

    private static JSONObject tool(String name, String desc, JSONObject props, String... required) throws Exception {
        JSONObject schema = new JSONObject().put("type", "object").put("properties", props).put("additionalProperties", false)
                .put("required", new JSONArray(java.util.Arrays.asList(required)));
        return new JSONObject().put("name", name).put("description", desc).put("input_schema", schema).put("strict", true);
    }

    private static JSONObject prop(String type, String desc) throws Exception { return new JSONObject().put("type", type).put("description", desc); }

    private static JSONObject enumProp(String desc, String... vals) throws Exception {
        return new JSONObject().put("type", "string").put("description", desc).put("enum", new JSONArray(java.util.Arrays.asList(vals)));
    }

    private static JSONArray tools(boolean withEscalate) throws Exception {
        JSONArray t = new JSONArray();
        t.put(tool("get_car_status", "อ่านสถานะรถตอนนี้: ความเร็ว km/h, เกียร์ (1=N 2=R 4=P 8=D), แบต %, ระยะวิ่งได้ km, ไมล์รวม, แอร์เปิดไหม, อุณหภูมิแอร์ที่ตั้ง, ระดับพัดลม", new JSONObject()));
        t.put(tool("get_trips", "สรุปการเดินทาง: ระยะ/พลังงาน kWh/ค่าไฟ ของเดือนนี้ และ 10 ทริปล่าสุด", new JSONObject()));
        t.put(tool("get_energy", "สรุปพลังงาน: อัตราสิ้นเปลืองจริงล่าสุด Wh/km, ระยะวิ่งได้ที่คาดจากการขับจริงเทียบกับที่รถบอก (พร้อมความมั่นใจ), แอร์กินไฟกี่ %, Wh/km ของการขับล่าสุด", new JSONObject()));
        t.put(tool("set_ac", "เปิดหรือปิดแอร์ (คอมเพรสเซอร์ A/C)", new JSONObject().put("on", prop("boolean", "true = เปิด, false = ปิด")), "on"));
        t.put(tool("set_temperature", "ตั้งอุณหภูมิแอร์ 16–32 °C (ทีละ 0.5)", new JSONObject().put("celsius", prop("number", "องศาเซลเซียส 16–32")), "celsius"));
        t.put(tool("set_fan", "ตั้งระดับพัดลมแอร์ 1–7", new JSONObject().put("level", prop("integer", "1 (เบาสุด) ถึง 7 (แรงสุด)")), "level"));
        t.put(tool("set_drive_mode", "ตั้งโหมดขับ", new JSONObject().put("mode", enumProp("eco ประหยัด, comfort ปกติ, sport แรง", "eco", "comfort", "sport")), "mode"));
        t.put(tool("set_regen", "ตั้งระดับรีเจน (ชาร์จคืนตอนถอนคันเร่ง)", new JSONObject().put("level", enumProp("low/medium/high", "low", "medium", "high")), "level"));
        t.put(tool("media", "ควบคุมเพลงที่เล่นอยู่", new JSONObject().put("action", enumProp("next/previous/play/pause", "next", "previous", "play", "pause")), "action"));
        t.put(tool("navigate_to_charger", "นำทาง (Google Maps) ไปสถานีชาร์จรถไฟฟ้าที่ใกล้ที่สุดจากตำแหน่งรถตอนนี้", new JSONObject()));
        t.put(tool("plan_trip", "วางแผนเดินทางไปปลายทางพร้อมจุดแวะชาร์จตามแบตที่เหลือจริง แล้วเปิด Google Maps นำทาง คืนสรุประยะ/เวลา/จุดชาร์จ",
                new JSONObject().put("destination", prop("string", "ชื่อสถานที่ปลายทาง เช่น เชียงใหม่, สยามพารากอน")), "destination"));
        t.put(tool("list_apps", "รายชื่อแอปที่ติดตั้งบนจอรถ (ใช้ก่อน open_app ถ้าไม่แน่ใจชื่อ)", new JSONObject()));
        t.put(tool("open_app", "เปิดแอปบนจอรถตามชื่อ (ใช้ชื่อจาก list_apps ได้ตรงที่สุด)", new JSONObject().put("name", prop("string", "ชื่อแอป เช่น YouTube, Maps, SmartTube")), "name"));
        if (withEscalate) t.put(tool("ask_opus", "ส่งต่อให้โมเดลที่ฉลาดกว่า เมื่อคำขอต้องคิดหลายขั้น/วางแผน/อธิบายยาว/คำนวณเยอะ (เช่น วางแผนเดินทางไกลกับแบตที่เหลือ) — ไม่ต้องใช้กับคำสั่งรถธรรมดา",
                new JSONObject().put("reason", prop("string", "เหตุผลสั้น ๆ")), "reason"));
        // cache prefix (tools + system คงที่) — คำสั่งถัดไปถูกลงและตอบไวขึ้น
        t.getJSONObject(t.length() - 1).put("cache_control", new JSONObject().put("type", "ephemeral"));
        return t;
    }

    private static final String SYSTEM =
            "คุณคือผู้ช่วยในรถยนต์ไฟฟ้า Geely EX2 (แบต 39.4 kWh) ของคนไทย ผู้ใช้พูดสั่งผ่านไมค์ระหว่างขับรถ ข้อความที่ได้มาจากระบบแปลงเสียง อาจสะกดเพี้ยนบ้าง ให้ตีความตามบริบทรถ\n"
            + "- ใช้เครื่องมือเพื่อสั่งรถหรืออ่านค่าจริงเสมอ ห้ามเดาตัวเลขเอง ถ้าคำขอมีหลายอย่างให้เรียกเครื่องมือให้ครบ\n"
            + "- คำตอบสุดท้ายจะแสดงเป็นฟองข้อความบนจอระหว่างขับ: ตอบภาษาไทยสั้นมาก 1–2 ประโยค ไม่ใช้ markdown ไม่ใช้รายการ\n"
            + "- ถ้าคำขอไม่เกี่ยวกับสิ่งที่เครื่องมือทำได้ ให้บอกสั้น ๆ ว่าทำอะไรได้บ้าง\n"
            + "- ช่วงค่าที่สั่งได้: อุณหภูมิ 16–32 °C, พัดลม 1–7";

    // ---------- เรียกใช้ ----------

    /** เรียกจากเธรดไหนก็ได้ · ผลแสดงผ่าน VoiceCmd.show */
    static void ask(final Context ctx, final String said) {
        final Context app = ctx.getApplicationContext();
        POOL.execute(new Runnable() {
            public void run() {
                String out;
                try { out = answer(app, said); }
                catch (Throwable t) { Log.w(TAG, "ask", t); out = "⚠️ " + friendly(t); }
                VoiceCmd.show(app, out, Math.max(4000, Math.min(12000, out.length() * 120L)));
            }
        });
    }

    /** รันบนเธรดผู้เรียก (หน้าเว็บ /api/ask) — คืนคำตอบ */
    static String askSync(Context app, String said) {
        try { return answer(app.getApplicationContext(), said); }
        catch (Throwable t) { Log.w(TAG, "askSync", t); return "⚠️ " + friendly(t); }
    }

    private static String answer(Context app, String said) throws Exception {
        Log.i(TAG, "ได้ยิน: " + said);
        String r = loop(app, FAST, said, true);
        if (r.startsWith(ESCALATE)) {
            VoiceCmd.show(app, "🧠 กำลังคิดให้ละเอียด…", 0);
            Log.i(TAG, "ส่งต่อ Opus: " + r.substring(ESCALATE.length()));
            r = loop(app, SMART, said, false);
        }
        return r;
    }

    private static final String ESCALATE = "\u0000ESCALATE:";

    /** tool-use loop: คืนข้อความคำตอบสุดท้าย หรือ ESCALATE+เหตุผล */
    private static String loop(Context app, String model, String said, boolean canEscalate) throws Exception {
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "user").put("content", said));
        JSONArray tools = tools(canEscalate);
        StringBuilder done = new StringBuilder();   // ผลจากเครื่องมือ (ใช้ตอบแทนถ้าโมเดลไม่ตอบข้อความ)
        for (int step = 0; step < MAX_STEPS; step++) {
            JSONObject req = new JSONObject()
                    .put("model", model)
                    .put("max_tokens", model.equals(SMART) ? 8000 : 2048)
                    .put("system", new JSONArray().put(new JSONObject().put("type", "text").put("text", SYSTEM)
                            .put("cache_control", new JSONObject().put("type", "ephemeral"))))
                    .put("tools", tools)
                    .put("thinking", new JSONObject().put("type", "adaptive"))
                    .put("output_config", new JSONObject().put("effort", "low"))
                    .put("messages", messages);
            if (model.equals(SMART)) req.put("fallbacks", "default");   // ถ้าโดนตัวกรองปฏิเสธ ให้เซิร์ฟเวอร์ลองโมเดลสำรองเอง
            JSONObject res = post(app, req, model.equals(SMART));
            usage(app, model, res.optJSONObject("usage"));
            String stop = res.optString("stop_reason");
            JSONArray content = res.optJSONArray("content");
            if (content == null) content = new JSONArray();
            if ("refusal".equals(stop)) return "⚠️ คำขอนี้ทำให้ไม่ได้";
            // ส่ง content กลับครบทุกบล็อก (รวม thinking) ตามลำดับเดิม
            messages.put(new JSONObject().put("role", "assistant").put("content", content));
            if (!"tool_use".equals(stop)) {
                String text = text(content);
                if (!text.isEmpty()) return text;
                return done.length() > 0 ? done.toString().trim() : "✓";
            }
            JSONArray results = new JSONArray();
            for (int i = 0; i < content.length(); i++) {
                JSONObject b = content.getJSONObject(i);
                if (!"tool_use".equals(b.optString("type"))) continue;
                String name = b.getString("name");
                JSONObject in = b.optJSONObject("input");
                if (in == null) in = new JSONObject();
                if (name.equals("ask_opus") && canEscalate) return ESCALATE + in.optString("reason");
                String out;
                boolean err = false;
                try { out = runTool(app, name, in); }
                catch (Throwable t) { out = "error: " + t.getMessage(); err = true; }
                if (out.startsWith("⚠️")) err = true;
                if (out.startsWith("✓")) done.append(out).append(' ');
                VoiceCmd.show(app, "🤖 " + (out.length() > 60 ? name : out), 0);
                Log.i(TAG, "เครื่องมือ " + name + " " + in + " → " + (out.length() > 300 ? out.substring(0, 300) + "…" : out));
                JSONObject r = new JSONObject().put("type", "tool_result").put("tool_use_id", b.getString("id")).put("content", out);
                if (err) r.put("is_error", true);
                results.put(r);
            }
            messages.put(new JSONObject().put("role", "user").put("content", results));   // ผลทุกเครื่องมือในข้อความเดียว
        }
        return done.length() > 0 ? done.toString().trim() : "⚠️ ใช้เวลาหลายขั้นเกินไป ลองพูดใหม่ให้สั้นลง";
    }

    private static String text(JSONArray content) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            JSONObject b = content.optJSONObject(i);
            if (b != null && "text".equals(b.optString("type"))) sb.append(b.optString("text"));
        }
        return sb.toString().trim();
    }

    // ---------- ทำเครื่องมือ ----------

    private interface Job { String run(); }

    /** VHAL ต้องเรียกบนเธรดของมัน → รอผล */
    private static String onVhal(final Job j) {
        final String[] r = new String[1];
        final CountDownLatch l = new CountDownLatch(1);
        Vhal.thread().post(new Runnable() { public void run() { try { r[0] = j.run(); } catch (Throwable t) { r[0] = "⚠️ " + t; } finally { l.countDown(); } } });
        try { l.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return r[0] == null ? "⚠️ รถไม่ตอบ (หมดเวลา)" : r[0];
    }

    private static String runTool(final Context app, String name, JSONObject in) throws Exception {
        if (name.equals("get_car_status")) return WebDash.liveJson(app);
        if (name.equals("get_trips")) return tripSummary(app);
        if (name.equals("get_energy")) return EnergyApi.agentJson(app);
        if (name.equals("list_apps")) return new JSONArray(VoiceCmd.appLabels(app)).toString();
        if (name.equals("navigate_to_charger")) return NavHelper.toNearestCharger(app);
        if (name.equals("plan_trip")) return TripPlanner.planAndGo(app, in.getString("destination"));
        final VoiceParse.Cmd c = new VoiceParse.Cmd();
        if (name.equals("set_ac")) { c.kind = "ac"; c.on = in.getBoolean("on"); }
        else if (name.equals("set_temperature")) { c.kind = "temp"; c.temp = (float) in.getDouble("celsius"); }
        else if (name.equals("set_fan")) { c.kind = "fan"; c.value = in.getInt("level"); }
        else if (name.equals("set_drive_mode")) { c.kind = "drive"; c.value = indexOf(in.getString("mode"), "eco", "comfort", "sport"); }
        else if (name.equals("set_regen")) { c.kind = "regen"; c.value = indexOf(in.getString("level"), "low", "medium", "high"); }
        else if (name.equals("media")) {
            c.kind = "media";
            c.value = new int[]{VoiceParse.MEDIA_NEXT, VoiceParse.MEDIA_PREV, VoiceParse.MEDIA_PLAY, VoiceParse.MEDIA_PAUSE}[indexOf(in.getString("action"), "next", "previous", "play", "pause")];
        } else if (name.equals("open_app")) { c.kind = "app"; c.app = in.getString("name"); }
        else return "⚠️ ไม่มีเครื่องมือ " + name;
        return onVhal(new Job() { public String run() { return VoiceCmd.exec(app, c); } });
    }

    private static int indexOf(String v, String... opts) {
        for (int i = 0; i < opts.length; i++) if (opts[i].equals(v)) return i;
        throw new IllegalArgumentException("ค่าไม่ถูกต้อง: " + v);
    }

    static String tripSummary(Context app) throws Exception {
        JSONObject all = new JSONObject(WebDash.tripsJson(app));
        JSONArray trips = all.getJSONArray("trips");
        Calendar m0 = Calendar.getInstance();
        m0.set(Calendar.DAY_OF_MONTH, 1); m0.set(Calendar.HOUR_OF_DAY, 0); m0.set(Calendar.MINUTE, 0); m0.set(Calendar.SECOND, 0);
        double km = 0, kwh = 0, cost = 0; int n = 0;
        JSONArray last = new JSONArray();
        for (int i = 0; i < trips.length(); i++) {
            JSONObject t = trips.getJSONObject(i);
            if (t.getLong("start") >= m0.getTimeInMillis()) { km += t.getDouble("km"); kwh += t.getDouble("kwh"); cost += t.getDouble("cost"); n++; }
        }
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("d/M HH:mm", Locale.US);
        for (int i = Math.max(0, trips.length() - 10); i < trips.length(); i++) {
            JSONObject t = trips.getJSONObject(i);
            last.put(new JSONObject().put("when", f.format(new java.util.Date(t.getLong("start"))))
                    .put("km", Math.round(t.getDouble("km") * 10) / 10.0).put("kwh", Math.round(t.getDouble("kwh") * 10) / 10.0)
                    .put("baht", Math.round(t.getDouble("cost"))));
        }
        return new JSONObject().put("this_month", new JSONObject().put("trips", n).put("km", Math.round(km)).put("kwh", Math.round(kwh * 10) / 10.0)
                        .put("baht", Math.round(cost)))
                .put("price_per_kwh", all.optDouble("price")).put("last_trips", last).toString();
    }

    // ---------- HTTP ----------

    private static JSONObject post(Context app, JSONObject body, boolean smart) throws Exception {
        String key = key(app);
        if (key == null) throw new IllegalStateException("ยังไม่ได้ใส่ API key");
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
            try {
                c.setConnectTimeout(8000);
                c.setReadTimeout(smart ? 60000 : 25000);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("content-type", "application/json");
                c.setRequestProperty("x-api-key", key);
                c.setRequestProperty("anthropic-version", VERSION);
                if (smart) c.setRequestProperty("anthropic-beta", "server-side-fallback-2026-07-01");
                byte[] b = body.toString().getBytes("UTF-8");
                c.setFixedLengthStreamingMode(b.length);
                OutputStream o = c.getOutputStream(); o.write(b); o.close();
                int code = c.getResponseCode();
                String resp = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
                if (code == 200) return new JSONObject(resp);
                String msg = resp;
                try { msg = new JSONObject(resp).getJSONObject("error").optString("message", resp); } catch (Throwable ignored) {}
                Log.w(TAG, "HTTP " + code + ": " + msg);
                if (code == 401 || code == 403) throw new ApiError(code, "API key ใช้ไม่ได้");
                if (code == 400) throw new ApiError(code, "คำขอผิดรูปแบบ (" + msg + ")");
                boolean retry = (code == 408 || code == 409 || code == 429 || code >= 500) && !"false".equals(c.getHeaderField("x-should-retry"));
                last = new ApiError(code, code == 429 ? "ใช้งานถี่เกินไป รอสักครู่" : code == 529 ? "Claude ไม่ว่าง ลองใหม่" : "เซิร์ฟเวอร์ขัดข้อง " + code);
                if (!retry) throw last;
            } catch (ApiError e) {
                throw e;
            } catch (Exception e) {
                last = e;
            } finally {
                c.disconnect();
            }
            Thread.sleep(800);
        }
        throw last;
    }

    static final class ApiError extends Exception { final int code; ApiError(int code, String m) { super(m); this.code = code; } }

    private static String friendly(Throwable t) {
        if (t instanceof ApiError || t instanceof IllegalStateException) return t.getMessage();
        if (t instanceof java.net.UnknownHostException || t instanceof java.net.ConnectException) return "ไม่มีเน็ต — ต่อ Claude ไม่ได้";
        if (t instanceof java.net.SocketTimeoutException) return "Claude ตอบช้าเกินไป ลองใหม่";
        return "Claude ผิดพลาด: " + t.getClass().getSimpleName();
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }

    // ---------- สถิติการใช้ (รายเดือน) ----------

    /** Prefs claude_usage = JSON {"2026-11": {"claude-haiku-5-5": {"in":..,"out":..,"calls":..}, ...}} */
    private static synchronized void usage(Context app, String model, JSONObject u) {
        if (u == null) return;
        try {
            long in = u.optLong("input_tokens") + u.optLong("cache_creation_input_tokens") + u.optLong("cache_read_input_tokens");
            long out = u.optLong("output_tokens");
            String month = new java.text.SimpleDateFormat("yyyy-MM", Locale.US).format(new java.util.Date());
            JSONObject all = new JSONObject(Prefs.of(app).getString(K_USAGE, "{}"));
            JSONObject m = all.optJSONObject(month); if (m == null) { m = new JSONObject(); all.put(month, m); }
            JSONObject x = m.optJSONObject(model); if (x == null) { x = new JSONObject(); m.put(model, x); }
            x.put("in", x.optLong("in") + in).put("out", x.optLong("out") + out).put("calls", x.optLong("calls") + 1)
                    .put("cache_read", x.optLong("cache_read") + u.optLong("cache_read_input_tokens"));
            Prefs.of(app).edit().putString(K_USAGE, all.toString()).apply();
            Log.i(TAG, model + " in=" + in + " (cache " + u.optLong("cache_read_input_tokens") + ") out=" + out);
        } catch (Throwable t) { Log.w(TAG, "usage", t); }
    }

    /** ค่าใช้จ่ายโดยประมาณเดือนนี้ (USD) ตามราคาต่อ 1M token: Haiku 5.5 $0.10/$0.50, Opus 5.5 $4/$20 · ไม่หักส่วนลด cache */
    static JSONObject usageThisMonth(Context app) {
        try {
            String month = new java.text.SimpleDateFormat("yyyy-MM", Locale.US).format(new java.util.Date());
            JSONObject m = new JSONObject(Prefs.of(app).getString(K_USAGE, "{}")).optJSONObject(month);
            if (m == null) m = new JSONObject();
            double usd = 0;
            for (java.util.Iterator<String> it = m.keys(); it.hasNext(); ) {
                String k = it.next(); JSONObject x = m.getJSONObject(k);
                double pin = k.equals(SMART) ? 4.0 : 0.10, pout = k.equals(SMART) ? 20.0 : 0.50;
                usd += x.optLong("in") / 1e6 * pin + x.optLong("out") / 1e6 * pout;
            }
            return new JSONObject().put("month", month).put("models", m).put("usd_estimate", Math.round(usd * 1000) / 1000.0);
        } catch (Throwable t) { return new JSONObject(); }
    }
}
