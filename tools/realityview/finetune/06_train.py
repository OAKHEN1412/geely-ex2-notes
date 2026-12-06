"""
ขั้น 6 — fine-tune นักเรียน (YOLO11s / YOLO11m) ด้วย pseudo-label
  - หัว 80 คลาส COCO เดิม (ป้ายใช้เลขคลาส COCO) -> น้ำหนักใหม่เสียบแทนในท่อเดิมได้ทันที
  - imgsz 768 (ช่อง 768x480; ภาพเสมือน 640x380 ถูกขยาย/ย่อด้วย scale augmentation), AMP ปิด (GTX 16xx FP16 พัง)
  - LR ต่ำ + ไม่กี่ epoch (ข้อมูลมาจากทริปเดียว กันลืมของเดิม), หมุน/เฉือนเล็กน้อย (วัตถุขอบตาปลาเอียง), NightAug (ft_aug.py)
  - น้ำหนักต้นฉบับไม่ถูกแตะ: ผลเก็บใน <project>/<name>/weights/{best,last}.pt
ใช้:  python 06_train.py <base.pt> <name> [--epochs 20] [--batch 8] [--imgsz 768] [--workers 2] [--lr0 0.002] [--freeze 0] [--project DIR]
"""
import argparse, os, sys
HERE = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, HERE)
import ft_common as C
from ft_aug import NightAug


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("base"); ap.add_argument("name")
    ap.add_argument("--epochs", type=int, default=20); ap.add_argument("--batch", type=int, default=8); ap.add_argument("--imgsz", type=int, default=768)
    ap.add_argument("--workers", type=int, default=2); ap.add_argument("--lr0", type=float, default=0.002); ap.add_argument("--freeze", type=int, default=0)
    ap.add_argument("--project", default=os.path.join(C.OUT, "runs")); ap.add_argument("--resume", action="store_true"); ap.add_argument("--sub", type=int, default=1)
    a = ap.parse_args()
    from ultralytics import YOLO
    from ultralytics.models.yolo.detect import DetectionTrainer
    from ultralytics.cfg import get_cfg
    names = YOLO(a.base).names
    yd = os.path.join(C.DS, "yolo"); yml = os.path.join(yd, f"data_{a.name}.yaml"); tr = "images/train"
    if a.sub > 1:                                              # เฟรมติดกันห่าง 0.4 วิ ซ้ำกันมาก -> ใช้ทุก ๆ N เฟรม
        import glob
        ims = sorted(glob.glob(os.path.join(yd, "images", "train", "*.jpg")))
        keep = [p for p in ims if (C.parse_stem(os.path.basename(p)[2:-4])[1] // C.STRIDE) % a.sub == 0]
        tr = f"train_sub{a.sub}.txt"; open(os.path.join(yd, tr), "w").write("\n".join(p.replace(os.sep, "/") for p in keep) + "\n"); print("train subset", len(keep), "of", len(ims), flush=True)
    with open(yml, "w") as f:
        f.write(f"path: {yd.replace(os.sep, '/')}\ntrain: {tr}\nval: images/val\ntest: images/test\nnames:\n" + "".join(f"  {i}: {n}\n" for i, n in names.items()))

    class Trainer(DetectionTrainer):
        def build_dataset(self, img_path, mode="train", batch=None):
            ds = super().build_dataset(img_path, mode, batch)
            if mode == "train" and getattr(ds, "augment", False):
                t = ds.transforms.transforms; t.insert(len(t) - 1, NightAug(0.7))             # ก่อน Format
            return ds

    if a.resume:
        m = YOLO(os.path.join(a.project, a.name, "weights", "last.pt")); m.train(resume=True, trainer=Trainer); return
    m = YOLO(a.base)
    m.train(trainer=Trainer, data=yml, epochs=a.epochs, imgsz=a.imgsz, batch=a.batch, workers=a.workers, device=0, amp=False, project=a.project, name=a.name, exist_ok=True,
            optimizer="SGD", lr0=a.lr0, lrf=0.1, momentum=0.937, weight_decay=5e-4, warmup_epochs=1.0, warmup_bias_lr=0.01, cos_lr=True, freeze=a.freeze or None, patience=8, close_mosaic=4,
            hsv_h=0.015, hsv_s=0.5, hsv_v=0.45, degrees=8.0, translate=0.1, scale=0.5, shear=3.0, perspective=0.0002, fliplr=0.5, mosaic=0.6, mixup=0.0, copy_paste=0.0,
            cache=False, plots=False, val=True, save_period=-1, verbose=False, deterministic=False)


if __name__ == "__main__": main()
