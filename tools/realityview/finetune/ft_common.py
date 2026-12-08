"""
ของใช้ร่วมสำหรับงาน fine-tune ตัวตรวจจับของ Reality View (กล้อง Geely EX2)
  - รายการคลิป + การแบ่ง train/val/test "ตามคลิป/เวลา" (ห้ามสุ่มเฟรม: เฟรมติดกันแทบเหมือนกัน)
  - ตัดช่องกล้อง 768x480 จากตาราง 2x2, หน้ากากตัวถังรถเรา
  - แปลงกรอบจากช่องตาปลาดิบ -> ภาพเสมือน equirect ที่ท่อ rv3 ป้อนให้ YOLO จริง (448x266 ขยายเป็น 640x380)
"""
import glob, os, re, sys
import numpy as np, cv2

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
R2 = os.environ.get("FT_ROUND") in ("2", "3")          # รอบ 2: FT_ROUND=2 -> ผลลง _drive/ft_eval_r2, คลิปกลางวันเพิ่มจาก EX2_CLIPS (โฟลเดอร์คั่นด้วย ;)
R3 = os.environ.get("FT_ROUND") == "3"                 # รอบ 3: FT_ROUND=3 -> ผลลง _drive/ft_eval_r3 (ใช้กฎรอบ 2 ทั้งหมด + คลิปใหม่ 4-6 ธ.ค.)
OUT = os.path.join(REPO, "_drive", "ft_eval_r3" if R3 else "ft_eval_r2" if R2 else "ft_eval")
DS = os.path.join(OUT, "dataset")
CAMS = ("front", "rear", "left", "right")
CELL = {"front": (0, 0), "rear": (768, 0), "left": (0, 480), "right": (768, 480)}
W, H = 768, 480
COCO = {0: "person", 1: "bicycle", 2: "car", 3: "motorcycle", 5: "bus", 7: "truck"}
IDS = sorted(COCO)
VEH = (2, 5, 7)
STRIDE = 2                                   # ใช้ทุก 2 เฟรม (2.5 fps)

# ---- การแบ่งชุด (ชื่อคลิป = HHMMSS): (ชุด, เฟรมเริ่ม, เฟรมจบ[ไม่รวม])  · เว้น 10 วิ (50 เฟรม) ที่รอยต่อกับคลิป test
SPLIT = {
    "180712": [("val", 0, 999)],
    "180813": [("train", 0, 250)],                       # ทิ้ง 10 วิท้าย (ติดกับ test 180913)
    "180913": [("test", 0, 999)],                        # รถติด
    "181013": [("train", 50, 999)],                      # ทิ้ง 10 วิแรก
    "181113": [("train", 0, 999)],
    "181213": [("train", 0, 999)],
    "181313": [("train", 0, 999)],
    "181413": [("train", 0, 250)],
    "181513": [("test", 0, 999)],                        # ถนนโล่ง/ไฟหน้ารถตามหลัง/ทางเข้าอาคาร
    "181614": [("train", 50, 999)],
    "181714": [("train", 0, 999)],                       # ครึ่งหลัง = เข้าลานจอด
    "181814": [("train", 0, 140), ("val", 150, 999)],    # ลานจอด: ครึ่งแรก train, ครึ่งหลัง val (กันชนเวลากับ test 181914)
    "181914": [("test", 0, 999)],                        # ลานจอด + จอดนิ่ง
}


# ---- รอบ 2: คลิปกลางวัน 2026-12-03 (คีย์ = YYYYMMDD_HHMMSS). ขาไป (1319-1327) กับขากลับ (1440-1449) ใช้ถนนเดียวกันสวนทาง
#      -> ช่วง test ถูกกันออกทั้งสองขา (ช่วงภูมิศาสตร์เดียวกัน) + เว้น 10 วิที่รอยต่อ; ฉากจอดนิ่ง (1328-1343 ในเมือง, 1246-1252/1450-1502 ที่บ้าน) ใช้ train เท่านั้น
D3 = "20261203_"
SPLIT_R2 = {
    "124421": [("train", 0, 999)], "124521": [("train", 0, 999)], "124621": [("train", 0, 999)],
    "131956": [("train", 0, 999)], "132056": [("train", 0, 250)],
    "132156": [("test", 0, 999)],                                   # ถนนใหญ่/ทุ่ง รถสวน
    "132256": [("train", 50, 999)], "132356": [("train", 0, 250)],
    "132456": [("test", 0, 999)], "132556": [("test", 0, 999)],     # ถนนในเมือง ตึกแถว มอเตอร์ไซค์ รถจอดริมทาง
    "132656": [("train", 50, 999)], "132757": [("val", 0, 999)],    # เข้าจอดหลังรถเทา
    "132857": [("train", 0, 999)], "133057": [("train", 0, 999)], "133257": [("train", 0, 999)], "133754": [("train", 0, 999)],
    "133954": [("train", 0, 999)], "134154": [("train", 0, 999)], "134354": [("train", 0, 999)],
    "144024": [("train", 0, 220)],
    "144124": [("test", 0, 999)], "144224": [("test", 0, 999)],     # ซอย/ชุมชน (ขากลับ ช่วงเดียวกับ 1324-1325)
    "144325": [("train", 50, 999)], "144425": [("val", 0, 999)], "144525": [("train", 0, 240)],
    "144625": [("test", 0, 999)],                                   # ถนนใหญ่/ทุ่ง (ขากลับ ช่วงเดียวกับ 1321)
    "144725": [("train", 50, 999)], "144825": [("train", 0, 999)], "144925": [("train", 0, 999)],
    "145025": [("train", 0, 999)], "145325": [("train", 0, 999)],
}
if R2: SPLIT.update({D3 + k: v for k, v in SPLIT_R2.items()})
NIGHT_TEST = ("180913", "181513", "181914"); DAY_TEST = tuple(D3 + k for k in ("132156", "132456", "132556", "144124", "144224", "144625"))
# ---- รอบ 3: คลิปใหม่ 4-6 ธ.ค. (คีย์ = YYYYMMDD_HHMMSS) ทั้งหมดเป็น train (val/test ของรอบ 2 ไม่เปลี่ยน, gold ไม่แตะ). คัดจาก r3/survey3.py: ขับจริง (ไม่ใช่จอดนิ่ง) เน้นรถใหญ่/บัส/มอเตอร์ไซค์/คน + กลางคืน + ลานจอดแสงน้อย
R3_DAY = ("20261204_081840 20261204_082240 20261204_082340 20261204_082640 20261204_112541 20261204_113242 20261204_025110 20261204_025210 "
          "20261206_150124 20261206_150825 20261206_153018 20261206_154419 20261206_155620 20261206_161222").split()
R3_NIGHT = ("20261204_202959 20261204_203559 20261204_205031 20261204_205131 20261204_205841 20261204_220158 "
            "20261205_201249 20261205_201349 20261205_201849 20261205_210527 20261205_215230 20261206_210524 20261206_205723 "
            "20261206_161422 20261206_162323").split()                       # 161422, 162323 = ลานจอดในร่ม (แสงน้อย) ช่วงเย็น และ 205723 = ลานจอดกลางคืน -> นับเป็น "กลางคืน" ตอน clean()
if R3: SPLIT.update({k: [("train", 0, 999)] for k in R3_DAY + R3_NIGHT})
is_day = lambda clip: "_" in clip and clip not in R3_NIGHT
PARKED = {D3 + k for k in ("124621", "132857", "133057", "133257", "133754", "133954", "134154", "134354", "145025", "145325")}


def sub_of(clip):
    """รอบ 2: ใช้เฟรม train ทุก ๆ กี่เฟรม (ของเฟรมที่ตัดมาแล้ว stride 2): ขับ = 2 (ห่าง 0.8 วิ), จอดนิ่ง = 8 (ฉากเดิมซ้ำ ๆ)"""
    return 8 if clip in PARKED else 3 if clip in R3_DAY + R3_NIGHT else 2             # รอบ 3: คลิปใหม่ใช้ทุก 3 เฟรม (1.2 วิ) กันภาพซ้ำ/คุมเวลาเทรน


def clips():
    out = {}
    pats = [os.path.join(REPO, "_drive", "2026*", "cam_*.mp4")] + [os.path.join(d, "cam_*.mp4") for d in os.environ.get("EX2_CLIPS", "").split(";") if d]
    for p in sorted(q for pat in pats for q in glob.glob(pat)):
        m = re.search(r"cam_(\d{8})_(\d{6})", os.path.basename(p))
        out[m.group(2) if m.group(1) == "20261202" else m.group(1) + "_" + m.group(2)] = p
    return out


def split_of(clip, frame):
    for s, a, b in SPLIT.get(clip, []):
        if a <= frame < b: return s
    return None


def stem(clip, frame, cam): return f"{clip}_{frame:04d}_{cam}"


def parse_stem(s):
    a = s.rsplit("_", 2); return a[0], int(a[1]), a[2]


_EGO = {}


def ego_free(cam):
    """1 = ไม่ใช่ตัวถังรถเรา (ช่องตาปลาดิบ)"""
    if cam not in _EGO:
        sys.path.insert(0, os.path.join(HERE, "..", "rv_gen"))
        import rv_geom
        _EGO[cam] = rv_geom.ego_mask_raw(cam)
    return _EGO[cam]


def on_ego(cam, box):
    """กรอบที่ฐานอยู่บนตัวถังรถเราเกือบทั้งหมด (เช่นลายพรางกันชนหลัง)"""
    m = ego_free(cam); x1, y1, x2, y2 = [int(round(v)) for v in box]
    sub = m[max(y1, 0):max(y2, 1), max(x1, 0):max(x2, 1)]
    return sub.size == 0 or sub.mean() < 0.35


def iou(a, b):
    """a (4,), b (N,4) xyxy"""
    b = np.asarray(b, np.float32).reshape(-1, 4)
    ix = np.clip(np.minimum(a[2], b[:, 2]) - np.maximum(a[0], b[:, 0]), 0, None); iy = np.clip(np.minimum(a[3], b[:, 3]) - np.maximum(a[1], b[:, 1]), 0, None)
    inter = ix * iy
    return inter / np.maximum((a[2] - a[0]) * (a[3] - a[1]) + (b[:, 2] - b[:, 0]) * (b[:, 3] - b[:, 1]) - inter, 1e-9)


def yolo_txt(boxes, w=W, h=H):
    """[(cls, x1, y1, x2, y2), ...] -> ข้อความ label แบบ YOLO"""
    L = []
    for c, x1, y1, x2, y2 in boxes:
        L.append(f"{int(c)} {(x1 + x2) / 2 / w:.6f} {(y1 + y2) / 2 / h:.6f} {(x2 - x1) / w:.6f} {(y2 - y1) / h:.6f}")
    return "\n".join(L) + ("\n" if L else "")


def read_yolo(path, w=W, h=H):
    out = []
    if os.path.exists(path):
        for ln in open(path).read().split("\n"):
            p = ln.split()
            if len(p) >= 5:
                c, cx, cy, bw, bh = int(p[0]), *map(float, p[1:5])
                out.append((c, (cx - bw / 2) * w, (cy - bh / 2) * h, (cx + bw / 2) * w, (cy + bh / 2) * h))
    return out


# ---- ภาพเสมือนของ rv3 (โดเมนที่ YOLO เห็นจริงในท่อ rv3): equirect 448x266 -> ขยาย 640x380
YW, YH = 640, 380


class ViewMap:
    """แผนที่ ช่องตาปลา -> ภาพเสมือน ของ rv3 (ใช้คาลิเบรตเดียวกับที่ท่อใช้) ทำงานบน CPU ด้วย cv2.remap ให้ผลเท่ากับ grid_sample(align_corners=True)"""
    def __init__(self, calib=os.path.join(REPO, "_drive", "rv_eval3", "calib3.json")):
        for d in ("rv_gen", "rv_gen2", "rv_gen3"): sys.path.insert(0, os.path.join(HERE, "..", d))
        import geom, rv_geom
        if calib:                                                   # เหมือน rv3.apply_calib แต่ไม่ต้องโหลด torch/โมเดล
            import json
            c = json.load(open(calib)); geom.F_FISH = float(c["lens"]["F_FISH"]["after"]); geom.K1 = float(c["lens"]["K1"]["after"])
            for cam, v in c["cams"].items():
                k = geom.CAMS[cam]; k["yaw"], k["pitch"], k["roll"] = v["yaw_deg"]["after"], v["pitch_deg"]["after"], v["roll_deg"]["after"]
                k["pos"] = [k["pos"][0], k["pos"][1], v["height_m"]["after"]]
        mx, my = [], []
        for cam in geom.ORDER:                                      # สูตรเดียวกับ rv_geom.GeomStage.grid
            u, v, ok, _ = geom.project(np.array(geom.CAMS[cam]["pos"]) + rv_geom.view_dirs(cam), cam)
            mx.append(u.astype(np.float32)); my.append(v.astype(np.float32))
        self.mx, self.my = np.stack(mx), np.stack(my)
        self.VH, self.VW = self.mx.shape[1:]

    def view(self, cell_bgr, ci):
        v = cv2.remap(cell_bgr, self.mx[ci], self.my[ci], cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=0)
        return cv2.resize(v, (YW, YH), interpolation=cv2.INTER_LINEAR)

    def map_box(self, box, ci, min_px=3, tight=True):
        """กรอบ xyxy ในช่องดิบ -> กรอบในภาพ 640x380 (None ถ้าหลุดภาพเสมือน)
        tight=True: ขอบแต่ละด้านมาจาก "แถบกลาง" ของกรอบดิบ (ขอบล่าง/บน = ตรงคอลัมน์กลาง, ซ้าย/ขวา = ตรงแถวกลาง) ไม่ใช่กรอบล้อมของสี่เหลี่ยมที่ถูกบิด
        เพราะกรอบล้อมหลวมกว่าวัตถุจริงเสมอ (ขอบล่างต่ำลง) และ rv3 ใช้ขอบล่างของกรอบคำนวณระยะ -> ป้ายหลวม = โมเดลวางรถใกล้เกินจริง"""
        x1, y1, x2, y2 = box; MX, MY = self.mx[ci], self.my[ci]
        m = (MX >= x1) & (MX <= x2) & (MY >= y1) & (MY <= y2)
        if m.sum() < min_px: return None
        ys, xs = np.where(m); sx, sy = YW / self.VW, YH / self.VH
        out = [xs.min() * sx, ys.min() * sy, (xs.max() + 1) * sx, (ys.max() + 1) * sy]
        if not tight: return out
        cx, cy, w, h = (x1 + x2) / 2, (y1 + y2) / 2, x2 - x1, y2 - y1
        mv = m & (np.abs(MX - cx) <= max(0.15 * w, 1.5)); mh = m & (np.abs(MY - cy) <= max(0.15 * h, 1.5))
        if mv.sum() >= 2: r = np.where(mv.any(1))[0]; out[1], out[3] = r.min() * sy, (r.max() + 1) * sy
        if mh.sum() >= 2: c = np.where(mh.any(0))[0]; out[0], out[2] = c.min() * sx, (c.max() + 1) * sx
        return out
