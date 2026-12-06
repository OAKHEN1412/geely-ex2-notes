"""
ขั้น 3 — รวมผลครูเป็น pseudo-label
  A. WBF ต่อภาพ ข้าม 7 pass (2 ตระกูล: YOLO11x, RT-DETR-L): จับกลุ่มกรอบที่ซ้อนกัน (IoU>=0.55) ภายในกลุ่มประเภท (รถ 4 ล้อ / สองล้อ / คน)
     คะแนนต่อตระกูล = เฉลี่ย conf ของ 2 pass ที่ดีที่สุด (TTA ต้องเห็นตรงกัน >= 2 pass จึงได้เต็ม), ประเภท = โหวตถ่วง conf
  B. ทิ้งกรอบบนตัวถังรถเรา (ลายพรางกันชน) และกรอบเล็กที่คราบกลางเลนส์กล้องหน้า
  C. ความต่อเนื่องตามเวลา (ต่อกล้อง ต่อคลิป, เฟรมห่าง 0.4 วิ): ต่อเป็นสาย (tracklet) ด้วย IoU/ระยะศูนย์กลาง
       - มั่นใจในเฟรมเอง: สองตระกูลเห็นตรงกัน (เฉลี่ย >= 0.25; คน/สองล้อ 0.20) หรือ ตระกูลเดียวแต่ชัด (>= 0.55)
       - กู้วัตถุไกล/จาง/มืด: ตระกูลเดียวเห็นแบบอ่อน (>= 0.20; คน/สองล้อ 0.15) แต่อยู่ในสายที่มี >= 3 เฟรมในหน้าต่าง ±2 และสายนั้นเคยชัด (>= 0.35) -> รับ
       - ตัดกะพริบ: โผล่เฟรมเดียว ไม่มีสายรองรับ และไม่ชัดมาก (< 0.55) -> ไม่รับ (เป็นเขต "ไม่แน่ใจ")
       - อุดรู: สายหายไป 1 เฟรม ระหว่างสองเฟรมที่รับแล้วและกรอบแทบไม่ขยับ -> เติมกรอบเฉลี่ย
       - ประเภทของรถ 4 ล้อ ใช้เสียงข้างมากของทั้งสาย (กัน car/truck สลับไปมา)
  ผล: _drive/ft_eval/pseudo/<clip>.json = {stem: {"lab": [[cls,x1,y1,x2,y2,score,src]], "ign": [[x1,y1,x2,y2,score,cls]]}}
      src: 0 = มั่นใจในเฟรมเอง, 1 = กู้ด้วยเวลา, 2 = อุดรู
ใช้:  python 03_fuse.py [clip ...]
"""
import glob, json, os, sys
import numpy as np
import ft_common as C

PW = np.array([1.0, 1.0, 0.8, 0.9, 1.0, 1.0, 0.9])          # น้ำหนักคะแนนต่อ pass
BW = np.array([1.0, 1.0, 1.0, 0.25, 1.0, 1.0, 0.25])         # น้ำหนักตำแหน่งกรอบ (pass ภาพเสมือนกรอบหลวมกว่า)
FAM = np.array([0, 0, 0, 0, 1, 1, 1])
GROUP = {0: 0, 1: 1, 3: 1, 2: 2, 5: 2, 7: 2}                 # คน / สองล้อ / สี่ล้อ
IGN = 0.09                                                   # score ต่ำกว่านี้ทิ้งเลย (ไม่เป็นแม้แต่เขตไม่แน่ใจ)
BLOB = ((400, 207), (30, 42))


def pre_nms(r):
    """RT-DETR ไม่มี NMS: กรอบเดียวกันออกหลายคลาส/หลายกรอบซ้อน -> ต่อ pass เก็บกรอบ conf สูงสุดในกลุ่มประเภท (IoU>0.6) และโอนเสียงโหวตคลาสให้ตัวที่เก็บ"""
    G = np.array([GROUP[int(c)] for c in r[:, 1]]); key = r[:, 0].astype(int) * 10 + G
    kb = np.zeros((0, 4), np.float32); kk = np.zeros(0, int); ki = []; votes = []
    for i, row in enumerate(r):
        j = None
        if len(ki):
            v = C.iou(row[3:7], kb); v[kk != key[i]] = 0; j = int(v.argmax()) if v.max() > 0.6 else None
        if j is None: kb = np.concatenate([kb, row[None, 3:7]]); kk = np.append(kk, key[i]); ki.append(i); votes.append({int(row[1]): float(row[2])})
        else: votes[j][int(row[1])] = max(votes[j].get(int(row[1]), 0.0), float(row[2]))
    return r[ki], votes


def wbf(rows):
    """rows: [[pass, cls, conf, x1,y1,x2,y2]] -> [dict(cls, box, score, fy, fr, smax, npass, votes, g)]
    fy / fr = ค่าเฉลี่ย conf ของ 2 pass ที่ดีที่สุดในตระกูล YOLO / RT-DETR (ต้องมี TTA เห็นตรงกันอย่างน้อย 2 pass จึงได้คะแนนเต็ม)"""
    out = []
    if not rows: return out
    r = np.array(rows, np.float32); r = r[np.argsort(-r[:, 2])]
    r, rv = pre_nms(r)
    cl = []; CB = np.zeros((0, 4), np.float32); CG = np.zeros(0, int)        # cluster: dict(g, idx[], ps) + กรอบ/กลุ่มเป็นอาร์เรย์
    for i, row in enumerate(r):
        g = GROUP[int(row[1])]; bi = None; thr = 0.45 if int(row[0]) in (3, 6) else 0.55     # pass ภาพเสมือนกรอบหลวมกว่า
        if len(cl):
            v = C.iou(row[3:7], CB); v[CG != g] = 0
            for k in np.argsort(-v):
                if v[k] < thr: break
                if int(row[0]) not in cl[k]["ps"]: bi = int(k); break                       # หนึ่ง pass ลงได้หนึ่งกรอบต่อกลุ่ม
        if bi is None: cl.append(dict(g=g, idx=[i], ps={int(row[0])})); CB = np.concatenate([CB, row[None, 3:7]]); CG = np.append(CG, g)
        else:
            c = cl[bi]; c["idx"].append(i); c["ps"].add(int(row[0]))
            m = r[c["idx"]]; w = m[:, 2] * BW[m[:, 0].astype(int)]; CB[bi] = (m[:, 3:7] * w[:, None]).sum(0) / w.sum()
    for k, c in enumerate(cl):
        m = r[c["idx"]]; p = m[:, 0].astype(int); votes = {}
        for i in c["idx"]:
            for kc, cf in rv[i].items(): votes[kc] = votes.get(kc, 0.0) + cf
        top2 = lambda f: float(np.sort(np.concatenate([m[FAM[p] == f, 2], [0, 0]]))[-2:].mean())
        fy, fr = top2(0), top2(1); smax = max(fy, fr); both = (fy + fr) / 2 if min(fy, fr) >= 0.1 else 0.0
        out.append(dict(cls=max(votes, key=votes.get), box=CB[k].copy(), score=max(both, 0.6 * smax), both=both, smax=smax, fy=fy, fr=fr, npass=len(c["ps"]), votes=votes, g=c["g"]))
    out.sort(key=lambda d: -d["score"]); keep = []                            # ตัดเศษ: ซ้ำเกือบสนิท หรือ "ชิ้นส่วน" ที่จมอยู่ในกรอบที่คะแนนสูงกว่า
    area = lambda b: max((b[2] - b[0]) * (b[3] - b[1]), 1e-6)
    for d in out:
        drop = False
        for k in keep:
            if k["g"] != d["g"]: continue
            if C.iou(k["box"], d["box"])[0] > 0.7: drop = True; break
            ix = max(0, min(k["box"][2], d["box"][2]) - max(k["box"][0], d["box"][0])); iy = max(0, min(k["box"][3], d["box"][3]) - max(k["box"][1], d["box"][1]))
            if ix * iy / area(d["box"]) >= 0.8 and 0.3 < area(d["box"]) / area(k["box"]) < 0.85 and d["score"] < 0.8 * k["score"]: drop = True; break
        if not drop: keep.append(d)
    return keep


def bad_region(cam, d):
    b = d["box"]; w, h = b[2] - b[0], b[3] - b[1]
    if w < 5 or h < 5: return True
    if w <= 14 and (b[0] <= 2 or b[2] >= C.W - 2): return True                              # เศษแคบติดขอบซ้าย/ขวา (เช่นขอบตัวถัง/ไฟท้ายเราในกล้องหลัง ที่ครูเรียกว่า car ทุกเฟรม)
    if C.on_ego(cam, b): return True
    if w * h > 0.3 * C.W * C.H and not d.get("_clipped"):
        # กรอบใหญ่ (รถที่จอด/วิ่งชิดข้าง): ครูมักลากกรอบลงไปครอบตัวรถเราด้วย -> ตัดกรอบให้เหลือเฉพาะส่วนที่ไม่ใช่ตัวรถเรา แทนที่จะทิ้งทั้งกรอบ
        x1, y1, x2, y2 = int(max(b[0], 0)), int(max(b[1], 0)), int(min(b[2], C.W)), int(min(b[3], C.H)); ef = C.ego_free(cam)[y1:y2, x1:x2]
        rows = np.where(ef.mean(1) >= 0.5)[0]
        if len(rows) < 5: return True
        cols = np.where(ef[rows[0]:rows[-1] + 1].mean(0) >= 0.5)[0]
        if len(cols) < 5: return True
        nb = [float(x1 + cols[0]), float(y1 + rows[0]), float(x1 + cols[-1] + 1), float(y1 + rows[-1] + 1)]
        if isinstance(b, np.ndarray): b[:] = nb
        else: d["box"] = b = nb
        d["_clipped"] = 1; w, h = b[2] - b[0], b[3] - b[1]
    if w * h > 0.8 * C.W * C.H: return True
    if w * h > 0.4 * C.W * C.H and b[0] < 8 and b[2] > C.W - 8: return True                                                                   # กรอบเต็มภาพ = ตัวรถเรา/ทั้งฉาก
    if cam == "front":
        cx, cy = (b[0] + b[2]) / 2, (b[1] + b[3]) / 2
        if ((cx - BLOB[0][0]) / BLOB[1][0]) ** 2 + ((cy - BLOB[0][1]) / BLOB[1][1]) ** 2 < 1 and w < 70 and h < 90: return True
    return False


def link(prev, cur):
    """จับคู่กลุ่มของเฟรมก่อน -> เฟรมนี้ (greedy ตาม IoU; กรอบเล็กใช้ระยะศูนย์กลางเทียบขนาด)"""
    cand = []
    area = lambda b: max((b[2] - b[0]) * (b[3] - b[1]), 1.0)
    for i, a in enumerate(prev):
        for j, b in enumerate(cur):
            if a["g"] != b["g"]: continue
            v = C.iou(a["box"], b["box"])[0]
            ca, cb = (a["box"][:2] + a["box"][2:]) / 2, (b["box"][:2] + b["box"][2:]) / 2
            dist = np.hypot(*(ca - cb)) / max(np.sqrt(area(a["box"])), 8.0)
            sr = area(b["box"]) / area(a["box"])
            if (v >= 0.25 or dist < 0.8) and 0.4 < sr < 2.5: cand.append((v - 0.3 * dist, i, j))
    ui, uj, m = set(), set(), {}
    for _, i, j in sorted(cand, reverse=True):
        if i in ui or j in uj: continue
        ui.add(i); uj.add(j); m[j] = i
    return m


def process(clip, raw):
    out = {}
    for cam in C.CAMS:
        frames = sorted(C.parse_stem(s)[1] for s in raw if C.parse_stem(s)[2] == cam)
        seq = [[d for d in wbf(raw[C.stem(clip, f, cam)]) if d["score"] >= IGN and not bad_region(cam, d)] for f in frames]
        tid = 0                                                                              # ต่อสาย
        for k, ds in enumerate(seq):
            m = link(seq[k - 1], ds) if k and frames[k] - frames[k - 1] <= 2 * C.STRIDE else {}
            for j, d in enumerate(ds):
                if j in m: d["tid"] = seq[k - 1][m[j]]["tid"]
                else: d["tid"] = tid; tid += 1
        tr = {}
        for k, ds in enumerate(seq):
            for d in ds: tr.setdefault(d["tid"], []).append((k, d))
        for t, items in tr.items():
            ks = [k for k, _ in items]; best = max(d["smax"] for _, d in items); votes = {}
            for _, d in items:
                for c, v in d["votes"].items(): votes[c] = votes.get(c, 0.0) + v
            tcls = max(votes, key=votes.get)
            for k, d in items:
                d["tlen"] = len(items); d["tbest"] = best
                d["near"] = sum(1 for q in ks if abs(q - k) <= 2)                          # จำนวนเฟรมของสายในหน้าต่าง ±2 (รวมตัวเอง)
                if d["g"] == 2 and len(items) >= 3: d["cls"] = tcls
                elif d["g"] != 2 and len(items) >= 3 and votes[tcls] > 1.5 * d["votes"].get(d["cls"], 0): d["cls"] = tcls
        for k, ds in enumerate(seq):
            for d in ds:
                vru = d["g"] != 2                                                           # คน/สองล้อ: ครูเห็นยากกว่า -> เกณฑ์ต่ำลงเล็กน้อย
                sure = d["both"] >= (0.20 if vru else 0.25) or d["smax"] >= 0.55
                if sure and d["near"] == 1 and d["smax"] < 0.55 and len(seq) > 2: sure = False     # กะพริบเฟรมเดียว
                per = d["g"] == 0                                                           # "คน" ที่ครูไม่มั่นใจมักเป็นกรวย/เสา/เงา -> กู้ด้วยความต่อเนื่องเฉพาะสายที่เคยเห็นชัดจริง
                rec = (not sure) and d["smax"] >= (0.20 if per else 0.15 if vru else 0.20) and d["near"] >= 3 and d["tbest"] >= (0.50 if per else 0.35)
                d["src"] = 0 if sure else (1 if rec else -1)
        fills = {k: [] for k in range(len(seq))}                                             # อุดรู 1 เฟรม
        for t, items in tr.items():
            for (ka, a), (kb, b) in zip(items[:-1], items[1:]):
                if kb - ka == 2 and a["src"] >= 0 and b["src"] >= 0 and C.iou(a["box"], b["box"])[0] >= 0.5:
                    fills[ka + 1].append(dict(cls=a["cls"], box=(a["box"] + b["box"]) / 2, score=min(a["score"], b["score"]), src=2, g=a["g"]))
        for k, f in enumerate(frames):
            lab = [d for d in seq[k] if d["src"] >= 0]
            for d in fills[k]:
                if not any(q["g"] == d["g"] and C.iou(d["box"], q["box"])[0] > 0.4 for q in lab): lab.append(d)
            lab.sort(key=lambda d: -d["score"]); keep = []                                   # กันซ้ำในกลุ่มประเภทเดียวกัน (คนขี่ทับมอเตอร์ไซค์ = ปกติ ไม่ตัด)
            for d in lab:
                if not any(q["g"] == d["g"] and C.iou(d["box"], q["box"])[0] > 0.6 for q in keep): keep.append(d)
            ign = [d for d in seq[k] if d["src"] < 0 and not any(q["g"] == d["g"] and C.iou(d["box"], q["box"])[0] > 0.5 for q in keep)]
            r4 = lambda b: [round(float(v), 1) for v in np.clip(b, 0, [C.W, C.H, C.W, C.H])]
            out[C.stem(clip, f, cam)] = dict(lab=[[d["cls"], *r4(d["box"]), round(d["score"], 3), d["src"]] for d in keep],
                                             ign=[[*r4(d["box"]), round(d["score"], 3), d["cls"]] for d in ign])
    return out


def main():
    od = os.path.join(C.OUT, "pseudo"); os.makedirs(od, exist_ok=True); want = sys.argv[1:]
    for p in sorted(glob.glob(os.path.join(C.OUT, "teacher", "*.json"))):
        clip = os.path.basename(p)[:-5]
        if want and clip not in want: continue
        res = process(clip, json.load(open(p))); json.dump(res, open(os.path.join(od, clip + ".json"), "w"))
        n = {}
        for v in res.values():
            for l in v["lab"]: n[f"{C.COCO[l[0]]}/{l[6]}"] = n.get(f"{C.COCO[l[0]]}/{l[6]}", 0) + 1
            n["ign"] = n.get("ign", 0) + len(v["ign"])
        print(clip, len(res), "imgs", dict(sorted(n.items())), flush=True)


if __name__ == "__main__": main()
