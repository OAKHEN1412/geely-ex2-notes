"""r3 — สำรวจคลิปใหม่ทุกคลิป: ความสว่าง (กลางวัน/กลางคืน), การเคลื่อนที่ (ขับ/จอดนิ่ง), และนับวัตถุด้วย YOLO11m เดิมบน 6 เฟรมต่อคลิป (รถใหญ่/คน/มอเตอร์ไซค์)
ใช้: python r3/survey3.py <out.json> <models_dir_with_yolo11m> <clips_dir> [<clips_dir> ...]"""
import glob, json, os, sys
import cv2, numpy as np
out, mp, dirs = sys.argv[1], sys.argv[2], sys.argv[3:]
from ultralytics import YOLO
m = YOLO(os.path.join(mp, "yolo11m.pt")); res = {}
CELLS = {"front": (0, 0), "rear": (768, 0), "left": (0, 480), "right": (768, 480)}
for d in dirs:
    for p in sorted(glob.glob(os.path.join(d, "cam_*.mp4"))):
        key = os.path.basename(p)[4:-4]; cap = cv2.VideoCapture(p); n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT)); fr = {}
        for f in (10, 60, 110, 160, 210, 260):
            cap.set(cv2.CAP_PROP_POS_FRAMES, min(f, max(n - 2, 0))); ok, g = cap.read()
            if ok and g.shape[:2] == (960, 1536): fr[f] = g
        if len(fr) < 3: res[key] = dict(n=n, bad=True); continue
        ks = sorted(fr); bright = float(np.mean([cv2.cvtColor(fr[k][:480, :768], cv2.COLOR_BGR2GRAY).mean() for k in ks]))
        diffs = [float(np.abs(fr[a][:480, :768].astype(np.int16) - fr[b][:480, :768].astype(np.int16)).mean()) for a, b in zip(ks[:-1], ks[1:])]      # ห่าง 10 วิ -> ฉากเปลี่ยนมาก = ขับ
        cells = [fr[k][y:y + 480, x:x + 768] for k in ks for (x, y) in CELLS.values()]; cnt = dict(car=0, truck=0, bus=0, person=0, motorcycle=0, bicycle=0)
        for r in m.predict(cells, imgsz=768, conf=0.4, verbose=False, device=0, classes=[0, 1, 2, 3, 5, 7]):
            for c in r.boxes.cls.cpu().numpy(): cnt[r.names[int(c)]] += 1
        res[key] = dict(n=n, bright=round(bright, 1), diff=round(float(np.mean(diffs)), 1), **cnt)
        print(key, res[key], flush=True)
json.dump(res, open(out, "w"), indent=1)
