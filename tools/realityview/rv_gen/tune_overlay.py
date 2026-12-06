"""เครื่องมือจูนคาลิเบรต: วาดเส้นขอบฟ้า + ตารางพื้น (X คงที่ = เขียว, Y คงที่ = ฟ้า ทุก 1 ม./2 ม.) ทับภาพตาปลาดิบ
ใช้: python tune_overlay.py clip.mp4 frame_idx out.png [cam.key=val ...]   เช่น left.pitch=40 front.roll=1"""
import sys, cv2, numpy as np, geom

def poly(img, P, cam, col, th=1):
    u, v, ok, _ = geom.project(P, cam)
    pts = np.stack([u, v], -1)
    for i in range(len(pts) - 1):
        if ok[i] and ok[i + 1]:
            cv2.line(img, tuple(int(round(a)) for a in pts[i]), tuple(int(round(a)) for a in pts[i + 1]), col, th, cv2.LINE_AA)

if __name__ == "__main__":
    clip, idx, out = sys.argv[1], int(sys.argv[2]), sys.argv[3]
    for kv in sys.argv[4:]:
        k, v = kv.split("="); c, p = k.split(".")
        if p in ("x", "y", "z"):
            pos = list(geom.CAMS[c]["pos"]); pos["xyz".index(p)] = float(v); geom.CAMS[c]["pos"] = tuple(pos)
        elif c == "all": geom.F_FISH = float(v)
        else: geom.CAMS[c][p] = float(v)
    cap = cv2.VideoCapture(clip); cap.set(cv2.CAP_PROP_POS_FRAMES, idx); ok, g = cap.read()
    g = (255 * (g / 255.0) ** 0.6).astype(np.uint8)
    cells = geom.split(g); tiles = []
    t = np.linspace(-40, 40, 801)
    for cam in geom.ORDER:
        img = cv2.resize(cells[cam], None, fx=1, fy=1).copy()
        for x in range(-8, 9):
            poly(img, np.stack([np.full_like(t, x), t, 0 * t], -1), cam, (0, 255, 0) if x else (0, 255, 255), 1)
        for y in range(-12, 14, 2):
            poly(img, np.stack([t, np.full_like(t, y), 0 * t], -1), cam, (255, 160, 0), 1)
        a = np.radians(np.linspace(0, 360, 721))
        poly(img, np.stack([1e4 * np.sin(a), 1e4 * np.cos(a), 0 * a], -1), cam, (0, 0, 255), 1)
        # โครงตัวรถ (กล่อง) ที่พื้นและที่สูง 0.7 ม.
        L, W = geom.CAR_L / 2, geom.CAR_W / 2
        for z in (0.0, 0.7):
            box = np.array([[-W, -L, z], [-W, L, z], [W, L, z], [W, -L, z], [-W, -L, z]], float)
            dense = np.concatenate([np.linspace(box[i], box[i + 1], 50) for i in range(4)])
            poly(img, dense, cam, (255, 0, 255), 1)
        cv2.putText(img, cam, (8, 24), 0, 0.7, (0, 255, 255), 2); tiles.append(img)
    cv2.imwrite(out, np.vstack([np.hstack(tiles[:2]), np.hstack(tiles[2:])]))
