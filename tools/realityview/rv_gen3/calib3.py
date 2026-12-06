"""
รอบ 3 — คาลิเบรตเองจากคลิปที่มี (ไม่ต้องมีแผ่นเป้า)
หลักการ: จุดบนพื้นเดียวกันที่สองกล้องเห็นพร้อมกัน (มุมรถทั้งสี่) ต้องมีลวดลายตรงกันเมื่อฉายลงระนาบพื้น (IPM)
  ปรับ yaw/pitch/roll/ความสูง ของทั้ง 4 กล้อง + f, K1 ของเลนส์ ให้ลวดลายพื้นในเขตซ้อนตรงกันที่สุด (Adam บน GPU, หยาบ→ละเอียด)
  ใช้เฉพาะพิกเซลที่ SegFormer บอกว่าเป็นพื้น และมี prior ดึงเข้าหาค่าเริ่มต้น (กันพารามิเตอร์ที่ข้อมูลไม่บอกไหลออก)
  ความไม่แน่นอน = ส่วนเบี่ยงเบนของผลจากการแบ่งเฟรมเป็น 4 ชุดไม่ซ้ำกัน
ตรวจผลบนเฟรมที่ไม่ได้ใช้ปรับ: (a) NCC ของลวดลายในเขตซ้อน (b) วัตถุเดียวกันที่สองกล้องเห็น ห่างกันกี่เมตร (c) ความสูงรถที่คำนวณย้อนจากกรอบ
ใช้:  python calib3.py <clips_dir> <out_json> [yolo.pt]
"""
import glob, json, os, sys
import numpy as np, cv2, torch, torch.nn.functional as F
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "rv_gen2")); sys.path.insert(0, os.path.join(HERE, "..", "rv_gen"))
import rv2
from rv2 import geom, rv_geom

DEV = "cuda"
RES, XR, YR = 0.06, 9.0, 10.0
PRIOR = dict(ang=np.radians(4.0), h=0.20, f=12.0, k1=0.02)


def cam_R_t(yaw, pitch, roll):
    """เหมือน geom.cam_R แต่เป็น torch (หาอนุพันธ์ได้) — ตรวจกับ geom.cam_R ใน self-test ด้านล่าง"""
    cy, sy, cp, sp, cr, sr = torch.cos(yaw), torch.sin(yaw), torch.cos(pitch), torch.sin(pitch), torch.cos(roll), torch.sin(roll)
    fwd = torch.stack([sy * cp, cy * cp, -sp]); right = torch.stack([cy, -sy, torch.zeros_like(cy)])
    down = torch.cross(fwd, right, dim=0)
    x = cr * right + sr * down; y = -sr * right + cr * down
    return torch.stack([x, y, fwd], 1)


def pack(cams, f, k1):
    return torch.tensor([[np.radians(cams[c]["yaw"]), np.radians(cams[c]["pitch"]), np.radians(cams[c].get("roll", 0.0)), cams[c]["pos"][2]] for c in geom.ORDER] , dtype=torch.float32, device=DEV), \
           torch.tensor([f, k1], dtype=torch.float32, device=DEV)


def project_t(P, p, lens, xy):
    """P (H,W,3) พิกัดรถ → grid (4,H,W,2) ของภาพตาปลา + theta + az สัมพัทธ์"""
    grids, ths, azs = [], [], []
    for i in range(4):
        pos = torch.cat([xy[i], p[i, 3:4]])
        d = P - pos
        pc = d @ cam_R_t(p[i, 0], p[i, 1], p[i, 2])
        rho = torch.hypot(pc[..., 0], pc[..., 1]).clamp(min=1e-6); th = torch.atan2(rho, pc[..., 2])
        s = lens[0] * (th + lens[1] * th ** 3) / rho
        grids.append(torch.stack([2 * (geom.SEG_W / 2 + s * pc[..., 0]) / (geom.SEG_W - 1) - 1, 2 * (geom.SEG_H / 2 + s * pc[..., 1]) / (geom.SEG_H - 1) - 1], -1))
        ths.append(th); azs.append(torch.atan2(d[..., 0], d[..., 1]))
    return torch.stack(grids), torch.stack(ths), torch.stack(azs)


def feat(img, k):
    """ลวดลายที่ทนต่อความสว่างต่างกันของแต่ละกล้อง: ลบค่าเฉลี่ยท้องถิ่น หารด้วยความแปรท้องถิ่น"""
    m = F.avg_pool2d(img, k, 1, k // 2); d = img - m
    return d / (F.avg_pool2d(d * d, k, 1, k // 2).sqrt() + 0.02)


class Data:
    def __init__(self, clips, frames):
        self.S = rv2.Stage2(DEV); G = self.S.G
        xs = torch.arange(-XR, XR, RES, device=DEV) + RES / 2; ys = torch.arange(YR, -YR, -RES, device=DEV) - RES / 2
        Y, X = torch.meshgrid(ys, xs, indexing="ij")
        self.P = torch.stack([X, Y, torch.zeros_like(X)], -1)
        self.near = (X.abs() < geom.CAR_W / 2 + 0.25) & (Y.abs() < geom.CAR_L / 2 + 0.25)
        self.rad = torch.hypot(X, Y)
        self.xy = torch.tensor([geom.CAMS[c]["pos"][:2] for c in geom.ORDER], dtype=torch.float32, device=DEV)
        self.yaw0 = torch.tensor(np.radians([rv_geom.NOMINAL_YAW[c] for c in geom.ORDER]), dtype=torch.float32, device=DEV)
        self.rawvalid = self.S.rawvalid
        raws, gms, self.meta, self.cells = [], [], [], []
        for cp in clips:
            cap = cv2.VideoCapture(cp)
            for fi in frames:
                cap.set(cv2.CAP_PROP_POS_FRAMES, fi); ok, g = cap.read()
                if not ok: continue
                cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).to(DEV)
                v, raw = G.views(cells); ground, _ = self.S.segment(v)
                gray = (raw * torch.tensor([0.299, 0.587, 0.114], device=DEV).view(1, 3, 1, 1)).sum(1, keepdim=True) ** 0.5
                raws.append(F.avg_pool2d(gray, 3, 1, 1).half())
                # หน้ากากพื้นใน BEV (ฉายด้วยคาลิเบรตเริ่มต้น)
                gm = []
                for i in range(4):
                    d = self.P - G.pos[i]
                    az = torch.atan2(d[..., 0], d[..., 1]) - self.yaw0[i]; az = torch.atan2(torch.sin(az), torch.cos(az))
                    el = torch.atan2(d[..., 2], torch.hypot(d[..., 0], d[..., 1]))
                    vg = torch.stack([az / rv_geom.AZ, 2 * (rv_geom.EL_TOP - el) / (rv_geom.EL_TOP - rv_geom.EL_BOT) - 1], -1)
                    gm.append(F.grid_sample((ground[i] & G.valid_in[i])[None, None].float(), vg[None], mode="bilinear", padding_mode="zeros", align_corners=False)[0, 0] > 0.9)
                gms.append(torch.stack(gm)); self.meta.append((os.path.basename(cp), fi)); self.cells.append(cells.cpu())
        self.raw = torch.stack(raws); self.gm = torch.stack(gms)                             # (N,4,1,480,768), (N,4,Hb,Wb)
        print("frames", len(self.raw), flush=True)

    def bev(self, idx, p, lens):
        grid, th, az = project_t(self.P, p, lens, self.xy)
        azo = az - self.yaw0.view(4, 1, 1); azo = torch.atan2(torch.sin(azo), torch.cos(azo))
        ok = (th < geom.THETA_MAX - 0.05) & (grid.abs() < 0.98).all(-1) & ~self.near & (self.rad < 8.5)
        side = (torch.arange(4, device=DEV) >= 2).view(4, 1, 1)
        ok = ok & ~(side & (azo.abs() > np.radians(rv_geom.SIDE_AZ - 3))) & (azo.abs() < np.radians(84))
        n = len(idx)
        img = F.grid_sample(self.raw[idx].float().flatten(0, 1), grid.repeat(n, 1, 1, 1), mode="bilinear", align_corners=True).view(n, 4, *grid.shape[1:3])
        val = F.grid_sample(self.rawvalid, grid, mode="nearest", align_corners=True)[:, 0] > 0.5
        return img, (ok & val)[None] & self.gm[idx]

    def loss(self, idx, p, lens, k, stat=False):
        img, m = self.bev(idx, p, lens)
        f = feat(img, k); tot = 0.0; ncc = []
        for a, b in ((0, 2), (0, 3), (1, 2), (1, 3)):
            w = (m[:, a] & m[:, b]).float(); w = -F.max_pool2d(-w[:, None], 5, 1, 2)[:, 0]
            d = f[:, a] - f[:, b]
            tot = tot + (torch.sqrt(d * d + 0.05) * w).sum() / w.sum().clamp(min=1)
            if stat:
                wa = w.sum().clamp(min=1); ma, mb = (f[:, a] * w).sum() / wa, (f[:, b] * w).sum() / wa
                ncc.append(float(((f[:, a] - ma) * (f[:, b] - mb) * w).sum() / (((f[:, a] - ma) ** 2 * w).sum().sqrt() * ((f[:, b] - mb) ** 2 * w).sum().sqrt() + 1e-9)))
        return (tot / 4, ncc) if stat else tot / 4

    def fit(self, idx, p0, l0, iters=(140, 140, 120), ks=(31, 17, 9)):
        dp = torch.zeros_like(p0, requires_grad=True); dl = torch.zeros_like(l0, requires_grad=True)
        sp = torch.tensor([PRIOR["ang"]] * 3 + [PRIOR["h"]], device=DEV, dtype=torch.float32); sl = torch.tensor([PRIOR["f"], PRIOR["k1"]], device=DEV, dtype=torch.float32)
        opt = torch.optim.Adam([dp, dl], lr=0.03)                                           # ปรับในหน่วย "จำนวนเท่าของ prior"
        g = torch.Generator(device="cpu").manual_seed(0)
        for it, k in zip(iters, ks):
            for _ in range(it):
                b = [idx[j] for j in torch.randperm(len(idx), generator=g)[:8].tolist()]
                L = self.loss(b, p0 + dp * sp, l0 + dl * sl, k) + 0.004 * ((dp ** 2).mean() + (dl ** 2).mean())
                opt.zero_grad(); L.backward(); opt.step()
        return (p0 + dp * sp).detach(), (l0 + dl * sl).detach()


def unproject(uv, cam_i, p, lens, xy):
    """พิกเซลตาปลา (n,2) → จุดตัดพื้น (n,2) + ทิศรังสี  (numpy)"""
    f, k1 = lens
    x, y = uv[:, 0] - geom.SEG_W / 2, uv[:, 1] - geom.SEG_H / 2
    r = np.hypot(x, y); th = r / f
    for _ in range(8): th = th - (f * (th + k1 * th ** 3) - r) / (f * (1 + 3 * k1 * th ** 2))
    dc = np.stack([np.sin(th) * x / np.maximum(r, 1e-9), np.sin(th) * y / np.maximum(r, 1e-9), np.cos(th)], -1)
    R = cam_R_t(*[torch.tensor(float(v)) for v in p[cam_i, :3]]).numpy()
    d = dc @ R.T; pos = np.array([xy[cam_i, 0], xy[cam_i, 1], p[cam_i, 3]])
    t = np.where(d[:, 2] < -1e-3, -pos[2] / np.minimum(d[:, 2], -1e-3), np.nan)
    return pos[None, :2] + d[:, :2] * t[:, None], d, pos


def object_checks(D, idx, yolo, calibs):
    """(b) ระยะห่างของวัตถุเดียวกันที่สองกล้องเห็น  (c) ความสูงรถที่คำนวณย้อนจากกรอบ — ต่อคาลิเบรตแต่ละชุด"""
    G = D.S.G; grid = G.grid.cpu().numpy()                                                  # ภาพเสมือน → พิกัดตาปลา (คาลิเบรตเริ่มต้น)
    to_raw = lambda ci, x, y: ((grid[ci, int(np.clip(y, 0, rv_geom.VH - 1)), int(np.clip(x, 0, rv_geom.VW - 1))] + 1) / 2 * [geom.SEG_W - 1, geom.SEG_H - 1])
    dets = []
    for k in idx:
        v, _ = G.views(D.cells[k].to(DEV))
        vb = (v.clamp(0, 1).permute(0, 2, 3, 1).flip(-1) * 255).byte().cpu().numpy()
        res = yolo.predict([cv2.resize(x, (640, 380)) for x in vb], imgsz=640, conf=0.45, classes=[2, 5, 7], verbose=False, device=0)
        for ci, r in enumerate(res):
            for b in r.boxes:
                x1, y1, x2, y2 = b.xyxy[0].cpu().numpy() * np.array([rv_geom.VW / 640, rv_geom.VH / 380] * 2)
                full = x1 > 6 and x2 < rv_geom.VW - 6 and y1 > 4 and y2 < rv_geom.VH - 30
                dets.append((k, ci, int(b.cls), to_raw(ci, (x1 + x2) / 2, y2), to_raw(ci, (x1 + x2) / 2, y1), full))
    out = {}
    for name, (p, lens) in calibs.items():
        pn, ln, xy = p.cpu().numpy(), lens.cpu().numpy(), D.xy.cpu().numpy()
        pts = []
        for k, ci, cls, bot, top, full in dets:
            g, _, pos = unproject(bot[None], ci, pn, ln, xy); _, dt, _ = unproject(top[None], ci, pn, ln, xy)
            if not np.isfinite(g).all(): continue
            rng = np.hypot(*(g[0] - pos[:2])); h = pos[2] + rng * dt[0, 2] / max(np.hypot(dt[0, 0], dt[0, 1]), 1e-6)
            pts.append((k, ci, cls, g[0], rng, h, full))
        pair = [np.hypot(*(a[3] - b[3])) for i, a in enumerate(pts) for b in pts[i + 1:] if a[0] == b[0] and a[1] != b[1] and (a[1] < 2) != (b[1] < 2) and np.hypot(*(a[3] - b[3])) < 4.0
                and max(np.hypot(*a[3]), np.hypot(*b[3])) < 12]
        hs = [q[5] for q in pts if q[2] == 2 and q[6] and 3 < q[4] < 15]
        out[name] = dict(pairs=len(pair), pair_median_m=round(float(np.median(pair)), 2) if pair else None, pair_p75_m=round(float(np.percentile(pair, 75)), 2) if pair else None,
                         car_n=len(hs), car_height_median_m=round(float(np.median(hs)), 2) if hs else None, car_height_iqr_m=round(float(np.subtract(*np.percentile(hs, [75, 25]))), 2) if hs else None)
    return out


def main():
    clips = sorted(glob.glob(os.path.join(sys.argv[1], "cam_*.mp4"))); outp = sys.argv[2]
    # self-test: cam_R_t ต้องตรงกับ geom.cam_R
    for c in geom.ORDER:
        k = geom.CAMS[c]; a = geom.cam_R(**k); b = cam_R_t(*[torch.tensor(np.radians(k.get(n, 0.0)), dtype=torch.float64) for n in ("yaw", "pitch", "roll")]).numpy()
        assert np.abs(a - b).max() < 1e-6, (c, a, b)
    D = Data(clips, [30, 65, 100, 135, 170, 205, 240, 275])
    N = len(D.raw); fr = np.array([m[1] for m in D.meta])
    train = [i for i in range(N) if fr[i] in (30, 100, 170, 240)]; test = [i for i in range(N) if i not in train]
    p0, l0 = pack(geom.CAMS, geom.F_FISH, geom.K1)
    with torch.no_grad(): base = D.loss(test, p0, l0, 9, stat=True)
    p1, l1 = D.fit(train, p0, l0)
    with torch.no_grad(): new = D.loss(test, p1, l1, 9, stat=True)
    folds = [D.fit(train[k::4], p0, l0) for k in range(4)]
    sd_p = torch.stack([f[0] for f in folds]).std(0).cpu().numpy(); sd_l = torch.stack([f[1] for f in folds]).std(0).cpu().numpy()
    res = dict(method="cross-camera ground-texture consistency (IPM overlap), Adam, prior-regularised", train_frames=len(train), test_frames=len(test),
               overlap_loss=dict(before=round(float(base[0]), 4), after=round(float(new[0]), 4)),
               overlap_ncc=dict(pairs=["front-left", "front-right", "rear-left", "rear-right"], before=[round(x, 3) for x in base[1]], after=[round(x, 3) for x in new[1]]),
               lens=dict(F_FISH=dict(before=float(l0[0]), after=round(float(l1[0]), 2), sd=round(float(sd_l[0]), 2)), K1=dict(before=float(l0[1]), after=round(float(l1[1]), 4), sd=round(float(sd_l[1]), 4))), cams={})
    P0, P1 = p0.cpu().numpy(), p1.cpu().numpy()
    for i, c in enumerate(geom.ORDER):
        res["cams"][c] = {n: dict(before=round(float(np.degrees(P0[i, j]) if j < 3 else P0[i, j]), 2), after=round(float(np.degrees(P1[i, j]) if j < 3 else P1[i, j]), 2),
                                  sd=round(float(np.degrees(sd_p[i, j]) if j < 3 else sd_p[i, j]), 2)) for j, n in enumerate(("yaw_deg", "pitch_deg", "roll_deg", "height_m"))}
    if len(sys.argv) > 3:
        from ultralytics import YOLO
        res["object_checks"] = object_checks(D, test, YOLO(sys.argv[3]), {"before": (p0, l0), "after": (p1, l1)})
    json.dump(res, open(outp, "w"), indent=1)
    print(json.dumps(res, indent=1))
    # ภาพ BEV ก่อน/หลัง (เฟรมทดสอบ 1 เฟรม) ไว้ดูด้วยตา
    with torch.no_grad():
        k = [i for i in test if "181013" in D.meta[i][0]][:1] or test[:1]
        vis = []
        for p, l in ((p0, l0), (p1, l1)):
            img, m = D.bev(k, p, l); w = m.float()
            vis.append(((img * w).sum(1) / w.sum(1).clamp(min=1))[0].cpu().numpy())
        cv2.imwrite(os.path.splitext(outp)[0] + "_bev.jpg", (np.hstack(vis).clip(0, 1) * 255).astype(np.uint8))


if __name__ == "__main__":
    main()
