"""
ประกอบผลลัพธ์: วิดีโอ H.264 ต่อสตรีม + วิดีโอเทียบข้างกัน, เฟรมตัวอย่าง, ตารางผล (results.json / results_table.md), index.html
ใช้:  python build_page.py <rv_eval_dir>      (อ่านจาก <rv_eval_dir>/frames)
เปิดดู:  cd <rv_eval_dir> && py -m http.server 8765  → http://localhost:8765/
"""
import glob, json, os, shutil, subprocess, sys

FPS = 5
LABEL = {
    "geom": "เรขาคณิตล้วน (IPM + stixel จาก depth)", "proxy": "เรขาคณิต proxy (IPM + กล่อง YOLO)",
    "g_s1_512": "SD-Turbo 1 step · 512×320 · s0.5", "g_s2_512": "SD-Turbo 2 steps · 512×320 · s0.5", "g_s4_512": "SD-Turbo 4 steps · 512×320 · s0.5",
    "g_s1_512_lo": "SD-Turbo 1 step · 512×320 · s0.3 (วาดใหม่น้อย)", "g_s1_512_fb": "SD-Turbo 1 step · 512×320 · s0.5 + feedback 0.4",
    "g_s1_640": "SD-Turbo 1 step · 640×384 · s0.5", "g_s1_320": "SD-Turbo 1 step · 320×192 · s0.5",
    "p_s1_512": "proxy → SD-Turbo 1 step · 512×320 · s0.5", "p_s2_512": "proxy → SD-Turbo 2 steps · 512×320 · s0.6",
}


def ff(*a):
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", *a], check=True)


def main():
    out = sys.argv[1]; fr = os.path.join(out, "frames")
    geo = json.load(open(os.path.join(fr, "geom_stats.json"))); gen = json.load(open(os.path.join(fr, "gen_stats.json")))
    met = json.load(open(os.path.join(fr, "metrics.json")))
    clips = sorted(geo)
    streams = ["geom", "proxy"] + list(gen)
    os.makedirs(os.path.join(out, "video"), exist_ok=True); os.makedirs(os.path.join(out, "samples"), exist_ok=True)
    enc = ["-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p", "-movflags", "+faststart"]
    for c in clips:
        ff("-framerate", str(FPS), "-i", os.path.join(fr, c, "input", "%04d.jpg"), *enc, os.path.join(out, "video", f"{c}_input.mp4"))
        for s in streams:
            ext = "png" if s in ("geom", "proxy") else "jpg"
            ff("-framerate", str(FPS), "-i", os.path.join(fr, c, s, f"%04d.{ext}"), "-vf", "scale=640:384:flags=bicubic", *enc, os.path.join(out, "video", f"{c}_{s}.mp4"))
            for i in (10, 50, 90):
                src = os.path.join(fr, c, s, f"{i:04d}.{ext}")
                if os.path.exists(src): ff("-i", src, "-vf", "scale=640:384:flags=bicubic", "-q:v", "3", os.path.join(out, "samples", f"{c}_{i:04d}_{s}.jpg"))
        for i in (10, 50, 90): shutil.copy(os.path.join(fr, c, "input", f"{i:04d}.jpg"), os.path.join(out, "samples", f"{c}_{i:04d}_input.jpg"))
        for tag, a, b in (("sbs_geom", "geom", "g_s1_512"), ("sbs_proxy", "proxy", "p_s1_512")):       # กล้องเข้า | เรขาคณิต | generative
            ff("-i", os.path.join(out, "video", f"{c}_input.mp4"), "-i", os.path.join(out, "video", f"{c}_{a}.mp4"), "-i", os.path.join(out, "video", f"{c}_{b}.mp4"),
               "-filter_complex", "[0]scale=614:384[a];[a][1][2]hstack=3,pad=ceil(iw/2)*2:ih", *enc, os.path.join(out, "video", f"{c}_{tag}.mp4"))
    # ---------- ตารางผล ----------
    gm = {k: sum(geo[c]["ms"].get(k, 0) * geo[c]["frames"] for c in clips) / sum(geo[c]["frames"] for c in clips) for k in ("decode", "views", "depth", "classify", "render", "download", "yolo", "proxy_draw")}
    geom_ms = gm["decode"] + gm["views"] + gm["depth"] + gm["classify"] + gm["render"] + gm["download"]
    proxy_ms = geom_ms + gm["yolo"] + gm["proxy_draw"]
    rows = []
    for s in streams:
        m = met[s]["all"]; g = gen.get(s)
        base = proxy_ms if (s == "proxy" or (g and g["src"] == "proxy")) else geom_ms
        tot = base + (g["ms"]["total"] if g else 0)
        rows.append(dict(id=s, src=(g["src"] if g else None), label=LABEL.get(s, s), geom_ms=round(base, 1), gen_ms=round(g["ms"]["total"], 1) if g else 0, unet_ms=g["ms"]["unet"] if g else 0,
                         vae_ms=round(g["ms"]["vae_enc"] + g["ms"]["vae_dec"], 1) if g else 0, total_ms=round(tot, 1), fps=round(1000 / tot, 2),
                         vram=max(g["vram_peak_mb"] if g else 0, sorted(geo[c]["vram_peak_mb"] for c in clips)[len(clips) // 2]), **m))
    res = dict(geom_stage_ms={k: round(v, 1) for k, v in gm.items()}, geom_vram_mb={c: geo[c]["vram_peak_mb"] for c in clips}, rows=rows, input=met["input"]["all"], per_clip=met, gen=gen)
    json.dump(res, open(os.path.join(out, "results.json"), "w", encoding="utf-8"), indent=1, ensure_ascii=False)
    hdr = ("| สตรีม | เรขาคณิต ms | gen ms (UNet / VAE) | รวม ms | fps | VRAM MB | กะพริบ MAD | SSIM ข้ามเฟรม | LPIPS ข้ามเฟรม | SSIM เทียบต้นทาง | recall วัตถุจริง | recall บังเอิญ (เทียบเฟรมอื่น) | วัตถุที่เจอ/เฟรม | ในนั้นไม่มีของจริงรองรับ/เฟรม |\n"
           "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|\n")
    tb = hdr + "".join(f"| {r['label']} | {r['geom_ms']} | {r['gen_ms']} ({r['unet_ms']} / {r['vae_ms']}) | {r['total_ms']} | {r['fps']} | {r['vram']} | {r['t_mad']:.2f} | {r['t_ssim']:.3f} | {r['t_lpips']:.3f} | "
                       f"{r.get('f_ssim', float('nan')):.3f} | {r['obj_recall'] * 100:.1f}% (n={r['obj_targets']}) | {r['obj_recall_chance'] * 100:.1f}% | {r['dets_per_frame']:.2f} | {r['unsupported_per_frame']:.2f} |\n" for r in rows)
    tb += f"\nอ้างอิง ภาพกล้องจริง (ตาราง 4 กล้อง): MAD {res['input']['t_mad']:.2f} · SSIM ข้ามเฟรม {res['input']['t_ssim']:.3f} · LPIPS ข้ามเฟรม {res['input']['t_lpips']:.3f}\n"
    open(os.path.join(out, "results_table.md"), "w", encoding="utf-8").write(tb)
    page = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "page_template.html"), encoding="utf-8").read()
    page = page.replace("/*DATA*/", "const DATA = " + json.dumps(dict(clips=clips, streams=streams, label=LABEL, rows=rows, input=res["input"], gm=res["geom_stage_ms"]), ensure_ascii=False) + ";")
    open(os.path.join(out, "index.html"), "w", encoding="utf-8").write(page)
    print(tb)


if __name__ == "__main__":
    main()
