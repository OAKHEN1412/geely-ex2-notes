"""r3 — วัดเวลา YOLO ล้วน ๆ (FP32, batch 4 ภาพ view 640x380 เหมือน rv3, conf 0.35, agnostic NMS) สลับโมเดลหลายรอบกันผลเพี้ยนจากอุณหภูมิ/โหลดเครื่อง
ใช้ (FT_ROUND=3): python r3/speed3.py <out.json> name=weights ... [--rounds 3]"""
import json, os, sys, time
import numpy as np, torch
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
from ultralytics import YOLO
a = sys.argv[1:]; rounds = int(a[a.index("--rounds") + 1]) if "--rounds" in a else 3
models = dict(x.split("=", 1) for x in a[1:] if "=" in x)
gold = json.load(open(os.path.join(C.OUT, "gold", "gold.json"))); V = C.ViewMap(); import cv2
ks = sorted(gold)[::13][:4]; ims = [V.view(cv2.imread(os.path.join(C.DS, "cells", k + ".jpg")), C.CAMS.index(C.parse_stem(k)[2])) for k in ks]
M = {n: YOLO(w) for n, w in models.items()}; T = {n: [] for n in M}
for r in range(rounds):
    for n, m in M.items():
        for _ in range(15): m.predict(ims, imgsz=640, conf=0.35, iou=0.7, classes=C.IDS, verbose=False, device=0, agnostic_nms=True)
        torch.cuda.synchronize(); t = []
        for _ in range(60):
            t0 = time.perf_counter(); m.predict(ims, imgsz=640, conf=0.35, iou=0.7, classes=C.IDS, verbose=False, device=0, agnostic_nms=True); torch.cuda.synchronize(); t.append((time.perf_counter() - t0) * 1000)
        T[n].append(float(np.median(t)))
out = {n: dict(median_ms_per_4_images=round(float(np.median(v)), 1), rounds=[round(x, 1) for x in v]) for n, v in T.items()}
print(json.dumps(out, indent=1)); json.dump(out, open(a[0], "w"), indent=1)
