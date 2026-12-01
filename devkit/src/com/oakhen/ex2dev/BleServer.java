package com.oakhen.ex2dev;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.ParcelUuid;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ช่องทาง BLE สำหรับแอป iPhone (docs/18-ble-protocol.md) — GATT server + ประกาศตัว · คำขอวิ่งเข้า WebDash.dispatch (API ชุดเดียวกับเว็บ)
 * ค่าเริ่ม = ปิด · ไม่เปิด Bluetooth ของ Android เอง (Bluetooth หลักของรถเป็นชิป GOC แยก — ผู้ใช้ต้องกดเปิดเองหลังเทสว่าไม่กวนโทรศัพท์)
 * ทดสอบสถานะชิป: am broadcast -n com.geely.ex2.tools/com.oakhen.ex2dev.VhalProbe --es ble status
 */
final class BleServer {
    static final String TAG = "EX2Ble";
    static final String K_ON = "ble_on";
    static final UUID SVC = UUID.fromString("6f4b0001-8e1a-4c7e-9b2d-0a7e5e0a2c01");
    static final UUID NONCE = UUID.fromString("6f4b0002-8e1a-4c7e-9b2d-0a7e5e0a2c01");
    static final UUID REQ = UUID.fromString("6f4b0003-8e1a-4c7e-9b2d-0a7e5e0a2c01");
    static final UUID RESP = UUID.fromString("6f4b0004-8e1a-4c7e-9b2d-0a7e5e0a2c01");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int MAX_MSG = 64 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final SecureRandom RNG = new SecureRandom();

    private static final class Conn {
        final BluetoothDevice dev;
        int mtu = 23;
        volatile String nonce = newNonce();
        final ByteArrayOutputStream in = new ByteArrayOutputStream();
        final LinkedList<byte[]> out = new LinkedList<byte[]>();
        boolean sending;
        Conn(BluetoothDevice d) { dev = d; }
    }

    private static final Map<String, Conn> CONNS = new ConcurrentHashMap<String, Conn>();
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();   // คำขอทีละอัน (dispatch อาจรอ VHAL/เน็ต)
    private static Context sApp;
    private static BluetoothGattServer sServer;
    private static BluetoothGattCharacteristic sResp;
    private static BluetoothLeAdvertiser sAdv;
    private static boolean sAdvertising, sReceiver;
    private static volatile String sStatus = "ปิดอยู่";

    private BleServer() {}

    static boolean enabled(Context c) { return Prefs.of(c).getBoolean(K_ON, false); }
    static String status() { return sStatus + (CONNS.isEmpty() ? "" : " · เชื่อมอยู่ " + CONNS.size() + " เครื่อง"); }

    static void setEnabled(Context c, boolean on) {
        Prefs.of(c).edit().putBoolean(K_ON, on).apply();
        if (on) start(c); else stop();
    }

    /** เรียกตอน service เริ่ม — เปิดเฉพาะเมื่อผู้ใช้เปิดสวิตช์ไว้ */
    static void boot(Context c) {
        sApp = c.getApplicationContext();
        registerStateReceiver();
        if (enabled(sApp)) start(sApp);
    }

    private static BluetoothAdapter adapter(Context c) {
        BluetoothManager bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
        return bm == null ? null : bm.getAdapter();
    }

    /** สรุปความสามารถชิป (อ่านอย่างเดียว ไม่เปิด/ปิดอะไร) */
    static String probe(Context c) {
        BluetoothAdapter ad = adapter(c);
        if (ad == null) return "ไม่มี BluetoothAdapter";
        StringBuilder b = new StringBuilder();
        b.append("state=").append(ad.getState()).append(ad.isEnabled() ? " (เปิด)" : " (ปิด)");
        try { b.append(" name=").append(ad.getName()); } catch (Throwable ignored) {}
        if (ad.isEnabled()) {
            b.append(" multiAdv=").append(ad.isMultipleAdvertisementSupported());
            b.append(" advertiser=").append(ad.getBluetoothLeAdvertiser() != null);
            try { b.append(" leExtAdv=").append(ad.isLeExtendedAdvertisingSupported()); } catch (Throwable ignored) {}
            try { b.append(" bonded=").append(ad.getBondedDevices().size()); } catch (Throwable ignored) {}
        }
        b.append(" · server=").append(status());
        return b.toString();
    }

    /** เปิด Bluetooth ของ Android (เฉพาะตอนผู้ใช้กดปุ่มเอง) */
    static boolean enableAdapter(Context c) {
        BluetoothAdapter ad = adapter(c);
        if (ad == null) return false;
        if (ad.isEnabled()) return true;
        Log.i(TAG, "ผู้ใช้สั่งเปิด Bluetooth ของ Android");
        return ad.enable();
    }

    static boolean adapterOn(Context c) { BluetoothAdapter ad = adapter(c); return ad != null && ad.isEnabled(); }

    private static synchronized void registerStateReceiver() {
        if (sReceiver || sApp == null) return;
        sReceiver = true;
        sApp.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent i) {
                int st = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                if (st == BluetoothAdapter.STATE_ON && enabled(sApp)) start(sApp);
                else if (st == BluetoothAdapter.STATE_TURNING_OFF || st == BluetoothAdapter.STATE_OFF) { cleanup(); if (enabled(sApp)) sStatus = "Bluetooth ของ Android ปิดอยู่"; }
            }
        }, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
    }

    static synchronized void start(Context c) {
        sApp = c.getApplicationContext();
        registerStateReceiver();
        if (sServer != null) return;
        try {
            BluetoothManager bm = (BluetoothManager) sApp.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
            if (ad == null) { sStatus = "ไม่มี Bluetooth"; return; }
            if (!ad.isEnabled()) { sStatus = "Bluetooth ของ Android ปิดอยู่"; return; }
            sAdv = ad.getBluetoothLeAdvertiser();
            // ได้ advertiser = ชิปประกาศตัวได้ (peripheral mode) · multiAdv=false แค่ประกาศพร้อมกันหลายชุดไม่ได้ (บนรถ EX2 เป็นแบบนี้) — เราใช้ชุดเดียวพอ
            if (sAdv == null) { sStatus = "ชิปไม่รองรับการประกาศตัวแบบ BLE"; return; }
            sServer = bm.openGattServer(sApp, CB);
            if (sServer == null) { sStatus = "เปิด GATT server ไม่ได้"; return; }
            BluetoothGattService svc = new BluetoothGattService(SVC, BluetoothGattService.SERVICE_TYPE_PRIMARY);
            svc.addCharacteristic(new BluetoothGattCharacteristic(NONCE, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ));
            svc.addCharacteristic(new BluetoothGattCharacteristic(REQ,
                    BluetoothGattCharacteristic.PROPERTY_WRITE | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE));
            sResp = new BluetoothGattCharacteristic(RESP, BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ);
            sResp.addDescriptor(new BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ | BluetoothGattDescriptor.PERMISSION_WRITE));
            svc.addCharacteristic(sResp);
            sStatus = "กำลังเริ่ม…";
            sServer.addService(svc);   // → onServiceAdded → เริ่มประกาศตัว
        } catch (Throwable t) {
            Log.w(TAG, "start", t);
            sStatus = "เริ่มไม่ได้: " + t.getClass().getSimpleName();
            cleanup();
        }
    }

    static synchronized void stop() {
        cleanup();
        sStatus = "ปิดอยู่";
    }

    private static synchronized void cleanup() {
        try { if (sAdv != null && sAdvertising) sAdv.stopAdvertising(ADV_CB); } catch (Throwable ignored) {}
        sAdvertising = false;
        try { if (sServer != null) sServer.close(); } catch (Throwable ignored) {}
        sServer = null; sResp = null; sAdv = null;
        CONNS.clear();
    }

    private static synchronized void advertise() {
        if (sAdv == null || sAdvertising) return;
        AdvertiseSettings set = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true).setTimeout(0).build();
        AdvertiseData data = new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SVC)).setIncludeDeviceName(false).build();
        AdvertiseData scan = new AdvertiseData.Builder().setIncludeDeviceName(true).build();
        try { sAdv.startAdvertising(set, data, scan, ADV_CB); }
        catch (Throwable t) { Log.w(TAG, "advertise", t); sStatus = "ประกาศตัวไม่ได้: " + t.getClass().getSimpleName(); }
    }

    private static final AdvertiseCallback ADV_CB = new AdvertiseCallback() {
        @Override public void onStartSuccess(AdvertiseSettings s) { sAdvertising = true; sStatus = "พร้อม · รอแอป iPhone"; Log.i(TAG, "ประกาศตัวแล้ว"); }
        @Override public void onStartFailure(int code) { sAdvertising = false; sStatus = "ประกาศตัวไม่ได้ (รหัส " + code + ")"; Log.w(TAG, "advertise fail " + code); }
    };

    private static String newNonce() {
        byte[] r = new byte[16];
        RNG.nextBytes(r);
        StringBuilder b = new StringBuilder();
        for (byte x : r) b.append(String.format("%02x", x));
        return b.toString();
    }

    private static void respond(BluetoothDevice d, int reqId, int status, int offset, byte[] v) {
        BluetoothGattServer s = sServer;
        if (s != null) try { s.sendResponse(d, reqId, status, offset, v); } catch (Throwable t) { Log.w(TAG, "sendResponse", t); }
    }

    private static final BluetoothGattServerCallback CB = new BluetoothGattServerCallback() {
        @Override public void onServiceAdded(int status, BluetoothGattService service) {
            if (status == BluetoothGatt.GATT_SUCCESS) advertise();
            else sStatus = "เพิ่ม service ไม่ได้ (" + status + ")";
        }

        @Override public void onConnectionStateChange(BluetoothDevice d, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) { CONNS.put(d.getAddress(), new Conn(d)); Log.i(TAG, "เชื่อมต่อ " + d.getAddress()); }
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) { CONNS.remove(d.getAddress()); Log.i(TAG, "หลุด " + d.getAddress()); }
        }

        @Override public void onMtuChanged(BluetoothDevice d, int mtu) {
            Conn c = CONNS.get(d.getAddress());
            if (c != null) c.mtu = Math.max(23, Math.min(517, mtu));
        }

        @Override public void onCharacteristicReadRequest(BluetoothDevice d, int reqId, int offset, BluetoothGattCharacteristic ch) {
            Conn c = conn(d);
            if (!NONCE.equals(ch.getUuid()) || c == null) { respond(d, reqId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null); return; }
            byte[] v = c.nonce.getBytes(UTF8);
            if (offset > v.length) { respond(d, reqId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null); return; }
            respond(d, reqId, BluetoothGatt.GATT_SUCCESS, offset, Arrays.copyOfRange(v, offset, v.length));
        }

        @Override public void onCharacteristicWriteRequest(BluetoothDevice d, int reqId, BluetoothGattCharacteristic ch, boolean prepared,
                                                           boolean needResp, int offset, byte[] value) {
            Conn c = conn(d);
            if (!REQ.equals(ch.getUuid()) || c == null || prepared || value == null || value.length == 0) {
                if (needResp) respond(d, reqId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, null);
                return;
            }
            String msg = null;
            synchronized (c) {
                if (c.in.size() + value.length > MAX_MSG) c.in.reset();   // ยาวผิดปกติ → ทิ้ง
                else c.in.write(value, 1, value.length - 1);
                if (value[0] == 0) { msg = new String(c.in.toByteArray(), UTF8); c.in.reset(); }
            }
            if (needResp) respond(d, reqId, BluetoothGatt.GATT_SUCCESS, offset, null);
            if (msg != null) {
                final String m = msg; final Conn cc = c;
                WORK.execute(new Runnable() { public void run() { process(cc, m); } });
            }
        }

        @Override public void onDescriptorWriteRequest(BluetoothDevice d, int reqId, BluetoothGattDescriptor desc, boolean prepared,
                                                       boolean needResp, int offset, byte[] value) {
            if (needResp) respond(d, reqId, CCCD.equals(desc.getUuid()) ? BluetoothGatt.GATT_SUCCESS : BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, null);
        }

        @Override public void onDescriptorReadRequest(BluetoothDevice d, int reqId, int offset, BluetoothGattDescriptor desc) {
            respond(d, reqId, BluetoothGatt.GATT_SUCCESS, offset, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE);
        }

        @Override public void onNotificationSent(BluetoothDevice d, int status) {
            Conn c = CONNS.get(d.getAddress());
            if (c == null) return;
            synchronized (c) { c.sending = false; }
            pump(c);
        }
    };

    private static Conn conn(BluetoothDevice d) {
        Conn c = CONNS.get(d.getAddress());
        if (c == null) { c = new Conn(d); CONNS.put(d.getAddress(), c); }
        return c;
    }

    /** คำขอหนึ่งชิ้น → WebDash.dispatch → ตอบกลับเป็นชิ้น ๆ ทาง notify */
    private static void process(Conn c, String msg) {
        long id = -1;
        String[] res;
        String used = c.nonce;
        c.nonce = newNonce();   // ทุกคำขอ (ผ่าน/ไม่ผ่าน) เปลี่ยน nonce → ยิงซ้ำ (replay) ไม่ได้
        try {
            JSONObject q = new JSONObject(msg);
            id = q.optLong("id", -1);
            String m = q.optString("m", "GET").toUpperCase(java.util.Locale.US), p = q.optString("p", "/"),
                    qs = q.optString("qs", ""), b = q.optString("b", ""), mac = q.optString("mac", "");
            boolean trusted = !mac.isEmpty() && WebDash.bleVerify(sApp, used + "|" + m + "|" + p + "|" + qs + "|" + b, mac);
            if (!trusted && !("POST".equals(m) && "/api/pair".equals(p))) res = new String[]{"401", "{\"error\":\"unpaired\"}"};
            else res = WebDash.dispatch(sApp, m, p, qs, b, trusted);
            Log.i(TAG, m + " " + p + " → " + res[0] + (trusted ? "" : " (ยังไม่ยืนยันตัว)"));
        } catch (Throwable t) {
            Log.w(TAG, "process", t);
            res = new String[]{"400", "{\"error\":\"bad_request\"}"};
        }
        String out;
        try {
            JSONObject r = new JSONObject();
            r.put("id", id); r.put("s", Integer.parseInt(res[0])); r.put("b", res[1]); r.put("n", c.nonce);
            out = r.toString();
        } catch (Throwable t) { out = "{\"id\":" + id + ",\"s\":500,\"b\":\"\",\"n\":\"" + c.nonce + "\"}"; }
        byte[] all = out.getBytes(UTF8);
        int size;
        synchronized (c) { size = Math.max(20, c.mtu - 3) - 1; }
        synchronized (c) {
            for (int off = 0; off < all.length || off == 0; off += size) {
                int n = Math.min(size, all.length - off);
                byte[] f = new byte[n + 1];
                f[0] = (byte) (off + n >= all.length ? 0 : 1);
                System.arraycopy(all, off, f, 1, n);
                c.out.add(f);
                if (n == 0) break;
            }
        }
        pump(c);
    }

    /** ส่งชิ้นถัดไป (ทีละชิ้น รอ onNotificationSent) */
    private static void pump(Conn c) {
        byte[] f;
        synchronized (c) {
            if (c.sending || c.out.isEmpty()) return;
            f = c.out.removeFirst();
            c.sending = true;
        }
        BluetoothGattServer s = sServer;
        BluetoothGattCharacteristic ch = sResp;
        boolean ok = false;
        if (s != null && ch != null) {
            try {
                synchronized (BleServer.class) { ch.setValue(f); ok = s.notifyCharacteristicChanged(c.dev, ch, false); }
            } catch (Throwable t) { Log.w(TAG, "notify", t); }
        }
        if (!ok) synchronized (c) { c.sending = false; c.out.clear(); }   // ส่งไม่ได้ (หลุด/ไม่ได้ subscribe) → ทิ้งคำตอบนี้
    }
}
