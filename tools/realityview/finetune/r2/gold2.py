"""
รอบ 2 — ชุด gold ใหม่ = กลางวัน (คลิป test ของ 2026-12-03, ตรวจใหม่ทั้งหมด) + กลางคืน (88 ช่องของ gold รอบ 1 จากคลิป test รอบ 1; คัดลอกแล้ว pool ซ้ำกับโมเดลรอบ 2)
  pick   : เลือกเฟรมกลางวัน 5 เฟรม/คลิป test (แบ่งคลิปเป็น 5 ช่วงเวลา เอาเฟรมที่ครูเห็นวัตถุมากสุดในช่วง; ห่างกัน >= 4 วิ) -> gold/frames.json
  sheet  : ภาพตรวจ "หนึ่งเฟรม = 4 กล้อง (2x2, ขยาย 1.5 เท่า)" + ผู้สมัครจาก ครู (ทึบ=pseudo รับ, ประ=ไม่รับ), base_m, base_s, ft_s รอบ 1 (cell 768, conf>=0.25) -> gold/cand.json, gold/sheets/
  apply  : gold/decisions_*.json (+ pool_decisions*.json) -> gold/gold.json (รวมกลางคืนจาก gold รอบ 1) + gold/check/
  pool   : detection (cell 768 conf>=0.30 และ view 640 conf>=0.30 แปลงไม่ได้ -> ใช้ cell เท่านั้น) ของทุกโมเดลที่ส่งมา ที่ไม่ตรง gold -> gold/pool.json + pool_sheets/ (ไม่บอกว่าใครเห็น)
  show   : พิมพ์ตารางผู้สมัคร
ใช้ (FT_ROUND=2): python r2/gold2.py pick|sheet|apply|pool|show ...
"""
import glob, importlib, json, os, random, sys
import numpy as np, cv2
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
G1 = importlib.import_module("04_gold"); F = importlib.import_module("03_fuse")
assert C.R2, "set FT_ROUND=2"
# คลาสพิเศษของ gold รอบ 2: 72 = "pickup" (กระบะ) — COCO นับเป็น truck แต่มองจากด้านหน้าแยกจาก SUV ไม่ได้ และ rv3 ควรวาดเป็นรถขนาด car
#   โหมดรวมสี่ล้อ: นับเป็นรถสี่ล้อ ; โหมด strict: ทำนาย car หรือ truck ก็ไม่ผิด (ดู eval2.neutral_pickups)
PICKUP = 72; G1.NAME2ID["pickup"] = PICKUP; G1.LET[PICKUP] = "k"; G1.COL[PICKUP] = (0, 200, 255); NAMES = {**C.COCO, PICKUP: "pickup"}
GD = os.path.join(C.OUT, "gold"); R1G = os.path.join(C.REPO, "_drive", "ft_eval", "gold")
S = 1.5


def frames():
    return json.load(open(os.path.join(GD, "frames.json")))


def day_stems():
    return [C.stem(c, f, cam) for c, fs in frames().items() for f in fs for cam in C.CAMS]


def cell(s):
    for d in (C.DS, os.path.join(C.REPO, "_drive", "ft_eval", "dataset")):
        p = os.path.join(d, "cells", s + ".jpg")
        if os.path.exists(p): return cv2.imread(p)
    raise FileNotFoundError(s)


def pick():
    os.makedirs(GD, exist_ok=True); out = {}
    for clip in C.DAY_TEST:
        raw = json.load(open(os.path.join(C.OUT, "teacher", clip + ".json"))); cnt = {}
        for s, rows in raw.items():
            _, f, cam = C.parse_stem(s)
            cnt[f] = cnt.get(f, 0) + sum(1 for d in F.wbf(rows) if d["score"] >= 0.3 and not F.bad_region(cam, d))
        fs = sorted(cnt); n = len(fs); sel = []
        for k in range(5):
            seg = [f for f in fs[k * n // 5:(k + 1) * n // 5] if not sel or f - sel[-1] >= 20]
            if seg: sel.append(max(seg, key=lambda f: (cnt[f], -f)))
        out[clip] = sel; print(clip, sel, [cnt[f] for f in sel])
    json.dump(out, open(os.path.join(GD, "frames.json"), "w"))


def draw(im, items, scale=S, ruler=True):
    """เหมือน 04_gold.draw แต่รองรับ scale ไม่เป็นจำนวนเต็ม"""
    v = G1.draw(im, items, scale=scale, ruler=False)
    if ruler:
        h, w = v.shape[:2]; I = lambda t: int(round(t * scale))
        for x in range(0, C.W, 50):
            cv2.line(v, (I(x), 0), (I(x), 6 if x % 100 else 12), (255, 255, 255), 1); cv2.line(v, (I(x), h - 1), (I(x), h - (7 if x % 100 else 13)), (255, 255, 255), 1)
            if x % 100 == 0 and x: cv2.putText(v, str(x), (I(x) + 2, 22), cv2.FONT_HERSHEY_SIMPLEX, 0.4, (255, 255, 255), 1); cv2.putText(v, str(x), (I(x) + 2, h - 16), cv2.FONT_HERSHEY_SIMPLEX, 0.4, (255, 255, 255), 1)
        for y in range(0, C.H, 50):
            cv2.line(v, (0, I(y)), (6 if y % 100 else 12, I(y)), (255, 255, 255), 1); cv2.line(v, (w - 1, I(y)), (w - (7 if y % 100 else 13), I(y)), (255, 255, 255), 1)
            if y % 100 == 0 and y: cv2.putText(v, str(y), (14, I(y) + 4), cv2.FONT_HERSHEY_SIMPLEX, 0.4, (255, 255, 255), 1); cv2.putText(v, str(y), (w - 40, I(y) + 4), cv2.FONT_HERSHEY_SIMPLEX, 0.4, (255, 255, 255), 1)
    return v


def grid(panels):
    """4 ภาพ (front, rear / left, right) -> 2x2"""
    return np.vstack([np.hstack(panels[:2]), np.hstack(panels[2:])])


def titled(v, t):
    cv2.rectangle(v, (0, 0), (len(t) * 9 + 8, 18), (0, 0, 0), -1); cv2.putText(v, t, (4, 14), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (255, 255, 255), 1); return v


def sheet():
    from ultralytics import YOLO
    os.makedirs(os.path.join(GD, "sheets"), exist_ok=True); FR = frames(); stems = day_stems(); ims = {s: cell(s) for s in stems}
    pseudo, raw = {}, {}
    for c in FR:
        pseudo.update(json.load(open(os.path.join(C.OUT, "pseudo", c + ".json")))); raw.update(json.load(open(os.path.join(C.OUT, "teacher", c + ".json"))))
    extra = {s: [] for s in stems}
    for wn in ("base/yolo11m.pt", "base/yolo11s.pt", "ex2_finetune/yolo11s_ex2.pt"):
        m = YOLO(os.path.join(C.REPO, "_build", "models", wn))
        for i in range(0, len(stems), 8):
            for s, r in zip(stems[i:i + 8], m.predict([ims[s] for s in stems[i:i + 8]], imgsz=768, conf=0.25, classes=C.IDS, verbose=False, device=0)):
                extra[s] += [(int(c), float(p), b) for c, p, b in zip(r.boxes.cls.cpu().numpy(), r.boxes.conf.cpu().numpy(), r.boxes.xyxy.cpu().numpy())]
    cand = {}
    for s in stems:
        cam = C.parse_stem(s)[2]; L = []
        for l in pseudo[s]["lab"]: L.append(dict(cls=l[0], box=l[1:5], score=l[5], solid=1, src="T"))
        for d in F.wbf(raw[s]):
            if d["score"] < 0.13 or F.bad_region(cam, d): continue
            if any(F.GROUP[q["cls"]] == d["g"] and C.iou(np.array(q["box"]), d["box"])[0] > 0.5 for q in L): continue
            L.append(dict(cls=d["cls"], box=[round(float(v), 1) for v in d["box"]], score=round(d["score"], 3), solid=0, src="t"))
        for c, p, b in sorted(extra[s], key=lambda t: -t[1]):
            if C.on_ego(cam, b) or (b[2] - b[0]) * (b[3] - b[1]) > 0.6 * C.W * C.H or any(F.GROUP[q["cls"]] == F.GROUP[c] and C.iou(np.array(q["box"]), b)[0] > 0.5 for q in L): continue
            L.append(dict(cls=c, box=[round(float(v), 1) for v in b], score=round(p, 3), solid=0, src="s"))
        L.sort(key=lambda d: (d["box"][0], d["box"][1])); cand[s] = L
    json.dump(cand, open(os.path.join(GD, "cand.json"), "w"), indent=0)
    for c, fs in FR.items():
        for f in fs:
            P = [titled(draw(ims[C.stem(c, f, cam)], [(f"{i}{G1.LET[d['cls']]}", d["cls"], d["box"], not d["solid"]) for i, d in enumerate(cand[C.stem(c, f, cam)])]), f"{cam} {c[9:]} f{f}") for cam in C.CAMS]
            cv2.imwrite(os.path.join(GD, "sheets", f"{c}_{f:04d}.jpg"), grid(P), [cv2.IMWRITE_JPEG_QUALITY, 90])
    print(len(stems), "cells;", sum(len(v) for v in cand.values()), "candidates;", sum(d["solid"] for v in cand.values() for d in v), "solid")


def show():
    cand = json.load(open(os.path.join(GD, "cand.json")))
    for a in sys.argv[2:]:
        for s in sorted(cand):
            if not s.startswith(a): continue
            print(s)
            for i, d in enumerate(cand[s]): print(f"  {i:2d} {'S' if d['solid'] else '-'} {C.COCO[d['cls']][:5]:5s} {d['score']:.2f}{d['src']} [{d['box'][0]:.0f},{d['box'][1]:.0f},{d['box'][2]:.0f},{d['box'][3]:.0f}]")


def apply():
    cand = json.load(open(os.path.join(GD, "cand.json"))); dec = {}
    for p in sorted(glob.glob(os.path.join(GD, "decisions*.json"))): dec.update(json.load(open(p)))
    pool = {}
    for p in sorted(glob.glob(os.path.join(GD, "pool_decisions*.json"))):
        for s, d in json.load(open(p)).items(): pool.setdefault(s, []).append((os.path.basename(p).replace("_decisions", ""), d))
    pc = {os.path.basename(p): json.load(open(p)) for p in glob.glob(os.path.join(GD, "pool*.json")) if "decisions" not in p}
    os.makedirs(os.path.join(GD, "check"), exist_ok=True); n = dict(kept=0, rejected_solid=0, promoted_dashed=0, added=0, reclass=0, rebox=0, ign=0, pool_added=0, pool_ign=0)
    gold = {s: dict(obj=[list(o) for o in g["obj"]], ign=[list(b) for b in g["ign"]]) for s, g in json.load(open(os.path.join(R1G, "gold.json"))).items()}   # กลางคืน: gold รอบ 1
    for s in day_stems():
        if s not in dec: print("missing decision", s); continue
        d = dec[s]; rej, ok = set(d.get("rej", [])), set(d.get("ok", [])); ig = set(d.get("ign_ids", [])); obj = []; ign = [list(b) for b in d.get("ign", [])]
        for i, c in enumerate(cand[s]):
            if i in ig: ign.append(c["box"]); continue
            take = (c["solid"] and i not in rej) or i in ok
            if c["solid"] and i in rej: n["rejected_solid"] += 1
            if not take: continue
            cls = c["cls"]; box = c["box"]
            if str(i) in d.get("cls", {}): cls = G1.NAME2ID[d["cls"][str(i)]]; n["reclass"] += 1
            if str(i) in d.get("box", {}): box = d["box"][str(i)]; n["rebox"] += 1
            n["kept" if c["solid"] else "promoted_dashed"] += 1; obj.append([cls, *box])
        for a in d.get("add", []): obj.append([G1.NAME2ID[a[0]], *a[1:5]]); n["added"] += 1
        gold[s] = dict(obj=obj, ign=ign)
    for s, L in pool.items():
        for fn, pd in L:
            pcand = pc[fn][s]
            for a in pd.get("add", []): gold[s]["obj"].append([G1.NAME2ID[a[0]], *a[1:5]]); n["pool_added"] += 1
            for i, cn in pd.get("add_ids", {}).items(): gold[s]["obj"].append([G1.NAME2ID[cn] if cn else pcand[int(i)]["cls"], *pcand[int(i)]["box"]]); n["pool_added"] += 1
            add = [list(b) for b in pd.get("ign", [])] + [pcand[i]["box"] for i in pd.get("ign_ids", [])]; gold[s]["ign"] += add; n["pool_ign"] += len(add)
    n["ign"] = sum(len(g["ign"]) for g in gold.values())
    json.dump(gold, open(os.path.join(GD, "gold.json"), "w"))
    for s, g in gold.items():
        cv2.imwrite(os.path.join(GD, "check", s + ".jpg"), G1.draw(cell(s), [(G1.LET[o[0]], o[0], o[1:5], False) for o in g["obj"]] + [("ign", -1, b, True) for b in g["ign"]], ruler=False), [cv2.IMWRITE_JPEG_QUALITY, 85])
    cnt = {"day": {}, "night": {}}
    for s, g in gold.items():
        k = "day" if C.is_day(C.parse_stem(s)[0]) else "night"; cnt[k]["images"] = cnt[k].get("images", 0) + 1
        for o in g["obj"]: cnt[k][NAMES[o[0]]] = cnt[k].get(NAMES[o[0]], 0) + 1
    json.dump(dict(images=len(gold), objects=cnt, edits=n), open(os.path.join(GD, "gold_stats.json"), "w"), indent=1)
    print(len(gold), "images", cnt, n)


def pool():
    """ใช้: gold2.py pool <tag> name=weights ...   -> gold/pool_<tag>.json, gold/pool_sheets_<tag>/ ; คำตัดสินเขียนที่ gold/pool_decisions_<tag>*.json (ไม่ระบุ = ผีจริง)"""
    E = importlib.import_module("07_eval"); tag = sys.argv[2]
    gold = json.load(open(os.path.join(GD, "gold.json"))); sd = os.path.join(GD, f"pool_sheets_{tag}"); os.makedirs(sd, exist_ok=True)
    ims = {s: cell(s) for s in gold}; P = {s: [] for s in gold}; V = C.ViewMap()
    seen = {}                                                   # กรอบที่เคยถูกตรวจในรอบ pool ก่อน ๆ (ทุกคำตัดสิน รวมที่ปล่อยเป็นผี) ไม่ต้องตรวจซ้ำ
    for p in glob.glob(os.path.join(GD, "pool_*.json")) + [os.path.join(R1G, "pool.json"), os.path.join(R1G, "pool_round1.json")]:
        if "decisions" in p or not os.path.exists(p): continue
        for s, L in json.load(open(p)).items(): seen.setdefault(s, []).extend(d["box"] for d in L)
    for a in sys.argv[3:]:
        w = a.split("=", 1)[1]
        pr = E.predict(w, ims, 768, conf=0.30)
        for s, g in gold.items():
            for kind, (c, cf, b) in zip([r[2] for r in E.match_image(pr[s], [(o[0], o[1:5]) for o in g["obj"]], g["ign"], 0.5, True)], sorted(pr[s], key=lambda t: -t[1])):
                if kind != "fp": continue
                if any(C.iou(np.array(q, np.float32), np.array(b, np.float32))[0] > 0.5 for q in seen.get(s, [])): continue
                if any(F.GROUP[q[0]] == F.GROUP[c] and C.iou(np.array(q[1]), np.array(b))[0] > 0.5 for q in P[s]): continue
                P[s].append((c, [round(v, 1) for v in b]))
    rnd = random.Random(0); out = {}
    for s, L in P.items():
        rnd.shuffle(L); L.sort(key=lambda t: t[1][0]); out[s] = [dict(cls=c, box=b) for c, b in L]
    json.dump(out, open(os.path.join(GD, f"pool_{tag}.json"), "w"), indent=0)
    byf = {}
    for s in gold: byf.setdefault(C.parse_stem(s)[:2], []).append(s)
    k = 0
    for (c, f), ss in sorted(byf.items()):
        if not any(out[s] for s in ss): continue
        Pn = []
        for cam in C.CAMS:
            s = C.stem(c, f, cam); g = gold[s]
            Pn.append(titled(draw(ims[s], [("", o[0], o[1:5], False) for o in g["obj"]] + [(f"{i}{G1.LET[d['cls']]}", d["cls"], d["box"], True) for i, d in enumerate(out[s])]), f"{cam} {c} f{f}"))
        cv2.imwrite(os.path.join(sd, f"{c}_{f:04d}.jpg"), grid(Pn), [cv2.IMWRITE_JPEG_QUALITY, 90]); k += 1
    print("pool:", sum(len(v) for v in out.values()), "unmatched detections on", sum(1 for v in out.values() if v), "cells,", k, "sheets")
    for s, L in sorted(out.items()):
        if L: print(s, " ".join(f"{i}{G1.LET[d['cls']]}[{d['box'][0]:.0f},{d['box'][1]:.0f},{d['box'][2]:.0f},{d['box'][3]:.0f}]" for i, d in enumerate(L)))


if __name__ == "__main__":
    {"pick": pick, "sheet": sheet, "apply": apply, "show": show, "pool": pool}[sys.argv[1]]()
