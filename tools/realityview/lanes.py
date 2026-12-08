"""
Lane-line detection for Reality View (PC-side prototype, opt-in: run3.py --lanes)

Pipeline (front camera; rear camera uses the same code with a mirrored BEV window):
  1. fisheye cell (768x480) -> metric ground-plane BEV (X right, Y forward from car centre, metres) using the same camera model
     + calib3.json that Reality View uses (geom.project)   -- this is the "undistort/rectify" step
  2. classical paint detector in the BEV: lateral ridge filter on luminance (white) and Lab-b* (yellow), locally normalised
     -> connected components filtered by metric length/width/orientation
  3. RANSAC grouping of components into lines x = a + b*t + c*t^2 (t = distance along the driving direction, metres)
  4. optional learned assist: YOLOPv2 lane-seg / HybridNets (BDD100K) mask, warped to the same BEV and handled as 'edge' candidates
  5. temporal tracking (EMA of polynomial coefficients, hit/miss), ego lane = nearest line each side of the car,
     lateral offset from lane centre + lane width (metres), confidence flag
Everything here is additive: nothing in rv3.py / run3.py default behaviour changes unless --lanes is given.
"""
import json, os, sys, time
import numpy as np, cv2

HERE = os.path.dirname(os.path.abspath(__file__))
for sub in ("rv_gen", "rv_gen2", "rv_gen3"):
    p = os.path.join(HERE, sub)
    if p not in sys.path: sys.path.insert(0, p)
import geom                                    # same module object that rv2/rv3 use (calibration is applied in-memory)
import rv_geom

REPO = os.path.abspath(os.path.join(HERE, "..", ".."))
MODEL_DIR = os.path.join(REPO, "_build", "models", "lanes")

BEV_X = 6.0                                    # lateral half-window (m)
BEV_DX = 0.04                                  # m / px laterally
BEV_DY = 0.06                                  # m / px along the road
Y_NEAR, Y_FAR = 2.4, 13.0                      # distance window measured from car centre (m)
BLOB = ((400, 207), (30, 42))                  # smudge on the front lens (same constant as rv3.BLOB)
YB_THR = 0.004                                 # mean Lab-b* ridge above which a line is called yellow
COLORS = {"white": (255, 255, 255), "yellow": (0, 215, 255), "edge": (255, 160, 60)}


# ============================================================== geometry
class Rig:
    """Per-camera ground-plane BEV maps (built AFTER the calibration has been applied to geom)."""

    def __init__(self, cam="front"):
        self.cam = cam; sgn = 1.0 if cam == "front" else -1.0; self.sgn = sgn
        xs = np.arange(-BEV_X, BEV_X, BEV_DX) + BEV_DX / 2                        # left -> right
        ts = np.arange(Y_FAR, Y_NEAR, -BEV_DY) - BEV_DY / 2                       # far (top row) -> near (bottom row), distance
        self.xs, self.ts = xs, ts; self.W, self.H = len(xs), len(ts)
        X, T = np.meshgrid(xs, ts)
        P = np.stack([X, sgn * T, np.zeros_like(X)], -1)
        u, v, ok, th = geom.project(P, cam)
        m = rv_geom.ego_mask_raw(cam).astype(np.float32)                         # 1 = not car body
        yy, xx = np.mgrid[0:geom.SEG_H, 0:geom.SEG_W]
        # NOTE: rv3.BLOB (lens smudge) is deliberately NOT masked here: it projects onto a wedge straight ahead = the ego lane itself
        m = cv2.erode(m, np.ones((9, 9), np.uint8))
        self.mapx, self.mapy = u.astype(np.float32), v.astype(np.float32)
        self.valid = (cv2.remap(m, self.mapx, self.mapy, cv2.INTER_LINEAR) > 0.99) & ok & (th < np.radians(78))
        self.valid_f = cv2.erode(self.valid.astype(np.uint8), np.ones((7, 7), np.uint8)).astype(bool)
        # pinhole 'rectified' view of the same camera (for learned models + display)
        self.RW, self.RH, self.RFN = 768, 432, 270.0
        self.rmx, self.rmy = geom.undist_map(self.RW, self.RH, self.RFN)
        # BEV -> rectified-pinhole pixel coords (to warp learned masks into the BEV)
        c = geom.CAMS[cam]; Rm = geom.cam_R(**c)
        pc = (P - np.array(c["pos"])) @ Rm
        z = np.maximum(pc[..., 2], 1e-6)
        self.pmx = (self.RW / 2 + self.RFN * pc[..., 0] / z).astype(np.float32)
        self.pmy = (self.RH / 2 + self.RFN * pc[..., 1] / z).astype(np.float32)
        self.pvalid = (pc[..., 2] > 0.05) & (self.pmx >= 0) & (self.pmx < self.RW) & (self.pmy >= 0) & (self.pmy < self.RH)

        self._build_semi(cam, sgn)

    def _build_semi(self, cam, sgn):
        """'Row-native BEV': rows = rectified-image rows (no vertical resampling), columns = lateral metres at that row's ground depth.
        Lines parallel to the car are vertical streaks of constant width; far-field resolution is the camera's own (a true BEV smears it)."""
        c = geom.CAMS[cam]; Rm = geom.cam_R(**c); pos = np.array(c["pos"]); fn = self.RFN
        vs = np.arange(0, self.RH * 2) + 0.5
        ray = np.stack([np.zeros_like(vs), (vs - self.RH / 2) / fn, np.ones_like(vs)], -1) @ Rm.T
        s_ = np.where(ray[:, 2] < -1e-4, -pos[2] / np.minimum(ray[:, 2], -1e-6), np.inf)          # camera-frame depth of the ground point of each row
        Pc = np.stack([np.zeros_like(vs), (vs - self.RH / 2) / fn * s_, s_], -1); Pe = pos + Pc @ Rm.T
        T = sgn * Pe[:, 1]; keep = np.isfinite(s_) & (T >= Y_NEAR) & (T <= Y_FAR)
        vs, s_ = vs[keep], s_[keep]
        self.sb_v = vs; self.SBH = len(vs); self.SBW = int(2 * BEV_X / BEV_DX)
        k = (np.arange(self.SBW) - self.SBW / 2 + 0.5) * BEV_DX                                    # camera-frame lateral metres
        xc = np.broadcast_to(k[None, :], (self.SBH, self.SBW)); zc = np.broadcast_to(s_[:, None], xc.shape)
        yc = np.broadcast_to(((vs - self.RH / 2) / fn * s_)[:, None], xc.shape)
        Pc = np.stack([xc, yc, zc], -1); Pe = pos + Pc @ Rm.T
        self.sbX, self.sbT = Pe[..., 0], sgn * Pe[..., 1]
        u, v, ok, th = geom.project(Pe, cam)
        self.sb_mapx, self.sb_mapy = u.astype(np.float32), v.astype(np.float32)
        m = rv_geom.ego_mask_raw(cam).astype(np.float32); m = cv2.erode(m, np.ones((9, 9), np.uint8))
        self.sb_valid = (cv2.remap(m, self.sb_mapx, self.sb_mapy, cv2.INTER_LINEAR) > 0.99) & ok & (th < np.radians(78))
        if cam == "front":                                                                       # lens smudge (rv3.BLOB) also makes a bright halo: exclude it (and its halo) from paint detection
            blob = (((self.sb_mapx - BLOB[0][0]) / (BLOB[1][0] * 1.8)) ** 2 + ((self.sb_mapy - BLOB[0][1]) / (BLOB[1][1] * 1.5)) ** 2) < 1
            self.sb_blob = blob
        else: self.sb_blob = np.zeros_like(self.sb_valid)
        self.sb_valid_f = cv2.erode(self.sb_valid.astype(np.uint8), np.ones((7, 7), np.uint8)).astype(bool)
        ru, rv_, rok = self.ground_to_rect(self.sbX, sgn * self.sbT)
        self.sb_rx, self.sb_ry = ru.astype(np.float32), rv_.astype(np.float32)
        self.sb_rvalid = rok & (ru >= 0) & (ru < self.RW) & (rv_ >= 0) & (rv_ < self.RH)

    def semi(self, cell_bgr):
        return cv2.remap(cell_bgr, self.sb_mapx, self.sb_mapy, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT)

    def semi_from_rect(self, rect_img):
        return cv2.remap(rect_img, self.sb_rx, self.sb_ry, cv2.INTER_LINEAR)

    def px_to_xt(self, cols, rows):
        r = np.asarray(rows).astype(int); c = np.asarray(cols).astype(int)
        return self.sbX[r, c], self.sbT[r, c]

    def bev(self, cell_bgr):
        return cv2.remap(cell_bgr, self.mapx, self.mapy, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT)

    def rect(self, cell_bgr):
        return cv2.remap(cell_bgr, self.rmx, self.rmy, cv2.INTER_LINEAR)

    # ground (X, Y) metres -> pixel in the rectified pinhole image
    def ground_to_rect(self, X, Y):
        c = geom.CAMS[self.cam]; Rm = geom.cam_R(**c)
        P = np.stack([np.asarray(X, float), np.asarray(Y, float), np.zeros(np.shape(X))], -1)
        pc = (P - np.array(c["pos"])) @ Rm
        z = np.maximum(pc[..., 2], 1e-6)
        return self.RW / 2 + self.RFN * pc[..., 0] / z, self.RH / 2 + self.RFN * pc[..., 1] / z, pc[..., 2] > 0.05

    def ground_to_cell(self, X, Y):
        P = np.stack([np.asarray(X, float), np.asarray(Y, float), np.zeros(np.shape(X))], -1)
        u, v, ok, _ = geom.project(P, self.cam)
        return u, v, ok

    def px_to_ground(self, col, row):
        """BEV pixel coords (float arrays) -> (x, t) in metres (t = distance along driving direction)."""
        return -BEV_X + (np.asarray(col) + 0.5) * BEV_DX, Y_FAR - (np.asarray(row) + 0.5) * BEV_DY

    def ground_to_px(self, x, t):
        return (np.asarray(x) + BEV_X) / BEV_DX - 0.5, (Y_FAR - np.asarray(t)) / BEV_DY - 0.5


# ============================================================== classical paint detector
def _ridge_lateral(img, cw_m):
    """symmetric ridge: min(centre - left side, centre - right side). A step edge (shadow/curb boundary) gives ~0, a thin stripe gives > 0."""
    cw = max(int(round(cw_m / BEV_DX)), 2); off = cw // 2 + 2; bw = max(int(round(0.14 / BEV_DX)), 3)
    kc = np.ones((1, cw), np.float32) / cw; kb = np.ones((1, bw), np.float32) / bw
    c = cv2.filter2D(img, cv2.CV_32F, kc, borderType=cv2.BORDER_REFLECT)
    side = cv2.filter2D(img, cv2.CV_32F, kb, borderType=cv2.BORDER_REFLECT)
    def shift(a, dx): return np.roll(a, dx, axis=1)
    left = shift(side, off + bw // 2 + cw // 2); right = shift(side, -(off + bw // 2 + cw // 2))
    return np.minimum(c - left, c - right)


def _local_sd(x, valid, win=61):
    v = valid.astype(np.float32)
    n = cv2.boxFilter(v, -1, (win, win), normalize=True).clip(1e-3)
    m = cv2.boxFilter(x * v, -1, (win, win), normalize=True) / n
    s = cv2.boxFilter((x * x) * v, -1, (win, win), normalize=True) / n - m * m
    return np.sqrt(np.maximum(s, 0))


class PaintDetector:
    """Returns (mask uint8, class_map float: >0 yellow-ish, <0 white-ish, response float) in BEV pixels."""

    def __init__(self, sig_m=(0.10, 0.18), z_thr=3.0, z_hi=6.0, min_contrast=0.015, min_len_m=0.9, max_w_m=0.55, max_angle=40.0):
        self.sig_px = list(sig_m); self.z_thr, self.z_hi, self.min_contrast = z_thr, z_hi, min_contrast
        self.min_len, self.max_w, self.max_angle = min_len_m, max_w_m, max_angle

    def respond(self, bev_bgr, valid, gate=None):
        lab = cv2.cvtColor(bev_bgr, cv2.COLOR_BGR2LAB).astype(np.float32)
        L = lab[..., 0] / 255.0; B = (lab[..., 2] - 128.0) / 255.0                # b*: + yellow
        vf = valid.astype(np.float32)
        # fill invalid with local mean so the filters do not ring on the border
        def fill(x):
            n = cv2.boxFilter(vf, -1, (41, 41), normalize=True).clip(1e-3)
            mu = cv2.boxFilter(x * vf, -1, (41, 41), normalize=True) / n
            return np.where(valid, x, mu)
        Lf, Bf = fill(L), fill(B)
        rl = np.max([_ridge_lateral(Lf, s) for s in self.sig_px], 0)
        rb = np.max([_ridge_lateral(Bf, s) for s in self.sig_px], 0)
        vv = cv2.erode(vf, np.ones((9, 9), np.uint8)) > 0
        def rsig(x, floor):                                                       # robust global noise level of a ridge map
            v = x[vv]; return max(1.4826 * float(np.median(np.abs(v - np.median(v)))), floor) if v.size else floor
        zl = rl / rsig(rl, 0.004); zb = rb / rsig(rb, 0.0015)
        mean_L = float(L[valid].mean()) if valid.any() else 0.0
        cl = max(self.min_contrast * (0.4 + mean_L * 2.0), 0.01)                  # contrast floor scales with scene brightness
        def hyst(strong, weak):                                                   # hysteresis: weak pixels survive only if connected to strong ones
            n, lab = cv2.connectedComponents(weak.astype(np.uint8), connectivity=8)
            if n <= 1: return np.zeros_like(weak)
            keep = np.zeros(n, bool); keep[np.unique(lab[strong & weak])] = True; keep[0] = False
            return keep[lab]
        white = hyst((zl > self.z_hi) & (rl > cl), (zl > self.z_thr) & (rl > cl * 0.5))
        yellow = hyst((zb > self.z_hi) & (rb > 0.006), (zb > self.z_thr) & (rb > 0.003)) if mean_L > 0.30 else np.zeros_like(white)   # night colour casts (sodium lamps, glare) make b* meaningless
        mask = (white | yellow) & vv
        if gate is not None: mask &= gate
        return mask.astype(np.uint8), rb, np.maximum(zl, zb)                      # 2nd output = b* ridge strength (for colour classification)

    def components(self, mask, cls, resp, rig):
        """connected components -> list of dict(x, t, w, cls, score, len) in metres."""
        m = cv2.morphologyEx(mask, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_RECT, (3, 3)))
        n, lab, st, cen = cv2.connectedComponentsWithStats(m, connectivity=8)
        out = []
        for i in range(1, n):
            area = st[i, cv2.CC_STAT_AREA]
            if area < 12: continue
            ys, xs = np.nonzero(lab[st[i, 1]:st[i, 1] + st[i, 3], st[i, 0]:st[i, 0] + st[i, 2]] == i)
            ys = ys + st[i, 1]; xs = xs + st[i, 0]
            x, t = rig.px_to_xt(xs, ys)
            pts = np.stack([x, t], 1); mu = pts.mean(0); u, s, vt = np.linalg.svd(pts - mu, full_matrices=False)
            length = np.ptp(pts @ vt[0])                                             # extent along principal axis
            width = np.ptp(pts @ vt[1]) if len(vt) > 1 else 0.0
            d = vt[0] if vt[0][1] >= 0 else -vt[0]                                   # direction pointing away from car
            ang = np.degrees(np.arctan2(abs(d[0]), abs(d[1])))                      # 0 = parallel to driving direction
            if length < self.min_len or width > self.max_w or ang > self.max_angle: continue
            if length < 2.5 * max(width, 0.08): continue                              # must be elongated
            w = np.clip(resp[ys, xs], 0, 12)
            out.append(dict(x=float(mu[0]), t=float(mu[1]), pts=pts, ang=float(ang), len=float(length), wid=float(width),
                            yellow=float(np.clip(cls[ys, xs], -0.05, 0.1).mean()), score=float(w.mean()), n=int(len(pts))))
        return out


# ============================================================== polynomial grouping
def fit_poly(pts, w=None, order=2):
    t = pts[:, 1]; t0 = 6.0
    A = np.stack([np.ones_like(t), (t - t0), (t - t0) ** 2][:order + 1], 1)
    W = np.ones_like(t) if w is None else w
    sol, *_ = np.linalg.lstsq(A * W[:, None], pts[:, 0] * W, rcond=None)
    return np.pad(sol, (0, 3 - len(sol)))                                        # (a, b, c) around t0


def poly_x(p, t):
    d = np.asarray(t) - 6.0
    return p[0] + p[1] * d + p[2] * d * d


def group_lines(comps, max_lines=6, tol=0.22):
    """RANSAC-ish grouping of components into curves x(t). Each comp is a set of metric points."""
    left = list(range(len(comps))); lines = []
    order = sorted(left, key=lambda i: -(comps[i]["len"] * comps[i]["score"]))
    used = set()
    for si in order:
        if si in used or len(lines) >= max_lines: continue
        seed = comps[si]; members = [si]
        p = fit_poly(seed["pts"], order=1)
        for _ in range(2):
            cand = []
            for j in range(len(comps)):
                if j in used or j == si: continue
                r = np.abs(comps[j]["pts"][:, 0] - poly_x(p, comps[j]["pts"][:, 1]))
                if np.median(r) < tol + 0.01 * max(comps[j]["t"] - 6, 0): cand.append(j)
            members = [si] + cand
            pts = np.concatenate([comps[k]["pts"] for k in members])
            tr = np.ptp(pts[:, 1])
            p = fit_poly(pts, order=2 if tr > 7.0 else 1)
            # trim outliers
            r = np.abs(pts[:, 0] - poly_x(p, pts[:, 1])); keep = r < max(2.5 * np.median(r), 0.15)
            if keep.sum() > 8: p = fit_poly(pts[keep], order=2 if tr > 7.0 else 1)
        pts = np.concatenate([comps[k]["pts"] for k in members])
        res = np.abs(pts[:, 0] - poly_x(p, pts[:, 1]))
        inl = res < 0.25
        pts = pts[inl]
        if len(pts) < 12: continue
        t_lo, t_hi = float(pts[:, 1].min()), float(pts[:, 1].max())
        extent = t_hi - t_lo
        # coverage: fraction of 1 m bins between t_lo..t_hi that hold paint -> solid vs dashed
        bins = np.arange(t_lo, t_hi + 1.0, 1.0); occ = np.histogram(pts[:, 1], bins)[0] > 3 if len(bins) > 1 else np.array([True])
        cover = float(occ.mean()) if len(occ) else 1.0
        total = sum(comps[k]["len"] for k in members)
        yel = float(np.average([comps[k]["yellow"] for k in members], weights=[comps[k]["n"] for k in members]))   # mean b* ridge (+ = yellow)
        score = float(np.average([comps[k]["score"] for k in members], weights=[comps[k]["n"] for k in members]))
        if total < 1.8 or (extent < 1.8 and len(members) < 2): continue
        used.update(members)
        lines.append(dict(p=p, t_lo=t_lo, t_hi=t_hi, cover=cover, dashed=cover < 0.72, color="yellow" if yel > YB_THR else "white", yellow=yel,
                          score=score, len=float(total), extent=float(extent), n_comp=len(members), resid=float(np.sqrt(np.mean(res[inl] ** 2))),
                          src="paint", pts=pts))
    return lines


# ============================================================== learned assist (BDD100K lane-seg models)
class LearnedLanes:
    """kind = 'yolopv2' (TorchScript, lane-line mask) or 'hybridnets' (EfficientNet-B3, road + lane masks).
    Input is the rectified pinhole view (768x432); returns float lane mask (432x768) and optional drivable mask."""

    def __init__(self, kind="yolopv2", device="cuda", half=True):
        import torch
        self.torch, self.kind, self.dev, self.half = torch, kind, device, half
        if kind == "yolopv2":
            self.m = torch.jit.load(os.path.join(MODEL_DIR, "yolopv2.pt"), map_location=device).eval()
            if half: self.m = self.m.half()
        elif kind == "hybridnets":
            src = os.path.join(MODEL_DIR, "src_hybridnets"); deps = os.path.join(MODEL_DIR, "pydeps")
            saved = list(sys.path); sys.path[:0] = [deps, src]
            try:
                from backbone import HybridNetsBackbone
                from utils.utils import Params
                P = Params(os.path.join(src, "projects", "bdd100k.yml"))
            finally:
                sys.path[:] = saved
            w = torch.load(os.path.join(MODEL_DIR, "hybridnets.pth"), map_location=device)
            self.m = HybridNetsBackbone(compound_coef=3, num_classes=1, ratios=eval(P.anchors_ratios), scales=eval(P.anchors_scales), seg_classes=2, backbone_name=None, seg_mode="multiclass")
            self.m.load_state_dict(w); self.m = self.m.to(device).eval()
            if half: self.m = self.m.half()
            self.mean = torch.tensor(P.mean, device=device).view(1, 3, 1, 1); self.std = torch.tensor(P.std, device=device).view(1, 3, 1, 1)
        else: raise ValueError(kind)

    def __call__(self, rect_bgr):
        torch = self.torch
        x = np.full((384, 640, 3), 114, np.uint8); x[12:372] = cv2.resize(rect_bgr, (640, 360), interpolation=cv2.INTER_AREA)
        t = torch.from_numpy(np.ascontiguousarray(x[:, :, ::-1])).to(self.dev).permute(2, 0, 1)[None].float() / 255
        with torch.no_grad():
            if self.kind == "yolopv2":
                o = self.m(t.half() if self.half else t)
                lane = o[2][0, 0, 12:372].float(); road = o[1][0].argmax(0)[12:372] if o[1].shape[1] > 1 else (o[1][0, 0, 12:372] > 0.5)
                lane = lane.cpu().numpy(); road = road.cpu().numpy().astype(np.float32)
            else:
                t = (t - self.mean) / self.std
                seg = self.m(t.half() if self.half else t)[-1]
                a = seg.argmax(1)[0, 12:372].cpu().numpy(); lane = (a == 2).astype(np.float32); road = (a == 1).astype(np.float32)
        r = rect_bgr.shape[:2]
        return cv2.resize(lane, (r[1], r[0]), interpolation=cv2.INTER_LINEAR), cv2.resize(road, (r[1], r[0]), interpolation=cv2.INTER_NEAREST)


def lines_from_mask(mask_bev, rig, det, tag="edge"):
    """learned mask already warped to the BEV -> same component/grouping code as the paint detector."""
    cls = np.zeros(mask_bev.shape, np.float32); resp = mask_bev.astype(np.float32) * 6.0
    comps = det.components((mask_bev > 0).astype(np.uint8), cls, resp, rig)
    for c in comps: c["yellow"] = 0.0
    ls = group_lines(comps)
    for l in ls: l["src"] = tag; l["color"] = "edge" if tag == "edge" else l["color"]
    return ls


def merge_sources(paint, learned, tol=0.35):
    """a learned line that coincides with a paint line (<tol m over the common range) confirms it; otherwise it is kept as an 'edge' line."""
    out = [dict(l) for l in paint]
    for e in learned:
        hit = None
        for l in out:
            lo, hi = max(l["t_lo"], e["t_lo"]), min(l["t_hi"], e["t_hi"])
            if hi - lo < 1.5: continue
            tt = np.linspace(lo, hi, 12)
            if np.mean(np.abs(poly_x(l["p"], tt) - poly_x(e["p"], tt))) < tol: hit = l; break
        if hit is not None: hit["src"] = "paint+net"; hit["score"] *= 1.25
        else: out.append(e)
    return out


# ============================================================== ego lane + tracking
def x_at(l, t):
    """lateral position at distance t; outside the supported range extrapolate linearly (never quadratically)."""
    t = float(t)
    if l["t_lo"] <= t <= l["t_hi"]: return float(poly_x(l["p"], t))
    te = l["t_lo"] if t < l["t_lo"] else l["t_hi"]
    slope = float(l["p"][1] + 2 * l["p"][2] * (te - 6.0))
    return float(poly_x(l["p"], te) + slope * (t - te))


def line_conf(l):
    c = min(l["extent"] / 8.0, 1.0) * 0.45 + min(l["score"] / 8.0, 1.0) * 0.35 + (0.2 if l["src"] != "paint" else 0.1) * 1.0 + (0.1 if l.get("hits", 1) >= 3 else 0)
    if l["resid"] > 0.12: c *= 0.7
    return float(np.clip(c, 0, 1))


class LaneTracker:
    """EMA of polynomial coefficients per tracked line + ego-lane estimation with hysteresis on lane width."""

    def __init__(self, sgn=1.0, alpha=0.55, max_miss=8):
        self.tr, self.alpha, self.max_miss = [], alpha, max_miss
        self.width = None; self.off = None; self.nid = 0; self.sgn = sgn

    def reset(self): self.tr, self.width, self.off = [], None, None

    def update(self, lines, y_ref=5.0):
        for t in self.tr: t["matched"] = False
        for l in sorted(lines, key=lambda l: -l["score"]):
            xr = x_at(l, y_ref); best, bd = None, 0.55
            for t in self.tr:
                if t["matched"]: continue
                d = abs(x_at(t, y_ref) - xr)
                if d < bd: best, bd = t, d
            if best is None:
                self.nid += 1; l = dict(l); l.update(id=self.nid, hits=1, miss=0, matched=True); self.tr.append(l); continue
            a = self.alpha
            best["p"] = a * l["p"] + (1 - a) * best["p"]
            for k in ("t_lo", "t_hi", "score", "cover", "resid", "extent"): best[k] = a * l[k] + (1 - a) * best[k]
            best["dashed"] = l["dashed"] if abs(l["cover"] - best["cover"]) > 0.2 else best["dashed"]
            best["color"], best["src"], best["pts"] = l["color"], l["src"], l["pts"]
            best["hits"] += 1; best["miss"] = 0; best["matched"] = True
        for t in self.tr:
            if not t["matched"]: t["miss"] += 1; t["score"] *= 0.85
        self.tr = [t for t in self.tr if t["miss"] <= self.max_miss]
        shown = []
        for t in self.tr:
            t["conf"] = line_conf(t) * (0.85 ** t["miss"])
            if (t["hits"] >= 2 or t["conf"] > 0.6) and t["conf"] > 0.3: shown.append(t)
        return shown

    def ego(self, lines, y_ref=5.0):
        """nearest line on each side of the car centre at y_ref. Returns dict or None."""
        r = self._ego(lines, y_ref)
        if r.get("ok"): self.last, self.last_age = r, 0
        else:                                                                      # brief dropouts (dashes, glare): hold the last estimate for ~1 s, flagged low-confidence
            self.last_age = getattr(self, "last_age", 99) + 1
            last = getattr(self, "last", None)
            if last is not None and self.last_age <= 5:
                r = dict(last, conf=last["conf"] * 0.6, low_conf=True, mode="held"); r["left"] = r["right"] = None
        return r

    def _ego(self, lines, y_ref=5.0):
        if not lines: self._decay(); return dict(ok=False, reason="no lines")
        xs = [(x_at(l, y_ref), l) for l in lines]
        left = [(x, l) for x, l in xs if x < 0.15]; right = [(x, l) for x, l in xs if x >= 0.15]
        L = max(left, key=lambda a: a[0]) if left else None; R = min(right, key=lambda a: a[0]) if right else None
        both = L is not None and R is not None and 2.0 <= R[0] - L[0] <= 5.6
        if both:
            w = R[0] - L[0]; self.width = w if self.width is None else 0.7 * self.width + 0.3 * w
            c = 0.5 * (L[0] + R[0]); conf = min(L[1]["conf"], R[1]["conf"])
            res = dict(ok=True, left=L[1], right=R[1], width=float(self.width), offset=float(-c), conf=float(conf), mode="both")
        elif (L is not None or R is not None) and self.width is not None and self.width_age < 20:
            x, l = L if L is not None else R
            c = x + (self.width / 2 if L is not None else -self.width / 2)
            res = dict(ok=True, left=L[1] if L else None, right=R[1] if R else None, width=float(self.width), offset=float(-c), conf=float(l["conf"] * 0.5), mode="one-side")
        else:
            self._decay(); return dict(ok=False, reason="no ego pair")
        self.width_age = 0
        res["low_conf"] = res["conf"] < 0.45
        self.off = res["offset"] if self.off is None else 0.6 * self.off + 0.4 * res["offset"]
        res["offset_s"] = float(self.off)
        return res

    width_age = 99

    def _decay(self): self.width_age += 1


# ============================================================== stage
class LaneResult:
    def __init__(self, cam, lines, raw, ego, ms, bev=None, rect=None, extra=None):
        self.cam, self.lines, self.raw, self.ego, self.ms, self.bev, self.rect, self.extra = cam, lines, raw, ego, ms, bev, rect, extra or {}


class LaneStage:
    """mode: 'paint' (classical only), 'yolopv2' / 'hybridnets' (learned only), 'fused' (paint + learned)."""

    def __init__(self, cam="front", mode="paint", learned=None, calib=None, device="cuda"):
        if calib:
            import rv3; rv3.apply_calib(calib)
        self.cam, self.mode = cam, mode; self.rig = Rig(cam); self.det = PaintDetector()
        self.tracker = LaneTracker(self.rig.sgn); self.net = None
        if mode in ("yolopv2", "hybridnets", "fused"):
            self.net = learned or LearnedLanes("hybridnets" if mode == "fused" else mode, device)

    def reset(self): self.tracker.reset()

    def detect(self, cell_bgr, track=True):
        rig, T = self.rig, {}
        t0 = time.perf_counter(); bev = rig.bev(cell_bgr); rect = rig.rect(cell_bgr)
        paint, netl = [], []; extra = {}; gate = None
        if self.net is not None:
            lane, road = self.net(rect); mb = rig.semi_from_rect(lane); mb = ((mb > 0.5) & rig.sb_rvalid & rig.sb_valid_f).astype(np.uint8)
            netl = lines_from_mask(mb, rig, self.det, "paint" if self.mode in ("yolopv2", "hybridnets") else "edge")
            extra["lane_mask"] = lane; extra["road_mask"] = road; T["net"] = (time.perf_counter() - t0) * 1000; t0 = time.perf_counter()
            if self.mode == "fused" and self.net.kind == "hybridnets":                 # paint must lie on drivable surface (kills fences / car bodies / walls projected onto the ground plane)
                rs = rig.semi_from_rect(road.astype(np.float32)) > 0.5
                gate = cv2.dilate(rs.astype(np.uint8), cv2.getStructuringElement(cv2.MORPH_RECT, (13, 5))) > 0
        if self.mode in ("paint", "fused"):
            sb = rig.semi(cell_bgr); dark = float(cell_bgr[::4, ::4].mean()) < 70                      # night: smudge halo + colour casts
            mask, cls, resp = self.det.respond(sb, rig.sb_valid_f & ~(rig.sb_blob if dark else False), gate); paint = group_lines(self.det.components(mask, cls, resp, rig))
            T["paint"] = (time.perf_counter() - t0) * 1000; t0 = time.perf_counter()
        raw = merge_sources(paint, netl) if self.mode == "fused" else (paint or netl)
        for l in raw: l["conf"] = line_conf(l)
        lines = self.tracker.update(raw) if track else [dict(l, conf=line_conf(l), hits=1, miss=0) for l in raw]
        ego = self.tracker.ego(lines)
        T["total"] = sum(T.values()) + 0.0
        return LaneResult(self.cam, lines, raw, ego, T, bev, rect, extra)


# ============================================================== drawing
def _line_pts(l, n=40):
    tt = np.linspace(l["t_lo"], l["t_hi"], n); return tt, np.array([x_at(l, t) for t in tt])


def draw_rect(res, rig, scale=1.0):
    """front-camera overlay on the rectified view + status text."""
    im = res.rect.copy(); ov = im.copy()
    ego = res.ego
    if ego and ego.get("ok") and ego["left"] is not None and ego["right"] is not None:
        tt = np.linspace(max(ego["left"]["t_lo"], ego["right"]["t_lo"]), min(ego["left"]["t_hi"], ego["right"]["t_hi"]), 30)
        if len(tt) > 2 and tt[-1] > tt[0]:
            xl = np.array([x_at(ego["left"], t) for t in tt]); xr = np.array([x_at(ego["right"], t) for t in tt])
            ul, vl, _ = rig.ground_to_rect(xl, rig.sgn * tt); ur, vr, _ = rig.ground_to_rect(xr, rig.sgn * tt)
            cv2.fillPoly(ov, [np.int32(np.concatenate([np.stack([ul, vl], 1), np.stack([ur, vr], 1)[::-1]]))], (80, 200, 80))
    im = cv2.addWeighted(ov, 0.28, im, 0.72, 0)
    for l in res.lines:
        tt, xx = _line_pts(l); u, v, ok = rig.ground_to_rect(xx, rig.sgn * tt)
        col = COLORS.get(l["color"], (255, 255, 255)); pts = np.int32(np.stack([u, v], 1)[ok])
        if len(pts) > 1:
            cv2.polylines(im, [pts], False, (0, 0, 0), 5, cv2.LINE_AA); cv2.polylines(im, [pts], False, col, 3 if not l["dashed"] else 2, cv2.LINE_AA)
    return im


def info_text(res):
    e = res.ego
    if e and e.get("ok"):
        return f"offset {e['offset_s']*100:+.0f} cm  width {e['width']:.2f} m  conf {e['conf']:.2f}" + ("  LOW" if e["low_conf"] else "") + {"one-side": "  (1 side)", "held": "  (held)"}.get(e["mode"], "")
    return "no ego lane"


def bev_panel(res, rig, w=300):
    """top-down panel (metric) with fitted lines, the car and the ego lane."""
    img = cv2.convertScaleAbs(res.bev, alpha=0.8, beta=0) // 2
    img[~rig.valid_f] = (25, 25, 25)
    for l in res.lines:
        tt, xx = _line_pts(l); cx, cy = rig.ground_to_px(xx, tt)
        cv2.polylines(img, [np.int32(np.stack([cx, cy], 1))], False, COLORS.get(l["color"], (255, 255, 255)), 3 if not l["dashed"] else 2, cv2.LINE_AA)
    cx0, cy0 = rig.ground_to_px(0.0, Y_NEAR)
    cv2.rectangle(img, (int(cx0 - 0.9 / BEV_DX), int(cy0) - 40), (int(cx0 + 0.9 / BEV_DX), int(cy0)), (255, 255, 255), 1)
    return cv2.resize(img, (w, int(w * img.shape[0] / img.shape[1])))


def _proj_chase(xs, ys):
    u, v, z = rv_geom.chase_project(np.stack([xs, ys, np.zeros_like(xs)], -1))
    return np.stack([u, v], 1), z


def draw_chase(img, results, hud=True):
    """Reality View chase/3D render: ego-lane corridor (green = confident, amber = low confidence), lane lines on the road plane, small HUD.
    results: list of LaneResult (front and optionally rear). Draws in place and returns img. Call BEFORE the car meshes so cars occlude lanes."""
    ov = img.copy()
    for res in results:
        sgn = 1.0 if res.cam == "front" else -1.0
        e = res.ego
        if e and e.get("ok") and e["left"] is not None and e["right"] is not None:
            tt = np.linspace(0.5, min(e["left"]["t_hi"], e["right"]["t_hi"]) + (3 if res.cam == "front" else 0), 40) if res.cam == "front" else np.linspace(2.4, 9.0, 20)
            if res.cam == "front": tt = np.linspace(-2.0, min(e["left"]["t_hi"], e["right"]["t_hi"]), 40)
            xl = np.array([x_at(e["left"], t) for t in tt]); xr = np.array([x_at(e["right"], t) for t in tt])
            pl, zl = _proj_chase(xl, sgn * tt); pr, zr = _proj_chase(xr, sgn * tt)
            ok = (zl > 0.5) & (zr > 0.5)
            if ok.sum() > 2:
                col = (90, 210, 90) if not e["low_conf"] else (60, 190, 240)
                cv2.fillPoly(ov, [np.int32(np.concatenate([pl[ok], pr[ok][::-1]]))], col, cv2.LINE_AA)
    img[:] = cv2.addWeighted(ov, 0.32, img, 0.68, 0)
    for res in results:
        sgn = 1.0 if res.cam == "front" else -1.0
        for l in res.lines:
            tt, xx = _line_pts(l, 50); p, z = _proj_chase(xx, sgn * tt); ok = z > 0.5
            col = COLORS.get(l["color"], (255, 255, 255))
            if l["color"] == "white": col = (240, 240, 235)
            pts = np.int32(p[ok])
            if len(pts) < 2: continue
            th = max(2, int(round(3.2 * (1.0 if l["conf"] > 0.45 else 0.7))))
            if l["dashed"]:
                for k in range(0, len(pts) - 1, 3): cv2.line(img, tuple(pts[k]), tuple(pts[min(k + 1, len(pts) - 1)]), col, th, cv2.LINE_AA)
            else: cv2.polylines(img, [pts], False, col, th, cv2.LINE_AA)
    if hud and results:
        e = results[0].ego
        txt = info_text(results[0]); cv2.rectangle(img, (6, 6), (6 + 8 * len(txt) + 14, 30), (20, 20, 20), -1)
        cv2.putText(img, txt, (12, 23), cv2.FONT_HERSHEY_SIMPLEX, 0.46, (120, 255, 120) if (e and e.get("ok") and not e["low_conf"]) else (80, 200, 255), 1, cv2.LINE_AA)
        if e and e.get("ok"):                                                   # lane-position bar: car (white tick) inside the lane (green band)
            x0, x1, y = 20, 20 + 180, 44; half = e["width"] / 2
            cv2.line(img, (x0, y), (x1, y), (90, 90, 90), 4); cv2.line(img, ((x0 + x1) // 2, y - 5), ((x0 + x1) // 2, y + 5), (200, 200, 200), 1)
            cx = int((x0 + x1) / 2 - np.clip(e["offset_s"] / max(half, 0.5), -1, 1) * 80)      # lane centre relative to car = -offset
            cv2.circle(img, (cx, y), 5, (120, 255, 120) if not e["low_conf"] else (80, 200, 255), -1)
    return img


def draw_cam_panel(res, rig, h=432):
    """per-camera overlay panel: rectified view with lanes + metric BEV strip on the right."""
    im = draw_rect(res, rig); cv2.rectangle(im, (0, 0), (im.shape[1], 26), (20, 20, 20), -1)
    e = res.ego; cv2.putText(im, f"{res.cam}  " + info_text(res), (8, 18), cv2.FONT_HERSHEY_SIMPLEX, 0.52, (120, 255, 120) if (e and e.get("ok") and not e["low_conf"]) else (80, 200, 255), 1, cv2.LINE_AA)
    bp = bev_panel(res, rig, 230); bp = cv2.resize(bp, (230, im.shape[0]))
    return np.hstack([im, bp])
