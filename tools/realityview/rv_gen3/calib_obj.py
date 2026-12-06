"""
คาลิเบรตเองจาก "วัตถุ" (ใช้ได้กับภาพกลางคืนที่ลวดลายพื้นไม่พอ — ดู calib3.py ซึ่งให้ NCC ≈ 0):
  (1) ขนาดรถเป็นไม้บรรทัด: รถเก๋ง/กระบะที่เห็นเต็มคัน สูงเฉลี่ย ~H0 ม. → ความสูงที่คำนวณย้อนจากกรอบ (จุดสัมผัสพื้น + ขอบบน) ต้องได้ H0 ทั้งรถใกล้และไกล
      รถใกล้ไวต่อ "ความสูงกล้อง", รถไกลไวต่อ "มุมก้ม" → แยกสองค่าได้
  (2) รถคันเดียวกันที่กล้องหน้า/หลัง กับกล้องข้างเห็นพร้อมกัน ต้องอยู่ตำแหน่งเดียวกันบนพื้น → ผูก yaw และมาตราส่วนระหว่างกล้อง
ปรับ ต่อกล้อง: Δyaw, Δpitch, ความสูง (roll และเลนส์คงเดิม)  ·  ความไม่แน่นอน = bootstrap ตามคลิป  ·  ตรวจผลบนคลิปที่ไม่ได้ใช้ปรับ
ใช้:  python calib_obj.py <clips_dir> <out_json> <yolo.pt>
"""
import glob, json, os, sys
import numpy as np, cv2, torch
from scipy.optimize import minimize
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HERE)
import calib3
from calib3 import geom, rv_geom, rv2

H0 = 1.55                                   # ความสูงรถเฉลี่ยที่สมมติ (เก๋ง ~1.47, SUV/กระบะ ~1.75) — ความคลาดเชิงระบบ ±0.1 ม. ≈ ±6% ของมาตราส่วน
SIG = dict(yaw=np.radians(3.0), pitch=np.radians(5.0), h=float(os.environ.get("RV_SIG_H", "0.25")))


def collect(clips, yolo, step=10):
    G = rv2.Stage2("cuda").G; grid = G.grid.cpu().numpy(); VW, VH = rv_geom.VW, rv_geom.VH
    to_raw = lambda ci, x, y: ((grid[ci, int(np.clip(y, 0, VH - 1)), int(np.clip(x, 0, VW - 1))] + 1) / 2 * [geom.SEG_W - 1, geom.SEG_H - 1])
    D = []
    for k, cp in enumerate(clips):
        cap = cv2.VideoCapture(cp); n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
        for fi in range(5, n, step):
            cap.set(cv2.CAP_PROP_POS_FRAMES, fi); ok, g = cap.read()
            if not ok: break
            cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).cuda()
            v, _ = G.views(cells)
            vb = (v.clamp(0, 1).permute(0, 2, 3, 1).flip(-1) * 255).byte().cpu().numpy()
            for ci, r in enumerate(yolo.predict([cv2.resize(x, (640, 380)) for x in vb], imgsz=640, conf=0.5, classes=[2, 5, 7], verbose=False, device=0)):
                for b in r.boxes:
                    x1, y1, x2, y2 = b.xyxy[0].cpu().numpy() * np.array([VW / 640, VH / 380] * 2)
                    if not G.valid[ci, int(np.clip(y2, 0, VH - 1)), int(np.clip((x1 + x2) / 2, 0, VW - 1))]: continue
                    full = x1 > 6 and x2 < VW - 6 and y1 > 4 and y2 < VH - 30
                    D.append((k, fi, ci, int(b.cls), *to_raw(ci, (x1 + x2) / 2, y2), *to_raw(ci, (x1 + x2) / 2, y1), float(full), float((x2 - x1) / max(y2 - y1, 1) > 1.9)))
    return np.array(D, float)


def geometry(D, p, lens, xy):
    """คืน ต่อ detection: จุดกลางรถโดยประมาณ (x,y), ระยะจากกล้อง, ความสูงรถที่คำนวณย้อน"""
    out = np.full((len(D), 4), np.nan)
    for ci in range(4):
        m = D[:, 2] == ci
        if not m.any(): continue
        g, _, pos = calib3.unproject(D[m, 4:6], ci, p, lens, xy); _, dt, _ = calib3.unproject(D[m, 6:8], ci, p, lens, xy)
        d = g - pos[:2]; rng = np.hypot(d[:, 0], d[:, 1]); n = d / np.maximum(rng, 1e-6)[:, None]
        h = pos[2] + rng * dt[:, 2] / np.maximum(np.hypot(dt[:, 0], dt[:, 1]), 1e-6)
        wide = D[m, 9] > 0.5; cross = wide != (np.abs(n[:, 0]) > np.abs(n[:, 1]))
        half = np.where(cross, np.abs(n[:, 0]) * 2.2 + np.abs(n[:, 1]) * 0.9, np.abs(n[:, 1]) * 2.2 + np.abs(n[:, 0]) * 0.9)
        out[m, :2] = g + n * half[:, None]; out[m, 2] = rng; out[m, 3] = h
    return out


def pairs(D):
    """คู่ detection เฟรมเดียวกัน: กล้องหน้า/หลัง กับกล้องข้าง (ดัชนีคู่ที่เป็นไปได้ทั้งหมด — คัดระยะภายหลัง)"""
    P = []
    key = D[:, 0] * 10000 + D[:, 1]
    for kf in np.unique(key):
        idx = np.where(key == kf)[0]
        for i in idx:
            for j in idx:
                if D[i, 2] < 2 <= D[j, 2]: P.append((i, j))
    return np.array(P, int).reshape(-1, 2)


def stats(D, P, p, lens, xy):
    g = geometry(D, p, lens, xy)
    car = (D[:, 3] == 2) & (D[:, 8] > 0.5) & (g[:, 2] > 3) & (g[:, 2] < 18) & np.isfinite(g[:, 3])
    dist = np.hypot(*(g[P[:, 0], :2] - g[P[:, 1], :2]).T) if len(P) else np.array([])
    near = np.isfinite(dist) & (dist < 4.0) & (np.hypot(*g[P[:, 0], :2].T) < 12) if len(P) else np.array([], bool)
    return g, car, dist, near


def cost(x, D, P, p0, lens, xy):
    p = p0.copy(); d = x.reshape(4, 3); p[:, 0] += d[:, 0] * SIG["yaw"]; p[:, 1] += d[:, 1] * SIG["pitch"]; p[:, 3] += d[:, 2] * SIG["h"]
    g, car, dist, near = stats(D, P, p, lens, xy)
    c = 0.0
    for ci in range(4):
        e = (g[car & (D[:, 2] == ci), 3] - H0) / 0.25
        if len(e) > 5: c += np.mean(np.sqrt(1 + e * e) - 1)
    e = np.minimum(dist[np.isfinite(dist)], 4.0) / 1.2                                       # ตัดที่ 4 ม. (คู่ที่ไม่ใช่คันเดียวกันไม่ดึงผล)
    if len(e) > 5: c += 2.0 * np.mean(np.sqrt(1 + e * e) - 1)
    return c + 0.02 * np.sum(x * x)


def fit(D, P, p0, lens, xy):
    r = minimize(cost, np.zeros(12), args=(D, P, p0, lens, xy), method="Powell", options=dict(xtol=1e-3, ftol=1e-5, maxiter=4000))
    p = p0.copy(); d = r.x.reshape(4, 3); p[:, 0] += d[:, 0] * SIG["yaw"]; p[:, 1] += d[:, 1] * SIG["pitch"]; p[:, 3] += d[:, 2] * SIG["h"]
    return p


def report(D, P, p, lens, xy):
    g, car, dist, near = stats(D, P, p, lens, xy); o = {}
    for ci, c in enumerate(geom.ORDER):
        h = g[car & (D[:, 2] == ci), 3]
        o[c] = dict(cars=int(len(h)), height_median_m=round(float(np.median(h)), 2) if len(h) else None, height_iqr_m=round(float(np.subtract(*np.percentile(h, [75, 25]))), 2) if len(h) else None)
    h = g[car, 3]
    o["all"] = dict(cars=int(len(h)), height_median_m=round(float(np.median(h)), 2), height_mad_m=round(float(np.median(np.abs(h - np.median(h)))), 2),
                    pairs_lt4m=int(near.sum()), pair_median_m=round(float(np.median(dist[near])), 2) if near.any() else None, pair_lt1p5m_frac=round(float((dist[near] < 1.5).mean()), 3) if near.any() else None)
    return o


def main():
    clips = sorted(glob.glob(os.path.join(sys.argv[1], "cam_*.mp4"))); outp = sys.argv[2]
    cache = os.path.splitext(outp)[0] + "_dets.npy"
    if os.path.exists(cache): D = np.load(cache)
    else:
        from ultralytics import YOLO
        D = collect(clips, YOLO(sys.argv[3])); np.save(cache, D)
    p0t, l0 = calib3.pack(geom.CAMS, geom.F_FISH, geom.K1); p0, lens = p0t.cpu().numpy().astype(float), l0.cpu().numpy().astype(float)
    xy = np.array([geom.CAMS[c]["pos"][:2] for c in geom.ORDER], float)
    tr = D[D[:, 0] % 2 == 0]; te = D[D[:, 0] % 2 == 1]; Ptr, Pte = pairs(tr), pairs(te)
    p1 = fit(tr, Ptr, p0, lens, xy)
    rng = np.random.default_rng(0); ks = np.unique(tr[:, 0]); boots = []
    for _ in range(8):
        sel = rng.choice(ks, len(ks)); Db = np.concatenate([tr[tr[:, 0] == k] + np.array([100 * (i + 1)] + [0] * 9) for i, k in enumerate(sel)])
        boots.append(fit(Db, pairs(Db), p0, lens, xy))
    sd = np.std(boots, 0)
    pH = {}
    global H0
    for hh in (1.45, 1.65):
        H0 = hh; pH[hh] = fit(tr, Ptr, p0, lens, xy)
    H0 = 1.55
    res = dict(method="object-size prior (car height %.2f m) + cross-camera object agreement; Powell; bootstrap over clips" % H0, detections=int(len(D)), train_clips=len(ks), test_clips=int(len(np.unique(te[:, 0]))),
               lens=dict(F_FISH=dict(before=float(lens[0]), after=float(lens[0]), sd=None), K1=dict(before=float(lens[1]), after=float(lens[1]), sd=None)), cams={},
               test=dict(before=report(te, Pte, p0, lens, xy), after=report(te, Pte, p1, lens, xy)), train=dict(before=report(tr, Ptr, p0, lens, xy), after=report(tr, Ptr, p1, lens, xy)))
    for i, c in enumerate(geom.ORDER):
        f = lambda a, j: round(float(np.degrees(a[i, j]) if j < 3 else a[i, j]), 2)
        res["cams"][c] = {n: dict(before=f(p0, j), after=f(p1, j), sd=f(sd, j), H0_1p45=f(pH[1.45], j), H0_1p65=f(pH[1.65], j)) for j, n in ((0, "yaw_deg"), (1, "pitch_deg"), (2, "roll_deg"), (3, "height_m"))}
    json.dump(res, open(outp, "w"), indent=1)
    for c, v in res["cams"].items(): print(c, {k: (x["before"], x["after"], x["sd"], x["H0_1p45"], x["H0_1p65"]) for k, x in v.items() if k != "roll_deg"})
    print("test before", res["test"]["before"]); print("test after ", res["test"]["after"])


if __name__ == "__main__":
    main()
