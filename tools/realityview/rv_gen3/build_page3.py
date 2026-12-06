"""
รวมผลรอบ 3 → results3.json, results3_table.md, montage.jpg, video/compare_<clip>.mp4, index.html
ใช้:  python -X utf8 build_page3.py <rv_eval3> <rv_eval2> <rv_eval>      (ข้อความสรุปอ่านจาก verdict.html ข้างสคริปต์)
"""
import json, os, subprocess, sys, glob, tempfile
import numpy as np, cv2
HERE = os.path.dirname(os.path.abspath(__file__))
CLIPS = [("180712", "ถนนช่วงพลบค่ำ"), ("180913", "ถนนมีรถรอบคัน"), ("181914", "ลานจอดในอาคาร")]
PICK = {"180712": 20, "180913": 30, "181914": 20}


def tile(path, label, w=640, h=384):
    im = cv2.imread(path) if path else None
    im = np.zeros((h, w, 3), np.uint8) if im is None else cv2.resize(im, (w, h), interpolation=cv2.INTER_AREA)
    cv2.rectangle(im, (0, 0), (10 + 10 * len(label), 24), (0, 0, 0), -1)
    cv2.putText(im, label, (6, 17), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1, cv2.LINE_AA)
    return im


def main():
    r3, r2, r1 = sys.argv[1:4]
    def fp(c, s, i):
        for root, ext in ((r3, "png"), (r3, "jpg"), (r2, "png"), (r1, "png"), (r1, "jpg")):
            p = os.path.join(root, "frames", c, s, f"{i:04d}.{ext}")
            if os.path.exists(p): return p
    os.makedirs(os.path.join(r3, "video"), exist_ok=True)
    m3 = json.load(open(os.path.join(r3, "frames", "metrics3.json"))); cal = json.load(open(os.path.join(r3, "calib3.json")))
    st = json.load(open(os.path.join(r3, "frames", "run3_stats.json"))); gs = json.load(open(os.path.join(r3, "frames", "gen3_stats.json")))
    sts = json.load(open(os.path.join(r3, "frames", "run3_stats_s.json")))
    res2 = json.load(open(os.path.join(r2, "results2.json"), encoding="utf-8")); res1 = json.load(open(os.path.join(r1, "results.json"), encoding="utf-8"))
    avg = lambda f: round(float(np.mean([f(v) for v in st.values()])), 1)
    t_s, t_x = avg(lambda v: v["total_ms"]["synth"]), avg(lambda v: v["total_ms"]["synth_tex"]); vram = int(min(v["vram_peak_mb"] for v in st.values()))
    h2 = next(x for x in res2["rows"] if x["id"] == "hybrid"); g1 = next(x for x in res1["rows"] if x["id"] == "g_s1_512")
    M, I = m3["model"], m3["image"]
    mm = lambda k: M[k]["all"] if k in M else {}
    im = lambda k: I[k]["all"] if k in I else {}
    rows = [
        dict(id="r1_sd", label="R1 SD-Turbo 1 step (รอบ 1)", ms=g1["total_ms"], vram=g1["vram"], t_mad=g1["t_mad"], model={}, image={}),
        dict(id="r2_hybrid", label="R2-C ลูกผสม (รอบ 2)", ms=h2["total_ms"], vram=h2["vram"], t_mad=im("hybrid").get("t_mad", h2["t_mad"]), model=mm("r2_tracker"), image=im("hybrid")),
        dict(id="r3_oldcal", label="R3 ฉากสังเคราะห์ — คาลิเบรตเดิม (ตัวเทียบ)", ms=t_s, vram=vram, t_mad=im("synth_oldcal").get("t_mad"), model=mm("r3_oldcal"), image=im("synth_oldcal")),
        dict(id="r3_synth", label="R3 ฉากสังเคราะห์ + คาลิเบรตเอง", ms=t_s, vram=vram, t_mad=im("synth").get("t_mad"), model=mm("r3"), image=im("synth")),
        dict(id="r3_s", label="R3 ฉากสังเคราะห์ (YOLO11s)", ms=round(float(np.mean([v["total_ms"]["synth_s"] for v in sts.values()])), 1), vram=int(min(v["vram_peak_mb"] for v in sts.values())), t_mad=im("synth_s").get("t_mad"), model=mm("r3_s"), image=im("synth_s")),
        dict(id="r3_tex", label="R3 + พื้นผิวจริงใกล้รถ", ms=t_x, vram=vram, t_mad=im("synth_tex").get("t_mad"), model=mm("r3"), image=im("synth_tex")),
        dict(id="r3_gen30", label="R3 + SD-Turbo strength 0.3", ms=round(t_s + gs["gen_s30"]["ms"], 1), vram=gs["gen_s30"]["vram_peak_mb"], t_mad=im("gen_s30").get("t_mad"), model={}, image=im("gen_s30")),
        dict(id="r3_gen50", label="R3 + SD-Turbo strength 0.5", ms=round(t_s + gs["gen_s50"]["ms"], 1), vram=gs["gen_s50"]["vram_peak_mb"], t_mad=im("gen_s50").get("t_mad"), model={}, image=im("gen_s50")),
    ]
    stage = {k: avg(lambda v, k=k: v["ms"][k]) for k in next(iter(st.values()))["ms"]}
    json.dump(dict(rows=rows, stage_ms=stage, calib=cal, input=res1["input"], gen=gs), open(os.path.join(r3, "results3.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    f = lambda v, n=2: "–" if v is None else f"{v:.{n}f}"
    pc = lambda d, a, b: f"{d[a] * 100:.1f} / {d[b] * 100:.1f}" if a in d else "–"
    cells = lambda r: [r["label"], f(r["ms"], 0), f(1000 / r["ms"], 1), str(r["vram"]), f(r["t_mad"]), pc(r["model"], "recall", "recall_chance"),
                       (f'{r["model"]["phantom_per_frame"]:.2f} ({r["model"]["phantom_frac"] * 100:.0f}%)' if r["model"] else "–"), f(r["model"].get("pos_err_median_m")), f(r["model"].get("id_switch_per_100"), 1),
                       pc(r["image"], "img_recall", "img_recall_chance"), f(r["image"].get("img_unsupported_per_frame"))]
    head = ["วิธี", "ms/เฟรม", "fps", "VRAM MB", "กะพริบ MAD", "recall / บังเอิญ % (เทียบ RT-DETR)", "โมเดลผี/เฟรม (% ของที่แสดง)", "ระยะคลาดมัธยฐาน ม.", "ID switch /100", "ภาพ: recall / บังเอิญ %", "ภาพ: วัตถุไม่มีของจริงรองรับ/เฟรม"]
    md = "| " + " | ".join(head) + " |\n|" + "---|" * len(head) + "\n" + "".join("| " + " | ".join(cells(r)) + " |\n" for r in rows)
    md += f'| (อ้างอิง) ภาพกล้องจริง | – | 5 | – | {res1["input"]["t_mad"]:.2f} | – | – | – | – | – | – |\n'
    open(os.path.join(r3, "results3_table.md"), "w", encoding="utf-8").write(md)
    ct = "| กล้อง | yaw° เดิม→ใหม่ (±) | pitch° เดิม→ใหม่ (±) | สูง ม. เดิม→ใหม่ (±) |\n|---|---|---|---|\n"
    for c, v in cal["cams"].items():
        g = lambda k: f'{v[k]["before"]} → {v[k]["after"]} (±{v[k]["sd"]})'
        ct += f'| {c} | {g("yaw_deg")} | {g("pitch_deg")} | {g("height_m")} |\n'
    open(os.path.join(r3, "calib_table.md"), "w", encoding="utf-8").write(ct)

    cols = [("input", "input (4 cams)"), ("g_s1_512", "R1 SD-Turbo"), ("hybrid", "R2-C hybrid"), ("synth", "R3 synth"), ("synth_tex", "R3 synth+tex"), ("gen_s30", "R3 + SD 0.3")]
    cv2.imwrite(os.path.join(r3, "montage.jpg"), np.vstack([np.hstack([tile(fp(c, s, PICK[c]), l, 448, 269) for s, l in cols]) for c, _ in CLIPS]), [cv2.IMWRITE_JPEG_QUALITY, 90])
    for c, _ in CLIPS:
        with tempfile.TemporaryDirectory() as td:
            for i in range(100):
                t = [tile(fp(c, s, i), l) for s, l in cols]
                cv2.imwrite(os.path.join(td, f"{i:04d}.jpg"), np.vstack([np.hstack(t[:3]), np.hstack(t[3:])]), [cv2.IMWRITE_JPEG_QUALITY, 93])
            for name, src in ((f"compare_{c}.mp4", td),):
                subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-framerate", "5", "-i", os.path.join(src, "%04d.jpg"), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "20", "-movflags", "+faststart", os.path.join(r3, "video", name)], check=True)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-framerate", "5", "-i", os.path.join(r3, "frames", c, "synth", "%04d.png"), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "18", "-movflags", "+faststart", os.path.join(r3, "video", f"{c}_synth.mp4")], check=True)

    th = "".join(f'<th{" class=num" if i else ""}>{h}</th>' for i, h in enumerate(head))
    trs = ""
    for r in rows:
        cs = cells(r); cls = ' class="hl"' if r["id"] == "r3_synth" else ""
        trs += f"<tr{cls}><td>{cs[0]}</td><td class='num {'ok' if r['ms'] <= 200 else 'bad'}'>{cs[1]}</td>" + "".join(f"<td class='num'>{x}</td>" for x in cs[2:]) + "</tr>\n"
    ctr = ""
    for c, v in cal["cams"].items():
        g = lambda k: f'{v[k]["before"]} → <b>{v[k]["after"]}</b> <span class="mut">±{v[k]["sd"]}</span>'
        ctr += f'<tr><td>{c}</td><td class="num">{g("yaw_deg")}</td><td class="num">{g("pitch_deg")}</td><td class="num">{g("height_m")}</td></tr>'
    tb, ta = cal["test"]["before"]["all"], cal["test"]["after"]["all"]
    chk = (f'<tr><td>ความสูงรถที่คำนวณย้อน: ค่ากลางรายกล้อง (ม.)</td><td class="num">{" / ".join(str(cal["test"]["before"][c]["height_median_m"]) for c in cal["cams"])}</td><td class="num">{" / ".join(str(cal["test"]["after"][c]["height_median_m"]) for c in cal["cams"])}</td></tr>'
           f'<tr><td>การกระจายของความสูงรถ (MAD, ม.)</td><td class="num">{tb["height_mad_m"]}</td><td class="num">{ta["height_mad_m"]}</td></tr>'
           f'<tr><td>รถคันเดียวกันจากสองกล้อง: ระยะห่างมัธยฐาน (ม.)</td><td class="num">{tb["pair_median_m"]}</td><td class="num">{ta["pair_median_m"]}</td></tr>'
           f'<tr><td>สัดส่วนคู่ที่ห่างกันไม่เกิน 1.5 ม.</td><td class="num">{tb["pair_lt1p5m_frac"] * 100:.0f}%</td><td class="num">{ta["pair_lt1p5m_frac"] * 100:.0f}%</td></tr>')
    vids = "".join(f'<figure><figcaption>{c} — {d}</figcaption><video src="video/compare_{c}.mp4" controls loop muted playsinline></video><p class="mut"><a href="video/{c}_synth.mp4">วิดีโอเดี่ยวของ R3 ฉากสังเคราะห์</a></p></figure>' for c, d in CLIPS)
    stg = "".join(f"<tr><td>{k}</td><td class='num'>{v}</td></tr>" for k, v in stage.items())
    tpl = open(os.path.join(HERE, "page3_template.html"), encoding="utf-8").read(); verdict = open(os.path.join(HERE, "verdict.html"), encoding="utf-8").read()
    for k, v in (("@@VERDICT@@", verdict), ("@@HEAD@@", th), ("@@ROWS@@", trs), ("@@CAL@@", ctr), ("@@CHK@@", chk), ("@@VIDEOS@@", vids), ("@@STAGES@@", stg)): tpl = tpl.replace(k, v)
    open(os.path.join(r3, "index.html"), "w", encoding="utf-8").write(tpl)
    print(md)


if __name__ == "__main__":
    main()
