"""
รอบ 2 — มุมมองบุคคลที่สามที่ "อ่านง่าย + ตรงความจริง" โดยไม่ใช้ generative วาดฉาก

วิธี A  "bowl"  : adaptive bowl (แนวกล้อง 360° สามมิติของอุตสาหกรรม) — พื้น = IPM, ผนังชาม = ภาพกล้องจริง
                  รัศมีชามแต่ละทิศ = ระยะสิ่งกีดขวางแรกในทิศนั้น (จาก semantic segmentation ของพื้น + ระนาบพื้น)
                  เรนเดอร์แบบ inverse mapping ทั้งภาพ → ไม่มีรู ไม่มีเศษ และทุกพิกเซลมาจากกล้องจริง
วิธี B  "asset" : โลกจำลองสะอาดแบบ visualization ของ Tesla รุ่น occupancy+assets — พื้นจริงเฉพาะในเขตว่าง (free space),
                  ขอบเขตสิ่งกีดขวางเป็นแถบผนังเตี้ย, รถ/คนเป็นโมเดล low-poly วางตาม YOLO + ตัวติดตามในพิกัดโลก (ลื่น ไม่กะพริบ)
ใช้ของรอบ 1 (import อย่างเดียว ไม่แก้): geom.py (โมเดลเลนส์/คาลิเบรต), rv_geom.py (ภาพเสมือนตั้งตรง, กล้อง chase)
"""
import os, sys
import numpy as np, cv2, torch, torch.nn.functional as F
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "rv_gen"))
import geom, rv_geom
from rv_geom import VW, VH, OW, OH, CH_POS, EL_TOP, EL_BOT, chase_project

R_MIN, R_MAX, R_DEF = 3.2, 16.0, 12.0     # ช่วงรัศมีชาม (ม. จากกลางรถ) และค่าตั้งต้นเมื่อไม่มีข้อมูล
NB = 360                                   # จำนวนช่องมุมของโปรไฟล์ชาม
GAMMA_OUT = 0.72                           # ยกความสว่างภาพกลางคืนให้อ่านง่าย (tone mapping ตอนแสดงผลเท่านั้น)
SEG_MODEL = "nvidia/segformer-b1-finetuned-ade-512-512"
GROUND_CLS = ["road", "floor", "sidewalk", "earth", "path", "field", "runway", "dirt track"]
VEH_CLS = ["car", "truck", "bus", "van", "minibike", "bicycle", "person"]
R_BOWL = 9.0                               # รัศมีชามสูงสุด: ไกลกว่านี้วาดบนผนัง (พื้นมุมเฉียงมากจะยืดเป็นเส้น)


# ------------------------------------------------------------------ โมเดล low-poly
def loft(secs, col, cap=True):
    """secs: [(y, half_w, z_bot, z_top)] → รายการหน้า (4 จุด, สี) ของทรงที่ลากผ่านหน้าตัดสี่เหลี่ยม"""
    faces = []
    ring = lambda s: np.array([(-s[1], s[0], s[2]), (s[1], s[0], s[2]), (s[1], s[0], s[3]), (-s[1], s[0], s[3])], float)
    for a, b in zip(secs[:-1], secs[1:]):
        A, B = ring(a), ring(b)
        for i in (1, 2, 3):                                            # ขวา, บน, ซ้าย (ไม่วาดใต้ท้อง)
            j = (i + 1) % 4
            faces.append((np.array([A[i], B[i], B[j], A[j]]), col))
    if cap:
        faces.append((ring(secs[0]), col)); faces.append((ring(secs[-1]), col))
    return faces


def car_mesh(w, l, h, col, kind="car"):
    """โมเดลในพิกัดตัวเอง: x ขวา, y หน้า, z ขึ้น — กลางรถอยู่ที่ (0,0)"""
    col = np.array(col, float); glass = np.array((60, 48, 40.0)); dark = np.array((28, 28, 28.0))
    L, W = l / 2, w / 2
    f = []
    if kind == "person":
        f += loft([(-0.14, 0.22, 0.0, h * 0.86), (0.14, 0.22, 0.0, h * 0.86)], col)
        f += loft([(-0.11, 0.12, h * 0.86, h), (0.11, 0.12, h * 0.86, h)], col * 0.8 + 40)
        return f
    if kind in ("motorcycle", "bicycle"):
        f += loft([(-L, 0.10, 0.0, 0.55), (-L * 0.5, 0.16, 0.25, 0.85), (L * 0.5, 0.16, 0.25, 0.95), (L, 0.10, 0.0, 0.6)], dark + 30)
        f += loft([(-0.25, 0.24, 0.8, h), (0.15, 0.24, 0.8, h)], col)                      # คนขี่
        return f
    if kind in ("truck", "bus"):
        zb = 0.35
        f += loft([(-L, W, zb, h), (L - 1.6 if kind == "truck" else L - 0.3, W, zb, h)], col)
        if kind == "truck": f += loft([(L - 1.5, W * 0.96, zb, h * 0.78), (L - 0.25, W * 0.96, zb, h * 0.74), (L, W * 0.9, zb, h * 0.45)], col * 0.85)
        else: f += loft([(L - 0.3, W, zb, h), (L, W * 0.97, zb, h * 0.95)], glass)
    else:
        k = h / 1.5
        f += loft([(-L, W * 0.86, 0.32, 0.80 * k), (-L + 0.22, W, 0.24, 0.92 * k), (L * 0.35, W, 0.24, 0.92 * k), (L - 0.30, W * 0.97, 0.24, 0.78 * k), (L, W * 0.80, 0.34, 0.62 * k)], col)
        cab = [(-L * 0.80, W * 0.80, 0.92 * k, 0.95 * k), (-L * 0.52, W * 0.80, 0.92 * k, 1.50 * k), (L * 0.05, W * 0.80, 0.92 * k, 1.50 * k), (L * 0.42, W * 0.84, 0.90 * k, 0.94 * k)]
        cf = loft(cab, glass, cap=False)
        cf[4] = (cf[4][0], col * 0.92)                                                      # หลังคา = สีตัวถัง
        f += cf
        for sx in (-1, 1):                                                                  # ไฟท้ายแดง / ไฟหน้าขาว
            x0, x1 = sx * W * 0.80, sx * W * 0.38
            f.append((np.array([(x0, -L - 0.01, 0.62 * k), (x1, -L - 0.01, 0.62 * k), (x1, -L - 0.01, 0.76 * k), (x0, -L - 0.01, 0.76 * k)]), np.array((50, 50, 235.0))))
            f.append((np.array([(x0 * 0.94, L + 0.01, 0.46 * k), (x1, L + 0.01, 0.46 * k), (x1, L + 0.01, 0.58 * k), (x0 * 0.94, L + 0.01, 0.58 * k)]), np.array((235, 245, 250.0))))
    for sy in (-1, 1):                                                                      # ล้อ
        for sx in (-1, 1):
            cy = sy * L * 0.62
            f += loft([(cy - 0.33, 0.0, 0.0, 0.62), (cy + 0.33, 0.0, 0.0, 0.62)], dark, cap=False)[:0]
            x0, x1 = sx * (W - 0.20), sx * (W + 0.02)
            f.append((np.array([(x1, cy - 0.33, 0.0), (x1, cy + 0.33, 0.0), (x1, cy + 0.33, 0.64), (x1, cy - 0.33, 0.64)]), dark))
    return f


LIGHT = np.array([0.35, -0.45, 0.82]); LIGHT /= np.linalg.norm(LIGHT)


def pack(faces):
    return np.stack([f[0] for f in faces]), np.stack([np.broadcast_to(np.asarray(f[1], float), (3,)) for f in faces])


def draw_meshes(img, objs):
    """objs: [((V (F,4,3), C (F,3)), (x, y), heading_rad, shadow(w,l)|None)] — เรียงวัตถุไกล→ใกล้ แล้วเรียงหน้าในวัตถุ"""
    order = []
    for (V, C), (ox, oy), hd, shadow, *rest in objs:
        sc, z0 = rest if rest else (1.0, 0.0)
        c, s = np.cos(hd), np.sin(hd)
        Rz = np.array([[c, s, 0], [-s, c, 0], [0, 0, 1.0]])                                 # heading วัดตามเข็มจากแกน Y
        ctr = np.array([ox, oy, z0])
        zc = float(chase_project(np.array([ox, oy, z0 + 0.6 * sc]))[2])
        if zc < 0.8: continue
        order.append((zc, (V * sc) @ Rz + ctr, C, Rz, ctr, None if shadow is None or z0 > 0.2 else (shadow[0] * sc, shadow[1] * sc)))
    for zc, P, C, Rz, ctr, shadow in sorted(order, key=lambda a: -a[0]):
        if shadow is not None:
            w, l = shadow
            t = np.linspace(0, 2 * np.pi, 24, endpoint=False)
            u, v, z = chase_project(np.stack([(w / 2 + 0.22) * np.cos(t), (l / 2 + 0.28) * np.sin(t), 0 * t], -1) @ Rz + ctr)
            if z.min() > 0.5:
                x0, y0, x1, y1 = int(max(u.min() - 2, 0)), int(max(v.min() - 2, 0)), int(min(u.max() + 3, img.shape[1])), int(min(v.max() + 3, img.shape[0]))
                if x1 > x0 and y1 > y0:
                    roi = img[y0:y1, x0:x1]; ov = roi.copy()
                    cv2.fillPoly(ov, [np.int32(np.stack([u - x0, v - y0], -1))], (16, 16, 16), cv2.LINE_AA)
                    roi[:] = cv2.addWeighted(ov, 0.5, roi, 0.5, 0)
        fc = P.mean(1); cm = fc.mean(0)
        n = np.cross(P[:, 1] - P[:, 0], P[:, 2] - P[:, 0]); n /= np.linalg.norm(n, axis=1, keepdims=True) + 1e-9
        n *= np.sign((n * (fc - cm)).sum(1, keepdims=True) + 1e-9)
        vis = (n * (CH_POS - fc)).sum(1) > 0
        u, v, z = chase_project(P.reshape(-1, 3)); u, v, z = u.reshape(-1, 4), v.reshape(-1, 4), z.reshape(-1, 4)
        vis &= z.min(1) > 0.4
        sh = 0.50 + 0.50 * np.clip(n @ LIGHT, 0, None)
        col = np.clip(C * sh[:, None], 0, 255).astype(int)
        uv = np.int32(np.clip(np.stack([u, v], -1), -3000, 3000))
        for k in np.argsort(-z.mean(1)):
            if vis[k]: cv2.fillPoly(img, [uv[k]], tuple(int(x) for x in col[k]), cv2.LINE_AA)
    return img


EGO_MESH = pack(car_mesh(geom.CAR_W, geom.CAR_L, geom.CAR_H, (240, 240, 244)))
DIMS = rv_geom.DIMS


# ------------------------------------------------------------------ ตัวติดตามในพิกัดโลก (รอบรถ)
class Tracker:
    """จับคู่แบบ nearest-neighbour ในพิกัดรถ (ม.) + เกลี่ยตำแหน่ง/สี/ทิศ — แสดงเมื่อเห็นซ้ำ ≥2 เฟรม (หรือ conf สูง), ค้างได้ 2 เฟรมเมื่อหลุด"""
    VRU = ("person", "bicycle", "motorcycle")

    def __init__(self): self.tr, self.nid = [], 0

    def update(self, dets):
        for t in self.tr: t["x"] += t["vx"]; t["y"] += t["vy"]; t["hit_now"] = False
        free = list(range(len(dets)))
        for t in sorted(self.tr, key=lambda a: -a["hits"]):
            best, bd = None, 1e9
            for i in free:
                d = dets[i]
                if (d["cls"] in self.VRU) != (t["cls"] in self.VRU): continue
                dist = np.hypot(d["x"] - t["x"], d["y"] - t["y"])
                if dist < 1.8 + 0.12 * np.hypot(t["x"], t["y"]) and dist < bd: best, bd = i, dist
            if best is None: t["miss"] += 1; t["vx"] *= 0.6; t["vy"] *= 0.6; continue
            d = dets[best]; free.remove(best)
            ex, ey = d["x"] - t["x"], d["y"] - t["y"]
            t["x"] += 0.55 * ex; t["y"] += 0.55 * ey
            t["vx"] = float(np.clip(t["vx"] + 0.25 * ex, -3, 3)); t["vy"] = float(np.clip(t["vy"] + 0.25 * ey, -3, 3))
            t["col"] = 0.7 * t["col"] + 0.3 * np.array(d["col"], float); t["cross"] = 0.7 * t["cross"] + 0.3 * d["cross"]
            t["hits"] += 1; t["miss"] = 0; t["hit_now"] = True
            if d["conf"] > t["conf"]: t["cls"] = d["cls"]; t["conf"] = d["conf"]
        for i in free:
            d = dets[i]; self.nid += 1
            self.tr.append(dict(id=self.nid, cls=d["cls"], conf=d["conf"], x=d["x"], y=d["y"], vx=0.0, vy=0.0, col=np.array(d["col"], float), cross=float(d["cross"]),
                                hits=1, miss=0, hit_now=True))
        self.tr = [t for t in self.tr if t["miss"] <= 2 and np.hypot(t["x"], t["y"]) < 40]
        return [t for t in self.tr if t["hits"] >= 2 or t["conf"] >= 0.7]


# ------------------------------------------------------------------ ขั้นหลัก
class Stage2:
    def __init__(self, dev="cuda", seg_model=SEG_MODEL):
        from transformers import SegformerForSemanticSegmentation
        self.dev = dev
        G = rv_geom.GeomStage(dev); del G.depth; torch.cuda.empty_cache()                   # ใช้แผนที่/กล้องของรอบ 1 แต่ไม่ใช้ depth
        self.G = G
        self.seg = SegformerForSemanticSegmentation.from_pretrained(seg_model).to(dev).eval()
        lab = {v.lower().split(",")[0]: k for k, v in self.seg.config.id2label.items()}
        self.gids = torch.tensor([lab[x] for x in GROUND_CLS if x in lab], device=dev)
        self.vids = torch.tensor([lab[x] for x in VEH_CLS if x in lab], device=dev)
        t = lambda a, dt=torch.float32: torch.from_numpy(np.ascontiguousarray(a)).to(dev, dt)
        self.cR = t(np.stack([geom.cam_R(**geom.CAMS[c]) for c in geom.ORDER])); self.cpos = G.pos
        self.cyaw = t(np.radians([rv_geom.NOMINAL_YAW[c] for c in geom.ORDER]))
        self.rawvalid = t(np.stack([rv_geom.ego_mask_raw(c) for c in geom.ORDER]))[:, None]  # (4,1,480,768)
        R, f = rv_geom.chase_camera()
        uu, vv = np.meshgrid(np.arange(OW) + 0.5, np.arange(OH) + 0.5)
        ray = np.stack([(uu - OW / 2) / f, (vv - OH / 2) / f, np.ones_like(uu)], -1) @ R.T
        ray /= np.linalg.norm(ray, axis=-1, keepdims=True)
        self.ray = t(ray); self.C = t(CH_POS)
        down = ray[..., 2] < -1e-3
        sg = np.where(down, -CH_POS[2] / np.minimum(ray[..., 2], -1e-3), 1e6)
        Gp = CH_POS + sg[..., None] * ray
        self.down, self.Gp = t(down, torch.bool), t(Gp)
        self.rg = t(np.hypot(Gp[..., 0], Gp[..., 1])); self.ag = t(np.arctan2(Gp[..., 0], Gp[..., 1]))
        self.under = t((np.abs(Gp[..., 0]) < geom.CAR_W / 2) & (np.abs(Gp[..., 1]) < geom.CAR_L / 2) & down, torch.bool)
        self.rows = torch.arange(VH, device=dev).view(1, VH, 1)
        self.haz = t(np.arctan2(ray[..., 0], ray[..., 1]))
        hz = np.clip((ray[..., 2] + 0.02) / 0.30, 0, 1)                                     # 0 ที่ขอบฟ้า → 1 สูงขึ้นไป
        self.sky = t(np.array([0.34, 0.37, 0.43])[:, None, None] * (1 - hz) + np.array([0.07, 0.09, 0.14])[:, None, None] * hz)[None]
        self.fog = t(np.clip((np.hypot(Gp[..., 0], Gp[..., 1] - 2) - 14) / 30, 0, 1) * down)[None, None]
        kk = np.arange(-30, 31); g = np.exp(-kk ** 2 / (2 * 9.0 ** 2)); self.gk = t(g / g.sum())[None, None]
        self.state = {}

    def reset(self): self.state = {}

    @torch.no_grad()
    def segment(self, v):
        x = (v.clamp(0, 1) ** 0.5 - self.G.mean) / self.G.std
        cls = F.interpolate(self.seg(pixel_values=x).logits, (VH, VW), mode="bilinear", align_corners=False).argmax(1)
        return torch.isin(cls, self.gids), torch.isin(cls, self.vids)                       # (4,VH,VW) พื้น, ยานพาหนะ/คน

    @torch.no_grad()
    def object_mask(self, veh, ground, boxes):
        """boxes: [(cam, x1, y1, x2, y2)] พิกัดภาพเสมือน → หน้ากากพิกเซลของวัตถุที่ YOLO ยืนยัน (ใช้ลบออกจากฉากนิ่ง)"""
        m = torch.zeros((4, VH, VW), dtype=torch.bool, device=self.dev)
        vd = F.max_pool2d(veh[:, None].float(), 9, 1, 4)[:, 0] > 0.5
        for ci, x1, y1, x2, y2 in boxes:
            ex, ey = 0.06 * (x2 - x1) + 3, 0.06 * (y2 - y1) + 3
            a, b, c, d = int(max(x1 - ex, 0)), int(max(y1 - ey, 0)), int(min(x2 + ex, VW)), int(min(y2 + ey, VH))
            if c <= a or d <= b: continue
            sv = vd[ci, b:d, a:c]
            m[ci, b:d, a:c] |= sv if sv.float().mean() > 0.3 else ~ground[ci, b:d, a:c]
        return m

    @torch.no_grad()
    def profile(self, ground, key="a", ignore=None):
        """โปรไฟล์รัศมีเขตว่างรอบรถ (NB ช่องมุม): ระยะจากกลางรถถึงสิ่งที่ไม่ใช่พื้นชิ้นแรกในแต่ละทิศ
        คืน (light = เกลี่ยเบา ใช้วาดเขตว่าง, bowl = min-filter + gaussian ใช้เป็นรูปชาม)"""
        G = self.G
        dn = G.dirs[..., 2] < -0.03
        nong = G.valid_in & dn & ~ground
        if ignore is not None: nong = nong & ~ignore
        dens = F.avg_pool2d(nong.float()[:, None], (12, 3), 1, (0, 1))[:, 0]                # สัดส่วน "ไม่ใช่พื้น" ใน 12 แถวเหนือขึ้นไป
        dens = F.pad(dens, (0, 0, 11, 0))
        hit = (dens > 0.75) & dn
        contact = torch.maximum((hit.float() * self.rows).amax(1), torch.full((4, VW), G.hrow, device=self.dev))
        el = EL_TOP + (contact + 1.0) / VH * (EL_BOT - EL_TOP)
        rho = G.cam_h.view(4, 1) / torch.tan((-el).clamp(min=1e-3))
        colvalid = (G.valid & dn).any(1)
        az = (torch.arange(VW, device=self.dev) + 0.5) / VW * 2 * rv_geom.AZ - rv_geom.AZ
        colvalid = colvalid & ((az.abs()[None] < np.radians(rv_geom.SIDE_AZ)) | (torch.arange(4, device=self.dev)[:, None] < 2))
        az = az + self.cyaw.view(4, 1)
        px = self.cpos[:, 0:1] + rho * torch.sin(az); py = self.cpos[:, 1:2] + rho * torch.cos(az)
        r = torch.hypot(px, py).clamp(R_MIN, R_MAX)
        b = (torch.rad2deg(torch.atan2(px, py)) % 360 / 360 * NB).long().clamp(0, NB - 1)
        prof = torch.full((NB,), 1e9, device=self.dev)
        prof.scatter_reduce_(0, b[colvalid], r[colvalid], reduce="amin")
        prof = torch.where(prof < 1e8, prof, torch.full_like(prof, R_DEF))
        circ = lambda p, k: torch.cat([p[-k:], p, p[:k]])
        light = F.avg_pool1d(circ(prof, 5).unfold(0, 7, 1).median(-1).values[None, None], 5, 1)[0, 0]      # median 7° + box 5°
        mn = -F.max_pool1d(-circ(light, 6)[None, None], 13, 1)[0, 0]                                        # min ±6°
        bowl = F.conv1d(circ(mn, 30)[None, None], self.gk)[0, 0].clamp(R_MIN, R_BOWL)                       # gaussian σ 9°
        st = self.state.get(key)
        if st is not None:
            light = torch.minimum(0.5 * st[0] + 0.5 * light, light + 3.0)
            bowl = 0.6 * st[1] + 0.4 * bowl
        self.state[key] = (light, bowl)
        return light, bowl

    @staticmethod
    def _R(prof, az):
        x = (torch.rad2deg(az) % 360) / 360 * NB - 0.5
        i0 = x.floor().long() % NB; w = x - x.floor()
        return prof[i0] * (1 - w) + prof[(i0 + 1) % NB] * w

    @torch.no_grad()
    def sample(self, raw, X, extra_w=None, omask=None):
        """จุดผิว X (OH,OW,3) → สีจากกล้องจริง (ผสมหลายกล้องตามทิศ)  คืน (acc (1,3,OH,OW), wsum (1,1,OH,OW))"""
        d = X[None] - self.cpos[:, None, None]                                              # (4,OH,OW,3)
        pc = torch.einsum("chwk,ckj->chwj", d, self.cR)
        rho = torch.hypot(pc[..., 0], pc[..., 1]).clamp(min=1e-6)
        th = torch.atan2(rho, pc[..., 2])
        s = geom.F_FISH * (th + geom.K1 * th ** 3) / rho
        u, v = geom.SEG_W / 2 + s * pc[..., 0], geom.SEG_H / 2 + s * pc[..., 1]
        grid = torch.stack([2 * u / (geom.SEG_W - 1) - 1, 2 * v / (geom.SEG_H - 1) - 1], -1)
        ok = (th < geom.THETA_MAX) & (grid.abs() < 1).all(-1)
        azo = torch.atan2(d[..., 0], d[..., 1]) - self.cyaw.view(4, 1, 1)
        azo = torch.atan2(torch.sin(azo), torch.cos(azo))
        w = torch.cos(azo).clamp(min=0) ** 4 * ok * F.grid_sample(self.rawvalid, grid, mode="nearest", align_corners=True)[:, 0]
        w = w * ((geom.THETA_MAX - th) / 0.2).clamp(0.02, 1)                                # จางลงใกล้ขอบเลนส์ แทนการตัดแข็ง
        side = (torch.arange(4, device=self.dev) >= 2).view(4, 1, 1)
        w = w * (~(side & (azo.abs() > np.radians(rv_geom.SIDE_AZ)))).float()               # กล้องข้าง: ตัดมุมที่เห็นตัวถังรถเรา
        if omask is not None:                                                               # ลบพิกเซลของวัตถุที่จะวาดเป็นโมเดล
            el = torch.atan2(d[..., 2], torch.hypot(d[..., 0], d[..., 1]))
            vg = torch.stack([azo / rv_geom.AZ, 2 * (EL_TOP - el) / (EL_TOP - EL_BOT) - 1], -1)
            w = w * (1 - F.grid_sample(omask[:, None].float(), vg, mode="bilinear", padding_mode="zeros", align_corners=False)[:, 0]).clamp(0, 1) ** 2
        if extra_w is not None: w = w * extra_w
        col = F.grid_sample(raw, grid, mode="bilinear", align_corners=True)
        return (col * w[:, None]).sum(0, keepdim=True), w.sum(0)[None, None]

    @torch.no_grad()
    def surfaces(self, prof):
        """จุดผิวของทุกพิกเซลภาพ chase บนชาม: พื้นภายในรัศมี, ผนังตั้งที่รัศมี (รากไกลของรังสี)"""
        C, d = self.C, self.ray
        az = torch.where(self.down, self.ag, self.haz)
        a = (d[..., 0] ** 2 + d[..., 1] ** 2).clamp(min=1e-9); b = 2 * (C[0] * d[..., 0] + C[1] * d[..., 1])
        for _ in range(4):
            R = self._R(prof, az)
            disc = b * b - 4 * a * (C[0] ** 2 + C[1] ** 2 - R * R)
            s = (-b + disc.clamp(min=0).sqrt()) / (2 * a)
            Q = C + s[..., None] * d
            az = torch.atan2(Q[..., 0], Q[..., 1])
        inside = self.down & (self.rg <= self._R(prof, self.ag))
        is_wall = ~inside & (disc >= 0) & (s > 0) & (Q[..., 2] >= 0)
        is_ground = (inside | (self.down & ~is_wall)) & ~self.under                         # พื้นนอกชามฝั่งใกล้กล้องก็วาดเป็นพื้น
        return torch.where(is_wall[..., None], Q, self.Gp), is_ground, is_wall, inside

    @torch.no_grad()
    def render_bowl(self, raw, prof, omask=None):
        X, isg, isw, inside = self.surfaces(prof)
        acc, w = self.sample(raw, X, (isg | isw).float(), omask)
        g = isg[None, None].float(); wl = isw[None, None].float(); rest = (1 - g - wl).clamp(min=0)
        gm = (acc * g).sum((2, 3), keepdim=True) / (w * g).sum((2, 3), keepdim=True).clamp(min=1e-6)
        ground = self.G._fill(acc * g + 1e-3 * gm * g, w * g + 1e-3 * g)
        wall = self.G._fill(acc * wl + 1e-3 * gm * wl, w * wl + 1e-3 * wl)
        out = ground * g + wall * wl + gm * 0.8 * rest
        return out[0].clamp(0, 1) ** GAMMA_OUT

    @torch.no_grad()
    def render_asset_base(self, raw, light):
        """พื้นจริงเฉพาะในเขตว่าง + โลกจำลองเรียบ ๆ นอกเขต (ไม่มีพิกเซลจากวัตถุ จึงไม่มีรอยลาก)"""
        isg = self.down & (self.rg <= self._R(light, self.ag)) & ~self.under
        acc, w = self.sample(raw, self.Gp, isg.float())
        g = isg[None, None].float()
        gm = (acc * g).sum((2, 3), keepdim=True) / (w * g).sum((2, 3), keepdim=True).clamp(min=1e-6)
        ground = self.G._fill(acc * g + 1e-3 * gm * g, w * g + 1e-3 * g) * 0.7 + gm * 0.3    # ลด noise/แสงสะท้อน → ผิวถนนนวลขึ้น
        dn = self.down[None, None].float()
        gfeather = F.avg_pool2d(g, 7, 1, 3)
        base = ground * gfeather + gm * 0.55 * (1 - gfeather)
        hzc = torch.tensor([0.34, 0.37, 0.43], device=self.dev).view(1, 3, 1, 1) * 0.55
        out = (base ** GAMMA_OUT * (1 - self.fog) + hzc * self.fog) * dn + self.sky * (1 - dn) * 0.55
        return out[0].clamp(0, 1)

    def wall_ribbon(self, img, light, h=0.35):
        """ขอบเขตสิ่งกีดขวางเป็นแถบเตี้ยตามขอบเขตว่าง (เฉพาะช่วงที่มีสิ่งกีดขวางจริง ไม่ใช่ขอบสุดระยะ)"""
        p = light.cpu().numpy(); ang = np.radians(np.arange(NB) + 0.5)
        x, y = p * np.sin(ang), p * np.cos(ang)
        j = (np.arange(NB) + 1) % NB
        keep = (p < R_MAX - 1.0) & (p[j] < R_MAX - 1.0) & (np.abs(p - p[j]) < 0.8)
        P = np.stack([np.stack([x, y, 0 * x], -1), np.stack([x[j], y[j], 0 * x], -1), np.stack([x[j], y[j], 0 * x + h], -1), np.stack([x, y, 0 * x + h], -1)], 1)
        u, v, z = chase_project(P.reshape(-1, 3)); u, v, z = u.reshape(-1, 4), v.reshape(-1, 4), z.reshape(-1, 4)
        keep &= z.min(1) > 0.5
        ov = img.copy(); uv = np.int32(np.clip(np.stack([u, v], -1), -3000, 3000))
        for k in np.argsort(-z.mean(1)):
            if keep[k]: cv2.fillPoly(ov, [uv[k]], (200, 165, 110), cv2.LINE_AA)
        img[:] = cv2.addWeighted(ov, 0.6, img, 0.4, 0)
        return img


def to_bowl(items, prof, cam_h=0.8, margin=0.35):
    """วัตถุที่อยู่ไกลกว่ารัศมีชาม → ย่อ/ย้ายมาวางหน้าผนังชาม ให้ตรงกับตำแหน่งที่ภาพจริงของมันปรากฏบนผนัง"""
    out = []
    for m, (x, y), hd, shadow in items:
        d = float(np.hypot(x, y)); R = float(prof[int(np.degrees(np.arctan2(x, y)) % 360 / 360 * NB) % NB]) - margin
        if d <= R: out.append((m, (x, y), hd, shadow)); continue
        s = R / d
        out.append((m, (x * s, y * s), hd, shadow, s, cam_h * (1 - s)))
    return out
