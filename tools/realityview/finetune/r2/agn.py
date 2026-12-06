"""ทดลอง offline: NMS แบบไม่สนคลาส (class-agnostic) บนคำทำนายที่ cache ไว้ -> eval/preds_<name>_agn<iou*100>.json   ใช้: python r2/agn.py <iou> name [name ...]"""
import json, os, sys
import numpy as np
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
thr = float(sys.argv[1]); cd = os.path.join(C.OUT, "eval")
def nms(L):
    L = sorted(L, key=lambda t: -t[1]); keep = []
    for c, p, b in L:
        ok = True
        for _, _, q in keep:
            ix = max(0, min(b[2], q[2]) - max(b[0], q[0])); iy = max(0, min(b[3], q[3]) - max(b[1], q[1])); i = ix * iy
            if i / max((b[2] - b[0]) * (b[3] - b[1]) + (q[2] - q[0]) * (q[3] - q[1]) - i, 1e-6) > thr: ok = False; break
        if ok: keep.append((c, p, b))
    return keep
for n in sys.argv[2:]:
    P = json.load(open(os.path.join(cd, f"preds_{n}.json"))); a = sum(len(v) for d in P.values() for v in d.values())
    Q = {dom: {s: nms(L) for s, L in d.items()} for dom, d in P.items()}; b = sum(len(v) for d in Q.values() for v in d.values())
    json.dump(Q, open(os.path.join(cd, f"preds_{n}_agn{int(thr * 100)}.json"), "w")); print(n, a, "->", b)
