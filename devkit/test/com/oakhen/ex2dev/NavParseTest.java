package com.oakhen.ex2dev;

import com.oakhen.ex2dev.NavParse.NavInfo;

/** ทดสอบ NavParse (Java ล้วน) — main() ล้วน ไม่มี JUnit */
public class NavParseTest {
    static int pass = 0, fail = 0;

    static void check(String name, NavInfo r, String instr, String dist, String eta, String rem, String remDist) {
        boolean ok = r.instruction.equals(instr) && r.distance.equals(dist) && r.eta.equals(eta)
                && r.remaining.equals(rem) && r.remainDist.equals(remDist);
        if (ok) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name + " => " + r + "\n   expected instr=" + instr + " dist=" + dist
                + " eta=" + eta + " rem=" + rem + " remDist=" + remDist); }
    }

    public static void main(String[] a) {
        check("01 ไทยมาตรฐาน", NavParse.parse("300 ม.", "ถึง 14:32 · 12 นาที · 5.3 กม.", null, null),
                "", "300 ม.", "14:32", "12 นาที", "5.3 กม.");
        check("02 ไทย title แยกคำสั่ง", NavParse.parse("เลี้ยวซ้ายเข้า ถ.สุขุมวิท", "ถึง 14:32 · 12 นาที · 5.3 กม.", null, null),
                "เลี้ยวซ้ายเข้า ถ.สุขุมวิท", "", "14:32", "12 นาที", "5.3 กม.");
        check("03 อังกฤษ ETA PM/mi", NavParse.parse("Turn left onto Main St", "ETA 2:32 PM · 12 min · 3.2 mi", null, null),
                "Turn left onto Main St", "", "2:32 PM", "12 min", "3.2 mi");
        check("04 ระยะ+คำสั่งในบรรทัดเดียว (ขีด)", NavParse.parse("300 ม. - เลี้ยวซ้ายเข้า ถ.พระราม 4", "ถึง 09:05 • 1 ชม. 5 นาที • 42 กม.", null, null),
                "เลี้ยวซ้ายเข้า ถ.พระราม 4", "300 ม.", "09:05", "1 ชม. 5 นาที", "42 กม.");
        check("05 ตัวคั่น | และ ft", NavParse.parse("500 ft", "Arrive 7:10 PM | 1 hr 5 min | 25 mi", "Head north on I-95", null),
                "Head north on I-95", "500 ft", "7:10 PM", "1 hr 5 min", "25 mi");
        check("06 ข้อมูลไม่ครบ: มีแค่ระยะทางเลี้ยว", NavParse.parse("800 ม.", null, null, null),
                "", "800 ม.", "", "", "");
        check("07 ข้อมูลไม่ครบ: มีแค่ ETA", NavParse.parse(null, "ถึง 23:59 น.", null, null),
                "", "", "23:59", "", "");
        check("08 bigText หลายบรรทัด", NavParse.parse("1.2 กม.", "", "", "ชิดซ้ายเพื่อเข้าทางด่วน\nถึง 18:45 · 20 นาที · 11 กม."),
                "ชิดซ้ายเพื่อเข้าทางด่วน", "1.2 กม.", "18:45", "20 นาที", "11 กม.");
        check("09 เมตรอังกฤษ + ซ้ำใน bigText", NavParse.parse("200 m", "Then turn right · ETA 8:00 AM · 15 min · 9 km", null, "200 m\nThen turn right"),
                "Then turn right", "200 m", "8:00 AM", "15 min", "9 km");
        check("10 ขยะ: null/ว่าง", NavParse.parse(null, null, null, null), "", "", "", "", "");
        check("11 ขยะ: ตัวคั่นล้วน", NavParse.parse(" · ", "||| • ", "---", "  "), "", "", "", "", "");
        check("12 Google Maps ชื่อแอป = ไม่ใช่คำสั่ง", NavParse.parse("Google Maps", "กำลังนำทาง", null, null), "", "", "", "", "");
        check("13 ระยะทศนิยม + หน่วย กิโลเมตร", NavParse.parse("1.5 กิโลเมตร", "ถึง 6:30 • 45 นาที • 30 กิโลเมตร", null, null),
                "", "1.5 กิโลเมตร", "6:30", "45 นาที", "30 กิโลเมตร");
        check("14 ชม. อย่างเดียว + เวลาดิบ", NavParse.parse("เลี้ยวขวา", "14.05 · 2 ชม. · 140 กม.", null, null),
                "เลี้ยวขวา", "", "14.05", "2 ชม.", "140 กม.");
        check("15 วงเล็บ + nbsp", NavParse.parse("100 m", "12 min (3.2 mi) · ETA 2:32 PM", null, null),
                "", "100 m", "2:32 PM", "12 min", "3.2 mi");
        System.out.println(pass + " pass, " + fail + " fail");
        if (fail > 0) System.exit(1);
    }
}
