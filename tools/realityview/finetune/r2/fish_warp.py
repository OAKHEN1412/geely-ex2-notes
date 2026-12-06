"""
รอบ 2 — แปลงภาพ COCO replay เป็น "ตาปลา" (distortion-aware augmentation แบบที่ทีม AI City Track 4 ใช้กับ VisDrone: arXiv 2507.16254)
  สมมุติภาพ perspective มีครึ่งมุมทแยง phi (สุ่ม 35-62 องศา) แล้วฉายใหม่แบบ equidistant r = f*theta โดยให้มุมภาพยังอยู่ที่มุมเดิม (กลางภาพขยาย ขอบภาพหด/โค้ง)
  + สุ่มเลื่อนจุดศูนย์กลางการบิด ; กรอบ = ขอบจากแถบกลางของกรอบเดิมที่ถูกแปลง (แน่นกว่ากรอบล้อม)
  -> <root>/replay_fish/{images,labels}/  (ชื่อไฟล์เดิม)
ใช้: python r2/fish_warp.py <root=D:/ex2ft/coco>
"""
import glob, os, sys
import numpy as np, cv2
root = sys.argv[1]; rnd = np.random.default_rng(0)
src_i = os.path.join(root, "replay", "images"); src_l = os.path.join(root, "replay", "labels")
dst_i = os.path.join(root, "replay_fish", "images"); dst_l = os.path.join(root, "replay_fish", "labels"); os.makedirs(dst_i, exist_ok=True); os.makedirs(dst_l, exist_ok=True)
n = 0
for p in sorted(glob.glob(os.path.join(src_i, "*.jpg"))):
    im = cv2.imread(p)
    if im is None: continue
    h, w = im.shape[:2]; phi = np.radians(rnd.uniform(35, 62)); R = 0.5 * np.hypot(w, h)
    cx, cy = w / 2 + rnd.uniform(-0.12, 0.12) * w, h / 2 + rnd.uniform(-0.12, 0.12) * h
    fp, ff = R / np.tan(phi), R / phi
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32); dx, dy = xx - cx, yy - cy; rf = np.hypot(dx, dy); th = np.minimum(rf / ff, 1.45)
    k = np.where(rf > 1e-6, fp * np.tan(th) / np.maximum(rf, 1e-6), fp / ff)                 # ภาพตาปลา (ปลายทาง) -> ภาพเดิม
    out = cv2.remap(im, (cx + dx * k).astype(np.float32), (cy + dy * k).astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=(114, 114, 114))
    L = []
    lp = os.path.join(src_l, os.path.basename(p)[:-4] + ".txt")
    for ln in open(lp).read().split("\n") if os.path.exists(lp) else []:
        q = ln.split()
        if len(q) < 5: continue
        c, bx, by, bw, bh = int(q[0]), *map(float, q[1:5]); x1, y1, x2, y2 = (bx - bw / 2) * w, (by - bh / 2) * h, (bx + bw / 2) * w, (by + bh / 2) * h
        # ขอบบน/ล่างจาก "แถบกลาง" แนวตั้งของกรอบ, ซ้าย/ขวาจากแถบกลางแนวนอน (เหมือน ViewMap.map_box tight) — กรอบล้อมของสี่เหลี่ยมที่ถูกบิดจะหลวมกว่าวัตถุจริง
        def fwd(px, py):
            ddx, ddy = px - cx, py - cy; rp = np.hypot(ddx, ddy); s_ = np.where(rp > 1e-6, ff * np.arctan(rp / fp) / np.maximum(rp, 1e-6), ff / fp)
            return np.clip(cx + ddx * s_, 0, w), np.clip(cy + ddy * s_, 0, h)
        t = np.linspace(0.35, 0.65, 7); mx, my = x1 + (x2 - x1) * t, y1 + (y2 - y1) * t
        b = fwd(mx, np.full(7, y1))[1].min(); d = fwd(mx, np.full(7, y2))[1].max(); a = fwd(np.full(7, x1), my)[0].min(); c2 = fwd(np.full(7, x2), my)[0].max()
        if c2 - a < 3 or d - b < 3: continue
        L.append(f"{c} {(a + c2) / 2 / w:.6f} {(b + d) / 2 / h:.6f} {(c2 - a) / w:.6f} {(d - b) / h:.6f}")
    cv2.imwrite(os.path.join(dst_i, os.path.basename(p)), out, [cv2.IMWRITE_JPEG_QUALITY, 92]); open(os.path.join(dst_l, os.path.basename(p)[:-4] + ".txt"), "w").write("\n".join(L) + "\n"); n += 1
    if n % 1000 == 0: print(n, flush=True)
print("warped", n)
