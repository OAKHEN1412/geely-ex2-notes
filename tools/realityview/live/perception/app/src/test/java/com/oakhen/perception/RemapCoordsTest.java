package com.oakhen.perception;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import com.oakhen.rv.Calib;
import com.oakhen.rv.ImageOps;
import com.oakhen.rv.RemapTable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Random;
import org.junit.Test;

/**
 * The GPU path's tables and integer maths, checked on the JVM against the parity-tested Java reference:
 *  - RemapCoords (what GlRemap pass 1 samples) == RemapTable taps for all 4 cameras (validity, raw pixel, weights)
 *  - pass-2 arithmetic (the exact fp32 decomposition used in FS_OUT) == ImageOps.resizeLinear, bit for bit
 */
public class RemapCoordsTest {
    static Path fx(String n) { return Paths.get("../../fixtures").resolve(n); }

    static Calib calib() throws Exception {
        return Calib.parse(new String(Files.readAllBytes(fx("rv_live_calib.json")), "UTF-8"));
    }

    @Test public void coordsEqualRemapTableTaps() throws Exception {
        Calib c = calib();
        RemapTable rt = new RemapTable(c);
        int seg = c.rawSegW, checked = 0, valid = 0;
        for (int ci = 0; ci < 4; ci++) {
            RemapCoords rc = RemapCoords.build(c, ci);
            for (int p = 0; p < c.vw * c.vh; p++) {
                assertEquals(rt.wx[ci][p], rc.w[p * 4], 0f);
                assertEquals(rt.wy[ci][p], rc.w[p * 4 + 1], 0f);
                for (int t = 0; t < 4; t++) {
                    float rx = rc.tap[p * 4 + (t & 1)], ry = rc.tap[p * 4 + 2 + (t >> 1)];
                    int off = rx < 0 || ry < 0 ? -1 : (int) ry * seg + (int) rx;
                    assertEquals("cam " + ci + " px " + p + " tap " + t, rt.offs[ci][p * 4 + t], off);
                    checked++; if (off >= 0) valid++;
                }
            }
        }
        System.out.printf("RemapCoords == RemapTable: %d taps (%d valid)%n", checked, valid);
        assertTrue(valid > checked / 2);
    }

    /** FS_OUT.rsz() transcribed with float32 arithmetic; must equal ImageOps' int maths exactly (all intermediates < 2^24) */
    static int shaderResize(float s00, float s01, float s10, float s11, float[] cx, int dx, float[] cy, int dy) {
        float xa0 = cx[dx * 4 + 2], xa1 = cx[dx * 4 + 3], yb0 = cy[dy * 4 + 2], yb1 = cy[dy * 4 + 3];
        float ra = s00 * xa0 + s01 * xa1, rb = s10 * xa0 + s11 * xa1;
        float ah = (float) Math.floor(ra / 1024f), al = ra - ah * 1024f, bh = (float) Math.floor(rb / 1024f), bl = rb - bh * 1024f;
        float H = ah * yb0 + bh * yb1, L = al * yb0 + bl * yb1;
        float hq = (float) Math.floor(H / 4096f), hr = H - hq * 4096f;
        return (int) Math.min(hq + (float) Math.floor((hr * 1024f + L + 2097152f) / 4194304f), 255f);
    }

    @Test public void pass2IntegerMathEqualsImageOps() throws Exception {
        Calib c = calib();
        float[] cx = RemapCoords.resizeCoefs(c.vw, c.yoloW), cy = RemapCoords.resizeCoefs(c.vh, c.yoloH);
        byte[] src = new byte[c.vw * c.vh * 3];
        Path ev = fx("expected_views.bin");
        if (Files.exists(ev)) System.arraycopy(Files.readAllBytes(ev), 0, src, 0, src.length);
        else new Random(3).nextBytes(src);
        Random rnd = new Random(7);
        for (int round = 0; round < 3; round++) {
            if (round == 1) for (int i = 0; i < src.length; i++) src[i] = (byte) (rnd.nextBoolean() ? 255 : 0);   // extremes
            if (round == 2) rnd.nextBytes(src);
            byte[] ref = new byte[c.yoloW * c.yoloH * 3];
            ImageOps.resizeLinear(src, c.vw, c.vh, ref, c.yoloW, c.yoloH);
            for (int dy = 0; dy < c.yoloH; dy++) for (int dx = 0; dx < c.yoloW; dx++) for (int ch = 0; ch < 3; ch++) {
                int x0 = (int) cx[dx * 4], x1 = (int) cx[dx * 4 + 1], y0 = (int) cy[dy * 4], y1 = (int) cy[dy * 4 + 1];
                int v = shaderResize(src[(y0 * c.vw + x0) * 3 + ch] & 255, src[(y0 * c.vw + x1) * 3 + ch] & 255,
                        src[(y1 * c.vw + x0) * 3 + ch] & 255, src[(y1 * c.vw + x1) * 3 + ch] & 255, cx, dx, cy, dy);
                assertEquals("round " + round + " at " + dx + "," + dy + "," + ch, ref[(dy * c.yoloW + dx) * 3 + ch] & 255, v);
            }
        }
    }

    @Test public void lutBytesAreTheModelInputFloats() {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int k = 0; k < 256; k++) {
            b.putFloat(0, k / 255f);
            assertEquals(k / 255f, b.getFloat(0), 0f);
            assertEquals(k, Math.round(b.getFloat(0) * 255f));
        }
    }
}
