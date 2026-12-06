"""
ขั้น 10 — พิมพ์ตาราง markdown จากผล 07_eval.py (+ 08_rv3_eval.py ถ้ามี) สำหรับแปะลงรายงาน
ใช้:  python 10_tables.py <eval.json> [rv3_metrics.json]
"""
import json, sys

R = json.load(open(sys.argv[1])); names = [k for k in R if not k.startswith("_")]
pc = lambda v: "–" if v is None else f"{100 * v:.1f}%"
f2 = lambda v: "–" if v is None else f"{v:.2f}"

for dom, title in (("view_veh", "โดเมน view (ภาพเสมือน 640x380 ที่ rv3 ป้อนจริง, imgsz 640, IoU>=0.4) — รวมรถสี่ล้อเป็นกลุ่มเดียว"), ("cell_veh", "โดเมน cell (ช่องตาปลาดิบ 768x480, imgsz 768, IoU>=0.5) — รวมรถสี่ล้อเป็นกลุ่มเดียว"),
                   ("view_strict", "โดเมน view — ต้องถูกคลาส (strict)"), ("cell_strict", "โดเมน cell — ต้องถูกคลาส (strict)")):
    print(f"\n**{title}**  (gold {R[names[0]][dom]['gt']} วัตถุ / {R[names[0]][dom]['images']} ภาพ; จุดทำงาน conf>=0.35)\n")
    print("| โมเดล | recall | precision | ผี/ภาพ | mAP50 | " + " | ".join(f"AP50 {c}" for c in sorted(R[names[0]][dom]["AP50"])) + " |")
    print("|---|---|---|---|---|" + "---|" * len(R[names[0]][dom]["AP50"]))
    for n in names:
        r = R[n][dom]; print(f"| {n} | {pc(r['recall'])} | {pc(r['precision'])} | {f2(r['phantom_per_image'])} | {pc(r['mAP50'])} | " + " | ".join(pc(r["AP50"].get(c)) for c in sorted(R[names[0]][dom]["AP50"])) + " |")

for dom in ("view_veh", "cell_veh"):
    for key, title in (("by_cam", "แยกตามกล้อง"), ("by_scene", "แยกตามฉาก"), ("by_size", "แยกตามขนาดวัตถุ (ด้านของกรอบ gold ในโดเมนนั้น)"), ("by_class", "แยกตามคลาส")):
        ks = sorted(R[names[0]][dom][key]); print(f"\n**{dom} — {title}**: recall (ถูก/ทั้งหมด) · ผี\n")
        print("| โมเดล | " + " | ".join(ks) + " |"); print("|---|" + "---|" * len(ks))
        for n in names:
            cells = []
            for k in ks:
                d = R[n][dom][key].get(k)
                if d is None: cells.append("–"); continue
                ph = f" · ผี {d['phantom_per_image']:.2f}/ภาพ" if "phantom_per_image" in d else ("" if key == "by_size" else f" · ผี {d['fp']}")
                cells.append((f"{pc(d['recall'])} ({d['hit']}/{d['gt']})" if d["gt"] else "–") + ph)
            print(f"| {n} | " + " | ".join(cells) + " |")

if any("teacher_cell_veh" in R[n] for n in names):
    print("\n**ตัวชี้วัดรอง: ความตรงกับ pseudo-label ของครู บน test ทั้งชุด (cell, รวมสี่ล้อ) — วนตัวเองบางส่วน**\n\n| โมเดล | recall | precision | ผี/ภาพ | mAP50 |\n|---|---|---|---|---|")
    for n in names:
        if "teacher_cell_veh" in R[n]: r = R[n]["teacher_cell_veh"]; print(f"| {n} | {pc(r['recall'])} | {pc(r['precision'])} | {f2(r['phantom_per_image'])} | {pc(r['mAP50'])} |")

if R.get("_pairs"):
    print("\n**Paired bootstrap ตามภาพ (2000 รอบ): ผลต่าง [2.5%, มัธยฐาน, 97.5%]**\n\n| คู่ | โดเมน | Δrecall | Δผี/ภาพ | P(recall ดีขึ้น) |\n|---|---|---|---|---|")
    for pair, d in R["_pairs"].items():
        for dom in ("view_veh", "cell_veh", "view_strict", "cell_strict"):
            b = d[dom]; print(f"| {pair} | {dom} | {' / '.join(f'{100 * v:+.1f}' for v in b['d_recall'])} จุด | {' / '.join(f'{v:+.2f}' for v in b['d_phantom_per_image'])} | {b['p_recall_gain']:.3f} |")

if len(sys.argv) > 2:
    M = json.load(open(sys.argv[2])); print("\n**ท่อ rv3 จริง (run3.py, 3 คลิป x 100 เฟรม, อ้างอิง RT-DETR-L ของรอบ 3)**\n")
    print("| น้ำหนัก | ms/เฟรม | YOLO ms | VRAM MB | recall vs RT-DETR | recall บังเอิญ | โมเดล/เฟรม | ผี/เฟรม | ID switch/100 | ทิศพลิก/100 | กะพริบ (MAD) |\n|---|---|---|---|---|---|---|---|---|---|---|")
    for n, v in M.items():
        a = v["all"]; print(f"| {n} | {a['ms_per_frame']} | {a['yolo_ms']} | {a['vram_peak_mb']} | {pc(a['recall'])} | {pc(a['recall_chance'])} | {a['models_per_frame']:.2f} | {a['phantom_per_frame']:.3f} | {a['id_switch_per_100']:.2f} | {a['heading_flips_per_100']:.2f} | {a['t_mad']} | {a['pos_err_median_m']:.2f} | {a['range_bias_m']:+.2f} |")
    print("\nแยกคลิป (recall · ผี/เฟรม · ID switch/100 · MAD):\n\n| น้ำหนัก | " + " | ".join(k for k in next(iter(M.values())) if k != "all") + " |\n|---|" + "---|" * (len(next(iter(M.values()))) - 1))
    for n, v in M.items():
        print(f"| {n} | " + " | ".join(f"{pc(c['recall'])} · {c['phantom_per_frame']:.3f} · {c['id_switch_per_100']:.2f} · {c['t_mad']}" for k, c in v.items() if k != "all") + " |")
