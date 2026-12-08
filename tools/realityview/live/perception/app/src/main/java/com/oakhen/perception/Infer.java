package com.oakhen.perception;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.util.Log;

import com.oakhen.rv.Calib;
import com.oakhen.rv.Detector;

import org.tensorflow.lite.DataType;
import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.Tensor;
import org.tensorflow.lite.gpu.GpuDelegate;
import org.tensorflow.lite.gpu.GpuDelegateFactory;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * YOLO11 TFLite model + the tiny "post" model that reduces the class scores natively (assets/post_*.tflite, see tools/make_postproc.py).
 * GPU delegate first (the head unit's OpenCL path: fp16 std-head ~236 ms); if it throws, or crashed the process last time
 * (marker file written before the attempt), fall back to the CPU model (int8 split head) with XNNPACK.
 * Per frame Java only touches the candidate anchors (O(objects)).
 */
final class Infer implements Closeable {
    static final String TAG = "PerceptionInfer";
    static final int N = 5040;

    final String delegate, modelPath;
    final boolean split;
    final long initMs;
    private Interpreter it, post;
    private GpuDelegate gpu;
    private final Map<Integer, Object> outs = new HashMap<>(), postOuts = new HashMap<>();
    private ByteBuffer headBuf, boxBuf, clsBuf;
    private final ByteBuffer maxBuf, boxMaxBuf;
    private final float[] head, box, cls, mx = new float[N];
    private final int[] idx = new int[N];
    float lastBoxMax;
    int lastCandidates;

    private Infer(Interpreter it, GpuDelegate gpu, String delegate, String modelPath, long initMs, Context ctx) throws Exception {
        this.it = it; this.gpu = gpu; this.delegate = delegate; this.modelPath = modelPath; this.initMs = initMs;
        Tensor in = it.getInputTensor(0);
        int[] s = in.shape();
        if (in.dataType() != DataType.FLOAT32 || s.length != 4 || s[1] != 384 || s[2] != 640 || s[3] != 3)
            throw new IllegalArgumentException("model input must be float32 [1,384,640,3], got " + in.dataType() + " " + java.util.Arrays.toString(s));
        int no = it.getOutputTensorCount();
        if (no == 1) {
            int[] o = it.getOutputTensor(0).shape();
            if (o.length != 3 || o[1] != 84 || o[2] != N) throw new IllegalArgumentException("std head must be [1,84,5040], got " + java.util.Arrays.toString(o));
            split = false;
            headBuf = direct(it.getOutputTensor(0).numBytes());
            outs.put(0, headBuf);
            head = new float[84 * N]; box = null; cls = null;
        } else if (no == 2) {
            split = true;
            for (int i = 0; i < 2; i++) {
                int[] o = it.getOutputTensor(i).shape();
                if (it.getOutputTensor(i).dataType() != DataType.FLOAT32) throw new IllegalArgumentException("split head outputs must be float32 (use int8_split, not int8io)");
                if (o.length == 3 && o[1] == 64 && o[2] == N) { boxBuf = direct(it.getOutputTensor(i).numBytes()); outs.put(i, boxBuf); }
                else if (o.length == 3 && o[1] == 80 && o[2] == N) { clsBuf = direct(it.getOutputTensor(i).numBytes()); outs.put(i, clsBuf); }
                else throw new IllegalArgumentException("unexpected split output " + java.util.Arrays.toString(o));
            }
            if (boxBuf == null || clsBuf == null) throw new IllegalArgumentException("split head needs box_dist [1,64,5040] + cls [1,80,5040]");
            head = null; box = new float[64 * N]; cls = new float[80 * N];
        } else throw new IllegalArgumentException(no + " outputs");
        Interpreter.Options po = new Interpreter.Options();
        po.setNumThreads(1);
        post = new Interpreter(asset(ctx, split ? "post_split.tflite" : "post_std.tflite"), po);
        maxBuf = direct(N * 4);
        boxMaxBuf = direct(4);
        for (int i = 0; i < post.getOutputTensorCount(); i++) postOuts.put(i, post.getOutputTensor(i).numElements() == N ? maxBuf : boxMaxBuf);
    }

    /**
     * gpuModel: std-head float model for the GPU delegate (may be null) · cpuModel: CPU fallback (int8 split preferred; null = gpuModel on CPU).
     * markerDir: where the "GPU attempt in progress" marker lives (a native crash during the attempt leaves it behind -> next start skips the GPU).
     */
    static Infer open(Context ctx, File gpuModel, File cpuModel, File markerDir, boolean allowGpu, StringBuilder log) throws Exception {
        File marker = new File(markerDir, "gpu_attempt");
        if (gpuModel != null && allowGpu) {
            String sig = gpuModel.getAbsolutePath() + ":" + gpuModel.length() + ":" + gpuModel.lastModified();
            String prev = marker.exists() ? read(marker) : null;
            if (sig.equals(prev)) {
                log.append("GPU skipped: the last GPU attempt with this model killed the process (delete ").append(marker).append(" or start with --ez retry_gpu true). ");
            } else {
                write(marker, sig);
                Interpreter i = null; GpuDelegate g = null;
                long t0 = System.nanoTime();
                try {
                    // exactly the options measured on the car by the bench app (default backend = OpenCL there, ~236 ms fp16)
                    GpuDelegateFactory.Options go = new GpuDelegateFactory.Options().setPrecisionLossAllowed(true).setQuantizedModelsAllowed(true);
                    g = new GpuDelegate(go);
                    Interpreter.Options o = new Interpreter.Options();
                    o.addDelegate(g);
                    i = new Interpreter(map(gpuModel), o);
                    Infer inf = new Infer(i, g, "gpu", gpuModel.getAbsolutePath(), (System.nanoTime() - t0) / 1_000_000, ctx);
                    inf.warmup();
                    marker.delete();
                    log.append("GPU delegate OK (init ").append(inf.initMs).append(" ms). ");
                    return inf;
                } catch (Throwable t) {
                    Log.w(TAG, "GPU delegate failed", t);
                    log.append("GPU delegate failed: ").append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append(". ");
                    try { if (i != null) i.close(); } catch (Throwable ignored) {}
                    try { if (g != null) g.close(); } catch (Throwable ignored) {}
                    marker.delete();
                }
            }
        }
        File m = cpuModel != null ? cpuModel : gpuModel;
        if (m == null) throw new IllegalStateException("no model file");
        long t0 = System.nanoTime();
        Interpreter.Options o = new Interpreter.Options();
        o.setNumThreads(2);                 // modest: the head unit also runs maps/media
        Interpreter ci = new Interpreter(map(m), o);
        Infer inf = new Infer(ci, null, ci.getOutputTensorCount() == 2 ? "cpu-int8" : "cpu", m.getAbsolutePath(), 0, ctx);   // split head = the int8 export
        inf.warmup();
        log.append("CPU model ").append(m.getName()).append(" (").append((System.nanoTime() - t0) / 1_000_000).append(" ms init). ");
        return inf;
    }

    private void warmup() {
        ByteBuffer in = direct(384 * 640 * 3 * 4);
        run(in);
    }

    /** input: float32 NHWC [1,384,640,3] (GlRemap tensor). Fills the head arrays + the per-anchor max. */
    void run(ByteBuffer input) {
        input.position(0);
        for (Object o : outs.values()) ((ByteBuffer) o).clear();
        it.runForMultipleInputsOutputs(new Object[]{input}, outs);
        ByteBuffer sc = split ? clsBuf : headBuf;
        sc.position(0);
        maxBuf.clear(); boxMaxBuf.clear();
        post.runForMultipleInputsOutputs(new Object[]{sc}, postOuts);
        maxBuf.position(0);
        maxBuf.asFloatBuffer().get(mx);
        lastBoxMax = split ? 0 : boxMaxBuf.getFloat(0);
        if (split) { boxBuf.position(0); boxBuf.asFloatBuffer().get(box); clsBuf.position(0); clsBuf.asFloatBuffer().get(cls); }
        else { headBuf.position(0); headBuf.asFloatBuffer().get(head); }
    }

    /** decode the last run(): only anchors whose best class score passes conf are looked at */
    List<Detector.Det> decode(double conf, Calib c, int[] keep) {
        float thr = split ? (float) (Math.log(conf / (1 - conf)) - 1e-4) : (float) (conf - 1e-6);
        int m = 0;
        for (int i = 0; i < N; i++) if (mx[i] > thr) idx[m++] = i;
        lastCandidates = m;
        if (split) return Detector.decodeSplit(box, cls, N, 80, conf, c.nmsIou, keep, true, c.maxDet, c, idx, m);
        return Detector.decode(head, N, 84, true, conf, c.nmsIou, keep, true, c.maxDet, c, idx, m, lastBoxMax <= 2f);
    }

    @Override public void close() {
        try { if (it != null) it.close(); } catch (Throwable ignored) {}
        try { if (post != null) post.close(); } catch (Throwable ignored) {}
        try { if (gpu != null) gpu.close(); } catch (Throwable ignored) {}
        it = null; post = null; gpu = null;
    }

    static ByteBuffer direct(int n) { return ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder()); }

    private static MappedByteBuffer map(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f); FileChannel ch = in.getChannel()) {
            return ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
        }
    }

    private static MappedByteBuffer asset(Context ctx, String name) throws Exception {
        AssetFileDescriptor fd = ctx.getAssets().openFd(name);
        try (FileInputStream in = new FileInputStream(fd.getFileDescriptor()); FileChannel ch = in.getChannel()) {
            return ch.map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getDeclaredLength());
        }
    }

    private static String read(File f) {
        try (FileInputStream in = new FileInputStream(f)) { byte[] b = new byte[(int) Math.min(f.length(), 4096)]; int n = in.read(b); return n <= 0 ? "" : new String(b, 0, n, "UTF-8"); }
        catch (Throwable t) { return ""; }
    }

    private static void write(File f, String s) {
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(s.getBytes("UTF-8")); o.getFD().sync(); } catch (Throwable ignored) {}
    }
}
