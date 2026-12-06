"""
รอบ 2 — ชุด COCO replay (กันลืม + ป้ายคลาส truck/bus ของจริง)  ->  <root>/replay/{images,labels}/  + replay.txt
  - val2017 ทุกภาพที่มีคลาสของท่อ (person,bicycle,car,motorcycle,bus,truck) อย่างน้อย 1 กรอบ
  - train2017 เพิ่ม N ภาพที่มี truck/bus/motorcycle/bicycle (สุ่มแบบ seed คงที่; ไม่เอา 128 ภาพแรก = COCO128 ที่ใช้วัดการลืม) โหลดทีละภาพ
  ป้ายเก็บครบ 80 คลาส (เลขคลาสแบบ ultralytics 0..79) ; ข้าม iscrowd
ใช้: python coco_prep.py <root=D:/ex2ft/coco> [n_train_extra=3500]
"""
import json, os, random, subprocess, sys, zipfile, urllib.request
from concurrent.futures import ThreadPoolExecutor
root = sys.argv[1]; NX = int(sys.argv[2]) if len(sys.argv) > 2 else 3500
os.makedirs(root, exist_ok=True)
def fetch(url, dst):
    if not os.path.exists(dst + ".ok"):
        subprocess.check_call(["curl.exe", "-L", "-C", "-", "-s", "-o", dst, url]); open(dst + ".ok", "w").write("1")
fetch("http://images.cocodataset.org/annotations/annotations_trainval2017.zip", os.path.join(root, "ann.zip"))
fetch("http://images.cocodataset.org/zips/val2017.zip", os.path.join(root, "val2017.zip"))
if not os.path.exists(os.path.join(root, "annotations", "instances_train2017.json")): zipfile.ZipFile(os.path.join(root, "ann.zip")).extractall(root)
if not os.path.exists(os.path.join(root, "val2017")): zipfile.ZipFile(os.path.join(root, "val2017.zip")).extractall(root)
PIPE = {"person", "bicycle", "car", "motorcycle", "bus", "truck"}; RARE = {"truck", "bus", "motorcycle", "bicycle"}
im_dir = os.path.join(root, "replay", "images"); lb_dir = os.path.join(root, "replay", "labels"); os.makedirs(im_dir, exist_ok=True); os.makedirs(lb_dir, exist_ok=True)
keep = []; stats = {}
for split in ("val2017", "train2017"):
    J = json.load(open(os.path.join(root, "annotations", f"instances_{split}.json")))
    cats = sorted(J["categories"], key=lambda c: c["id"]); cid = {c["id"]: i for i, c in enumerate(cats)}; cname = {c["id"]: c["name"] for c in cats}
    imgs = {i["id"]: i for i in J["images"]}; ann = {}
    for a in J["annotations"]:
        if a.get("iscrowd"): continue
        ann.setdefault(a["image_id"], []).append(a)
    ids = sorted(imgs)
    if split == "val2017": sel = [i for i in ids if any(cname[a["category_id"]] in PIPE for a in ann.get(i, []))]
    else:
        c128 = set(ids[:128]); cand = [i for i in ids if i not in c128 and any(cname[a["category_id"]] in RARE for a in ann.get(i, []))]
        tb = [i for i in cand if any(cname[a["category_id"]] in ("truck", "bus") for a in ann[i])]; rest = [i for i in cand if i not in set(tb)]
        rnd = random.Random(0); rnd.shuffle(tb); rnd.shuffle(rest); sel = tb[:int(NX * 0.7)] + rest[:NX - int(NX * 0.7)]
    def one(i):
        im = imgs[i]; dst = os.path.join(im_dir, im["file_name"])
        if not os.path.exists(dst):
            if split == "val2017": os.replace(os.path.join(root, "val2017", im["file_name"]), dst)
            else:
                for _ in range(4):
                    try: urllib.request.urlretrieve(f"http://images.cocodataset.org/train2017/{im['file_name']}", dst + ".part"); os.replace(dst + ".part", dst); break
                    except Exception as e: err = e
                else: return None
        L = []
        for a in ann.get(i, []):
            x, y, w, h = a["bbox"]
            if w < 2 or h < 2: continue
            L.append(f"{cid[a['category_id']]} {(x + w / 2) / im['width']:.6f} {(y + h / 2) / im['height']:.6f} {w / im['width']:.6f} {h / im['height']:.6f}")
        open(os.path.join(lb_dir, im["file_name"][:-4] + ".txt"), "w").write("\n".join(L) + "\n")
        return dst, [cname[a["category_id"]] for a in ann.get(i, [])]
    with ThreadPoolExecutor(8 if split == "train2017" else 1) as ex:
        for k, r in enumerate(ex.map(one, sel)):
            if r is None: continue
            keep.append(r[0].replace(os.sep, "/"))
            for n in r[1]:
                if n in PIPE: stats[n] = stats.get(n, 0) + 1
            if k % 500 == 0: print(split, k, len(sel), flush=True)
open(os.path.join(root, "replay.txt"), "w").write("\n".join(keep) + "\n")
print("replay images", len(keep), "boxes", stats)
