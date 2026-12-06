"""
รันขั้น generative กับเฟรมที่ run_geom.py สร้างไว้ หลาย variant → เฟรม JPG + เวลา/VRAM ต่อ variant (gen_stats.json)
ใช้:  python run_gen.py <frames_dir> [ชื่อ variant ...]     (ไม่ใส่ = ทุก variant)
"""
import glob, json, os, sys, time
import numpy as np, cv2, torch, torch.nn.functional as F
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rv_diff

# name: (src, W, H, steps, strength, feedback)   feedback = สัดส่วนผลเฟรมก่อนหน้าที่ผสมกลับเข้าอินพุต (ลดกะพริบ)
VARIANTS = {
    "g_s1_512":    ("geom", 512, 320, 1, 0.5, 0.0),
    "g_s2_512":    ("geom", 512, 320, 2, 0.5, 0.0),
    "g_s4_512":    ("geom", 512, 320, 4, 0.5, 0.0),
    "g_s1_512_lo": ("geom", 512, 320, 1, 0.3, 0.0),
    "g_s1_512_fb": ("geom", 512, 320, 1, 0.5, 0.4),
    "g_s1_640":    ("geom", 640, 384, 1, 0.5, 0.0),
    "g_s1_320":    ("geom", 320, 192, 1, 0.5, 0.0),
    "p_s1_512":    ("proxy", 512, 320, 1, 0.5, 0.0),
    "p_s2_512":    ("proxy", 512, 320, 2, 0.6, 0.0),
}


def main():
    root = sys.argv[1]; names = sys.argv[2:] or list(VARIANTS)
    mode = os.environ.get("RV_MODE", "lw")
    R = rv_diff.Redraw(mode)
    sp = os.path.join(root, "gen_stats.json")
    stats = json.load(open(sp)) if os.path.exists(sp) else {}
    clips = sorted(d for d in os.listdir(root) if os.path.isdir(os.path.join(root, d, "geom")))
    for name in names:
        src, W, H, steps, strength, fb = VARIANTS[name]
        T = {}; torch.cuda.reset_peak_memory_stats(); n = 0
        for clip in clips:
            files = sorted(glob.glob(os.path.join(root, clip, src, "*.png")))
            od = os.path.join(root, clip, name); os.makedirs(od, exist_ok=True)
            prev = None
            for i, f in enumerate(files):
                bgr = cv2.imread(f)
                t0 = time.perf_counter()
                x = torch.from_numpy(bgr).to("cuda").permute(2, 0, 1).flip(0)[None].float() / 255
                if (W, H) != (x.shape[3], x.shape[2]): x = F.interpolate(x, (H, W), mode="bilinear", antialias=True)
                if fb > 0 and prev is not None: x = (1 - fb) * x + fb * prev
                torch.cuda.synchronize(); t1 = time.perf_counter()
                tt = {}
                o = R(x, steps, strength, tt)
                if fb > 0: prev = o
                t2 = time.perf_counter()
                out = (o[0].permute(1, 2, 0).flip(-1) * 255).round().byte().cpu().numpy()
                t3 = time.perf_counter()
                if n >= 2:                                             # 2 เฟรมแรก = อุ่นเครื่อง
                    for k, v in tt.items(): T.setdefault(k, []).append(v[0])
                    T.setdefault("pre", []).append((t1 - t0) * 1000); T.setdefault("post", []).append((t3 - t2) * 1000)
                    T.setdefault("total", []).append((t3 - t0) * 1000)
                n += 1
                cv2.imwrite(os.path.join(od, os.path.basename(f).replace(".png", ".jpg")), out, [cv2.IMWRITE_JPEG_QUALITY, 92])
        stats[name] = dict(src=src, W=W, H=H, steps=steps, strength=strength, feedback=fb, mode=mode, frames=n,
                           ms={k: round(float(np.mean(v)), 1) for k, v in T.items()}, ms_p95={k: round(float(np.percentile(v, 95)), 1) for k, v in T.items()},
                           vram_peak_mb=round(torch.cuda.max_memory_allocated() / 2 ** 20), vram_reserved_mb=round(torch.cuda.max_memory_reserved() / 2 ** 20))
        print(name, json.dumps(stats[name]), flush=True)
        json.dump(stats, open(sp, "w"), indent=1)


if __name__ == "__main__":
    main()
