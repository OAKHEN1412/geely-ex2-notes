package com.oakhen.perception;

import android.content.Context;
import android.util.Log;

import com.oakhen.rv.Calib;
import com.oakhen.rv.ImageOps;
import com.oakhen.rv.RemapTable;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * GPU remap (GlRemap) vs the plain-Java reference (RemapTable.render + ImageOps.toYoloInput, itself bit-exact with the numpy/rv3 reference)
 * on a full raw 5120x800 YUYV frame (fixtures/raw_frame.yuyv), front camera. If expected_views.bin / expected_yolo_in.bin sit next to the
 * raw file they are compared too. Per-pixel Java here is fine: it is a test, not the live path.
 *   adb shell am start-foreground-service -n com.oakhen.perception/.PerceptionService --es selftest /data/local/tmp/perception/raw_frame.yuyv
 */
final class SelfTest {
    static final String TAG = "PerceptionSelfTest";

    static void run(Context ctx, String path) {
        JSONObject r = new JSONObject();
        GlRemap gl = null;
        try {
            File rawF = new File(path);
            byte[] raw = readAll(rawF);
            String json = asset(ctx, "rv_live_calib.json");
            Calib c = Calib.parse(json);
            if (raw.length != 5120 * 800 * 2) throw new IllegalArgumentException("raw frame must be 5120x800x2 bytes, got " + raw.length);
            int vn = c.vw * c.vh, inN = c.inW * c.inH * 3;

            long t0 = System.nanoTime();
            RemapTable rt = new RemapTable(c);
            byte[] jView = new byte[vn * 3], jIn = new byte[inN];
            rt.render(raw, 0, jView);
            ImageOps.toYoloInput(c, jView, jIn);
            r.put("javaRefMs", (System.nanoTime() - t0) / 1_000_000);

            long t1 = System.nanoTime();
            RemapCoords rc = RemapCoords.build(c, 0);
            r.put("coordsBuildMs", (System.nanoTime() - t1) / 1_000_000);
            gl = new GlRemap(c);
            gl.init(rc);
            r.put("gl", "ES" + gl.esVersion() + " " + gl.info);
            ByteBuffer seg = Infer.direct(gl.rawBytes()), tensor = Infer.direct(gl.tensorBytes()), view = Infer.direct(vn * 4);
            for (int y = 0; y < 800; y++) seg.put(raw, y * 10240, 2560);       // front camera = first 1280 px of every raw row
            seg.flip();
            gl.begin();
            try {
                gl.upload(seg);
                gl.renderTensor(tensor);
                gl.readView(view);
                long t2 = System.nanoTime();
                int runs = 20;
                ByteBuffer scratch = Infer.direct(gl.tensorBytes());
                for (int i = 0; i < runs; i++) { gl.upload(seg); gl.renderTensor(scratch); }
                r.put("gpuUploadRenderReadMs", Math.round((System.nanoTime() - t2) / 1e4 / runs) / 100.0);
            } finally { gl.end(); }

            // view: GPU RGBA vs Java BGR
            int vMax = 0, vDiff = 0; long vSum = 0;
            for (int p = 0; p < vn; p++) for (int ch = 0; ch < 3; ch++) {
                int g = view.get(p * 4 + ch) & 255, j = jView[p * 3 + 2 - ch] & 255, d = Math.abs(g - j);
                vMax = Math.max(vMax, d); vSum += d; if (d != 0) vDiff++;
            }
            r.put("view", new JSONObject().put("max", vMax).put("mean", vSum / (double) (vn * 3)).put("differ", vDiff).put("of", vn * 3));

            // tensor: float32 bytes from the GPU vs Java uint8 /255
            int tMax = 0, tDiff = 0, notExact = 0; long tSum = 0;
            for (int i = 0; i < inN; i++) {
                float f = tensor.getFloat(i * 4);
                int k = Math.round(f * 255f), j = jIn[i] & 255, d = Math.abs(k - j);
                if (Float.floatToIntBits(f) != Float.floatToIntBits(k / 255f)) notExact++;
                tMax = Math.max(tMax, d); tSum += d; if (d != 0) tDiff++;
            }
            r.put("tensor", new JSONObject().put("max", tMax).put("mean", tSum / (double) inN).put("differ", tDiff).put("of", inN).put("floatNotExactK255", notExact));

            File ev = new File(rawF.getParentFile(), "expected_views.bin"), ei = new File(rawF.getParentFile(), "expected_yolo_in.bin");
            if (ev.isFile()) {
                byte[] e = readAll(ev);
                int m = 0; long s = 0, n = 0;
                for (int p = 0; p < vn; p++) for (int ch = 0; ch < 3; ch++) { int d = Math.abs((view.get(p * 4 + ch) & 255) - (e[p * 3 + 2 - ch] & 255)); m = Math.max(m, d); s += d; if (d != 0) n++; }
                r.put("viewVsNumpyFixture", new JSONObject().put("max", m).put("mean", s / (double) (vn * 3)).put("differ", n));
            }
            if (ei.isFile()) {
                byte[] e = readAll(ei);
                int m = 0, mj = 0; long s = 0, n = 0;
                for (int i = 0; i < inN; i++) {
                    int k = Math.round(tensor.getFloat(i * 4) * 255f), d = Math.abs(k - (e[i] & 255));
                    m = Math.max(m, d); s += d; if (d != 0) n++;
                    mj = Math.max(mj, Math.abs((jIn[i] & 255) - (e[i] & 255)));
                }
                r.put("tensorVsCv2Fixture", new JSONObject().put("max", m).put("mean", s / (double) inN).put("differ", n).put("javaVsFixtureMax", mj));
            }
            r.put("ok", true);
        } catch (Throwable t) {
            Log.e(TAG, "selftest failed", t);
            try { r.put("ok", false).put("error", t.toString()); } catch (Throwable ignored) {}
        } finally {
            if (gl != null) gl.release();
        }
        String s = r.toString();
        Log.i(TAG, "RESULT " + s);
        try (FileOutputStream o = new FileOutputStream(new File(ctx.getFilesDir(), "selftest.json"))) { o.write(s.getBytes("UTF-8")); } catch (Throwable ignored) {}
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int o = 0;
            while (o < b.length) { int n = in.read(b, o, b.length - o); if (n < 0) break; o += n; }
            return b;
        }
    }

    private static String asset(Context ctx, String name) throws Exception {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toString("UTF-8");
        }
    }
}
