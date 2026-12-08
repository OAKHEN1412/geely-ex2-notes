package com.oakhen.rv;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** YOLO11 head decode + NMS, mirror of export/decode_numpy.py (= ultralytics non_max_suppression, multi_label=False, then scale_boxes for the letterboxed 640x380 view). */
public final class Detector {
    private Detector() {}

    public static final class Det {
        public final float x1, y1, x2, y2, conf; public final int cls;
        public Det(float x1, float y1, float x2, float y2, float conf, int cls) { this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2; this.conf = conf; this.cls = cls; }
    }

    /**
     * @param head   row-major head output; if chanFirst the layout is [4+nc][n] else [n][4+nc]
     * @param keep   COCO class ids to keep (the best class over ALL classes is taken first, like ultralytics)
     */
    public static List<Det> decode(float[] head, int n, int nch, boolean chanFirst, double conf, double iou, int[] keep, boolean agnostic, int maxDet, Calib c) {
        return decode(head, n, nch, chanFirst, conf, iou, keep, agnostic, maxDet, c, null, 0, false);
    }

    /**
     * Same as {@link #decode(float[], int, int, boolean, double, double, int[], boolean, int, Calib)} but only the anchors
     * idx[0..nIdx) (ascending) are examined and the "normalised boxes" test (max box value over ALL anchors <= 2) is supplied by the caller.
     * The result is identical to the full decode whenever idx holds every anchor whose best class score is > conf.
     * Used on the head unit (Java interpreted): a native TFLite reduction finds those anchors so Java never scans 80 x 5040 scores.
     * idx == null = all anchors (normalisedHint ignored, computed here).
     */
    public static List<Det> decode(float[] head, int n, int nch, boolean chanFirst, double conf, double iou, int[] keep, boolean agnostic, int maxDet, Calib c,
                                   int[] idx, int nIdx, boolean normalisedHint) {
        boolean normalised = normalisedHint;
        if (idx == null) {
            normalised = false;
            float maxBox = 0;
            for (int i = 0; i < n; i++) for (int k = 0; k < 4; k++) maxBox = Math.max(maxBox, chanFirst ? head[k * n + i] : head[i * nch + k]);
            if (maxBox <= 2.0f) normalised = true;
        }
        List<float[]> cand = new ArrayList<>();                       // x1,y1,x2,y2,conf,cls
        for (int ii = 0, m = idx == null ? n : nIdx; ii < m; ii++) {
            int i = idx == null ? ii : idx[ii];
            int bj = 0; float bs = -1;
            for (int j = 4; j < nch; j++) {
                float v = chanFirst ? head[j * n + i] : head[i * nch + j];
                if (v > bs) { bs = v; bj = j - 4; }
            }
            if (!(bs > conf)) continue;
            boolean in = false;
            for (int k : keep) if (k == bj) { in = true; break; }
            if (!in) continue;
            float cx = chanFirst ? head[i] : head[i * nch], cy = chanFirst ? head[n + i] : head[i * nch + 1];
            float w = chanFirst ? head[2 * n + i] : head[i * nch + 2], h = chanFirst ? head[3 * n + i] : head[i * nch + 3];
            if (normalised) { cx *= c.inW; w *= c.inW; cy *= c.inH; h *= c.inH; }
            cand.add(new float[]{cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, bs, bj});
        }
        return nmsAndScale(cand, iou, agnostic, maxDet, c);
    }

    private static List<Det> nmsAndScale(List<float[]> cand, double iou, boolean agnostic, int maxDet, Calib c) {
        cand.sort((a, b) -> Float.compare(b[4], a[4]));              // stable, descending conf (np.argsort(-s, stable))
        List<float[]> kept = new ArrayList<>();
        boolean[] dead = new boolean[cand.size()];
        for (int i = 0; i < cand.size(); i++) {
            if (dead[i]) continue;
            float[] a = cand.get(i);
            kept.add(a);
            for (int j = i + 1; j < cand.size(); j++) {
                if (dead[j]) continue;
                float[] b = cand.get(j);
                if (!agnostic && a[5] != b[5]) continue;
                if (iou(a, b) > iou) dead[j] = true;
            }
        }
        int top = (c.inH - c.yoloH) / 2;
        List<Det> out = new ArrayList<>();
        for (int i = 0; i < Math.min(maxDet, kept.size()); i++) {
            float[] a = kept.get(i);
            float y1 = clamp(a[1] - top, c.yoloH), y2 = clamp(a[3] - top, c.yoloH);
            out.add(new Det(clamp(a[0], c.yoloW), y1, clamp(a[2], c.yoloW), y2, a[4], (int) a[5]));
        }
        return out;
    }


    /**
     * "split" head (int8 models): boxDist [64][n] DFL logits (4 sides x 16 bins), clsLogits [80][n] (channel-first, row-major). Mirror of decode_numpy.decode_split.
     * Candidates are picked on the class logit; DFL softmax + anchor decode only run for the survivors.
     */
    public static List<Det> decodeSplit(float[] boxDist, float[] clsLogits, int n, int nc, double conf, double iou, int[] keep, boolean agnostic, int maxDet, Calib c) {
        return decodeSplit(boxDist, clsLogits, n, nc, conf, iou, keep, agnostic, maxDet, c, null, 0);
    }

    /** decodeSplit restricted to anchors idx[0..nIdx) (ascending); identical result whenever idx holds every anchor with sigmoid(best logit) > conf. idx == null = all. */
    public static List<Det> decodeSplit(float[] boxDist, float[] clsLogits, int n, int nc, double conf, double iou, int[] keep, boolean agnostic, int maxDet, Calib c,
                                        int[] idx, int nIdx) {
        int[] strides = {8, 16, 32};
        int[] levelStart = new int[4];
        for (int l = 0; l < 3; l++) levelStart[l + 1] = levelStart[l] + (c.inH / strides[l]) * (c.inW / strides[l]);
        List<float[]> cand = new ArrayList<>();
        for (int ii = 0, m = idx == null ? n : nIdx; ii < m; ii++) {
            int i = idx == null ? ii : idx[ii];
            int bj = 0; float bm = -Float.MAX_VALUE;
            for (int j = 0; j < nc; j++) { float v = clsLogits[j * n + i]; if (v > bm) { bm = v; bj = j; } }
            double p = 1.0 / (1.0 + Math.exp(-(double) bm));
            if (!(p > conf)) continue;
            boolean in = false;
            for (int k : keep) if (k == bj) { in = true; break; }
            if (!in) continue;
            int lv = i < levelStart[1] ? 0 : (i < levelStart[2] ? 1 : 2);
            int s = strides[lv], gw = c.inW / s, loc = i - levelStart[lv];
            double ax = loc % gw + 0.5, ay = loc / gw + 0.5;
            double[] dist = new double[4];
            for (int side = 0; side < 4; side++) {
                double mx = -Double.MAX_VALUE;
                for (int b = 0; b < 16; b++) mx = Math.max(mx, boxDist[(side * 16 + b) * n + i]);
                double sum = 0, acc = 0;
                for (int b = 0; b < 16; b++) { double e = Math.exp(boxDist[(side * 16 + b) * n + i] - mx); sum += e; acc += e * b; }
                dist[side] = acc / sum;
            }
            cand.add(new float[]{(float) ((ax - dist[0]) * s), (float) ((ay - dist[1]) * s), (float) ((ax + dist[2]) * s), (float) ((ay + dist[3]) * s), (float) p, bj});
        }
        return nmsAndScale(cand, iou, agnostic, maxDet, c);
    }

    private static float clamp(float v, int hi) { return v < 0 ? 0 : (v > hi ? hi : v); }

    private static float iou(float[] a, float[] b) {
        float x1 = Math.max(a[0], b[0]), y1 = Math.max(a[1], b[1]), x2 = Math.min(a[2], b[2]), y2 = Math.min(a[3], b[3]);
        float inter = Math.max(x2 - x1, 0) * Math.max(y2 - y1, 0);
        float ua = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter;
        return inter / Math.max(ua, 1e-9f);
    }
}
