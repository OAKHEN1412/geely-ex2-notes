package com.oakhen.rv;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class RemapTableTest {
    @Test void tapsMatchPython() throws Exception {
        Calib c = Fx.calib();
        long t0 = System.nanoTime();
        RemapTable t = new RemapTable(c);
        System.out.printf("RemapTable.build: %.0f ms%n", (System.nanoTime() - t0) / 1e6);
        ByteBuffer b = Fx.bin("remap_taps.bin");
        int n = c.vw * c.vh, idxMismatch = 0; double worstW = 0;
        for (int ci = 0; ci < 4; ci++) {
            int[] idx = new int[n * 4]; float[] wx = new float[n], wy = new float[n];
            for (int i = 0; i < idx.length; i++) idx[i] = b.getInt();
            for (int i = 0; i < n; i++) wx[i] = b.getFloat();
            for (int i = 0; i < n; i++) wy[i] = b.getFloat();
            for (int p = 0; p < n; p++) {
                worstW = Math.max(worstW, Math.max(Math.abs(wx[p] - t.wx[ci][p]), Math.abs(wy[p] - t.wy[ci][p])));
                for (int k = 0; k < 4; k++) if (idx[p * 4 + k] != t.offs[ci][p * 4 + k]) idxMismatch++;
            }
        }
        System.out.printf("remap taps: %d index mismatches of %d, worst weight diff %.2e px%n", idxMismatch, 4 * n * 4, worstW);
        assertEquals(0, idxMismatch, "tap offsets must be bit-exact");
        assertTrue(worstW < 1e-4, "bilinear weights within 1e-4 px (spec: 0.5 px)");
    }

    @Test void nearestRuleIsCarCamGlRule() {
        int[] r = RemapTable.nearest(768, 1280);
        for (int i = 0; i < 768; i++) assertEquals((int) Math.floor((i + 0.5) / 768.0 * 1280.0), r[i]);
    }
}
