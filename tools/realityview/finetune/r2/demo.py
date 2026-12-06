"""
รอบ 2 — วิดีโอเทียบ stock YOLO11m กับโมเดลใหม่ เคียงข้างกัน (โดเมน view 640x380 ที่ rv3 ป้อนตัวตรวจจับ, 4 กล้อง 2x2 ต่อฝั่ง)
  ช่วงกลางคืน + กลางวัน จากคลิปทดสอบ (ไม่เคยใช้เทรน)  กรอบ = คลาส + conf
ใช้ (FT_ROUND=2): python r2/demo.py <base.pt> <new.pt> <new_conf> <new_label> <out.mp4> [--base-conf 0.35]
"""
import os, subprocess, sys
import numpy as np, cv2
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C

SEG = [("NIGHT", "180913", 100, 100), ("NIGHT", "181914", 20, 100), ("DAY", C.D3 + "132456", 20, 100), ("DAY", C.D3 + "144625", 190, 100)]
COL = {0: (0, 220, 255), 1: (255, 160, 0), 2: (80, 235, 80), 3: (255, 220, 0), 5: (255, 0, 255), 7: (0, 140, 255)}
F = cv2.FONT_HERSHEY_SIMPLEX


def clip_path(clip): return C.clips()[clip]


def draw(views, res, conf):
    n = 0; out = []
    for cam, v, r in zip(C.CAMS, views, res):
        im = v.copy()
        for c, p, b in zip(r.boxes.cls.cpu().numpy().astype(int), r.boxes.conf.cpu().numpy(), r.boxes.xyxy.cpu().numpy()):
            if p < conf: continue
            n += 1; x1, y1, x2, y2 = [int(round(t)) for t in b]; col = COL.get(c, (255, 255, 255)); cv2.rectangle(im, (x1, y1), (x2, y2), col, 2)
            t = f"{C.COCO[c]} {p:.2f}"; (tw, th), _ = cv2.getTextSize(t, F, 0.42, 1); ty = y1 - 3 if y1 > th + 6 else y2 + th + 3
            cv2.rectangle(im, (x1, ty - th - 2), (x1 + tw + 2, ty + 2), col, -1); cv2.putText(im, t, (x1 + 1, ty), F, 0.42, (0, 0, 0), 1, cv2.LINE_AA)
        cv2.putText(im, cam, (6, 16), F, 0.5, (0, 0, 0), 3, cv2.LINE_AA); cv2.putText(im, cam, (6, 16), F, 0.5, (255, 255, 255), 1, cv2.LINE_AA); out.append(im)
    g = np.vstack([np.hstack(out[:2]), np.hstack(out[2:])])
    return cv2.resize(g, (960, 570), interpolation=cv2.INTER_AREA), n


def title(w, text, sub, col):
    bar = np.full((44, w, 3), 24, np.uint8); cv2.putText(bar, text, (10, 29), F, 0.8, col, 2, cv2.LINE_AA)
    (tw, _), _ = cv2.getTextSize(sub, F, 0.6, 1); cv2.putText(bar, sub, (w - tw - 10, 28), F, 0.6, (230, 230, 230), 1, cv2.LINE_AA)
    return bar


def main():
    from ultralytics import YOLO
    bw, nw, label, outp = sys.argv[1], sys.argv[2], sys.argv[4], sys.argv[5]; ncf = [float(x) for x in sys.argv[3].split(",")]; ncf = dict(DAY=ncf[0], NIGHT=ncf[-1]); agn = "--agnostic" in sys.argv   # <new_conf> = ค่าเดียว หรือ "กลางวัน,กลางคืน"; --agnostic = NMS ข้ามคลาสสำหรับโมเดลใหม่
    bconf = float(sys.argv[sys.argv.index("--base-conf") + 1]) if "--base-conf" in sys.argv else 0.35
    mb, mn = YOLO(bw), YOLO(nw); V = C.ViewMap(); tmp = outp + ".tmp.avi"; vw = None; tot = [0, 0]
    for tod, clip, f0, nf in SEG:
        cap = cv2.VideoCapture(clip_path(clip)); cap.set(cv2.CAP_PROP_POS_FRAMES, 0); f = -1
        while True:
            ok, g = cap.read(); f += 1
            if not ok or f >= f0 + nf: break
            if f < f0 or g.shape[:2] != (960, 1536): continue
            views = [V.view(g[y:y + C.H, x:x + C.W], ci) for ci, (x, y) in enumerate(C.CELL[c] for c in C.CAMS)]
            halves = []
            for k, (m, cf, name, col) in enumerate(((mb, bconf, "STOCK YOLO11m", (200, 200, 255)), (mn, ncf[tod.split()[0]], label, (160, 255, 160)))):
                r = m.predict(views, imgsz=640, conf=cf, iou=0.7, classes=C.IDS, verbose=False, device=0, max_det=100, agnostic_nms=bool(agn and k == 1)); im, n = draw(views, r, cf); tot[k] += n
                halves.append(np.vstack([title(960, f"{name}  conf>={cf:.2f}", f"{n} boxes", col), im]))
            fr = np.hstack([halves[0], np.full((halves[0].shape[0], 4, 3), 255, np.uint8), halves[1]])
            cap_t = f"{tod}  clip {clip[-6:-4]}:{clip[-4:-2]}  frame {f}   (rv3 view domain, held-out test clip)"
            foot = np.full((30, fr.shape[1], 3), 24, np.uint8); cv2.putText(foot, cap_t, (10, 21), F, 0.6, (255, 255, 255), 1, cv2.LINE_AA); fr = np.vstack([fr, foot])
            if vw is None: vw = cv2.VideoWriter(tmp, cv2.VideoWriter_fourcc(*"MJPG"), 5, (fr.shape[1], fr.shape[0]))
            vw.write(fr)
        cap.release(); print(tod, clip, "done", tot, flush=True)
    vw.release()
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", tmp, "-c:v", "libx264", "-preset", "slow", "-crf", "24", "-pix_fmt", "yuv420p", "-r", "10", "-movflags", "+faststart", outp], check=True)
    os.remove(tmp); print("wrote", outp, os.path.getsize(outp) // 1024, "KB", "boxes base/new", tot)


if __name__ == "__main__": main()
