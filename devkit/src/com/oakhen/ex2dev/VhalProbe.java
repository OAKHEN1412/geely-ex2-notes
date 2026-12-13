package com.oakhen.ex2dev;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;

/**
 * เครื่องมือหาค่ารถ (สำหรับพัฒนา) — receiver ไม่ export: สั่งได้จาก adb root / system เท่านั้น · ผลออก log tag EX2Probe
 *   am broadcast -n com.geely.ex2.tools/com.oakhen.ex2dev.VhalProbe --es prop 15600099          → config + ค่าทุก area
 *   am broadcast -n ... --es fields com.ecarx.xui.adaptapi.car.hvac.IHvac --es grep AC          → ค่าคงที่ ECarX + สถานะ/ค่า
 *   am broadcast -n ... --es fn 10010100 --ei val 1                                             → EcarxFn.set (ทดลองสั่ง)
 *   am broadcast -n ... --es prop 15600099 --ei area 1 --es setInt 0                             → setInt/setBool/setFloat
 */
public class VhalProbe extends BroadcastReceiver {
    static final String TAG = "EX2Probe";

    @Override
    public void onReceive(Context ctx, final Intent in) {
        final Context app = ctx.getApplicationContext();
        final PendingResult pr = goAsync();
        Vhal.thread().post(new Runnable() {
            public void run() {
                try { run1(app, in); } catch (Throwable t) { Log.w(TAG, "probe", t); } finally { pr.finish(); }
            }
        });
    }

    private static int hex(String s) { return (int) Long.parseLong(s.replace("0x", ""), 16); }

    private static void run1(Context app, Intent in) throws Exception {
        if (in.hasExtra("ccsetup")) {   // ติดตั้ง ex2 + token ภายในใน Termux (ไม่ต้องมี Claude token)
            Log.i(TAG, "ccsetup → " + ClaudeCode.setup(app, WebDash.localToken(app)));
            return;
        }
        if (in.hasExtra("said")) {      // ป้อนข้อความแทนเสียงเข้า pipeline ของปุ่มบนจอ (VoiceCmd): am broadcast -n ... --es said "ร้อนจัง"  → log EX2Voice/EX2CC
            VoiceCmd.said(app, in.getStringExtra("said"));
            return;
        }
        if (in.hasExtra("ttsvoice") || in.hasExtra("ttspitch")) {   // เลือกเสียง TTS: --es ttsvoice th-th-x-xxx-network --es ttspitch 0.8 · ttsvoice "" = ค่าเริ่มต้น · log "TTS voice:" ทุกเสียงไทย
            VoiceAssistant.setVoicePref(app, in.getStringExtra("ttsvoice"), in.getStringExtra("ttspitch"));
            return;
        }
        if (in.hasExtra("saidva")) {    // เหมือนกัน แต่เข้า pipeline ของผู้ช่วยพวงมาลัย (VoiceAssistant: การ์ตูน + TTS)
            VoiceAssistant.debugSay(app, in.getStringExtra("saidva"));
            return;
        }
        if (in.hasExtra("ts")) {        // Tailscale ใน Termux: install | on | start | login | status | off (รันนอกเธรด VHAL — รอ Termux ได้นาน)
            final String a = in.getStringExtra("ts");
            new Thread(() -> {
                String r;
                if ("install".equals(a)) r = TailscaleCar.install(app);
                else if ("on".equals(a)) { TailscaleCar.setEnabled(app, true); r = TailscaleCar.start(app); }
                else if ("start".equals(a)) r = TailscaleCar.start(app);
                else if ("login".equals(a)) r = TailscaleCar.login(app);
                else if ("off".equals(a)) { TailscaleCar.setEnabled(app, false); r = "off"; }
                else r = TailscaleCar.status(app);
                Log.i(TAG, "ts " + a + " → " + r);
            }, "ex2-probe-ts").start();
            return;
        }
        if (in.hasExtra("ble")) {       // ble status = อ่านอย่างเดียว · ble on/off = สวิตช์ server (ไม่เปิดชิปเอง) · ble enable = เปิด Bluetooth ของ Android
            String a = in.getStringExtra("ble");
            if ("on".equals(a)) BleServer.setEnabled(app, true);
            else if ("off".equals(a)) BleServer.setEnabled(app, false);
            else if ("enable".equals(a)) Log.i(TAG, "enable adapter → " + BleServer.enableAdapter(app));
            android.os.SystemClock.sleep(1500);
            Log.i(TAG, "ble → " + BleServer.probe(app));
            return;
        }
        if (in.hasExtra("blemsg")) {    // ทดสอบเส้นทาง BLE โดยไม่ต้องมีชิป: ตรวจ HMAC แล้ว dispatch (msg = nonce|m|p|qs|b)
            final String msg = in.getStringExtra("blemsg"), mac = in.getStringExtra("blemac");
            new Thread(() -> {   // นอกเธรด VHAL เหมือน BleServer (dispatch รอผลจากเธรด VHAL)
                String[] f = msg.split("[|]", -1);
                boolean ok = WebDash.bleVerify(app, msg, mac);
                String[] r = WebDash.dispatch(app, f[1], f[2], f[3], f[4], ok);
                Log.i(TAG, "ble verify=" + ok + " → " + r[0] + " " + (r[1].length() > 300 ? r[1].substring(0, 300) : r[1]));
            }, "ex2-probe-ble").start();
            return;
        }
        if (in.hasExtra("http")) {      // ทดสอบต่อ HTTPS (TLS บน Android 9)
            for (String u : in.getStringExtra("http").split(" ")) {
                try { String b = NavHelper.get(u, 20000); Log.i(TAG, "http OK " + u + " → " + b.length() + " B"); }
                catch (Throwable t) { Log.i(TAG, "http FAIL " + u + " → " + t + (t.getCause() != null ? " / " + t.getCause() : "")); }
            }
            return;
        }
        if (in.hasExtra("termux")) {    // รันคำสั่งใน Termux แล้ว log ผล
            TermuxRun.Result r = TermuxRun.run(app, in.getStringExtra("termux"), null, 60000);
            Log.i(TAG, "termux → " + r + "\n" + r.out);
            return;
        }
        if (in.hasExtra("fields")) { fields(app, in.getStringExtra("fields"), in.getStringExtra("grep")); return; }
        if (in.hasExtra("fn")) {
            int fn = hex(in.getStringExtra("fn"));
            if (in.hasExtra("val")) Log.i(TAG, "set fn " + EcarxFn.hex(fn) + " = " + EcarxFn.hex(in.getIntExtra("val", 0)) + " → " + EcarxFn.set(app, fn, in.getIntExtra("val", 0)));
            Log.i(TAG, "fn " + EcarxFn.hex(fn) + " status=" + EcarxFn.status(app, fn) + " value=" + hexOrNull(EcarxFn.get(app, fn))
                    + " supported=" + java.util.Arrays.toString(EcarxFn.supportedValues(app, fn)));
            return;
        }
        if (!in.hasExtra("prop")) { Log.i(TAG, "ต้องมี prop / fn / fields"); return; }
        int prop = hex(in.getStringExtra("prop"));
        Object cpm = Vhal.cpm(app);
        if (cpm == null) { Log.i(TAG, "ไม่มี CarPropertyManager"); return; }
        if (in.hasExtra("area")) {
            int area = in.getIntExtra("area", 0);
            if (in.hasExtra("setInt")) Log.i(TAG, "setInt → " + Vhal.setInt(app, prop, Integer.parseInt(in.getStringExtra("setInt")), area));
            if (in.hasExtra("setBool")) Log.i(TAG, "setBool → " + Vhal.setBool(app, prop, Boolean.parseBoolean(in.getStringExtra("setBool")), area));
            if (in.hasExtra("setFloat")) Log.i(TAG, "setFloat → " + Vhal.setFloat(app, prop, Float.parseFloat(in.getStringExtra("setFloat")), area));
            android.os.SystemClock.sleep(500);
        }
        Object cfg = null;
        for (Object c : (List<?>) cpm.getClass().getMethod("getPropertyList").invoke(cpm))
            if ((Integer) c.getClass().getMethod("getPropertyId").invoke(c) == prop) cfg = c;
        Log.i(TAG, String.format("prop 0x%08x type-bits 0x%08x config=%s", prop, prop & 0x00ff0000, cfg));
        int[] areas = {0, 1, 2, 4, 5, 0x31, 0x75, 0x1000000};
        if (cfg != null) {
            try { areas = (int[]) cfg.getClass().getMethod("getAreaIds").invoke(cfg); } catch (Throwable ignored) {}
        }
        for (int a : areas) {
            String v;
            try {
                Object pv = cpm.getClass().getMethod("getProperty", Class.class, int.class, int.class).invoke(cpm, Object.class, prop, a);
                v = String.valueOf(pv);
            } catch (Throwable t) { v = "getProperty: " + (t.getCause() != null ? t.getCause() : t); }
            Log.i(TAG, String.format("  area 0x%x: %s | bool=%s int=%s float=%s", a, v,
                    Vhal.getBool(app, prop, a), Vhal.getInt(app, prop, a), Vhal.getFloat(app, prop, a)));
        }
    }

    private static String hexOrNull(Integer v) { return v == null ? "null" : EcarxFn.hex(v); }

    /** ค่าคงที่ int ของคลาส ECarX (เช่น IHvac) ที่ชื่อมีคำค้น → สถานะ/ค่าจาก ICarFunction */
    private static void fields(Context app, String cls, String grep) throws Exception {
        Class<?> c = Class.forName(cls);
        int n = 0;
        for (Field f : c.getFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != int.class) continue;
            if (grep != null && !f.getName().toUpperCase().contains(grep.toUpperCase())) continue;
            int v = f.getInt(null);
            String st = "", cur = "";
            if (f.getName().contains("FUNC")) { st = " status=" + EcarxFn.status(app, v); cur = " value=" + hexOrNull(EcarxFn.get(app, v)); }
            Log.i(TAG, cls.substring(cls.lastIndexOf('.') + 1) + "." + f.getName() + " = " + EcarxFn.hex(v) + st + cur);
            if (++n > 120) break;
        }
        Log.i(TAG, "รวม " + n + " ค่า");
    }
}
