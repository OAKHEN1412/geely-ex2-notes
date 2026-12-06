"""
ขั้นเรขาคณิตของ "Reality View" จำลอง:  4 กล้องตาปลา → ภาพมุมมองบุคคลที่สาม (chase view) แบบ Tesla

ท่อ (ทั้งหมดบน GPU ด้วย torch):
  1. แกะตาปลาแต่ละกล้องเป็น "ภาพเสมือนตั้งตรง" แบบ equirect (มุมราบ ±85°, มุมเงย +30°..-70°) → แก้ pitch/roll ให้ขอบฟ้าราบ
  2. Depth Anything V2 Small → ความลึกสัมพัทธ์ (inverse depth, ไม่มีสเกล)
  3. ตรึงสเกลด้วยระนาบพื้น: รู้ความสูงกล้อง → รู้ระยะจริงของพิกเซลที่เป็นพื้น → fit 1/t = a*d + b แบบ robust ต่อกล้องต่อเฟรม
  4. แบ่งพิกเซลเป็น พื้น / วัตถุ / ไกล(ฟ้า)
  5. เรนเดอร์มุม chase: พื้น = IPM ย้อนกลับ (ไม่มีรู), ฉากไกล = skybox ตามทิศ, วัตถุ = splat จุด 3 มิติ + z-buffer, วางโมเดลรถเรา
"""
import numpy as np, cv2, torch, torch.nn.functional as F
import geom

VW, VH = 448, 266                      # ขนาดภาพเสมือนต่อกล้อง (หาร 14 ลงตัว สำหรับ ViT)
AZ = np.radians(85.0)
EL_TOP, EL_BOT = np.radians(30.0), np.radians(-70.0)
NOMINAL_YAW = {"front": 0.0, "rear": 180.0, "left": 270.0, "right": 90.0}
OW, OH = 640, 384                      # ขนาดภาพ chase view
CH_POS = np.array([0.0, -8.5, 4.6])    # กล้อง chase: หลังรถ 8.5 ม. สูง 4.6 ม.
CH_LOOK = np.array([0.0, 7.0, 0.3])
CH_VFOV = 52.0
T_FAR, T_MAX = 40.0, 100.0
SIDE_AZ = 68.0
H_MAX = 2.8                            # ความสูงสูงสุดของแผ่นวัตถุ (ม.) เหนือกว่านี้ไปอยู่ชั้นฉากไกล
GROUND_R = 45.0                        # รัศมีพื้นที่เรนเดอร์ด้วย IPM (ม.)

# ขอบตัวถังรถเราในภาพตาปลาดิบ (พิกัดในช่อง 768x480): ใต้เส้นนี้ = ตัวรถ  (ลากจากแผนที่ความนิ่งของภาพทั้งทริป)
EGO_POLY = {
    "front": [(0, 250), (55, 285), (150, 330), (260, 365), (380, 385), (500, 365), (610, 330), (705, 280), (768, 245)],
    "rear":  [(0, 280), (10, 285), (100, 340), (200, 380), (300, 404), (384, 412), (468, 404), (568, 380), (668, 340), (758, 285), (768, 280)],
    "left":  [(0, 190), (25, 220), (60, 262), (130, 310), (200, 345), (300, 390), (400, 418), (480, 430), (600, 428), (690, 400), (740, 370), (768, 350)],
    "right": [(0, 280), (22, 292), (60, 290), (112, 305), (160, 335), (232, 380), (330, 415), (432, 432), (540, 428), (632, 410), (700, 375), (752, 335), (768, 320)],
}
EGO_MARGIN = 10


def ego_mask_raw(cam):
    """1 = ใช้ได้ (ไม่ใช่ตัวรถ) ในพิกัดช่องตาปลา"""
    m = np.ones((geom.SEG_H, geom.SEG_W), np.uint8)
    pts = [(x, y - EGO_MARGIN) for x, y in EGO_POLY[cam]] + [(geom.SEG_W, geom.SEG_H), (0, geom.SEG_H)]
    cv2.fillPoly(m, [np.array(pts, np.int32)], 0)
    return m


def view_dirs(cam, w=VW, h=VH):
    """ทิศรังสี (พิกัดรถ, เวกเตอร์หน่วย) ของภาพเสมือน equirect ของกล้อง"""
    az = (np.arange(w) + 0.5) / w * 2 * AZ - AZ + np.radians(NOMINAL_YAW[cam])
    el = EL_TOP + (np.arange(h) + 0.5) / h * (EL_BOT - EL_TOP)
    A, E = np.meshgrid(az, el)
    return np.stack([np.sin(A) * np.cos(E), np.cos(A) * np.cos(E), np.sin(E)], -1)


def dir_to_view(d, cam):
    """ทิศ (...,3) → พิกัด grid_sample [-1,1] ในภาพเสมือนของกล้อง + valid"""
    az = np.arctan2(d[..., 0], d[..., 1]) - np.radians(NOMINAL_YAW[cam])
    az = (az + np.pi) % (2 * np.pi) - np.pi
    el = np.arctan2(d[..., 2], np.hypot(d[..., 0], d[..., 1]))
    gx, gy = az / AZ, (el - EL_TOP) / (EL_BOT - EL_TOP) * 2 - 1
    return gx, gy, (np.abs(gx) < 1) & (np.abs(gy) < 1), az


def chase_camera():
    z = CH_LOOK - CH_POS; z /= np.linalg.norm(z)
    x = np.cross(z, [0, 0, 1.0]); x /= np.linalg.norm(x)
    y = np.cross(z, x)                                  # ลง
    f = (OH / 2) / np.tan(np.radians(CH_VFOV / 2))
    return np.stack([x, y, z], 1), f                    # R: คอลัมน์ = แกนกล้อง


def chase_project(P):
    """numpy: จุดพิกัดรถ → (u, v, z) ในภาพ chase"""
    R, f = chase_camera()
    pc = (np.asarray(P, np.float64) - CH_POS) @ R
    z = np.maximum(pc[..., 2], 1e-6)
    return OW / 2 + f * pc[..., 0] / z, OH / 2 + f * pc[..., 1] / z, pc[..., 2]


def ego_sprite():
    """โมเดลรถเราแบบง่าย (กล่องตัวถัง + ห้องโดยสาร) วาดครั้งเดียว → (BGR, alpha) ขนาดภาพ chase"""
    S = 3
    img = np.zeros((OH * S, OW * S, 3), np.uint8); al = np.zeros((OH * S, OW * S), np.uint8)
    L, W = geom.CAR_L / 2, geom.CAR_W / 2
    def box(x0, x1, y0, y1, z0, z1, tx=0.0, ty0=0.0, ty1=0.0):
        b = [(-x1, y0, z0), (x1, y0, z0), (x1, y1, z0), (-x1, y1, z0)]
        t = [(-x1 + tx, y0 + ty0, z1), (x1 - tx, y0 + ty0, z1), (x1 - tx, y1 - ty1, z1), (-x1 + tx, y1 - ty1, z1)]
        return np.array(b + t, float)
    quads = [(0, 1, 5, 4), (1, 2, 6, 5), (2, 3, 7, 6), (3, 0, 4, 7), (4, 5, 6, 7)]
    light = np.array([0.3, -0.5, 0.8]); light /= np.linalg.norm(light)
    faces = []
    for verts, col in ((box(0, W, -L, L, 0.22, 0.92, tx=0.06, ty0=0.10, ty1=0.25), (236, 236, 240)),
                       (box(0, W - 0.10, -L + 0.25, L - 1.15, 0.92, 1.50, tx=0.16, ty0=0.45, ty1=0.75), (58, 50, 46))):
        for q in quads:
            p = verts[list(q)]
            n = np.cross(p[1] - p[0], p[2] - p[0]); n /= np.linalg.norm(n) + 1e-9
            if n @ (p.mean(0) - verts.mean(0)) < 0: n = -n
            if n @ (CH_POS - p.mean(0)) <= 0: continue
            u, v, z = chase_project(p)
            sh = 0.55 + 0.45 * max(n @ light, 0)
            faces.append((z.mean(), np.stack([u, v], -1), tuple(int(c * sh) for c in col)))
    # เงาใต้รถ
    t = np.linspace(0, 2 * np.pi, 60)
    u, v, _ = chase_project(np.stack([(W + 0.25) * np.cos(t), (L + 0.3) * np.sin(t), 0 * t], -1))
    cv2.fillPoly(img, [np.int32(np.stack([u, v], -1) * S)], (22, 22, 22)); cv2.fillPoly(al, [np.int32(np.stack([u, v], -1) * S)], 150)
    for _, uv, col in sorted(faces, key=lambda a: -a[0]):
        cv2.fillPoly(img, [np.int32(uv * S)], col, cv2.LINE_AA); cv2.fillPoly(al, [np.int32(uv * S)], 255, cv2.LINE_AA)
    # ไฟท้าย
    for sx in (-1, 1):
        u, v, _ = chase_project(np.array([[sx * (W - 0.12), -L + 0.02, 0.80], [sx * (W - 0.55), -L + 0.02, 0.80],
                                          [sx * (W - 0.55), -L + 0.02, 0.70], [sx * (W - 0.12), -L + 0.02, 0.70]]))
        cv2.fillPoly(img, [np.int32(np.stack([u, v], -1) * S)], (40, 40, 220), cv2.LINE_AA)
    img = cv2.resize(img, (OW, OH), interpolation=cv2.INTER_AREA); al = cv2.resize(al, (OW, OH), interpolation=cv2.INTER_AREA)
    return img, al


class GeomStage:
    def __init__(self, dev="cuda", depth_model="depth-anything/Depth-Anything-V2-Small-hf", gamma=0.5):
        from transformers import AutoModelForDepthEstimation
        self.dev, self.gamma = dev, gamma
        t = lambda a, dt=torch.float32: torch.from_numpy(np.ascontiguousarray(a)).to(dev, dt)
        self.depth = AutoModelForDepthEstimation.from_pretrained(depth_model).to(dev).eval()
        self.mean = torch.tensor([0.485, 0.456, 0.406], device=dev).view(1, 3, 1, 1)
        self.std = torch.tensor([0.229, 0.224, 0.225], device=dev).view(1, 3, 1, 1)
        grids, valid, dirs, invg, pos = [], [], [], [], []
        for cam in geom.ORDER:
            d = view_dirs(cam); c = geom.CAMS[cam]
            u, v, ok, _ = geom.project(np.array(c["pos"]) + d, cam)
            m = cv2.remap(ego_mask_raw(cam), u.astype(np.float32), v.astype(np.float32), cv2.INTER_NEAREST)
            grids.append(np.stack([2 * u / (geom.SEG_W - 1) - 1, 2 * v / (geom.SEG_H - 1) - 1], -1))
            azr = np.abs((np.arange(VW) + 0.5) / VW * 2 * AZ - AZ)[None, :]
            if cam in ("left", "right"): ok = ok & (azr < np.radians(SIDE_AZ))             # ขอบซ้าย/ขวาของกล้องข้างเห็นตัวถังรถเราเอง
            valid.append(ok & (m > 0)); dirs.append(d); pos.append(c["pos"])
            invg.append(np.where(d[..., 2] < -1e-3, -d[..., 2] / c["pos"][2], 0.0))       # 1/ระยะถึงพื้นตามรังสี
        self.grid, self.valid = t(np.stack(grids)), t(np.stack(valid), torch.bool)          # (4,VH,VW,2), (4,VH,VW)
        self.dirs, self.invg, self.pos = t(np.stack(dirs)), t(np.stack(invg)), t(np.array(pos))
        el = EL_TOP + (np.arange(VH) + 0.5) / VH * (EL_BOT - EL_TOP)
        self.cosel = t(np.cos(el)); self.tanel = t(np.tan(el)); self.cam_h = self.pos[:, 2].clone()
        self.hrow = float(np.argmin(np.abs(el + np.radians(1.2))))                          # แถวใต้ขอบฟ้าเล็กน้อย (ไกลกว่านี้ถือว่า "ไกล")
        self.valid_in = -F.max_pool2d(-self.valid[:, None].float(), (13, 5), 1, (6, 2))[:, 0] > 0.5   # ห่างขอบ mask
        self.cand = self.valid_in & (self.dirs[..., 2] < -0.10) & (self.invg > 1 / 30.0)
        # ---- แผนที่คงที่ของภาพ chase ----
        R, f = chase_camera()
        uu, vv = np.meshgrid(np.arange(OW) + 0.5, np.arange(OH) + 0.5)
        ray = np.stack([(uu - OW / 2) / f, (vv - OH / 2) / f, np.ones_like(uu)], -1) @ R.T
        ray /= np.linalg.norm(ray, axis=-1, keepdims=True)
        s = np.where(ray[..., 2] < -1e-4, -CH_POS[2] / np.minimum(ray[..., 2], -1e-4), 1e9)
        G = CH_POS + s[..., None] * ray
        is_g = (ray[..., 2] < -1e-4) & (np.hypot(G[..., 0], G[..., 1]) < GROUND_R)
        og, ow, of = [], [], []
        for cam in geom.ORDER:
            c = geom.CAMS[cam]
            d = np.where(is_g[..., None], G - np.array(c["pos"]), ray)
            gx, gy, ok, az = dir_to_view(d, cam)
            w = np.clip(np.cos(az), 0, 1) ** 4 * ok
            # ไม่ใช้พื้นใต้ตัวรถ
            inside = is_g & (np.abs(G[..., 0]) < geom.CAR_W / 2 + 0.05) & (np.abs(G[..., 1]) < geom.CAR_L / 2 + 0.05)
            og.append(np.stack([gx, gy], -1)); ow.append(w * ~inside)
            fu, fv, fok, _ = geom.project(np.array(c["pos"]) + d / np.linalg.norm(d, axis=-1, keepdims=True), cam)
            of.append(np.stack([2 * fu / (geom.SEG_W - 1) - 1, 2 * fv / (geom.SEG_H - 1) - 1], -1))
        self.o_grid, self.o_w = t(np.stack(og)), t(np.stack(ow))                            # (4,OH,OW,2), (4,OH,OW)
        self.o_fgrid = t(np.stack(of))
        self.o_isg = t(is_g, torch.bool)
        self.o_gdepth = t(np.where(is_g, s * (ray @ R[:, 2]), 1e4))                         # ความลึก z ของพื้นในกล้อง chase
        self.R, self.f, self.cpos = t(R), float(f), t(CH_POS)
        spr, al = ego_sprite()
        self.spr, self.spr_a = t(spr).permute(2, 0, 1) / 255, t(al)[None] / 255
        self.spr_np, self.spr_a_np = spr, al
        k = torch.arange(-1, 2, device=dev)
        self.splat_off = torch.stack(torch.meshgrid(k, k, indexing="ij"), -1).view(-1, 2)   # 3x3

    @torch.no_grad()
    def views(self, cells):
        """cells: uint8 (4,480,768,3) BGR บน GPU → (ภาพเสมือน (4,3,VH,VW) RGB 0..1, ภาพดิบ (4,3,480,768) RGB 0..1)"""
        x = cells.permute(0, 3, 1, 2).flip(1).float() / 255
        return F.grid_sample(x, self.grid, mode="bilinear", padding_mode="zeros", align_corners=True), x

    @torch.no_grad()
    def infer_depth(self, v):
        x = (v.clamp(0, 1) ** self.gamma - self.mean) / self.std        # ยกแกมมาให้สว่างขึ้น (ภาพกลางคืน)
        return self.depth(pixel_values=x).predicted_depth               # (4,VH,VW) inverse depth สัมพัทธ์

    @torch.no_grad()
    def classify(self, d):
        """แบ่ง พื้น / วัตถุ / ไกล แบบ "stixel" โดยไม่พึ่งสเกลของ depth:
        บนพื้น inverse-depth ต้องเพิ่มตามแถว (ลงล่าง) ด้วยอัตราที่รู้จากเรขาคณิต ส่วนวัตถุตั้งฉากจะคงที่ →
        ไล่แต่ละคอลัมน์จากล่างขึ้นบน หา "จุดสัมผัสพื้น" (แถวแรกที่ไม่ใช่พื้น) แล้วตั้งวัตถุเป็นแผ่นตั้งฉากที่ระยะของจุดสัมผัส
        (ระยะได้จากระนาบพื้น + ความสูงกล้อง จึงเป็นเมตรจริง)   คืน ground, obj, far (bool 4,VH,VW), t (ระยะตามรังสี), a"""
        K = 3
        ds = F.avg_pool2d(d[:, None], (5, 3), 1, (2, 1), count_include_pad=False)[:, 0]
        gd = torch.zeros_like(d); gd[:, K:-K] = ds[:, 2 * K:] - ds[:, :-2 * K]             # d(ล่าง) - d(บน)
        ge = torch.zeros_like(d); ge[:, K:-K] = self.invg[:, 2 * K:] - self.invg[:, :-2 * K]
        down = self.dirs[..., 2] < -0.03
        ratio = gd / ge.clamp(min=1e-6)
        ratio[:, :K] = 1e3; ratio[:, -K:] = 1e3                                              # ขอบบน/ล่างไม่มี gradient → ถือเป็นพื้น
        nong = torch.zeros_like(self.valid)
        a_all = []
        for c in range(4):
            m = self.cand[c] & (self.invg[c] > 1 / 10.0)
            q = torch.quantile(ratio[c][m][::7], 0.70) if m.any() else torch.tensor(0.0, device=d.device)
            a_all.append(float(q))
            nong[c] = (ratio[c] < 0.40 * q) if q > 0.3 else False                         # fit ล้มเหลว (ภาพมืดสนิท) → ถือว่าใต้ขอบฟ้าเป็นพื้นทั้งหมด
        nong = (nong & self.valid_in & down) | (self.valid & ~down)
        run = -F.max_pool2d(-nong[:, None].float(), (4, 1), 1, (2, 0))[:, 0][:, :VH] > 0.5   # ต้องไม่ใช่พื้นติดกัน 4 แถว
        rows = torch.arange(VH, device=d.device).view(1, VH, 1)
        contact = (run & down).float().mul(rows).amax(1)                                    # แถวล่างสุดที่ไม่ใช่พื้น (0 = ไม่มี)
        contact = torch.maximum(contact, torch.full_like(contact, self.hrow))               # อย่างน้อยที่เส้นขอบฟ้า
        cm = F.pad(contact[:, None], (3, 3), mode="replicate").unfold(2, 7, 1).median(-1).values[:, 0]   # median ตามคอลัมน์
        contact = cm.round().long().clamp(max=VH - 2)                                       # (4,VW)
        sm = F.avg_pool1d(F.pad(cm[:, None], (5, 5), mode="replicate"), 11, 1)[:, 0]        # เกลี่ยตามคอลัมน์ → ระยะต่อเนื่อง (ลดรั้วซี่)
        cf = torch.where((sm - cm).abs() < 2.5, sm, cm)
        el_c = EL_TOP + (cf + 1.0) / VH * (EL_BOT - EL_TOP)                                 # มุมเงยที่ขอบล่างของจุดสัมผัส
        rho = self.cam_h.view(4, 1) / torch.tan((-el_c).clamp(min=1e-3))                    # ระยะราบถึงจุดสัมผัส (ม.)
        below = rows > contact[:, None, :]
        ground = self.valid & down & below
        dc = torch.gather(ds, 1, contact[:, None, :])                                       # d ที่จุดสัมผัส
        dmin = torch.where(self.valid & ~below, ds, torch.full_like(ds, 1e9)).amin(1, keepdim=True)   # ระดับฉากหลังของคอลัมน์
        thr = torch.where(dc - dmin > 0.15 * dc, dmin + 0.5 * (dc - dmin), 0.8 * dc)       # ตัดที่กึ่งกลางระหว่างวัตถุกับฉากหลัง
        same = ds >= thr
        low = rho[:, None, :] * self.tanel.view(1, VH, 1) + self.cam_h.view(4, 1, 1) < H_MAX   # ไม่สูงเกิน H_MAX ม.
        obj = self.valid & ~below & same & low & (rho[:, None, :] < T_FAR)
        far = self.valid & ~ground & ~obj
        t = (rho[:, None, :] / self.cosel.view(1, VH, 1)).expand(4, VH, VW)
        t = torch.where(ground, 1.0 / self.invg.clamp(min=1e-6), t).clamp(max=T_MAX)
        return ground, obj, far, t, a_all

    @staticmethod
    def _fill(rgb, w):
        """push-pull: เติมรูด้วยค่าเฉลี่ยจากระดับหยาบกว่า   rgb (1,3,H,W) คูณน้ำหนักแล้ว, w (1,1,H,W)"""
        levels = [(rgb, w)]
        for _ in range(6):
            rgb, w = F.avg_pool2d(rgb, 2, ceil_mode=True), F.avg_pool2d(w, 2, ceil_mode=True)
            levels.append((rgb, w))
        out = levels[-1][0] / levels[-1][1].clamp(min=1e-6)
        for rgb, w in reversed(levels[:-1]):
            up = F.interpolate(out, rgb.shape[-2:], mode="bilinear", align_corners=False)
            a = (w * 4).clamp(max=1)
            out = a * rgb / w.clamp(min=1e-6) + (1 - a) * up
        return out

    @torch.no_grad()
    def render(self, v, ground, obj, far, t, sprite=True, raw=None):
        """→ ภาพ chase (3,OH,OW) RGB 0..1, depth (OH,OW), obj_alpha (OH,OW), base = พื้น+ฉากไกลล้วน (3,OH,OW)"""
        m = torch.where(self.o_isg[None], F.grid_sample(ground[:, None].float(), self.o_grid, mode="bilinear", align_corners=False)[:, 0],
                        F.grid_sample(far[:, None].float(), self.o_grid, mode="bilinear", align_corners=False)[:, 0])
        m = (m > 0.6).float() * self.o_w                                                    # (4,OH,OW)
        col = (F.grid_sample(raw, self.o_fgrid, mode="bilinear", align_corners=True) if raw is not None
               else F.grid_sample(v, self.o_grid, mode="bilinear", align_corners=False))     # (4,3,OH,OW)
        acc, wsum = (col * m[:, None]).sum(0, keepdim=True), m.sum(0)[None, None]
        # เติมรูแยกชั้น พื้น / ฟ้า เพื่อไม่ให้สีไหลข้ามเส้นขอบฟ้า
        g = self.o_isg[None, None].float()
        def layer(sel):
            a_, w_ = acc * sel, wsum * sel
            mean = a_.sum((2, 3), keepdim=True) / w_.sum((2, 3), keepdim=True).clamp(min=1e-6)
            return self._fill(a_ + 1e-3 * mean * sel, w_ + 1e-3 * sel) * sel               # รูใหญ่ → สีเฉลี่ยของชั้นนั้น
        base = layer(g) + layer(1 - g)
        depth = self.o_gdepth.clone()
        # ---- วัตถุ: splat จุด 3 มิติ ----
        P = self.pos[:, None, None] + t[..., None] * self.dirs                              # (4,VH,VW,3)
        keep = obj & ~((P[..., 0].abs() < geom.CAR_W / 2 + 0.15) & (P[..., 1].abs() < geom.CAR_L / 2 + 0.15))
        Cv = v.permute(0, 2, 3, 1)
        # เติมจุดคั่นระหว่างคอลัมน์ข้างเคียง (กันรั้วซี่เมื่อมองแผ่นวัตถุจากด้านข้าง)
        Pn, Cn, kn = torch.roll(P, -1, 2), torch.roll(Cv, -1, 2), torch.roll(keep, -1, 2)
        kn[:, :, -1] = False
        link = keep & kn & ((Pn - P).norm(dim=-1) < 0.35 * t)
        Ps, Cs, ts = [P[keep]], [Cv[keep]], [t[keep]]
        for f_ in (0.25, 0.5, 0.75):
            Ps.append((P + f_ * (Pn - P))[link]); Cs.append((Cv + f_ * (Cn - Cv))[link]); ts.append(t[link])
        P, C, tk = torch.cat(Ps), torch.cat(Cs), torch.cat(ts)
        pc = (P - self.cpos) @ self.R
        z = pc[:, 2]
        ok = z > 0.5
        pc, C, z = pc[ok], C[ok], z[ok]
        u = (OW / 2 + self.f * pc[:, 0] / z).floor().long(); w_ = (OH / 2 + self.f * pc[:, 1] / z).floor().long()
        tt = tk[ok]
        mag = 2.8 * tt / z                                                                  # พิกเซลภาพเสมือน 1 จุด กินกี่พิกเซลในภาพ chase
        pp, zl, il = [], [], []
        ar = torch.arange(z.shape[0], device=z.device)
        for k, sel in ((1, mag <= 2.5), (2, (mag > 2.5) & (mag <= 4.5)), (4, mag > 4.5)):   # splat 3x3 / 5x5 / 9x9
            if not sel.any(): continue
            o = torch.arange(-k, k + 1, device=z.device)
            oy, ox = torch.meshgrid(o, o, indexing="ij")
            uu = (u[sel][:, None] + ox.reshape(1, -1)).view(-1); vv = (w_[sel][:, None] + oy.reshape(1, -1)).view(-1)
            n = ox.numel()
            inb = (uu >= 0) & (uu < OW) & (vv >= 0) & (vv < OH)
            pp.append((vv * OW + uu)[inb]); zl.append(z[sel][:, None].expand(-1, n).reshape(-1)[inb])
            il.append(ar[sel][:, None].expand(-1, n).reshape(-1)[inb])
        if not pp: pp, zl, il = [ar[:0]], [z[:0]], [ar[:0]]
        pix, zz, idx = torch.cat(pp), torch.cat(zl), torch.cat(il)
        key = (zz.clamp(max=400) * 1000).long() * (1 << 22) + idx                           # ลึกน้อยสุดชนะ, พก index ไปด้วย
        zb = torch.full((OH * OW,), torch.iinfo(torch.int64).max, device=z.device, dtype=torch.int64)
        zb.scatter_reduce_(0, pix, key, reduce="amin", include_self=True)
        hit = zb != torch.iinfo(torch.int64).max
        out = base[0].reshape(3, -1).clone()
        out[:, hit] = C[zb[hit] & ((1 << 22) - 1)].T
        dflat = depth.view(-1); dflat[hit] = (zb[hit] >> 22).float() / 1000
        out = out.view(3, OH, OW)
        if sprite: out = out * (1 - self.spr_a) + self.spr.flip(0) * self.spr_a
        return out.clamp(0, 1), depth, hit.view(OH, OW), base[0].clamp(0, 1)

    @torch.no_grad()
    def chase_uv(self, P):
        pc = (P - self.cpos) @ self.R
        z = pc[..., 2].clamp(min=1e-3)
        return OW / 2 + self.f * pc[..., 0] / z, OH / 2 + self.f * pc[..., 1] / z, pc[..., 2]


# ---------- เรนเดอร์แบบ "proxy": พื้น/ฉากไกลจาก IPM + กล่อง 3 มิติแทนวัตถุที่ YOLO เจอ (แนวเดียวกับ visualization รุ่นเก่าของ Tesla) ----------
DIMS = {"car": (1.8, 4.4, 1.5), "truck": (2.3, 6.0, 2.6), "bus": (2.5, 10.0, 3.0), "motorcycle": (0.7, 2.0, 1.5),
        "bicycle": (0.6, 1.8, 1.5), "person": (0.55, 0.55, 1.7)}                            # กว้าง, ยาว, สูง (ม.)


def box_center(o):
    """จุดสัมผัสพื้นของกรอบ (หน้าใกล้กล้อง) → จุดกลางกล่อง โดยสมมติว่ารถหันขนานกับรถเรา"""
    w, l, h = DIMS[o["cls"]]
    x, y = o["X"], o["Y"]
    if o["cam"] == "front": y += l / 2
    elif o["cam"] == "rear": y -= l / 2
    elif o["cam"] == "left": x -= w / 2
    else: x += w / 2
    return x, y


def draw_proxy(base_bgr, objs, spr, spr_a):
    """base_bgr: ภาพพื้น+ฉากไกล (ไม่มีวัตถุ)  objs: รายการจาก dets (มี col = สี BGR เฉลี่ยของวัตถุ)"""
    img = base_bgr.copy()
    light = np.array([0.3, -0.5, 0.8]); light /= np.linalg.norm(light)
    quads = [(0, 1, 5, 4), (1, 2, 6, 5), (2, 3, 7, 6), (3, 0, 4, 7), (4, 5, 6, 7)]
    items = []
    for o in objs:
        w, l, h = DIMS[o["cls"]]; cx, cy = box_center(o)
        zc = float(chase_project(np.array([cx, cy, h / 2]))[2])
        if zc < 1.0: continue
        items.append((zc, o, (cx, cy, w, l, h)))
    z_ego = float(chase_project(np.array([0, 0, 0.8]))[2])
    def paint(o, cx, cy, w, l, h):
        col = np.array(o.get("col", (190, 190, 190)), float)
        for part, (x0, y0, z0, z1, tx, ty, c) in enumerate(((w / 2, l / 2, 0.25 if o["cls"] in ("car", "truck", "bus") else 0.0, h * (0.62 if o["cls"] == "car" else 1.0), 0.04, 0.05, col),
                                                           (w / 2 - 0.08, l / 2 * 0.55, h * 0.62, h, 0.14, 0.35, col * 0.35))):
            if part == 1 and o["cls"] != "car": break
            b = [(-x0, -y0, z0), (x0, -y0, z0), (x0, y0, z0), (-x0, y0, z0)]
            t = [(-x0 + tx, -y0 + ty, z1), (x0 - tx, -y0 + ty, z1), (x0 - tx, y0 - ty, z1), (-x0 + tx, y0 - ty, z1)]
            V = np.array(b + t, float) + [cx, cy - (0.15 * l if part == 1 else 0), 0]
            faces = []
            for q in quads:
                P = V[list(q)]
                n = np.cross(P[1] - P[0], P[2] - P[0]); n /= np.linalg.norm(n) + 1e-9
                if n @ (P.mean(0) - V.mean(0)) < 0: n = -n
                if n @ (CH_POS - P.mean(0)) <= 0: continue
                u, v, z = chase_project(P)
                if z.min() < 0.3: continue
                faces.append((z.mean(), np.stack([u, v], -1), tuple(int(x) for x in np.clip(c * (0.5 + 0.5 * max(n @ light, 0)), 0, 255))))
            for _, uv, cc in sorted(faces, key=lambda a: -a[0]):
                cv2.fillPoly(img, [np.int32(np.clip(uv, -4000, 4000))], cc, cv2.LINE_AA)
    for zc, o, d in sorted(items, key=lambda a: -a[0]):
        if zc >= z_ego: paint(o, *d)
    a = spr_a[..., None].astype(np.float32) / 255
    img[:] = (img * (1 - a) + spr * a).astype(np.uint8)
    for zc, o, d in sorted(items, key=lambda a: -a[0]):
        if zc < z_ego: paint(o, *d)
    return img
