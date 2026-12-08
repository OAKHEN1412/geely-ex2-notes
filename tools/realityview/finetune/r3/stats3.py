"""r3 — สถิติชุดเทรนจริงที่ train2.py ใช้ (อ่านจาก train_<name>.txt): จำนวนภาพ/กรอบ แยกรอบ 2 เดิม / คลิปใหม่ r3 / COCO replay, กลางวัน/กลางคืน
ใช้ (FT_ROUND=3): python r3/stats3.py <name> <out.json>"""
import json, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
name, outp = sys.argv[1], sys.argv[2]; yd = os.path.join(C.DS, "yolo"); NEW = set(C.R3_DAY + C.R3_NIGHT)
S = {}
for ln in open(os.path.join(yd, f"train_{name}.txt")):
    p = ln.strip()
    if not p: continue
    b = os.path.basename(p)
    if "/replay" in p: g, dom, lp = "coco_replay" + ("_fisheye" if "replay_fish" in p else ""), "-", p.replace("/images/", "/labels/")[:-4] + ".txt"
    else:
        clip, f, _ = C.parse_stem(b[2:-4]); g = ("r3_new_" if clip in NEW else "r2_old_") + ("day" if C.is_day(clip) else "night"); dom = b[0]
        lp = os.path.join(yd, "labels", "train", b[:-4] + ".txt")
    d = S.setdefault(g, dict(images=0, cell_images=0, view_images=0, clips=set(), boxes={}))
    d["images"] += 1; d["cell_images"] += dom == "c"; d["view_images"] += dom == "v"
    if dom != "-": d["clips"].add(clip)
    if os.path.exists(lp):
        for l in open(lp):
            if l.strip(): k = int(l.split()[0]); d["boxes"][k] = d["boxes"].get(k, 0) + 1
for d in S.values(): d["clips"] = len(d["clips"]); d["boxes"] = {C.COCO.get(k, str(k)): v for k, v in sorted(d["boxes"].items())}
S["_total_images"] = sum(v["images"] for v in S.values() if isinstance(v, dict))
json.dump(S, open(outp, "w"), indent=1, ensure_ascii=False); print(json.dumps(S, indent=1))
