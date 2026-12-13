package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * ไฟช่อง USB ของรถ (USB_POWER 0x2140a663) — ใช้ชาร์จพ็อกเก็ต Wi-Fi (ZTE MF932Q) ตอนล็อกรถ
 *   - ยืนยันบนรถ 1 ธ.ค.: setInt 0 → พ็อกเก็ต Wi-Fi หยุดชาร์จใน ~4 วิ · 1 → ชาร์จต่อ
 *   - อ่านค่า prop กลับไม่ได้ (status=3 ค่าค้าง = 1 เสมอ) → จำค่าที่สั่งล่าสุดเอง + ดูสถานะจริงจากพ็อกเก็ต Wi-Fi
 *   - ⚠️ ห้ามแตะ MCU_USB_MODE_SELECT (คนละตัว)
 */
final class UsbPower {
    static final String TAG = "EX2Usb";
    static final int PROP = 0x2140a663;
    private static final String K_LAST = "usb_power_last";

    private UsbPower() {}

    static boolean set(Context c, boolean on) {
        boolean ok = Vhal.setInt(c, PROP, on ? 1 : 0, 0);
        if (ok) Prefs.of(c).edit().putInt(K_LAST, on ? 1 : 0).apply();
        Log.i(TAG, "set " + on + " → " + ok);
        return ok;
    }

    /** ค่าที่สั่งล่าสุด (null = ยังไม่เคยสั่ง · ค่าเริ่มของรถ = เปิด) */
    static Integer last(Context c) {
        int v = Prefs.of(c).getInt(K_LAST, -1);
        return v < 0 ? null : v;
    }

    /** สถานะแบตพ็อกเก็ต Wi-Fi (ZTE goform ไม่ต้องล็อกอิน) · ใช้ socket ตรง (เลี่ยง cleartext policy) · null = ต่อไม่ได้ */
    static JSONObject mifi() {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("192.168.0.1", 80), 2000);
            s.setSoTimeout(3000);
            String req = "GET /goform/goform_get_cmd_process?isTest=false&cmd=battery_charging,battery_pers,battery_vol_percent&multi_data=1 HTTP/1.0\r\n"
                    + "Host: 192.168.0.1\r\nReferer: http://192.168.0.1/index.html\r\nConnection: close\r\n\r\n";
            OutputStream o = s.getOutputStream(); o.write(req.getBytes("UTF-8")); o.flush();
            InputStream in = s.getInputStream();
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[2048]; int n;
            while ((n = in.read(buf)) > 0 && b.size() < 16384) b.write(buf, 0, n);
            String r = b.toString("UTF-8");
            int i = r.indexOf('{');
            if (i < 0) return null;
            JSONObject j = new JSONObject(r.substring(i, r.lastIndexOf('}') + 1));
            JSONObject out = new JSONObject();
            out.put("charging", "1".equals(j.optString("battery_charging")));
            // battery_vol_percent = ระดับแบตจริง (UI ของ ZTE ใช้ตัวนี้) · battery_pers ค้าง 4 ตอนชาร์จ ห้ามใช้
            // เครื่องนี้ส่งเป็นขีด 0-4 (ไฟ 1/4 → "1") · เผื่อรุ่นที่ส่งเป็น % → scale 100
            int lv = j.optInt("battery_vol_percent", -1);
            out.put("level", lv);
            out.put("scale", lv > 4 ? 100 : 4);
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    // ---------- ชาร์จพ็อกเก็ต Wi-Fi อัตโนมัติ ----------
    static final String K_AUTO = "usb_auto";
    private static final long AUTO_MS = 5 * 60 * 1000;
    private static android.os.Handler sH;
    private static int sMiss;
    private static Boolean sPrevCharging;   // ใช้จับจังหวะ ชาร์จ → ไม่ชาร์จ (รถตัดไฟช่อง USB ~6 นาทีหลังล็อก)
    private static boolean sWarned;   // แจ้งครั้งเดียวต่อรอบแบตต่ำ (รีเซ็ตเมื่อเริ่มชาร์จ)

    static boolean auto(Context c) { return Prefs.of(c).getBoolean(K_AUTO, true); }
    static void setAuto(Context c, boolean on) { Prefs.of(c).edit().putBoolean(K_AUTO, on).apply(); if (on) boot(c); }

    /** ต่ำ = ≤2/4 หรือ ≤40% */
    static boolean low(JSONObject m) {
        int lv = m.optInt("level", -1), sc = m.optInt("scale", 4);
        return lv >= 0 && (sc == 4 ? lv <= 2 : lv <= 40);
    }

    /** ทุก 5 นาที: ไม่ชาร์จ + แบตต่ำ → เปิดไฟช่อง USB · ติดต่อพ็อกเก็ต Wi-Fi ไม่ได้ 2 รอบ (อาจแบตหมด) → เปิดไว้กันเหนียว */
    static void boot(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        synchronized (UsbPower.class) {
            if (sH == null) { android.os.HandlerThread t = new android.os.HandlerThread("ex2-usb", android.os.Process.THREAD_PRIORITY_BACKGROUND); t.start(); sH = new android.os.Handler(t.getLooper()); }
        }
        sH.removeCallbacksAndMessages(null);
        sH.postDelayed(new Runnable() {
            public void run() {
                if (!auto(app)) return;
                try { tick(app); } catch (Throwable t) { Log.w(TAG, "auto", t); }
                sH.postDelayed(this, AUTO_MS);
            }
        }, 30000);
    }

    private static void tick(final Context app) {
        JSONObject m = mifi();
        Integer l = last(app);
        boolean off = l != null && l == 0;
        if (m == null) {
            if (++sMiss >= 2 && off) { onVhalSet(app, true); Log.i(TAG, "auto: ติดต่อพ็อกเก็ต Wi-Fi ไม่ได้ → เปิดไฟ USB"); }
            return;
        }
        sMiss = 0;
        boolean ch = m.optBoolean("charging");
        Boolean prev = sPrevCharging; sPrevCharging = ch;
        if (ch) { sWarned = false; return; }
        if (prev != null && prev) {   // เพิ่งหยุดชาร์จ = รถตัดไฟ (ล็อกเกิน ~6 นาที สั่งเปิดกลับไม่ได้) → บอกว่าเหลือเวลาเท่าไร
            int lv = m.optInt("level", -1), sc = m.optInt("scale", 4);
            String msg = "🔋 พ็อกเก็ต Wi-Fi หยุดชาร์จ (รถตัดไฟช่อง USB)";
            if (lv >= 0) msg += " · แบต " + lv + (sc == 4 ? "/4" : "%") + " · สั่งรถจากระยะไกลได้อีกราว " + hoursLeft(lv, sc) + " ชม. (ประมาณ)";
            Log.i(TAG, msg);
            try { Notify.send(app, msg); } catch (Throwable ignored) {}
        }
        if (low(m)) {
            onVhalSet(app, true);
            String lv = m.optInt("level") + (m.optInt("scale", 4) == 4 ? "/4" : "%");
            Log.i(TAG, "auto: แบตพ็อกเก็ต Wi-Fi " + lv + " ไม่ได้ชาร์จ → เปิดไฟ USB");
            if (!sWarned) try { sWarned = true; Notify.send(app, "🔌 พ็อกเก็ต Wi-Fi แบต " + lv + " → ลองสั่งเปิดไฟช่อง USB แล้ว (ถ้ารถล็อกเกิน ~6 นาที รถจะไม่จ่ายไฟ)"); } catch (Throwable ignored) {}
        }
    }

    /** ประมาณการ: MF932Q ใช้งานเต็มแบตราว 6 ชม. (≈1.5 ชม./ขีด) — ยังไม่ได้วัดจริง */
    static String hoursLeft(int lv, int scale) {
        double h = scale == 4 ? lv * 1.5 : lv * 6.0 / 100;
        return h < 1 ? "<1" : String.valueOf((int) Math.round(h));
    }

    private static void onVhalSet(final Context app, final boolean on) {
        Vhal.thread().post(new Runnable() { public void run() { set(app, on); } });
    }

    static String status(Context c) {
        try {
            JSONObject j = new JSONObject();
            Integer l = last(c);
            j.put("on", l == null ? JSONObject.NULL : (Object) (l == 1));
            JSONObject m = mifi();
            j.put("mifi", m == null ? JSONObject.NULL : m);
            j.put("auto", auto(c));
            return j.toString();
        } catch (Throwable t) { return "{}"; }
    }
}
