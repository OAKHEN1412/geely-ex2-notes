"""
วัดผลรอบ 3 แบบไม่วนตัวเอง: ใช้ตัวตรวจจับอีกตระกูลหนึ่ง (RT-DETR-L, transformer) เป็นตัวอ้างอิง แทน YOLO11 ที่ใช้สร้างภาพ
  อ้างอิง = RT-DETR บนภาพเสมือน 4 กล้อง (คาลิเบรตใหม่) → ตำแหน่งรอบรถ
  ระดับโมเดล (จับคู่แบบเชิงขั้ว: มุม + อัตราส่วนระยะ ทนต่อคาลิเบรตต่างชุด):
     recall / recall บังเอิญ (เลื่อน 37 เฟรม), โมเดลผี (ไม่มีอ้างอิงรองรับในเฟรม k-1..k+1), ระยะคลาด (ม.), ID switch, การพลิกทิศ
  ระดับภาพ: กะพริบ (MAD/SSIM), และ YOLO บนภาพผลลัพธ์เทียบอ้างอิงที่ฉายเข้าภาพ (ใช้ตัดสิน generative)
ใช้:  python eval3.py <rv_eval3/frames> <calib.json> <rv_eval2/frames> <clips_dir> [rtdetr-l.pt]
"""
import glob, json, os, sys
import numpy as np, cv2, torch
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HERE)
import rv3
from rv3 import geom, rv_geom, rv2, VRU
import evaluate as E

CLS = {0: "person", 1: "bicycle", 2: "car", 3: "motorcycle", 5: "bus", 7: "truck"}
SPEC = {"180712": 60, "180913": 100, "181914": 50}
grp = lambda c: c in VRU
pol = lambda x, y: (np.degrees(np.arctan2(x, y)), float(np.hypot(x, y)))


def reference(root, calib, clips_dir, weights):
    out = os.path.join(root, "ref_rtdetr.json")
    if os.path.exists(out): return json.load(open(out))
    from ultralytics import RTDETR
    St = rv3.Stage3("cuda", calib); G = St.G; det = RTDETR(weights); ref = {}
    zero = torch.zeros((4, rv_geom.VH, rv_geom.VW), dtype=torch.bool)
    for clip, start in SPEC.items():
        cap = cv2.VideoCapture(os.path.join(clips_dir, f"cam_20261202_{clip}.mp4")); cap.set(cv2.CAP_PROP_POS_FRAMES, start); fr = []
        for i in range(100):
            ok, g = cap.read()
            cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).cuda()
            v, _ = G.views(cells)
            fr.append([dict(cls=d["cls"], conf=round(d["conf"], 3), X=round(d["x"], 2), Y=round(d["y"], 2)) for d in rv3.detections(det, v, zero, G, CLS, conf=0.25)])
        ref[clip] = fr
    json.dump(ref, open(out, "w")); return ref


def match(m, refs):
    """โมเดล m ↔ อ้างอิงที่ใกล้สุดในเชิงขั้ว (คืน index หรือ None)"""
    am, rm = pol(m["X"], m["Y"]); best, bd = None, 1e9
    for j, r in enumerate(refs):
        if grp(r["cls"]) != grp(m["cls"]): continue
        ar, rr = pol(r["X"], r["Y"]); da = abs((am - ar + 180) % 360 - 180)
        if da < max(8.0, np.degrees(np.arctan(1.8 / max(rr, 1e-3)))) and 0.55 < rm / max(rr, 1e-3) < 1.8 and da < bd: best, bd = j, da
    return best


def model_metrics(objs, ref):
    n = len(objs); tg = ht = hc = 0; errs = []; shown = ph = 0
    strong = [[r for r in f if r["conf"] >= 0.5 and 2.5 < np.hypot(r["X"], r["Y"]) < 25] for f in ref]
    assign = []                                                                               # ต่อเฟรม: {index อ้างอิง(strong): id โมเดล}
    for k in range(n):
        ms = [m for m in objs[k] if m.get("alpha", 1.0) >= 0.5]; a = {}
        for j, r in enumerate(strong[k]):
            cand = [m for m in ms if match(m, [r]) is not None]
            tg += 1
            if cand:
                m = min(cand, key=lambda q: np.hypot(q["X"] - r["X"], q["Y"] - r["Y"])); ht += 1; a[j] = m["id"]; errs.append(np.hypot(m["X"] - r["X"], m["Y"] - r["Y"]))
        for r in strong[(k + 37) % n]: hc += any(match(m, [r]) is not None for m in ms)
        near = [r for kk in (k - 1, k, k + 1) if 0 <= kk < n for r in ref[kk]]
        for m in ms: shown += 1; ph += match(m, near) is None
        assign.append(a)
    # ID switch: ต่ออ้างอิงข้ามเฟรมเป็นสาย แล้วนับการเปลี่ยน id ของโมเดลที่จับคู่กับสายเดียวกัน
    sw = links = 0; prev = {}
    for k in range(1, n):
        cur = {}
        for j, r in enumerate(strong[k]):
            best, bd = None, 1e9
            for i, q in enumerate(strong[k - 1]):
                d = np.hypot(r["X"] - q["X"], r["Y"] - q["Y"])
                if grp(r["cls"]) == grp(q["cls"]) and d < 1.5 + 0.12 * np.hypot(r["X"], r["Y"]) and d < bd: best, bd = i, d
            last = prev.get(best) if best is not None else None
            if last is None and best is not None: last = assign[k - 1].get(best)
            now = assign[k].get(j)
            if last is not None and now is not None: links += 1; sw += now != last
            cur[j] = now if now is not None else last
        prev = cur
    flips = tf = 0; lasthd = {}
    for f in objs:
        for m in f:
            if "hd" in m:
                if m["id"] in lasthd: tf += 1; flips += lasthd[m["id"]] != m["hd"]
                lasthd[m["id"]] = m["hd"]
    return dict(ref_targets=tg, recall=round(ht / max(tg, 1), 4), recall_chance=round(hc / max(tg, 1), 4), models_per_frame=round(shown / n, 3), phantom_per_frame=round(ph / n, 3),
                phantom_frac=round(ph / max(shown, 1), 4), pos_err_median_m=round(float(np.median(errs)), 2) if errs else None, pos_err_p90_m=round(float(np.percentile(errs, 90)), 2) if errs else None,
                id_switch_per_100=round(100 * sw / max(links, 1), 2), id_links=links, heading_flips_per_100=round(100 * flips / max(tf, 1), 2) if tf else None)


def image_metrics(files, ref, yolo, lpd, gray):
    x = E.load(files); r = dict(n=len(files), t_mad=float((x[1:] - x[:-1]).abs().mean() * 255), t_ssim=float(E.ssim(gray(x[1:]), gray(x[:-1])).mean()), t_lpips=float(lpd(x[1:], x[:-1]).mean()))
    allb = []
    for i in range(0, len(files), 16):
        ims = [cv2.resize(cv2.imread(f), (640, 384)) for f in files[i:i + 16]]
        for rr in yolo.predict(ims, imgsz=640, conf=0.35, classes=list(E.YCLS), verbose=False, device=0):
            bx = [(b.xyxy[0].cpu().numpy(), E.SUPER[E.YCLS[int(b.cls)]]) for b in rr.boxes]
            allb.append([(b, c) for b, c in bx if not (b[0] < 320 < b[2] and b[1] < 290 < b[3] and (b[2] - b[0]) < 256)])
    tg_ = []
    for f in ref:
        t = []
        for o in f:
            if o["conf"] < 0.5: continue
            u, v, z = rv_geom.chase_project(np.array([o["X"], o["Y"], rv2.DIMS[o["cls"]][2] / 2]))
            if 3 < z < 35 and 10 < u < 630 and 10 < v < 374: t.append((float(u), float(v), E.SUPER[o["cls"]]))
        tg_.append(t)
    def mt(shift):
        tg = ht = ex = 0
        for k, boxes in enumerate(allb):
            used = set()
            for u, v, c in tg_[(k + shift) % len(tg_)]:
                m = [q for q, (b, cc) in enumerate(boxes) if cc == c and b[0] - 19 < u < b[2] + 19 and b[1] - 19 < v < b[3] + 19]
                if m: ht += 1; used.update(m)
                tg += 1
            ex += len(boxes) - len(used)
        return tg, ht, ex
    tg, ht, ex = mt(0); _, hc, _ = mt(37)
    r.update(img_targets=tg, img_recall=round(ht / max(tg, 1), 4), img_recall_chance=round(hc / max(tg, 1), 4), img_dets_per_frame=round(sum(len(b) for b in allb) / len(files), 3), img_unsupported_per_frame=round(ex / len(files), 3))
    return r


def main():
    root, calib, root2, clips_dir = sys.argv[1:5]
    ref = reference(root, calib, clips_dir, sys.argv[5] if len(sys.argv) > 5 else "rtdetr-l.pt")
    import lpips
    from ultralytics import YOLO
    lp = lpips.LPIPS(net="squeeze", verbose=False).cuda().eval()
    lpd = lambda a, b: torch.cat([lp(a[i:i + 16] * 2 - 1, b[i:i + 16] * 2 - 1).flatten() for i in range(0, len(a), 16)])
    gray = lambda x: (0.299 * x[:, 0] + 0.587 * x[:, 1] + 0.114 * x[:, 2])[:, None]
    yolo = YOLO(os.path.join(root, "..", "..", "yolo11m.pt"))
    model_src = {"r2_tracker": (root2, "objs2.json"), "r3_oldcal": (root, "objs3_oldcal.json"), "r3": (root, "objs3.json"), "r3_s": (root, "objs3_s.json")}
    mp = os.path.join(root, "metrics3.json"); res = json.load(open(mp)) if os.path.exists(mp) else {"model": {}, "image": {}}
    only = os.environ.get("RV_STREAMS", "").split(",") if os.environ.get("RV_STREAMS") else None   # รันทีละส่วนเพื่อประหยัดหน่วยความจำ
    for name, (rt, fn) in model_src.items():
        per = {c: model_metrics(json.load(open(os.path.join(rt, c, fn))), ref[c]) for c in SPEC if os.path.exists(os.path.join(rt, c, fn))}
        if not per: continue
        tot = sum(v["ref_targets"] for v in per.values()); a = {}
        for k in next(iter(per.values())):
            vals = [(v[k], v["ref_targets"]) for v in per.values() if v[k] is not None]
            a[k] = tot if k == "ref_targets" else (round(sum(x * w for x, w in vals) / max(sum(w for _, w in vals), 1), 4) if vals else None)
        per["all"] = a; res["model"][name] = per; print(name, a, flush=True)
    with torch.no_grad():
        for st, rt in (("synth", root), ("synth_tex", root), ("synth_oldcal", root), ("synth_s", root), ("gen_s30", root), ("gen_s50", root), ("hybrid", root2)):
            if only is not None and st not in only: continue
            per = {}
            for c in SPEC:
                files = sorted(glob.glob(os.path.join(rt, c, st, "*.png")) + glob.glob(os.path.join(rt, c, st, "*.jpg")))
                if files: per[c] = image_metrics(files, ref[c], yolo, lpd, gray)
            if not per: continue
            n = sum(v["n"] for v in per.values()); tg = sum(v["img_targets"] for v in per.values())
            per["all"] = {k: round(sum(v[k] * (v["img_targets"] if "recall" in k else v["n"]) for v in per.values() if k in v) / max(tg if "recall" in k else n, 1), 4) for k in next(iter(per.values())) if k not in ("n", "img_targets")}
            res["image"][st] = per; print(st, per["all"], flush=True)
    json.dump(res, open(os.path.join(root, "metrics3.json"), "w"), indent=1)


if __name__ == "__main__":
    main()
