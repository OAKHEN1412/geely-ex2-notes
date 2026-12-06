"""
ขั้น 5 — สร้างชุดข้อมูลแบบ YOLO จาก pseudo-label  ->  _drive/ft_eval/dataset/yolo/{images,labels}/{train,val,test}/
  ต่อเฟรมต่อกล้อง มี 2 ภาพ (สองโดเมนที่ท่อจริงป้อนให้ตัวตรวจจับ):
     c_<stem>.jpg = ช่องตาปลาดิบ 768x480
     v_<stem>.jpg = ภาพเสมือน equirect ของ rv3 (448x266 ขยายเป็น 640x380 เหมือนใน rv3.detections) กรอบแปลงด้วยเรขาคณิตเดียวกับท่อ
  label ใช้เลขคลาส COCO เดิม (0,1,2,3,5,7) เพื่อให้น้ำหนักใหม่เสียบแทนของเดิมในท่อได้เลย
  เฉพาะ train: เขต "ไม่แน่ใจ" ของครู (กรอบเล็กที่ไม่ได้รับเป็น label) ถูกเบลอทิ้ง เพื่อไม่ให้กลายเป็นตัวอย่างลบที่ผิด
ใช้:  python 05_build.py
"""
import glob, json, os, shutil
import numpy as np, cv2
import ft_common as C

YD = os.path.join(C.DS, "yolo")
MAX_IGN_AREA = 0.08 * C.W * C.H
GROUP = {0: 0, 1: 1, 3: 1, 2: 2, 5: 2, 7: 2}


def blur_regions(im, boxes):
    if not boxes: return im
    out = im.copy(); bl = cv2.GaussianBlur(im, (0, 0), 9)
    for x1, y1, x2, y2 in boxes:
        a, b, c, d = max(int(x1) - 3, 0), max(int(y1) - 3, 0), min(int(x2) + 4, C.W), min(int(y2) + 4, C.H)
        out[b:d, a:c] = bl[b:d, a:c]
    return out


def clean(lab, t1=0.2, t2=0.3):
    """รอบ 2 — กรอง pseudo-label ก่อนใช้เทรน (วัดกับ gold กลางวัน: precision ของป้าย 0.74 -> 0.87 เสีย TP 2%; กลางคืน 0.89 -> 0.95)
       ทิ้ง: กรอบเกือบเต็มภาพ (ตัวถังรถเราเอง), กรอบที่ครอบป้ายอื่น >= 2 อัน (กรอบรวมกลุ่ม)
       ลดเป็น "ไม่แน่ใจ" (เบลอ ไม่ใช่ทั้งบวกและลบ): คะแนนครู < 0.2 หรือ กรอบที่จมอยู่ในป้ายอื่นและคะแนน < 0.3
       คืน (ป้ายที่เก็บ, เขตไม่แน่ใจเพิ่ม, จำนวนที่ทิ้ง)"""
    if not lab: return lab, [], 0
    B = np.array([l[1:5] for l in lab], np.float32); A = (B[:, 2] - B[:, 0]) * (B[:, 3] - B[:, 1]); keep, ig, drop = [], [], 0
    for i, l in enumerate(lab):
        b = B[i]; ix = np.clip(np.minimum(b[2], B[:, 2]) - np.maximum(b[0], B[:, 0]), 0, None); iy = np.clip(np.minimum(b[3], B[:, 3]) - np.maximum(b[1], B[:, 1]), 0, None)
        inter = ix * iy; inter[i] = 0
        nc = int(((inter > 0.8 * A) & (A < 0.7 * A[i])).sum()); ins = int(((inter > 0.8 * A[i]) & (A[i] < 0.7 * A)).sum())
        if ((b[2] - b[0]) > 0.85 * C.W and A[i] > 0.42 * C.W * C.H) or nc >= 2: drop += 1
        elif l[5] < t1 or (ins >= 1 and l[5] < t2): ig.append([*l[1:5], max(l[5], 0.12), l[0]])
        else: keep.append(l)
    return keep, ig, drop


def main():
    V = C.ViewMap(); stats = {}; CLEAN = C.R2 and os.environ.get("FT_CLEAN", "1") != "0"
    NT = tuple(float(x) for x in os.environ.get("FT_CLEAN_NIGHT", "0.2,0.3").strip().split(","))      # เกณฑ์คะแนนของ clean() สำหรับคลิปกลางคืน (รอบ 2b ใช้ 0.15,0.2: ป้ายกลางคืน recall 0.875 -> 0.908, precision 0.956 -> 0.934)
    TV = {os.path.basename(p)[:-5]: json.load(open(p)) for p in glob.glob(os.path.join(C.OUT, "teacher_view", "*.json"))}
    for s in ("train", "val", "test"):
        for k in ("images", "labels"): os.makedirs(os.path.join(YD, k, s), exist_ok=True)
    for p in sorted(glob.glob(os.path.join(C.OUT, "pseudo", "*.json"))):
        clip = os.path.basename(p)[:-5]; ps = json.load(open(p))
        for stem, v in ps.items():
            _, f, cam = C.parse_stem(stem); sp = C.split_of(clip, f)
            if sp is None: continue
            ci = C.CAMS.index(cam); im = cv2.imread(os.path.join(C.DS, "cells", stem + ".jpg"))
            if CLEAN and sp != "test":
                kl, xi, nd = clean(v["lab"], *((0.2, 0.3) if C.is_day(clip) else NT)); v = dict(lab=kl, ign=list(v["ign"]) + xi)
            else: xi, nd = [], 0
            lab = [(l[0], *l[1:5]) for l in v["lab"]]
            st = stats.setdefault(sp, dict(frames=set(), cells=0, views=0, boxes_cell={}, boxes_view={}, src={0: 0, 1: 0, 2: 0}, blurred=0, clips=set(), view_src=dict(native=0, blurred_unconfirmed=0, mapped_fallback=0, mapped_no_teacher=0)))
            st["frames"].add((clip, f)); st["clips"].add(clip); st["clean_to_ign"] = st.get("clean_to_ign", 0) + len(xi); st["clean_dropped"] = st.get("clean_dropped", 0) + nd
            if sp == "train":
                ig = [g[:4] for g in v["ign"] if (g[2] - g[0]) * (g[3] - g[1]) < MAX_IGN_AREA and g[4] >= 0.12
                      and not any(C.iou(np.array(g[:4]), np.array(l[1:5]))[0] > 0.1 for l in lab)]
                im = blur_regions(im, ig); st["blurred"] += len(ig)
            cv2.imwrite(os.path.join(YD, "images", sp, f"c_{stem}.jpg"), im, [cv2.IMWRITE_JPEG_QUALITY, 95])
            open(os.path.join(YD, "labels", sp, f"c_{stem}.txt"), "w").write(C.yolo_txt(lab)); st["cells"] += 1
            for l in v["lab"]: st["boxes_cell"][C.COCO[l[0]]] = st["boxes_cell"].get(C.COCO[l[0]], 0) + 1; st["src"][l[6]] += 1
            # --- โดเมน view: ตำแหน่งกรอบมาจากครูที่รันบนภาพเสมือนโดยตรง (02b) เพื่อให้ขอบล่างแน่นพอดี (rv3 ใช้ขอบล่างคำนวณระยะ) ---
            vim = V.view(im, ci); vl = []; vblur = []; nat = TV.get(clip, {}).get(stem)
            for c, *b in lab:
                m = V.map_box(b, ci)
                if m is None or m[2] - m[0] < 4 or m[3] - m[1] < 4: continue
                if nat is None: vl.append((c, *m)); st["view_src"]["mapped_no_teacher"] += 1; continue          # เฟรมที่ไม่ได้รัน 02b (ไม่ถูกใช้เทรนเมื่อ --sub)
                cand = [n for n in nat if GROUP[n[1]] == GROUP[c]]; best = {}
                if cand:
                    io = C.iou(np.array(m, np.float32), np.array([n[3:7] for n in cand], np.float32))
                    for n, v in zip(cand, io):
                        if v >= 0.35 and v > best.get(n[0], (0, None))[0]: best[n[0]] = (v, n)
                if best:
                    ws = np.array([n[2] for _, n in best.values()]); bb = (np.array([n[3:7] for _, n in best.values()]) * ws[:, None]).sum(0) / ws.sum()
                    vl.append((c, *[float(x) for x in bb])); st["view_src"]["native"] += 1
                elif sp == "train" and (m[2] - m[0]) * (m[3] - m[1]) < 0.08 * C.YW * C.YH: vblur.append(m); st["view_src"]["blurred_unconfirmed"] += 1   # ครูไม่เห็นในโดเมน view -> ไม่ใช้เป็นป้าย (กรอบแปลงมีอคติ) และไม่ปล่อยเป็นตัวอย่างลบ
                else: vl.append((c, *m)); st["view_src"]["mapped_fallback"] += 1
            if vblur:
                bl = cv2.GaussianBlur(vim, (0, 0), 7)
                for x1, y1, x2, y2 in vblur:
                    a, b_, c_, d = max(int(x1) - 2, 0), max(int(y1) - 2, 0), min(int(x2) + 3, C.YW), min(int(y2) + 3, C.YH); vim[b_:d, a:c_] = bl[b_:d, a:c_]
            for c, *_ in vl: st["boxes_view"][C.COCO[c]] = st["boxes_view"].get(C.COCO[c], 0) + 1
            cv2.imwrite(os.path.join(YD, "images", sp, f"v_{stem}.jpg"), vim, [cv2.IMWRITE_JPEG_QUALITY, 95])
            open(os.path.join(YD, "labels", sp, f"v_{stem}.txt"), "w").write(C.yolo_txt(vl, C.YW, C.YH)); st["views"] += 1
        print("built", clip, flush=True)
    for sp, st in stats.items(): st["frames"] = len(st["frames"]); st["clips"] = sorted(st["clips"])
    json.dump(stats, open(os.path.join(C.OUT, "dataset_stats.json"), "w"), indent=1)
    print(json.dumps(stats, indent=1))


if __name__ == "__main__": main()
