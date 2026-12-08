package com.oakhen.rv;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

class RawPipelineTest {
    @Test void rawFrameToViewsAndYoloInput() throws Exception {
        Calib c = Fx.calib();
        byte[] raw = Files.readAllBytes(Fx.need("raw_frame.yuyv"));
        assertEquals(5120 * 800 * 2, raw.length);
        byte[] expViews = Files.readAllBytes(Fx.need("expected_views.bin"));
        byte[] expIn = Files.readAllBytes(Fx.need("expected_yolo_in.bin"));
        RemapTable t = new RemapTable(c);
        int vn = c.vw * c.vh * 3, in = c.inW * c.inH * 3;
        long ns = 0; int worstView = 0, worstIn = 0; long viewDiffer = 0;
        byte[] v = new byte[vn], inp = new byte[in];
        for (int ci = 0; ci < 4; ci++) {
            long t0 = System.nanoTime();
            t.render(raw, ci, v);
            ns += System.nanoTime() - t0;
            for (int i = 0; i < vn; i++) { int d = Math.abs((v[i] & 255) - (expViews[ci * vn + i] & 255)); worstView = Math.max(worstView, d); if (d != 0) viewDiffer++; }
            ImageOps.toYoloInput(c, v, inp);
            // yolo-input check uses the *expected* view as source too, so resize/letterbox error is isolated from remap error
            byte[] ev = new byte[vn]; System.arraycopy(expViews, ci * vn, ev, 0, vn);
            byte[] inp2 = new byte[in]; ImageOps.toYoloInput(c, ev, inp2);
            for (int i = 0; i < in; i++) worstIn = Math.max(worstIn, Math.abs((inp2[i] & 255) - (expIn[ci * in + i] & 255)));
        }
        System.out.printf("raw->view: worst |diff| %d levels, %d of %d bytes differ; resize+letterbox vs cv2: worst %d levels; render 4 cams %.0f ms (JVM, JIT on)%n", worstView, viewDiffer, 4L * vn, worstIn, ns / 1e6);
        assertTrue(worstView <= 1, "views must match the numpy reference within 1 level");
        assertTrue(worstIn <= 1, "cv2.resize(INTER_LINEAR)+letterbox clone must be within 1 level");
    }

    @Test void letterboxGeometry() throws Exception {
        Calib c = Fx.calib();
        byte[] v = new byte[c.vw * c.vh * 3];
        java.util.Arrays.fill(v, (byte) 200);
        byte[] out = new byte[c.inW * c.inH * 3];
        int top = ImageOps.toYoloInput(c, v, out);
        assertEquals(2, top);
        assertEquals(114, out[0] & 255);                                   // pad rows
        assertEquals(114, out[(c.inH - 1) * c.inW * 3] & 255);
        assertEquals(200, out[(2 * c.inW + 5) * 3 + 1] & 255);             // content starts at row 2
    }
}
