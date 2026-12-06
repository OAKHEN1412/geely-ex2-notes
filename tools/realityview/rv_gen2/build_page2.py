"""
รวมผลรอบ 2 → results2.json, results2_table.md, montage.jpg, video/*.mp4, index.html
ใช้:  python -X utf8 build_page2.py <rv_eval2> <rv_eval>
"""
import json, os, subprocess, sys, glob, shutil, tempfile
import numpy as np, cv2

CLIPS = [("180712", "ถนนช่วงพลบค่ำ"), ("180913", "ถนนมีรถรอบคัน"), ("181914", "ลานจอดในอาคาร")]
PICK = {"180712": 20, "180913": 30, "181914": 20}
CW, CHH = 640, 384


def tile(path, label, w=CW, h=CHH):
    im = cv2.imread(path)
    im = np.zeros((h, w, 3), np.uint8) if im is None else cv2.resize(im, (w, h), interpolation=cv2.INTER_AREA)
    cv2.rectangle(im, (0, 0), (10 + 11 * len(label), 24), (0, 0, 0), -1)
    cv2.putText(im, label, (6, 17), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1, cv2.LINE_AA)
    return im


def fpath(root2, root1, clip, st, i):
    if st in ("bowl", "asset", "hybrid", "asset_s", "hybrid_s"): return os.path.join(root2, "frames", clip, st, f"{i:04d}.png")
    ext = "png" if st in ("geom", "proxy") else "jpg"
    return os.path.join(root1, "frames", clip, st, f"{i:04d}.{ext}")


def encode(frames_dir, out):
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-framerate", "5", "-i", os.path.join(frames_dir, "%04d.jpg"), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "20", "-movflags", "+faststart", out], check=True)


def main():
    root2, root1 = sys.argv[1], sys.argv[2]
    os.makedirs(os.path.join(root2, "video"), exist_ok=True)
    r1 = json.load(open(os.path.join(root1, "results.json"), encoding="utf-8"))
    m2 = json.load(open(os.path.join(root2, "frames", "metrics2.json")))
    st = json.load(open(os.path.join(root2, "frames", "run2_stats.json"))); sts = json.load(open(os.path.join(root2, "frames", "run2_stats_s.json")))
    avg = lambda s, f: round(float(np.mean([f(v) for v in s.values()])), 1)
    steady = lambda s: int(min(v["vram_peak_mb"] for v in s.values())); trans = lambda s: int(max(v["vram_peak_mb"] for v in s.values()))
    rows = []
    for rid in ("geom", "proxy", "g_s1_512", "p_s1_512"):
        r = next(x for x in r1["rows"] if x["id"] == rid)
        rows.append(dict(id=rid, round=1, label={"geom": "R1 เรขาคณิต (depth + stixel)", "proxy": "R1 กล่องแทนรถ", "g_s1_512": "R1 SD-Turbo 1 step (จาก geom)", "p_s1_512": "R1 SD-Turbo 1 step (จาก proxy)"}[rid],
                         total_ms=r["total_ms"], fps=r["fps"], vram=r["vram"], t_mad=r["t_mad"], t_ssim=r["t_ssim"], t_lpips=r["t_lpips"], obj_recall=r["obj_recall"], obj_recall_chance=r["obj_recall_chance"],
                         unsupported_per_frame=r["unsupported_per_frame"], obj_targets=r["obj_targets"]))
    lab = {"bowl": "R2-A ชามปรับรูป (พิกเซลจริงล้วน)", "asset": "R2-B โลกจำลอง + โมเดลรถ", "hybrid": "R2-C ลูกผสม: ฉากจริงบนชาม + โมเดลรถ",
           "asset_s": "R2-B (YOLO11s)", "hybrid_s": "R2-C (YOLO11s)"}
    for sid in ("bowl", "asset", "hybrid", "asset_s", "hybrid_s"):
        s = sts if sid.endswith("_s") else st
        tot = avg(s, lambda v: v["total_ms"][sid])
        rows.append(dict(id=sid, round=2, label=lab[sid], total_ms=tot, fps=round(1000 / tot, 2), vram=steady(s), vram_transient=trans(s), **m2[sid]["all"]))
    stage = {k: avg(st, lambda v, k=k: v["ms"][k]) for k in next(iter(st.values()))["ms"]}
    stage_s = {k: avg(sts, lambda v, k=k: v["ms"][k]) for k in next(iter(sts.values()))["ms"]}
    res = dict(rows=rows, input=r1["input"], stage_ms=stage, stage_ms_yolo11s=stage_s, per_clip=m2, per_clip_ms={c: v["total_ms"] for c, v in st.items()})
    json.dump(res, open(os.path.join(root2, "results2.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    pc = lambda a, b: f"{a * 100:.1f} / {b * 100:.1f}"
    hdr = "| วิธี | ms/เฟรม | fps | VRAM (MB) | กะพริบ MAD | SSIM ข้ามเฟรม | YOLO recall / บังเอิญ (%) | บนผนังชาม recall / บังเอิญ (%) | โมเดล recall / บังเอิญ (%) | ไม่มีของจริงรองรับ/เฟรม |\n|---|---|---|---|---|---|---|---|---|---|\n"
    body = ""
    for r in rows:
        uns = r["unsupported_per_frame"] if "model_phantom_per_frame" not in r else f'{r["unsupported_per_frame"]} (โมเดลผี {r["model_phantom_per_frame"]})'
        body += (f'| {r["label"]} | {r["total_ms"]} | {r["fps"]} | {r["vram"]} | {r["t_mad"]:.2f} | {r["t_ssim"]:.3f} | {pc(r["obj_recall"], r["obj_recall_chance"])} | '
                 f'{pc(r["bowl_recall"], r["bowl_recall_chance"]) if "bowl_recall" in r else "–"} | {pc(r["model_recall"], r["model_recall_chance"]) if "model_recall" in r else "–"} | {uns} |\n')
    body += f'| (อ้างอิง) ภาพกล้องจริง | – | 5 | – | {r1["input"]["t_mad"]:.2f} | {r1["input"]["t_ssim"]:.3f} | – | – | – | – |\n'
    open(os.path.join(root2, "results2_table.md"), "w", encoding="utf-8").write(hdr + body)

    # montage: 3 ฉาก × 7 วิธี
    cols = [("input", "input (4 cams)"), ("geom", "R1 geom"), ("proxy", "R1 proxy"), ("g_s1_512", "R1 SD-Turbo"), ("bowl", "R2-A bowl"), ("asset", "R2-B asset"), ("hybrid", "R2-C hybrid")]
    mont = np.vstack([np.hstack([tile(fpath(root2, root1, c, s, PICK[c]), l, 400, 240) for s, l in cols]) for c, _ in CLIPS])
    cv2.imwrite(os.path.join(root2, "montage.jpg"), mont, [cv2.IMWRITE_JPEG_QUALITY, 90])

    # วิดีโอเทียบ 2×3 ต่อคลิป + วิดีโอเดี่ยวของวิธีรอบ 2
    grid = [("input", "input (4 cams)"), ("geom", "R1 geom"), ("g_s1_512", "R1 SD-Turbo"), ("bowl", "R2-A bowl"), ("asset", "R2-B asset"), ("hybrid", "R2-C hybrid")]
    for c, _ in CLIPS:
        n = len(glob.glob(os.path.join(root2, "frames", c, "bowl", "*.png")))
        with tempfile.TemporaryDirectory() as td:
            for i in range(n):
                t = [tile(fpath(root2, root1, c, s, i), l) for s, l in grid]
                cv2.imwrite(os.path.join(td, f"{i:04d}.jpg"), np.vstack([np.hstack(t[:3]), np.hstack(t[3:])]), [cv2.IMWRITE_JPEG_QUALITY, 93])
            encode(td, os.path.join(root2, "video", f"compare_{c}.mp4"))
        for s in ("bowl", "asset", "hybrid"):
            with tempfile.TemporaryDirectory() as td:
                for i in range(n): cv2.imwrite(os.path.join(td, f"{i:04d}.jpg"), cv2.imread(fpath(root2, root1, c, s, i)), [cv2.IMWRITE_JPEG_QUALITY, 95])
                encode(td, os.path.join(root2, "video", f"{c}_{s}.mp4"))

    tpl = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "page2_template.html"), encoding="utf-8").read()
    trs = ""
    for r in rows:
        cls = ' class="r2"' if r["round"] == 2 else ""
        uns = f'{r["unsupported_per_frame"]:.2f}' + (f' <span class="mut">(โมเดลผี {r["model_phantom_per_frame"]:.2f})</span>' if "model_phantom_per_frame" in r else "")
        ok = "ok" if r["total_ms"] <= 200 else "bad"
        trs += (f'<tr{cls}><td>{r["label"]}</td><td class="num {ok}">{r["total_ms"]:.0f}</td><td class="num">{r["fps"]:.2f}</td><td class="num">{r["vram"]}</td><td class="num">{r["t_mad"]:.2f}</td>'
                f'<td class="num">{pc(r["obj_recall"], r["obj_recall_chance"])}</td><td class="num">{pc(r["bowl_recall"], r["bowl_recall_chance"]) if "bowl_recall" in r else "–"}</td>'
                f'<td class="num">{pc(r["model_recall"], r["model_recall_chance"]) if "model_recall" in r else "–"}</td><td class="num">{uns}</td></tr>\n')
    trs += f'<tr><td>(อ้างอิง) ภาพกล้องจริง</td><td class="num">–</td><td class="num">5</td><td class="num">–</td><td class="num">{r1["input"]["t_mad"]:.2f}</td><td class="num">–</td><td class="num">–</td><td class="num">–</td><td class="num">–</td></tr>'
    vids = "".join(f'<figure><figcaption>{c} — {d}</figcaption><video src="video/compare_{c}.mp4" controls loop muted playsinline></video>'
                   f'<p class="mut">วิดีโอเดี่ยว: <a href="video/{c}_bowl.mp4">A ชาม</a> · <a href="video/{c}_asset.mp4">B โลกจำลอง</a> · <a href="video/{c}_hybrid.mp4">C ลูกผสม</a></p></figure>' for c, d in CLIPS)
    stg = "".join(f"<tr><td>{k}</td><td class='num'>{v}</td><td class='num'>{stage_s[k]}</td></tr>" for k, v in stage.items())
    open(os.path.join(root2, "index.html"), "w", encoding="utf-8").write(tpl.replace("@@ROWS@@", trs).replace("@@VIDEOS@@", vids).replace("@@STAGES@@", stg))
    print("ok", len(rows), "rows")


if __name__ == "__main__":
    main()
