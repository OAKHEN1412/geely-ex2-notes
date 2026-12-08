package com.oakhen.perception;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;

import com.oakhen.rv.Calib;
import com.oakhen.rv.Detector;
import com.oakhen.rv.Ego;
import com.oakhen.rv.KTracker;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The live loop (one background thread): OAKHEN LiveTap (front camera, raw YUYV) -> GlRemap (GPU) -> TFLite -> Detector -> Ego -> KTracker
 * -> NDJSON to navapp (127.0.0.1:47820) + annotated JPEG for /live.mjpg. Target <= 4 fps. Yields (header-only polls every 500 ms: no camera, no GPU/TFLite work, hysteresis 12/15 km/h, see Gate) when speed or gear is unknown, in gear R, in 360 view,
 * when the camera is off / no frames come, and while the screen is off (the tap connection is closed so OAKHEN's camera reader idles).
 */
final class Pipeline implements Runnable {
    static final String TAG = "Perception";
    static final long MIN_PERIOD_MS = 250;            // <= 4 fps
    private static java.lang.reflect.Method sGetProp;
    /** ECARX sets VIDEO_REQUEST_AVM / evsapp state while the 360 view is up (best effort: unknown props read as not shown) */
    static boolean avmShown() {
        try {
            if (sGetProp == null) sGetProp = Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class);
            String v = (String) sGetProp.invoke(null, "VIDEO_REQUEST_AVM", "0");
            return v != null && !v.isEmpty() && !"0".equals(v);
        } catch (Throwable t) { return false; }
    }
    static final int CAM_FRONT = 0;

    private final Context ctx;
    private volatile boolean run = true;
    private Thread thread;
    volatile boolean screenOn = true;
    volatile boolean retryGpu;
    String tapHost = "127.0.0.1";

    // ---- status (read by HttpServer / StatusActivity) ----
    private volatile String state = "starting", lastError, delegate = "-", model = "-", glInfo = "-", initLog = "", tapAuth;
    private volatile double fps, inferMs, remapMs, decodeMs, loopMs, conf;
    private volatile long frames, frameTs, lastErrorAt;
    private volatile int nDets, nCand;
    private volatile Integer gear, pdcF, pdcR;
    private volatile Double speed;
    private volatile String objectsJson = "[]";
    private final long startedAt = System.currentTimeMillis();
    private final NavFeed nav = new NavFeed();

    // ---- annotated JPEG ----
    private final Object jl = new Object();
    private byte[] jpeg;
    private long jseq;
    private volatile long wantUntil;
    private volatile int jq = 70;
    private String phState;
    private byte[] phJpeg;
    private long phAt;

    Pipeline(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    void start() {
        thread = new Thread(this, "perception-loop");
        thread.start();
        nav.start();
    }

    void stop() { run = false; nav.stop(); if (thread != null) thread.interrupt(); }

    // =====================================================================================================

    // ---- lazily created on the first non-yield header (pipeline thread only) ----
    private Calib calib;
    private String calibJson;
    private GlRemap gl;
    private ByteBuffer raw, tensor, prev;
    private Bitmap bmp;
    private Infer infer;
    private long nextGlTry, nextModelTry;
    static final long GL_RETRY_MS = 30_000, MODEL_RETRY_MS = 15_000, YIELD_POLL_MS = 500, BACKOFF_MIN_MS = 1000, BACKOFF_MAX_MS = 10_000;

    /** GL + model on first use (never at thread start: the GPU is shared with the car's 360/reverse camera). false = not ready (retry later). */
    private boolean ensureGpu() {
        long now = System.currentTimeMillis();
        if (gl == null) {
            if (now < nextGlTry) return false;
            GlRemap g = null;
            try {
                long t0 = SystemClock.elapsedRealtime();
                RemapCoords rc = RemapCoords.cached(calib, calibJson, CAM_FRONT, ctx.getFilesDir());
                g = new GlRemap(calib);
                g.init(rc);                                     // releases its own EGL objects when it throws
                ByteBuffer r = Infer.direct(g.rawBytes()), t = Infer.direct(g.tensorBytes()), p = Infer.direct(g.previewBytes());
                Bitmap b = Bitmap.createBitmap(g.yw, g.yh, Bitmap.Config.ARGB_8888);
                glInfo = "ES" + g.esVersion() + " " + g.info;
                raw = r; tensor = t; prev = p; bmp = b; gl = g;
                Log.i(TAG, "GPU remap ready in " + (SystemClock.elapsedRealtime() - t0) + " ms: " + glInfo);
            } catch (Throwable t) {
                if (g != null) g.release();
                raw = tensor = prev = null; bmp = null; gl = null;
                nextGlTry = now + GL_RETRY_MS;
                fail("GPU remap init failed (retry in " + GL_RETRY_MS / 1000 + " s): " + t, t);   // no CPU remap by design (interpreted Java needs seconds per frame)
                state = "gl_error";
                return false;
            }
        }
        if (infer == null) {
            if (now < nextModelTry) return false;
            infer = loadModel();
            if (infer == null) { nextModelTry = now + MODEL_RETRY_MS; return false; }
        }
        return true;
    }

    private static String yieldReason(TapProtocol.Header h, boolean avm) {
        if (h.reverse()) return "reverse";
        if (avm) return "camera_360";
        if (!Gate.gearKnownNotReverse(h.gear)) return "no_gear";
        if (h.speed == null) return "no_speed";
        return h.yielded() ? "yield" : "slow";
    }

    @Override public void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        try {
            calibJson = asset("rv_live_calib.json");
            calib = Calib.parse(calibJson);
        } catch (Throwable t) {
            fail("calib: " + t.getMessage(), t);
            state = "error";
            return;
        }
        Calib c = calib;
        int[] keep = new int[c.classes.size()];
        int ki = 0;
        for (int k : c.classes.keySet()) keep[ki++] = k;

        long lastTs = 0, pausedSince = 0, backoff = BACKOFF_MIN_MS;
        boolean running = false;          // true once a frame was allowed (hysteresis state for Gate)
        TapClient tap = null;
        KTracker trk = new KTracker(c);
        Ego ego = new Ego(c);

        while (run) {
            long t0 = SystemClock.elapsedRealtime();
            try {
                if (!screenOn) {
                    if (tap != null) { tap.close(); tap = null; }
                    running = false;
                    pausedSince = pause(pausedSince, "screen_off");
                    trk = resetIfLong(trk, c, pausedSince);
                    Thread.sleep(1000);
                    continue;
                }
                if (tap == null) {
                    try {
                        TapClient t = new TapClient();
                        t.connect(tapHost, TapProtocol.PORT);
                        tap = t; tapAuth = t.auth;
                        Log.i(TAG, "LiveTap connected (" + t.auth + ")");
                    } catch (Throwable e) {
                        pausedSince = pause(pausedSince, "connecting");
                        fail("OAKHEN LiveTap 127.0.0.1:" + TapProtocol.PORT + ": " + e.getMessage(), null);
                        Thread.sleep(backoff);
                        backoff = Math.min(backoff * 2, BACKOFF_MAX_MS);
                        continue;
                    }
                }
                // Not running (yielding / unknown / first contact): header-only poll, the camera stays untouched. Running: ask for a frame.
                TapProtocol.Header h;
                boolean headerOnly = !running;
                try { h = headerOnly ? tap.header(lastTs) : tap.next(CAM_FRONT, lastTs, raw); }
                catch (Throwable e) {
                    // no fresh data after an error -> tell navapp nothing (it times out by itself)
                    tap.close(); tap = null; running = false;
                    pausedSince = pause(pausedSince, "tap_error");
                    fail("tap: " + e.getMessage(), null);
                    Thread.sleep(backoff);
                    backoff = Math.min(backoff * 2, BACKOFF_MAX_MS);
                    continue;
                }
                backoff = BACKOFF_MIN_MS;
                gear = h.gear; speed = h.speed; pdcF = h.pdcFront; pdcR = h.pdcRear;

                // 360 camera / slow manoeuvring / unknown gear or speed: the native AVM view shares the Mali GPU with us -> give it the whole GPU.
                // Keep feeding navapp the radar (pdc) so the park view still works.
                boolean avm = avmShown();
                boolean yieldGpu = Gate.shouldYield(running, h.speed, h.gear, avm, screenOn) || h.yielded();
                if (yieldGpu) {
                    running = false;
                    pausedSince = pause(pausedSince, yieldReason(h, avm));
                    trk = resetIfLong(trk, c, pausedSince);
                    nav.offer(FeedCodec.frame(System.currentTimeMillis(), Collections.<FeedCodec.Obj>emptyList(), pdcF, pdcR, gear, speed));
                    Thread.sleep(YIELD_POLL_MS);
                    continue;
                }
                if (!ensureGpu()) {
                    running = false;
                    pausedSince = pause(pausedSince, state.equals("gl_error") ? "gl_error" : "no_model");
                    trk = resetIfLong(trk, c, pausedSince);
                    nav.offer(FeedCodec.frame(System.currentTimeMillis(), Collections.<FeedCodec.Obj>emptyList(), pdcF, pdcR, gear, speed));
                    Thread.sleep(1000);
                    continue;
                }
                if (headerOnly) { running = true; continue; }       // cleared to run: next iteration requests a frame
                if (!h.hasFrame()) {
                    pausedSince = pause(pausedSince, h.state);
                    trk = resetIfLong(trk, c, pausedSince);
                    nav.offer(FeedCodec.frame(System.currentTimeMillis(), Collections.<FeedCodec.Obj>emptyList(), pdcF, pdcR, gear, speed));
                    Thread.sleep(1000);
                    continue;
                }
                if (!h.payloadMatches(gl.segW, gl.segH)) {
                    fail("bad frame: " + h.w + "x" + h.h + " " + h.fmt + " len " + h.len + " (expected " + gl.segW + "x" + gl.segH + " yuyv422 " + gl.rawBytes() + ")", null);
                    pausedSince = pause(pausedSince, "bad_frame");
                    nav.offer(FeedCodec.frame(System.currentTimeMillis(), Collections.<FeedCodec.Obj>emptyList(), pdcF, pdcR, gear, speed));
                    Thread.sleep(1000);
                    continue;
                }
                pausedSince = 0;
                lastTs = h.ts;

                // ---- GPU: raw YUYV -> model input (and the preview if somebody watches) ----
                long a = SystemClock.elapsedRealtimeNanos();
                boolean wantPrev = System.currentTimeMillis() < wantUntil;
                gl.begin();
                try {
                    gl.upload(raw);
                    gl.renderTensor(tensor);
                    if (wantPrev) gl.renderPreview(prev);
                } finally { gl.end(); }
                long b = SystemClock.elapsedRealtimeNanos();
                infer.run(tensor);
                long d = SystemClock.elapsedRealtimeNanos();
                conf = confNow(c);
                List<Detector.Det> dets = infer.decode(conf, c, keep);

                // ---- ego metres + tracker (O(objects)) ----
                List<Ego.Obj> perBox = new ArrayList<>(dets.size()), all = new ArrayList<>();
                for (Detector.Det det : dets) {
                    String cls = c.classes.get(det.cls);
                    List<Ego.Obj> o = ego.boxesToObjs(CAM_FRONT, Collections.singletonList(new Ego.Box(det.x1, det.y1, det.x2, det.y2, cls, det.conf)));
                    perBox.add(o.isEmpty() ? null : o.get(0));
                    all.addAll(o);
                }
                List<Ego.Obj> merged = ego.merge(all);
                List<KTracker.Det> kd = new ArrayList<>(merged.size());
                for (Ego.Obj o : merged) kd.add(new KTracker.Det(o.cls, o.conf, o.x, o.y, o.cross));
                List<KTracker.Track> tracks = trk.update(kd);
                List<FeedCodec.Obj> objs = new ArrayList<>(tracks.size());
                JSONArray js = new JSONArray();
                for (KTracker.Track t : tracks) {
                    double hd = Math.toDegrees(t.hd == null ? 0 : t.hd);
                    objs.add(new FeedCodec.Obj(String.valueOf(t.id), t.cls, t.s[0], t.s[1], hd));
                    js.put(new JSONObject().put("id", t.id).put("cls", t.cls).put("x", r2(t.s[0])).put("y", r2(t.s[1])).put("h", Math.round(hd))
                            .put("d", r2(Math.hypot(t.s[0], t.s[1]))).put("alpha", r2(t.alpha)));
                }
                nav.offer(FeedCodec.frame(h.ts, objs, pdcF, pdcR, gear, speed));
                long e = SystemClock.elapsedRealtimeNanos();

                if (wantPrev) annotate(bmp, prev, dets, perBox, c);

                remapMs = ema(remapMs, (b - a) / 1e6);
                inferMs = ema(inferMs, (d - b) / 1e6);
                decodeMs = ema(decodeMs, (e - d) / 1e6);
                nDets = dets.size(); nCand = infer.lastCandidates;
                objectsJson = js.toString();
                frames++; frameTs = h.ts;
                state = "running";
                long now = SystemClock.elapsedRealtime();
                loopMs = ema(loopMs, now - t0);
                long wait = MIN_PERIOD_MS - (now - t0);
                if (wait > 0) Thread.sleep(wait);
                long period = SystemClock.elapsedRealtime() - t0;
                fps = ema(fps, 1000.0 / Math.max(1, period));
                if (frames % 50 == 1) Log.i(TAG, String.format(Locale.US, "frame %d: remap %.1f ms, infer %.0f ms (%s), decode+track %.1f ms, %d dets, %d tracks, %.1f fps",
                        frames, remapMs, inferMs, delegate, decodeMs, nDets, tracks.size(), fps));
            } catch (InterruptedException ie) {
                break;
            } catch (Throwable t) {
                fail("loop: " + t, t);
                try { Thread.sleep(1000); } catch (InterruptedException ie) { break; }
            }
        }
        if (tap != null) tap.close();
        if (infer != null) infer.close();
        if (gl != null) gl.release();
    }

    private Infer loadModel() {
        state = "loading_model";
        File ext = ctx.getExternalFilesDir(null), in = ctx.getFilesDir();
        File g = first(new File(in, "model.tflite"), ext == null ? null : new File(ext, "model.tflite"),
                new File("/data/local/tmp/perf/model.tflite"), new File("/data/local/tmp/perf/yolo11s_r2b_384x640_fp16.tflite"),
                new File("/data/local/tmp/perf/yolo11s_r2b_384x640_fp32.tflite"));
        File cpu = first(new File(in, "model_cpu.tflite"), ext == null ? null : new File(ext, "model_cpu.tflite"),
                new File("/data/local/tmp/perf/model_cpu.tflite"), new File("/data/local/tmp/perf/yolo11s_r2b_384x640_int8_split.tflite"));
        if (g == null && cpu == null) {
            fail("no model: put model.tflite (fp16 std head) and model_cpu.tflite (int8 split) in " + in + " or " + ext + " (deploy_live.sh does this)", null);
            state = "no_model";
            return null;
        }
        if (retryGpu) { new File(in, "gpu_attempt").delete(); retryGpu = false; }
        StringBuilder log = new StringBuilder();
        try {
            Infer inf = Infer.open(ctx, g, cpu, in, true, log);
            delegate = inf.delegate; model = new File(inf.modelPath).getName();
            initLog = log.toString();
            Log.i(TAG, "model ready: " + delegate + " " + inf.modelPath + " | " + initLog);
            return inf;
        } catch (Throwable t) {
            initLog = log.toString();
            fail("model load failed: " + t + " | " + initLog, t);
            state = "no_model";
            return null;
        }
    }

    // =====================================================================================================

    private long pause(long since, String st) {
        state = st;
        objectsJson = "[]"; nDets = 0;          // nothing is being tracked while paused (navapp gets objs:[] too)
        long now = System.currentTimeMillis();
        if (now < wantUntil && (!st.equals(phState) || now - phAt > 1000)) { setJpeg(placeholderJpeg()); phAt = now; }
        return since == 0 ? now : since;
    }

    private static KTracker resetIfLong(KTracker trk, Calib c, long since) {
        return since > 0 && System.currentTimeMillis() - since > 2000 && !trk.tr.isEmpty() ? new KTracker(c) : trk;
    }

    /** rv3 thresholds: day 0.35 / night 0.55 (local clock; sunrise/sunset in Thailand ~06:15 / ~18:15) */
    static double confNow(Calib c) {
        Calendar k = Calendar.getInstance();
        int m = k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE);
        return m >= 6 * 60 + 30 && m < 18 * 60 + 15 ? c.confDay : c.confNight;
    }

    private void fail(String msg, Throwable t) {
        lastError = msg; lastErrorAt = System.currentTimeMillis();
        if (t != null) Log.w(TAG, msg, t); else Log.w(TAG, msg);
    }

    private static double ema(double prev, double v) { return prev == 0 ? v : prev * 0.8 + v * 0.2; }
    private static double r2(double v) { return Math.round(v * 100) / 100.0; }

    private static File first(File... fs) {
        for (File f : fs) if (f != null && f.isFile() && f.canRead() && f.length() > 1000) return f;
        return null;
    }

    private String asset(String name) throws Exception {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }

    // ---------------- annotated image ----------------

    private final Paint boxP = new Paint(), txtP = new Paint(), bgP = new Paint();
    {
        boxP.setStyle(Paint.Style.STROKE); boxP.setStrokeWidth(3); boxP.setAntiAlias(true);
        txtP.setColor(Color.WHITE); txtP.setTextSize(20); txtP.setAntiAlias(true);
        bgP.setStyle(Paint.Style.FILL);
    }

    private static int color(String cls) {
        switch (cls == null ? "" : cls) {
            case "person": return 0xffff4040;
            case "bicycle": case "motorcycle": return 0xffffd000;
            case "truck": case "bus": return 0xffff9000;
            default: return 0xff30e070;
        }
    }

    private void annotate(Bitmap bmp, ByteBuffer rgba, List<Detector.Det> dets, List<Ego.Obj> perBox, Calib c) {
        rgba.position(0);
        bmp.copyPixelsFromBuffer(rgba);
        Canvas cv = new Canvas(bmp);
        for (int i = 0; i < dets.size(); i++) {
            Detector.Det d = dets.get(i);
            String cls = c.classes.get(d.cls);
            int col = color(cls);
            boxP.setColor(col);
            cv.drawRect(new RectF(d.x1, d.y1, d.x2, d.y2), boxP);
            Ego.Obj o = perBox.get(i);
            // distance from the front bumper to the object's ground contact point (ego origin = car centre)
            String label = cls + (o == null ? "" : String.format(Locale.US, " %.1f m", Math.hypot(o.cx, Math.max(0, o.cy - c.carL / 2))));
            float tw = txtP.measureText(label), ty = Math.max(22, d.y1);
            bgP.setColor(col & 0xc0ffffff);
            cv.drawRect(d.x1, ty - 21, d.x1 + tw + 8, ty + 3, bgP);
            cv.drawText(label, d.x1 + 4, ty - 3, txtP);
        }
        Integer g = gear;
        String head = String.format(Locale.US, "%s %.0f ms  %.1f fps  %s  %d obj", delegate, inferMs, fps, g == null ? "" : gearName(g), dets.size());
        bgP.setColor(0x99000000);
        cv.drawRect(0, 0, txtP.measureText(head) + 12, 26, bgP);
        cv.drawText(head, 6, 20, txtP);
        ByteArrayOutputStream bo = new ByteArrayOutputStream(64 * 1024);
        bmp.compress(Bitmap.CompressFormat.JPEG, jq, bo);
        setJpeg(bo.toByteArray());
    }

    static String gearName(int g) { return g == 4 ? "P" : g == 2 ? "R" : g == 8 ? "D" : g == 0 ? "N" : ("g" + g); }

    private void setJpeg(byte[] j) { synchronized (jl) { jpeg = j; jseq++; jl.notifyAll(); } }

    void wantPreview(long ms) { wantUntil = Math.max(wantUntil, System.currentTimeMillis() + ms); }
    void setJpegQuality(int q) { jq = q; }
    long jpegSeq() { synchronized (jl) { return jseq; } }

    /** wait (max ms) for an image newer than seq; returns the newest image (may be the same as before) or null if none yet */
    byte[] waitJpeg(long seq, long ms) {
        long end = System.currentTimeMillis() + ms;
        synchronized (jl) {
            while (jseq <= seq) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                try { jl.wait(left); } catch (InterruptedException e) { break; }
            }
            return jpeg;
        }
    }

    synchronized byte[] placeholderJpeg() {
        String st = state;
        if (phJpeg != null && st.equals(phState)) return phJpeg;
        Bitmap b = Bitmap.createBitmap(640, 380, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        cv.drawColor(0xff101418);
        Paint p = new Paint(txtP);
        p.setTextSize(30);
        String msg = "reverse".equals(st) ? "หยุดชั่วคราว: เกียร์ R" : "screen_off".equals(st) ? "หยุดชั่วคราว: จอดับ"
                : "cam_off".equals(st) ? "กล้องปิด (รถดับ/หลับ)" : "connecting".equals(st) ? "กำลังต่อ OAKHEN..." : "no_model".equals(st) ? "ไม่มีไฟล์โมเดล"
                : "no_frame".equals(st) ? "รอภาพจากกล้อง..." : "gl_error".equals(st) ? "GPU เริ่มไม่ได้ (ลองใหม่ทุก 30 วิ)" : "tap_error".equals(st) ? "ต่อ OAKHEN ไม่ได้" : st;
        cv.drawText(msg, 30, 200, p);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 70, bo);
        b.recycle();
        phState = st; phJpeg = bo.toByteArray();
        return phJpeg;
    }

    // ---------------- status ----------------

    String statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("state", state).put("fps", r2(fps)).put("inferMs", Math.round(inferMs)).put("remapMs", r2(remapMs)).put("decodeMs", r2(decodeMs))
             .put("loopMs", Math.round(loopMs)).put("delegate", delegate).put("model", model).put("gl", glInfo).put("frames", frames)
             .put("dets", nDets).put("candidates", nCand).put("conf", conf).put("gear", gear == null ? JSONObject.NULL : gear)
             .put("speed", speed == null ? JSONObject.NULL : speed)
             .put("pdc", new JSONObject().put("front", pdcF == null ? JSONObject.NULL : pdcF).put("rear", pdcR == null ? JSONObject.NULL : pdcR))
             .put("tap", tapAuth == null ? JSONObject.NULL : tapAuth)
             .put("nav", new JSONObject().put("connected", nav.connected()).put("sent", nav.sent()))
             .put("objects", new JSONArray(objectsJson))
             .put("uptimeS", (System.currentTimeMillis() - startedAt) / 1000).put("init", initLog);
            if (frameTs > 0) o.put("frameAgeMs", System.currentTimeMillis() - frameTs);
            if (lastError != null) o.put("lastError", lastError).put("lastErrorAgoS", (System.currentTimeMillis() - lastErrorAt) / 1000);
            return o.toString();
        } catch (Throwable t) { return "{\"state\":\"error\",\"lastError\":\"status: " + t + "\"}"; }
    }

    String state() { return state; }
}
