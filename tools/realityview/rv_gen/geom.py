"""
เรขาคณิตกล้องรอบคัน Geely EX2 (ประมาณจากภาพ — ไม่มีไฟล์คาลิเบรตจริง)

พิกัดรถ (ego): X = ขวา, Y = หน้า, Z = ขึ้น, จุดกำเนิด = พื้นถนนใต้กลางรถ   หน่วยเมตร
กล้อง: ตาปลา equidistant  r = f * theta,  f = F_FISH px ที่ช่องกว้าง 768,  ศูนย์กลาง = กลางช่อง
ตารางวิดีโอ 1536x960 = 2x2 ช่อง 768x480: ซ้ายบน FRONT, ขวาบน REAR, ซ้ายล่าง LEFT, ขวาล่าง RIGHT

สมมติฐาน (ASSUMPTIONS):
  - ตัวรถ 4.135 x 1.805 x 1.57 ม. (สเปก Geely EX2 / Xingyuan)
  - ตำแหน่ง/มุมกล้องใน CAMS จูนด้วยตา (เส้นขอบฟ้า + ความต่อเนื่องของเส้นถนนใน BEV) ไม่ใช่ค่าจากโรงงาน
  - เลนส์ทุกตัวเหมือนกัน ไม่มี distortion อันดับสูง, ศูนย์กลางภาพตรงกลางช่อง
"""
import json, os
import numpy as np

SEG_W, SEG_H = 768, 480
F_FISH = 270.0
K1 = -0.047                          # Kannala-Brandt: r = f * (theta + K1 * theta^3)  (เลนส์บีบขอบมากกว่า equidistant ล้วน)
THETA_MAX = np.radians(82.0)          # ขอบวงภาพที่ยังใช้ได้ (เกินนี้คือขอบดำ)
CAR_L, CAR_W, CAR_H = 4.135, 1.805, 1.57
CELL = {"front": (0, 0), "rear": (SEG_W, 0), "left": (0, SEG_H), "right": (SEG_W, SEG_H)}
ORDER = ("front", "rear", "left", "right")

# pos = (x, y, z) ม. · yaw = ทิศแกนกล้อง วัดตามเข็มจากหน้ารถ (องศา) · pitch = ก้มลง · roll = เอียงรอบแกนกล้อง
CAMS = {
    "front": dict(pos=(0.0, 2.00, 0.62), yaw=0.0, pitch=12.0, roll=0.0),
    "rear":  dict(pos=(0.0, -2.05, 0.92), yaw=180.0, pitch=24.0, roll=0.0),
    "left":  dict(pos=(-0.98, 0.75, 1.00), yaw=270.0, pitch=32.0, roll=0.0),
    "right": dict(pos=(0.98, 0.75, 1.00), yaw=90.0, pitch=32.0, roll=0.0),
}
_CAL = os.path.join(os.path.dirname(os.path.abspath(__file__)), "calib.json")
if os.path.exists(_CAL):
    for k, v in json.load(open(_CAL)).items():
        if k == "F_FISH": F_FISH = float(v)
        elif k == "K1": K1 = float(v)
        else: CAMS[k].update(v)


def cam_R(yaw, pitch, roll=0.0, **_):
    """คืน R (3x3) ที่คอลัมน์ = แกน x(ขวา), y(ลง), z(หน้า) ของกล้อง ในพิกัดรถ → p_ego = R @ p_cam + pos"""
    y, p, r = np.radians([yaw, pitch, roll])
    z = np.array([np.sin(y) * np.cos(p), np.cos(y) * np.cos(p), -np.sin(p)])
    x = np.array([np.cos(y), -np.sin(y), 0.0])
    d = np.cross(z, x)
    x, d = np.cos(r) * x + np.sin(r) * d, -np.sin(r) * x + np.cos(r) * d
    return np.stack([x, d, z], 1)


def project(P_ego, cam, f=None):
    """จุด 3 มิติ (...,3) พิกัดรถ → (u, v ในช่อง 768x480, valid)"""
    c = CAMS[cam]; f = f or F_FISH
    pc = (np.asarray(P_ego, np.float64) - np.array(c["pos"])) @ cam_R(**c)      # = R^T (P - pos)
    rho = np.hypot(pc[..., 0], pc[..., 1])
    th = np.arctan2(rho, pc[..., 2])
    s = np.where(rho > 1e-9, f * (th + K1 * th ** 3) / np.maximum(rho, 1e-9), f)
    u, v = SEG_W / 2 + s * pc[..., 0], SEG_H / 2 + s * pc[..., 1]
    ok = (th < THETA_MAX) & (u >= 0) & (u <= SEG_W - 1) & (v >= 0) & (v <= SEG_H - 1)
    return u, v, ok, th


def pixel_rays(cam, w, h, fn, cy_shift=0.0, f=None):
    """รังสี (พิกัดรถ, หน่วย z_cam=1) ของภาพ pinhole เสมือน w x h โฟกัส fn ที่มองทิศเดียวกับกล้อง"""
    uu, vv = np.meshgrid(np.arange(w, dtype=np.float64), np.arange(h, dtype=np.float64))
    d = np.stack([(uu - w / 2) / fn, (vv - h / 2 - cy_shift) / fn, np.ones_like(uu)], -1)
    return d @ cam_R(**CAMS[cam]).T


def undist_map(w, h, fn, cy_shift=0.0, f=None):
    """แผนที่ remap: ภาพ pinhole เสมือน (แกนเดียวกับกล้อง) ← ช่องตาปลา 768x480  คืน (mapx, mapy) float32"""
    f = f or F_FISH
    uu, vv = np.meshgrid(np.arange(w, dtype=np.float64), np.arange(h, dtype=np.float64))
    x, y = (uu - w / 2) / fn, (vv - h / 2 - cy_shift) / fn
    rho = np.hypot(x, y); th = np.arctan(rho)
    s = np.where(rho > 1e-9, f * (th + K1 * th ** 3) / np.maximum(rho, 1e-9), f)
    return (SEG_W / 2 + s * x).astype(np.float32), (SEG_H / 2 + s * y).astype(np.float32)


def split(grid):
    return {c: grid[y:y + SEG_H, x:x + SEG_W] for c, (x, y) in CELL.items()}
