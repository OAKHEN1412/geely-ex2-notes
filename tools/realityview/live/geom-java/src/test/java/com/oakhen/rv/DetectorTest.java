package com.oakhen.rv;

import static com.oakhen.rv.MiniJson.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DetectorTest {
    @Test void decodeMatchesNumpyAndUltralytics() throws Exception {
        Calib c = Fx.calib();
        Map<String, Object> fx = obj(Fx.json("decoder_case.json"));
        List<Object> shape = arr(fx.get("shape"));
        int nch = (int) num(shape.get(1)), n = (int) num(shape.get(2));
        ByteBuffer b = Fx.bin("head_sample.bin");
        float[] head = new float[nch * n];
        for (int i = 0; i < head.length; i++) head[i] = b.getFloat();
        int[] keep = {0, 1, 2, 3, 5, 7};
        double worst = 0; int total = 0;
        for (Object co : arr(fx.get("cases"))) {
            Map<String, Object> cs = obj(co);
            List<Detector.Det> got = Detector.decode(head, n, nch, true, num(cs.get("conf")), c.nmsIou, keep, (Boolean) cs.get("agnostic"), c.maxDet, c);
            List<Object> exp = arr(cs.get("dets"));
            assertEquals(exp.size(), got.size(), "count for conf " + cs.get("conf"));
            for (int i = 0; i < exp.size(); i++) {
                List<Object> e = arr(exp.get(i)); Detector.Det g = got.get(i);
                worst = Math.max(worst, Math.abs(num(e.get(0)) - g.x1)); worst = Math.max(worst, Math.abs(num(e.get(1)) - g.y1));
                worst = Math.max(worst, Math.abs(num(e.get(2)) - g.x2)); worst = Math.max(worst, Math.abs(num(e.get(3)) - g.y2));
                worst = Math.max(worst, Math.abs(num(e.get(4)) - g.conf));
                assertEquals((int) num(e.get(5)), g.cls); total++;
            }
        }
        System.out.printf("decoder: %d boxes, worst diff vs numpy decoder %.2e%n", total, worst);
        assertTrue(total > 0);
        assertTrue(worst < 1e-3);
        // and the numpy decoder itself was cross-checked against ultralytics.predict() in make_fixtures.py (see summary.json)
        List<Object> ultra = arr(fx.get("ultralytics"));
        List<Detector.Det> g35 = Detector.decode(head, n, nch, true, 0.35, 0.7, keep, true, 300, c);
        assertEquals(ultra.size(), g35.size());
        for (int i = 0; i < ultra.size(); i++) assertEquals(num(arr(ultra.get(i)).get(0)), g35.get(i).x1, 1e-3);
    }

    @Test void splitHeadMatchesNumpy() throws Exception {
        Calib c = Fx.calib();
        Map<String, Object> fx = obj(Fx.json("decoder_split_case.json"));
        ByteBuffer bb = Fx.bin("split_box_dist.bin"), cb = Fx.bin("split_cls_logits.bin");
        int n = 5040;
        float[] bd = new float[64 * n], cl = new float[80 * n];
        for (int i = 0; i < bd.length; i++) bd[i] = bb.getFloat();
        for (int i = 0; i < cl.length; i++) cl[i] = cb.getFloat();
        int[] keep = {0, 1, 2, 3, 5, 7};
        double worst = 0; int total = 0;
        for (Object co : arr(fx.get("cases"))) {
            Map<String, Object> cs = obj(co);
            List<Detector.Det> got = Detector.decodeSplit(bd, cl, n, 80, num(cs.get("conf")), c.nmsIou, keep, (Boolean) cs.get("agnostic"), c.maxDet, c);
            List<Object> exp = arr(cs.get("dets"));
            assertEquals(exp.size(), got.size(), "count for conf " + cs.get("conf"));
            for (int i = 0; i < exp.size(); i++) {
                List<Object> e = arr(exp.get(i)); Detector.Det g = got.get(i);
                worst = Math.max(worst, Math.max(Math.abs(num(e.get(0)) - g.x1), Math.max(Math.abs(num(e.get(1)) - g.y1), Math.max(Math.abs(num(e.get(2)) - g.x2), Math.abs(num(e.get(3)) - g.y2)))));
                worst = Math.max(worst, Math.abs(num(e.get(4)) - g.conf));
                assertEquals((int) num(e.get(5)), g.cls); total++;
            }
        }
        System.out.printf("split decoder: %d boxes, worst diff vs numpy %.2e%n", total, worst);
        assertTrue(total > 0);
        assertTrue(worst < 1e-3);
    }
    /** decode(..., idx) restricted to the anchors a native max-reduction would pick == full decode (std + split head, several thresholds) */
    @Test void candidateDecodeEqualsFullDecode() throws Exception {
        Calib c = Fx.calib();
        int[] keep = {0, 1, 2, 3, 5, 7};
        Map<String, Object> fx = obj(Fx.json("decoder_case.json"));
        int nch = (int) num(arr(fx.get("shape")).get(1)), n = (int) num(arr(fx.get("shape")).get(2));
        ByteBuffer b = Fx.bin("head_sample.bin");
        float[] head = new float[nch * n];
        for (int i = 0; i < head.length; i++) head[i] = b.getFloat();
        float boxMax = 0;
        for (int i = 0; i < 4 * n; i++) boxMax = Math.max(boxMax, head[i]);
        int checked = 0;
        for (double conf : new double[]{0.25, 0.35, 0.55}) {
            int[] idx = new int[n]; int m = 0;
            for (int i = 0; i < n; i++) { float mx = -1; for (int j = 4; j < nch; j++) mx = Math.max(mx, head[j * n + i]); if (mx > conf - 1e-6) idx[m++] = i; }
            assertSame3(Detector.decode(head, n, nch, true, conf, 0.7, keep, true, 300, c), Detector.decode(head, n, nch, true, conf, 0.7, keep, true, 300, c, idx, m, boxMax <= 2f));
            assertTrue(m < n / 10, "prefilter must be selective");
            checked++;
        }
        ByteBuffer bb = Fx.bin("split_box_dist.bin"), cb = Fx.bin("split_cls_logits.bin");
        float[] bd = new float[64 * 5040], cl = new float[80 * 5040];
        for (int i = 0; i < bd.length; i++) bd[i] = bb.getFloat();
        for (int i = 0; i < cl.length; i++) cl[i] = cb.getFloat();
        for (double conf : new double[]{0.25, 0.35, 0.55}) {
            double lt = Math.log(conf / (1 - conf)) - 1e-4;
            int[] idx = new int[5040]; int m = 0;
            for (int i = 0; i < 5040; i++) { float mx = -Float.MAX_VALUE; for (int j = 0; j < 80; j++) mx = Math.max(mx, cl[j * 5040 + i]); if (mx > lt) idx[m++] = i; }
            assertSame3(Detector.decodeSplit(bd, cl, 5040, 80, conf, 0.7, keep, true, 300, c), Detector.decodeSplit(bd, cl, 5040, 80, conf, 0.7, keep, true, 300, c, idx, m));
            checked++;
        }
        assertEquals(6, checked);
    }

    private static void assertSame3(List<Detector.Det> a, List<Detector.Det> b) {
        assertEquals(a.size(), b.size());
        assertTrue(a.size() > 0);
        for (int i = 0; i < a.size(); i++) {
            Detector.Det x = a.get(i), y = b.get(i);
            assertEquals(x.x1, y.x1); assertEquals(x.y1, y.y1); assertEquals(x.x2, y.x2); assertEquals(x.y2, y.y2); assertEquals(x.conf, y.conf); assertEquals(x.cls, y.cls);
        }
    }
}
