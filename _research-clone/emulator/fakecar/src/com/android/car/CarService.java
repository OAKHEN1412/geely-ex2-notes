package com.android.car;

import android.app.Service;
import android.car.ICar;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.util.Log;

import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.HashMap;
import java.util.Map;

/**
 * FAKE com.android.car/.CarService for the EX2_A9 emulator - stands in for the real ECarX CarService so that the car's own
 * client jars (android.car.jar, AdapterAPI*.jar) talk to an in-memory car instead of VHAL -> MCU -> CAN.
 *
 * What the ECarX android.car.Car needs (see ../NOTES.md):
 *   - ServiceManager "car_service" -> ICar          (Car.createCar(Context) polls it for 5 s)
 *   - bindService(action android.car.ICar, package com.android.car) -> ICar
 *   - ICar.getCarService("property") -> ICarProperty, ("car_config") -> ICarConfigObserver, ("audio") -> anything non-null
 *
 * adb channel (works with or without -n com.android.car/.Ctl once the service runs):
 *   am broadcast -a ex2.fake.SET --es prop 0x11400401 --es value 2 [--es area 0x0] [--es type I|F|B|S]
 *   am broadcast -a ex2.fake.KEY --es key left|right|up|down|voice [--ei hold 100]   (pressed, released after `hold` ms)
 *   am broadcast -a ex2.fake.GET --es prop 0x15200505
 *   am broadcast -a ex2.fake.FUNC --es func 0x2f010200 --ei status 0 [--es values a,b,c]
 *   am broadcast -a ex2.fake.RESET
 *   dumpsys activity service com.android.car/.CarService [all]
 */
public class CarService extends Service {
    static final String TAG = "FakeCar";
    static volatile CarService sInstance;

    PropertyStore mStore;
    FakeProperty mProperty;
    FakeCarConfig mConfig;
    private ICarImpl mCar;
    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final Map<String, IBinder> mGeneric = new HashMap<String, IBinder>();
    private BroadcastReceiver mReceiver;

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            mStore = PropertyStore.load(getAssets().open("props.tsv"));
        } catch (Exception e) {
            throw new RuntimeException("props.tsv", e);
        }
        try {
            mStore.loadRules(getAssets().open("rules.tsv"));
        } catch (Exception e) {
            Log.w(TAG, "rules.tsv: " + e);
        }
        mProperty = new FakeProperty(mStore);
        mConfig = new FakeCarConfig();
        mCar = new ICarImpl();
        sInstance = this;
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            sm.getMethod("addService", String.class, IBinder.class).invoke(null, "car_service", mCar);
            Log.i(TAG, "FAKE CarService up: car_service registered, " + mStore.props.size() + " properties");
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            Log.e(TAG, "cannot register car_service (SELinux enforcing? run emu_setup.sh): " + c);
        }
        IntentFilter f = new IntentFilter();
        for (String a : Ctl.ACTIONS) f.addAction(a);
        mReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { handle(i); }
        };
        registerReceiver(mReceiver, f);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    @Override public IBinder onBind(Intent intent) { return mCar; }

    @Override
    public void onDestroy() {
        if (mReceiver != null) unregisterReceiver(mReceiver);
        sInstance = null;
        super.onDestroy();
    }

    private final class ICarImpl extends ICar.Stub {
        @Override public void setCarServiceHelper(IBinder helper) { }

        @Override
        public IBinder getCarService(String name) {
            IBinder b;
            if ("property".equals(name) || "hvac".equals(name) || "cabin".equals(name) || "info".equals(name)
                    || "sensor".equals(name) || "vendor_extension".equals(name)) {
                b = mProperty;
            } else if ("car_config".equals(name)) {
                b = mConfig;
            } else {
                synchronized (mGeneric) {
                    b = mGeneric.get(name);
                    if (b == null) { b = new GenericBinder(name); mGeneric.put(name, b); }
                }
            }
            Log.i(TAG, "getCarService(" + name + ") -> " + b.getClass().getSimpleName() + " (uid " + Binder.getCallingUid() + " pid " + Binder.getCallingPid() + ")");
            return b;
        }

        @Override public int getCarConnectionType() { return 5; }   // CONNECTION_TYPE_EMBEDDED
    }

    /** Any car service we do not model (audio, power, ...): every call succeeds and returns 0 / false / null / empty. */
    static final class GenericBinder extends Binder {
        final String name;
        GenericBinder(String name) { this.name = name; }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            if (code == INTERFACE_TRANSACTION) { if (reply != null) reply.writeString("fake." + name); return true; }
            Log.d(TAG, "stub service '" + name + "' transaction " + code + " -> 0");
            if (reply != null) { reply.writeNoException(); reply.writeInt(0); }
            return true;
        }
    }

    // ---------------------------------------------------------------- adb control

    static int num(Intent i, String key, int def) {
        Object o = i.getExtras() == null ? null : i.getExtras().get(key);
        if (o == null) return def;
        if (o instanceof Number) return ((Number) o).intValue();
        return (int) (long) Long.decode(o.toString().trim());
    }

    static String str(Intent i, String key) {
        Object o = i.getExtras() == null ? null : i.getExtras().get(key);
        return o == null ? null : o.toString();
    }

    /** type letter for a property that is not in the car's list: from the VHAL id bits 0x00ff0000 */
    static String typeOf(int prop) {
        switch (prop & 0x00ff0000) {
            case 0x00100000: return "S";
            case 0x00200000: return "B";
            case 0x00410000: return "AI";
            case 0x00510000: return "AL";
            case 0x00600000: return "F";
            case 0x00700000: return "Y";
            default: return "I";
        }
    }

    /** steering-wheel key name / app-side id (0x4102xxxx) -> raw MCU key property the car really reports */
    static int keyProp(String name, int prop) {
        if (name != null) {
            name = name.trim().toLowerCase();
            if (name.equals("left")) return 0x2140a642;      // app 0x41020400  MCU_KEY_CODE_PLAY_PREVIOUS
            if (name.equals("right")) return 0x2140a643;     // app 0x41020200  MCU_KEY_CODE_PLAY_NEXT
            if (name.equals("up")) return 0x2140a640;        // app 0x41020100  MCU_KEY_CODE_VOLUME_INCREASE
            if (name.equals("down")) return 0x2140a641;      // app 0x41020300  MCU_KEY_CODE_VOLUME_DECREASE
            if (name.equals("voice")) return 0x2140a635;     // app 0x41020500  MCU_KEY_CODE_VOICE_CTRL
            return 0;
        }
        switch (prop) {
            case 0x41020400: return 0x2140a642;
            case 0x41020200: return 0x2140a643;
            case 0x41020100: return 0x2140a640;
            case 0x41020300: return 0x2140a641;
            case 0x41020500: return 0x2140a635;
            default: return prop;
        }
    }

    /** store + notify listeners; no access/range checks (this is the "car side"). returns a line for the log */
    String inject(int prop, Integer areaOrNull, String text, String typeOverride) {
        PropertyStore.Prop p = mStore.props.get(prop);
        String type = typeOverride != null ? typeOverride.toUpperCase() : p != null ? p.type : typeOf(prop);
        Object v = PropertyStore.parse(type, text);
        int area = areaOrNull != null ? areaOrNull : (p == null || p.global() ? 0 : p.areas[0]);
        if (p != null && p.global()) area = 0;
        mStore.put(prop, area, v, "adb");
        int n = mProperty.dispatch(prop, area);
        return "inject " + mStore.describe(prop) + " area " + PropertyStore.hex(area) + " = " + PropertyStore.show(v) + " -> " + n + " listener(s)";
    }

    void handle(Intent i) {
        String a = i.getAction();
        try {
            if ("ex2.fake.SET".equals(a)) {
                int prop = num(i, "prop", 0);
                String area = str(i, "area"), value = str(i, "value");
                if (value == null) { Log.w(TAG, "SET needs --es prop <id> --es value <v>"); return; }
                Log.i(TAG, inject(prop, area == null ? null : (Integer) (int) (long) Long.decode(area.trim()), value, str(i, "type")));
            } else if ("ex2.fake.KEY".equals(a)) {
                final int prop = keyProp(str(i, "key"), num(i, "prop", 0));
                if (prop == 0) { Log.w(TAG, "KEY needs --es key left|right|up|down|voice  or  --es prop <id>"); return; }
                int hold = num(i, "hold", 100);
                // raw MCU key coding seen through the car's adaptapi: 1 = pressed (app sees 1), 3 = released (app sees 2)
                Log.i(TAG, "key down: " + inject(prop, 0, "1", "I"));
                mMain.postDelayed(new Runnable() {
                    public void run() { Log.i(TAG, "key up:   " + inject(prop, 0, "3", "I")); }
                }, hold);
            } else if ("ex2.fake.GET".equals(a)) {
                int prop = num(i, "prop", 0);
                PropertyStore.Prop p = mStore.props.get(prop);
                int[] areas = p == null || p.global() ? new int[]{0} : p.areas;
                for (int ar : areas)
                    Log.i(TAG, "value " + mStore.describe(prop) + " area " + PropertyStore.hex(ar) + " = " + PropertyStore.show(mStore.get(prop, ar)));
            } else if ("ex2.fake.FUNC".equals(a)) {
                int func = num(i, "func", 0);
                synchronized (mConfig) {
                    if (i.hasExtra("status")) mConfig.status.put(func, num(i, "status", 0));
                    String vs = str(i, "values");
                    if (vs != null) {
                        String[] parts = vs.trim().length() == 0 ? new String[0] : vs.split(",");
                        int[] arr = new int[parts.length];
                        for (int k = 0; k < parts.length; k++) arr[k] = (int) (long) Long.decode(parts[k].trim());
                        mConfig.values.put(func, arr);
                    }
                }
                Log.i(TAG, "car_config function " + PropertyStore.hex(func) + " updated");
            } else if ("ex2.fake.RESET".equals(a)) {
                mStore.reset();
                Log.i(TAG, "all values back to defaults");
            }
        } catch (Throwable t) {
            Log.e(TAG, "bad command " + a + " " + i.getExtras(), t);
        }
    }

    @Override
    protected void dump(FileDescriptor fd, PrintWriter pw, String[] args) {
        boolean all = args != null && args.length > 0 && "all".equals(args[0]);
        pw.println("FAKE CarService (EX2 emulator) - " + mStore.props.size() + " properties");
        pw.println("listeners:");
        pw.print(mProperty.listenersText());
        if (all) {
            pw.println("all values:");
            for (PropertyStore.Prop p : mStore.props.values()) {
                int[] areas = p.global() ? new int[]{0} : p.areas;
                for (int ar : areas)
                    pw.println("  " + mStore.describe(p.id) + " area " + PropertyStore.hex(ar) + " = " + PropertyStore.show(mStore.get(p.id, ar)));
            }
        } else {
            pw.println("values written since start (use 'all' for everything):");
            for (Map.Entry<Long, String> e : mStore.touchedCopy().entrySet()) {
                int prop = (int) (e.getKey() >> 32), ar = (int) (long) e.getKey();
                pw.println("  " + mStore.describe(prop) + " area " + PropertyStore.hex(ar) + " = " + PropertyStore.show(mStore.get(prop, ar)) + "   <- " + e.getValue());
            }
        }
    }
}
