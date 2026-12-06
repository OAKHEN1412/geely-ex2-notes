"""
ขั้น 11 — กวาดค่า conf บนชุด gold จากผลทำนายที่ 07_eval.py เก็บไว้ (<eval>_preds.json): recall / precision / ผีต่อภาพ ของแต่ละโมเดล (รวมรถสี่ล้อ)
ใช้:  python -X utf8 11_sweep.py <eval.json> [cell|view]
"""
import importlib, json, os, sys
import cv2
import ft_common as C
E = importlib.import_module("07_eval")
ev = sys.argv[1]; dom = sys.argv[2] if len(sys.argv) > 2 else "view"
P = json.load(open(ev.replace(".json", "_preds.json"))); gold = json.load(open(os.path.join(C.OUT, "gold", "gold.json")))
if dom == "view":
    V = C.ViewMap(); g2 = {}
    for s, g in gold.items():
        ci = C.CAMS.index(C.parse_stem(s)[2]); ob = []
        for o in g["obj"]:
            m = V.map_box(o[1:5], ci)
            if m is not None and m[2] - m[0] >= 4 and m[3] - m[1] >= 4: ob.append([o[0], *m])
        g2[s] = dict(obj=ob, ign=[m for m in (V.map_box(b, ci) for b in g["ign"]) if m is not None])
    gold = g2
out = {}
print(f"| โมเดล ({dom}) | " + " | ".join(f"conf>={c:.2f}" for c in (0.25, 0.35, 0.45, 0.55, 0.65, 0.75)) + " |\n|---|---|---|---|---|---|---|")
for n in P:
    cells = []
    for c in (0.25, 0.35, 0.45, 0.55, 0.65, 0.75):
        E.OP = c; r, _ = E.evaluate(P[n][dom], gold, 0.4 if dom == "view" else 0.5, merge=True)
        cells.append(f"R {100 * r['recall']:.0f}% · P {100 * r['precision']:.0f}% · ผี {r['phantom_per_image']:.2f}"); out.setdefault(n, {})[c] = (r["recall"], r["precision"], r["phantom_per_image"])
    print(f"| {n} | " + " | ".join(cells) + " |")
json.dump(out, open(ev.replace(".json", f"_sweep_{dom}.json"), "w"), indent=1)
