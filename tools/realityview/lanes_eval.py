"""Evaluate lane detection against the hand-labelled frames (_drive/lanes_eval/gt.json).
usage: lanes_eval.py [modes comma list: paint,yolopv2,hybridnets,fused] [--dump]
Matching is done in the rectified front image: a detected line matches a GT line if the mean horizontal distance over their common
rows is <= TOL px (and they share >= 40 rows). Metres are obtained by projecting both to the ground plane (calibrated camera)."""
import os, sys, json, time
import numpy as np, cv2
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HERE)
import lanes, rv3, geom
REPO = lanes.REPO; OUT = os.path.join(REPO, "_drive", "lanes_eval"); TOL = 0.5   # metres


def gt_x_of_row(pts, rows):
    pts = np.array(pts, float); pts = pts[np.argsort(pts[:, 1])]
    ok = (rows >= pts[0, 1]) & (rows <= pts[-1, 1])
    return np.interp(rows, pts[:, 1], pts[:, 0]), ok


def det_poly_px(l, rig):
    tt = np.linspace(l["t_lo"], l["t_hi"], 60); xx = np.array([lanes.x_at(l, t) for t in tt])
    u, v, ok = rig.ground_to_rect(xx, rig.sgn * tt); m = ok & (v > 0) & (v < rig.RH) & (u > -200) & (u < rig.RW + 200)
    return np.stack([u, v], 1)[m]


def rect_to_ground(u, v, cam="front"):
    c = geom.CAMS[cam]; R = geom.cam_R(**c); fn = 270.0
    ray = np.stack([(np.asarray(u, float) - 384) / fn, (np.asarray(v, float) - 216) / fn, np.ones(np.shape(u))], -1) @ R.T
    s = -c["pos"][2] / np.minimum(ray[..., 2], -1e-6)
    P = np.array(c["pos"]) + ray * s[..., None]
    return P[..., 0], P[..., 1]


def visible_part(pts, rig, y_max=16.0):
    """clip a hand-labelled polyline to the part the detector can actually see: ground region that is not hood/ego-mask, 0 < Y <= y_max."""
    pts = np.array(pts, float); pts = pts[np.argsort(pts[:, 1])]
    rows = np.arange(pts[0, 1], pts[-1, 1] + 1, 3.0); x = np.interp(rows, pts[:, 1], pts[:, 0])
    X, Y = rect_to_ground(x, rows); keep = np.zeros(len(rows), bool)
    for i, (a, b) in enumerate(zip(X, Y)):
        if not (np.isfinite(a) and np.isfinite(b)) or b > y_max or b < lanes.Y_NEAR: continue
        d = (rig.sbX - a) ** 2 + (rig.sbT - b) ** 2; k = np.unravel_index(np.argmin(d), d.shape)
        keep[i] = d[k] < 0.15 and rig.sb_valid_f[k]
    if keep.sum() < 8: return None
    return np.stack([x[keep], rows[keep]], 1)


def match(l, gt_pts, rig):
    """metric match: mean |dX| (m) between the detected curve and the visible GT polyline over their common distance range (>= 1 m). Also returns px error."""
    Xg, Yg = rect_to_ground(gt_pts[:, 0], gt_pts[:, 1]); o = np.argsort(Yg); Xg, Yg = Xg[o], Yg[o]
    lo, hi = max(l["t_lo"], Yg[0]), min(l["t_hi"], Yg[-1])
    if hi - lo < 1.0: return None
    tt = np.linspace(lo, hi, 25); xd = np.array([lanes.x_at(l, t) for t in tt]); xg = np.interp(tt, Yg, Xg)
    ud, vd, _ = rig.ground_to_rect(xd, tt); ug, vg, _ = rig.ground_to_rect(xg, tt)
    return float(np.mean(np.abs(xd - xg))), float(hi - lo), float(np.mean(np.abs(ud - ug)))


def evaluate(mode, gt, items, stage=None, dump=None):
    st = stage or lanes.LaneStage("front", mode); rig = st.rig; rows = []; T = []
    for it in items:
        cell = cv2.imread(os.path.join(OUT, "frames", it["id"] + ".png")); g = gt[it["id"]]
        if g["skip"]: continue
        t0 = time.perf_counter(); res = st.detect(cell, track=False); T.append((time.perf_counter() - t0) * 1000)
        dets = [(l, det_poly_px(l, rig)) for l in res.lines]; gts = [l for l in g["lines"]]
        used = set(); per = []; unobs = 0
        for gl in gts:
            vis = visible_part(gl["pts"], rig)
            if vis is None: unobs += 1; continue
            gl = dict(gl, pts=vis); best = None
            for i, (l, px) in enumerate(dets):
                m = match(l, gl["pts"], rig)
                if m and m[0] <= TOL and (best is None or m[0] < best[1][0]): best = (i, m)
            if best: used.add(best[0])
            per.append(dict(side=gl["side"], color=gl["color"], hit=best is not None, err_m=best[1][0] if best else None, err_px=best[1][2] if best else None,
                            hit30=bool(best and best[1][0] <= 0.3), src=dets[best[0]][0]["src"] if best else None))
        # ego-lane geometry vs GT (only frames where BOTH side lines are hand-labelled and visible near 5 m)
        gx = {}
        for gl in gts:
            vis = visible_part(gl["pts"], rig)
            if vis is None or gl["side"] not in ("L", "R"): continue
            Xg, Yg = rect_to_ground(vis[:, 0], vis[:, 1]); o = np.argsort(Yg)
            if Yg.min() <= 7.0 and Yg.max() >= 4.0: gx[gl["side"]] = float(np.interp(5.0, Yg[o], Xg[o]))
        gego = None
        if "L" in gx and "R" in gx and gx["R"] > gx["L"]: gego = dict(offset=-(gx["L"] + gx["R"]) / 2, width=gx["R"] - gx["L"])
        false = [dets[i][0] for i in range(len(dets)) if i not in used]
        rows.append(dict(id=it["id"], tod=it["tod"], n_gt=len(per), n_unobs=unobs, per=per, n_det=len(dets), n_false=len(false),
                         n_false_paint=sum(1 for l in false if l["src"] != "edge"), ego_ok=bool(res.ego and res.ego.get("ok")),
                         ego=None if not (res.ego and res.ego.get("ok")) else dict(off=res.ego["offset"], w=res.ego["width"], mode=res.ego["mode"], conf=res.ego["conf"]), gt_ego=gego))
        if dump is not None:
            im = lanes.draw_rect(res, rig)
            for gl in gts: cv2.polylines(im, [np.int32(gl["pts"])], False, (0, 0, 255), 1, cv2.LINE_AA)
            cv2.putText(im, f"{mode} {it['id']}  det={len(dets)} gt={len(gts)}  " + lanes.info_text(res), (6, 18), 0, 0.5, (0, 255, 255), 1)
            dump[it["id"]] = np.hstack([im, cv2.resize(lanes.bev_panel(res, rig, 200), (200, 432))]) if False else im
    return rows, T


def summarize(rows, T):
    S = {}
    for tod in ("day", "night", "all"):
        R = [r for r in rows if tod == "all" or r["tod"] == tod]
        per = [p for r in R for p in r["per"]]; hit = [p for p in per if p["hit"]]
        noGT = [r for r in R if r["n_gt"] == 0]
        S[tod] = dict(frames=len(R), gt_lines=len(per), recall=round(len(hit) / max(len(per), 1), 3),
                      recall_per_side={s: round(sum(p["hit"] for p in per if p["side"] == s) / max(sum(1 for p in per if p["side"] == s), 1), 3) for s in ("L", "R")},
                      recall_30cm=round(sum(p["hit30"] for p in per) / max(len(per), 1), 3),
                      mean_err_px=round(float(np.mean([p["err_px"] for p in hit])), 1) if hit else None,
                      mean_err_m=round(float(np.mean([p["err_m"] for p in hit])), 3) if hit else None,
                      false_lines_per_frame=round(float(np.mean([r["n_false"] for r in R])), 2),
                      false_paint_per_frame=round(float(np.mean([r["n_false_paint"] for r in R])), 2),
                      frames_with_false=round(float(np.mean([r["n_false"] > 0 for r in R])), 3),
                      noGT_frames=len(noGT), noGT_frames_with_det=sum(r["n_det"] > 0 for r in noGT),
                      noGT_frames_with_ego=sum(r["ego_ok"] for r in noGT))
    E = [r for r in rows if r.get("gt_ego") and r["ego"] and r["ego"]["mode"] == "both"]
    S["ego"] = dict(frames_with_gt_pair=sum(1 for r in rows if r.get("gt_ego")), est_both=len(E),
                    offset_mae_m=round(float(np.mean([abs(r["ego"]["off"] - r["gt_ego"]["offset"]) for r in E])), 3) if E else None,
                    width_mae_m=round(float(np.mean([abs(r["ego"]["w"] - r["gt_ego"]["width"]) for r in E])), 3) if E else None,
                    gt_width_mean_m=round(float(np.mean([r["gt_ego"]["width"] for r in rows if r.get("gt_ego")])), 2) if any(r.get("gt_ego") for r in rows) else None)
    S["ms_mean"] = round(float(np.mean(T)), 1); S["ms_p95"] = round(float(np.percentile(T, 95)), 1)
    return S


if __name__ == "__main__":
    modes = [a for a in sys.argv[1:] if not a.startswith("--")]; modes = modes[0].split(",") if modes else ["paint"]
    rv3.apply_calib(os.path.join(REPO, "_drive", "rv_eval3", "calib3.json"))
    gt = json.load(open(os.path.join(OUT, "gt.json"))); items = json.load(open(os.path.join(OUT, "frames.json")))
    nets = {}; allres = {}
    for mode in modes:
        kind = {"yolopv2": "yolopv2", "hybridnets": "hybridnets", "fused": "hybridnets"}.get(mode)
        if kind and kind not in nets:
            nets[kind] = lanes.LearnedLanes(kind)
        st = lanes.LaneStage("front", mode, learned=nets.get(kind))
        for it in items[:2]: st.detect(cv2.imread(os.path.join(OUT, "frames", it["id"] + ".png")), track=False)   # warm-up
        dump = {} if "--dump" in sys.argv else None
        rows, T = evaluate(mode, gt, items, st, dump)
        allres[mode] = dict(summary=summarize(rows, T), rows=rows)
        print(mode, json.dumps(allres[mode]["summary"]), flush=True)
        if dump:
            os.makedirs(os.path.join(OUT, "img", mode), exist_ok=True)
            for k, v in dump.items(): cv2.imwrite(os.path.join(OUT, "img", mode, k + ".jpg"), v, [cv2.IMWRITE_JPEG_QUALITY, 88])
    out = os.path.join(OUT, "results.json"); old = json.load(open(out)) if os.path.exists(out) else {}
    old.update(allres); json.dump(old, open(out, "w"), indent=1)
