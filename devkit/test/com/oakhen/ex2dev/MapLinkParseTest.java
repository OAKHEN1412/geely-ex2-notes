package com.oakhen.ex2dev;

import com.oakhen.ex2dev.MapLinkParse.Dest;
import com.oakhen.ex2dev.MapLinkParse.Outcome;

/** ทดสอบ MapLinkParse (Java ล้วน ไม่ต้องเน็ต) — ลิงก์สั้นใช้ตัวตาม redirect ปลอม */
public class MapLinkParseTest {
    static int pass = 0, fail = 0;

    static void ok(String name, boolean c, String detail) {
        if (c) { pass++; System.out.println("PASS " + name); } else { fail++; System.out.println("FAIL " + name + " => " + detail); }
    }
    static boolean near(double a, double b) { return Math.abs(a - b) < 1e-6; }

    /** คาดหวังพิกัด (+ชื่อ ถ้า nm != null) */
    static void pos(String name, Dest d, double lat, double lng, String nm) {
        boolean c = d != null && d.hasLatLng && near(d.lat, lat) && near(d.lng, lng) && (nm == null || nm.equals(d.name));
        ok(name, c, String.valueOf(d));
    }
    /** คาดหวังคำค้น */
    static void qry(String name, Dest d, String q) {
        boolean c = d != null && !d.hasLatLng && q.equals(d.query) && q.equals(d.navTarget());
        ok(name, c, String.valueOf(d));
    }
    static Dest url(String u) { return MapLinkParse.parseUrl(u); }
    static Dest text(String t, MapLinkParse.Redirector rd) { Outcome o = MapLinkParse.interpret(t, rd); return o == null ? null : o.dest; }

    public static void main(String[] a) {
        pos("01 place/@lat,lng + ชื่อ", url("https://www.google.com/maps/place/Siam+Paragon/@13.7461,100.5347,17z/data=!4m5"), 13.7461, 100.5347, "Siam Paragon");
        pos("02 !3d!4d แม่นกว่า @", url("https://www.google.com/maps/place/Central+World/@13.74,100.53,17z/data=!3m1!4b1!4m6!3m5!1s0x0:0x1!8m2!3d13.7466!4d100.5393"), 13.7466, 100.5393, "Central World");
        pos("03 ?q=lat,lng", url("https://maps.google.com/?q=13.7563,100.5018"), 13.7563, 100.5018, null);
        qry("04 ?q=ชื่อไทย (percent-encoded)", url("https://www.google.com/maps?q=%E0%B8%AA%E0%B8%A2%E0%B8%B2%E0%B8%A1%E0%B8%9E%E0%B8%B2%E0%B8%A3%E0%B8%B2%E0%B8%81%E0%B8%AD%E0%B8%99"), "สยามพารากอน");
        pos("05 dir api=1 destination=lat,lng", url("https://www.google.com/maps/dir/?api=1&destination=18.7883,98.9853&travelmode=driving"), 18.7883, 98.9853, null);
        qry("06 dir api=1 destination=ชื่อ (+)", url("https://www.google.com/maps/dir/?api=1&destination=Don+Mueang+Airport"), "Don Mueang Airport");
        qry("07 search api=1 query=ไทย", url("https://www.google.com/maps/search/?api=1&query=%E0%B8%AA%E0%B8%B3%E0%B9%80%E0%B8%9E%E0%B9%87%E0%B8%87"), "สำเพ็ง");
        pos("08 search/lat,lng", url("https://www.google.com/maps/search/13.7,100.5/@13.7,100.5,17z"), 13.7, 100.5, null);
        pos("09 /dir/ต้นทาง/ปลายทางพิกัด", url("https://www.google.com/maps/dir/Home/13.8,100.6/@13.8,100.6,12z"), 13.8, 100.6, null);
        pos("10 !3d!4d ล้วนใน URL ไม่มี place", url("https://www.google.com/maps/data=!4m2!3d7.8804!4d98.3923"), 7.8804, 98.3923, null);
        pos("11 /maps/@lat,lng,zoom", url("https://www.google.com/maps/@13.7,100.5,15z"), 13.7, 100.5, null);
        pos("12 ซีกโลกใต้/ลบ", url("https://www.google.com/maps/place/Sydney/@-33.8688,151.2093,12z"), -33.8688, 151.2093, "Sydney");
        qry("13 place มีแต่ชื่อไม่มีพิกัด (ไทย)", url("https://www.google.com/maps/place/%E0%B8%A7%E0%B8%B1%E0%B8%94%E0%B8%9E%E0%B8%A3%E0%B8%B0%E0%B9%81%E0%B8%81%E0%B9%89%E0%B8%A7"), "วัดพระแก้ว");
        pos("14 geo: URI", url("geo:13.75,100.52?q=13.75,100.52(Home)"), 13.75, 100.52, null);
        pos("15 Apple ll=&q=ชื่อ", url("https://maps.apple.com/?ll=13.7563,100.5018&q=Bangkok"), 13.7563, 100.5018, "Bangkok");
        pos("16 Apple daddr=lat,lng", url("https://maps.apple.com/?daddr=13.7,100.5&dirflg=d"), 13.7, 100.5, null);
        qry("17 Apple address=ไทย", url("https://maps.apple.com/?address=%E0%B8%96%E0%B8%99%E0%B8%99%E0%B8%AA%E0%B8%B8%E0%B8%82%E0%B8%B8%E0%B8%A1%E0%B8%A7%E0%B8%B4%E0%B8%97"), "ถนนสุขุมวิท");
        pos("18 Apple place?coordinate=&name=", url("https://maps.apple.com/place?coordinate=13.9,100.6&name=Mall&map=transit"), 13.9, 100.6, "Mall");
        qry("19 Apple q= ล้วน", url("https://maps.apple.com/?q=Central+Rama+9"), "Central Rama 9");

        // ลิงก์สั้น: parseUrl ต้องคืน null · interpret ต้องตาม redirect
        ok("20 ลิงก์สั้น parseUrl = null แต่ isShortLink", url("https://maps.app.goo.gl/AbC123") == null && MapLinkParse.isShortLink("https://maps.app.goo.gl/AbC123")
                && MapLinkParse.isShortLink("https://goo.gl/maps/xyz") && MapLinkParse.isShortLink("https://maps.apple/p/abc") && !MapLinkParse.isShortLink("https://goo.gl/other"), "");
        final String[] seen = new String[1];
        MapLinkParse.Redirector fake = u -> { seen[0] = u; return "https://www.google.com/maps/place/Ban+Suan/@13.1,100.2,17z"; };
        pos("21 ตามลิงก์สั้นด้วย redirector ปลอม", text("https://maps.app.goo.gl/AbC123", fake), 13.1, 100.2, "Ban Suan");
        ok("22 ส่ง URL ที่ถูกต้องให้ redirector", "https://maps.app.goo.gl/AbC123".equals(seen[0]), seen[0]);
        pos("23 แชร์จาก Maps: ชื่อ+ที่อยู่+ลิงก์สั้น → ใช้ชื่อบรรทัดแรก", text("ร้านกาแฟ ABC\n123 ถ.สุขุมวิท กรุงเทพ\nhttps://maps.app.goo.gl/ZZ9", u -> "https://www.google.com/maps/@13.7,100.5,17z"), 13.7, 100.5, "ร้านกาแฟ ABC");
        pos("24 Apple ลิงก์สั้นตาม redirect", text("https://maps.apple/p/xYz", u -> "https://maps.apple.com/?ll=13.6,100.4&q=Pier"), 13.6, 100.4, "Pier");
        Outcome fail1 = MapLinkParse.interpret("https://maps.app.goo.gl/dead", u -> null);
        ok("25 redirect พัง = error ไม่ใช่ dest", fail1 != null && fail1.dest == null && fail1.error != null, String.valueOf(fail1));
        Outcome noRd = MapLinkParse.interpret("https://maps.app.goo.gl/dead", null);
        ok("26 ไม่มี redirector = error", noRd != null && noRd.dest == null && noRd.error != null, String.valueOf(noRd));

        // ข้อความ / คำสั่ง
        qry("27 /nav ชื่อไทย", text("/nav ตลาดจตุจักร", null), "ตลาดจตุจักร");
        qry("28 /nav@bot ชื่อ", text("/nav@Ex2_Bot Terminal 21", null), "Terminal 21");
        qry("29 ไป ชื่อ", text("ไป เซ็นทรัลเวสต์เกต", null), "เซ็นทรัลเวสต์เกต");
        pos("30 /nav lat,lng", text("/nav 13.7,100.5", null), 13.7, 100.5, null);
        pos("31 lat,lng เปล่า ๆ", text(" 13.7563, 100.5018 ", null), 13.7563, 100.5018, null);
        pos("32 /nav + ลิงก์", text("/nav https://www.google.com/maps/place/X/@1.3,103.8,15z", null), 1.3, 103.8, "X");
        pos("33 ลิงก์ไม่มี https:// (maps.app.goo.gl)", text("ไป maps.app.goo.gl/QQ", u -> "https://www.google.com/maps/@1.0,2.0,10z"), 1.0, 2.0, null);
        pos("34 ลิงก์ท้ายประโยคมีวงเล็บ/จุด", text("เปิดนี้ (https://maps.google.com/?q=13.7,100.5).", null), 13.7, 100.5, null);

        // ไม่ใช่ข้อความนำทาง / ผิดรูป
        ok("35 ข้อความทั่วไป = null", MapLinkParse.interpret("สวัสดีครับ", null) == null && MapLinkParse.interpret("/status", null) == null
                && MapLinkParse.interpret("ไปไหนดี", null) == null && MapLinkParse.interpret("", null) == null && MapLinkParse.interpret(null, null) == null, "");
        ok("36 ลิงก์เว็บทั่วไป ไม่ใช่นำทาง / google search ไม่ใช่แผนที่", MapLinkParse.interpret("https://example.com/maps?q=1,2", null) == null
                && MapLinkParse.interpret("https://www.google.com/search?q=hello", null) == null && url("https://www.google.com/search?q=hello") == null, "");
        Outcome bad = MapLinkParse.interpret("/nav 95.0,200.0", null);
        ok("37 พิกัดนอกช่วงไม่ถูกรับเป็นพิกัด (ตกเป็นคำค้น/ไม่ใช่พิกัด)", bad != null && (bad.dest == null || !bad.dest.hasLatLng), String.valueOf(bad));
        Outcome empty = MapLinkParse.interpret("/nav", null);
        ok("38 /nav เปล่า = error บอกวิธีใช้", empty != null && empty.dest == null && empty.error != null, "");
        Outcome shortName = MapLinkParse.interpret("/nav x", null);
        ok("39 ชื่อสั้นเกิน = error", shortName != null && shortName.dest == null, "");
        Dest weird = url("https://www.google.com/maps?q=%E0%B8%ZZ%");
        ok("41 % ผิดรูป ได้คำค้นดิบ ไม่ throw", weird != null && !weird.hasLatLng, String.valueOf(weird));
        ok("42 ไม่มีค่าใน q = null", url("https://www.google.com/maps?q=") == null && url("https://www.google.com/maps") == null && url("not a url") == null, "");
        Dest longQ = text("/nav " + new String(new char[500]).replace('\0', 'ก'), null);
        ok("43 ชื่อยาวเกินถูกตัด ≤160", longQ != null && longQ.query.length() <= 160, longQ == null ? "null" : "" + longQ.query.length());
        Dest ctl = text("/nav ร้าน\u0000\u0007ข้าว​  ผัด", null);
        ok("44 ตัดอักขระควบคุม/ช่องว่างซ้ำ", ctl != null && ctl.query.equals("ร้าน ข้าว ผัด"), String.valueOf(ctl));

        // หมุด Telegram
        pos("45 fromPin venue ชื่อ", MapLinkParse.fromPin(13.7, 100.5, "สยามพารากอน"), 13.7, 100.5, "สยามพารากอน");
        ok("46 fromPin นอกช่วง/NaN = null", MapLinkParse.fromPin(91, 0, "x") == null && MapLinkParse.fromPin(Double.NaN, 1, "x") == null && MapLinkParse.fromPin(0, 181, "x") == null, "");
        Dest pinNoName = MapLinkParse.fromPin(13.1234567, 100.7654321, "");
        ok("47 pin ไม่มีชื่อ label = lat,lng · navTarget ตรง", pinNoName != null && pinNoName.label().equals("13.123457,100.765432") && pinNoName.navTarget().equals("13.123457,100.765432"), String.valueOf(pinNoName));

        // allowlist redirect (กัน SSRF)
        ok("48 allowedRedirectHost", MapLinkParse.allowedRedirectHost("https://maps.app.goo.gl/x") && MapLinkParse.allowedRedirectHost("https://www.google.co.th/maps/x")
                && MapLinkParse.allowedRedirectHost("https://consent.google.com/m") && MapLinkParse.allowedRedirectHost("https://maps.apple.com/?q=1")
                && !MapLinkParse.allowedRedirectHost("http://192.168.1.1/") && !MapLinkParse.allowedRedirectHost("https://evil.com/google.com")
                && !MapLinkParse.allowedRedirectHost("https://google.com.evil.com/") && !MapLinkParse.allowedRedirectHost("https://127.0.0.1:8088/")
                && !MapLinkParse.allowedRedirectHost("https://x@evil.com/") , "");
        ok("49 interpretable: ใช่/ไม่ใช่", MapLinkParse.interpretable("ไป สยาม") && MapLinkParse.interpretable("13.7,100.5") && !MapLinkParse.interpretable("/ac on"), "");

        System.out.println("\n" + pass + " pass, " + fail + " fail");
        if (fail > 0) System.exit(1);
    }
}
