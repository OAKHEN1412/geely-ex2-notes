package com.android.car;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Explicit-component entry for the adb channel (am broadcast -n com.android.car/.Ctl -a ex2.fake.*) and boot start.
 * Starts the fake CarService when it is not running yet, then hands the command over.
 */
public class Ctl extends BroadcastReceiver {
    static final String[] ACTIONS = {"ex2.fake.SET", "ex2.fake.GET", "ex2.fake.KEY", "ex2.fake.FUNC", "ex2.fake.RESET"};

    @Override
    public void onReceive(Context c, final Intent i) {
        CarService s = CarService.sInstance;
        if (s == null) {
            try {
                c.startService(new Intent(c, CarService.class));
            } catch (Throwable t) {
                Log.e(CarService.TAG, "cannot start CarService: " + t);
            }
            if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
            final PendingResult pr = goAsync();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                public void run() {
                    CarService s2 = CarService.sInstance;
                    if (s2 != null) s2.handle(i); else Log.e(CarService.TAG, "CarService did not start - command dropped");
                    pr.finish();
                }
            }, 500);
            return;
        }
        if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) s.handle(i);
    }
}
