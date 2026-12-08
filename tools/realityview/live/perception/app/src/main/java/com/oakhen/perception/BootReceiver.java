package com.oakhen.perception;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** BOOT_COMPLETED / app updated -> start the foreground service */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = i == null ? null : i.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        try { c.startForegroundService(new Intent(c, PerceptionService.class)); }
        catch (Throwable t) { Log.w("Perception", "boot start failed", t); }
    }
}
