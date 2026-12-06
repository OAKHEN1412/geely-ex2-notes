"""เครื่องมือจูนคาลิเบรต: วาด BEV (IPM ระนาบพื้น) ของกล้องแต่ละตัว + ภาพรวม จากเฟรมเดียว
ใช้: python tune_bev.py clip.mp4 frame_idx out.png"""
import sys, cv2, numpy as np, geom

PPM, XR, Y0, Y1 = 30, 7.0, -9.0, 11.0


def bev_maps(cam, ppm=PPM, xr=XR, y0=Y0, y1=Y1):
    W, H = int(2 * xr * ppm), int((y1 - y0) * ppm)
    xs = (np.arange(W) + 0.5) / ppm - xr
    ys = y1 - (np.arange(H) + 0.5) / ppm
    X, Y = np.meshgrid(xs, ys)
    u, v, ok, th = geom.project(np.stack([X, Y, np.zeros_like(X)], -1), cam)
    return u.astype(np.float32), v.astype(np.float32), ok, th


def owner_weight(cam, X, Y):
    """น้ำหนักเลือกกล้องตามทิศจากรถ (หน้า/หลัง/ซ้าย/ขวา) แบบ soft"""
    c = geom.CAMS[cam]; yaw = np.radians(c["yaw"])
    ang = np.arctan2(X - c["pos"][0] * 0, Y)                      # มุมจากหน้ารถ ตามเข็ม
    d = np.angle(np.exp(1j * (ang - yaw)))
    return np.clip(np.cos(d), 0, 1) ** 2


if __name__ == "__main__":
    clip, idx, out = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    cap = cv2.VideoCapture(clip); cap.set(cv2.CAP_PROP_POS_FRAMES, idx); ok, g = cap.read()
    g = (255 * (g / 255.0) ** 0.6).astype(np.uint8)
    cells = geom.split(g)
    W, H = int(2 * XR * PPM), int((Y1 - Y0) * PPM)
    xs = (np.arange(W) + 0.5) / PPM - XR; ys = Y1 - (np.arange(H) + 0.5) / PPM
    X, Y = np.meshgrid(xs, ys)
    acc = np.zeros((H, W, 3)); wsum = np.zeros((H, W)); tiles = []
    for cam in geom.ORDER:
        u, v, okm, th = bev_maps(cam)
        img = cv2.remap(cells[cam], u, v, cv2.INTER_LINEAR)
        img[~okm] = 0
        w = owner_weight(cam, X, Y) * okm * np.clip((geom.THETA_MAX - th) / 0.15, 0, 1)
        acc += img * w[..., None]; wsum += w
        t = img.copy(); cv2.putText(t, cam, (8, 24), 0, 0.7, (0, 255, 255), 2); tiles.append(t)
    bev = (acc / np.maximum(wsum, 1e-6)[..., None]).astype(np.uint8)
    for im in tiles + [bev]:
        x0, x1 = int((XR - geom.CAR_W / 2) * PPM), int((XR + geom.CAR_W / 2) * PPM)
        ya, yb = int((Y1 - geom.CAR_L / 2) * PPM), int((Y1 + geom.CAR_L / 2) * PPM)
        cv2.rectangle(im, (x0, ya), (x1, yb), (0, 255, 0), 1)
        for m in range(-10, 16, 5):
            cv2.line(im, (0, int((Y1 - m) * PPM)), (12, int((Y1 - m) * PPM)), (255, 255, 255), 1)
    cv2.imwrite(out, np.hstack(tiles + [bev]))
