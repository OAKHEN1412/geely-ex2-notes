"""
ขั้น 2b — ครูบน "ภาพเสมือน 640x380" โดยตรง (พิกัดของภาพที่ rv3 ป้อนให้ตัวตรวจจับ) เพื่อเอา "กรอบที่แน่นพอดีในโดเมน view"
  เหตุผล: ป้ายโดเมน view ที่ได้จากการแปลงกรอบช่องดิบด้วยเรขาคณิตจะหลวม/ขอบล่างต่ำกว่าวัตถุจริงอย่างเป็นระบบ (วัตถุขอบตาปลาเอียง)
          rv3 คำนวณระยะจากขอบล่างของกรอบ -> โมเดลที่เรียนป้ายแบบนั้นวางรถใกล้เกินจริง 1-2 ม. (วัดได้จริงในรอบแรก)
  ที่นี่: YOLO11x (ภาพขยาย imgsz 896) + RT-DETR-L (640) บนภาพเสมือนที่ไม่เบลอ -> _drive/ft_eval/teacher_view/<clip>.json  {stem: [[fam, cls, conf, x1, y1, x2, y2]]}
  05_build ใช้กรอบเหล่านี้ "แทนตำแหน่ง" ของป้ายที่ครูรับแล้ว (ตัวตน/คลาสยังมาจากการรวมผลใน 03_fuse)
ใช้:  python 02b_view_teacher.py <models_dir> [--sub N] [clips ...]      (ทำเฉพาะเฟรมของ split train/val; --sub N = train ทุก ๆ N เฟรมเหมือน 06_train)
"""
import json, os, sys, glob
import numpy as np, cv2
import ft_common as C


def main():
    md = sys.argv[1]; args = sys.argv[2:]; sub = int(args[args.index("--sub") + 1]) if "--sub" in args else 1
    only = [a for a in args if a.replace('_', '').isdigit() and len(a) >= 6 and a != str(sub)]
    from ultralytics import YOLO, RTDETR
    yx = YOLO(os.path.join(md, "yolo11x.pt")); rt = RTDETR(os.path.join(md, "rtdetr-l.pt")); V = C.ViewMap()
    od = os.path.join(C.OUT, "teacher_view"); os.makedirs(od, exist_ok=True)
    for p in sorted(glob.glob(os.path.join(C.OUT, "pseudo", "*.json"))):
        clip = os.path.basename(p)[:-5]; op = os.path.join(od, clip + ".json")
        if (only and clip not in only) or os.path.exists(op): continue
        stems = []
        for s in json.load(open(p)):
            _, f, cam = C.parse_stem(s); sp = C.split_of(clip, f)
            if sp == "val" or (sp == "train" and (f // C.STRIDE) % (C.sub_of(clip) if C.R2 else sub) == 0): stems.append(s)
        out = {}
        for i in range(0, len(stems), 4):
            b = stems[i:i + 4]; ims = [V.view(cv2.imread(os.path.join(C.DS, "cells", s + ".jpg")), C.CAMS.index(C.parse_stem(s)[2])) for s in b]
            for fam, (m, sz) in enumerate(((yx, 896), (rt, 640))):
                for s, r in zip(b, m.predict(ims, imgsz=sz, conf=0.10, iou=0.6, classes=C.IDS, verbose=False, device=0, max_det=100)):
                    out.setdefault(s, []).extend([fam, int(c), round(float(cf), 3), *[round(float(v), 1) for v in bb]] for c, cf, bb in zip(r.boxes.cls.cpu().numpy(), r.boxes.conf.cpu().numpy(), r.boxes.xyxy.cpu().numpy()))
        json.dump(out, open(op, "w")); print(clip, len(stems), "views", sum(len(v) for v in out.values()), "boxes", flush=True)


if __name__ == "__main__": main()
