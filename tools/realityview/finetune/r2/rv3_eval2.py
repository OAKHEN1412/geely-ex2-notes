"""
รอบ 2 — ผลข้างเคียงในท่อ rv3 จริง (กลางคืน 3 คลิปเดิมของรอบ 1 + กลางวัน 6 คลิป test) เทียบ base_m
  ref  : สร้างตัวอ้างอิง RT-DETR-L (ภาพเสมือน, conf 0.25) ของคลิปกลางวัน -> <OUT>/rv3/ref_day.json   (กลางคืนใช้ rv_eval3/frames/ref_rtdetr.json เดิม)
  eval : อ่าน objs3_<name>.json / synth_<name> / run3_stats_<name>.json ใน <OUT>/rv3 -> rv3_metrics.json
         ตัวชี้วัดเดิมของรอบ 1 (eval3.model_metrics) + range bias + "pos err / range bias บนเป้าอ้างอิงชุดเดียวกับที่ base จับได้" (เทียบแบบยุติธรรม: โมเดลที่ recall สูงจับเป้ายาก ๆ เพิ่ม ซึ่งคลาดมากกว่าโดยธรรมชาติ)
ใช้: python r2/rv3_eval2.py ref <rtdetr-l.pt>   |   python r2/rv3_eval2.py eval <base_name> name [name ...]
"""
import glob, json, os, sys
import numpy as np, cv2
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.join(HERE, ".."))
import ft_common as C
for d in ("rv_gen3", "rv_gen2", "rv_gen"): sys.path.insert(0, os.path.join(C.HERE, "..", d))
ROOT = os.path.join(C.OUT, "rv3"); CAL = os.path.join(C.REPO, "_drive", "rv_eval3", "calib3.json")
NIGHT = {"180712": 60, "180913": 100, "181914": 50}
DAY = {"132156": 100, "132456": 100, "132556": 100, "144124": 100, "144224": 100, "144625": 100}


def specs():
    cl = C.clips(); out = []
    for k, s in NIGHT.items(): out.append((k, cl[k], s))
    for k, s in DAY.items(): out.append((k, cl[C.D3 + k], s))
    return out


def ref():
    import torch, rv3, eval3
    from rv3 import geom, rv_geom
    from ultralytics import RTDETR
    St = rv3.Stage3("cuda", CAL); G = St.G; det = RTDETR(sys.argv[2]); out = {}
    zero = torch.zeros((4, rv_geom.VH, rv_geom.VW), dtype=torch.bool)
    for k, path, start in specs():
        if k in NIGHT: continue
        cap = cv2.VideoCapture(path); cap.set(cv2.CAP_PROP_POS_FRAMES, start); fr = []
        for i in range(100):
            ok, g = cap.read()
            cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).cuda()
            v, _ = G.views(cells)
            fr.append([dict(cls=d["cls"], conf=round(d["conf"], 3), X=round(d["x"], 2), Y=round(d["y"], 2)) for d in rv3.detections(det, v, zero, G, eval3.CLS, conf=0.25)])
        out[k] = fr; print(k, sum(len(f) for f in fr), "ref dets", flush=True)
    os.makedirs(ROOT, exist_ok=True); json.dump(out, open(os.path.join(ROOT, "ref_day.json"), "w"))


def ref2():
    """อ้างอิงแบบ ensemble สำหรับนับ "ผีจริง": YOLO11x (imgsz 896) ∪ RT-DETR-L (640) บนภาพเสมือน, conf 0.15, ทั้ง 9 คลิป -> ref2.json
    เหตุผล: ผีแบบเดิมนับทุกโมเดลที่ RT-DETR-L(0.25) ไม่เห็น — ตัวตรวจจับที่ recall สูงกว่าตัวอ้างอิงจึงถูกนับวัตถุจริงเป็นผี"""
    import torch, rv3, eval3
    from rv3 import geom, rv_geom
    from ultralytics import RTDETR, YOLO
    St = rv3.Stage3("cuda", CAL); G = St.G; dets = [(RTDETR(os.path.join(sys.argv[2], "rtdetr-l.pt")), 640), (YOLO(os.path.join(sys.argv[2], "yolo11x.pt")), 896)]; out = {}
    zero = torch.zeros((4, rv_geom.VH, rv_geom.VW), dtype=torch.bool)
    for k, path, start in specs():
        cap = cv2.VideoCapture(path); cap.set(cv2.CAP_PROP_POS_FRAMES, start); fr = []
        for i in range(100):
            ok, g = cap.read()
            cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).cuda()
            v, _ = G.views(cells)
            fr.append([dict(cls=d["cls"], conf=round(d["conf"], 3), X=round(d["x"], 2), Y=round(d["y"], 2)) for det, sz in dets for d in rv3.detections(det, v, zero, G, eval3.CLS, imgsz=sz, conf=0.15)])
        out[k] = fr; print(k, sum(len(f) for f in fr), "ref2 dets", flush=True)
    json.dump(out, open(os.path.join(ROOT, "ref2.json"), "w"))


def phantom2(objs, ref, ref2, eval3):
    n = len(objs); ph = 0
    for k in range(n):
        near = [r for kk in (k - 1, k, k + 1) if 0 <= kk < n for r in ref[kk] + ref2[kk]]
        ph += sum(eval3.match(m, near) is None for m in objs[k] if m.get("alpha", 1.0) >= 0.5)
    return round(ph / max(n, 1), 4)


def idlinks(objs, ref, eval3):
    """ตรรกะ ID switch เดียวกับ eval3.model_metrics แต่คืนรายลิงก์ {(เฟรม, index เป้าอ้างอิง strong): สลับ id หรือไม่} เพื่อเทียบบน "ลิงก์ชุดเดียวกับ base" """
    n = len(objs); strong = [[r for r in f if r["conf"] >= 0.5 and 2.5 < np.hypot(r["X"], r["Y"]) < 25] for f in ref]; assign = []
    for k in range(n):
        ms = [m for m in objs[k] if m.get("alpha", 1.0) >= 0.5]; a = {}
        for j, r in enumerate(strong[k]):
            cand = [m for m in ms if eval3.match(m, [r]) is not None]
            if cand: a[j] = min(cand, key=lambda q: np.hypot(q["X"] - r["X"], q["Y"] - r["Y"]))["id"]
        assign.append(a)
    out = {}; prev = {}
    for k in range(1, n):
        cur = {}
        for j, r in enumerate(strong[k]):
            best, bd = None, 1e9
            for i, q in enumerate(strong[k - 1]):
                d = np.hypot(r["X"] - q["X"], r["Y"] - q["Y"])
                if eval3.grp(r["cls"]) == eval3.grp(q["cls"]) and d < 1.5 + 0.12 * np.hypot(r["X"], r["Y"]) and d < bd: best, bd = i, d
            last = prev.get(best) if best is not None else None
            if last is None and best is not None: last = assign[k - 1].get(best)
            now = assign[k].get(j)
            if last is not None and now is not None: out[(k, j)] = now != last
            cur[j] = now if now is not None else last
        prev = cur
    return out


def matched(objs, ref, eval3):
    """{(เฟรม, index เป้าอ้างอิง strong): (ระยะคลาด, อคติระยะ)}"""
    out = {}
    for k in range(len(objs)):
        ms = [m for m in objs[k] if m.get("alpha", 1.0) >= 0.5]
        for j, r in enumerate([r for r in ref[k] if r["conf"] >= 0.5 and 2.5 < np.hypot(r["X"], r["Y"]) < 25]):
            c = [m for m in ms if eval3.match(m, [r]) is not None]
            if c: m = min(c, key=lambda q: np.hypot(q["X"] - r["X"], q["Y"] - r["Y"])); out[(k, j)] = (float(np.hypot(m["X"] - r["X"], m["Y"] - r["Y"])), float(np.hypot(m["X"], m["Y"]) - np.hypot(r["X"], r["Y"])))
    return out


def ev():
    import eval3
    base = sys.argv[2]; names = sys.argv[2:]; names = [base] + [n for n in names[1:] if n != base]
    R = json.load(open(os.path.join(C.REPO, "_drive", "rv_eval3", "frames", "ref_rtdetr.json"))); R.update(json.load(open(os.path.join(ROOT, "ref_day.json"))))
    out = {}; M = {}; L = {}; R2 = json.load(open(os.path.join(ROOT, "ref2.json"))) if os.path.exists(os.path.join(ROOT, "ref2.json")) else None
    for n in names:
        st = json.load(open(os.path.join(ROOT, f"run3_stats_{n}.json"))); per = {}; M[n] = {}; L[n] = {}
        for clip in list(NIGHT) + list(DAY):
            p = os.path.join(ROOT, clip, f"objs3_{n}.json")
            if not os.path.exists(p): continue
            objs = json.load(open(p)); d = eval3.model_metrics(objs, R[clip]); M[n][clip] = matched(objs, R[clip], eval3); L[n][clip] = idlinks(objs, R[clip], eval3)
            if R2: d["phantom2_per_frame"] = phantom2(objs, R[clip], R2[clip], eval3)
            rb = [v[1] for v in M[n][clip].values()]; d["range_bias_m"] = round(float(np.median(rb)), 2) if rb else None
            fs = sorted(glob.glob(os.path.join(ROOT, clip, f"synth_{n}", "*.png"))); prev = None; dd = []
            for f in fs:
                x = cv2.imread(f).astype(np.float32)
                if prev is not None: dd.append(float(np.abs(x - prev).mean()))
                prev = x
            d["t_mad"] = round(float(np.mean(dd)), 3) if dd else None; d["ms"] = st[clip]["total_ms"][f"synth_{n}"]; d["yolo_ms"] = st[clip]["ms"]["yolo"]; d["vram"] = st[clip]["vram_peak_mb"]; d["frames"] = st[clip]["frames"]
            per[clip] = d
        for grp, cl in (("night", NIGHT), ("day", DAY), ("all", {**NIGHT, **DAY})):
            sub = {c: per[c] for c in cl if c in per}
            if not sub: continue
            a = {}
            for k in ("recall", "recall_chance", "pos_err_median_m", "range_bias_m"):
                vals = [(v[k], v["ref_targets"]) for v in sub.values() if v.get(k) is not None]; a[k] = round(sum(x * w for x, w in vals) / max(sum(w for _, w in vals), 1), 4) if vals else None
            for k in ("models_per_frame", "phantom_per_frame", "phantom2_per_frame", "t_mad", "ms", "yolo_ms"):
                vals = [(v[k], v["frames"]) for v in sub.values() if v.get(k) is not None]; a[k] = round(sum(x * w for x, w in vals) / max(sum(w for _, w in vals), 1), 4) if vals else None
            links = sum(v["id_links"] for v in sub.values()); a["id_switch_per_100"] = round(sum(v["id_switch_per_100"] * v["id_links"] for v in sub.values()) / max(links, 1), 2); a["id_links"] = links
            hf = [v["heading_flips_per_100"] for v in sub.values() if v.get("heading_flips_per_100") is not None]; a["heading_flips_per_100"] = round(float(np.mean(hf)), 2) if hf else None
            a["ref_targets"] = sum(v["ref_targets"] for v in sub.values()); a["vram"] = max(v["vram"] for v in sub.values())
            # เทียบยุติธรรม: เฉพาะเป้าอ้างอิงที่ทั้งโมเดลนี้และ base จับได้
            ea, eb, ra, rb_ = [], [], [], []
            for c in sub:
                for key in set(M[n][c]) & set(M[base].get(c, {})): ea.append(M[n][c][key][0]); eb.append(M[base][c][key][0]); ra.append(M[n][c][key][1]); rb_.append(M[base][c][key][1])
            if ea: a["common"] = dict(n=len(ea), pos_err_median_m=round(float(np.median(ea)), 3), base_pos_err_median_m=round(float(np.median(eb)), 3), range_bias_m=round(float(np.median(ra)), 3), base_range_bias_m=round(float(np.median(rb_)), 3))
            sa = sb = nl = 0
            for c in sub:
                for key in set(L[n][c]) & set(L[base].get(c, {})): nl += 1; sa += L[n][c][key]; sb += L[base][c][key]
            if nl: a.setdefault("common", {}).update(id_links=nl, id_switch_per_100=round(100 * sa / nl, 2), base_id_switch_per_100=round(100 * sb / nl, 2))
            per["_" + grp] = a
        out[n] = per
        for grp in ("_night", "_day"):
            if grp in per: print(n, grp, {k: v for k, v in per[grp].items()}, flush=True)
    json.dump(out, open(os.path.join(ROOT, "rv3_metrics.json"), "w"), indent=1)


if __name__ == "__main__":
    {"ref": ref, "ref2": ref2, "eval": ev}[sys.argv[1]]()
