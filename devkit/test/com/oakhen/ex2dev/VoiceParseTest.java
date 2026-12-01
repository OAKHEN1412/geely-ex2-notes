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

        int s1 = VoiceParse.score("ยูทูป", "YouTube", "com.google.android.youtube");
        int s2 = VoiceParse.score("ยูทูป", "SmartTube", "org.smarttube.stable");
        int s3 = VoiceParse.score("smarttube", "SmartTube", "org.smarttube.stable");
        int s4 = VoiceParse.score("แผนที่", "Maps", "com.google.android.apps.maps");
        System.out.println("score youtube=" + s1 + " smarttube=" + s2 + " smarttube(พูดตรง)=" + s3 + " maps=" + s4);
        if (!(s1 > s2 && s3 == 100 && s4 == 100)) { fail++; System.out.println("FAIL score"); }

        VoiceParse.Cmd any = VoiceParse.parseAny(Arrays.asList("สวัสดีครับ", "เปิดแอร์ครับ"));
        System.out.println("parseAny → " + any);
        if (any == null || !any.toString().equals("ac on")) fail++;

        System.out.println(fail == 0 ? "ผ่านทั้งหมด" : "ไม่ผ่าน " + fail + " ข้อ");
        System.exit(fail == 0 ? 0 : 1);
    }
}
