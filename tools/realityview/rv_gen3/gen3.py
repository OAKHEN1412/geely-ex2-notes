"""
ทดสอบ generative บนฉากสังเคราะห์ (img2img SD-Turbo 1 step, strength ต่ำ) — ดูว่าเพิ่มความสมจริงได้โดยไม่แต่งเรื่องหรือไม่
ใช้:  python gen3.py <rv_eval3/frames>    → <clip>/gen_s30, gen_s50 + gen3_stats.json
"""
import glob, json, os, sys, time
import numpy as np, cv2, torch, torch.nn.functional as F
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "rv_gen"))
import rv_diff

root = sys.argv[1]
R = rv_diff.Redraw("lw", prompt="photo of a road at dusk seen from behind a white car, realistic cars, asphalt, lane markings, high detail")
sp = os.path.join(root, "gen3_stats.json"); stats = json.load(open(sp)) if os.path.exists(sp) else {}
for name, strength in [x for x in (("gen_s30", 0.3), ("gen_s50", 0.5)) if not sys.argv[2:] or x[0] in sys.argv[2:]]:
    T = []
    for clip in sorted(d for d in os.listdir(root) if os.path.isdir(os.path.join(root, d, "synth"))):
        od = os.path.join(root, clip, name); os.makedirs(od, exist_ok=True)
        for i, f in enumerate(sorted(glob.glob(os.path.join(root, clip, "synth", "*.png")))):
            t0 = time.perf_counter()
            x = torch.from_numpy(cv2.imread(f)).cuda().permute(2, 0, 1).flip(0)[None].float() / 255
            x = F.interpolate(x, (320, 512), mode="bilinear", antialias=True)
            o = R(x, 1, strength, {})
            out = (o[0].permute(1, 2, 0).flip(-1) * 255).round().byte().cpu().numpy()
            torch.cuda.synchronize()
            if i >= 2: T.append((time.perf_counter() - t0) * 1000)
            cv2.imwrite(os.path.join(od, os.path.basename(f).replace(".png", ".jpg")), out, [cv2.IMWRITE_JPEG_QUALITY, 92])
    stats[name] = dict(strength=strength, ms=round(float(np.mean(T)), 1), ms_p95=round(float(np.percentile(T, 95)), 1), vram_peak_mb=round(torch.cuda.max_memory_allocated() / 2 ** 20))
    print(name, stats[name], flush=True)
json.dump(stats, open(os.path.join(root, "gen3_stats.json"), "w"), indent=1)
