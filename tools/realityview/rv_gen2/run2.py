"""
รันวิธีรอบ 2 กับช่วงเฟรมเดียวกับรอบ 1 → PNG ต่อเฟรม + เวลา/VRAM ต่อขั้น + รายการวัตถุที่วาด (objs2.json)
  bowl   : ชามปรับรูปตามสิ่งกีดขวาง — พิกเซลจริงล้วน
  asset  : โลกจำลองสะอาด — พื้นจริงในเขตว่าง + โมเดลรถจากตัวติดตาม
  hybrid : ฉากนิ่งเป็นพิกเซลจริงบนชาม (ลบพิกเซลของรถ/คนที่ตรวจเจอออก) + โมเดลรถจากตัวติดตาม
ใช้:  python run2.py <out_dir> clip.mp4:start:count [...] [--yolo yolo11m.pt] [--tag suffix]
"""
import json, os, sys, time
import numpy as np, cv2, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rv2
from rv2 import geom, rv_geom

CLS = {0: "person", 1: "bicycle", 2: "car", 3: "motorcycle", 5: "bus", 7: "truck"}
YW, YH = 640, 380
MESH = {}


def mesh(cls, col):
    kind = cls if cls in ("truck", "bus", "person", "motorcycle", "bicycle") else "car"
    key = (cls, tuple(int(c) // 8 for c in col))
    if key not in MESH:
        w, l, h = rv2.DIMS[cls]; MESH[key] = rv2.pack(rv2.car_mesh(w, l, h, col, kind))
    return MESH[key]


def detect(yolo, v, dirs_np, invg_np, pos_np):
    vb = (v.clamp(0, 1).permute(0, 2, 3, 1).flip(-1) * 255).byte().cpu().numpy()
    ims = [cv2.resize(x, (YW, YH), interpolation=cv2.INTER_LINEAR) for x in vb]
    res = yolo.predict(ims, imgsz=YW, conf=0.35, classes=list(CLS), verbose=False, device=0)
    objs, boxes = [], []
    for ci, r in enumerate(res):
        for b in r.boxes:
            x1, y1, x2, y2 = b.xyxy[0].cpu().numpy() * np.array([rv_geom.VW / YW, rv_geom.VH / YH] * 2)
            cls = CLS[int(b.cls)]; cx = int(np.clip((x1 + x2) / 2, 0, rv_geom.VW - 1)); cy = int(np.clip(y2, 0, rv_geom.VH - 1))
            if invg_np[ci, cy, cx] <= 1e-4: continue
            P = pos_np[ci] + dirs_np[ci, cy, cx] / invg_np[ci, cy, cx]
            if np.hypot(P[0], P[1]) > 30: continue
            w, l, h = rv2.DIMS[cls]
            wide = (x2 - x1) / max(y2 - y1, 1) > 1.9                                        # เห็นด้านข้างของรถ
            cross = float(wide != (ci >= 2)) if cls in ("car", "truck", "bus") else 0.0     # รถหันตั้งฉากกับรถเรา
            dx, dy = (l / 2, w / 2) if cross else (w / 2, l / 2)
            x, y = P[0], P[1]
            if ci == 0: y += dy
            elif ci == 1: y -= dy
            elif ci == 2: x -= dx
            else: x += dx
            patch = vb[ci][int(y1 + 0.25 * (y2 - y1)):int(y1 + 0.8 * (y2 - y1)) + 1, int(x1 + 0.2 * (x2 - x1)):int(x1 + 0.8 * (x2 - x1)) + 1].reshape(-1, 3)
            col = [int(c) for c in np.clip(np.median(patch, 0) * 1.5 + 25, 0, 255)] if len(patch) else [190, 190, 190]
            objs.append(dict(cls=cls, conf=float(b.conf), x=float(x), y=float(y), col=col, cross=cross, cam=ci))
            boxes.append((ci, x1, y1, x2, y2))
    objs.sort(key=lambda o: -o["conf"]); keep = []
    for o in objs:
        if all(np.hypot(o["x"] - k["x"], o["y"] - k["y"]) > 1.8 for k in keep): keep.append(o)
    return keep, boxes


def scene(tracks):
    """tracks → รายการสำหรับ draw_meshes + ข้อมูลสำหรับวัดผล (กรอบของโมเดลในภาพ chase)"""
    items, info = [], []
    for t in tracks:
        w, l, h = rv2.DIMS[t["cls"]]
        hd = np.pi / 2 if t["cross"] > 0.5 else 0.0
        hw, hl = (l / 2, w / 2) if hd else (w / 2, l / 2)
        x, y = t["x"], t["y"]
        if abs(x) < geom.CAR_W / 2 + hw and abs(y) < geom.CAR_L / 2 + hl:                   # ทับรถเรา = ตำแหน่งคลาดแน่นอน → ดันออกไปชิดขอบ
            px, py = geom.CAR_W / 2 + hw + 0.15 - abs(x), geom.CAR_L / 2 + hl + 0.15 - abs(y)
            if px < py: x += np.sign(x or 1) * px
            else: y += np.sign(y or 1) * py
        col = np.array((40, 165, 250.0)) if t["cls"] in rv2.Tracker.VRU else np.clip(0.55 * t["col"] + 0.45 * np.array((200, 200, 200.0)), 60, 235)
        items.append((mesh(t["cls"], col), (x, y), hd, (w, l)))
        c = np.cos(hd); s = np.sin(hd)
        cor = np.array([(sx * w / 2, sy * l / 2, z) for sx in (-1, 1) for sy in (-1, 1) for z in (0, h)]) @ np.array([[c, s, 0], [-s, c, 0], [0, 0, 1.0]]) + [x, y, 0]
        u, v, z = rv_geom.chase_project(cor)
        if z.min() < 0.5: continue
        info.append(dict(id=t["id"], cls=t["cls"], X=round(x, 2), Y=round(y, 2), box=[round(float(a), 1) for a in (u.min(), v.min(), u.max(), v.max())], coast=int(not t["hit_now"])))
    return items, info


def main():
    out = sys.argv[1]; args = sys.argv[2:]
    opt = lambda k, d: args[args.index(k) + 1] if k in args else d
    specs = [a for a in args if a.count(":") >= 2 and a.rsplit(":", 2)[1].isdigit()]
    tag = opt("--tag", "")
    from ultralytics import YOLO
    torch.backends.cudnn.benchmark = True
    S = rv2.Stage2("cuda")
    yolo = YOLO(opt("--yolo", "yolo11m.pt"))
    G = S.G
    dirs_np, invg_np, pos_np = G.dirs.cpu().numpy(), G.invg.cpu().numpy(), G.pos.cpu().numpy()
    ego = [(rv2.EGO_MESH, (0.0, 0.0), 0.0, (geom.CAR_W, geom.CAR_L))]
    to_bgr = lambda im: np.ascontiguousarray((im.permute(1, 2, 0).flip(-1) * 255).round().byte().cpu().numpy())
    names = ["bowl" + tag, "asset" + tag, "hybrid" + tag]
    stats = {}
    for spec in specs:
        path, start, count = spec.rsplit(":", 2); start, count = int(start), int(count)
        name = os.path.basename(path).split("_")[-1].split(".")[0]
        od = os.path.join(out, name)
        for sub in names: os.makedirs(os.path.join(od, sub), exist_ok=True)
        cap = cv2.VideoCapture(path); cap.set(cv2.CAP_PROP_POS_FRAMES, start)
        keys = ("decode", "views", "seg", "yolo", "track", "profile", "bowl_render", "bowl_draw", "asset_render", "asset_draw", "omask", "hybrid_render", "hybrid_draw")
        T = {k: [] for k in keys}
        S.reset(); trk = rv2.Tracker(); infos = []; profs = []
        torch.cuda.reset_peak_memory_stats()
        for i in range(count + 3):                                                          # 3 เฟรมสุดท้าย = เฟรมเกิน ใช้จับเวลาแทน 3 เฟรมแรก (อุ่นเครื่อง)
            ts = [time.perf_counter()]
            def tick(): torch.cuda.synchronize(); ts.append(time.perf_counter())
            ok, g = cap.read()
            if not ok: break
            tick()
            cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).to("cuda")
            v, raw = G.views(cells); tick()
            ground, veh = S.segment(v); tick()
            dets, boxes = detect(yolo, v, dirs_np, invg_np, pos_np); tick()
            tracks = trk.update(dets); items, info = scene(tracks); tick()
            light, bowl = S.profile(ground, "a"); tick()
            bb = to_bgr(S.render_bowl(raw, bowl)); tick()
            bb = rv2.draw_meshes(bb, ego); tick()
            ab = to_bgr(S.render_asset_base(raw, light)); tick()
            ab = S.wall_ribbon(ab, light); ab = rv2.draw_meshes(ab, items + ego); tick()
            om = S.object_mask(veh, ground, boxes); _, bowl_h = S.profile(ground, "h", ignore=om); tick()
            hb = to_bgr(S.render_bowl(raw, bowl_h, om)); tick()
            bh_np = bowl_h.cpu().numpy(); hb = rv2.draw_meshes(hb, rv2.to_bowl(items, bh_np) + ego); tick()
            if i >= 3:
                for k, a, b in zip(keys, ts[:-1], ts[1:]): T[k].append((b - a) * 1000)
            if i < count:
                for nm, im in zip(names, (bb, ab, hb)): cv2.imwrite(os.path.join(od, nm, f"{i:04d}.png"), im)
                infos.append(info); profs.append(dict(bowl=[round(float(x), 2) for x in bowl.cpu().numpy()], hybrid=[round(float(x), 2) for x in bh_np]))
        json.dump(infos, open(os.path.join(od, f"objs2{tag}.json"), "w"))
        json.dump(profs, open(os.path.join(od, f"prof{tag}.json"), "w"))
        ms = {k: round(float(np.mean(x)), 2) for k, x in T.items() if x}
        common = ms["decode"] + ms["views"] + ms["seg"]
        stats[name] = {"frames": len(infos), "ms": ms, "ms_p95": {k: round(float(np.percentile(x, 95)), 2) for k, x in T.items() if x},
                       "total_ms": {names[0]: round(common + ms["profile"] + ms["bowl_render"] + ms["bowl_draw"], 1),
                                    names[1]: round(common + ms["yolo"] + ms["track"] + ms["profile"] + ms["asset_render"] + ms["asset_draw"], 1),
                                    names[2]: round(common + ms["yolo"] + ms["track"] + ms["omask"] + ms["hybrid_render"] + ms["hybrid_draw"], 1)},
                       "vram_peak_mb": round(torch.cuda.max_memory_allocated() / 2 ** 20), "vram_reserved_mb": round(torch.cuda.max_memory_reserved() / 2 ** 20),
                       "objs_per_frame": round(float(np.mean([len(x) for x in infos])), 2)}
        print(name, json.dumps(stats[name]), flush=True)
    json.dump(stats, open(os.path.join(out, f"run2_stats{tag}.json"), "w"), indent=1)


if __name__ == "__main__":
    main()
