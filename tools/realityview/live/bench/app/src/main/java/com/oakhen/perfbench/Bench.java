package com.oakhen.perfbench;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.tensorflow.lite.DataType;
import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.Tensor;
import org.tensorflow.lite.gpu.GpuDelegate;
import org.tensorflow.lite.nnapi.NnApiDelegate;

import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Runs one (model, mode) configuration and logs a RESULT line. Everything is wrapped in try/catch: a failing delegate must not stop the sweep. */
final class Bench {
    private final Context ctx;
    private final Report rep;
    private Bitmap sample;
    static int maxSec = 90;

    Bench(Context ctx, Report rep) { this.ctx = ctx; this.rep = rep; }

    private Bitmap sample() throws Exception {
        if (sample == null) {
            try (InputStream in = ctx.getAssets().open("sample_view.png")) { sample = BitmapFactory.decodeStream(in); }
        }
        return sample;
    }

    void run(File model, String mode, int runs0, int warmup) {
        int runs = runs0;
        String tag = "model=" + model.getName() + " mode=" + mode;
        rep.log("START " + tag);
        Interpreter it = null;
        GpuDelegate gpu = null;
        NnApiDelegate nn = null;
        try {
            long t0 = System.nanoTime();
            Interpreter.Options o = new Interpreter.Options();
            int threads = 1;
            if (mode.startsWith("cpu")) {
                threads = Integer.parseInt(mode.substring(3));
                o.setNumThreads(threads);
                o.setUseXNNPACK(true);
            } else if (mode.startsWith("gpu")) {      // gpu = delegate decides (OpenCL, else OpenGL), gpugl = force OpenGL ES 3.1 compute, gpucl = force OpenCL
                org.tensorflow.lite.gpu.GpuDelegateFactory.Options.GpuBackend be = mode.equals("gpugl") ? org.tensorflow.lite.gpu.GpuDelegateFactory.Options.GpuBackend.OPENGL
                        : mode.equals("gpucl") ? org.tensorflow.lite.gpu.GpuDelegateFactory.Options.GpuBackend.OPENCL : org.tensorflow.lite.gpu.GpuDelegateFactory.Options.GpuBackend.UNSET;
                gpu = new GpuDelegate(new org.tensorflow.lite.gpu.GpuDelegateFactory.Options().setPrecisionLossAllowed(true).setQuantizedModelsAllowed(true).setForceBackend(be));
                o.addDelegate(gpu);
                o.setUseXNNPACK(false);
            } else if (mode.equals("nnapi")) {
                nn = new NnApiDelegate(new NnApiDelegate.Options().setAllowFp16(true));
                o.addDelegate(nn);
                o.setUseXNNPACK(false);
            } else throw new IllegalArgumentException("unknown mode " + mode);
            it = new Interpreter(model, o);
            ByteBuffer in = makeInput(it.getInputTensor(0));
            int nOut = it.getOutputTensorCount();
            Map<Integer, Object> outs = new HashMap<>();
            ByteBuffer[] ob = new ByteBuffer[nOut];
            for (int i = 0; i < nOut; i++) {
                ob[i] = ByteBuffer.allocateDirect(it.getOutputTensor(i).numBytes()).order(ByteOrder.nativeOrder());
                outs.put(i, ob[i]);
            }
            double initMs = (System.nanoTime() - t0) / 1e6;
            Object[] inputs = {in};
            // first run (includes delegate graph compile / shader build on GPU) timed separately
            long f0 = System.nanoTime();
            in.rewind(); for (ByteBuffer b : ob) b.rewind();
            it.runForMultipleInputsOutputs(inputs, outs);
            double firstMs = (System.nanoTime() - f0) / 1e6;
            long budgetEnd = System.nanoTime() + maxSec * 1_000_000_000L;      // slow configs (e.g. NNAPI reference impl) must not eat the whole session
            for (int i = 1; i < warmup && System.nanoTime() < budgetEnd; i++) { in.rewind(); for (ByteBuffer b : ob) b.rewind(); it.runForMultipleInputsOutputs(inputs, outs); }
            double[] msAll = new double[runs]; int done = 0;
            for (int i = 0; i < runs; i++) {
                if (done > 0 && System.nanoTime() > budgetEnd) break;
                in.rewind(); for (ByteBuffer b : ob) b.rewind();
                long s = System.nanoTime();
                it.runForMultipleInputsOutputs(inputs, outs);
                msAll[done++] = (System.nanoTime() - s) / 1e6;
            }
            double[] ms = Arrays.copyOf(msAll, done); runs = done;
            double[] sorted = ms.clone(); Arrays.sort(sorted);
            double sum = 0; for (double d : ms) sum += d;
            String sanity = sanity(it, ob);
            String nnerr = nn != null ? " nnapi_errno=" + nn.getNnapiErrno() : "";
            rep.log(String.format(java.util.Locale.US,
                    "RESULT %s in=%s%s out=%s init_ms=%.1f first_ms=%.1f median_ms=%.2f p90_ms=%.2f min_ms=%.2f mean_ms=%.2f runs=%d%s | %s",
                    tag, Arrays.toString(it.getInputTensor(0).shape()), it.getInputTensor(0).dataType(), Arrays.toString(it.getOutputTensor(0).shape()),
                    initMs, firstMs, sorted[runs / 2], sorted[Math.min(runs - 1, (int) Math.ceil(runs * 0.9) - 1)], sorted[0], sum / runs, runs, nnerr, sanity));
        } catch (Throwable t) {
            StringBuilder why = new StringBuilder(); for (Throwable x = t; x != null; x = x.getCause()) why.append(" <- ").append(x.getClass().getSimpleName()).append(": ").append(x.getMessage());
            rep.log("ERROR " + tag + " :" + why);
            android.util.Log.e(Report.TAG, "bench failed " + tag, t);
        } finally {
            try { if (it != null) it.close(); } catch (Throwable ignored) { }
            try { if (gpu != null) gpu.close(); } catch (Throwable ignored) { }
            try { if (nn != null) nn.close(); } catch (Throwable ignored) { }
        }
    }

    private ByteBuffer makeInput(Tensor t) throws Exception {
        int[] s = t.shape();
        boolean nchw = s.length == 4 && s[1] == 3 && s[3] != 3;
        int h = nchw ? s[2] : s[1], w = nchw ? s[3] : s[2];
        Bitmap b = sample();
        if (b.getWidth() != w || b.getHeight() != h) b = Bitmap.createScaledBitmap(b, w, h, true);
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        DataType dt = t.dataType();
        float scale = t.quantizationParams().getScale(); int zp = t.quantizationParams().getZeroPoint();
        ByteBuffer buf = ByteBuffer.allocateDirect(t.numBytes()).order(ByteOrder.nativeOrder());
        for (int i = 0; i < w * h; i++) {
            int p = px[i];
            int[] rgb = {(p >> 16) & 255, (p >> 8) & 255, p & 255};
            if (!nchw) for (int c = 0; c < 3; c++) put(buf, dt, rgb[c] / 255f, scale, zp, -1);
        }
        if (nchw) {
            for (int c = 0; c < 3; c++) for (int i = 0; i < w * h; i++) {
                int p = px[i]; int v = c == 0 ? (p >> 16) & 255 : c == 1 ? (p >> 8) & 255 : p & 255;
                put(buf, dt, v / 255f, scale, zp, -1);
            }
        }
        buf.rewind();
        return buf;
    }

    private static void put(ByteBuffer b, DataType dt, float v, float scale, int zp, int unused) {
        switch (dt) {
            case FLOAT32: b.putFloat(v); break;
            case UINT8: b.put((byte) Math.max(0, Math.min(255, Math.round(v / scale) + zp))); break;
            case INT8: b.put((byte) Math.max(-128, Math.min(127, Math.round(v / scale) + zp))); break;
            default: throw new IllegalStateException("unsupported input type " + dt);
        }
    }

    private static float[] floats(Tensor t, ByteBuffer ob) {
        float[] f = new float[t.numElements()];
        ob.rewind();
        DataType dt = t.dataType();
        float sc = t.quantizationParams().getScale(); int zp = t.quantizationParams().getZeroPoint();
        for (int i = 0; i < f.length; i++) {
            if (dt == DataType.FLOAT32) f[i] = ob.getFloat();
            else if (dt == DataType.INT8) f[i] = (ob.get() - zp) * sc;
            else if (dt == DataType.UINT8) f[i] = ((ob.get() & 255) - zp) * sc;
            else return null;
        }
        return f;
    }

    /** cheap output sanity so we notice a delegate returning garbage: anchors with class score > 0.35 and the top score. std head [1,4+nc,N] (probabilities) or split head (2 outputs, 80-channel one = class logits). */
    private static String sanity(Interpreter it, ByteBuffer[] obs) {
        try {
            int pick = 0;
            boolean logits = it.getOutputTensorCount() == 2;
            if (logits) for (int i = 0; i < 2; i++) { int[] sh = it.getOutputTensor(i).shape(); if (sh[1] == 80 || sh[2] == 80) pick = i; }
            Tensor t = it.getOutputTensor(pick); ByteBuffer ob = obs[pick];
            int[] s = t.shape();
            if (s.length != 3) return "sanity=n/a(shape)";
            float[] f = floats(t, ob);
            if (f == null) return "sanity=n/a(type)";
            if (logits) for (int i = 0; i < f.length; i++) f[i] = (float) (1.0 / (1.0 + Math.exp(-f[i])));
            boolean chanFirst = s[1] < s[2];
            int C = chanFirst ? s[1] : s[2], N = chanFirst ? s[2] : s[1];
            int cnt = 0; float top = 0;
            for (int n = 0; n < N; n++) {
                float m = 0;
                for (int c = logits ? 0 : 4; c < C; c++) { float v = chanFirst ? f[c * N + n] : f[n * C + c]; if (v > m) m = v; }
                if (m > 0.35f) cnt++;
                if (m > top) top = m;
            }
            return String.format(java.util.Locale.US, "anchors>0.35=%d top=%.3f", cnt, top);
        } catch (Throwable e) {
            return "sanity=err(" + e + ")";
        }
    }
}
