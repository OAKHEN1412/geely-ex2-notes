"""
ขั้น 7 — วัดผล ตัวตั้งต้น vs fine-tune บนชุด gold (ตรวจด้วยตา) + ตัวชี้วัดรอง (ความตรงกับครู บน test ทั้งชุด)
  สองโดเมนต่อภาพ:  cell = ช่องตาปลาดิบ 768x480 (imgsz 768) ·  view = ภาพเสมือนของ rv3 640x380 (imgsz 640 เหมือนในท่อจริง; กรอบ gold แปลงด้วยเรขาคณิต)
  ต่อโมเดล:  ที่จุดทำงานของท่อ (conf >= 0.35): recall, precision, ผี/ภาพ (detection ที่ไม่ตรง gold และไม่อยู่ในเขตไม่นับ)
             AP50 ต่อคลาส + mAP50 (จาก conf >= 0.01), แยกตามกล้อง / ฉาก / ขนาดวัตถุ
             โหมด strict = ต้องถูกคลาส · โหมด veh = รวม car/truck/bus เป็น "รถสี่ล้อ" (ท่อ rv3 แยกแค่สี่ล้อ กับ คน/สองล้อ)
  ความไม่แน่นอน: paired bootstrap ตามภาพ (2000 รอบ) ของผลต่าง recall และผี/ภาพ เทียบตัวตั้งต้นขนาดเดียวกัน
ใช้:  python 07_eval.py <out.json> name=weights.pt [name=weights.pt ...] [--pairs ft_m:base_m,ft_s:base_s] [--teacher]
"""
import json, os, sys
import numpy as np, cv2
import ft_common as C

OP = 0.35
SCENE = {"180913": "jam", "181513": "road", "181914": "garage"}
VEHM = {2: 2, 5: 2, 7: 2}


def match_image(preds, gts, ign, thr, merge):
    """preds [(cls, conf, box)], gts [(cls, box)] -> (รายการ pred: (conf, cls, tp|fp|ign, gi), จำนวน gt)  จับคู่ greedy ตาม conf"""
    mc = (lambda c: VEHM.get(c, c)) if merge else (lambda c: c)
    used = set(); out = []
    for c, cf, b in sorted(preds, key=lambda p: -p[1]):
        best, bi = thr, None
        for gi, (gc, gb) in enumerate(gts):
            if gi in used or mc(gc) != mc(c): continue
            v = C.iou(np.asarray(b, np.float32), np.asarray(gb, np.float32))[0]
            if v >= best: best, bi = v, gi
        if bi is not None: used.add(bi); out.append((cf, mc(c), "tp", bi)); continue
        ig = False
        for ib in ign:
            ix = max(0, min(b[2], ib[2]) - max(b[0], ib[0])); iy = max(0, min(b[3], ib[3]) - max(b[1], ib[1]))
            if ix * iy > 0.5 * max((b[2] - b[0]) * (b[3] - b[1]), 1e-6): ig = True
        # ผิดคลาสแต่ตรงตำแหน่งวัตถุจริง (strict): นับเป็น fp ตามปกติ
        out.append((cf, mc(c), "ign" if ig else "fp", None))
    return out


def ap_from(recs, n_gt):
    """recs: [(conf, is_tp)] -> AP แบบ all-point"""
    if n_gt == 0: return None
    if not recs: return 0.0
    r = sorted(recs, key=lambda t: -t[0]); tp = np.cumsum([t[1] for t in r]); fp = np.cumsum([1 - t[1] for t in r])
    rec = np.concatenate([[0], tp / n_gt, [1]]); pre = np.concatenate([[1], tp / np.maximum(tp + fp, 1e-9), [0]])
    pre = np.maximum.accumulate(pre[::-1])[::-1]; i = np.where(rec[1:] != rec[:-1])[0]
    return float(((rec[i + 1] - rec[i]) * pre[i + 1]).sum())


def evaluate(pred, gt, thr=0.5, merge=False, small=None):
    """pred {stem: [(cls, conf, box)]}, gt {stem: {"obj": [[cls, x1..y2]], "ign": [[x1..y2]]}}"""
    mc = (lambda c: VEHM.get(c, c)) if merge else (lambda c: c)
    per = {}                                                   # stem -> dict(tp, fp, fn ที่ OP) สำหรับ bootstrap
    bycls = {}; rows = []
    for s, g in gt.items():
        gts = [(o[0], o[1:5]) for o in g["obj"]]
        m = match_image(pred.get(s, []), gts, g["ign"], thr, merge)
        clip, f, cam = C.parse_stem(s)
        hit = {r[3] for r in m if r[2] == "tp" and r[0] >= OP}
        fp = sum(1 for r in m if r[2] == "fp" and r[0] >= OP)
        per[s] = dict(tp=len(hit), fn=len(gts) - len(hit), fp=fp, n=len(gts))
        for gi, (gc, gb) in enumerate(gts):
            a = (gb[2] - gb[0]) * (gb[3] - gb[1])
            rows.append(dict(kind="gt", cls=mc(gc), cam=cam, scene=SCENE.get(clip, clip), hit=gi in hit, size="far(<32px)" if a < 32 * 32 else ("mid" if a < 96 * 96 else "near(>96px)")))
        for cf, c, kind, gi in m:
            if kind == "ign": continue
            bycls.setdefault(c, []).append((cf, int(kind == "tp")))
            if cf >= OP: rows.append(dict(kind="det", cls=c, cam=cam, scene=SCENE.get(clip, clip), tp=kind == "tp"))
    ngt = {}
    for r in rows:
        if r["kind"] == "gt": ngt[r["cls"]] = ngt.get(r["cls"], 0) + 1
    def agg(key):
        o = {}
        for r in rows:
            k = str(C.COCO.get(r[key], r[key])) if key == "cls" else r.get(key)
            if k is None: continue
            d = o.setdefault(k, dict(gt=0, hit=0, det=0, tp=0))
            if r["kind"] == "gt": d["gt"] += 1; d["hit"] += r["hit"]
            else: d["det"] += 1; d["tp"] += r["tp"]
        for d in o.values():
            d["recall"] = round(d["hit"] / d["gt"], 4) if d["gt"] else None; d["precision"] = round(d["tp"] / d["det"], 4) if d["det"] else None; d["fp"] = d["det"] - d["tp"]
        return o
    aps = {C.COCO[c]: ap_from(bycls.get(c, []), n) for c, n in ngt.items()}
    for c in bycls:
        if c not in ngt: aps.setdefault(C.COCO[c], None)
    tot = dict(gt=sum(p["n"] for p in per.values()), tp=sum(p["tp"] for p in per.values()), fp=sum(p["fp"] for p in per.values()))
    res = dict(images=len(gt), gt=tot["gt"], recall=round(tot["tp"] / max(tot["gt"], 1), 4), precision=round(tot["tp"] / max(tot["tp"] + tot["fp"], 1), 4),
               phantom_per_image=round(tot["fp"] / max(len(gt), 1), 4), mAP50=round(float(np.mean([v for v in aps.values() if v is not None])), 4) if any(v is not None for v in aps.values()) else None,
               AP50={k: (round(v, 4) if v is not None else None) for k, v in aps.items()}, by_class=agg("cls"), by_cam=agg("cam"), by_scene=agg("scene"), by_size={k: v for k, v in agg("size").items()})
    for cam in C.CAMS:                                         # ผี/ภาพ ต่อกล้อง
        ims = [s for s in gt if C.parse_stem(s)[2] == cam]
        if cam in res["by_cam"]: res["by_cam"][cam]["phantom_per_image"] = round(sum(per[s]["fp"] for s in ims) / max(len(ims), 1), 4)
    return res, per


def boot(pa, pb, n=2000, seed=0):
    """ผลต่าง (a - b) ของ recall และ ผี/ภาพ พร้อมช่วง 95% จาก paired bootstrap ตามภาพ"""
    ks = sorted(pa); A = np.array([[pa[k]["tp"], pa[k]["n"], pa[k]["fp"]] for k in ks], float); B = np.array([[pb[k]["tp"], pb[k]["n"], pb[k]["fp"]] for k in ks], float)
    rng = np.random.default_rng(seed); dr, dp = [], []
    for _ in range(n):
        i = rng.integers(0, len(ks), len(ks)); a, b = A[i].sum(0), B[i].sum(0)
        dr.append(a[0] / max(a[1], 1) - b[0] / max(b[1], 1)); dp.append((a[2] - b[2]) / len(ks))
    q = lambda v: [round(float(x), 4) for x in np.percentile(v, [2.5, 50, 97.5])]
    return dict(d_recall=q(dr), d_phantom_per_image=q(dp), p_recall_gain=round(float(np.mean(np.array(dr) > 0)), 4))


def predict(w, ims, imgsz, conf=0.01):
    """w ลงท้าย @agn = NMS แบบไม่แยกคลาส (ตัดกรอบซ้อนต่างคลาสบนวัตถุเดียว เช่น car+truck)"""
    from ultralytics import YOLO
    agn = w.endswith("@agn"); w = w[:-4] if agn else w
    m = YOLO(w); out = {}; ks = list(ims)
    for i in range(0, len(ks), 8):
        for s, r in zip(ks[i:i + 8], m.predict([ims[k] for k in ks[i:i + 8]], imgsz=imgsz, conf=conf, iou=0.7, classes=C.IDS, verbose=False, device=0, max_det=100, agnostic_nms=agn)):
            out[s] = [(int(c), float(p), [float(v) for v in b]) for c, p, b in zip(r.boxes.cls.cpu().numpy(), r.boxes.conf.cpu().numpy(), r.boxes.xyxy.cpu().numpy())]
    del m
    return out


def main():
    outp = sys.argv[1]; args = sys.argv[2:]
    models = dict(a.split("=", 1) for a in args if "=" in a and not a.startswith("--"))
    pairs = [p.split(":") for p in args[args.index("--pairs") + 1].split(",")] if "--pairs" in args else []
    gold = json.load(open(os.path.join(C.OUT, "gold", "gold.json"))); V = C.ViewMap()
    cells = {s: cv2.imread(os.path.join(C.DS, "cells", s + ".jpg")) for s in gold}
    views = {s: V.view(cells[s], C.CAMS.index(C.parse_stem(s)[2])) for s in gold}
    gview = {}
    for s, g in gold.items():
        ci = C.CAMS.index(C.parse_stem(s)[2]); ob = []
        for o in g["obj"]:
            m = V.map_box(o[1:5], ci)
            if m is not None and m[2] - m[0] >= 4 and m[3] - m[1] >= 4: ob.append([o[0], *m])
        gview[s] = dict(obj=ob, ign=[m for m in (V.map_box(b, ci) for b in g["ign"]) if m is not None])
    tgt = None
    if "--teacher" in args:                                    # ตัวชี้วัดรอง: pseudo-label ของครูบน test ทั้งชุด (วนตัวเองบางส่วน — ใช้ประกอบเท่านั้น)
        tgt = {}
        for clip in SCENE:
            for s, v in json.load(open(os.path.join(C.OUT, "pseudo", clip + ".json"))).items(): tgt[s] = dict(obj=[l[:5] for l in v["lab"]], ign=[g[:4] for g in v["ign"]])
        tims = {s: cv2.imread(os.path.join(C.DS, "cells", s + ".jpg")) for s in tgt}
    res = {}; pers = {}; rawp = {}
    for name, w in models.items():
        pc, pv = predict(w, cells, 768), predict(w, views, 640)
        rawp[name] = dict(cell=pc, view=pv); res[name] = {}; pers[name] = {}
        for dom, p, g, thr in (("cell", pc, gold, 0.5), ("view", pv, gview, 0.4)):
            for mode in ("strict", "veh"):
                r, per = evaluate(p, g, thr, merge=mode == "veh"); res[name][f"{dom}_{mode}"] = r; pers[name][f"{dom}_{mode}"] = per
        if tgt is not None:
            pt = predict(w, tims, 768)
            res[name]["teacher_cell_veh"], _ = evaluate(pt, tgt, 0.5, merge=True)
        k = res[name]
        print(name, {d: (k[d]["recall"], k[d]["precision"], k[d]["phantom_per_image"], k[d]["mAP50"]) for d in k}, flush=True)
    res["_pairs"] = {}
    for a, b in pairs:
        res["_pairs"][f"{a}-{b}"] = {d: boot(pers[a][d], pers[b][d]) for d in pers[a]}
        print(a, "-", b, res["_pairs"][f"{a}-{b}"], flush=True)
    json.dump(res, open(outp, "w"), indent=1)
    json.dump(rawp, open(outp.replace(".json", "_preds.json"), "w"))


if __name__ == "__main__": main()
