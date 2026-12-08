package com.oakhen.rv;

/** Fisheye camera model + equirect view rays, a line-by-line port of rv_gen/geom.py and rv_gen/rv_geom.py (double precision). */
public final class Geometry {
    private Geometry() {}

    /** columns of the camera->ego rotation: result[j] = j-th column (x right, y down, z forward of the camera) */
    public static double[][] camR(double yawDeg, double pitchDeg, double rollDeg) {
        double y = Math.toRadians(yawDeg), p = Math.toRadians(pitchDeg), r = Math.toRadians(rollDeg);
        double[] z = {Math.sin(y) * Math.cos(p), Math.cos(y) * Math.cos(p), -Math.sin(p)};
        double[] x = {Math.cos(y), -Math.sin(y), 0.0};
        double[] d = {z[1] * x[2] - z[2] * x[1], z[2] * x[0] - z[0] * x[2], z[0] * x[1] - z[1] * x[0]};   // cross(z, x)
        double cr = Math.cos(r), sr = Math.sin(r);
        double[] x2 = new double[3], d2 = new double[3];
        for (int i = 0; i < 3; i++) { x2[i] = cr * x[i] + sr * d[i]; d2[i] = -sr * x[i] + cr * d[i]; }
        return new double[][]{x2, d2, z};
    }

    /** unit ray (ego frame) of equirect view pixel (col, row) of camera ci; out[0..2] */
    public static void viewDir(Calib c, int ci, int col, int row, double[] out) {
        double az = (col + 0.5) / c.vw * 2 * c.az - c.az + Math.toRadians(c.cams[ci].nominalYaw);
        double el = c.elTop + (row + 0.5) / c.vh * (c.elBot - c.elTop);
        out[0] = Math.sin(az) * Math.cos(el);
        out[1] = Math.cos(az) * Math.cos(el);
        out[2] = Math.sin(el);
    }

    /** ego-frame direction -> cell coordinates (u, v) in the 768x480 dashcam cell, pixel centres at integers */
    public static void project(Calib c, int ci, double[] rcols0, double[] rcols1, double[] rcols2, double[] dir, double[] uv) {
        Calib.Cam k = c.cams[ci];
        // Python: P = pos + d ; pc = (P - pos) @ R
        double px = (k.pos[0] + dir[0]) - k.pos[0], py = (k.pos[1] + dir[1]) - k.pos[1], pz = (k.pos[2] + dir[2]) - k.pos[2];
        double cx = px * rcols0[0] + py * rcols0[1] + pz * rcols0[2];
        double cy = px * rcols1[0] + py * rcols1[1] + pz * rcols1[2];
        double cz = px * rcols2[0] + py * rcols2[1] + pz * rcols2[2];
        double rho = Math.hypot(cx, cy), th = Math.atan2(rho, cz);
        double s = rho > 1e-9 ? c.fFish * (th + c.k1 * th * th * th) / Math.max(rho, 1e-9) : c.fFish;
        uv[0] = c.cellW / 2.0 + s * cx;
        uv[1] = c.cellH / 2.0 + s * cy;
    }
}
