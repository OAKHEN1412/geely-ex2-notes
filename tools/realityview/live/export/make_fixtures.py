"""
Dump inputs/outputs of the REAL Python pipeline (rv3.detections, rv3.KTracker, rv_geom.GeomStage.views, ultralytics) as test fixtures for the Java port.
run (ai-venv, uses the laptop GPU for a few seconds):
    _build/ai-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/make_fixtures.py
outputs -> tools/realityview/live/fixtures/
    rv_live_calib.json            calibration constants (small)
    ego_cases.json                real/synthetic boxes -> expected ego objects from rv3.detections()      (small)
    tracker_cases.json            per-frame detections -> full KTracker state after update()               (small)
    decoder_case.json (+head_sample.bin)   head output of the .pt on one view -> expected boxes after NMS    (bin gitignored)
    remap_taps.bin, raw_frame.yuyv, expected_views.bin, expected_yolo_in.bin   (big, gitignored; regenerate with this script)
    summary.json                  numbers quoted in the README
"""
import json, os, sys, struct
import numpy as np, cv2, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rvlive_ref as R
import decode_numpy as D
from gen_calibration import real_geomstage

FIX = os.path.join(R.RV, "live", "fixtures")
PT = os.path.join(R.REPO, "_build", "models", "ex2_finetune_r2", "yolo11s_ex2_r2b.pt")
CLS = R.CLS_MAP
NAME2ID = {v: k for k, v in CLS.items()}
VW, VH = 448, 266


class Rec:
    """wraps YOLO: records the raw per-camera boxes that rv3.detections() receives"""
    def __init__(self, y): self.y = y; self.last = None
    def predict(self, *a, **k):
        self.last = self.y.predict(*a, **k); return self.last
    def boxes(self):
        return [[[float(v) for v in b.xyxy[0].cpu().numpy()] + [CLS[int(b.cls)], float(b.conf)] for b in r.boxes] for r in self.last]


class FBox:
    def __init__(self, x1, y1, x2, y2, cls, conf):
        self.xyxy = torch.tensor([[x1, y1, x2, y2]], dtype=torch.float32); self.cls = torch.tensor(float(NAME2ID[cls])); self.conf = torch.tensor(float(conf))
class FRes:
    def __init__(self, boxes): self.boxes = [FBox(*b) for b in boxes]
class Fake:
    def __init__(self, per_cam): self.pc = per_cam
    def predict(self, *a, **k): return [FRes(b) for b in self.pc]


def obj_json(o): return dict(cls=o["cls"], conf=o["conf"], x=o["x"], y=o["y"], cx=o["cx"], cy=o["cy"], cross=o["cross"], cam=o["cam"])


def read_cells(path, frame):
    cap = cv2.VideoCapture(path); cap.set(cv2.CAP_PROP_POS_FRAMES, frame); ok, g = cap.read(); cap.release(); assert ok
    return g, np.stack([g[y:y + 480, x:x + 768] for x, y in ((0, 0), (768, 0), (0, 480), (768, 480))])


def synth_raw(cells):
    """cells (4,480,768,3) BGR -> raw YUYV (800, 10240) uint8 whose CarCamGl-nearest sample at every cell pixel is that cell pixel (up to 4:2:2 chroma sharing)"""
    pass
    rx = R.cell_to_raw_idx(768, 768, 1280); ry = R.cell_to_raw_idx(480, 480, 800)
    Y = np.zeros((800, 5120), np.float32); U = np.zeros((800, 5120), np.float32); V = np.zeros((800, 5120), np.float32)
    for ci in range(4):
        rgb = cells[ci][..., ::-1].astype(np.float32)
        yy = 16 + 0.257 * rgb[..., 0] + 0.504 * rgb[..., 1] + 0.098 * rgb[..., 2]
        uu = 128 - 0.148 * rgb[..., 0] - 0.291 * rgb[..., 1] + 0.439 * rgb[..., 2]
        vv = 128 + 0.439 * rgb[..., 0] - 0.368 * rgb[..., 1] - 0.071 * rgb[..., 2]
        # nearest upsample: raw pixel (x,y) <- cell pixel whose nearest rule picks it, else the closest cell pixel
        cx = np.minimum(((np.arange(1280) + 0.5) * 0.6).astype(int), 767); cy = np.minimum(((np.arange(800) + 0.5) * 0.6).astype(int), 479)
        sl = slice(ci * 1280, (ci + 1) * 1280)
        Y[:, sl] = yy[np.ix_(cy, cx)]; U[:, sl] = uu[np.ix_(cy, cx)]; V[:, sl] = vv[np.ix_(cy, cx)]
        # make sure the exactly-sampled raw pixels carry the exact cell pixel
        Y[np.ix_(ry, ci * 1280 + rx)] = yy; U[np.ix_(ry, ci * 1280 + rx)] = uu; V[np.ix_(ry, ci * 1280 + rx)] = vv
    Uc = (U[:, 0::2] + U[:, 1::2]) / 2; Vc = (V[:, 0::2] + V[:, 1::2]) / 2
    out = np.stack([Y[:, 0::2], Uc, Y[:, 1::2], Vc], -1)
    return np.clip(np.round(out), 0, 255).astype(np.uint8).reshape(800, 10240)


def main():
    os.makedirs(FIX, exist_ok=True)
    summary = {}
    rv3 = R.load_rv3()
    cal = R.export_calibration(rv3, os.path.join(FIX, "rv_live_calib.json"))
    G = real_geomstage(rv3); G._np = (G.dirs.numpy(), G.invg.numpy(), G.pos.numpy())
    from ultralytics import YOLO
    yolo = Rec(YOLO(PT))
    veh = torch.zeros(4, VH, VW)

    def real_dets(g_cells, conf):
        v, _ = G.views(torch.from_numpy(g_cells))
        dets = rv3.detections(yolo, v, veh, G, CLS, conf=conf, ground=None, agnostic=True, iou=0.7)
        return v, dets

    # ---------------------------------------------------------------- tracker + ego cases from two real clips (night 180913, day 144124)
    clips = [("night", os.path.join(R.REPO, "_drive", "20261202", "cam_20261202_180913.mp4"), 0.55, 60, 70),
             ("day", os.path.join(R.REPO, "_drive", "20261203", "cam_20261203_144124.mp4"), 0.35, 100, 70)]
    tr_cases, ego_cases = [], []
    for name, path, conf, start, count in clips:
        cap = cv2.VideoCapture(path); cap.set(cv2.CAP_PROP_POS_FRAMES, start)
        trk = rv3.KTracker(); frames = []
        for i in range(count):
            ok, g = cap.read(); assert ok
            cells = np.stack([g[y:y + 480, x:x + 768] for x, y in ((0, 0), (768, 0), (0, 480), (768, 480))])
            v, dets = real_dets(cells, conf)
            din = [dict(cls=d["cls"], conf=d["conf"], x=d["x"], y=d["y"], cross=d["cross"]) for d in dets]
            out = trk.update(dets)
            frames.append(dict(dets=din, out_ids=[t["id"] for t in out], tracks=[dict(id=t["id"], cls=t["cls"], s=[float(x) for x in t["s"]], P=[float(x) for x in t["P"].ravel()], hits=t["hits"], miss=t["miss"], age=t["age"],
                                                                                   conf=bool(t["conf"]), alpha=float(t["alpha"]), cross=float(t["cross"]), is_cross=bool(t["is_cross"]), hit_now=bool(t["hit_now"]),
                                                                                   hd=None if t["hd"] is None else float(t["hd"]), votes={k: float(x) for k, x in t["votes"].items()}) for t in trk.tr]))
            if i % 6 == 0:
                ego_cases.append(dict(src=f"{name}:{os.path.basename(path)}#{start + i}", boxes=yolo.boxes(), expected=[obj_json(o) for o in dets]))
        tr_cases.append(dict(name=name, conf=conf, frames=frames))
        n_conf = sum(len(f["out_ids"]) > 0 for f in frames)
        summary[f"tracker_{name}"] = dict(frames=len(frames), frames_with_confirmed_tracks=n_conf, max_ids=max((t["id"] for f in frames for t in f["tracks"]), default=0))
        print(name, summary[f"tracker_{name}"], flush=True)
    json.dump(dict(cases=tr_cases), open(os.path.join(FIX, "tracker_cases.json"), "w"))

    # synthetic edge cases through the REAL rv3.detections()
    syn = []
    per = [[(200, 120, 260, 160, "car", 0.9), (300, 340, 520, 380, "car", 0.8), (10, 200, 80, 300, "person", 0.7), (560, 150, 600, 175, "truck", 0.6), (0, 300, 120, 380, "bus", 0.5)],
           [(250, 250, 400, 380, "car", 0.85), (100, 100, 130, 110, "motorcycle", 0.5), (420, 220, 640, 380, "truck", 0.95), (320, 190, 330, 215, "person", 0.4)],
           [(100, 300, 640, 380, "car", 0.9), (300, 200, 380, 330, "bicycle", 0.6), (500, 250, 580, 380, "car", 0.7), (0, 0, 40, 40, "car", 0.9)],
           [(0, 280, 300, 380, "car", 0.9), (320, 120, 360, 140, "car", 0.8), (330, 125, 365, 141, "car", 0.6), (600, 340, 640, 380, "person", 0.9)]]
    v_syn = G.views(torch.from_numpy(read_cells(clips[1][1], 100)[1]))[0]
    keep = rv3.detections(Fake(per), v_syn, veh, G, CLS, conf=0.35, ground=None, agnostic=True, iou=0.7)
    ego_cases.append(dict(src="synthetic edge cases", boxes=[[list(b[:4]) + [b[4], b[5]] for b in cam] for cam in per], expected=[obj_json(o) for o in keep]))
    json.dump(dict(cases=ego_cases), open(os.path.join(FIX, "ego_cases.json"), "w"))
    summary["ego_cases"] = dict(n=len(ego_cases), objects=sum(len(c["expected"]) for c in ego_cases))
    print(summary["ego_cases"])

    # python numpy reference (rvlive_ref) vs real rv3.detections on all ego cases
    gg = R.GroundGeom(cal); worst = 0.0
    for case in ego_cases:
        objs = []
        for ci, cam_boxes in enumerate(case["boxes"]):
            objs += R.boxes_to_objs(gg, ci, [(b[0], b[1], b[2], b[3], b[4], b[5]) for b in cam_boxes], cal)
        mine = R.merge_objs(objs)
        assert len(mine) == len(case["expected"]), (case["src"], len(mine), len(case["expected"]))
        for a, b in zip(mine, case["expected"]):
            assert a["cls"] == b["cls"] and a["cam"] == b["cam"]
            worst = max(worst, abs(a["x"] - b["x"]), abs(a["y"] - b["y"]))
    summary["numpy_ref_vs_rv3_ego_worst_m"] = worst
    print("numpy ref vs real rv3.detections worst |dx|,|dy| (m):", worst)
    assert worst < 1e-3

    # ---------------------------------------------------------------- remap taps + raw-frame pipeline
    taps = [R.build_taps(cal, c) for c in R.CAMS]
    with open(os.path.join(FIX, "remap_taps.bin"), "wb") as f:
        for idx, wx, wy in taps:
            f.write(idx.astype("<i4").tobytes()); f.write(wx.astype("<f4").tobytes()); f.write(wy.astype("<f4").tobytes())
    g, cells = read_cells(clips[1][1], 130)
    raw = synth_raw(cells)
    raw.tofile(os.path.join(FIX, "raw_frame.yuyv"))
    views = R.raw_to_views(raw, taps)                                           # (4,VH,VW,3) BGR
    views.astype(np.uint8).tofile(os.path.join(FIX, "expected_views.bin"))
    inp = np.stack([R.make_yolo_input(v)[0] for v in views]); inp.tofile(os.path.join(FIX, "expected_yolo_in.bin"))
    vorig, _ = G.views(torch.from_numpy(cells))
    vo = (vorig.clamp(0, 1).permute(0, 2, 3, 1).flip(-1) * 255).byte().numpy()
    d = np.abs(views.astype(int) - vo.astype(int))
    summary["raw_pipeline_vs_original_views"] = dict(mean_abs=float(d.mean()), p99=float(np.percentile(d, 99)), max=int(d.max()), note="synthetic raw built from the dashcam cells (4:2:2 chroma sharing + 8-bit rounding) vs rv3's GeomStage.views on the same cells")
    print(summary["raw_pipeline_vs_original_views"])
    # does the 4-tap table path agree with rv3's own pre-resize numbers when YOLO sees them? compare detections
    res_a = YOLO(PT).predict([cv2.resize(v, (640, 380), interpolation=cv2.INTER_LINEAR) for v in views], imgsz=640, conf=0.35, classes=list(CLS), agnostic_nms=True, verbose=False, device=0)
    res_b = YOLO(PT).predict([cv2.resize(v, (640, 380), interpolation=cv2.INTER_LINEAR) for v in vo], imgsz=640, conf=0.35, classes=list(CLS), agnostic_nms=True, verbose=False, device=0)
    summary["raw_pipeline_detections"] = dict(raw_path=[len(r.boxes) for r in res_a], original_path=[len(r.boxes) for r in res_b])
    print(summary["raw_pipeline_detections"])

    # ---------------------------------------------------------------- decoder case (head output of the .pt itself)
    pv = np.load(os.path.join(R.REPO, "_build", "live_data", "parity_views.npy"))
    x = torch.from_numpy(pv[1:2].astype(np.float32) / 255).permute(0, 3, 1, 2).cuda()
    model = YOLO(PT).model.float().eval().cuda()
    with torch.no_grad(): head = model(x)[0].cpu().numpy()                      # (1,84,5040)
    head.astype("<f4").tofile(os.path.join(FIX, "head_sample.bin"))
    cases = []
    for conf, agn in ((0.35, True), (0.25, False), (0.55, True)):
        dd = D.decode(head, conf=conf, iou=0.7, agnostic=agn)
        cases.append(dict(conf=conf, agnostic=agn, dets=[[float(v) for v in r] for r in dd]))
    # cross-check numpy decoder against ultralytics' own predict() for the same input
    bgr = cv2.cvtColor(pv[1][2:382], cv2.COLOR_RGB2BGR)
    ur = YOLO(PT).predict([bgr], imgsz=640, conf=0.35, classes=list(CLS), agnostic_nms=True, verbose=False, device=0)[0]
    ub = sorted([[*map(float, b.xyxy[0].cpu().numpy()), float(b.conf), int(b.cls)] for b in ur.boxes], key=lambda r: -r[4])
    nb = [list(map(float, r)) for r in D.decode(head, conf=0.35, agnostic=True)]
    summary["decoder_vs_ultralytics"] = dict(n_ultra=len(ub), n_numpy=len(nb), max_abs_box_diff_px=max([max(abs(a - b) for a, b in zip(u[:4], n[:4])) for u, n in zip(ub, nb)] + [0.0]) if len(ub) == len(nb) else None)
    print(summary["decoder_vs_ultralytics"])
    json.dump(dict(shape=list(head.shape), cases=cases, ultralytics=ub), open(os.path.join(FIX, "decoder_case.json"), "w"))

    json.dump(summary, open(os.path.join(FIX, "summary.json"), "w"), indent=1)
    print("fixtures written to", FIX)


if __name__ == "__main__":
    main()
