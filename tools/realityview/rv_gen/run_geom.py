"""
รันขั้นเรขาคณิตกับช่วงเฟรมที่เลือก → ภาพ chase view (PNG), ภาพกล้องเข้า (JPG), วัตถุจาก YOLO (ตำแหน่ง 3 มิติ + จุดในภาพ chase), เวลา/VRAM ต่อขั้น
ใช้:  python run_geom.py <out_dir> clip.mp4:start:count [clip.mp4:start:count ...] [--no-yolo]
"""
import json, os, sys, time
import numpy as np, cv2, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import geom, rv_geom

CLS = {0: ("person", 1.7), 1: ("bicycle", 1.5), 2: ("car", 1.5), 3: ("motorcycle", 1.5), 5: ("bus", 3.0), 7: ("truck", 2.6)}
YW, YH = 640, 380


def main():
    out = sys.argv[1]; specs = [a for a in sys.argv[2:] if not a.startswith("--")]
    use_yolo = "--no-yolo" not in sys.argv
    dev = "cuda"
    torch.backends.cudnn.benchmark = True
    G = rv_geom.GeomStage(dev)
    yolo = None
    if use_yolo:
        from ultralytics import YOLO
        yolo = YOLO(os.path.join(os.path.dirname(out.rstrip("/\\")), "yolo11m.pt") if os.path.exists(os.path.join(os.path.dirname(out.rstrip("/\\")), "yolo11m.pt")) else "yolo11m.pt")
    stats = {}
    dirs_np, invg_np = G.dirs.cpu().numpy(), G.invg.cpu().numpy()
    pos_np = G.pos.cpu().numpy()
    for spec in specs:
        path, start, count = spec.rsplit(":", 2); start, count = int(start), int(count)
        name = os.path.basename(path).split("_")[-1].split(".")[0]
        od = os.path.join(out, name)
        for sub in ("geom", "input", "proxy"): os.makedirs(os.path.join(od, sub), exist_ok=True)
        cap = cv2.VideoCapture(path); cap.set(cv2.CAP_PROP_POS_FRAMES, start)
        T = {k: [] for k in ("decode", "views", "depth", "classify", "render", "download", "yolo")}
        dets = []
        torch.cuda.reset_peak_memory_stats()
        for i in range(count + 3):                                    # 3 เฟรมแรก = อุ่นเครื่อง (ไม่นับเวลา แต่ยังบันทึกผล)
            t0 = time.perf_counter()
            ok, g = cap.read()
            if not ok: break
            t1 = time.perf_counter()
            cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).to(dev)
            v, raw = G.views(cells); torch.cuda.synchronize(); t2 = time.perf_counter()
            d = G.infer_depth(v); torch.cuda.synchronize(); t3 = time.perf_counter()
            gr, ob, far, t, q = G.classify(d); torch.cuda.synchronize(); t4 = time.perf_counter()
            img, depth, hit, base = G.render(v, gr, ob, far, t, raw=raw); torch.cuda.synchronize(); t5 = time.perf_counter()
            bgr = (img.permute(1, 2, 0).flip(-1) * 255).round().byte().cpu().numpy(); t6 = time.perf_counter()
            objs = []
            if yolo is not None:
                vb = (v.clamp(0, 1).permute(0, 2, 3, 1).flip(-1) * 255).byte().cpu().numpy()
                ims = [cv2.resize(x, (YW, YH), interpolation=cv2.INTER_LINEAR) for x in vb]
                res = yolo.predict(ims, imgsz=YW, conf=0.35, classes=list(CLS), verbose=False, device=0)
                for ci, r in enumerate(res):
                    for b in r.boxes:
                        x1, y1, x2, y2 = b.xyxy[0].cpu().numpy() * np.array([rv_geom.VW / YW, rv_geom.VH / YH] * 2)
                        c = int(b.cls); cx = int(np.clip((x1 + x2) / 2, 0, rv_geom.VW - 1)); cy = int(np.clip(y2, 0, rv_geom.VH - 1))
                        if invg_np[ci, cy, cx] <= 1e-4: continue                         # ฐานกรอบอยู่เหนือขอบฟ้า → ประเมินระยะไม่ได้
                        P = pos_np[ci] + dirs_np[ci, cy, cx] / invg_np[ci, cy, cx]       # จุดสัมผัสพื้นของฐานกรอบ
                        if np.hypot(P[0], P[1]) > 30: continue
                        h = CLS[c][1]
                        u, vv, z = rv_geom.chase_project(np.array([P, P + [0, 0, h / 2], P + [0, 0, h]]))
                        patch = vb[ci][int(y1 + 0.25 * (y2 - y1)):int(y1 + 0.8 * (y2 - y1)) + 1, int(x1 + 0.2 * (x2 - x1)):int(x1 + 0.8 * (x2 - x1)) + 1].reshape(-1, 3)
                        col = [int(x) for x in np.clip(np.median(patch, 0) * 1.5 + 25, 0, 255)] if len(patch) else [190, 190, 190]
                        objs.append(dict(col=col, cam=geom.ORDER[ci], cls=CLS[c][0], conf=round(float(b.conf), 3), X=round(float(P[0]), 2), Y=round(float(P[1]), 2),
                                         uv=[round(float(u[1]), 1), round(float(vv[1]), 1)], vtop=round(float(vv[2]), 1), vbot=round(float(vv[0]), 1), z=round(float(z[1]), 2)))
                # ตัดซ้ำระหว่างกล้อง (ห่างกัน < 1.5 ม.) เก็บ conf สูงสุด
                objs.sort(key=lambda o: -o["conf"]); keep = []
                for o in objs:
                    if all(np.hypot(o["X"] - k["X"], o["Y"] - k["Y"]) > 1.5 for k in keep): keep.append(o)
                objs = keep
            t7 = time.perf_counter()
            if i >= 3:
                for k, a, b_ in (("decode", t0, t1), ("views", t1, t2), ("depth", t2, t3), ("classify", t3, t4), ("render", t4, t5), ("download", t5, t6), ("yolo", t6, t7)):
                    T[k].append((b_ - a) * 1000)
            if i < count:
                cv2.imwrite(os.path.join(od, "geom", f"{i:04d}.png"), bgr)
                if yolo is not None:
                    tp = time.perf_counter()
                    bb = (base.permute(1, 2, 0).flip(-1) * 255).round().byte().cpu().numpy()
                    px = rv_geom.draw_proxy(bb, objs, G.spr_np, G.spr_a_np)
                    if i >= 3: T.setdefault("proxy_draw", []).append((time.perf_counter() - tp) * 1000)
                    cv2.imwrite(os.path.join(od, "proxy", f"{i:04d}.png"), px)
                cv2.imwrite(os.path.join(od, "input", f"{i:04d}.jpg"), cv2.resize(g, (768, 480), interpolation=cv2.INTER_AREA), [cv2.IMWRITE_JPEG_QUALITY, 88])
                dets.append(objs)
        json.dump(dets, open(os.path.join(od, "dets.json"), "w"))
        stats[name] = {"frames": len(dets), "ms": {k: round(float(np.mean(v_)), 2) for k, v_ in T.items() if v_},
                       "ms_p95": {k: round(float(np.percentile(v_, 95)), 2) for k, v_ in T.items() if v_},
                       "vram_peak_mb": round(torch.cuda.max_memory_allocated() / 2 ** 20), "objs_per_frame": round(float(np.mean([len(d_) for d_ in dets])), 2)}
        print(name, json.dumps(stats[name]), flush=True)
    json.dump(stats, open(os.path.join(out, "geom_stats.json"), "w"), indent=1)


if __name__ == "__main__":
    main()
