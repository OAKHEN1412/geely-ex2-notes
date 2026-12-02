package com.oakhen.ex2dev;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * ตัวเรียก Telegram Bot API แบบบาง ๆ (HTTPS ด้วย HttpURLConnection) — ใช้ร่วมกันระหว่าง Notify / TelegramRemote / TelegramApi
 *  - token อยู่ใน URL ของ Bot API → ข้อความ error/log ทุกอันผ่าน clean() ตัด token ออกเสมอ (ห้ามใช้ NavHelper.post เพราะใส่ URL ใน exception)
 *  - ต่อเน็ตทุกครั้ง: ห้ามเรียกบนเธรด main / เธรด VHAL
 */
final class TelegramBot {
    static final String API = "https://api.telegram.org/bot";
    private static final String UA = "EX2-OAKHEN/1.0 (car head unit)";

    private TelegramBot() {}

    /** Bot API ตอบ ok=false (เช่น 401 token ผิด, 403 ผู้ใช้บล็อกบอท, 409 มีตัวอื่น getUpdates/มี webhook, 429 ส่งถี่) */
    static final class TgError extends Exception {
        final int code; final int retryAfter;
        TgError(int code, String desc, int retryAfter) { super(desc); this.code = code; this.retryAfter = retryAfter; }
    }

    /** รูปแบบ token จาก @BotFather: <ตัวเลข>:<35 ตัวโดยประมาณ> */
    static boolean validToken(String t) { return t != null && t.matches("[0-9]{5,12}:[A-Za-z0-9_-]{30,64}"); }

    /** ตัด token ที่ผู้ใช้วางมา: ช่องว่าง/ขึ้นบรรทัด/อักขระล่องหน, "bot" ข้างหน้า (คัดลอกจาก URL), เครื่องหมายคำพูด */
    static String normalize(String t) {
        if (t == null) return null;
        t = t.replaceAll("[\\s\\u200B-\\u200D\\uFEFF\\u00A0]+", "").replaceAll("^[\"']|[\"']$", "");
        int i = t.indexOf("/bot");
        if (i >= 0) t = t.substring(i + 4);   // วางมาทั้ง URL api.telegram.org/bot<token>/...
        if (t.startsWith("bot") && t.length() > 3 && Character.isDigit(t.charAt(3))) t = t.substring(3);
        int slash = t.indexOf('/');
        if (slash > 0) t = t.substring(0, slash);
        return t;
    }

    /** แสดงแบบปิดบัง: 4 ตัวหน้า … 3 ตัวท้าย */
    static String mask(String t) {
        if (t == null || t.length() < 10) return null;
        return t.substring(0, 4) + "…" + t.substring(t.length() - 3);
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return ""; }
    }

    /**
     * POST https://api.telegram.org/bot<token>/<method> (form) → JSON ทั้งก้อน (ok=true)
     * holder[0] = connection ปัจจุบัน (ให้เธรดอื่น disconnect() ตัด long-poll ได้) — ส่ง null ถ้าไม่ใช้
     */
    static JSONObject call(String token, String method, String form, int readTimeoutMs, HttpURLConnection[] holder) throws Exception {
        return call(token, method, (form == null ? "" : form).getBytes("UTF-8"),
                "application/x-www-form-urlencoded; charset=utf-8", readTimeoutMs, holder);
    }

    /** ส่งรูป JPEG (multipart/form-data) พร้อมคำบรรยาย ≤ 1000 ตัวอักษร */
    static void sendPhoto(String token, long chatId, byte[] jpeg, String caption) throws Exception {
        String bd = "ex2b" + Long.toHexString(System.nanoTime());
        ByteArrayOutputStream b = new ByteArrayOutputStream(jpeg.length + 1024);
        String cap = caption == null ? "" : caption.length() > 1000 ? caption.substring(0, 990) + "…" : caption;
        b.write(("--" + bd + "\r\nContent-Disposition: form-data; name=\"chat_id\"\r\n\r\n" + chatId + "\r\n").getBytes("UTF-8"));
        if (!cap.isEmpty()) b.write(("--" + bd + "\r\nContent-Disposition: form-data; name=\"caption\"\r\n\r\n" + cap + "\r\n").getBytes("UTF-8"));
        b.write(("--" + bd + "\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"ex2.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").getBytes("UTF-8"));
        b.write(jpeg);
        b.write(("\r\n--" + bd + "--\r\n").getBytes("UTF-8"));
        call(token, "sendPhoto", b.toByteArray(), "multipart/form-data; boundary=" + bd, 60000, null);
    }

    private static JSONObject call(String token, String method, byte[] b, String ctype, int readTimeoutMs, HttpURLConnection[] holder) throws Exception {
        if (!validToken(token)) throw new TgError(401, "ยังไม่ได้ตั้ง bot token", 0);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(API + token + "/" + method).openConnection();
            if (holder != null) holder[0] = c;
            c.setConnectTimeout(10000);
            c.setReadTimeout(readTimeoutMs);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Content-Type", ctype);
            c.setFixedLengthStreamingMode(b.length);
            OutputStream o = c.getOutputStream(); o.write(b); o.close();
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            if (in != null) { while ((n = in.read(buf)) > 0) { bo.write(buf, 0, n); if (bo.size() > 2_000_000) break; } in.close(); }
            JSONObject j;
            try { j = new JSONObject(bo.toString("UTF-8")); }
            catch (Throwable e) { throw new IOException("Telegram ตอบไม่ใช่ JSON (HTTP " + code + ")"); }
            if (!j.optBoolean("ok")) {
                JSONObject p = j.optJSONObject("parameters");
                throw new TgError(j.optInt("error_code", code), clean(j.optString("description", "HTTP " + code), token),
                        p == null ? 0 : p.optInt("retry_after", 0));
            }
            return j;
        } catch (TgError e) {
            throw e;
        } catch (Throwable e) {
            throw new IOException(clean(e.getClass().getSimpleName() + ": " + e.getMessage(), token));   // ไม่ให้ URL ที่มี token หลุดไป log
        } finally {
            if (holder != null) holder[0] = null;
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
        }
    }

    /** ส่งข้อความธรรมดา (ไม่ใช้ parse_mode → ไม่ต้อง escape) · ตัดที่ 4000 ตัวอักษร */
    static void sendMessage(String token, long chatId, String text) throws Exception {
        if (text.length() > 4000) text = text.substring(0, 3990) + "…";
        call(token, "sendMessage", "chat_id=" + chatId + "&disable_web_page_preview=true&text=" + enc(text), 20000, null);
    }

    static String clean(String s, String token) {
        if (s == null) return "";
        if (token != null && !token.isEmpty()) s = s.replace(token, "***");
        return s.replaceAll("bot[0-9]{5,12}:[A-Za-z0-9_-]{20,}", "bot***");
    }
}
