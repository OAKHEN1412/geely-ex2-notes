"""
"Reality View" ออฟไลน์ — เวอร์ชันเร็ว (ผลลัพธ์รูปแบบเดียวกับ process.py: data.json + front_ai.mp4 + rear_ai.mp4)

ต่างจาก process.py ตรงไหน:
  - 3 เธรดต่อกันเป็นท่อ: ถอดรหัสวิดีโอ -> GPU (แกะตาปลา + YOLO) -> ติดตาม/วาด/เข้ารหัส  (GPU ไม่ต้องรอ CPU)
  - แกะตาปลาบน GPU (grid_sample) แทน cv2.remap, ย่อ+letterbox บน GPU
  - รวมกล้องหน้า+หลัง และหลายเฟรม เป็น batch เดียว, FP16
  - เรียกโมเดล + NMS ตรง ๆ และใช้ BYTETracker ตรง ๆ (ตัวติดตามแยกต่อกล้องเหมือนเดิม) ไม่ผ่าน model.track()
  - ถ้ามีไฟล์ TensorRT (.engine) ที่ตรงกับ batch/imgsz จะใช้ให้อัตโนมัติ (สร้างด้วย --export-engine)

ใช้:  _build/ai-venv/Scripts/python tools/realityview/process_fast.py <out_dir> clip1.mp4 clip2.mp4 ...
ตัวเลือก (ใส่ตรงไหนก็ได้):
  --model yolo11m.pt   โมเดล (.pt หรือ .engine)      --imgsz 640     ด้านยาวของภาพเข้าโมเดล
  --batch 4            จำนวนเฟรมต่อ batch (x2 กล้อง)   --half          ใช้ FP16 (GTX 16xx: ช้าลง+NaN บน PyTorch อย่าใช้; ใช้ได้กับ TensorRT)
  --enc x264|nvenc     ตัวเข้ารหัสวิดีโอผลลัพธ์         --export-engine สร้างไฟล์ TensorRT แล้วออก
  --profile            จับเวลาย่อยในช่วง GPU
"""
import argparse, json, os, queue, re, subprocess, sys, threading, time
import numpy as np, cv2, torch, torch.nn.functional as F

SEG_W, SEG_H = 768, 480          # ช่องละกล้องในตาราง
OUT_W, OUT_H = 960, 540          # ภาพที่แกะแล้ว
HFOV = 110.0
F_FISH = 270.0                   # โฟกัสตาปลา (equidistant) ที่ความกว้าง 768 — จูนจากภาพจริง
FN = (OUT_W / 2) / np.tan(np.radians(HFOV / 2))
CY_SHIFT = 40                    # เลื่อนมุมมองขึ้น (กล้องก้มลง)
FPS = 5

# ความสูงจริงโดยประมาณ (ม.) ใช้ประเมินระยะ: Z = FN * H / h_px
CLASSES = {0: ("person", 1.7), 1: ("bicycle", 1.6), 2: ("car", 1.5), 3: ("motorcycle", 1.5),
           5: ("bus", 3.2), 7: ("truck", 2.8)}
CAM_Z = {"front": 2.0, "rear": -2.1}   # ตำแหน่งกล้องจากกลางรถ (ม.)
CAMS = ("front", "rear")               # front = ซ้ายบนของตาราง, rear = ขวาบน
CONF, IOU = 0.35, 0.7


def make_grid(dev):
    """แผนที่แกะตาปลาแบบเดียวกับ process.py แต่อยู่ในรูป grid ของ torch.grid_sample (1,H,W,2)"""
    K = np.array([[F_FISH, 0, SEG_W / 2], [0, F_FISH, SEG_H / 2], [0, 0, 1]], np.float64)
    Kn = np.array([[FN, 0, OUT_W / 2], [0, FN, OUT_H / 2 + CY_SHIFT], [0, 0, 1]], np.float64)
    mx, my = cv2.fisheye.initUndistortRectifyMap(K, np.zeros(4), np.eye(3), Kn, (OUT_W, OUT_H), cv2.CV_32FC1)
    g = np.stack([2 * mx / (SEG_W - 1) - 1, 2 * my / (SEG_H - 1) - 1], -1)
    return torch.from_numpy(g).to(dev)[None]


def writer(path, enc):
    codec = (["-c:v", "h264_nvenc", "-preset", "p4", "-rc", "constqp", "-qp", "27", "-bf", "0"] if enc == "nvenc"
             else ["-c:v", "libx264", "-preset", "veryfast", "-crf", "26"])
    return subprocess.Popen(["ffmpeg", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "bgr24",
                             "-s", f"{OUT_W}x{OUT_H}", "-r", str(FPS), "-i", "-", *codec,
                             "-pix_fmt", "yuv420p", "-movflags", "+faststart", path], stdin=subprocess.PIPE)


def clip_start(path):
    m = re.search(r"cam_(\d{8})_(\d{6})", os.path.basename(path))
    hh, mm, ss = int(m.group(2)[:2]), int(m.group(2)[2:4]), int(m.group(2)[4:])
    return hh * 3600 + mm * 60 + ss, m.group(2)


def net_shape(imgsz):
    """ขนาดภาพเข้าโมเดล (letterbox แบบ rect ของ ultralytics): คืน (H, W, สูงจริงหลังย่อ, ขอบบน, อัตราย่อ)"""
    r = imgsz / OUT_W
    nh = round(OUT_H * r)
    H = int(np.ceil(nh / 32) * 32)
    return H, imgsz, nh, (H - nh) // 2, r


def engine_path(model, imgsz, batch, half):
    return f"{os.path.splitext(model)[0]}_{imgsz}_b{batch * 2}_{'fp16' if half else 'fp32'}.engine"


def export_engine(a):
    from ultralytics import YOLO
    H, W, *_ = net_shape(a.imgsz)
    f = YOLO(a.model).export(format="engine", imgsz=(H, W), batch=a.batch * 2, half=a.half, device=0, workspace=2)
    dst = engine_path(a.model, a.imgsz, a.batch, a.half)
    os.replace(f, dst)
    print("engine:", dst)


class Stage:
    """จับเวลาทำงานจริงของแต่ละช่วง (ไม่นับเวลารอคิว)"""
    def __init__(self): self.t = {}
    def add(self, k, t0): self.t[k] = self.t.get(k, 0.0) + time.perf_counter() - t0


def reader(clips, q, st):
    """เธรด 1: ถอดรหัส ส่งเฉพาะครึ่งบนของตาราง (หน้า+หลัง)"""
    t0 = None
    for clip in clips:
        start, label = clip_start(clip)
        if t0 is None: t0 = start
        cap = cv2.VideoCapture(clip)
        n = 0
        while True:
            a = time.perf_counter()
            ok, grid = cap.read()
            if not ok: break
            top = np.ascontiguousarray(grid[:SEG_H])
            st.add("decode", a)
            n += 1
            q.put((top, round(start - t0 + (n - 1) / FPS, 2), n, label))
        cap.release()
        q.put(("clip", os.path.basename(clip), n))
    q.put(None)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out"); ap.add_argument("clips", nargs="*")
    ap.add_argument("--model", default="yolo11m.pt"); ap.add_argument("--imgsz", type=int, default=640)
    ap.add_argument("--batch", type=int, default=4); ap.add_argument("--half", action="store_true")
    ap.add_argument("--enc", choices=("x264", "nvenc"), default="x264")
    ap.add_argument("--export-engine", action="store_true"); ap.add_argument("--profile", action="store_true")
    a = ap.parse_intermixed_args()
    if a.export_engine: return export_engine(a)
    out, clips, B = a.out, sorted(a.clips), a.batch
    os.makedirs(out, exist_ok=True)
    twall = time.perf_counter()

    from ultralytics.nn.autobackend import AutoBackend
    from torchvision.ops import batched_nms
    from ultralytics.engine.results import Boxes
    from ultralytics.trackers.byte_tracker import BYTETracker
    from ultralytics.utils import IterableSimpleNamespace, YAML
    from ultralytics.utils.checks import check_yaml

    dev = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    torch.backends.cudnn.benchmark = True
    half = a.half and dev.type == "cuda"
    weights = a.model
    eng = engine_path(a.model, a.imgsz, B, half)
    if weights.endswith(".pt") and os.path.exists(eng): weights = eng
    if weights.endswith(".pt") and not os.path.exists(weights):
        from ultralytics import YOLO
        YOLO(weights)                                   # ดาวน์โหลดน้ำหนักถ้ายังไม่มี (เหมือน process.py)
    model = AutoBackend(weights, device=dev, fp16=half, fuse=True, verbose=False)
    model.eval()
    half = model.fp16
    H, W, nh, top, r = net_shape(a.imgsz)
    grid = make_grid(dev)
    cls_idx = torch.tensor(list(CLASSES), device=dev)
    tcfg = IterableSimpleNamespace(**YAML.load(check_yaml("bytetrack.yaml")))
    trackers = {c: BYTETracker(tcfg) for c in CAMS}     # แยกตัวติดตามต่อกล้อง (เลข id ใช้ตัวนับร่วมกันเหมือนเดิม)
    wr = {c: writer(os.path.join(out, f"{c}_ai.mp4"), a.enc) for c in CAMS}
    st = Stage()
    q_in, q_out = queue.Queue(maxsize=B * 3), queue.Queue(maxsize=4)
    frames, hist, t0 = [], {}, clip_start(clips[0])[0]
    errs = []

    def tick(k=None, t_=None):
        """จับเวลาย่อยในช่วง GPU เฉพาะเมื่อ --profile (ต้อง synchronize จึงช้าลงเล็กน้อย)"""
        if not a.profile: return 0.0
        torch.cuda.synchronize()
        if k: st.add(k, t_)
        return time.perf_counter()

    @torch.no_grad()
    def infer(tops):
        """tops: รายการภาพครึ่งบน (480x1536x3 BGR uint8) -> (ภาพแกะแล้ว uint8 [2n,540,960,3], กรอบ [2n] ของ (k,6))"""
        n = len(tops)
        a_ = tick()
        g = torch.from_numpy(np.stack(tops + [tops[-1]] * (B - n))).to(dev, non_blocking=True)
        g = g.permute(0, 3, 1, 2).float()
        seg = torch.cat([g[..., :SEG_W], g[..., SEG_W:]], 0)                      # [หน้า x B, หลัง x B]
        und = F.grid_sample(seg, grid.expand(2 * B, -1, -1, -1), mode="bilinear", padding_mode="zeros",
                            align_corners=True)
        vis = und.round().clamp_(0, 255).byte().permute(0, 2, 3, 1).contiguous()
        x = torch.full((2 * B, 3, H, W), 114 / 255, device=dev)
        x[:, :, top:top + nh] = F.interpolate(und, (nh, W), mode="bilinear", align_corners=False).flip(1) / 255
        a_ = tick("gpu:upload+remap+letterbox", a_)
        y = model(x.half() if half else x)
        a_ = tick("gpu:yolo", a_)
        p = (y[0] if isinstance(y, (list, tuple)) else y).float()                  # (2B, 4+nc, anchors) xywh + คะแนนคลาส
        conf, ci = p[:, 4:][:, cls_idx].max(1)                                    # คลาสที่ดีที่สุดเฉพาะคลาสที่สนใจ
        ii, ai = (conf > CONF).nonzero(as_tuple=True)
        xywh, sc, cl = p[ii, :4, ai], conf[ii, ai], cls_idx[ci[ii, ai]]
        box = torch.cat([xywh[:, :2] - xywh[:, 2:] / 2, xywh[:, :2] + xywh[:, 2:] / 2], 1)
        keep = batched_nms(box, sc, ii * 1000 + cl, IOU)                          # NMS ทีเดียวทั้ง batch (แยกภาพ+คลาส)
        box = box[keep]
        box[:, [0, 2]] = (box[:, [0, 2]] / r).clamp_(0, OUT_W)                    # กลับไปพิกัดภาพ 960x540
        box[:, [1, 3]] = ((box[:, [1, 3]] - top) / r).clamp_(0, OUT_H)
        d = torch.cat([box, sc[keep, None], cl[keep, None].float(), ii[keep, None].float()], 1).cpu().numpy()
        res = [d[d[:, 6] == k, :6] for k in range(2 * B)]                         # เรียงตามคะแนนมาก->น้อยอยู่แล้ว
        a_ = tick("gpu:nms", a_)
        vis = vis.cpu().numpy()
        tick("gpu:download", a_)
        return vis, res

    def gpu_stage():
        """เธรด 2: รวม batch แล้วรันบน GPU"""
        try:
            done = False
            while not done:
                items, metas = [], []
                while len(items) < B:
                    it = q_in.get()
                    if it is None: done = True; break
                    if it[0] is None or isinstance(it[0], str): metas.append((len(items), it)); continue
                    items.append(it)
                if items:
                    a_ = time.perf_counter()
                    vis, det = infer([it[0] for it in items])
                    st.add("gpu(remap+yolo+nms)", a_)
                    q_out.put((items, vis, det, metas))
                elif metas:
                    q_out.put(([], None, None, metas))
        except Exception as e:
            errs.append(e)
        q_out.put(None)

    def track(cam, det):
        """เหมือน callback ของ ultralytics: คืน (xyxy, cls, id) ของกรอบที่ตัวติดตามยืนยันแล้ว"""
        tr = trackers[cam]
        tracks = tr.update(Boxes(det, (OUT_H, OUT_W)).numpy())
        if len(tracks) == 0:
            if any(not t.is_activated for t in tr.tracked_stracks): return []
            return [(d[:4], int(d[5]), -1) for d in det]
        return [(t[:4], int(t[6]), int(t[4])) for t in tracks]

    def post_frame(i, n_b, item, vis, det):
        _, t, n, label = item
        objs = []
        for ci, cam in enumerate(CAMS):
            k = ci * B + i
            a_ = time.perf_counter()
            boxes = track(cam, det[k])
            st.add("track", a_); a_ = time.perf_counter()
            img = vis[k]
            for (x1, y1, x2, y2), c, tid in boxes:
                name, hreal = CLASSES[c]
                h = y2 - y1
                if h < 8: continue
                z = FN * hreal / h                     # ระยะตามแนวกล้อง (ม.)
                if y2 > OUT_H - 3:                     # กรอบโดนขอบล่าง → ความสูงถูกตัด ใช้ความกว้างแทน
                    z = min(z, FN * (0.5 if c == 0 else 1.8) / max(x2 - x1, 1))
                hz = hist.setdefault((cam, tid), [])
                hz.append(z); del hz[:-5]
                z = float(np.median(hz))
                x = ((x1 + x2) / 2 - OUT_W / 2) / FN * z   # ซ้าย/ขวาของกล้อง (ม.)
                if cam == "front": wx, wz = x, CAM_Z[cam] + z
                else: wx, wz = -x, CAM_Z[cam] - z          # กล้องหลังมองกลับด้าน
                if z > 60: continue
                objs.append([f"{cam[0]}{tid}", name, round(float(wx), 2), round(float(wz), 2)])
                col = (0, 200, 255) if z > 8 else (0, 140, 255) if z > 4 else (0, 0, 255)
                cv2.rectangle(img, (int(x1), int(y1)), (int(x2), int(y2)), col, 2)
                cv2.putText(img, f"{name} {z:.1f}m", (int(x1), max(18, int(y1) - 6)), 0, 0.6, col, 2)
            cv2.putText(img, f"{cam.upper()}  {label[:2]}:{label[2:4]}  +{n/FPS:.0f}s", (10, 28), 0, 0.8,
                        (255, 255, 255), 2)
            st.add("draw", a_); a_ = time.perf_counter()
            wr[cam].stdin.write(img.data)
            st.add("encode-pipe", a_)
        frames.append({"t": t, "o": objs})

    th = [threading.Thread(target=reader, args=(clips, q_in, st), daemon=True),
          threading.Thread(target=gpu_stage, daemon=True)]
    a_ = time.perf_counter()
    infer([np.zeros((SEG_H, SEG_W * 2, 3), np.uint8)])   # อุ่นเครื่อง (cuDNN เลือกอัลกอริทึม) ก่อนเริ่มจับเวลา
    infer([np.zeros((SEG_H, SEG_W * 2, 3), np.uint8)])
    warm = time.perf_counter() - a_
    st.t.clear()
    for t_ in th: t_.start()
    tloop = time.perf_counter()
    while True:                                          # เธรดหลัก = ช่วงที่ 3: ติดตาม + วาด + ส่งเข้ารหัส
        it = q_out.get()
        if it is None: break
        items, vis, det, metas = it
        for i in range(len(items) + 1):
            for pos, m in metas:
                if pos == i: print(f"{m[1]}: {m[2]} เฟรม · รวม {len(frames)} · {time.perf_counter() - tloop:.0f}s", flush=True)
            if i < len(items): post_frame(i, len(items), items[i], vis, det)
    if errs: raise errs[0]
    loop = time.perf_counter() - tloop
    a_ = time.perf_counter()
    for w in wr.values(): w.stdin.close(); w.wait()
    st.add("encode-flush", a_)
    json.dump({"fps": FPS, "start": t0, "frames": frames}, open(os.path.join(out, "data.json"), "w"))
    nf = max(len(frames), 1)
    print(f"เสร็จ {out} · {len(frames)} เฟรม · {loop:.1f}s ({loop / nf * 1000:.1f} ms/เฟรม, {nf / loop:.1f} fps) · "
          f"รวมโหลดโมเดล+อุ่นเครื่อง({warm:.1f}s) {time.perf_counter() - twall:.1f}s · โมเดล {os.path.basename(weights)} "
          f"{'FP16' if half else 'FP32'} batch {B}x2 imgsz {W}x{H} enc {a.enc}")
    print("   เวลาทำงานต่อช่วง (ms/เฟรม, ช่วงต่าง ๆ วิ่งขนานกัน): " +
          " · ".join(f"{k} {v / nf * 1000:.1f}" for k, v in st.t.items()))


if __name__ == "__main__":
    main()
