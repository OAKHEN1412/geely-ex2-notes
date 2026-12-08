"""r3 — เทียบ r3 กับ r2b โดยตรงด้วย paired bootstrap ตามภาพ (view, gold รอบ 2 เดิม) จาก cache ผลทำนายของ eval2 (ไม่ใช้ GPU)
ใช้ (FT_ROUND=3): python r3/cmp_r2b.py <out.json> [a=r3_s_agn] [b=r2b_s_agn]"""
import json, os, sys
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.join(HERE, "..", "r2")); sys.path.insert(0, os.path.join(HERE, ".."))
import ft_common as C
import eval2 as EV
E = EV.E
out = sys.argv[1]; A = sys.argv[2] if len(sys.argv) > 2 else "r3_s_agn"; B = sys.argv[3] if len(sys.argv) > 3 else "r2b_s_agn"
gold = json.load(open(os.path.join(C.OUT, "gold", "gold.json"))); V = C.ViewMap(); gv = EV.gold_view(gold, V)
P = {n: json.load(open(os.path.join(C.OUT, "eval", f"preds_{n}.json")))["view"] for n in (A, B, "base_m")}
subs = {"day": [s for s in gold if C.is_day(C.parse_stem(s)[0])], "night": [s for s in gold if not C.is_day(C.parse_stem(s)[0])]}
res = {}; pc = lambda v: f"{100 * v:+.1f}"
def at(n, ss, op):
    r, per = EV.at({s: P[n].get(s, []) for s in ss}, {s: gv[s] for s in ss}, 0.4, True, op); return r, per
for t, ss in subs.items():
    for ca, cb in ((0.35, 0.35), (0.45, 0.45), (0.55, 0.55), (0.30, 0.35), (0.60, 0.55), (0.35, 0.55), (0.55, 0.55)):
        ra, pa = at(A, ss, ca); rb, pb = at(B, ss, cb); b = E.boot(pa, pb)
        res[f"{t}:{A}@{ca}_vs_{B}@{cb}"] = dict(R_a=ra["recall"], P_a=ra["precision"], ph_a=ra["phantom_per_image"], R_b=rb["recall"], P_b=rb["precision"], ph_b=rb["phantom_per_image"], d_recall=b["d_recall"], d_phantom=b["d_phantom_per_image"])
        print(t, f"{A}@{ca} R {ra['recall']:.3f} P {ra['precision']:.3f} ph {ra['phantom_per_image']:.2f} | {B}@{cb} R {rb['recall']:.3f} P {rb['precision']:.3f} ph {rb['phantom_per_image']:.2f} | dR {pc(b['d_recall'][1])} {b['d_recall']} dPh {b['d_phantom_per_image']}")
# รถใหญ่ (truck+bus, strict): recall ต่อภาพ + bootstrap เทียบ base_m / r2b
def big_per(n, op):
    pred, gt = EV.neutral_pickups({s: P[n].get(s, []) for s in gold}, gv, 0.4, False)
    p2 = {s: [(7, cf, b) for c, cf, b in v if c in (5, 7)] for s, v in pred.items()}
    g2 = {s: dict(obj=[[7, *o[1:5]] for o in g["obj"] if o[0] in (5, 7)], ign=g["ign"]) for s, g in gt.items()}
    E.OP = op; r, per = E.evaluate(p2, g2, 0.4, False); E.OP = 0.35; return r, per
for op in (0.35,):
    pers = {n: big_per(n, op)[1] for n in (A, B, "base_m")}
    for x, y in ((A, "base_m"), (B, "base_m"), (A, B)):
        b = E.boot(pers[x], pers[y]); hx = sum(v["tp"] for v in pers[x].values()); hy = sum(v["tp"] for v in pers[y].values()); n = sum(v["n"] for v in pers[x].values())
        res[f"big@{op}:{x}_vs_{y}"] = dict(hit_a=hx, hit_b=hy, n=n, d_recall=b["d_recall"]); print(f"big@{op} {x} {hx}/{n} vs {y} {hy}/{n}: dR CI {b['d_recall']}")
json.dump(res, open(out, "w"), indent=1)
