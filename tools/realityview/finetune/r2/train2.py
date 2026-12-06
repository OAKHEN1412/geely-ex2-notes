"""
รอบ 2 — fine-tune ด้วย pseudo-label (กลางวัน+กลางคืน) + COCO replay (กันลืม / ป้าย truck-bus จริง) [+ ตาปลาเทียม]
  รายการ train = เฟรมของ split train (ทุก ๆ C.sub_of(clip) เฟรม ทั้งโดเมน c_ และ v_) + ภาพ replay (สัดส่วน --replay ของจำนวนภาพรถเรา; สุ่ม seed คงที่; --fish = สัดส่วนที่ใช้ฉบับบิดตาปลา)
  val = split val (pseudo-label) ของรถเรา
  หัว 80 คลาสเดิม; AMP ปิด (GTX 16xx); น้ำหนักตั้งต้นไม่ถูกแตะ
ใช้ (FT_ROUND=2): python r2/train2.py <base.pt> <name> [--epochs 12] [--batch 8] [--imgsz 640] [--lr0 0.002] [--freeze 0] [--replay 0.5] [--fish 0.4] [--coco D:/ex2ft/coco] [--distill teacher.pt] [--resume]
"""
import argparse, glob, os, random, sys
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.join(HERE, ".."))
import ft_common as C
from ft_aug import NightAug


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("base"); ap.add_argument("name")
    ap.add_argument("--epochs", type=int, default=12); ap.add_argument("--batch", type=int, default=8); ap.add_argument("--imgsz", type=int, default=640)
    ap.add_argument("--workers", type=int, default=3); ap.add_argument("--lr0", type=float, default=0.002); ap.add_argument("--freeze", type=int, default=0)
    ap.add_argument("--replay", type=float, default=0.5); ap.add_argument("--fish", type=float, default=0.4); ap.add_argument("--coco", default="D:/ex2ft/coco")
    ap.add_argument("--project", default=os.path.join(C.OUT, "runs")); ap.add_argument("--resume", action="store_true"); ap.add_argument("--distill", default=None)
    ap.add_argument("--mosaic", type=float, default=0.6); ap.add_argument("--nightaug", type=float, default=0.6); ap.add_argument("--cls", type=float, default=0.5); ap.add_argument("--close", type=int, default=3); ap.add_argument("--degrees", type=float, default=0.0)   # หมุน/เฉือนภาพทำให้กรอบ (แกนตั้งฉาก) บวมด้านละ ~1px -> rv3 วางรถใกล้เกินจริง (วัดได้ในรอบ 1) จึงปิด
    a = ap.parse_args()
    from ultralytics import YOLO, RTDETR
    from ultralytics.models.yolo.detect import DetectionTrainer
    Model = RTDETR if "rtdetr" in os.path.basename(a.base).lower() else YOLO
    names = Model(a.base).names
    yd = os.path.join(C.DS, "yolo"); yml = os.path.join(yd, f"data_{a.name}.yaml")
    ims = sorted(glob.glob(os.path.join(yd, "images", "train", "*.jpg"))); keep = []
    for p in ims:
        clip, f, _ = C.parse_stem(os.path.basename(p)[2:-4])
        if (f // C.STRIDE) % C.sub_of(clip) == 0: keep.append(p)
    rnd = random.Random(0); rp = [l.strip() for l in open(os.path.join(a.coco, "replay.txt")) if l.strip()]; rnd.shuffle(rp); rp = rp[:int(len(keep) * a.replay)]
    rp = [p.replace("/replay/images/", "/replay_fish/images/") if rnd.random() < a.fish else p for p in rp]
    nd = sum(1 for p in keep if C.is_day(C.parse_stem(os.path.basename(p)[2:-4])[0]))
    print(f"train: ex2 {len(keep)} (day {nd}, night {len(keep) - nd}) of {len(ims)} + replay {len(rp)} (fisheye {sum('replay_fish' in p for p in rp)})", flush=True)
    tr = f"train_{a.name}.txt"; open(os.path.join(yd, tr), "w").write("\n".join(p.replace(os.sep, "/") for p in keep + rp) + "\n")
    with open(yml, "w") as f:
        f.write(f"path: {yd.replace(os.sep, '/')}\ntrain: {tr}\nval: images/val\nnames:\n" + "".join(f"  {i}: {n}\n" for i, n in names.items()))

    class Trainer(DetectionTrainer):
        def build_dataset(self, img_path, mode="train", batch=None):
            ds = super().build_dataset(img_path, mode, batch)
            if mode == "train" and getattr(ds, "augment", False) and a.nightaug > 0:
                t = ds.transforms.transforms; t.insert(len(t) - 1, NightAug(a.nightaug))
            return ds

    kw = dict(trainer=Trainer) if Model is YOLO else {}
    if a.resume:
        m = Model(os.path.join(a.project, a.name, "weights", "last.pt")); m.train(resume=True, **kw); return
    m = Model(a.base)
    extra = dict(distill_model=a.distill) if a.distill else {}
    m.train(data=yml, epochs=a.epochs, imgsz=a.imgsz, batch=a.batch, workers=a.workers, device=0, amp=False, project=a.project, name=a.name, exist_ok=True,
            optimizer="SGD", lr0=a.lr0, lrf=0.1, momentum=0.937, weight_decay=5e-4, warmup_epochs=1.0, warmup_bias_lr=0.01, cos_lr=True, freeze=a.freeze or None, patience=20, close_mosaic=a.close,
            hsv_h=0.015, hsv_s=0.5, hsv_v=0.45, degrees=a.degrees, translate=0.1, scale=0.5, shear=0.0, perspective=0.0, fliplr=0.5, mosaic=a.mosaic, mixup=0.0, copy_paste=0.0, cls=a.cls,
            cache=False, plots=False, val=True, save_period=1, verbose=False, deterministic=False, **extra, **kw)


if __name__ == "__main__": main()
