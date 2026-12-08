package com.oakhen.rv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Port of rv3.KTracker (constant-velocity Kalman in ego metres, one update() per camera frame). Semantics, ordering and tie-breaks follow the Python line by line. */
public final class KTracker {
    public final int nConf, maxCoast;
    private final double q, newMinConf, maxRange;

    public static final class Det {
        public String cls; public double conf, x, y, cross;
        public Det(String cls, double conf, double x, double y, double cross) { this.cls = cls; this.conf = conf; this.x = x; this.y = y; this.cross = cross; }
    }

    public static final class Track {
        public int id, hits, miss, age;
        public String cls;
        public final Map<String, Double> votes = new LinkedHashMap<>();
        public double[] s = new double[4];
        public double[][] P = new double[4][4];
        public boolean conf, isCross, hitNow, dead;
        public double alpha, cross;
        public Double hd;
    }

    public final List<Track> tr = new ArrayList<>();
    private int nid = 0;

    public KTracker(Calib c) { this(c.nConf, c.maxCoast, c.q, c.newTrackMinConf, c.trackMaxRange); }

    public KTracker(int nConf, int maxCoast, double q, double newMinConf, double maxRange) {
        this.nConf = nConf; this.maxCoast = maxCoast; this.q = q; this.newMinConf = newMinConf; this.maxRange = maxRange;
    }

    private static boolean vru(String c) { return Ego.isVru(c); }

    private double[][] Qm() {
        double[][] Q = new double[4][4];
        Q[0][0] = Q[1][1] = q * q / 4; Q[2][2] = Q[3][3] = q * q;
        return Q;
    }

    /** returns the confirmed, visible tracks (same list the Python returns); they are also in {@link #tr} */
    public List<Track> update(List<Det> dets) {
        double[][] Q = Qm();
        for (Track t : tr) {
            // s = F s ; P = F P F^T + Q  with F = [[1,0,1,0],[0,1,0,1],[0,0,1,0],[0,0,0,1]]
            t.s = new double[]{t.s[0] + t.s[2], t.s[1] + t.s[3], t.s[2], t.s[3]};
            t.P = fpft(t.P, Q);
            t.hitNow = false;
        }
        // candidate pairs, sorted by (cost, trackIdx, detIdx) like Python tuple sort
        List<double[]> cand = new ArrayList<>();
        for (int ti = 0; ti < tr.size(); ti++) {
            Track t = tr.get(ti);
            for (int di = 0; di < dets.size(); di++) {
                Det d = dets.get(di);
                if (vru(d.cls) != vru(t.cls)) continue;
                double dist = Math.hypot(d.x - t.s[0], d.y - t.s[1]), rng = Math.hypot(t.s[0], t.s[1]);
                if (dist < 1.6 + 0.14 * rng) cand.add(new double[]{dist - (t.conf ? 2.0 : 0.0), ti, di});
            }
        }
        cand.sort((a, b) -> a[0] != b[0] ? Double.compare(a[0], b[0]) : (a[1] != b[1] ? Double.compare(a[1], b[1]) : Double.compare(a[2], b[2])));
        boolean[] ut = new boolean[tr.size()], ud = new boolean[dets.size()];
        for (double[] cd : cand) {
            int ti = (int) cd[1], di = (int) cd[2];
            if (ut[ti] || ud[di]) continue;
            ut[ti] = true; ud[di] = true;
            Track t = tr.get(ti); Det d = dets.get(di);
            double r = Math.pow(0.45 + 0.06 * Math.hypot(d.x, d.y), 2);
            double y0 = d.x - t.s[0], y1 = d.y - t.s[1];
            double s00 = t.P[0][0] + r, s01 = t.P[0][1], s10 = t.P[1][0], s11 = t.P[1][1] + r;
            double det = s00 * s11 - s01 * s10;
            double i00 = s11 / det, i01 = -s01 / det, i10 = -s10 / det, i11 = s00 / det;
            double[][] K = new double[4][2];
            for (int i = 0; i < 4; i++) { K[i][0] = t.P[i][0] * i00 + t.P[i][1] * i10; K[i][1] = t.P[i][0] * i01 + t.P[i][1] * i11; }
            double[] ns = new double[4];
            for (int i = 0; i < 4; i++) ns[i] = t.s[i] + K[i][0] * y0 + K[i][1] * y1;
            double[][] IKH = new double[4][4];                                   // I - K H  (H = [I2 0])
            for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) IKH[i][j] = (i == j ? 1 : 0) - (j < 2 ? K[i][j] : 0);
            double[][] nP = new double[4][4];
            for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) { double a = 0; for (int k = 0; k < 4; k++) a += IKH[i][k] * t.P[k][j]; nP[i][j] = a; }
            t.s = ns; t.P = nP;
            t.hits++; t.miss = 0; t.hitNow = true; t.age++;
            t.votes.merge(d.cls, d.conf, Double::sum);
            if (!vru(t.cls)) {
                String best = null; double bv = Double.NEGATIVE_INFINITY;
                for (Map.Entry<String, Double> e : t.votes.entrySet()) if (e.getValue() > bv) { bv = e.getValue(); best = e.getKey(); }
                t.cls = best;
            }
            t.cross = 0.75 * t.cross + 0.25 * d.cross;
            if (t.cross > 0.7) t.isCross = true; else if (t.cross < 0.3) t.isCross = false;
        }
        for (int ti = 0; ti < tr.size(); ti++) {
            if (!ut[ti]) { Track t = tr.get(ti); t.miss++; t.age++; t.s[2] *= 0.7; t.s[3] *= 0.7; }
        }
        for (int di = 0; di < dets.size(); di++) {
            Det d = dets.get(di);
            if (ud[di] || d.conf < newMinConf) continue;
            Track t = new Track();
            t.id = ++nid; t.cls = d.cls; t.votes.put(d.cls, d.conf); t.s = new double[]{d.x, d.y, 0, 0};
            t.P[0][0] = 1; t.P[1][1] = 1; t.P[2][2] = 4; t.P[3][3] = 4;
            t.hits = 1; t.miss = 0; t.age = 1; t.conf = false; t.alpha = 0; t.cross = d.cross; t.isCross = d.cross > 0.5; t.hitNow = true; t.hd = null;
            tr.add(t);
        }
        List<Track> out = new ArrayList<>();
        for (Track t : tr) {
            if (!t.conf && t.hits >= nConf) t.conf = true;
            t.dead = (!t.conf && (t.miss >= 1 && t.age > t.hits + 1)) || t.miss > maxCoast || Math.hypot(t.s[0], t.s[1]) > maxRange;
            t.alpha = t.conf ? Math.min(Math.max(t.alpha + (t.hitNow ? 0.34 : -0.34), 0), 1) : 0.0;
            double vx = t.s[2], vy = t.s[3], hd;
            if (vru(t.cls)) hd = 0.0;
            else if (Math.abs(vx) > 0.9 && Math.abs(vx) > 2 * Math.abs(vy)) hd = Math.PI / 2 * Math.signum(vx);
            else if (t.isCross) hd = Math.PI / 2;
            else if (vy < -1.6 && t.hits >= 4) hd = Math.PI;
            else hd = 0.0;
            t.hd = (t.hd == null || t.hits % 3 == 0 || Math.abs(hd - t.hd) < 1e-3) ? hd : t.hd;
            if (t.conf && t.alpha > 0.01 && !t.dead) out.add(t);
        }
        tr.removeIf(t -> t.dead);
        return out;
    }

    private static double[][] fpft(double[][] P, double[][] Q) {
        double[][] F = {{1, 0, 1, 0}, {0, 1, 0, 1}, {0, 0, 1, 0}, {0, 0, 0, 1}};
        double[][] A = new double[4][4], R = new double[4][4];
        for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) { double a = 0; for (int k = 0; k < 4; k++) a += F[i][k] * P[k][j]; A[i][j] = a; }
        for (int i = 0; i < 4; i++) for (int j = 0; j < 4; j++) { double a = 0; for (int k = 0; k < 4; k++) a += A[i][k] * F[j][k]; R[i][j] = a + Q[i][j]; }
        return R;
    }
}
