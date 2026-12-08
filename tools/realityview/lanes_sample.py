"""Pick the evaluation frames (deterministic, evenly spaced inside each TEST clip) and write rectified front images + grid sheets for hand labelling."""
import os, sys, json, cv2, numpy as np
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HERE)
import lanes, rv3
REPO = lanes.REPO; D = os.path.join(REPO, "_drive"); OUT = os.path.join(D, "lanes_eval")
PLAN = [("20261203/cam_20261203_132156", 2, "day"), ("20261203/cam_20261203_132456", 5, "day"), ("20261203/cam_20261203_132556", 2, "day"),
        ("20261203/cam_20261203_144124", 4, "day"), ("20261203/cam_20261203_144224", 4, "day"), ("20261203/cam_20261203_144625", 3, "day"),
        ("20261202/cam_20261202_180913", 9, "night"), ("20261202/cam_20261202_181513", 9, "night"), ("20261202/cam_20261202_181914", 2, "night")]
if __name__ == "__main__":
    rv3.apply_calib(os.path.join(D, "rv_eval3", "calib3.json")); rig = lanes.Rig("front"); items = []
    for rel, k, tod in PLAN:
        cap = cv2.VideoCapture(os.path.join(D, rel + ".mp4")); n = int(cap.get(7))
        for fr in np.linspace(12, n - 12, k).round().astype(int):
            cap.set(1, int(fr)); ok, g = cap.read(); cell = g[:480, :768]
            fid = f"{tod}_{rel[-6:]}_{fr:03d}"; cv2.imwrite(os.path.join(OUT, "frames", fid + ".png"), cell)
            items.append(dict(id=fid, tod=tod, clip=rel, frame=int(fr)))
    json.dump(items, open(os.path.join(OUT, "frames.json"), "w"), indent=1)
    # grid sheets, 2 per image
    for i in range(0, len(items), 2):
        ims = []
        for it in items[i:i + 2]:
            r = rig.rect(cv2.imread(os.path.join(OUT, "frames", it["id"] + ".png")))
            if it["tod"] == "night": r = (255 * (r / 255.0) ** 0.55).astype(np.uint8)          # brighten for the human labeller only
            for x in range(0, 768, 48): cv2.line(r, (x, 0), (x, 431), (0, 255, 255) if x % 96 == 0 else (0, 120, 120), 1)
            for y in range(0, 432, 48): cv2.line(r, (0, y), (767, y), (0, 255, 255) if y % 96 == 0 else (0, 120, 120), 1)
            for x in range(0, 768, 96): cv2.putText(r, str(x), (x + 2, 12), 0, 0.4, (0, 255, 0), 1)
            for y in range(0, 432, 96): cv2.putText(r, str(y), (2, y + 12), 0, 0.4, (0, 255, 0), 1)
            cv2.putText(r, it["id"], (300, 428), 0, 0.5, (255, 255, 255), 1); ims.append(r)
        cv2.imwrite(os.path.join(OUT, "label", f"sheet_{i // 2:02d}.png"), np.vstack(ims))
    print(len(items))
