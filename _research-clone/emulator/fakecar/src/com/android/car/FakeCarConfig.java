package com.android.car;

import android.car.carconfig.ICarConfigCallback;
import android.car.carconfig.ICarConfigObserver;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

/**
 * ECarX "car_config" service (ICarConfigObserver) - the adaptapi asks it whether a function is usable.
 * isConfigFunctionSupported -> FunctionStatus ordinal: 0 active, 1 notactive, 2 notavailable, 3 error.
 * Default here: every function is active, no supported-value list. Override per function with
 *   am broadcast -n com.android.car/.Ctl -a ex2.fake.FUNC --es func 0x2f010200 --ei status 2 [--es values 0x2f010200,0x2f010201]
 */
final class FakeCarConfig extends ICarConfigObserver.Stub {
    static final String TAG = "FakeCar";
    final Map<Integer, Integer> status = new HashMap<Integer, Integer>();
    final Map<Integer, int[]> values = new HashMap<Integer, int[]>();

    @Override
    public int isConfigFunctionSupported(int prop, int zone, int operator) {
        Integer s;
        synchronized (this) { s = status.get(prop); }
        int r = s == null ? 0 : s;
        Log.d(TAG, "car_config.isConfigFunctionSupported " + PropertyStore.hex(prop) + " zone " + PropertyStore.hex(zone) + " -> " + r);
        return r;
    }

    @Override
    public int[] getConfigSupportedFunctionValue(int prop) {
        int[] v;
        synchronized (this) { v = values.get(prop); }
        Log.d(TAG, "car_config.getConfigSupportedFunctionValue " + PropertyStore.hex(prop) + " -> " + (v == null ? "[]" : v.length + " values"));
        return v == null ? new int[0] : v;
    }

    @Override public void registerCarConfigCallback(ICarConfigCallback cb, int prop) { }
    @Override public void unregisterCarConfigCallback(ICarConfigCallback cb) { }

    @Override
    public int getInfoFromConfigFile(int cmd) {
        Log.d(TAG, "car_config.getInfoFromConfigFile " + cmd + " -> 0");
        return 0;
    }

    @Override public void updateMediaStatus(int status) { }
    @Override public void updatePhoneStatus(int status) { }
}
