"""
ขั้น 4 — ชุด gold (ตรวจด้วยตาคน/ผู้ตรวจ ไม่ใช่ครู) บนคลิป test เท่านั้น
  sheet : สร้างภาพตรวจ (ขยาย 2 เท่า + ไม้บรรทัดพิกัด) พร้อม "ผู้สมัคร" ที่มีเลขกำกับ จากหลายแหล่ง เพื่อไม่ให้เอียงเข้าหาตัวใดตัวหนึ่ง:
            - กลุ่ม WBF ของครูทุกกลุ่มที่ score >= 0.05 (เส้นทึบ = ที่ 03_fuse รับเป็น pseudo-label, เส้นประ = ไม่รับ)
            - detection ของนักเรียนตัวตั้งต้น (yolo11m / yolo11s, conf >= 0.15) ที่ไม่ซ้ำกับข้างบน
          -> gold/cand.json, gold/sheets/<stem>.jpg
  apply : อ่านคำตัดสิน gold/decisions.json แล้วเขียน gold/gold.json + ภาพยืนยัน gold/check/<stem>.jpg
            คำตัดสินต่อภาพ: {"rej":[id], "ok":[id], "cls":{id:"truck"}, "box":{id:[x1,y1,x2,y2]}, "add":[["car",x1,y1,x2,y2]], "ign":[[x1,y1,x2,y2]], "ign_ids":[id]}
            ค่าเริ่มต้น: เส้นทึบ = รับ เว้นแต่อยู่ใน rej ; เส้นประ = ไม่รับ เว้นแต่อยู่ใน ok
            ign = เขตไม่นับคะแนน (กลุ่มไฟ/รถไกลมากที่คนก็ชี้ขาดไม่ได้): detection ที่ตกในเขตนี้ไม่นับทั้งถูกและผิด
  pool  : รอบสอง (หลังเทรน) — รวม detection ที่ "ไม่ตรงกับ gold" ของทุกโมเดลที่เทียบ มาให้ตรวจแบบไม่บอกว่าใครเป็นคนเห็น -> gold/pool.json, gold/pool_sheets/
ใช้:  python 04_gold.py sheet|apply|pool ...
"""
import glob, json, os, sys
import numpy as np, cv2
import ft_common as C

GOLD_FRAMES = {"180913": [10, 62, 88, 114, 140, 166, 192, 218, 270],      # รถติด (9 เฟรม ห่างกัน >= 5 วิ)
               "181513": [20, 70, 120, 150, 260],                          # ถนนโล่ง / ไฟหน้ารถตามหลัง / ทางเข้าอาคาร
               "181914": [6, 18, 30, 42, 54, 66, 78, 150]}                 # ลานจอด (เฟรม 150 = จอดนิ่งแล้ว)
GD = os.path.join(C.OUT, "gold")
COL = {0: (0, 255, 255), 1: (255, 255, 255), 2: (80, 255, 80), 3: (255, 255, 0), 5: (255, 0, 255), 7: (0, 150, 255)}
LET = {0: "p", 1: "y", 2: "c", 3: "m", 5: "b", 7: "t"}
NAME2ID = {v: k for k, v in C.COCO.items()}


def gold_stems():
    return [C.stem(c, f, cam) for c, fs in GOLD_FRAMES.items() for f in fs for cam in C.CAMS]


def draw(im, items, scale=2, ruler=True):
    """items: [(label, cls, box, dashed)]"""
    v = cv2.resize(im, None, fx=scale, fy=scale, interpolation=cv2.INTER_CUBIC)
    for lab, c, b, dashed in items:
        x1, y1, x2, y2 = [int(round(t * scale)) for t in b]; col = COL.get(c, (200, 200, 200))
        if dashed:
            for x in range(x1, x2, 8): cv2.line(v, (x, y1), (min(x + 4, x2), y1), col, 1); cv2.line(v, (x, y2), (min(x + 4, x2), y2), col, 1)
            for y in range(y1, y2, 8): cv2.line(v, (x1, y), (x1, min(y + 4, y2)), col, 1); cv2.line(v, (x2, y), (x2, min(y + 4, y2)), col, 1)
        else: cv2.rectangle(v, (x1, y1), (x2, y2), col, 1)
        if lab:
            ty = y1 - 3 if y1 > 14 else y2 + 12
            cv2.putText(v, lab, (x1, ty), cv2.FONT_HERSHEY_SIMPLEX, 0.42, (0, 0, 0), 3); cv2.putText(v, lab, (x1, ty), cv2.FONT_HERSHEY_SIMPLEX, 0.42, col, 1)
    if ruler:
        h, w = v.shape[:2]
        for x in range(0, C.W, 50):
            cv2.line(v, (x * scale, 0), (x * scale, 6 if x % 100 else 12), (255, 255, 255), 1); cv2.line(v, (x * scale, h - 1), (x * scale, h - (7 if x % 100 else 13)), (255, 255, 255), 1)
            if x % 100 == 0 and x: cv2.putText(v, str(x), (x * scale + 2, 22), cv2.FONT_HERSHEY_SIMPLEX, 0.4, (255, 255, 255), 1); cv2.putText(v, str(x), (x * scale + 2, h - 16), cv2.FONT_HERSHEY_SIMPLEX, 0.4, (255, 255, 255), 1)
        for y in range(0, C.H, 50):
            cv2.line(v, (0, y * scale), (6 if y % 100 else 12, y * scale), (255, 255, 255), 1); cv2.line(v, (w - 1, y * scale), (w - (7 if y % 100 else 13), y * scale), (255, 255, 255), 1)
            if y % 100 == 0 and y: cv2.putText(v, str(y), (14, y * scale + 4), cv2.FONT_HERSHEY_SIMPLEX, 0.4, (255, 255, 255), 1); cv2.putText(v, str(y), (w - 40, y * scale + 4), cv2.FONT_HERSHEY_SIMPLEX, 0.4, (255, 255, 255), 1)
    return v


def sheet():
    import importlib; F = importlib.import_module("03_fuse")
    from ultralytics import YOLO
    os.makedirs(os.path.join(GD, "sheets"), exist_ok=True)
    pseudo, raw = {}, {}; only = sys.argv[2:] or list(GOLD_FRAMES)
    for c in only:
        pseudo.update(json.load(open(os.path.join(C.OUT, "pseudo", c + ".json")))); raw.update(json.load(open(os.path.join(C.OUT, "teacher", c + ".json"))))
    stems = [s for s in gold_stems() if C.parse_stem(s)[0] in only]; ims = {s: cv2.imread(os.path.join(C.DS, "cells", s + ".jpg")) for s in stems}
    extra = {s: [] for s in stems}
    for wn in ("yolo11m.pt", "yolo11s.pt"):
        m = YOLO(os.path.join(C.REPO, "_build", "models", "base", wn))
        for i in range(0, len(stems), 8):
            for s, r in zip(stems[i:i + 8], m.predict([ims[s] for s in stems[i:i + 8]], imgsz=768, conf=0.25, classes=C.IDS, verbose=False, device=0)):
                extra[s] += [(int(c), float(p), b) for c, p, b in zip(r.boxes.cls.cpu().numpy(), r.boxes.conf.cpu().numpy(), r.boxes.xyxy.cpu().numpy())]
    cp = os.path.join(GD, "cand.json"); cand = json.load(open(cp)) if os.path.exists(cp) else {}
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
        L.sort(key=lambda d: (d["box"][0], d["box"][1]))
        cand[s] = L
        cv2.imwrite(os.path.join(GD, "sheets", s + ".jpg"), draw(ims[s], [(f"{i}{LET[d['cls']]}", d["cls"], d["box"], not d["solid"]) for i, d in enumerate(L)]), [cv2.IMWRITE_JPEG_QUALITY, 88])
    json.dump(cand, open(cp, "w"), indent=0)
    print(len(stems), "sheets;", sum(len(v) for v in cand.values()), "candidates;", sum(d["solid"] for v in cand.values() for d in v), "solid")


def apply():
    cand = json.load(open(os.path.join(GD, "cand.json"))); dec = {}
    for p in sorted(glob.glob(os.path.join(GD, "decisions*.json"))): dec.update(json.load(open(p)))
    pool = json.load(open(os.path.join(GD, "pool_decisions.json"))) if os.path.exists(os.path.join(GD, "pool_decisions.json")) else {}
    pcand = json.load(open(os.path.join(GD, "pool.json"))) if pool else {}
    os.makedirs(os.path.join(GD, "check"), exist_ok=True); gold = {}; n = dict(kept=0, rejected_solid=0, promoted_dashed=0, added=0, reclass=0, rebox=0, ign=0, pool_added=0)
    for s in gold_stems():
        if s not in dec: print("missing decision", s); continue
        d = dec[s]; rej, ok = set(d.get("rej", [])), set(d.get("ok", [])); ig = set(d.get("ign_ids", [])); obj = []; ign = [list(b) for b in d.get("ign", [])]
        for i, c in enumerate(cand[s]):
            if i in ig: ign.append(c["box"]); continue
            take = (c["solid"] and i not in rej) or i in ok
            if c["solid"] and i in rej: n["rejected_solid"] += 1
            if not take: continue
            cls = c["cls"]; box = c["box"]
            if str(i) in d.get("cls", {}): cls = NAME2ID[d["cls"][str(i)]]; n["reclass"] += 1
            if str(i) in d.get("box", {}): box = d["box"][str(i)]; n["rebox"] += 1
            n["kept" if c["solid"] else "promoted_dashed"] += 1; obj.append([cls, *box])
        for a in d.get("add", []): obj.append([NAME2ID[a[0]], *a[1:5]]); n["added"] += 1
        pd = pool.get(s, {})
        for a in pd.get("add", []): obj.append([NAME2ID[a[0]], *a[1:5]]); n["pool_added"] += 1
        for i, cn in pd.get("add_ids", {}).items(): obj.append([NAME2ID[cn] if cn else pcand[s][int(i)]["cls"], *pcand[s][int(i)]["box"]]); n["pool_added"] += 1
        ign += [list(b) for b in pd.get("ign", [])] + [pcand[s][i]["box"] for i in pd.get("ign_ids", [])]; n["ign"] += len(ign)
        gold[s] = dict(obj=obj, ign=ign)
        im = cv2.imread(os.path.join(C.DS, "cells", s + ".jpg"))
        cv2.imwrite(os.path.join(GD, "check", s + ".jpg"), draw(im, [(LET[o[0]], o[0], o[1:5], False) for o in obj] + [("ign", -1, b, True) for b in ign], ruler=False), [cv2.IMWRITE_JPEG_QUALITY, 85])
    json.dump(gold, open(os.path.join(GD, "gold.json"), "w"))
    cnt = {}
    for g in gold.values():
        for o in g["obj"]: cnt[C.COCO[o[0]]] = cnt.get(C.COCO[o[0]], 0) + 1
    json.dump(dict(images=len(gold), objects=cnt, edits=n), open(os.path.join(GD, "gold_stats.json"), "w"), indent=1)
    print(len(gold), "images", cnt, n)


def pool():
    """รอบสอง: detection (conf >= 0.30, โดเมน cell) ของทุกโมเดลที่ส่งมา ที่ไม่ตรงกับ gold (IoU < 0.5 กับวัตถุกลุ่มเดียวกัน) และไม่อยู่ในเขตไม่นับ
       รวม/ตัดซ้ำ/สลับลำดับ แล้ววาดให้ตรวจโดยไม่บอกว่าโมเดลไหนเห็น   ใช้: 04_gold.py pool name=weights ...
       คำตัดสิน gold/pool_decisions.json: {stem: {"add_ids": {"3": "car"}, "ign_ids": [1, 2], "add": [...], "ign": [...]}}  (ไม่ระบุ = ผีจริง)"""
    import importlib, random; E = importlib.import_module("07_eval"); F = importlib.import_module("03_fuse")
    gold = json.load(open(os.path.join(GD, "gold.json"))); os.makedirs(os.path.join(GD, "pool_sheets"), exist_ok=True)
    ims = {s: cv2.imread(os.path.join(C.DS, "cells", s + ".jpg")) for s in gold}; P = {s: [] for s in gold}
    jp = os.path.join(GD, "pool_decisions.json"); judged = json.load(open(jp)) if os.path.exists(jp) else {}
    for a in sys.argv[2:]:
        pr = E.predict(a.split("=", 1)[1], ims, 768, conf=0.30)
        for s, g in gold.items():
            for kind, (c, cf, b) in zip([r[2] for r in E.match_image(pr[s], [(o[0], o[1:5]) for o in g["obj"]], g["ign"], 0.5, True)], sorted(pr[s], key=lambda t: -t[1])):
                if kind != "fp": continue
                if any(C.iou(np.array(q[:4], np.float32), np.array(b, np.float32))[0] > 0.5 for q in judged.get(s, {}).get("fp", [])): continue   # ตัดสินไปแล้วว่าเป็นผีจริง
                if any(F.GROUP[q[0]] == F.GROUP[c] and C.iou(np.array(q[1]), np.array(b))[0] > 0.5 for q in P[s]): continue
                P[s].append((c, [round(v, 1) for v in b]))
    rnd = random.Random(0); out = {}
    for s, L in P.items():
        rnd.shuffle(L); L.sort(key=lambda t: t[1][0]); out[s] = [dict(cls=c, box=b) for c, b in L]
        g = gold[s]
        items = [("", o[0], o[1:5], False) for o in g["obj"]] + [(f"{i}{LET[d['cls']]}", -1 if False else d["cls"], d["box"], True) for i, d in enumerate(out[s])]
        if L: cv2.imwrite(os.path.join(GD, "pool_sheets", s + ".jpg"), draw(ims[s], items), [cv2.IMWRITE_JPEG_QUALITY, 88])
    json.dump(out, open(os.path.join(GD, "pool.json"), "w"), indent=0)
    print("pool:", sum(len(v) for v in out.values()), "unmatched detections on", sum(1 for v in out.values() if v), "images")
    for s, L in out.items():
        if L: print(s, " ".join(f"{i}{LET[d['cls']]}[{d['box'][0]:.0f},{d['box'][1]:.0f},{d['box'][2]:.0f},{d['box'][3]:.0f}]" for i, d in enumerate(L)))


def show():
    """พิมพ์ตารางผู้สมัครของภาพ (ใช้คู่กับภาพ sheet ตอนตรวจ)"""
    cand = json.load(open(os.path.join(GD, "cand.json")))
    for s in sys.argv[2:]:
        print(s)
        for i, d in enumerate(cand[s]): print(f"  {i:2d} {'S' if d['solid'] else '-'} {C.COCO[d['cls']][:5]:5s} {d['score']:.2f}{d['src']} [{d['box'][0]:.0f},{d['box'][1]:.0f},{d['box'][2]:.0f},{d['box'][3]:.0f}]")


if __name__ == "__main__":
    {"sheet": sheet, "apply": apply, "show": show, "pool": pool}[sys.argv[1]]()
