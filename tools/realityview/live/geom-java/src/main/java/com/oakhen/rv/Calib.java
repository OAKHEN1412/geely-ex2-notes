package com.oakhen.rv;

import static com.oakhen.rv.MiniJson.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** Calibration + pipeline constants loaded from rv_live_calib.json (written by export/gen_calibration.py from rv_eval3/calib3.json applied on rv_gen/geom.py). */
public final class Calib {
    public static final String[] CAMS = {"front", "rear", "left", "right"};

    public static final class Cam {
        public double[] pos = new double[3];
        public double yaw, pitch, roll, nominalYaw;
    }

    public double fFish, k1, thetaMax;
    public int cellW, cellH, rawSegW, rawSegH;
    public int vw, vh;
    public double az, elTop, elBot;
    public int yoloW, yoloH, inW, inH, pad;
    public double confDay, confNight, nmsIou;
    public int maxDet;
    public double carL, carW, carH;
    public final Map<String, double[]> dims = new LinkedHashMap<>();      // cls -> {w, l, h}
    public final Cam[] cams = new Cam[4];
    public double maxRange, pushMargin, wideRatio, mergeDist, groundRayEps;
    public int nConf, maxCoast;
    public double q, newTrackMinConf, trackMaxRange;
    public final Map<Integer, String> classes = new LinkedHashMap<>();    // COCO id -> name (the ones we keep)

    public static Calib parse(String json) {
        Map<String, Object> r = obj(MiniJson.parse(json));
        Calib c = new Calib();
        Map<String, Object> lens = obj(r.get("lens")); c.fFish = num(lens.get("F_FISH")); c.k1 = num(lens.get("K1")); c.thetaMax = num(lens.get("THETA_MAX"));
        Map<String, Object> cell = obj(r.get("cell")); c.cellW = (int) num(cell.get("w")); c.cellH = (int) num(cell.get("h")); c.rawSegW = (int) num(cell.get("raw_seg_w")); c.rawSegH = (int) num(cell.get("raw_seg_h"));
        Map<String, Object> v = obj(r.get("view")); c.vw = (int) num(v.get("VW")); c.vh = (int) num(v.get("VH")); c.az = num(v.get("AZ")); c.elTop = num(v.get("EL_TOP")); c.elBot = num(v.get("EL_BOT"));
        Map<String, Object> y = obj(r.get("yolo")); c.yoloW = (int) num(y.get("w")); c.yoloH = (int) num(y.get("h")); c.inW = (int) num(y.get("in_w")); c.inH = (int) num(y.get("in_h")); c.pad = (int) num(y.get("pad"));
        c.confDay = num(y.get("conf_day")); c.confNight = num(y.get("conf_night")); c.nmsIou = num(y.get("iou")); c.maxDet = (int) num(y.get("max_det"));
        for (Map.Entry<String, Object> e : obj(y.get("classes")).entrySet()) c.classes.put(Integer.parseInt(e.getKey()), (String) e.getValue());
        Map<String, Object> car = obj(r.get("car")); c.carL = num(car.get("L")); c.carW = num(car.get("W")); c.carH = num(car.get("H"));
        for (Map.Entry<String, Object> e : obj(r.get("dims")).entrySet()) {
            java.util.List<Object> a = arr(e.getValue());
            c.dims.put(e.getKey(), new double[]{num(a.get(0)), num(a.get(1)), num(a.get(2))});
        }
        Map<String, Object> cams = obj(r.get("cams"));
        for (int i = 0; i < 4; i++) {
            Map<String, Object> k = obj(cams.get(CAMS[i]));
            Cam cam = new Cam();
            java.util.List<Object> p = arr(k.get("pos"));
            for (int j = 0; j < 3; j++) cam.pos[j] = num(p.get(j));
            cam.yaw = num(k.get("yaw")); cam.pitch = num(k.get("pitch")); cam.roll = num(k.get("roll")); cam.nominalYaw = num(k.get("nominal_yaw"));
            c.cams[i] = cam;
        }
        Map<String, Object> g = obj(r.get("geometry"));
        c.maxRange = num(g.get("max_range")); c.pushMargin = num(g.get("push_margin")); c.wideRatio = num(g.get("wide_ratio")); c.mergeDist = num(g.get("merge_dist")); c.groundRayEps = num(g.get("ground_ray_eps"));
        Map<String, Object> t = obj(r.get("tracker"));
        c.nConf = (int) num(t.get("N_CONF")); c.maxCoast = (int) num(t.get("MAX_COAST")); c.q = num(t.get("q")); c.newTrackMinConf = num(t.get("new_track_min_conf")); c.trackMaxRange = num(t.get("max_range"));
        return c;
    }
}
