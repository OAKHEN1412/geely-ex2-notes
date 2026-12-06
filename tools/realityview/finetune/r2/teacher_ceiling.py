"""เพดานของป้ายครู: เอา pseudo-label (03_fuse; lab + ign พร้อมคะแนน) ของเฟรม gold มาทำเป็น "คำทำนาย" แล้วให้ eval2 วัดเทียบ gold  -> eval/preds_teacher.json
ใช้: python r2/teacher_ceiling.py  แล้ว  python r2/eval2.py <out.json> base_m=<w> teacher=x"""
import json, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
gold = json.load(open(os.path.join(C.OUT, "gold", "gold.json"))); V = C.ViewMap(); P = dict(cell={}, view={}); cache = {}
for s in gold:
    clip, f, cam = C.parse_stem(s); ci = C.CAMS.index(cam)
    if clip not in cache:
        for d in (os.path.join(C.OUT, "pseudo"), os.path.join(C.REPO, "_drive", "ft_eval", "pseudo")):
            p = os.path.join(d, clip + ".json")
            if os.path.exists(p): cache[clip] = json.load(open(p)); break
    e = cache[clip].get(s, {"lab": [], "ign": []})
    c = [(int(l[0]), float(l[5]), [float(v) for v in l[1:5]]) for l in e["lab"]] + [(int(l[5]) if len(l) > 5 else 2, float(l[4]), [float(v) for v in l[:4]]) for l in e["ign"] if len(l) > 4]
    P["cell"][s] = c; P["view"][s] = [(k, sc, m) for k, sc, b in c for m in [V.map_box(b, ci)] if m is not None]
json.dump(P, open(os.path.join(C.OUT, "eval", "preds_teacher.json"), "w")); print(len(gold), sum(len(v) for v in P["cell"].values()))
