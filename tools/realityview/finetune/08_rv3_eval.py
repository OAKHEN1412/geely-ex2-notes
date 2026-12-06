"""
ขั้น 8 — ตัวชี้วัดแบบรอบ 3 (eval3.py) ของท่อ rv3 จริง เมื่อเปลี่ยนน้ำหนักตัวตรวจจับ
  ก่อนหน้า: รัน tools/realityview/rv_gen3/run3.py ลงโฟลเดอร์ใหม่ (_drive/ft_eval/rv3) ด้วย --yolo <weights> --tag _<ชื่อ>   (ไม่แตะ _drive/rv_eval3)
  สคริปต์นี้: อ่าน objs3_<ชื่อ>.json + ภาพ synth_<ชื่อ> แล้วคิด
     - recall / recall บังเอิญ / โมเดลผี / ID switch / ทิศพลิก  ด้วย eval3.model_metrics เดิม (อ้างอิง RT-DETR-L เดิมของรอบ 3: rv_eval3/frames/ref_rtdetr.json — อ่านอย่างเดียว)
     - กะพริบ (MAD ระหว่างเฟรมติดกันของภาพฉากสังเคราะห์)
     - ms/เฟรม จาก run3_stats_<ชื่อ>.json
  หมายเหตุ: อ้างอิง RT-DETR-L เป็นหนึ่งในครูของงานนี้ ตัวเลข recall ในตารางนี้จึง "วนตัวเองบางส่วน" ใช้ดูแนวโน้ม/ความนิ่งเท่านั้น
ใช้:  python 08_rv3_eval.py <rv3_out_dir> name [name ...]
"""
import glob, json, os, sys
import numpy as np, cv2
import ft_common as C

for d in ("rv_gen3", "rv_gen2", "rv_gen"): sys.path.insert(0, os.path.join(C.HERE, "..", d))


def main():
    root = sys.argv[1]; names = sys.argv[2:]
    import eval3
    ref = json.load(open(os.path.join(C.REPO, "_drive", "rv_eval3", "frames", "ref_rtdetr.json")))
    out = {}
    for n in names:
        st = json.load(open(os.path.join(root, f"run3_stats_{n}.json"))); per = {}; mads = []; ms = []; yolo_ms = []
        for clip in eval3.SPEC:
            p = os.path.join(root, clip, f"objs3_{n}.json")
            if not os.path.exists(p): continue
            objs = json.load(open(p)); per[clip] = eval3.model_metrics(objs, ref[clip])
            rb = []                                                                          # อคติระยะ (โมเดล - อ้างอิง) ของคู่ที่จับได้: ลบ = วางใกล้เกินจริง
            for k in range(len(objs)):
                for r in ref[clip][k]:
                    rr = float(np.hypot(r["X"], r["Y"]))
                    if r["conf"] < 0.5 or not 2.5 < rr < 25: continue
                    c = [m for m in objs[k] if m.get("alpha", 1.0) >= 0.5 and eval3.match(m, [r]) is not None]
                    if c: m = min(c, key=lambda q: np.hypot(q["X"] - r["X"], q["Y"] - r["Y"])); rb.append(float(np.hypot(m["X"], m["Y"])) - rr)
            per[clip]["range_bias_m"] = round(float(np.median(rb)), 2) if rb else None
            fs = sorted(glob.glob(os.path.join(root, clip, f"synth_{n}", "*.png"))); prev = None; d = []
            for f in fs:
                x = cv2.imread(f).astype(np.float32)
                if prev is not None: d.append(float(np.abs(x - prev).mean()))
                prev = x
            mads.append((float(np.mean(d)), len(d))); per[clip]["t_mad"] = round(float(np.mean(d)), 3)
            ms.append((st[clip]["total_ms"][f"synth_{n}"], st[clip]["frames"])); yolo_ms.append((st[clip]["ms"]["yolo"], st[clip]["frames"])); per[clip]["ms"] = st[clip]["total_ms"][f"synth_{n}"]
            per[clip]["vram"] = st[clip]["vram_peak_mb"]
        tot = sum(v["ref_targets"] for v in per.values()); a = {}
        for k in ("recall", "recall_chance", "models_per_frame", "phantom_per_frame", "phantom_frac", "id_switch_per_100", "heading_flips_per_100", "pos_err_median_m", "range_bias_m"):
            vals = [(v[k], v["ref_targets"]) for v in per.values() if v.get(k) is not None]
            a[k] = round(sum(x * w for x, w in vals) / max(sum(w for _, w in vals), 1), 4) if vals else None
        wavg = lambda L: round(sum(x * w for x, w in L) / max(sum(w for _, w in L), 1), 2)
        a.update(ref_targets=tot, t_mad=wavg(mads), ms_per_frame=wavg(ms), yolo_ms=wavg(yolo_ms), vram_peak_mb=max(v["vram"] for v in per.values()))
        per["all"] = a; out[n] = per
        print(n, a, flush=True)
    json.dump(out, open(os.path.join(root, "rv3_metrics.json"), "w"), indent=1)


if __name__ == "__main__": main()
