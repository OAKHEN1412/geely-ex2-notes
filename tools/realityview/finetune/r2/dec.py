"""บันทึกคำตัดสิน gold แบบย่อ:  python r2/dec.py <file.json> '<stem-prefix>' 'front: rej=2 ok=1 ign=5 cls=5:motorcycle add=car,10,20,30,40; right: ...'"""
import json, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
from gold2 import GD
fn = os.path.join(GD, sys.argv[1]); D = json.load(open(fn)) if os.path.exists(fn) else {}
for k in range(2, len(sys.argv), 2):
    pre, spec = sys.argv[k], sys.argv[k + 1]
    for cam in ("front", "rear", "left", "right"): D.setdefault(f"{pre}_{cam}", {})
    for part in spec.split(";"):
        if not part.strip(): continue
        cam, rest = part.split(":", 1); d = {}
        for tok in rest.split():
            key, val = tok.split("=", 1)
            if key in ("rej", "ok"): d[key] = [int(v) for v in val.split(",")]
            elif key == "ign": d["ign_ids"] = [int(v) for v in val.split(",")]
            elif key == "cls": d.setdefault("cls", {}).update({v.split(":")[0]: v.split(":")[1] for v in val.split(",")})
            elif key == "add": a = val.split(","); d.setdefault("add", []).append([a[0], *map(float, a[1:5])])
            elif key == "ignbox": d.setdefault("ign", []).append([float(v) for v in val.split(",")])
            elif key == "addid": d.setdefault("add_ids", {}).update({v.split(":")[0]: (v.split(":")[1] if ":" in v else "") for v in val.split(",")})
            elif key == "box": i, *b = val.split(","); d.setdefault("box", {})[i] = [float(v) for v in b]
        D[f"{pre}_{cam.strip()}"] = d
json.dump(D, open(fn, "w"), indent=0); print(len(D), "cells decided in", sys.argv[1])
