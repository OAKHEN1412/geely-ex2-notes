package com.oakhen.ex2dev;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * ทดสอบการตัดสินใจเส้นทางคำสั่งเสียง (VoiceRoute) + การเลือกตู้ชาร์จ (EvPick) บนคอม — ไม่มี Android
 *   bash devkit/test/run_voice_route_test.sh
 * ใช้ตัวจับคีย์เวิร์ดจริง (VoiceParse ของปุ่มบนจอ / VoiceIntent ของผู้ช่วยพวงมาลัย) + handler ปลอมแทน Claude Code/Agent/LLM
 */
public class VoiceRouteTest {
    static int fail, n;

    static void check(boolean ok, String what) {
        n++;
        if (!ok) fail++;
        System.out.println((ok ? "ok   " : "FAIL ") + what);
    }

    static void eq(Object got, Object want, String what) {
        check(String.valueOf(got).equals(String.valueOf(want)), what + "  →  " + got + (String.valueOf(got).equals(String.valueOf(want)) ? "" : "   (ต้องได้ " + want + ")"));
    }

    /** เส้นทางแรก/ทั้งแผนสำหรับ VoiceCmd (VoiceParse) */
    static List<VoiceRoute.Route> planCmd(String said, boolean cc, boolean agent) {
        VoiceParse.Cmd c = VoiceParse.parse(said);
        return VoiceRoute.plan(said, c != null, c == null ? null : c.kind, cc, agent, false);
    }

    /** สำหรับ VoiceAssistant (VoiceIntent) */
    static List<VoiceRoute.Route> planVa(String said, boolean cc, boolean agent, boolean llm) {
        VoiceIntent v = VoiceIntent.parse(said);
        return VoiceRoute.plan(said, v.kind != VoiceIntent.Kind.UNKNOWN, v.kind.name(), cc, agent, llm);
    }

    /** handler ปลอม: ผลต่อขั้นตั้งได้ · ล็อกลำดับที่ถูกเรียก */
    static final class Fake implements VoiceRoute.Handler {
        final java.util.Map<VoiceRoute.Route, Object> beh = new java.util.HashMap<VoiceRoute.Route, Object>();
        final List<VoiceRoute.Route> calls = new ArrayList<VoiceRoute.Route>();
        Fake on(VoiceRoute.Route r, Object b) { beh.put(r, b); return this; }
        public VoiceRoute.Out run(VoiceRoute.Route r) throws Exception {
            calls.add(r);
            Object b = beh.get(r);
            if (b == null) return null;
            if (b instanceof Exception) throw (Exception) b;
            if (b instanceof Long) { Thread.sleep((Long) b); return new VoiceRoute.Out(true, "ช้า"); }
            return new VoiceRoute.Out(true, String.valueOf(b));
        }
    }

    public static void main(String[] a) throws Exception {
        System.out.println("--- เส้นทาง: คำสั้นตรง ๆ = ทำทันที (VoiceParse) ---");
        eq(planCmd("เปิดแอร์", true, true).get(0), "LOCAL", "เปิดแอร์");
        eq(planCmd("แอร์ 24", true, false).get(0), "LOCAL", "แอร์ 24");
        eq(planCmd("แอร์ 24", true, false), "[LOCAL, CLAUDE, NONE]", "แผนเต็มของคำสั้น (LOCAL ล้ม → สมอง ไม่ซ้ำ KEYWORD)");
        eq(planCmd("ปิดแอร์", false, false), "[LOCAL, NONE]", "ปิดแอร์ ไม่มี Claude/agent");
        eq(planCmd("พัดลม 3", true, false).get(0), "LOCAL", "พัดลม 3");
        eq(planCmd("เพลงถัดไป", true, false).get(0), "LOCAL", "เพลงถัดไป");
        eq(planCmd("เปิดยูทูป", true, false).get(0), "LOCAL", "เปิดยูทูป (แอป)");
        eq(planCmd("ที่ชาร์จใกล้สุด", true, false).get(0), "LOCAL", "ที่ชาร์จใกล้สุด");
        eq(planCmd("โหมดอีโค", true, false).get(0), "LOCAL", "โหมดอีโค");

        System.out.println("--- เส้นทาง: คลุมเครือ/ยาว = Claude Code ก่อน ---");
        eq(planCmd("ร้อนจัง", true, false), "[CLAUDE, KEYWORD, NONE]", "ร้อนจัง (บ่น ไม่ใช่คำสั่งตรง)");
        eq(planCmd("หนาวจัง", true, false).get(0), "CLAUDE", "หนาวจัง");
        eq(planCmd("หาที่ชาร์จว่างแถวนี้", true, false), "[CLAUDE, KEYWORD, NONE]", "หาที่ชาร์จว่างแถวนี้ (ต้องดูว่าง ไม่ใช่ใกล้สุดเฉย ๆ)");
        eq(planCmd("หาที่ชาร์จ dc", true, false).get(0), "CLAUDE", "หาที่ชาร์จ dc");
        eq(planCmd("เปิดเพลงสบายๆ", true, false), "[CLAUDE, KEYWORD, NONE]", "เปิดเพลงสบายๆ");
        eq(planCmd("แบตจะพอไปหัวหินไหม", true, false), "[CLAUDE, NONE]", "แบตจะพอไปหัวหินไหม (จับคีย์เวิร์ดไม่ได้)");
        eq(planCmd("ช่วยเปิดแอร์ให้หน่อยได้ไหมครับ", true, false), "[CLAUDE, KEYWORD, NONE]", "ประโยคยาวที่มีคำสั่งอยู่ข้างใน");
        eq(planCmd("วางแผนทริปไปเชียงใหม่พรุ่งนี้เช้า", true, false).get(0), "CLAUDE", "แผนทริปยาว");
        eq(planCmd("ร้อนจัง 24 องศา", true, false).get(0), "LOCAL", "ร้อนจัง 24 องศา (มีเลข = สั่งตรง ๆ)");

        System.out.println("--- ลำดับสำรอง ---");
        eq(planCmd("ร้อนจัง", false, true), "[AGENT, KEYWORD, NONE]", "Claude Code ไม่พร้อม + มี agent");
        eq(planCmd("ร้อนจัง", false, false), "[KEYWORD, NONE]", "ไม่มีอะไรเลย → keyword");
        eq(planCmd("แบตจะพอไปหัวหินไหม", false, false), "[NONE]", "ไม่มีอะไรเลย + จับคำไม่ได้ → NONE");
        eq(planVa("แบตจะพอไปหัวหินไหม", true, false, true), "[CLAUDE, LLM, NONE]", "ผู้ช่วยพวงมาลัย: ไม่มี agent → LLM (deepseek)");
        eq(planVa("แบตจะพอไปหัวหินไหม", true, true, true), "[CLAUDE, AGENT, NONE]", "มี agent → agent แทน LLM");
        eq(planVa("เปิดแอร์", true, false, true), "[LOCAL, CLAUDE, LLM, NONE]", "ผู้ช่วยพวงมาลัย: คำสั้น");

        System.out.println("--- เส้นทาง: VoiceIntent (ผู้ช่วยพวงมาลัย) ---");
        eq(planVa("เปิดแอร์", true, false, false).get(0), "LOCAL", "VA เปิดแอร์");
        eq(planVa("ปิด", true, false, false).get(0), "LOCAL", "VA ปิด (ยกเลิก)");
        eq(planVa("เพลงถัดไป", true, false, false).get(0), "LOCAL", "VA เพลงถัดไป");
        eq(planVa("เปิดเพลงสบายๆ", true, false, false).get(0), "CLAUDE", "VA เปิดเพลงสบายๆ (ค้นเพลง → Claude)");
        eq(planVa("เปิดยูทูป", true, false, false).get(0), "LOCAL", "VA เปิดยูทูป");
        eq(planVa("ร้อนจังเลยแอร์ไม่เย็นเลย", true, false, false).get(0), "CLAUDE", "VA ประโยคบ่นยาว");
        eq(planVa("แบ่งจอยูทูปกับแผนที่", true, false, false).get(0), "LOCAL", "VA แบ่งจอ (ยาวเกิน 16 ก็ได้) → LOCAL ก่อน (10 ธ.ค.)");
        check(planVa("แบ่งจอยูทูปกับแผนที่", true, false, false).contains(VoiceRoute.Route.CLAUDE), "VA แบ่งจอ: ไม่เจอแอป → Claude สำรอง");

        for (String p : new String[]{"แบ่งจอเดิม", "กลับไปแบ่งจอ", "แบ่งจอเหมือนเดิม"}) {
            eq(planVa(p, true, false, false).get(0), "LOCAL", "VA " + p + " → LOCAL ก่อน Claude");
            eq(planCmd(p, true, false).get(0), "LOCAL", "VoiceCmd " + p + " → LOCAL ก่อน Claude");
            eq(planCmd(p, false, false), "[LOCAL, NONE]", "VoiceCmd " + p + " ไม่มี Claude");
        }
        check(VoiceRoute.isFast("แบ่งจอเดิมที่เคยแบ่งไว้ก่อนหน้านี้ตอนขับมา", true, "split_last"), "split_last fast ไม่จำกัดความยาว");
        check(VoiceRoute.isFast("แบ่งจอเดิม", true, "SPLIT_LAST"), "SPLIT_LAST (ชื่อ Kind) fast");
        check(VoiceRoute.isFast("ปิดแบ่งจอ", true, "split_end") && VoiceRoute.isFast("ปิดแบ่งจอ", true, "SPLIT_END"), "split_end fast");
        eq(planVa("ปิดแบ่งจอ", true, false, false).get(0), "LOCAL", "VA ปิดแบ่งจอ → LOCAL");
        eq(planVa("แบ่งจอยูทูปกับแผนที่", true, false, false).get(0), "LOCAL", "VA แบ่งจอ ยังเป็น LOCAL (ไม่ถูกแบ่งจอเดิมแย่ง)");

        System.out.println("--- ตัวขยายคำ / ขอบเขต 16 ตัวอักษร ---");
        check(VoiceRoute.isFast("เปิดแอร์", true, "ac"), "isFast เปิดแอร์");
        check(VoiceRoute.isFast("เปิด YouTube และแบ่งหน้าจอเปิด Map", true, "split"), "แบ่งจอยาวก็ fast");
        check(VoiceRoute.isFast("เปิด YouTube และแบ่งหน้าจอเปิด Map", true, "SPLIT"), "แบ่งจอ (ชื่อ Kind) fast");
        check(!VoiceRoute.isFast("เปิดแอร์", false, null), "ไม่ match = ไม่ fast");
        check(VoiceRoute.isFast("เปิด แอร์", true, "ac"), "เว้นวรรคไม่นับ");
        check(!VoiceRoute.isFast("เปิดแอร์ให้หน่อยครับผมร้อนมาก", true, "ac"), "ยาวเกิน 16");
        check(VoiceRoute.isFast("1234567890123456", true, "ac") && !VoiceRoute.isFast("12345678901234567", true, "ac"), "ขอบ 16/17");

        System.out.println("--- run: Claude สำเร็จ ---");
        Fake f = new Fake().on(VoiceRoute.Route.CLAUDE, "เปิดแอร์แล้วค่ะ").on(VoiceRoute.Route.AGENT, "agent").on(VoiceRoute.Route.KEYWORD, "kw");
        VoiceRoute.Result r = VoiceRoute.run(planCmd("ร้อนจัง", true, true), f, 1000);
        eq(r.route, "CLAUDE", "route"); eq(r.out.text, "เปิดแอร์แล้วค่ะ", "text"); eq(f.calls, "[CLAUDE]", "เรียกเฉพาะ Claude");

        System.out.println("--- run: Claude ล้ม (null) → agent ---");
        f = new Fake().on(VoiceRoute.Route.AGENT, "agent ตอบ").on(VoiceRoute.Route.KEYWORD, "kw");
        r = VoiceRoute.run(planCmd("ร้อนจัง", true, true), f, 1000);
        eq(r.route, "AGENT", "route"); eq(r.tried, "[CLAUDE, AGENT]", "tried");

        System.out.println("--- run: Claude โยน exception → ผู้ช่วยพวงมาลัย ใช้ LLM (ไม่มี agent) ---");
        f = new Fake().on(VoiceRoute.Route.CLAUDE, new RuntimeException("boom")).on(VoiceRoute.Route.LLM, "llm ตอบ");
        r = VoiceRoute.run(planVa("แบตจะพอไปหัวหินไหม", true, false, true), f, 1000);
        eq(r.route, "LLM", "route"); eq(f.calls, "[CLAUDE, LLM]", "ลำดับ");

        System.out.println("--- run: Claude เกินเวลา → สำรอง ---");
        f = new Fake().on(VoiceRoute.Route.CLAUDE, 3000L).on(VoiceRoute.Route.AGENT, "agent ตอบ");
        long t0 = System.currentTimeMillis();
        r = VoiceRoute.run(planCmd("แบตจะพอไปหัวหินไหม", true, true), f, 300);
        long dt = System.currentTimeMillis() - t0;
        eq(r.route, "AGENT", "route"); check(dt < 1500, "ไม่รอ Claude จนครบ (" + dt + " ms)");

        System.out.println("--- run: ทุกสายล้ม → KEYWORD → NONE ---");
        f = new Fake().on(VoiceRoute.Route.CLAUDE, new RuntimeException("x")).on(VoiceRoute.Route.AGENT, null).on(VoiceRoute.Route.KEYWORD, "✓ ลดอุณหภูมิ");
        r = VoiceRoute.run(planCmd("ร้อนจัง", true, true), f, 1000);
        eq(r.route, "KEYWORD", "ตกมาถึงผล keyword"); eq(f.calls, "[CLAUDE, AGENT, KEYWORD]", "ลำดับ");
        f = new Fake();
        r = VoiceRoute.run(planCmd("แบตจะพอไปหัวหินไหม", true, true), f, 1000);
        eq(r.route, "NONE", "ไม่เหลืออะไร"); check(!r.out.ok && r.out.text.contains("ไม่เข้าใจ"), "ข้อความ ไม่เข้าใจ");

        System.out.println("--- run: คำสั้น LOCAL ไม่เรียกสมอง ---");
        f = new Fake().on(VoiceRoute.Route.LOCAL, "✓ เปิดแอร์").on(VoiceRoute.Route.CLAUDE, "ไม่ควรถูกเรียก");
        r = VoiceRoute.run(planCmd("เปิดแอร์", true, true), f, 1000);
        eq(r.route, "LOCAL", "route"); eq(f.calls, "[LOCAL]", "เรียกแค่ LOCAL");

        System.out.println("--- run: LOCAL ทำไม่ได้ (ไม่เจอแอป) → สมองต่อ ---");
        f = new Fake().on(VoiceRoute.Route.LOCAL, null).on(VoiceRoute.Route.CLAUDE, "เปิดให้แล้ว");
        r = VoiceRoute.run(planCmd("เปิดยูทูป", true, false), f, 1000);
        eq(r.route, "CLAUDE", "route"); eq(r.tried, "[LOCAL, CLAUDE]", "tried");

        System.out.println("--- speakable: ตัด markdown/อีโมจิ ---");
        eq(VoiceRoute.speakable("**เปิดแอร์แล้ว** ✓ 24°C\n- ต่อไป"), "เปิดแอร์แล้ว 24°C - ต่อไป", "markdown");
        eq(VoiceRoute.speakable("พร้อมแล้ว 🚗🔋 แบต 62%"), "พร้อมแล้ว แบต 62%", "อีโมจิ");
        eq(VoiceRoute.speakable(null), "", "null");

        evPick();

        System.out.println(fail == 0 ? "ผ่านทั้งหมด (" + n + " ข้อ)" : "ไม่ผ่าน " + fail + " จาก " + n + " ข้อ");
        System.exit(fail == 0 ? 0 : 1);
    }

    // ---------- EvPick ----------

    static JSONObject st(String id, String name, String status, double dLat, String kind, double kw, Integer av, Integer tot, boolean live) throws Exception {
        JSONObject c = new JSONObject().put("type", "CCS2").put("kind", kind).put("kw", kw > 0 ? (Object) kw : JSONObject.NULL)
                .put("available", av == null ? JSONObject.NULL : (Object) av).put("total", tot == null ? JSONObject.NULL : (Object) tot);
        return new JSONObject().put("id", id).put("src", live ? "ea" : "pea").put("name", name).put("lat", 13.75 + dLat).put("lng", 100.50)
                .put("status", status).put("connectors", new JSONArray().put(c)).put("live", live).put("updated", 0);
    }

    static void evPick() throws Exception {
        System.out.println("--- EvPick: จัดอันดับตู้ชาร์จ ---");
        JSONArray s = new JSONArray()
                .put(st("closed1", "ปิดอยู่ใกล้สุด", "closed", 0.001, "DC", 120, 0, 2, true))      // 0.1 กม.
                .put(st("static1", "จุดคงที่ใกล้", "unknown", 0.005, "", 60, null, null, false))   // 0.55 กม. DC โดย kw>=40
                .put(st("busy1", "ใช้อยู่", "in_use", 0.010, "DC", 60, 0, 2, true))                // 1.1
                .put(st("free_far", "ว่างไกล AC", "available", 0.100, "AC", 22, 1, 2, true))        // 11
                .put(st("free_near", "ว่างใกล้ DC", "available", 0.030, "DC", 150, 2, 4, true))     // 3.3
                .put(st("free_mid", "ว่างกลาง AC", "available", 0.050, "AC", 7, 1, 1, true));       // 5.5
        JSONObject q = new JSONObject().put("center", new JSONObject().put("lat", 13.75).put("lng", 100.50).put("km", 25)).put("stations", s);
        List<EvPick.Row> all = EvPick.rank(q, false, false, 0);
        StringBuilder order = new StringBuilder();
        for (EvPick.Row r : all) order.append(r.id).append(' ');
        eq(order.toString().trim(), "free_near free_mid free_far busy1 static1 closed1", "เรียง: ว่างสด(ใกล้ก่อน) > ใช้อยู่ > คงที่ > ปิด");
        List<EvPick.Row> av = EvPick.rank(q, true, false, 0);
        eq(av.size(), 3, "available เท่านั้น");
        List<EvPick.Row> dc = EvPick.rank(q, false, true, 0);
        order.setLength(0);
        for (EvPick.Row r : dc) order.append(r.id).append(' ');
        eq(order.toString().trim(), "free_near busy1 static1 closed1", "dc เท่านั้น (รวมคงที่ที่ ≥40kW)");
        eq(EvPick.rank(q, false, false, 4).size(), 4, "จำกัดระยะ 4 กม.");
        eq(EvPick.pick(q, "nearest-available").id, "free_near", "pick nearest-available");
        eq(EvPick.pick(q, "nearest-dc").id, "free_near", "pick nearest-dc (ว่างก่อน)");
        eq(EvPick.pick(q, "busy1").id, "busy1", "pick ตาม id");
        check(EvPick.pick(q, "nope") == null, "pick id ไม่มี = null");
        JSONObject none = new JSONObject().put("center", q.getJSONObject("center")).put("stations", new JSONArray().put(st("c", "ปิด", "closed", 0.01, "DC", 50, 0, 1, true)));
        check(EvPick.pick(none, "nearest-available") == null, "ไม่มีตู้ว่าง = null");
        check(EvPick.pick(none, "nearest-dc") == null, "DC ที่ปิดไม่ถูกเลือก");
        String ln = EvPick.line(all.get(0));
        System.out.println(ln);
        check(ln.startsWith("free_near | ว่างใกล้ DC | ea | available 2/4 | 150kW | DC | 3.3km"), "รูปแบบบรรทัด");
        check(EvPick.list(new ArrayList<EvPick.Row>(), 8).contains("ไม่พบ"), "list ว่าง");
    }
}
