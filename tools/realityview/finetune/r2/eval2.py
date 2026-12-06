"""
รอบ 2 — วัดผลบน gold ใหม่ (กลางวัน + กลางคืน) ตามเกณฑ์ผ่านของรอบ 2
  เกณฑ์ 1: recall รถ/วัตถุ (view, รวมสี่ล้อ, IoU>=0.4) >= base_m + 15 จุด ที่ conf ซึ่ง precision >= precision ของ base_m(conf 0.35) - 2 จุด  แยกกลางวัน/กลางคืน
            รายงานทั้ง (ก) conf ที่ดีที่สุดแยกแต่ละช่วง และ (ข) conf ค่าเดียวใช้ทั้งวัน/คืน (เหมือนใช้จริง) + paired bootstrap ตามภาพ
  เกณฑ์ 2: truck/bus (strict): AP50 ต่อคลาส และ recall/precision ของกลุ่ม "รถใหญ่" (truck+bus) เทียบ base_m
  เสริม: ความคลาดขอบล่างของกรอบ (px, โดเมน view) บน TP ที่ทั้งสองโมเดลจับได้ — rv3 ใช้ขอบล่างคิดระยะ
  ผลทำนายเก็บ cache ที่ <OUT>/eval/preds_<name>.json (ลบไฟล์เพื่อรันใหม่)
ใช้ (FT_ROUND=2): python r2/eval2.py <out.json> name=weights ... [--base base_m] [--gold path]
"""
import importlib, json, os, sys
import numpy as np, cv2
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
E = importlib.import_module("07_eval")
E.SCENE.update({C.D3 + "132156": "d_road", C.D3 + "144625": "d_road", C.D3 + "132456": "d_town", C.D3 + "132556": "d_town", C.D3 + "144124": "d_soi", C.D3 + "144224": "d_soi"})
GRID = [round(0.15 + 0.01 * i, 2) for i in range(71)] if os.environ.get("FT_FINE") else [round(0.15 + 0.05 * i, 2) for i in range(15)]      # FT_FINE=1: กริด conf ละเอียด 0.01


def cell(s):
    for d in (C.DS, os.path.join(C.REPO, "_drive", "ft_eval", "dataset")):
        p = os.path.join(d, "cells", s + ".jpg")
        if os.path.exists(p): return cv2.imread(p)
    raise FileNotFoundError(s)


def predict(w, ims, imgsz, conf=0.01):
    from ultralytics import YOLO, RTDETR
    agn = w.endswith("@agn"); w = w[:-4] if agn else w                     # name=weights@agn -> NMS ข้ามคลาส (เท่ากับ run3.py --agnostic-nms)
    m = (RTDETR if "rtdetr" in os.path.basename(w).lower() else YOLO)(w); out = {}; ks = list(ims)
    for i in range(0, len(ks), 8):
        for s, r in zip(ks[i:i + 8], m.predict([ims[k] for k in ks[i:i + 8]], imgsz=imgsz, conf=conf, iou=0.7, classes=C.IDS, verbose=False, device=0, max_det=100, agnostic_nms=agn)):
            out[s] = [(int(c), round(float(p), 4), [round(float(v), 1) for v in b]) for c, p, b in zip(r.boxes.cls.cpu().numpy(), r.boxes.conf.cpu().numpy(), r.boxes.xyxy.cpu().numpy())]
    del m
    return out


def gold_view(gold, V):
    gv = {}
    for s, g in gold.items():
        ci = C.CAMS.index(C.parse_stem(s)[2]); ob = []
        for o in g["obj"]:
            m = V.map_box(o[1:5], ci)
            if m is not None and m[2] - m[0] >= 4 and m[3] - m[1] >= 4: ob.append([o[0], *m])
        gv[s] = dict(obj=ob, ign=[m for m in (V.map_box(b, ci) for b in g["ign"]) if m is not None])
    return gv


PICKUP = 72


def neutral_pickups(pred, gt, thr, merge):
    """gold คลาส 72 (กระบะ): โหมดรวม -> car ; โหมด strict -> ทำนาย truck ที่ทับกระบะ (IoU>=thr) ถูกตัดออกพร้อมกระบะคันนั้น (ไม่ได้ไม่เสีย) ที่เหลือนับเป็น car"""
    P, G = {}, {}
    for s, g in gt.items():
        obj = [list(o) for o in g["obj"]]; pr = list(pred.get(s, []))
        if not merge:
            dropg, dropp = set(), set()
            for pi, (c, cf, b) in sorted(enumerate(pr), key=lambda t: -t[1][1]):
                if c != 7: continue
                best, bi = thr, None
                for gi, o in enumerate(obj):
                    if o[0] != PICKUP or gi in dropg: continue
                    v = C.iou(np.asarray(b, np.float32), np.asarray(o[1:5], np.float32))[0]
                    if v >= best: best, bi = v, gi
                if bi is not None: dropg.add(bi); dropp.add(pi)
            obj = [o for gi, o in enumerate(obj) if gi not in dropg]; pr = [q for pi, q in enumerate(pr) if pi not in dropp]
        G[s] = dict(obj=[[2 if o[0] == PICKUP else o[0], *o[1:5]] for o in obj], ign=g["ign"]); P[s] = pr
    return P, G


def at(pred, gt, thr, merge, op):
    pred, gt = neutral_pickups(pred, gt, thr, merge)
    E.OP = op; r, per = E.evaluate(pred, gt, thr, merge); E.OP = 0.35
    return r, per


def big_vehicle(pred, gt, thr, op):
    """กลุ่มรถใหญ่ (truck+bus) แบบ strict: pred ที่เป็น truck/bus ต้องตรงกับ gold ที่เป็น truck/bus (สลับ truck<->bus ถือว่าถูก); pred car บน gold truck = พลาด"""
    pred, gt = neutral_pickups(pred, gt, thr, False)
    remap = lambda c: 7 if c in (5, 7) else c
    p2 = {s: [(remap(c), cf, b) for c, cf, b in v] for s, v in pred.items()}; g2 = {s: dict(obj=[[remap(o[0]), *o[1:5]] for o in g["obj"]], ign=g["ign"]) for s, g in gt.items()}
    E.OP = op; r, _ = E.evaluate(p2, g2, thr, False); E.OP = 0.35; d = r["by_class"].get("truck", dict(gt=0, hit=0, det=0, tp=0, recall=None, precision=None))
    return dict(gt=d["gt"], hit=d["hit"], det=d["det"], recall=d["recall"], precision=d["precision"], AP50=r["AP50"].get("truck"))


def bottom_delta(pa, pb, gt, thr, opa, opb):
    """มัธยฐาน (y2 ทำนาย - y2 gold) บนวัตถุ gold ที่ทั้ง a และ b จับได้ (px โดเมนนั้น)"""
    da, db = [], []
    for s, g in gt.items():
        gts = [(2 if o[0] == PICKUP else o[0], o[1:5]) for o in g["obj"]]; hit = []
        for p, op in ((pa, opa), (pb, opb)):
            pr = sorted([q for q in p.get(s, []) if q[1] >= op], key=lambda q: -q[1]); m = E.match_image(pr, gts, g["ign"], thr, True)
            hit.append({r[3]: q[2][3] for q, r in zip(pr, m) if r[2] == "tp"})
        for gi in set(hit[0]) & set(hit[1]):
            if gts[gi][0] in E.VEHM: da.append(hit[0][gi] - gts[gi][1][3]); db.append(hit[1][gi] - gts[gi][1][3])
    return (round(float(np.median(da)), 2), round(float(np.median(db)), 2), len(da)) if da else (None, None, 0)


def main():
    outp = sys.argv[1]; args = sys.argv[2:]; opt = lambda k, d: args[args.index(k) + 1] if k in args else d
    models = dict(a.split("=", 1) for a in args if "=" in a and not a.startswith("--")); base = opt("--base", "base_m")
    FIX = {k: [float(u) for u in v.split("/")] for k, v in (x.split(":") for x in opt("--conf", "").split(",") if x)}   # name:0.5 หรือ name:0.35/0.55 (กลางวัน/กลางคืน)      # --conf name:0.5,... = บังคับจุดทำงานของโมเดล (ไม่งั้นใช้ single_conf ที่หาได้ หรือ 0.35)
    gold = json.load(open(opt("--gold", os.path.join(C.OUT, "gold", "gold.json")))); V = C.ViewMap(); gview = gold_view(gold, V)
    cells = {s: cell(s) for s in gold}; views = {s: V.view(cells[s], C.CAMS.index(C.parse_stem(s)[2])) for s in gold}
    cd = os.path.join(C.OUT, "eval"); os.makedirs(cd, exist_ok=True); P = {}
    for n, w in models.items():
        cp = os.path.join(cd, f"preds_{n}.json")
        if os.path.exists(cp): P[n] = json.load(open(cp))
        if n not in P or set(P[n]["cell"]) != set(gold):
            P[n] = dict(cell=predict(w, cells, 768), view=predict(w, views, 640)); json.dump(P[n], open(cp, "w"))
    subs = {"all": list(gold), "day": [s for s in gold if C.is_day(C.parse_stem(s)[0])], "night": [s for s in gold if not C.is_day(C.parse_stem(s)[0])]}
    subs = {k: v for k, v in subs.items() if v}; TOD = [k for k in ("day", "night") if k in subs]
    DOM = {"view": (gview, 0.4), "cell": (gold, 0.5)}
    res = {"_gold": {k: dict(images=len(v), objects=sum(len(gold[s]["obj"]) for s in v)) for k, v in subs.items()}}
    sw = {}                                                              # sw[name][dom][sub][conf] = (R, P, ผี/ภาพ, per)
    for n in models:
        res[n] = {}; sw[n] = {}
        for dom, (g, thr) in DOM.items():
            sw[n][dom] = {}
            for sub, ss in subs.items():
                gs = {s: g[s] for s in ss}; ps = {s: P[n][dom].get(s, []) for s in ss}; sw[n][dom][sub] = {}
                for c in GRID:
                    r, per = at(ps, gs, thr, True, c); sw[n][dom][sub][c] = (r["recall"], r["precision"], r["phantom_per_image"], per)
                r35, _ = at(ps, gs, thr, True, 0.35); rs, _ = at(ps, gs, thr, False, 0.35)
                res[n][f"{dom}_{sub}"] = dict(veh=r35, strict=rs, sweep={str(c): sw[n][dom][sub][c][:3] for c in GRID}, big=big_vehicle(ps, gs, thr, 0.35))
    crit = {}
    for n in models:
        crit[n] = {}
        for dom in DOM:
            g, thr = DOM[dom]; c1 = {}
            ok_all = None
            for sub in TOD:
                Rb, Pb, Fb, perb = sw[base][dom][sub][0.35]
                ok = [c for c in GRID if sw[n][dom][sub][c][1] >= Pb - 0.02]
                ok_all = set(ok) if ok_all is None else ok_all & set(ok)
                if ok:
                    c = max(ok, key=lambda c: (sw[n][dom][sub][c][0], c)); R, Pp, Fp, per = sw[n][dom][sub][c]; b = E.boot(per, perb)
                    c1[sub] = dict(base_R=Rb, base_P=Pb, base_phantom=Fb, conf=c, R=R, P=Pp, phantom=Fp, dR=round(R - Rb, 4), ci=b["d_recall"], passed=bool(R - Rb >= 0.15))
                else: c1[sub] = dict(base_R=Rb, base_P=Pb, conf=None, passed=False)
            if ok_all:                                                   # conf ค่าเดียวทั้งวัน/คืน: เลือกค่าที่ทำให้ min(ΔR day, ΔR night) สูงสุด
                c = max(ok_all, key=lambda c: (min(sw[n][dom][s][c][0] - sw[base][dom][s][0.35][0] for s in TOD), c))
                c1["single_conf"] = dict(conf=c, **{s: dict(R=sw[n][dom][s][c][0], P=sw[n][dom][s][c][1], phantom=sw[n][dom][s][c][2], dR=round(sw[n][dom][s][c][0] - sw[base][dom][s][0.35][0], 4),
                                                           ci=E.boot(sw[n][dom][s][c][3], sw[base][dom][s][0.35][3])["d_recall"]) for s in TOD})
                c1["single_conf"]["passed"] = all(c1["single_conf"][s]["dR"] >= 0.15 for s in TOD)
            # จุดทำงานแยกกลางวัน/กลางคืน: --conf ถ้าระบุ; base = 0.35; ไม่งั้นใช้ conf ที่ดีที่สุดของแต่ละช่วงเวลาตามเกณฑ์ 1 (ถ้าไม่มี ใช้ conf เดียว หรือ 0.35)
            OPD = {t: (FIX[n][0 if t == "day" else -1] if n in FIX else 0.35 if n == base else (c1.get(t) or {}).get("conf") or (c1.get("single_conf") or {}).get("conf") or 0.35) for t in ("day", "night")}
            tod = lambda s_: "day" if C.is_day(C.parse_stem(s_)[0]) else "night"; opn = min(OPD.values())
            PF = {s_: [q for q in P[n][dom].get(s_, []) if q[1] >= OPD[tod(s_)]] for s_ in g}
            c1["bottom_px_vs_base"] = {sub: bottom_delta({s: PF[s] for s in ss}, {s: P[base][dom].get(s, []) for s in ss}, {s: g[s] for s in ss}, thr, opn, 0.35) for sub, ss in subs.items()}
            c1["big_at_conf"] = {sub: big_vehicle({s: PF[s] for s in ss}, {s: g[s] for s in ss}, thr, opn) for sub, ss in subs.items()}
            c1["op"] = OPD
            c1["at_conf"] = {sub: at({s: PF[s] for s in ss}, {s: g[s] for s in ss}, thr, True, opn)[0] for sub, ss in subs.items()}      # ตารางแยกกล้อง/ขนาด/คลาส ที่จุดทำงานจริง
            c1["at_conf_strict"] = {sub: at({s: PF[s] for s in ss}, {s: g[s] for s in ss}, thr, False, opn)[0] for sub, ss in subs.items()}
            crit[n][dom] = c1
        v = crit[n]["view"]
        print(n, *[x for t in TOD for x in (f"| view {t}:", {k: v[t].get(k) for k in ("base_R", "base_P", "conf", "R", "P", "dR", "ci", "passed")})],
              "| single:", v.get("single_conf") and {k: (v["single_conf"][k] if k in ("conf", "passed") else (v["single_conf"][k]["R"], v["single_conf"][k]["P"], v["single_conf"][k]["dR"])) for k in ["conf", *TOD, "passed"]},
              "| truck/bus strict AP (all, view):", {k: res[n]["view_all"]["strict"]["AP50"].get(k) for k in ("truck", "bus", "car")}, "big@0.35:", res[n]["view_all"]["big"], "big@conf:", v["big_at_conf"]["all"], "| bottom px (model, base, n):", v["bottom_px_vs_base"]["all"], flush=True)
    res["_criteria"] = crit
    json.dump(res, open(outp, "w"), indent=1)


if __name__ == "__main__": main()
