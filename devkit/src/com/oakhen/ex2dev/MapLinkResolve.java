package com.oakhen.ex2dev;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * ตาม redirect ของลิงก์สั้น (maps.app.goo.gl · goo.gl/maps · maps.apple/p) → URL ปลายทาง
 *  - ตาม Location เองทีละฮอป (ไม่เปิด instanceFollowRedirects) สูงสุด 5 ครั้ง · แต่ละครั้ง timeout 8 วิ · รวมไม่เกิน 20 วิ
 *  - ทุกฮอปต้องเป็นโฮสต์ Google/Apple Maps เท่านั้น ({@link MapLinkParse#allowedRedirectHost}) และบังคับ https → กัน SSRF ไปยังโฮสต์ภายใน
 *  - ห้ามเรียกบนเธรด main / เธรด VHAL
 */
final class MapLinkResolve implements MapLinkParse.Redirector {
    static final int MAX_HOPS = 5, TIMEOUT_MS = 8000;
    static final long TOTAL_MS = 20000;
    private static final String UA = "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/110.0 Mobile Safari/537.36";

    @Override public String follow(String url) {
        long t0 = System.currentTimeMillis();
        String cur = url;
        for (int hop = 0; hop <= MAX_HOPS; hop++) {
            if (System.currentTimeMillis() - t0 > TOTAL_MS) return null;
            if (cur.regionMatches(true, 0, "http://", 0, 7)) cur = "https://" + cur.substring(7);
            if (!cur.regionMatches(true, 0, "https://", 0, 8) || !MapLinkParse.allowedRedirectHost(cur)) return null;
            if (hop > 0 && MapLinkParse.parseUrl(cur) != null) return cur;   // ได้พิกัดแล้ว ไม่ต้องโหลดหน้าเต็ม
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(cur).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(TIMEOUT_MS);
                c.setReadTimeout(TIMEOUT_MS);
                c.setRequestMethod("GET");
                c.setRequestProperty("User-Agent", UA);
                c.setRequestProperty("Accept-Language", "th,en;q=0.8");
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) return null;
                    cur = new URL(new URL(cur), loc).toString();
                    continue;
                }
                return code == 200 ? cur : null;
            } catch (Throwable t) {
                return null;
            } finally {
                if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
        return null;   // ฮอปเกิน 5
    }
}
