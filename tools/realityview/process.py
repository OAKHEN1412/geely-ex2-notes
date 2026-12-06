"""
ทดลอง "Reality View" แบบออฟไลน์บนคอม จากคลิปกล้องติดรถ (ตาราง 2x2: หน้า หลัง / ซ้าย ขวา, 1536x960 @5fps)

ขั้นตอน: แกะภาพตาปลา (กล้องหน้า+หลัง) เป็นภาพปกติ -> YOLO หา/ติดตามรถ คน มอไซค์ -> ประเมินระยะจากความสูงกรอบ
-> เขียน data.json (ตำแหน่งวัตถุรอบรถทุกเฟรม) + front_ai.mp4 / rear_ai.mp4 (ภาพที่ AI เห็น) ให้ viewer.html วาด 3D

ใช้:  _build/ai-venv/Scripts/python tools/realityview/process.py <out_dir> clip1.mp4 clip2.mp4 ...
"""
import json, subprocess, sys, os, re
import numpy as np, cv2
from ultralytics import YOLO

SEG_W, SEG_H = 768, 480          # ช่องละกล้องในตาราง
OUT_W, OUT_H = 960, 540          # ภาพที่แกะแล้ว
HFOV = 110.0
F_FISH = 270.0                   # โฟกัสตาปลา (equidistant) ที่ความกว้าง 768 — จูนจากภาพจริง
FN = (OUT_W / 2) / np.tan(np.radians(HFOV / 2))
CY_SHIFT = 40                    # เลื่อนมุมมองขึ้น (กล้องก้มลง)

# ความสูงจริงโดยประมาณ (ม.) ใช้ประเมินระยะ: Z = FN * H / h_px
CLASSES = {0: ("person", 1.7), 1: ("bicycle", 1.6), 2: ("car", 1.5), 3: ("motorcycle", 1.5),
           5: ("bus", 3.2), 7: ("truck", 2.8)}
CAM_Z = {"front": 2.0, "rear": -2.1}   # ตำแหน่งกล้องจากกลางรถ (ม.)


def make_map():
    K = np.array([[F_FISH, 0, SEG_W / 2], [0, F_FISH, SEG_H / 2], [0, 0, 1]], np.float64)
    Kn = np.array([[FN, 0, OUT_W / 2], [0, FN, OUT_H / 2 + CY_SHIFT], [0, 0, 1]], np.float64)
    return cv2.fisheye.initUndistortRectifyMap(K, np.zeros(4), np.eye(3), Kn, (OUT_W, OUT_H), cv2.CV_16SC2)


def writer(path):
    return subprocess.Popen(["ffmpeg", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "bgr24",
                             "-s", f"{OUT_W}x{OUT_H}", "-r", "5", "-i", "-", "-c:v", "libx264", "-preset", "veryfast",
                             "-crf", "26", "-pix_fmt", "yuv420p", "-movflags", "+faststart", path],
                            stdin=subprocess.PIPE)


def clip_start(path):
    m = re.search(r"cam_(\d{8})_(\d{6})", os.path.basename(path))
    hh, mm, ss = int(m.group(2)[:2]), int(m.group(2)[2:4]), int(m.group(2)[4:])
    return hh * 3600 + mm * 60 + ss, m.group(2)


def main():
    out, clips = sys.argv[1], sorted(sys.argv[2:])
    os.makedirs(out, exist_ok=True)
    m1, m2 = make_map()
    models = {"front": YOLO("yolo11m.pt"), "rear": YOLO("yolo11m.pt")}   # แยกตัวติดตามต่อกล้อง
    wr = {c: writer(os.path.join(out, f"{c}_ai.mp4")) for c in models}
    frames, t0 = [], None
    hist = {}   # (cam,id) -> รายการ z ล่าสุด (กรองสั่น)
    for clip in clips:
        start, label = clip_start(clip)
        if t0 is None: t0 = start
        cap = cv2.VideoCapture(clip)
        n = 0
        while True:
            ok, grid = cap.read()
            if not ok: break
            t = start - t0 + n / 5.0
            n += 1
            objs = []
            for cam, (x0, y0) in (("front", (0, 0)), ("rear", (SEG_W, 0))):
                seg = grid[y0:y0 + SEG_H, x0:x0 + SEG_W]
                img = cv2.remap(seg, m1, m2, cv2.INTER_LINEAR)
                r = models[cam].track(img, persist=True, classes=list(CLASSES), conf=0.35, verbose=False,
                                      tracker="bytetrack.yaml")[0]
                vis = img.copy()
                if r.boxes is not None and len(r.boxes):
                    for b, c, tid in zip(r.boxes.xyxy.cpu().numpy(), r.boxes.cls.cpu().numpy().astype(int),
                                         (r.boxes.id.cpu().numpy().astype(int) if r.boxes.id is not None
                                          else [-1] * len(r.boxes))):
                        x1, y1, x2, y2 = b
                        name, hreal = CLASSES[c]
                        h = y2 - y1
                        if h < 8: continue
                        z = FN * hreal / h                     # ระยะตามแนวกล้อง (ม.)
                        if y2 > OUT_H - 3:                     # กรอบโดนขอบล่าง → ความสูงถูกตัด ใช้ความกว้างแทน
                            z = min(z, FN * (0.5 if c == 0 else 1.8) / max(x2 - x1, 1))
                        key = (cam, int(tid))
                        hz = hist.setdefault(key, [])
                        hz.append(z); del hz[:-5]
                        z = float(np.median(hz))
                        x = ((x1 + x2) / 2 - OUT_W / 2) / FN * z   # ซ้าย/ขวาของกล้อง (ม.)
                        if cam == "front": wx, wz = x, CAM_Z[cam] + z
                        else: wx, wz = -x, CAM_Z[cam] - z          # กล้องหลังมองกลับด้าน
                        if z > 60: continue
                        objs.append([f"{cam[0]}{tid}", name, round(wx, 2), round(wz, 2)])
                        col = (0, 200, 255) if z > 8 else (0, 140, 255) if z > 4 else (0, 0, 255)
                        cv2.rectangle(vis, (int(x1), int(y1)), (int(x2), int(y2)), col, 2)
                        cv2.putText(vis, f"{name} {z:.1f}m", (int(x1), max(18, int(y1) - 6)), 0, 0.6, col, 2)
                cv2.putText(vis, f"{cam.upper()}  {label[:2]}:{label[2:4]}  +{n/5:.0f}s", (10, 28), 0, 0.8,
                            (255, 255, 255), 2)
                wr[cam].stdin.write(vis.tobytes())
            frames.append({"t": round(t, 2), "o": objs})
        cap.release()
        print(f"{os.path.basename(clip)}: {n} เฟรม · รวม {len(frames)}", flush=True)
    for w in wr.values(): w.stdin.close(); w.wait()
    json.dump({"fps": 5, "start": t0, "frames": frames}, open(os.path.join(out, "data.json"), "w"))
    print("เสร็จ", out)


if __name__ == "__main__":
    main()
