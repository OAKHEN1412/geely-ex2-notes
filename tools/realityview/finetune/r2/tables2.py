"""รอบ 2 — พิมพ์ตาราง markdown จาก eval2.json (+ rv3_metrics.json, coco128.json) สำหรับรายงาน
ใช้: python r2/tables2.py <eval.json> [--rv3 rv3_metrics.json] [--coco coco128.json] [--names a,b,c]"""
import json, sys
a = sys.argv[1:]; opt = lambda k, d=None: a[a.index(k) + 1] if k in a else d
R = json.load(open(a[0])); CR = R["_criteria"]; names = (opt("--names") or ",".join(k for k in R if not k.startswith("_"))).split(",")
pc = lambda v: "–" if v is None else f"{100 * v:.1f}%"; pt = lambda v: "–" if v is None else f"{100 * v:+.1f}"
TOD = [t for t in ("day", "night") if t in R["_gold"]]; TH = {"day": "กลางวัน", "night": "กลางคืน", "all": "รวม"}
print("gold:", {k: v for k, v in R["_gold"].items()})
for dom, title in (("view", "โดเมน view 640x380 (ที่ rv3 ป้อนจริง, IoU>=0.4, รวมสี่ล้อ)"), ("cell", "โดเมน cell 768x480 (IoU>=0.5, รวมสี่ล้อ)")):
    print(f"\n**เกณฑ์ 1 — {title}: recall ที่ conf ซึ่ง precision >= precision ของ base_m(0.35) − 2 จุด**\n")
    print("| โมเดล | " + " | ".join(f"{TH[t]}: conf · R · P · ผี/ภาพ · ΔR [CI95]" for t in TOD) + " | conf เดียว: " + " / ".join(f"ΔR {TH[t]}" for t in TOD) + " | ผ่าน |\n|---|" + "---|" * (len(TOD) + 2))
    for n in names:
        c = CR[n][dom]; cells = []
        for t in TOD:
            d = c[t]
            cells.append("ไม่มี conf ที่ precision ถึง" if d.get("conf") is None else f"{d['conf']:.2f} · {pc(d['R'])} · {pc(d['P'])} · {d['phantom']:.2f} · {pt(d['dR'])} [{pt(d['ci'][0])}, {pt(d['ci'][2])}]")
        s = c.get("single_conf")
        sc = "–" if not s else f"conf {s['conf']:.2f}: " + " / ".join(f"{pt(s[t]['dR'])} (R {pc(s[t]['R'])}, P {pc(s[t]['P'])})" for t in TOD)
        ok = all(c[t].get("passed") for t in TOD); ok1 = bool(s and s["passed"])
        print(f"| {n} | " + " | ".join(cells) + f" | {sc} | {'ผ่าน' if ok else 'ไม่ผ่าน'} (conf แยก) / {'ผ่าน' if ok1 else 'ไม่ผ่าน'} (conf เดียว) |")
    b = CR[names[0]][dom]; print("\nฐาน base_m @0.35: " + ", ".join(f"{TH[t]} R {pc(b[t]['base_R'])} P {pc(b[t]['base_P'])}" for t in TOD))
print("\n**จุดทำงานที่ใช้ในตารางถัดไป (conf)**: " + ", ".join(f"{n} {CR[n]['view']['op']['day']:.2f}/{CR[n]['view']['op']['night']:.2f}" for n in names) + "  (กลางวัน/กลางคืน)")
for dom in ("view", "cell"):
    for key, title in (("by_cam", "แยกกล้อง"), ("by_size", "แยกขนาดวัตถุ"), ("by_class", "แยกคลาส (รวมสี่ล้อ)")):
        for t in TOD:
            ks = sorted(CR[names[0]][dom]["at_conf"][t][key]); print(f"\n**{dom} · {TH[t]} · {title}** — recall (ถูก/ทั้งหมด)" + (" · ผี/ภาพ" if key == "by_cam" else "") + "\n\n| โมเดล | รวม R · P · ผี/ภาพ | " + " | ".join(ks) + " |\n|---|---|" + "---|" * len(ks))
            for n in names:
                r = CR[n][dom]["at_conf"][t]; cells = []
                for k in ks:
                    d = r[key].get(k)
                    cells.append("–" if not d or not d["gt"] else f"{pc(d['recall'])} ({d['hit']}/{d['gt']})" + (f" · {d['phantom_per_image']:.2f}" if "phantom_per_image" in d else ""))
                print(f"| {n} | {pc(r['recall'])} · {pc(r['precision'])} · {r['phantom_per_image']:.2f} | " + " | ".join(cells) + " |")
print("\n**เกณฑ์ 2 — truck/bus (strict คลาส, โดเมน view, กระบะ = เป็นกลาง)**\n\n| โมเดล | AP50 truck (ทุก conf) | AP50 car | รถใหญ่ @conf ใช้งาน: recall (ถูก/gold) · precision (ถูก/ทำนาย) | รถใหญ่ @0.35 |\n|---|---|---|---|---|")
for n in names:
    s = R[n]["view_all"]["strict"]["AP50"]; g = CR[n]["view"]["big_at_conf"]["all"]; g0 = R[n]["view_all"]["big"]
    f = lambda g: f"{pc(g['recall'])} ({g['hit']}/{g['gt']}) · {pc(g['precision'])} ({g['hit']}/{g['det']})"
    print(f"| {n} | {pc(s.get('truck'))} | {pc(s.get('car'))} | {f(g)} | {f(g0)} |")
print("\n**ขอบล่างของกรอบ (view, px; มัธยฐาน y2 ทำนาย − y2 gold บนวัตถุที่ทั้งคู่จับได้)**\n\n| โมเดล | โมเดล | base_m | n |\n|---|---|---|---|")
for n in names:
    b = CR[n]["view"]["bottom_px_vs_base"]["all"]; print(f"| {n} | {b[0]} | {b[1]} | {b[2]} |")
if opt("--coco"):
    K = json.load(open(opt("--coco"))); print("\n**เกณฑ์ 3 — COCO128 (6 คลาส) mAP50**\n\n| โมเดล | mAP50 | mAP50-95 | AP50 รายคลาส: person / bicycle / car / motorcycle / bus / truck | ผ่าน (>=0.55) |\n|---|---|---|---|---|")
    for n, v in K.items(): print(f"| {n} | {v['mAP50']:.4f} | {v.get('mAP', float('nan')):.4f} | {' / '.join(f"{v['per_class'].get(k, 0):.2f}" for k in ('person', 'bicycle', 'car', 'motorcycle', 'bus', 'truck'))} | {'ผ่าน' if v['mAP50'] >= 0.55 else 'ไม่ผ่าน'} |")
if opt("--rv3"):
    M = json.load(open(opt("--rv3")))
    for agg in ("_night", "_day", "_all"):
        print(f"\n**เกณฑ์ 4 — ท่อ rv3 ({TH[agg[1:]]})**\n\n| น้ำหนัก | ms/เฟรม | YOLO ms | recall vs อ้างอิง | โมเดล/เฟรม | ผี/เฟรม (อ้างอิง RT-DETR-L) | ผี/เฟรม (อ้างอิง ensemble) | ID switch/100 (ลิงก์) | pos err (m) | range bias (m) | บนเป้าร่วมกับ base — pos err: โมเดล / base | range bias: โมเดล / base | ID switch/100 บนลิงก์ร่วม: โมเดล / base |\n|---|---|---|---|---|---|---|---|---|---|---|---|---|")
        for n, v in M.items():
            if n.startswith("_") or agg not in v: continue
            x = v[agg]; c = x.get("common") or {}
            print(f"| {n} | {x.get('ms'):.0f} | {x.get('yolo_ms'):.1f} | {pc(x.get('recall'))} | {x.get('models_per_frame'):.2f} | {x.get('phantom_per_frame'):.3f} | {x.get('phantom2_per_frame'):.4f} | {x.get('id_switch_per_100')} ({x.get('id_links')}) | {x.get('pos_err_median_m'):.2f} | {x.get('range_bias_m'):+.3f} | {c.get('pos_err_median_m')} / {c.get('base_pos_err_median_m')} (n={c.get('n')}) | {c.get('range_bias_m')} / {c.get('base_range_bias_m')} | {c.get('id_switch_per_100')} / {c.get('base_id_switch_per_100')} (n={c.get('id_links')}) |")
