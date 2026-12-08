"""
Generate the model-input "view" images with rv3's REAL code path (clip frame -> 4 cells -> GeomStage.views -> cv2.resize 640x380 -> letterbox 640x384)
  calib set  : 200 views from EVEN-indexed clips (half 2026-12-02 night, half 2026-12-03 day)       -> _build/live_data/calib_views.npy   (N,384,640,3) RGB uint8
  parity set : 50 views from ODD-indexed clips (disjoint from calib)                              -> _build/live_data/parity_views.npy
  + *_meta.json (clip, frame, cam).  Also writes _build/live_data/sample_view.png (bundled into the bench APK).
run:  _build/ai-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/make_views.py
"""
import glob, json, os, sys
import numpy as np, cv2, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rvlive_ref as R
from gen_calibration import real_geomstage

OUT = os.path.join(R.REPO, "_build", "live_data")


def clip_list():
    night = sorted(glob.glob(os.path.join(R.REPO, "_drive", "20261202", "cam_*.mp4")))
    day = sorted(glob.glob(os.path.join(R.REPO, "_drive", "20261203", "cam_*.mp4")))
    return night, day


def grab(G, path, frame):
    cap = cv2.VideoCapture(path); cap.set(cv2.CAP_PROP_POS_FRAMES, frame); ok, g = cap.read(); cap.release()
    assert ok, (path, frame)
    cells = torch.from_numpy(np.stack([g[y:y + 480, x:x + 768] for x, y in ((0, 0), (768, 0), (0, 480), (768, 480))]))
    v, _ = G.views(cells)
    vb = (v.clamp(0, 1).permute(0, 2, 3, 1).flip(-1) * 255).byte().numpy()          # exactly rv3.detections()
    return g, vb


def main():
    rng = np.random.default_rng(7)
    rv3 = R.load_rv3(); G = real_geomstage(rv3)
    night, day = clip_list()
    os.makedirs(OUT, exist_ok=True)
    sets = {}
    for name, sel, n_frames, cams_per in (("calib", 0, 100, 2), ("parity", 1, 13, 4)):
        items = []
        pool = {"night": night[sel::2], "day": day[sel::2]}
        for k in range(n_frames):
            tod = "night" if k % 2 == 0 else "day"
            clip = pool[tod][(k // 2) % len(pool[tod])]
            n = int(cv2.VideoCapture(clip).get(cv2.CAP_PROP_FRAME_COUNT))
            fr = int(rng.integers(5, n - 5))
            cams = rng.permutation(4)[:cams_per]
            items.append((clip, fr, tod, [int(c) for c in cams]))
        views, meta = [], []
        for clip, fr, tod, cams in items:
            _, vb = grab(G, clip, fr)
            for c in cams:
                inp, _ = R.make_yolo_input(vb[c])
                views.append(inp); meta.append(dict(clip=os.path.basename(clip), frame=fr, cam=R.CAMS[c], tod=tod))
        views = np.stack(views)[: (200 if name == "calib" else 50)]; meta = meta[: len(views)]
        np.save(os.path.join(OUT, f"{name}_views.npy"), views)
        json.dump(meta, open(os.path.join(OUT, f"{name}_meta.json"), "w"), indent=0)
        print(name, views.shape, sum(m["tod"] == "night" for m in meta), "night views")
        sets[name] = views
    cv2.imwrite(os.path.join(OUT, "sample_view.png"), sets["parity"][1][..., ::-1])
    print("wrote", OUT)


if __name__ == "__main__":
    main()
