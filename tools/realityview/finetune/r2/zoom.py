"""แผ่นซูมของผู้สมัครขนาดเล็ก (ด้านยาว < 90 px) ต่อเฟรม: ครอปขยายพร้อมกรอบ ป้าย <กล้อง><id><คลาส>  ใช้: python r2/zoom.py cand|pool_<tag>  -> gold/zoom_<src>/<clip>_<frame>.jpg"""
import json, os, sys
import numpy as np, cv2
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
import importlib; G1 = importlib.import_module("04_gold")
from gold2 import GD, cell
src = sys.argv[1]; cand = json.load(open(os.path.join(GD, src + ".json"))); gold = json.load(open(os.path.join(GD, "gold.json"))) if src != "cand" else {}
od = os.path.join(GD, "zoom_" + src); os.makedirs(od, exist_ok=True); byf = {}
for s in cand: byf.setdefault(C.parse_stem(s)[:2], []).append(s)
TH = 260
for (c, f), ss in sorted(byf.items()):
    tiles = []
    for cam in C.CAMS:
        s = C.stem(c, f, cam)
        if s not in cand: continue
        im = cell(s)
        for i, d in enumerate(cand[s]):
            x1, y1, x2, y2 = d["box"]; w, h = x2 - x1, y2 - y1
            if max(w, h) >= 90 and src == "cand": continue
            m = max(w, h, 24) * 0.9; a, b, c2, e = int(max(x1 - m, 0)), int(max(y1 - m, 0)), int(min(x2 + m, C.W)), int(min(y2 + m, C.H))
            cr = im[b:e, a:c2]; k = TH / cr.shape[0]; cr = cv2.resize(cr, (max(int(cr.shape[1] * k), 8), TH), interpolation=cv2.INTER_CUBIC)
            col = G1.COL.get(d["cls"], (200, 200, 200)); cv2.rectangle(cr, (int((x1 - a) * k), int((y1 - b) * k)), (int((x2 - a) * k), int((y2 - b) * k)), col, 1)
            for o in gold.get(s, {}).get("obj", []):
                cv2.rectangle(cr, (int((o[1] - a) * k), int((o[2] - b) * k)), (int((o[3] - a) * k), int((o[4] - b) * k)), (255, 255, 255), 1)
            t = f"{cam[:2]}{i}{G1.LET[d['cls']]}"; cv2.rectangle(cr, (0, 0), (len(t) * 11 + 4, 18), (0, 0, 0), -1); cv2.putText(cr, t, (2, 14), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1)
            tiles.append(cr)
    if not tiles: continue
    rows, cur, wsum = [], [], 0
    for t in tiles:
        if wsum + t.shape[1] > 2200 and cur: rows.append(cur); cur, wsum = [], 0
        cur.append(t); wsum += t.shape[1] + 4
    rows.append(cur); W_ = max(sum(t.shape[1] + 4 for t in r) for r in rows); out = []
    for r in rows:
        row = np.zeros((TH, W_, 3), np.uint8); x = 0
        for t in r: row[:, x:x + t.shape[1]] = t; x += t.shape[1] + 4
        out.append(row); out.append(np.zeros((4, W_, 3), np.uint8))
    cv2.imwrite(os.path.join(od, f"{c}_{f:04d}.jpg"), np.vstack(out), [cv2.IMWRITE_JPEG_QUALITY, 90])
print("zoom sheets", len(byf))
