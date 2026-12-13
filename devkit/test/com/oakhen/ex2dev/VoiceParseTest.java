package com.oakhen.ex2dev;

import java.util.Arrays;

/** ทดสอบ VoiceParse บนคอม: bash devkit/test/run_voice_test.sh */
public class VoiceParseTest {
    static int fail;

    static void eq(String said, String want) {
        VoiceParse.Cmd c = VoiceParse.parse(said);
        String got = c == null ? "null" : c.toString();
        boolean ok = got.equals(want);
        if (!ok) fail++;
        System.out.println((ok ? "ok   " : "FAIL ") + said + "  →  " + got + (ok ? "" : "   (ต้องได้ " + want + ")"));
    }

    public static void main(String[] a) {
        eq("เปิดแอร์", "ac on");
        eq("ปิดแอร์", "ac off");
        eq("ปิด แอร์ หน่อย", "ac off");
        eq("turn off ac", "ac off");
        eq("แอร์ 25 องศา", "temp 25.0");
        eq("ตั้งอุณหภูมิ 22.5", "temp 22.5");
        eq("ยี่สิบสี่องศา", "temp 24.0");
        eq("สิบแปดองศา", "temp 18.0");
        eq("ยี่สิบเอ็ดองศา", "temp 21.0");
        eq("เพิ่มอุณหภูมิ", "temp +");
        eq("หนาวจัง", "temp +");
        eq("ร้อนจังเลย", "temp -");
        eq("พัดลม 3", "fan 3");
        eq("พัดลมระดับห้า", "fan 5");
        eq("พัดลมแรงขึ้น", "fan +");
        eq("โหมดอีโค", "drive 0");
        eq("โหมด sport", "drive 2");
        eq("comfort mode", "drive 1");
        eq("รีเจนสูง", "regen 2");
        eq("รีเจน ต่ำ", "regen 0");
        eq("เพลงถัดไป", "media 1");
        eq("หยุดเพลง", "media 4");
        eq("เปิดยูทูป", "app ยูทูป");
        eq("เปิด google maps หน่อย", "app google maps");
        eq("เปิดแอป smarttube", "app smarttube");
        eq("นำทางไปที่ชาร์จที่ใกล้ที่สุด", "charger");
        eq("หาที่ชาร์จใกล้ๆ", "charger");
        eq("แบตใกล้หมดแล้วหาที่ชาร์จให้หน่อย", "charger");
        eq("ไปสถานีชาร์จ", "charger");
        eq("วางแผนทริปไปเชียงใหม่", "plan เชียงใหม่");
        eq("นำทางไปสยามพารากอน", "plan สยามพารากอน");
        eq("พาไปหัวหินหน่อย", "plan หัวหิน");
        eq("อยากไปเขาใหญ่ครับ", "plan เขาใหญ่");
        eq("รีเจนสูง", "regen 2");
        eq("สวัสดี", "null");
        eq("ปิดยูทูป", "null");

        for (String p : new String[]{"แบ่งจอเดิม", "กลับไปแบ่งจอ", "แบ่งจอเหมือนเดิม", "แบ่งหน้าจอเหมือนเดิมครับ"}) {
            VoiceParse.Cmd c = VoiceParse.parse(p);
            boolean ok = c != null && c.kind.equals("split_last");
            if (!ok) fail++;
            System.out.println((ok ? "ok   " : "FAIL ") + p + "  →  " + (c == null ? "null" : c.kind) + "  (ต้องได้ split_last)");
        }
        for (String p : new String[]{"ปิดแบ่งจอ", "ออกจากแบ่งจอ", "เลิกแบ่งจอ", "ยกเลิกแบ่งจอ", "จบแบ่งจอ", "ไม่แบ่งจอ"}) {
            VoiceParse.Cmd c = VoiceParse.parse(p);
            boolean ok = c != null && c.kind.equals("split_end");
            if (!ok) fail++;
            System.out.println((ok ? "ok   " : "FAIL ") + p + "  →  " + (c == null ? "null" : c.kind) + "  (ต้องได้ split_end)");
        }
        for (String p : new String[]{"แบ่งจอ ยูทูป กับ แมพ", "แบ่งจอ"}) {
            VoiceParse.Cmd c = VoiceParse.parse(p);
            boolean ok = c != null && c.kind.equals("split") && (p.equals("แบ่งจอ") ? c.app.isEmpty() : c.app.equals("ยูทูป|แมพ"));
            if (!ok) fail++;
            System.out.println((ok ? "ok   " : "FAIL ") + p + "  →  " + (c == null ? "null" : c.kind + "[" + c.app + "]") + "  (ต้องได้ split เหมือนเดิม)");
        }

        int s1 = VoiceParse.score("ยูทูป", "YouTube", "com.google.android.youtube");
        int s2 = VoiceParse.score("ยูทูป", "SmartTube", "org.smarttube.stable");
        int s3 = VoiceParse.score("smarttube", "SmartTube", "org.smarttube.stable");
        int s4 = VoiceParse.score("แผนที่", "Maps", "com.google.android.apps.maps");
        System.out.println("score youtube=" + s1 + " smarttube=" + s2 + " smarttube(พูดตรง)=" + s3 + " maps=" + s4);
        if (!(s1 > s2 && s3 == 100 && s4 >= 100)) { fail++; System.out.println("FAIL score"); }

        // Google Maps ต้องไม่ไปเป็นแอป Google · แอป Google ห้ามเปิดผ่านคำสั่ง
        String[] gmSpoken = {"Google Maps", "google map", "กูเกิ้ลแมพ", "กูเกิลแม็ป", "กูเกิ้ล แผนที่", "แมพ", "แผนที่", "แม็ป", "maps"};
        for (String sp : gmSpoken) {
            int gm = VoiceParse.score(sp, "Maps", AppName.MAPS_PKG), gg = VoiceParse.score(sp, "Google", AppName.GOOGLE_APP_PKG);
            boolean ok = gm >= 100 && gg == 0;
            if (!ok) fail++;
            System.out.println((ok ? "ok   " : "FAIL ") + "score \"" + sp + "\" maps=" + gm + " google=" + gg + " (maps≥100, google=0)");
        }
        int g1 = VoiceParse.score("Google", "Google", AppName.GOOGLE_APP_PKG), g2 = VoiceParse.score("google", "Google Search", AppName.GOOGLE_APP_PKG);
        if (g1 != 0 || g2 != 0) { fail++; System.out.println("FAIL แอป Google ต้องได้ 0 (" + g1 + "," + g2 + ")"); } else System.out.println("ok   แอป Google ไม่ถูกจับคู่เลย");
        int gm2 = VoiceParse.score("แมพ", "Maps", AppName.MAPS_PKG), gm3 = VoiceParse.score("แมพ", "Maps.me", "com.mapswithme.maps.pro");
        if (!(gm2 > gm3)) { fail++; System.out.println("FAIL Google Maps ต้องชนะ Maps.me " + gm2 + " vs " + gm3); } else System.out.println("ok   Google Maps ชนะ Maps.me");
        for (String p : new String[]{"เปิด Google Maps", "เปิดกูเกิ้ลแมพ", "open google map"}) {
            VoiceParse.Cmd c = VoiceParse.parse(p);
            boolean ok = c != null && c.kind.equals("app") && "maps".equals(VoiceParse.alias(c.app));
            if (!ok) fail++;
            System.out.println((ok ? "ok   " : "FAIL ") + p + "  →  " + (c == null ? "null" : c.kind + "[" + c.app + "] alias=" + VoiceParse.alias(c.app)));
        }

        VoiceParse.Cmd any = VoiceParse.parseAny(Arrays.asList("สวัสดีครับ", "เปิดแอร์ครับ"));
        System.out.println("parseAny → " + any);
        if (any == null || !any.toString().equals("ac on")) fail++;

        // โหมดสัตว์เลี้ยง → climate value 1 (on/off) ; แคมป์/ล่วงหน้าไม่ถูกกลืน
        Object[][] pets = {
            {"เปิดโหมดสัตว์เลี้ยง", true, 1}, {"ปิดโหมดสัตว์เลี้ยง", false, 1}, {"เปิดโหมดสุนัข", true, 1}, {"ปิดโหมดสุนัข", false, 1},
            {"เปิดโหมดหมา", true, 1}, {"ปิดโหมดหมา", false, 1}, {"dog mode on", true, 1}, {"turn off dog mode", false, 1},
            {"pet mode", true, 1}, {"หยุดโหมดสัตว์เลี้ยง", false, 1}, {"เปิดโหมดแคมป์", true, 2}, {"เปิดแอร์ล่วงหน้า", true, 0},
        };
        for (Object[] t : pets) {
            VoiceParse.Cmd c = VoiceParse.parse((String) t[0]);
            boolean ok = c != null && c.kind.equals("climate") && c.on == (Boolean) t[1] && c.value == (Integer) t[2];
            if (!ok) fail++;
            System.out.println((ok ? "ok   " : "FAIL ") + t[0] + "  →  " + (c == null ? "null" : c.kind + " on=" + c.on + " value=" + c.value));
        }

        System.out.println(fail == 0 ? "ผ่านทั้งหมด" : "ไม่ผ่าน " + fail + " ข้อ");
        System.exit(fail == 0 ? 0 : 1);
    }
}
