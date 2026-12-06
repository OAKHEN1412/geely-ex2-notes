"""
วัดผลรอบ 2 ด้วยเกณฑ์เดียวกับรอบ 1 (import ฟังก์ชันจาก rv_gen/evaluate.py) บนเฟรมชุดเดิม เป้าวัตถุ = dets.json ของรอบ 1
  ภาพ      : t_mad / t_ssim / t_lpips ระหว่างเฟรมติดกัน
  YOLO     : รัน YOLO บนภาพผลลัพธ์ → recall เทียบเป้า, recall บังเอิญ (เลื่อน 37 เฟรม), วัตถุที่ไม่มีของจริงรองรับ/เฟรม
             bowl/hybrid วัดเพิ่มกับ "เป้าที่ย้ายไปบนผนังชาม" (ตำแหน่งที่ภาพจริงของวัตถุไกลถูกวาด) เพราะชามย้ายวัตถุไกลในจอโดยเจตนา
  โมเดล    : (asset/hybrid) กรอบของโมเดลที่วาดจริง (objs2.json) เทียบเป้าโดยตรง — ไม่ต้องพึ่ง YOLO มองโมเดลออก
ใช้:  python eval2.py <rv_eval2/frames> <rv_eval/frames>
"""
import glob, json, os, sys
import numpy as np, cv2, torch
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "rv_gen"))
import evaluate as E, rv_geom

NB = 360


def bowl_uv(o, prof, cam_h=0.8, margin=0.35):
    d = float(np.hypot(o["X"], o["Y"])); R = prof[int(np.degrees(np.arctan2(o["X"], o["Y"])) % 360 / 360 * NB) % NB] - margin
    if d <= R: return o["uv"]
    s = R / d; h = rv_geom.DIMS[o["cls"]][2]
    u, v, _ = rv_geom.chase_project(np.array([o["X"] * s, o["Y"] * s, cam_h * (1 - s) + s * h / 2]))
    return [float(u), float(v)]


def main():
    root, root1 = sys.argv[1], sys.argv[2]
    import lpips
    from ultralytics import YOLO
    lp = lpips.LPIPS(net="squeeze", verbose=False).cuda().eval()
    yolo = YOLO(os.path.join(root1, "..", "..", "yolo11m.pt"))
    lpd = lambda a, b: torch.cat([lp(a[i:i + 16] * 2 - 1, b[i:i + 16] * 2 - 1).flatten() for i in range(0, len(a), 16)])
    gray = lambda x: (0.299 * x[:, 0] + 0.587 * x[:, 1] + 0.114 * x[:, 2])[:, None]
    clips = sorted(d for d in os.listdir(root) if os.path.isdir(os.path.join(root, d, "bowl")))
    streams = [s for s in ("bowl", "asset", "hybrid", "asset_s", "hybrid_s") if os.path.isdir(os.path.join(root, clips[0], s))]
    ok_t = lambda o: o["conf"] >= 0.5 and 3 < o["z"] < 35 and 10 < o["uv"][0] < 630 and 10 < o["uv"][1] < 374
    res = {}
    with torch.no_grad():
        for clip in clips:
            dets = json.load(open(os.path.join(root1, clip, "dets.json")))
            targets = [[o for o in d if ok_t(o)] for d in dets]
            for st in streams:
                tag = "_s" if st.endswith("_s") else ""; base = st.replace("_s", "")
                files = sorted(glob.glob(os.path.join(root, clip, st, "*.png")))
                x = E.load(files); r = dict(n=len(files))
                r["t_mad"] = float((x[1:] - x[:-1]).abs().mean() * 255)
                r["t_ssim"] = float(E.ssim(gray(x[1:]), gray(x[:-1])).mean())
                r["t_lpips"] = float(lpd(x[1:], x[:-1]).mean())
                allb = []
                for i in range(0, len(files), 16):
                    ims = [cv2.imread(f) for f in files[i:i + 16]]
                    for j, rr in enumerate(yolo.predict(ims, imgsz=640, conf=0.35, classes=list(E.YCLS), verbose=False, device=0)):
                        boxes = [(b.xyxy[0].cpu().numpy(), E.SUPER[E.YCLS[int(b.cls)]]) for b in rr.boxes]
                        allb.append([(b, c) for b, c in boxes if not (b[0] < 320 < b[2] and b[1] < 290 < b[3] and (b[2] - b[0]) < 0.4 * 640)])
                tol = 0.03 * 640

                def match(boxes_per_frame, uvf, shift):
                    tg = ht = ex = 0
                    for k, boxes in enumerate(boxes_per_frame):
                        used = set(); kk = (k + shift) % len(targets)
                        for o in targets[kk]:
                            u, v = uvf(o, kk)
                            m = [q for q, (b, c) in enumerate(boxes) if c == E.SUPER[o["cls"]] and b[0] - tol < u < b[2] + tol and b[1] - tol < v < b[3] + tol]
                            if m: ht += 1; used.update(m)
                            tg += 1
                        ex += len(boxes) - len(used)
                    return tg, ht, ex
                world = lambda o, k: o["uv"]
                tg, ht, ex = match(allb, world, 0); _, hc, _ = match(allb, world, 37)
                r.update(obj_targets=tg, obj_recall=round(ht / max(tg, 1), 4), obj_recall_chance=round(hc / max(tg, 1), 4),
                         dets_per_frame=round(sum(len(b) for b in allb) / len(files), 3), unsupported_per_frame=round(ex / len(files), 3))
                if base in ("bowl", "hybrid"):
                    profs = json.load(open(os.path.join(root, clip, f"prof{tag}.json")))
                    onb = lambda o, k: bowl_uv(o, profs[k][base])
                    _, ht, ex = match(allb, onb, 0); _, hc, _ = match(allb, onb, 37)
                    r.update(bowl_recall=round(ht / max(tg, 1), 4), bowl_recall_chance=round(hc / max(tg, 1), 4), bowl_unsupported_per_frame=round(ex / len(files), 3))
                if base in ("asset", "hybrid"):
                    objs = json.load(open(os.path.join(root, clip, f"objs2{tag}.json")))
                    mb = [[(np.array(o["box"]), E.SUPER[o["cls"]]) for o in f] for f in objs]
                    _, ht, ex = match(mb, world, 0); _, hc, _ = match(mb, world, 37)
                    anyd = [[o for o in d] for d in dets]                                   # ทุก detection ของเฟรมนั้น (conf ≥ 0.35)
                    ph = sum(sum(1 for b, c in f if not any(E.SUPER[o["cls"]] == c and b[0] - tol < o["uv"][0] < b[2] + tol and b[1] - tol < o["uv"][1] < b[3] + tol for o in anyd[k])) for k, f in enumerate(mb))
                    r.update(model_recall=round(ht / max(tg, 1), 4), model_recall_chance=round(hc / max(tg, 1), 4), model_unsupported_per_frame=round(ex / len(files), 3),
                             model_phantom_per_frame=round(ph / len(files), 3), models_per_frame=round(sum(len(f) for f in mb) / len(files), 3),
                             model_coast_per_frame=round(sum(o["coast"] for f in objs for o in f) / len(files), 3))
                res.setdefault(st, {})[clip] = r
                print(clip, st, json.dumps(r), flush=True)
    for st, d in res.items():
        n = sum(v["n"] for v in d.values()); tg = sum(v["obj_targets"] for v in d.values()); a = dict(obj_targets=tg)
        keys = set().union(*[set(v) for v in d.values()]) - {"n", "obj_targets"}
        for k in sorted(keys):
            wk = "obj_targets" if "recall" in k else "n"
            a[k] = round(sum(v[k] * v[wk] for v in d.values()) / max(sum(v[wk] for v in d.values()), 1), 4)
        d["all"] = a
    json.dump(res, open(os.path.join(root, "metrics2.json"), "w"), indent=1)
    for st, d in res.items(): print(st, d["all"])


if __name__ == "__main__":
    main()
