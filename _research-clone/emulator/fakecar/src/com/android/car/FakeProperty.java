package com.android.car;

import android.car.hardware.CarPropertyConfig;
import android.car.hardware.CarPropertyValue;
import android.car.hardware.property.CarPropertyEvent;
import android.car.hardware.property.ICarProperty;
import android.car.hardware.property.ICarPropertyEventListener;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ICarProperty of the fake car ("property" and the other property-backed car services).
 * Same AIDL as the car's android.car.jar: registerListener=1 unregisterListener=2 getPropertyList=3 getProperty=4 setProperty=5.
 * Behaviour copied from what was observed on the real IHU629G:
 *   - set on a wrong area / unknown property does NOT throw, it is silently dropped (logged here as W)
 *   - registerListener answers with the current value(s) right away
 */
final class FakeProperty extends ICarProperty.Stub {
    static final String TAG = "FakeCar";
    private final PropertyStore mStore;
    private final Map<Integer, ArrayList<ICarPropertyEventListener>> mListeners = new HashMap<Integer, ArrayList<ICarPropertyEventListener>>();
    private List<CarPropertyConfig> mConfigs;

    FakeProperty(PropertyStore store) { mStore = store; }

    private static String who() { return "uid " + Binder.getCallingUid() + " pid " + Binder.getCallingPid(); }

    @Override
    public synchronized List<CarPropertyConfig> getPropertyList() {
        if (mConfigs == null) mConfigs = mStore.configs();
        Log.i(TAG, "getPropertyList -> " + mConfigs.size() + " (" + who() + ")");
        return mConfigs;
    }

    @Override
    public CarPropertyValue getProperty(int prop, int area) {
        PropertyStore.Prop p = mStore.props.get(prop);
        Integer a = mStore.resolveArea(p, area);
        if (a == null) {
            Log.w(TAG, "get " + mStore.describe(prop) + " area " + PropertyStore.hex(area) + " -> null: no such area (areas "
                    + PropertyStore.areasText(p) + ") " + who());
            return null;
        }
        CarPropertyValue<?> v = mStore.value(prop, a);
        if (v == null) {
            Log.w(TAG, "get " + mStore.describe(prop) + " area " + PropertyStore.hex(area) + " -> null (" + who() + ")");
            return null;
        }
        Log.d(TAG, "get " + mStore.describe(prop) + " area " + PropertyStore.hex(area) + " -> " + PropertyStore.show(v.getValue()));
        // answer with the area the client asked for (global properties are stored under 0)
        return new CarPropertyValue<Object>(prop, p != null && p.global() ? 0 : a, v.getStatus(), v.getTimestamp(), v.getValue());
    }

    @Override
    public void setProperty(CarPropertyValue value) {
        int prop = value.getPropertyId(), area = value.getAreaId();
        Object v = value.getValue();
        PropertyStore.Prop p = mStore.props.get(prop);
        if (p != null) {
            Object c = PropertyStore.coerce(p.type, v);
            if (c != v) Log.w(TAG, "set " + mStore.describe(prop) + ": client sent " + (v == null ? "null" : v.getClass().getSimpleName())
                    + " for a [" + p.type + "] property - converted");
            v = c;
        }
        String why = mStore.rejectReason(p, area, v);
        if (why != null) {
            Log.w(TAG, "set " + mStore.describe(prop) + " area " + PropertyStore.hex(area) + " = " + PropertyStore.show(v)
                    + " IGNORED: " + why + " (" + who() + ")");
            return;                                   // like the car: no exception, no effect
        }
        int a = p.global() ? 0 : area;
        Object stored = mStore.react(prop, a, v);
        Log.i(TAG, "set " + mStore.describe(prop) + " area " + PropertyStore.hex(area) + " = " + PropertyStore.show(v)
                + (stored == v ? "" : stored == null ? "  [rule: no change]" : "  [rule: car value becomes " + PropertyStore.show(stored) + "]")
                + " (" + who() + ")");
        if (stored == null) return;
        mStore.put(prop, a, stored, "client " + who());
        dispatch(prop, a);
    }

    @Override
    public void registerListener(int prop, float rate, ICarPropertyEventListener listener) {
        if (listener == null) return;
        final IBinder b = listener.asBinder();
        synchronized (mListeners) {
            ArrayList<ICarPropertyEventListener> l = mListeners.get(prop);
            if (l == null) { l = new ArrayList<ICarPropertyEventListener>(); mListeners.put(prop, l); }
            boolean have = false;
            for (ICarPropertyEventListener x : l) if (x.asBinder() == b) have = true;
            if (!have) {
                l.add(listener);
                try {
                    b.linkToDeath(new IBinder.DeathRecipient() {
                        public void binderDied() { removeEverywhere(b); }
                    }, 0);
                } catch (RemoteException ignored) { }
            }
        }
        Log.i(TAG, "registerListener " + mStore.describe(prop) + " rate " + rate + " (" + who() + ")");
        // current value(s) straight away, to the new listener only
        PropertyStore.Prop p = mStore.props.get(prop);
        int[] areas = p == null || p.global() ? new int[]{0} : p.areas;
        List<CarPropertyEvent> ev = new ArrayList<CarPropertyEvent>();
        for (int a : areas) {
            CarPropertyValue<?> v = mStore.value(prop, a);
            if (v != null) ev.add(new CarPropertyEvent(0, v));
        }
        if (!ev.isEmpty()) {
            try { listener.onEvent(ev); } catch (RemoteException ignored) { }
        }
    }

    @Override
    public void unregisterListener(int prop, ICarPropertyEventListener listener) {
        if (listener == null) return;
        synchronized (mListeners) {
            ArrayList<ICarPropertyEventListener> l = mListeners.get(prop);
            if (l != null) for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).asBinder() == listener.asBinder()) l.remove(i);
        }
        Log.i(TAG, "unregisterListener " + mStore.describe(prop));
    }

    private void removeEverywhere(IBinder b) {
        synchronized (mListeners) {
            for (ArrayList<ICarPropertyEventListener> l : mListeners.values())
                for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).asBinder() == b) l.remove(i);
        }
        Log.i(TAG, "a client died - its listeners are removed");
    }

    /** send the current value of prop/area to everyone listening on prop; returns how many listeners got it */
    int dispatch(int prop, int area) {
        CarPropertyValue<?> v = mStore.value(prop, area);
        if (v == null) return 0;
        List<ICarPropertyEventListener> copy;
        synchronized (mListeners) {
            ArrayList<ICarPropertyEventListener> l = mListeners.get(prop);
            if (l == null || l.isEmpty()) return 0;
            copy = new ArrayList<ICarPropertyEventListener>(l);
        }
        List<CarPropertyEvent> ev = Collections.singletonList(new CarPropertyEvent(0, v));
        int n = 0;
        for (ICarPropertyEventListener x : copy) {
            try { x.onEvent(ev); n++; } catch (RemoteException ignored) { }
        }
        return n;
    }

    String listenersText() {
        StringBuilder b = new StringBuilder();
        synchronized (mListeners) {
            for (Map.Entry<Integer, ArrayList<ICarPropertyEventListener>> e : mListeners.entrySet())
                if (!e.getValue().isEmpty()) b.append("  ").append(mStore.describe(e.getKey())).append(" x").append(e.getValue().size()).append('\n');
        }
        return b.toString();
    }
}
