"""วัดการลืม: COCO128 เฉพาะ 6 คลาสของท่อ (person,bicycle,car,motorcycle,bus,truck) mAP50 / mAP50-95  ใช้: python coco128_eval.py <out.json> name=weights ..."""
import json, sys
from ultralytics import YOLO, RTDETR
out = {}
for a in sys.argv[2:]:
    n, w = a.split("=", 1)
    m = (RTDETR if "rtdetr" in w.lower() else YOLO)(w)
    r = m.val(data="coco128.yaml", classes=[0, 1, 2, 3, 5, 7], imgsz=640, batch=8, device=0, verbose=False, plots=False, workers=0, half=False)
    out[n] = dict(mAP50=round(float(r.box.map50), 4), mAP=round(float(r.box.map), 4), per_class={m.names[c]: round(float(v), 4) for c, v in zip(r.box.ap_class_index, r.box.ap50)})
    print(n, out[n], flush=True)
json.dump(out, open(sys.argv[1], "w"), indent=1)
