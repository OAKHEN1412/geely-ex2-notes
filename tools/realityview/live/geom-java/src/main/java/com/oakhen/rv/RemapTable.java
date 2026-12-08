package com.oakhen.rv;

/**
 * Raw 5120x800 YUYV grid -> 4 equirect "view" images (VWxVH), exactly the images rv3 hands to YOLO (after the 640x380 resize in {@link ImageOps}).
 *
 * rv3 saw the dashcam clip (CarCamGl: nearest-neighbour 0.6x of the raw frame, then H.264) and sampled it with grid_sample(bilinear, zeros padding).
 * We compose both lookups into one table: every view pixel gets 4 taps, each tap = a raw YUYV pixel (cam-local offset y*1280+x, -1 = outside) + bilinear weights.
 * Render: decode the 4 raw pixels with the same BT.601-limited shader maths as CarCamGl, round to 8 bit (as the GPU write did), blend, truncate to 8 bit (as rv3 does).
 */
public final class RemapTable {
    public final int vw, vh, segW;
    public final int[][] offs;            // [cam][pixel*4 + tap]
    public final float[][] wx, wy;        // [cam][pixel]

    private static final int ROW_BYTES = 5120 * 2;

    public RemapTable(Calib c) {
        vw = c.vw; vh = c.vh; segW = c.rawSegW;
        int n = vw * vh;
        offs = new int[4][n * 4]; wx = new float[4][n]; wy = new float[4][n];
        int[] rx = nearest(c.cellW, c.rawSegW), ry = nearest(c.cellH, c.rawSegH);
        double[] dir = new double[3], uv = new double[2];
        for (int ci = 0; ci < 4; ci++) {
            Calib.Cam k = c.cams[ci];
            double[][] R = Geometry.camR(k.yaw, k.pitch, k.roll);
            // R columns are the camera axes; p_cam = (P-pos) @ R  ->  p_cam[j] = dot(P-pos, column j) ; Geometry.project wants the columns' components
            double[] c0 = {R[0][0], R[0][1], R[0][2]}, c1 = {R[1][0], R[1][1], R[1][2]}, c2 = {R[2][0], R[2][1], R[2][2]};
            for (int row = 0; row < vh; row++) for (int col = 0; col < vw; col++) {
                Geometry.viewDir(c, ci, col, row, dir);
                Geometry.project(c, ci, c0, c1, c2, dir, uv);
                int x0 = (int) Math.floor(uv[0]), y0 = (int) Math.floor(uv[1]);
                int p = row * vw + col;
                wx[ci][p] = (float) (uv[0] - x0); wy[ci][p] = (float) (uv[1] - y0);
                for (int t = 0; t < 4; t++) {
                    int xx = x0 + (t & 1), yy = y0 + (t >> 1);
                    offs[ci][p * 4 + t] = (xx >= 0 && xx < c.cellW && yy >= 0 && yy < c.cellH) ? ry[yy] * segW + rx[xx] : -1;
                }
            }
        }
    }

    /** cell pixel i -> raw pixel floor((i+0.5)/cellN*rawN), exact integer arithmetic (the CarCamGl shader rule; never a tie) */
    static int[] nearest(int cellN, int rawN) {
        int[] r = new int[cellN];
        for (int i = 0; i < cellN; i++) r[i] = (int) (((2L * i + 1) * rawN) / (2L * cellN));
        return r;
    }

    /** decode raw pixel (cam ci, cam-local offset) into 8-bit RGB as the CarCamGl shader + 8-bit framebuffer would write it. out[0..2] = R,G,B */
    private void decode(byte[] raw, int ci, int off, int[] out) {
        int y = off / segW, x = ci * segW + off % segW;
        int t = y * ROW_BYTES + (x >> 1) * 4;
        float yy = ((raw[t + ((x & 1) == 0 ? 0 : 2)] & 255) / 255.0f);
        float u = (raw[t + 1] & 255) / 255.0f - 0.5f, v = (raw[t + 3] & 255) / 255.0f - 0.5f;
        yy = (yy - 0.0625f) * 1.164f;
        float r = yy + 1.596f * v, g = yy - 0.391f * u - 0.813f * v, b = yy + 2.018f * u;
        out[0] = q8(r); out[1] = q8(g); out[2] = q8(b);
    }

    private static int q8(float f) {
        f = f < 0 ? 0 : (f > 1 ? 1 : f);
        return (int) Math.floor(f * 255f + 0.5f);
    }

    /** raw: 5120*800*2 YUYV bytes. out: vw*vh*3 bytes, BGR (what rv3 passes to cv2.resize). */
    public void render(byte[] raw, int ci, byte[] out) {
        int n = vw * vh;
        int[] c = new int[3];
        float[] acc = new float[12];
        boolean[] ok = new boolean[4];
        for (int p = 0; p < n; p++) {
            for (int t = 0; t < 4; t++) {
                int o = offs[ci][p * 4 + t];
                ok[t] = o >= 0;
                if (ok[t]) { decode(raw, ci, o, c); acc[t * 3] = c[0] / 255.0f; acc[t * 3 + 1] = c[1] / 255.0f; acc[t * 3 + 2] = c[2] / 255.0f; }
                else { acc[t * 3] = 0; acc[t * 3 + 1] = 0; acc[t * 3 + 2] = 0; }
            }
            float fx = wx[ci][p], fy = wy[ci][p], ix = 1 - fx, iy = 1 - fy;
            for (int ch = 0; ch < 3; ch++) {
                float top = acc[ch] * ix + acc[3 + ch] * fx, bot = acc[6 + ch] * ix + acc[9 + ch] * fx;
                float v = top * iy + bot * fy;
                v = v < 0 ? 0 : (v > 1 ? 1 : v);
                out[p * 3 + (2 - ch)] = (byte) (int) (v * 255f);          // RGB -> BGR, truncation like .byte()
            }
        }
    }
}
