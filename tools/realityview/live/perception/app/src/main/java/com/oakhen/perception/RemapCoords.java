package com.oakhen.perception;

import com.oakhen.rv.Calib;
import com.oakhen.rv.Geometry;
import com.oakhen.rv.ImageOps;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;

/**
 * Lookup tables for the GPU remap (GlRemap), built once per camera on the CPU and cached in a file
 * (Java is interpreted on the head unit: ~120k fisheye projections take seconds, so the build happens once, not per start).
 *
 * Same maths as {@link com.oakhen.rv.RemapTable}: view pixel -> fractional cell coords (u,v) -> 4 bilinear taps
 * (x0..x0+1, y0..y0+1) -> each through the CarCamGl nearest rule into the raw 1280x800 camera segment.
 * Per view pixel we store the RAW coordinates of the two tap columns / rows (-1 = outside the cell) and the weights:
 *   tap[p*4..] = rx(x0), rx(x0+1), ry(y0), ry(y0+1)     w[p*4..] = wx, wy, 0, 0
 * A tap is valid iff its rx >= 0 and ry >= 0 - exactly RemapTable's offs[] != -1 (proved in RemapCoordsTest).
 */
final class RemapCoords {
    final int vw, vh;
    final float[] tap, w;

    private RemapCoords(int vw, int vh) { this.vw = vw; this.vh = vh; tap = new float[vw * vh * 4]; w = new float[vw * vh * 4]; }

    static RemapCoords build(Calib c, int ci) {
        RemapCoords r = new RemapCoords(c.vw, c.vh);
        int[] rx = nearest(c.cellW, c.rawSegW), ry = nearest(c.cellH, c.rawSegH);
        double[][] R = Geometry.camR(c.cams[ci].yaw, c.cams[ci].pitch, c.cams[ci].roll);
        double[] c0 = {R[0][0], R[0][1], R[0][2]}, c1 = {R[1][0], R[1][1], R[1][2]}, c2 = {R[2][0], R[2][1], R[2][2]};
        double[] dir = new double[3], uv = new double[2];
        for (int row = 0; row < c.vh; row++) for (int col = 0; col < c.vw; col++) {
            Geometry.viewDir(c, ci, col, row, dir);
            Geometry.project(c, ci, c0, c1, c2, dir, uv);
            int x0 = (int) Math.floor(uv[0]), y0 = (int) Math.floor(uv[1]);
            int p = (row * c.vw + col) * 4;
            r.tap[p] = x0 >= 0 && x0 < c.cellW ? rx[x0] : -1;
            r.tap[p + 1] = x0 + 1 >= 0 && x0 + 1 < c.cellW ? rx[x0 + 1] : -1;
            r.tap[p + 2] = y0 >= 0 && y0 < c.cellH ? ry[y0] : -1;
            r.tap[p + 3] = y0 + 1 >= 0 && y0 + 1 < c.cellH ? ry[y0 + 1] : -1;
            r.w[p] = (float) (uv[0] - x0);
            r.w[p + 1] = (float) (uv[1] - y0);
        }
        return r;
    }

    /** same rule as RemapTable.nearest (cell pixel i -> raw pixel floor((i+0.5)/cellN*rawN), exact integers) */
    static int[] nearest(int cellN, int rawN) {
        int[] r = new int[cellN];
        for (int i = 0; i < cellN; i++) r[i] = (int) (((2L * i + 1) * rawN) / (2L * cellN));
        return r;
    }

    /** cv2 INTER_LINEAR coefficients for one axis as GPU texels: (src index, clamped src index + 1, weight0, weight1) */
    static float[] resizeCoefs(int srcN, int dstN) {
        int[] idx = new int[dstN], a0 = new int[dstN], a1 = new int[dstN];
        ImageOps.coefs(srcN, dstN, idx, a0, a1);
        float[] t = new float[dstN * 4];
        for (int d = 0; d < dstN; d++) { t[d * 4] = idx[d]; t[d * 4 + 1] = Math.min(idx[d] + 1, srcN - 1); t[d * 4 + 2] = a0[d]; t[d * 4 + 3] = a1[d]; }
        return t;
    }

    /** load from cache file if it was made from the same calibration text + camera, else build and save */
    static RemapCoords cached(Calib c, String calibJson, int ci, File dir) {
        File f = new File(dir, "remap_cam" + ci + "_" + Integer.toHexString(calibJson.hashCode()) + "_v1.bin");
        int n = c.vw * c.vh * 4;
        if (f.length() == 8L + 8L * n) {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 1 << 16))) {
                if (in.readInt() == c.vw && in.readInt() == c.vh) {
                    RemapCoords r = new RemapCoords(c.vw, c.vh);
                    byte[] b = new byte[n * 4];
                    in.readFully(b);
                    java.nio.ByteBuffer.wrap(b).asFloatBuffer().get(r.tap);
                    in.readFully(b);
                    java.nio.ByteBuffer.wrap(b).asFloatBuffer().get(r.w);
                    return r;
                }
            } catch (Throwable ignored) {}
        }
        RemapCoords r = build(c, ci);
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f), 1 << 16))) {
            out.writeInt(c.vw); out.writeInt(c.vh);
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(n * 4);
            b.asFloatBuffer().put(r.tap);
            out.write(b.array());
            b.clear(); b.asFloatBuffer().put(r.w);
            out.write(b.array());
        } catch (Throwable ignored) {}
        return r;
    }
}
