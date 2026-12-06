"""วินิจฉัย: ทำไมคลิปลานจอดไม่มีโมเดล — นับ detection ดิบต่อกล้องและเหตุที่ถูกทิ้ง   ใช้: python diag_garage.py <clip.mp4> <start> <calib.json> <yolo.pt>"""
import sys, os, collections
import numpy as np, cv2, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rv3
from rv3 import geom
from ultralytics import YOLO
CLS = {0: "person", 1: "bicycle", 2: "car", 3: "motorcycle", 5: "bus", 7: "truck"}
St = rv3.Stage3("cuda", sys.argv[3]); yolo = YOLO(sys.argv[4]); cap = cv2.VideoCapture(sys.argv[1]); cap.set(1, int(sys.argv[2]))
why = collections.Counter(); kept = collections.Counter(); raw = collections.Counter(); gate = collections.Counter()
for i in range(0, 100):
    ok, g = cap.read()
    if i % 5: continue
    cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).cuda()
    v, _ = St.G.views(cells); _, veh = St.S.segment(v)
    vb = (v.clamp(0, 1).permute(0, 2, 3, 1).flip(-1) * 255).byte().cpu().numpy()
    for ci, r in enumerate(yolo.predict([cv2.resize(x, (640, 380)) for x in vb], imgsz=640, conf=0.35, classes=list(CLS), verbose=False, device=0)): raw[geom.ORDER[ci]] += len(r.boxes)
    dbg = []; ds = rv3.detections(yolo, v, veh, St.G, CLS, dbg=dbg); why.update(dbg)
    for d in ds:
        kept[geom.ORDER[d["cam"]]] += 1; gate["pass" if (d["segf"] >= 0.15 or d["conf"] >= 0.6 or d["area"] >= 0.12) else "seg_gate_reject"] += 1
print("raw per cam", dict(raw)); print("after geometry per cam", dict(kept)); print("reasons", dict(why)); print("gate", dict(gate))
