package com.oakhen.ex2dev;

import android.content.Context;
import android.util.Log;

import java.util.Locale;

/**
 * เตือนแบตต่ำ: แบต ≤ เกณฑ์ (ค่าเริ่ม 20%) → ฟองข้อความบนจอ แตะ = นำทางไปที่ชาร์จใกล้สุด
 * เตือนครั้งเดียวต่อการลงต่ำกว่าเกณฑ์ · ชาร์จกลับเกินเกณฑ์ +5% แล้วค่อยเตือนใหม่ · เรียกจาก TripLog.tick (ทุก 5 วิตอนจอเปิด)
 */
final class LowBattery {
    static final String K_ON = "lowbat_on", K_PCT = "lowbat_pct";
    static final int DEF_PCT = 20;
    private static boolean sAlerted;

    private LowBattery() {}

    static int threshold(Context c) { return Prefs.of(c).getInt(K_PCT, DEF_PCT); }

    static void check(final Context app, double soc) {
        if (!Prefs.get(app, K_ON, true)) return;
        int th = threshold(app);
        if (soc >= th + 5) { sAlerted = false; return; }
        if (soc > th || sAlerted) return;
        sAlerted = true;
        try { Notify.lowBattery(app, soc, th); } catch (Throwable t) { Log.w("EX2LowBat", "notify", t); }
        Log.i("EX2LowBat", "แบต " + soc + "% ≤ " + th + "% → เตือน");
        VoiceCmd.showAction(app, String.format(Locale.US, "🔋 แบตเหลือ %.0f%% · แตะเพื่อนำทางไปที่ชาร์จใกล้สุด", soc), 60000,
                () -> new Thread(() -> VoiceCmd.show(app, NavHelper.toNearestCharger(app), 8000), "ex2-lowbat").start());
    }
}
