"""
วัดผลทุกสตรีม (geom, proxy, และทุก variant ของ generative):
  ความนิ่งข้ามเฟรม : MAD (0-255), SSIM, LPIPS(squeeze) ระหว่างเฟรมติดกัน  (เทียบกับสตรีมต้นทางของมัน)
  ความซื่อตรง      : SSIM/LPIPS เทียบภาพต้นทางเฟรมเดียวกัน + ระดับวัตถุ: วัตถุจริงที่ YOLO เห็นในกล้องเข้า (dets.json, ฉายเข้าภาพ chase)
                     ยังถูก YOLO ตรวจเจอในภาพผลลัพธ์ที่ตำแหน่งเดิมหรือไม่ (recall) และมีวัตถุ "งอก" ที่ไม่มีของจริงรองรับกี่ชิ้น/เฟรม
ใช้:  python evaluate.py <frames_dir>
"""
import glob, json, os, sys
import numpy as np, cv2, torch, torch.nn.functional as F

EW, EH = 512, 320
SUPER = {"car": "veh", "truck": "veh", "bus": "veh", "person": "vru", "bicycle": "vru", "motorcycle": "vru"}
YCLS = {0: "person", 1: "bicycle", 2: "car", 3: "motorcycle", 5: "bus", 7: "truck"}


def ssim(a, b):
    """a,b: (N,1,H,W) 0..1"""
    k = torch.arange(11, dtype=torch.float32, device=a.device) - 5
    g = torch.exp(-k ** 2 / (2 * 1.5 ** 2)); g = (g / g.sum())[None, None]
    blur = lambda x: F.conv2d(F.conv2d(x, g[..., None], padding=(5, 0)), g[:, :, None], padding=(0, 5))
    ma, mb = blur(a), blur(b)
    va, vb, cab = blur(a * a) - ma ** 2, blur(b * b) - mb ** 2, blur(a * b) - ma * mb
    c1, c2 = 0.01 ** 2, 0.03 ** 2
    return (((2 * ma * mb + c1) * (2 * cab + c2)) / ((ma ** 2 + mb ** 2 + c1) * (va + vb + c2))).mean((1, 2, 3))


def load(files):
    ims = [cv2.resize(cv2.imread(f), (EW, EH), interpolation=cv2.INTER_AREA) for f in files]
    return torch.from_numpy(np.stack(ims)).cuda().permute(0, 3, 1, 2).flip(1).float() / 255


def main():
    root = sys.argv[1]
    import lpips
    from ultralytics import YOLO
    lp = lpips.LPIPS(net="squeeze", verbose=False).cuda().eval()
    yolo = YOLO(os.path.join(os.path.dirname(root.rstrip("/\\")), "..", "yolo11m.pt"))
    lpd = lambda a, b: torch.cat([lp(a[i:i + 16] * 2 - 1, b[i:i + 16] * 2 - 1).flatten() for i in range(0, len(a), 16)])
    gray = lambda x: (0.299 * x[:, 0] + 0.587 * x[:, 1] + 0.114 * x[:, 2])[:, None]
    clips = sorted(d for d in os.listdir(root) if os.path.isdir(os.path.join(root, d, "geom")))
    gs = json.load(open(os.path.join(root, "gen_stats.json")))
    streams = ["geom", "proxy"] + [k for k in gs if os.path.isdir(os.path.join(root, clips[0], k))]
    src_of = {k: v["src"] for k, v in gs.items()}
    res = {}
    with torch.no_grad():
        for clip in clips:
            dets = json.load(open(os.path.join(root, clip, "dets.json")))
            cache = {}
            for st in streams:
                files = sorted(glob.glob(os.path.join(root, clip, st, "*.png")) + glob.glob(os.path.join(root, clip, st, "*.jpg")))
                x = load(files); cache[st] = x if st in ("geom", "proxy") else None
                r = dict(n=len(files))
                r["t_mad"] = float((x[1:] - x[:-1]).abs().mean() * 255)
                r["t_ssim"] = float(ssim(gray(x[1:]), gray(x[:-1])).mean())
                r["t_lpips"] = float(lpd(x[1:], x[:-1]).mean())
                if st in src_of:
                    s = cache[src_of[st]]
                    r["f_ssim"] = float(ssim(gray(x), gray(s)).mean()); r["f_lpips"] = float(lpd(x, s).mean())
                # ---- ระดับวัตถุ ----
                tgt = hit = extra = ndet = 0
                allb, size = [], None
                for i in range(0, len(files), 16):
                    ims = [cv2.imread(f) for f in files[i:i + 16]]
                    for j, rr in enumerate(yolo.predict(ims, imgsz=640, conf=0.35, classes=list(YCLS), verbose=False, device=0)):
                        h, w = ims[j].shape[:2]; sx, sy = w / 640, h / 384; size = (w, sx, sy)
                        boxes = [(b.xyxy[0].cpu().numpy(), SUPER[YCLS[int(b.cls)]]) for b in rr.boxes]
                        # ตัดกรอบที่เป็นรถเราเอง (ครอบจุดกลางรถเรา)
                        ex, ey = 320 * sx, 290 * sy
                        allb.append([(b, c) for b, c in boxes if not (b[0] < ex < b[2] and b[1] < ey < b[3] and (b[2] - b[0]) < 0.4 * w)])
                w, sx, sy = size; tol = 0.03 * w
                targets = [[o for o in d if o["conf"] >= 0.5 and 3 < o["z"] < 35 and 10 < o["uv"][0] < 630 and 10 < o["uv"][1] < 374] for d in dets]
                def match(shift):
                    tg = ht = ex_ = 0
                    for k, boxes in enumerate(allb):
                        used = set()
                        for o in targets[(k + shift) % len(targets)]:
                            u, v = o["uv"][0] * sx, o["uv"][1] * sy
                            m = [q for q, (b, c) in enumerate(boxes) if c == SUPER[o["cls"]] and b[0] - tol < u < b[2] + tol and b[1] - tol < v < b[3] + tol]
                            if m: ht += 1; used.update(m)
                            tg += 1
                        ex_ += len(boxes) - len(used)
                    return tg, ht, ex_
                tgt, hit, extra = match(0)
                _, hit_c, _ = match(37)                               # baseline บังเอิญ: จับคู่กับวัตถุของเฟรมอื่น (ห่าง 37 เฟรม ≈ 7 วินาที)
                ndet = sum(len(b) for b in allb)
                r["obj_recall_chance"] = round(hit_c / max(tgt, 1), 4)
                r.update(obj_targets=tgt, obj_recall=round(hit / max(tgt, 1), 4), dets_per_frame=round(ndet / len(files), 3), unsupported_per_frame=round(extra / len(files), 3))
                res.setdefault(st, {})[clip] = r
                print(clip, st, json.dumps(r), flush=True)
            # อ้างอิง: การเปลี่ยนแปลงของภาพกล้องจริง (ตาราง 4 กล้อง)
            files = sorted(glob.glob(os.path.join(root, clip, "input", "*.jpg"))); x = load(files)
            res.setdefault("input", {})[clip] = dict(n=len(files), t_mad=float((x[1:] - x[:-1]).abs().mean() * 255), t_ssim=float(ssim(gray(x[1:]), gray(x[:-1])).mean()), t_lpips=float(lpd(x[1:], x[:-1]).mean()))
    # รวมทุกคลิป (ถ่วงด้วยจำนวนเฟรม/จำนวนเป้า)
    for st, d in res.items():
        n = sum(v["n"] for v in d.values()); a = {}
        for k in ("t_mad", "t_ssim", "t_lpips", "f_ssim", "f_lpips", "dets_per_frame", "unsupported_per_frame"):
            if all(k in v for v in d.values()): a[k] = round(sum(v[k] * v["n"] for v in d.values()) / n, 4)
        if all("obj_targets" in v for v in d.values()):
            tg = sum(v["obj_targets"] for v in d.values()); a["obj_targets"] = tg
            a["obj_recall"] = round(sum(v["obj_recall"] * v["obj_targets"] for v in d.values()) / max(tg, 1), 4)
            a["obj_recall_chance"] = round(sum(v["obj_recall_chance"] * v["obj_targets"] for v in d.values()) / max(tg, 1), 4)
        d["all"] = a
    json.dump(res, open(os.path.join(root, "metrics.json"), "w"), indent=1)
    for st, d in res.items(): print(st, d["all"])


if __name__ == "__main__":
    main()
