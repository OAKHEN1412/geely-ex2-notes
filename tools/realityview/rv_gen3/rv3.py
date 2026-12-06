"""
รอบ 3 — ฉากสังเคราะห์แบบจอ Tesla: ไม่ใช้ภาพกล้องที่ยืดเป็นพื้นผิวอีกต่อไป
  พื้น = ระนาบเรียบ, เขตขับได้จาก segmentation (ขอบเขตเป็นขอบทาง/สิ่งกีดขวางแบบเส้นสะอาด), เส้นจราจร/เส้นช่องจอดสกัดจาก BEV
  รถ/คน/มอเตอร์ไซค์ = โมเดล 3 มิติ วางจาก YOLO + ตัวติดตาม Kalman (ยืนยันหลายเฟรม, จางเข้า/ออก, ทิศจากสัดส่วนกรอบ + ความเร็วสัมพัทธ์)
  ตัวเลือก: ผสมพื้นผิวจากกล้องจริงเฉพาะบริเวณใกล้รถที่เชื่อถือได้ (tex)
ใช้ของรอบ 1/2 แบบ import อย่างเดียว; คาลิเบรตใหม่ใส่ในหน่วยความจำ (apply_calib) ไม่แก้ไฟล์เดิม
"""
import json, os, sys
import numpy as np, cv2, torch, torch.nn.functional as F
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "rv_gen2")); sys.path.insert(0, os.path.join(HERE, "..", "rv_gen"))
import rv2
from rv2 import geom, rv_geom, NB, R_MAX, OW, OH
from rv_geom import chase_project, VW, VH

VRU = ("person", "bicycle", "motorcycle")
BLOB = ((400, 207), (30, 42))                # คราบ/แสงฟุ้งคงที่กลางเลนส์กล้องหน้า (ต้นเหตุแถบสีน้ำตาลหน้ารถ) — ตัดออกจากทุกขั้น
BEV_RES, BEV_X, BEV_Y0, BEV_Y1 = 0.05, 8.0, -8.0, 14.0
COL = dict(bg=(0.105, 0.115, 0.135), road=(0.265, 0.275, 0.295), edge=(0.62, 0.70, 0.80), band=(0.36, 0.40, 0.46), line=(0.93, 0.93, 0.90), sky0=(0.16, 0.18, 0.22), sky1=(0.06, 0.07, 0.10))
CAR_COL, VRU_COL, EGO_COL = (208, 204, 200), (40, 165, 250), (255, 250, 244)


def apply_calib(path):
    """ใส่ผลคาลิเบรตเอง (calib3.json) ลงในโมดูล geom ในหน่วยความจำ — ต้องเรียกก่อนสร้าง Stage"""
    c = json.load(open(path))
    geom.F_FISH = float(c["lens"]["F_FISH"]["after"]); geom.K1 = float(c["lens"]["K1"]["after"])
    for cam, v in c["cams"].items():
        k = geom.CAMS[cam]; k["yaw"], k["pitch"], k["roll"] = v["yaw_deg"]["after"], v["pitch_deg"]["after"], v["roll_deg"]["after"]
        k["pos"] = [k["pos"][0], k["pos"][1], v["height_m"]["after"]]


# ------------------------------------------------------------------ ตัวติดตาม Kalman (ความเร็วคงที่ ในพิกัดรอบรถ)
class KTracker:
    N_CONF, MAX_COAST = 3, 3

    def __init__(self):
        self.tr, self.nid = [], 0
        self.Fm = np.array([[1, 0, 1, 0], [0, 1, 0, 1], [0, 0, 1, 0], [0, 0, 0, 1.0]]); self.H = np.eye(2, 4)
        q = 0.35; self.Q = np.diag([q * q / 4, q * q / 4, q * q, q * q])

    def update(self, dets):
        for t in self.tr:
            t["s"] = self.Fm @ t["s"]; t["P"] = self.Fm @ t["P"] @ self.Fm.T + self.Q; t["hit_now"] = False
        cand = []
        for ti, t in enumerate(self.tr):
            for di, d in enumerate(dets):
                if (d["cls"] in VRU) != (t["cls"] in VRU): continue
                dist = np.hypot(d["x"] - t["s"][0], d["y"] - t["s"][1]); rng = np.hypot(t["s"][0], t["s"][1])
                if dist < 1.6 + 0.14 * rng: cand.append((dist - (2.0 if t["conf"] else 0.0), ti, di))   # แทร็กที่ยืนยันแล้วได้สิทธิ์ก่อน
        ut, ud = set(), set()
        for _, ti, di in sorted(cand):
            if ti in ut or di in ud: continue
            ut.add(ti); ud.add(di); t, d = self.tr[ti], dets[di]
            r = (0.45 + 0.06 * np.hypot(d["x"], d["y"])) ** 2; Rm = np.eye(2) * r
            y = np.array([d["x"], d["y"]]) - self.H @ t["s"]; Sm = self.H @ t["P"] @ self.H.T + Rm; K = t["P"] @ self.H.T @ np.linalg.inv(Sm)
            t["s"] = t["s"] + K @ y; t["P"] = (np.eye(4) - K @ self.H) @ t["P"]
            t["hits"] += 1; t["miss"] = 0; t["hit_now"] = True; t["age"] += 1
            t["votes"][d["cls"]] = t["votes"].get(d["cls"], 0) + d["conf"]; t["cls"] = max(t["votes"], key=t["votes"].get) if t["cls"] not in VRU else t["cls"]
            t["cross"] = 0.75 * t["cross"] + 0.25 * d["cross"]
            if t["cross"] > 0.7: t["is_cross"] = True
            elif t["cross"] < 0.3: t["is_cross"] = False
        for ti, t in enumerate(self.tr):
            if ti not in ut: t["miss"] += 1; t["age"] += 1; t["s"][2:] *= 0.7
        for di, d in enumerate(dets):
            if di in ud or d["conf"] < 0.45: continue
            self.nid += 1
            self.tr.append(dict(id=self.nid, cls=d["cls"], votes={d["cls"]: d["conf"]}, s=np.array([d["x"], d["y"], 0, 0.0]), P=np.diag([1.0, 1.0, 4.0, 4.0]), hits=1, miss=0, age=1,
                                conf=False, alpha=0.0, cross=float(d["cross"]), is_cross=d["cross"] > 0.5, hit_now=True, hd=None))
        out = []
        for t in self.tr:
            if not t["conf"] and t["hits"] >= self.N_CONF: t["conf"] = True
            t["dead"] = (not t["conf"] and (t["miss"] >= 1 and t["age"] > t["hits"] + 1)) or t["miss"] > self.MAX_COAST or np.hypot(t["s"][0], t["s"][1]) > 32
            t["alpha"] = float(np.clip(t["alpha"] + (0.34 if t["hit_now"] else -0.34), 0, 1)) if t["conf"] else 0.0
            # ทิศ: ตั้งฉาก (จากสัดส่วนกรอบ หรือความเร็วขวาง), สวนทาง (ความเร็วสัมพัทธ์ถอยหลังเร็ว), ไม่งั้นขนานกับรถเรา
            vx, vy = t["s"][2], t["s"][3]
            if t["cls"] in VRU: hd = 0.0
            elif abs(vx) > 0.9 and abs(vx) > 2 * abs(vy): hd = np.pi / 2 * np.sign(vx)
            elif t["is_cross"]: hd = np.pi / 2
            elif vy < -1.6 and t["hits"] >= 4: hd = np.pi
            else: hd = 0.0
            t["hd"] = hd if t["hd"] is None or t["hits"] % 3 == 0 or abs(hd - t["hd"]) < 1e-3 else t["hd"]      # เปลี่ยนทิศได้ทุก 3 เฟรม กันสั่น
            if t["conf"] and t["alpha"] > 0.01 and not t["dead"]: out.append(t)
        self.tr = [t for t in self.tr if not t["dead"]]
        return out


def detections(yolo, v, veh, G, cls_map, imgsz=640, conf=0.35, dbg=None, ground=None, agnostic=False, iou=0.7):
    """YOLO บนภาพเสมือน 4 กล้อง → รายการวัตถุในพิกัดรอบรถ (กรองด้วย segmentation: ต้องมีพิกเซลประเภทยานพาหนะ/คนในกรอบ)"""
    YW, YH = 640, 380
    vb = (v.clamp(0, 1).permute(0, 2, 3, 1).flip(-1) * 255).byte().cpu().numpy()
    res = yolo.predict([cv2.resize(x, (YW, YH), interpolation=cv2.INTER_LINEAR) for x in vb], imgsz=imgsz, conf=conf, classes=list(cls_map), verbose=False, device=0, agnostic_nms=agnostic, iou=iou)   # agnostic=True: NMS ข้ามคลาส (กันกรอบซ้ำ car+truck บนรถคันเดียว); ค่าเริ่มต้น = พฤติกรรมเดิมของ ultralytics
    vehn = veh.cpu().numpy(); dirs, invg, pos = G._np
    gndn = ground.cpu().numpy() if ground is not None else None
    objs = []
    for ci, r in enumerate(res):
        for b in r.boxes:
            x1, y1, x2, y2 = b.xyxy[0].cpu().numpy() * np.array([VW / YW, VH / YH] * 2)
            cls = cls_map[int(b.cls)]; cx = int(np.clip((x1 + x2) / 2, 0, VW - 1)); cy = int(np.clip(y2, 0, VH - 1))
            trunc = False
            while invg[ci, cy, cx] <= 1e-4 and cy > max(int(y1), 0) + 2: cy -= 1; trunc = True   # ฐานกรอบถูกตัวรถเรา/ขอบภาพบัง → ใช้แถวล่างสุดที่มองเห็นพื้นได้
            if invg[ci, cy, cx] <= 1e-4:
                if dbg is not None: dbg.append("no_ground_ray")
                continue
            sub = vehn[ci, int(y1):int(y2) + 1, int(x1):int(x2) + 1]
            segf = float(sub.mean()) if sub.size else 0.0
            gs = gndn[ci, int(y1):int(y2) + 1, int(x1):int(x2) + 1] if gndn is not None else np.zeros(0)
            gndf = float(gs.mean()) if gs.size else 0.0
            P = pos[ci] + dirs[ci, cy, cx] / invg[ci, cy, cx]
            rng = float(np.hypot(P[0] - pos[ci][0], P[1] - pos[ci][1]))
            if rng > 28:
                if dbg is not None: dbg.append('far')
                continue
            w, l, h = rv2.DIMS[cls]
            wide = (x2 - x1) / max(y2 - y1, 1) > 1.9
            n = (P[:2] - pos[ci][:2]) / max(rng, 1e-6)                                      # ทิศมองจากกล้อง (แนวราบ)
            cross = 0.0
            if cls not in VRU: cross = float(wide != (abs(n[0]) > abs(n[1])))                # เห็นด้านข้างขณะมองตามแนวยาวรถ = รถหันขวาง
            ax = (1.0, 0.0) if cross else (0.0, 1.0)                                        # แกนยาวของรถคันนั้น
            half = abs(n[0] * ax[0] + n[1] * ax[1]) * l / 2 + abs(n[0] * ax[1] - n[1] * ax[0]) * w / 2
            c = P[:2] + n * half
            hw, hl = (l / 2, w / 2) if cross else (w / 2, l / 2)
            px, py = geom.CAR_W / 2 + hw + 0.25 - abs(c[0]), geom.CAR_L / 2 + hl + 0.25 - abs(c[1])
            if px > 0 and py > 0:                                                           # โมเดลจะทับรถเรา (ของจริงอยู่ชิดมาก/ระยะคลาด) → ดันออกด้านที่ใกล้กว่า ไม่ทิ้ง
                if dbg is not None: dbg.append("pushed_out")
                if px < py: c[0] += np.sign(c[0] if c[0] else n[0]) * px
                else: c[1] += np.sign(c[1] if c[1] else n[1]) * py
            objs.append(dict(cls=cls, conf=float(b.conf), x=float(c[0]), y=float(c[1]), cx=float(P[0]), cy=float(P[1]), cross=cross, cam=ci, segf=round(segf, 2), gndf=round(gndf, 2), trunc=trunc, area=round(float((x2 - x1) * (y2 - y1) / (VW * VH)), 3),
                             box=[float(x1), float(y1), float(x2), float(y2)]))
    objs.sort(key=lambda o: -o["conf"]); keep = []
    for o in objs:
        if all(np.hypot(o["x"] - k["x"], o["y"] - k["y"]) > 2.0 for k in keep): keep.append(o)
    return keep


class Stage3:
    def __init__(self, dev="cuda", calib=None):
        if calib: apply_calib(calib)
        self.S = S = rv2.Stage2(dev); self.G = G = S.G; self.dev = dev
        G._np = (G.dirs.cpu().numpy(), G.invg.cpu().numpy(), G.pos.cpu().numpy())
        # ตัดคราบกลางเลนส์กล้องหน้าออกจากหน้ากากใช้งาน
        yy, xx = np.mgrid[0:geom.SEG_H, 0:geom.SEG_W]
        blob = ((xx - BLOB[0][0]) / BLOB[1][0]) ** 2 + ((yy - BLOB[0][1]) / BLOB[1][1]) ** 2 < 1
        S.rawvalid[0, 0][torch.from_numpy(blob).to(dev)] = 0
        t = lambda a, dt=torch.float32: torch.from_numpy(np.ascontiguousarray(a)).to(dev, dt)
        xs = np.arange(-BEV_X, BEV_X, BEV_RES) + BEV_RES / 2; ys = np.arange(BEV_Y1, BEV_Y0, -BEV_RES) - BEV_RES / 2
        X, Y = np.meshgrid(xs, ys)
        self.Pb = t(np.stack([X, Y, 0 * X], -1)); self.rb = t(np.hypot(X, Y)); self.ab = t(np.arctan2(X, Y))
        Gp = S.Gp.cpu().numpy()
        self.g2b = t(np.stack([Gp[..., 0] / BEV_X, -(Gp[..., 1] - (BEV_Y0 + BEV_Y1) / 2) / ((BEV_Y1 - BEV_Y0) / 2)], -1))[None]
        c = lambda k: torch.tensor(COL[k], device=dev).view(3, 1, 1)
        ray = S.ray.cpu().numpy(); hz = np.clip((ray[..., 2] + 0.01) / 0.28, 0, 1)
        self.sky = c("sky0") * t(1 - hz) + c("sky1") * t(hz)
        self.fog = t(np.clip((np.hypot(Gp[..., 0], Gp[..., 1] - 2) - 12) / 26, 0, 1))[None] * S.down[None]
        self.c = {k: c(k) for k in COL}
        gk = np.arange(-12, 13); g = np.exp(-gk ** 2 / (2 * 4.0 ** 2)); self.gk = t(g / g.sum())[None, None]
        self.reset()

    def reset(self): self.S.reset(); self.prof = None; self.lines = None

    @torch.no_grad()
    def freespace(self, ground):
        light, _ = self.S.profile(ground, "a")
        sm = F.conv1d(torch.cat([light[-12:], light, light[:12]])[None, None], self.gk)[0, 0]
        sm = torch.minimum(sm, light + 0.4)
        self.prof = sm if self.prof is None else 0.55 * self.prof + 0.45 * sm
        return self.prof

    @torch.no_grad()
    def lane_lines(self, raw, prof):
        """เส้นสว่างแคบบนพื้นใน BEV (เส้นจราจร/เส้นช่องจอด): top-hat + เกณฑ์ตามสัญญาณรบกวน, เฉพาะในเขตขับได้, เกลี่ยตามเวลา"""
        acc, w = self.S.sample(raw, self.Pb)
        gray = (acc / w.clamp(min=1e-6)).mean(1, keepdim=True) ** 0.5
        ok = (w > 0.05) & (self.rb < self.S._R(prof, self.ab) - 0.5)[None, None] & (self.rb < 11)[None, None]
        okf = ok.float()
        bg = F.avg_pool2d(gray * okf, 25, 1, 12) / F.avg_pool2d(okf, 25, 1, 12).clamp(min=1e-3)
        th = (gray - bg) * okf
        sd = (F.avg_pool2d(th * th, 61, 1, 30) / F.avg_pool2d(okf, 61, 1, 30).clamp(min=1e-3)).sqrt()
        m = ((th > 0.045) & (th > 2.2 * sd)).float()
        m = F.avg_pool2d(m, 5, 1, 2)
        m = ((m > 0.3) & (m < 0.95)).float() * okf                                           # แคบ: ไม่ใช่ปื้นสว่างกว้าง
        # คัดรูปร่าง: เก็บเฉพาะชิ้นที่ยาว ≥ 0.7 ม. และแคบ ≤ 0.45 ม. (เส้นทาสี) — จุดสะท้อนแสง/ปื้นถูกทิ้ง
        mb = (m[0, 0] > 0.5).byte().cpu().numpy(); keep = np.zeros_like(mb)
        cs, _ = cv2.findContours(mb, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        good = [c for c in cs if len(c) >= 5 and max(cv2.minAreaRect(c)[1]) >= 0.7 / BEV_RES and min(cv2.minAreaRect(c)[1]) <= 0.45 / BEV_RES]
        if good: cv2.drawContours(keep, good, -1, 1, -1)
        m = F.avg_pool2d(torch.from_numpy(keep).to(self.dev).float()[None, None], 3, 1, 1)
        self.lines = m if self.lines is None else 0.6 * self.lines + 0.4 * m
        return self.lines

    @torch.no_grad()
    def render(self, raw, prof, lines=True, tex=0.0):
        S = self.S
        Rg = S._R(prof, S.ag); obst = Rg < R_MAX - 1.2
        free = (S.down & (S.rg <= Rg)).float()[None]
        free = F.avg_pool2d(free[None], 3, 1, 1)[0]
        band = (S.down & (S.rg > Rg) & (S.rg < Rg + 0.45 + 0.03 * S.rg) & obst).float()[None]
        edge = (F.max_pool2d(free[None], 5, 1, 2)[0] - free).clamp(0, 1) * obst[None].float()
        out = self.c["bg"] * (1 - free) + self.c["road"] * free
        if tex > 0:
            acc, w = S.sample(raw, S.Gp, (S.down & (S.rg <= Rg) & ~S.under).float())
            tx = (acc / w.clamp(min=1e-6))[0] ** 0.7
            a = tex * free * (w[0] > 0.05) * ((8.0 - S.rg) / 3.0).clamp(0, 1)[None]
            out = out * (1 - a) + tx * a
        if lines and self.lines is not None:
            ln = F.grid_sample(self.lines, self.g2b, mode="bilinear", padding_mode="zeros", align_corners=False)[0] * free
            out = out * (1 - 0.85 * ln.clamp(0, 1)) + self.c["line"] * 0.85 * ln.clamp(0, 1)
        out = out * (1 - band) + self.c["band"] * band
        out = out * (1 - edge) + self.c["edge"] * edge
        out = out * (1 - self.fog) + self.c["sky0"] * self.fog
        dn = S.down[None].float()
        return (out * dn + self.sky * (1 - dn)).clamp(0, 1)


MESH = {}


def mesh(cls):
    if cls not in MESH:
        w, l, h = rv2.DIMS[cls]; kind = cls if cls in ("truck", "bus", "person", "motorcycle", "bicycle") else "car"
        MESH[cls] = rv2.pack(rv2.car_mesh(w, l, h, VRU_COL if cls in VRU else CAR_COL, kind))
    return MESH[cls]


EGO = rv2.pack(rv2.car_mesh(geom.CAR_W, geom.CAR_L, geom.CAR_H, EGO_COL))


def draw_scene(img, tracks):
    """วาดโมเดล (จางตาม alpha ของแทร็ก) + รถเรา; คืนข้อมูลสำหรับวัดผล"""
    info = []
    solid = [(mesh(t["cls"]), (t["s"][0], t["s"][1]), t["hd"], rv2.DIMS[t["cls"]][:2]) for t in tracks if t["alpha"] >= 0.99]
    for t in tracks:
        if t["alpha"] < 0.99:
            ov = rv2.draw_meshes(img.copy(), [(mesh(t["cls"]), (t["s"][0], t["s"][1]), t["hd"], None)])
            img[:] = cv2.addWeighted(ov, t["alpha"], img, 1 - t["alpha"], 0)
        info.append(dict(id=t["id"], cls=t["cls"], X=round(float(t["s"][0]), 2), Y=round(float(t["s"][1]), 2), hd=round(float(np.degrees(t["hd"])), 0), alpha=round(t["alpha"], 2), coast=int(not t["hit_now"])))
    rv2.draw_meshes(img, solid + [(EGO, (0.0, 0.0), 0.0, (geom.CAR_W, geom.CAR_L))])
    return img, info
