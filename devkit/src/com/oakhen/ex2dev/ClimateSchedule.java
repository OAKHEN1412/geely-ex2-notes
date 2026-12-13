package com.oakhen.ex2dev;

import android.app.AlarmManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * ตั้งเวลาเปิดแอร์ล่วงหน้า (สูงสุด 4 รายการ: เวลา, วันในสัปดาห์, อุณหภูมิ, พัดลม, นาที) → ClimateKeeper PRECOOL
 * ใช้ AlarmManager แบบ OnAlarmListener (API 24+) → ไม่ต้องมี receiver ใน manifest · ตั้งใหม่ทุกครั้งที่ DevService เริ่ม (หลังรีบูต)
 * และเมื่อเวลา/โซนเวลาเปลี่ยน (TimeKeeper ตั้งโซนไทยหลังบูต) หรือจอตื่น
 * ⚠️ จอรถหลับ/ไฟตัดตอนดับรถ → ปลุกอาจพลาด · ตอนจอตื่น/บริการเริ่ม/ตั้งปลุกใหม่ เช็ก "รอบที่ถึงกำหนดแต่ยังไม่ได้ทำ" (ClimateDue)
 * แล้วทำให้ ถ้าเลยมาไม่เกิน 10 นาที · เลยกว่านั้น = ข้าม ไม่เปิดแอร์ย้อนหลัง · เวลาที่จัดการล่าสุดเก็บใน K_DONE (กันทำซ้ำ)
 */
final class ClimateSchedule {
    static final String TAG = ClimateKeeper.TAG;
    static final String K_LIST = "clim_sched", K_DONE = "clim_sched_done";
    static final int MAX = 4;
    static final long LATE_MS = 10 * 60 * 1000;
    static final String[] DAY_SHORT = {"อา", "จ", "อ", "พ", "พฤ", "ศ", "ส"};   // บิต 0 = อาทิตย์ (Calendar.SUNDAY = 1)

    static final class Item {
        boolean on = true;
        int h = 7, m = 30;
        int days = 0x3E;          // จ–ศ
        float temp = ClimateKeeper.DEF_TEMP;
        int fan;                  // 0 = ไม่ปรับ
        int min = 15;

        JSONObject json() throws Exception {
            return new JSONObject().put("on", on).put("h", h).put("m", m).put("days", days).put("temp", (double) temp).put("fan", fan).put("min", min);
        }

        static Item parse(JSONObject j) {
            Item i = new Item();
            i.on = j.optBoolean("on", true);
            i.h = clamp(j.optInt("h", 7), 0, 23);
            i.m = clamp(j.optInt("m", 30), 0, 59);
            i.days = j.optInt("days", 0x7F) & 0x7F;
            i.temp = ClimateKeeper.clampTemp((float) j.optDouble("temp", ClimateKeeper.DEF_TEMP));
            i.fan = clamp(j.optInt("fan", 0), 0, 7);
            i.min = clamp(j.optInt("min", 15), 1, ClimateKeeper.MAX_PRE_MIN);
            return i;
        }

        String timeText() { return String.format(Locale.US, "%02d:%02d", h, m); }

        String daysText() {
            if (days == 0x7F || days == 0) return "ทุกวัน";
            if (days == 0x3E) return "จันทร์–ศุกร์";
            if (days == 0x41) return "เสาร์–อาทิตย์";
            StringBuilder b = new StringBuilder();
            for (int d = 1; d <= 7; d++) {   // เริ่มจันทร์
                int bit = d % 7;
                if ((days & (1 << bit)) != 0) { if (b.length() > 0) b.append(' '); b.append(DAY_SHORT[bit]); }
            }
            return b.toString();
        }

        String detailText() {
            return ClimateKeeper.fmtT(temp) + "° · " + (fan == 0 ? "พัดลมเดิม" : "พัดลม " + fan) + " · " + min + " นาที";
        }

        /** เวลาครั้งถัดไปหลัง after (ms) */
        long next(long after) {
            Calendar c = Calendar.getInstance();
            c.setTimeInMillis(after);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            c.set(Calendar.HOUR_OF_DAY, h);
            c.set(Calendar.MINUTE, m);
            for (int i = 0; i < 8; i++) {
                int bit = c.get(Calendar.DAY_OF_WEEK) - 1;
                if (c.getTimeInMillis() > after && (days == 0 || (days & (1 << bit)) != 0)) return c.getTimeInMillis();
                c.add(Calendar.DAY_OF_MONTH, 1);
                c.set(Calendar.HOUR_OF_DAY, h);
                c.set(Calendar.MINUTE, m);
            }
            return Long.MAX_VALUE;
        }
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static AlarmManager.OnAlarmListener sListener;
    private static boolean sReceiver;

    private ClimateSchedule() {}

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    static List<Item> load(Context c) {
        List<Item> out = new ArrayList<Item>();
        try {
            JSONArray a = new JSONArray(Prefs.of(c).getString(K_LIST, "[]"));
            for (int i = 0; i < a.length() && out.size() < MAX; i++) out.add(Item.parse(a.getJSONObject(i)));
        } catch (Throwable t) { Log.w(TAG, "load schedule", t); }
        return out;
    }

    static JSONArray toJson(List<Item> list) {
        JSONArray a = new JSONArray();
        try { for (Item i : list) a.put(i.json()); } catch (Throwable ignored) {}
        return a;
    }

    /** บันทึก (ตัดเกิน MAX) แล้วตั้งปลุกใหม่ */
    static void save(Context c, List<Item> list) {
        while (list.size() > MAX) list.remove(list.size() - 1);
        Prefs.of(c).edit().putString(K_LIST, toJson(list).toString()).putLong(K_DONE, System.currentTimeMillis()).apply();   // แก้ตารางไม่ให้ไปทำรอบที่ผ่านมาแล้วย้อนหลัง
        arm(c);
    }

    /** ครั้งถัดไปของทุกรายการที่เปิด · ไม่มี = 0 */
    static long nextAt(Context c) {
        long now = System.currentTimeMillis(), best = Long.MAX_VALUE;
        for (Item i : load(c)) if (i.on) best = Math.min(best, i.next(now));
        return best == Long.MAX_VALUE ? 0 : best;
    }

    static String nextText(Context c) {
        long t = nextAt(c);
        if (t == 0) return "ไม่มีเวลาที่เปิดไว้";
        Calendar k = Calendar.getInstance();
        k.setTimeInMillis(t);
        Calendar today = Calendar.getInstance();
        String day = k.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) && k.get(Calendar.YEAR) == today.get(Calendar.YEAR)
                ? "วันนี้" : "วัน" + DAY_SHORT[k.get(Calendar.DAY_OF_WEEK) - 1] + ".";
        return String.format(Locale.US, "ครั้งถัดไป %s %02d:%02d", day, k.get(Calendar.HOUR_OF_DAY), k.get(Calendar.MINUTE));
    }

    /** ตั้งปลุกครั้งถัดไป (ยกเลิกของเดิมก่อน) · เรียกได้ทุกเธรด */
    static void arm(Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(() -> arm(app)); return; }
        registerTimeReceiver(app);
        catchUp(app);
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        if (sListener != null) { try { am.cancel(sListener); } catch (Throwable ignored) {} sListener = null; }
        long now = System.currentTimeMillis(), best = Long.MAX_VALUE;
        Item bestItem = null;
        for (Item i : load(app)) {
            if (!i.on) continue;
            long t = i.next(now);
            if (t < best) { best = t; bestItem = i; }
        }
        if (bestItem == null) { Log.i(TAG, "ไม่มีตารางแอร์ที่เปิด"); return; }
        final long planned = best;
        final Item item = bestItem;
        sListener = () -> fire(app, planned, item);
        try {
            am.setExact(AlarmManager.RTC_WAKEUP, planned, "ex2-climate", sListener, MAIN);
            Log.i(TAG, "ตั้งปลุกแอร์ " + new java.util.Date(planned));
        } catch (Throwable t) { Log.e(TAG, "setExact", t); }
    }

    /** เช็กรอบที่ถึงกำหนดแต่ยังไม่ได้ทำ (จอหลับตอนถึงเวลา/ปลุกพลาด) ภายใน LATE_MS แล้วทำให้ · ปลอดภัยที่จะเรียกซ้ำ (K_DONE กันซ้ำ) */
    private static void catchUp(Context app) {
        long now = System.currentTimeMillis();
        long done = Prefs.of(app).getLong(K_DONE, 0);
        if (done == 0 || done > now) done = now - LATE_MS;   // ครั้งแรก/นาฬิกาถอย → ดูย้อนไม่เกิน grace
        List<Item> list = load(app);
        int n = list.size();
        int[] hs = new int[n], ms = new int[n], days = new int[n];
        boolean[] on = new boolean[n];
        for (int i = 0; i < n; i++) { Item it = list.get(i); hs[i] = it.h; ms[i] = it.m; days[i] = it.days; on[i] = it.on; }
        int[] idx = {-1};
        long t = ClimateDue.missed(hs, ms, days, on, done, now, LATE_MS, idx);
        Prefs.of(app).edit().putLong(K_DONE, now).apply();
        if (t == 0 || idx[0] < 0) return;
        Log.i(TAG, "ตารางแอร์ " + list.get(idx[0]).timeText() + " ถึงกำหนดไปแล้ว " + (now - t) / 1000 + " วิ (จอหลับ/ปลุกพลาด) → ทำย้อนหลัง");
        run(app, list.get(idx[0]));
    }

    private static void run(final Context app, final Item item) {
        final String why = "ตามเวลา " + item.timeText();
        Vhal.thread().post(() -> {
            Integer g = Vhal.getInt(app, TripLog.GEAR, TripLog.GLOBAL);
            if (g != null && g != 0 && g != ClimateKeeper.GEAR_P) { android.util.Log.i(ClimateKeeper.TAG, "ตารางแอร์ " + item.timeText() + " ข้าม — กำลังขับ (เกียร์ " + g + ")"); return; }
            String r = ClimateKeeper.start(app, ClimateKeeper.MODE_PRECOOL, item.temp, item.fan, item.min, why);
            if (r.startsWith("⚠️")) ClimateKeeper.onEvent("⚠️ ตารางแอร์ " + item.timeText() + " ทำไม่ได้: " + r.substring(2).trim());
        });
    }

    private static void fire(final Context app, long planned, final Item item) {
        sListener = null;
        long now = System.currentTimeMillis();
        long late = now - planned;
        if (planned <= Prefs.of(app).getLong(K_DONE, 0)) {
            Log.i(TAG, "ตารางแอร์ " + item.timeText() + " จัดการไปแล้ว (catch-up ตอนจอตื่น) → ไม่ทำซ้ำ");
        } else if (late > LATE_MS) {
            Log.i(TAG, "ตารางแอร์ " + item.timeText() + " มาช้า " + late / 1000 + " วิ → ข้าม");
        } else {
            run(app, item);
        }
        Prefs.of(app).edit().putLong(K_DONE, Math.max(now, planned)).apply();
        // ครั้งถัดไปนับจากหลังนาทีนี้ กันยิงซ้ำ
        MAIN.postDelayed(() -> arm(app), Math.max(0, planned + 61000 - System.currentTimeMillis()));
    }

    private static void registerTimeReceiver(final Context app) {
        if (sReceiver) return;
        sReceiver = true;
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_SCREEN_ON);
        try {
            app.registerReceiver(new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) { arm(app); }
            }, f);
        } catch (Throwable t) { Log.w(TAG, "time receiver", t); }
    }
}
