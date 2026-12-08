package com.oakhen.perfbench;

import android.content.Context;

import com.oakhen.rv.Calib;
import com.oakhen.rv.Detector;
import com.oakhen.rv.Ego;
import com.oakhen.rv.ImageOps;
import com.oakhen.rv.KTracker;
import com.oakhen.rv.RemapTable;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Times the plain-Java pieces of the Reality View pipeline on the device (the head unit reportedly runs with the Dalvik JIT disabled -> everything is interpreted):
 *   table build, raw YUYV -> 4 views, view -> 640x384 model input, YOLO head decode+NMS, box->ego, tracker update.
 */
final class JavaBench {
    private JavaBench() {}

    static void run(Context ctx, Report rep, int runs) {
        try {
            rep.log("START JAVA geometry pipeline (plain Java, " + runs + " runs)");
            Calib c;
            try (InputStream in = ctx.getAssets().open("rv_live_calib.json")) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                c = Calib.parse(bo.toString("UTF-8"));
            }
            long t0 = System.nanoTime();
            RemapTable t = new RemapTable(c);
            rep.log(String.format(java.util.Locale.US, "JAVA remap_table_build_ms=%.0f", (System.nanoTime() - t0) / 1e6));

            byte[] raw = new byte[5120 * 800 * 2];
            new Random(1).nextBytes(raw);
            byte[] view = new byte[c.vw * c.vh * 3], inp = new byte[c.inW * c.inH * 3];
            double[] views = new double[runs], resize = new double[runs], decode = new double[runs], ego = new double[runs], trk = new double[runs];
            float[] head = new float[84 * 5040];
            Random r = new Random(2);
            for (int i = 0; i < head.length; i++) head[i] = r.nextFloat() * 0.3f;
            for (int i = 0; i < 5040; i++) { head[i] = 100 + r.nextInt(400); head[5040 + i] = 100 + r.nextInt(200); head[2 * 5040 + i] = 30 + r.nextInt(100); head[3 * 5040 + i] = 20 + r.nextInt(80); }
            for (int k = 0; k < 40; k++) head[(4 + 2) * 5040 + r.nextInt(5040)] = 0.5f + r.nextFloat() * 0.5f;     // some "car" anchors
            Ego eg = new Ego(c);
            KTracker kt = new KTracker(c);
            List<Ego.Box> boxes = new ArrayList<>();
            for (int k = 0; k < 8; k++) boxes.add(new Ego.Box(100 + 40 * k, 200, 160 + 40 * k, 300, "car", 0.8));
            for (int i = -1; i < runs; i++) {
                long a = System.nanoTime();
                for (int ci = 0; ci < 4; ci++) t.render(raw, ci, view);
                long b2 = System.nanoTime();
                for (int ci = 0; ci < 4; ci++) ImageOps.toYoloInput(c, view, inp);
                long c2 = System.nanoTime();
                List<Detector.Det> d = Detector.decode(head, 5040, 84, true, 0.35, 0.7, new int[]{0, 1, 2, 3, 5, 7}, true, 300, c);
                long d2 = System.nanoTime();
                List<Ego.Obj> objs = new ArrayList<>();
                for (int ci = 0; ci < 4; ci++) objs.addAll(eg.boxesToObjs(ci, boxes));
                List<Ego.Obj> merged = eg.merge(objs);
                long e2 = System.nanoTime();
                List<KTracker.Det> kd = new ArrayList<>();
                for (Ego.Obj o : merged) kd.add(new KTracker.Det(o.cls, o.conf, o.x, o.y, o.cross));
                kt.update(kd);
                long f2 = System.nanoTime();
                if (i >= 0) { views[i] = (b2 - a) / 1e6; resize[i] = (c2 - b2) / 1e6; decode[i] = (d2 - c2) / 1e6; ego[i] = (e2 - d2) / 1e6; trk[i] = (f2 - e2) / 1e6; }
            }
            rep.log(String.format(java.util.Locale.US, "RESULT JAVA median_ms: raw->4views=%.1f  4x(resize+letterbox)=%.1f  head decode+NMS(1 cam)=%.1f  box->ego(4 cams,8 boxes each)=%.2f  tracker=%.3f",
                    med(views), med(resize), med(decode), med(ego), med(trk)));
        } catch (Throwable e) {
            rep.log("ERROR JAVA bench : " + e);
            android.util.Log.e(Report.TAG, "java bench", e);
        }
    }

    private static double med(double[] a) { double[] s = a.clone(); Arrays.sort(s); return s[s.length / 2]; }
}
