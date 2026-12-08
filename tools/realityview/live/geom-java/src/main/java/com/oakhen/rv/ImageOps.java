package com.oakhen.rv;

import java.util.Arrays;

/** cv2.resize(INTER_LINEAR, uint8) clone (fixed-point, 11 bit weights) + ultralytics LetterBox(auto) for the 640x380 view -> 640x384 RGB model input. */
public final class ImageOps {
    private ImageOps() {}

    private static final int BITS = 11, SCALE = 1 << BITS;

    /** cv2 INTER_LINEAR source index + 11-bit weights per destination pixel (public: the GPU path in perception/ uploads these as a texture) */
    public static void coefs(int srcN, int dstN, int[] idx, int[] a0, int[] a1) {
        double scale = (double) srcN / dstN;
        for (int d = 0; d < dstN; d++) {
            double fx = (d + 0.5) * scale - 0.5;
            int sx = (int) Math.floor(fx);
            fx -= sx;
            if (sx < 0) { fx = 0; sx = 0; }
            if (sx >= srcN - 1) { fx = 0; sx = srcN - 1; }
            idx[d] = sx;
            a0[d] = (int) Math.rint((1.0f - (float) fx) * SCALE);        // saturate_cast<short>(cvRound(x*2048))
            a1[d] = (int) Math.rint((float) fx * SCALE);
        }
    }

    /** 3-channel uint8 bilinear resize, same pixel-centre convention as cv2 */
    public static void resizeLinear(byte[] src, int sw, int sh, byte[] dst, int dw, int dh) {
        int[] xi = new int[dw], xa0 = new int[dw], xa1 = new int[dw], yi = new int[dh], ya0 = new int[dh], ya1 = new int[dh];
        coefs(sw, dw, xi, xa0, xa1); coefs(sh, dh, yi, ya0, ya1);
        int[] rowA = new int[dw * 3], rowB = new int[dw * 3];
        int cachedA = -1, cachedB = -1;
        for (int dy = 0; dy < dh; dy++) {
            int sy = yi[dy], sy1 = Math.min(sy + 1, sh - 1);
            if (sy != cachedA) { hrow(src, sy, sw, rowA, dw, xi, xa0, xa1); cachedA = sy; }
            if (sy1 != cachedB) { hrow(src, sy1, sw, rowB, dw, xi, xa0, xa1); cachedB = sy1; }
            int b0 = ya0[dy], b1 = ya1[dy];
            for (int i = 0; i < dw * 3; i++) {
                int v = (rowA[i] * b0 + rowB[i] * b1 + (1 << (2 * BITS - 1))) >> (2 * BITS);
                dst[dy * dw * 3 + i] = (byte) (v < 0 ? 0 : Math.min(v, 255));
            }
        }
    }

    private static void hrow(byte[] src, int sy, int sw, int[] row, int dw, int[] xi, int[] a0, int[] a1) {
        int base = sy * sw * 3;
        for (int dx = 0; dx < dw; dx++) {
            int s0 = base + xi[dx] * 3, s1 = base + Math.min(xi[dx] + 1, sw - 1) * 3;
            for (int c = 0; c < 3; c++) row[dx * 3 + c] = (src[s0 + c] & 255) * a0[dx] + (src[s1 + c] & 255) * a1[dx];
        }
    }

    /** view (BGR, vw x vh) -> model input: RGB uint8 NHWC inW x inH, letterboxed with `pad` grey. returns the top pad (rows) */
    public static int toYoloInput(Calib c, byte[] viewBgr, byte[] outRgb) {
        byte[] r = new byte[c.yoloW * c.yoloH * 3];
        resizeLinear(viewBgr, c.vw, c.vh, r, c.yoloW, c.yoloH);
        Arrays.fill(outRgb, (byte) c.pad);
        int top = (c.inH - c.yoloH) / 2;
        for (int y = 0; y < c.yoloH; y++) for (int x = 0; x < c.yoloW; x++) {
            int s = (y * c.yoloW + x) * 3, d = ((y + top) * c.inW + x) * 3;
            outRgb[d] = r[s + 2]; outRgb[d + 1] = r[s + 1]; outRgb[d + 2] = r[s];
        }
        return top;
    }
}
