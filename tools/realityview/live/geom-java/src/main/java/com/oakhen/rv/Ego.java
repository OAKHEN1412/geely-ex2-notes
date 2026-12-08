package com.oakhen.rv;

import java.util.ArrayList;
import java.util.List;

/** Box (in the 640x380 view domain) -> ground contact point -> object centre in ego metres. Port of the geometry part of rv3.detections() (no segmentation filters). */
public final class Ego {
    public static final class Obj {
        public String cls; public double conf, x, y, cx, cy, cross; public int cam;
    }

    public static final class Box {
        public final double x1, y1, x2, y2, conf; public final String cls;
        public Box(double x1, double y1, double x2, double y2, String cls, double conf) { this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2; this.cls = cls; this.conf = conf; }
    }

    private final Calib c;
    private final double[] dir = new double[3];

    public Ego(Calib c) { this.c = c; }

    public static boolean isVru(String cls) { return cls.equals("person") || cls.equals("bicycle") || cls.equals("motorcycle"); }

    private double invg(int cam, int col, int row) {
        Geometry.viewDir(c, cam, col, row, dir);
        return dir[2] < -1e-3 ? -dir[2] / c.cams[cam].pos[2] : 0.0;
    }

    /** objects of one camera (before cross-camera merge) */
    public List<Obj> boxesToObjs(int cam, List<Box> boxes) {
        List<Obj> objs = new ArrayList<>();
        double[] pos = c.cams[cam].pos;
        for (Box b : boxes) {
            double x1 = b.x1 * c.vw / c.yoloW, x2 = b.x2 * c.vw / c.yoloW, y1 = b.y1 * c.vh / c.yoloH, y2 = b.y2 * c.vh / c.yoloH;
            int cx = (int) clip((x1 + x2) / 2, 0, c.vw - 1), cy = (int) clip(y2, 0, c.vh - 1);
            while (invg(cam, cx, cy) <= c.groundRayEps && cy > Math.max((int) y1, 0) + 2) cy--;
            double ig = invg(cam, cx, cy);
            if (ig <= c.groundRayEps) continue;
            Geometry.viewDir(c, cam, cx, cy, dir);
            double Px = pos[0] + dir[0] / ig, Py = pos[1] + dir[1] / ig;
            double rng = Math.hypot(Px - pos[0], Py - pos[1]);
            if (rng > c.maxRange) continue;
            double[] d = c.dims.get(b.cls);
            double w = d[0], l = d[1];
            boolean wide = (x2 - x1) / Math.max(y2 - y1, 1) > c.wideRatio;
            double nx = (Px - pos[0]) / Math.max(rng, 1e-6), ny = (Py - pos[1]) / Math.max(rng, 1e-6);
            double cross = 0.0;
            if (!isVru(b.cls)) cross = (wide != (Math.abs(nx) > Math.abs(ny))) ? 1.0 : 0.0;
            double ax0 = cross != 0 ? 1.0 : 0.0, ax1 = cross != 0 ? 0.0 : 1.0;
            double half = Math.abs(nx * ax0 + ny * ax1) * l / 2 + Math.abs(nx * ax1 - ny * ax0) * w / 2;
            double ccx = Px + nx * half, ccy = Py + ny * half;
            double hw = cross != 0 ? l / 2 : w / 2, hl = cross != 0 ? w / 2 : l / 2;
            double pX = c.carW / 2 + hw + c.pushMargin - Math.abs(ccx), pY = c.carL / 2 + hl + c.pushMargin - Math.abs(ccy);
            if (pX > 0 && pY > 0) {
                if (pX < pY) ccx += Math.signum(ccx != 0 ? ccx : nx) * pX;
                else ccy += Math.signum(ccy != 0 ? ccy : ny) * pY;
            }
            Obj o = new Obj();
            o.cls = b.cls; o.conf = b.conf; o.x = ccx; o.y = ccy; o.cx = Px; o.cy = Py; o.cross = cross; o.cam = cam;
            objs.add(o);
        }
        return objs;
    }

    /** sort by confidence (stable) and drop anything within mergeDist of a stronger object */
    public List<Obj> merge(List<Obj> objs) {
        List<Obj> s = new ArrayList<>(objs);
        s.sort((a, b) -> Double.compare(b.conf, a.conf));
        List<Obj> keep = new ArrayList<>();
        outer:
        for (Obj o : s) {
            for (Obj k : keep) if (!(Math.hypot(o.x - k.x, o.y - k.y) > c.mergeDist)) continue outer;
            keep.add(o);
        }
        return keep;
    }

    private static double clip(double v, double lo, double hi) { return v < lo ? lo : (v > hi ? hi : v); }
}
