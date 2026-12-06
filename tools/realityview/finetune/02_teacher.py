"""
ขั้น 2 — ครู (teacher) หลายตัว หลายมุมมอง (TTA) บนช่องกล้องดิบ -> เก็บ detection ดิบทุก pass ไว้รวมทีหลัง (03_fuse.py)
  pass 0  YOLO11x  ช่องดิบ ขยาย imgsz 1280           pass 4  RT-DETR-L ช่องดิบ 640
  pass 1  YOLO11x  ช่องดิบ กลับซ้ายขวา 1280          pass 5  RT-DETR-L ช่องดิบ กลับซ้ายขวา 640
  pass 2  YOLO11x  ช่องดิบ ยกแกมมา (ภาพมืด) 960      pass 6  RT-DETR-L ภาพเสมือน equirect 896x532
  pass 3  YOLO11x  ภาพเสมือน equirect 896x532 (แก้ตาปลา: วัตถุขอบภาพตั้งตรง) แล้วแปลงกรอบกลับมาช่องดิบ
ผล: _drive/ft_eval/teacher/<clip>.json = {stem: [[pass, cls, conf, x1, y1, x2, y2], ...]}  (พิกัดช่องดิบ 768x480, conf >= 0.08)
ใช้:  python 02_teacher.py <models_dir> [clip ...]        (ต้องมี yolo11x.pt, rtdetr-l.pt ใน models_dir)
"""
import glob, json, os, sys, time
import numpy as np, cv2, torch
import ft_common as C

CONF = 0.08; B = 4
HW, HH = 896, 532


def hires_map():
    """แผนที่ภาพเสมือนความละเอียดสูงสำหรับครู (สูตรเดียวกับ ViewMap แต่ 896x532)"""
    V = C.ViewMap(); import geom, rv_geom
    mx, my = [], []
    for cam in geom.ORDER:
        u, v, ok, _ = geom.project(np.array(geom.CAMS[cam]["pos"]) + rv_geom.view_dirs(cam, HW, HH), cam)
        mx.append(u.astype(np.float32)); my.append(v.astype(np.float32))
    return np.stack(mx), np.stack(my)


def gamma_lift(im):
    lut = (np.linspace(0, 1, 256) ** 0.55 * 255).astype(np.uint8)
    return cv2.LUT(im, lut)


def run(model, ims, imgsz):
    out = []
    for r in model.predict(ims, imgsz=imgsz, conf=CONF, iou=0.6, classes=C.IDS, verbose=False, device=0, max_det=100):
        b = r.boxes
        out.append(np.concatenate([b.cls.cpu().numpy()[:, None], b.conf.cpu().numpy()[:, None], b.xyxy.cpu().numpy()], 1) if len(b) else np.zeros((0, 6), np.float32))
    return out


def main():
    md = sys.argv[1]; want = sys.argv[2:]
    from ultralytics import YOLO, RTDETR
    yx = YOLO(os.path.join(md, "yolo11x.pt")); rt = RTDETR(os.path.join(md, "rtdetr-l.pt"))
    mx, my = hires_map(); od = os.path.join(C.OUT, "teacher"); os.makedirs(od, exist_ok=True)
    files = sorted(glob.glob(os.path.join(C.DS, "cells", "*.jpg")))
    byclip = {}
    for f in files: byclip.setdefault(C.parse_stem(os.path.basename(f)[:-4])[0], []).append(f)
    for clip, fs in byclip.items():
        if want and clip not in want: continue
        op = os.path.join(od, clip + ".json")
        if os.path.exists(op): continue
        res = {}; t0 = time.time()
        for i in range(0, len(fs), B):
            st = [os.path.basename(f)[:-4] for f in fs[i:i + B]]; ims = [cv2.imread(f) for f in fs[i:i + B]]
            ci = [C.CAMS.index(C.parse_stem(s)[2]) for s in st]
            fl = [im[:, ::-1].copy() for im in ims]
            vw = [cv2.remap(im, mx[c], my[c], cv2.INTER_LINEAR) for im, c in zip(ims, ci)]
            P = [run(yx, ims, 1280), run(yx, fl, 1280), run(yx, [gamma_lift(im) for im in ims], 960), run(yx, vw, 896), run(rt, ims, 640), run(rt, fl, 640), run(rt, vw, 640)]
            for k, s in enumerate(st):
                rows = []
                for p, dets in enumerate(P):
                    for c, cf, x1, y1, x2, y2 in dets[k]:
                        if p in (1, 5): x1, x2 = C.W - x2, C.W - x1
                        if p in (3, 6):                                           # ภาพเสมือน -> ช่องดิบ: กรอบล้อมของพิกเซลต้นทางตามขอบกรอบ
                            xa, xb, ya, yb = int(max(x1, 0)), int(min(x2, HW - 1)), int(max(y1, 0)), int(min(y2, HH - 1))
                            if xb <= xa or yb <= ya: continue
                            sx = mx[ci[k]][ya:yb + 1, xa:xb + 1]; sy = my[ci[k]][ya:yb + 1, xa:xb + 1]
                            ok = (sx >= 0) & (sx <= C.W - 1) & (sy >= 0) & (sy <= C.H - 1)
                            if ok.mean() < 0.3: continue
                            x1, x2, y1, y2 = sx[ok].min(), sx[ok].max(), sy[ok].min(), sy[ok].max()
                        rows.append([p, int(c), round(float(cf), 3), round(float(x1), 1), round(float(y1), 1), round(float(x2), 1), round(float(y2), 1)])
                res[s] = rows
            if i % 200 == 0: print(clip, i, len(fs), f"{(time.time() - t0) / (i + B):.2f}s/img", flush=True)
        json.dump(res, open(op, "w"))
        print("done", clip, len(fs), f"{time.time() - t0:.0f}s", flush=True)


if __name__ == "__main__": main()
