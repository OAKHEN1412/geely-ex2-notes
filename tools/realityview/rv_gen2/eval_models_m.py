"""ความตรงของโมเดลในหน่วยเมตร: เป้า (dets.json รอบ 1) มีโมเดลประเภทเดียวกันภายใน 3 ม. หรือไม่ เทียบ baseline เลื่อน 37 เฟรม + ระยะคลาดมัธยฐาน
ใช้: python eval_models_m.py <rv_eval2/frames> <rv_eval/frames>"""
import json, os, sys
import numpy as np
root, root1 = sys.argv[1], sys.argv[2]
VRU = ("person", "bicycle", "motorcycle"); out = {}
for tag in ("", "_s"):
    tg = ht = hc = 0; errs = []
    for clip in sorted(os.listdir(root)):
        p = os.path.join(root, clip, f"objs2{tag}.json")
        if not os.path.exists(p): continue
        objs = json.load(open(p)); dets = json.load(open(os.path.join(root1, clip, "dets.json")))
        T = [[o for o in d if o["conf"] >= 0.5 and 3 < o["z"] < 35] for d in dets]
        def near(o, f):
            d = [np.hypot(o["X"] - m["X"], o["Y"] - m["Y"]) for m in f if (m["cls"] in VRU) == (o["cls"] in VRU)]
            return min(d) if d else 1e9
        for k, f in enumerate(objs):
            for o in T[k]:
                e = near(o, f); tg += 1; ht += e < 3.0
                if e < 1e8: errs.append(e)
            for o in T[(k + 37) % len(T)]: hc += near(o, f) < 3.0
    out["yolo11m" if tag == "" else "yolo11s"] = dict(targets=tg, recall_3m=round(ht / tg, 4), chance_3m=round(hc / tg, 4), median_err_m=round(float(np.median(errs)), 2))
json.dump(out, open(os.path.join(root, "models_m.json"), "w"), indent=1); print(out)
