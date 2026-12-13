package com.oakhen.ex2dev;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tailscale บนจอรถ (ใน Termux, สิทธิ์แอปธรรมดา ไม่ใช่ root) — ให้แอป iPhone/หน้าเว็บเข้ารถได้จากทุกที่ผ่าน tailnet ของผู้ใช้
 *   - ใช้ binary ทางการ linux/arm64 (static Go) จาก pkgs.tailscale.com · userspace networking (ไม่ต้องใช้ TUN/root)
 *   - proot ผูก $PREFIX/etc/resolv.conf → /etc/resolv.conf (Go หา DNS จากไฟล์นี้ · แบบเดียวกับ Claude Code บนรถ)
 *   - userspace mode: การเชื่อมเข้ามาที่ IP tailnet พอร์ต N ถูกส่งต่อไป 127.0.0.1:N → ใช้พอร์ต {@link WebDash#PORT_REMOTE} (8089)
 *     ซึ่ง WebDash ถือเป็น "ระยะไกล" (ไม่ได้สิทธิ์ local) · URL ในแอป iPhone: http://&lt;ip tailnet ของรถ&gt;:8089
 *   - adb ผ่าน tailnet ได้ด้วย (tailnet:5555 → adbd ของรถ) → ลงแอป/แก้ระบบจากที่ไหนก็ได้: tools/deploy_car.sh &lt;IP tailnet&gt;
 *   - เฝ้าทุก 5 นาที: tailscaled ตาย (Termux ถูกฆ่า) → เปิดใหม่ (เฉพาะเมื่อเปิดสวิตช์ ts_on)
 * ติดตั้ง/ล็อกอินจากคอม:  am broadcast -n com.geely.ex2.tools/com.oakhen.ex2dev.VhalProbe --es ts install|start|login|status|off
 */
final class TailscaleCar {
    static final String TAG = "EX2Tailscale";
    static final String K_ON = "ts_on";
    private static final String D = "$HOME/.tailscale";
    private static final String SOCK = D + "/tailscaled.sock";
    private static final String TS = "proot -b $PREFIX/etc/resolv.conf:/etc/resolv.conf " + D + "/bin/tailscale --socket=" + SOCK;
    private static final long WATCH_MS = 5 * 60 * 1000;
    private static Handler sH;
    private static volatile String sLastUrl;

    private TailscaleCar() {}

    static boolean enabled(Context c) { return Prefs.of(c).getBoolean(K_ON, false); }
    static String lastLoginUrl() { return sLastUrl; }

    private static synchronized Handler h() {
        if (sH == null) { HandlerThread t = new HandlerThread("ex2-tailscale", android.os.Process.THREAD_PRIORITY_BACKGROUND); t.start(); sH = new Handler(t.getLooper()); }
        return sH;
    }

    /** โหลด binary ล่าสุด (ไม่ต้องใช้ root) · คืนผลสั้น ๆ */
    static String install(Context c) {
        String s = "set -e; mkdir -p " + D + "/bin " + D + "/state; cd " + D + ";"
                + " command -v proot >/dev/null || pkg install -y proot >/dev/null 2>&1;"
                + " F=$(curl -fsSL 'https://pkgs.tailscale.com/stable/?mode=json' | grep -o 'tailscale_[0-9.]*_arm64\\.tgz' | head -1);"
                + " [ -n \"$F\" ] || { echo 'ERR no tarball'; exit 1; };"
                + " curl -fsSL \"https://pkgs.tailscale.com/stable/$F\" -o ts.tgz; tar xzf ts.tgz;"
                + " cp tailscale_*/tailscale tailscale_*/tailscaled bin/; chmod 755 bin/*; rm -rf ts.tgz tailscale_*/;"
                + " echo OK $F; " + D + "/bin/tailscale version | head -1";
        TermuxRun.Result r = TermuxRun.run(c, s, null, 240000);
        Log.i(TAG, "install → " + r + "\n" + r.out);
        return r.out == null ? String.valueOf(r) : r.out.trim();
    }

    /** เปิด tailscaled ถ้ายังไม่รัน (idempotent) */
    static String start(Context c) {
        String s = "cd " + D + " 2>/dev/null || { echo 'ERR not installed'; exit 1; };"
                // pidfile (ห้ามใช้ ps|grep — ข้อความสคริปต์นี้เองมีคำว่า bin/tailscaled ทำให้เจอตัวเอง)
                +  " if ! { [ -f ts.pid ] && kill -0 $(cat ts.pid) 2>/dev/null; }; then"
                + " nohup proot -b $PREFIX/etc/resolv.conf:/etc/resolv.conf " + D + "/bin/tailscaled --tun=userspace-networking"
                + " --statedir=" + D + "/state --socket=" + SOCK + " --port=41641 >" + D + "/tailscaled.log 2>&1 & echo $! > ts.pid; sleep 5; echo started; else echo running; fi;"
                + " " + TS + " status --peers=false 2>&1 | head -3";
        TermuxRun.Result r = TermuxRun.run(c, s, null, 60000);
        Log.i(TAG, "start → " + r + "\n" + r.out);
        return r.out == null ? String.valueOf(r) : r.out.trim();
    }

    private static final Pattern URL = Pattern.compile("https://login\\.tailscale\\.com/\\S+");

    /** ขอเข้าร่วม tailnet → คืนลิงก์ล็อกอิน (ผู้ใช้เปิดบนมือถือแล้วกดยืนยัน) หรือสถานะถ้าล็อกอินแล้ว */
    static String login(Context c) {
        start(c);
        String s = TS + " up --hostname=geely-ex2 --accept-dns=false --timeout=25s 2>&1 | head -20; " + TS + " ip -4 2>&1 | head -1";
        TermuxRun.Result r = TermuxRun.run(c, s, null, 60000);
        String out = r.out == null ? "" : r.out;
        Matcher m = URL.matcher(out);
        if (m.find()) sLastUrl = m.group();
        Log.i(TAG, "login → " + (sLastUrl != null ? "url " + sLastUrl : out.trim()));
        return out.trim();
    }

    static String status(Context c) {
        TermuxRun.Result r = TermuxRun.run(c, TS + " status --peers=false 2>&1 | head -4; " + TS + " ip -4 2>&1 | head -1", null, 30000);
        return r.out == null ? String.valueOf(r) : r.out.trim();
    }

    static void setEnabled(Context c, boolean on) {
        Prefs.of(c).edit().putBoolean(K_ON, on).apply();
        if (on) boot(c);
        else TermuxRun.run(c, "cd " + D + " && [ -f ts.pid ] && kill $(cat ts.pid) 2>/dev/null; rm -f " + D + "/ts.pid; echo stopped", null, 20000);
    }

    /** DevService: เปิดสวิตช์ไว้ → เปิด tailscaled + เฝ้าทุก 5 นาที (ไม่บล็อกเธรดผู้เรียก) */
    static void boot(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (!enabled(app)) return;
        h().removeCallbacksAndMessages(null);
        h().postDelayed(new Runnable() {
            public void run() {
                if (!enabled(app)) return;
                try { start(app); } catch (Throwable t) { Log.w(TAG, "watch", t); }
                h().postDelayed(this, WATCH_MS);
            }
        }, 20000);
    }
}
