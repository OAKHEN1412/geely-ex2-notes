"""
รันรอบ 3 กับช่วงเฟรมเดิม → synth (ฉากสังเคราะห์ล้วน) และ synth_tex (ผสมพื้นผิวจริงใกล้รถ) + เวลา/VRAM + objs3.json
ใช้:  python run3.py <out_dir> <calib.json|none> clip.mp4:start:count [...] [--yolo yolo11m.pt] [--tag suffix] [--conf 0.35]
  --yolo รับน้ำหนักตัวตรวจจับใดก็ได้ที่ใช้เลขคลาส COCO เช่นตัว fine-tune ของรถคันนี้ _build/models/ex2_finetune/yolo11s_ex2.pt (ดู _drive/ft_eval/report.md; แนะนำคู่กับ --conf 0.55)
  --conf เกณฑ์ความมั่นใจของตัวตรวจจับ (ค่าเริ่มต้น 0.35 เท่าเดิม)
  --lanes  (opt-in, default off = behaviour unchanged) lane-line detection on the front camera (tools/realityview/lanes.py): draws lane lines + ego-lane corridor + offset HUD in the 3D render,
           writes <clip>/lanes_cam/*.png (rectified camera overlay + metric BEV) and lanes3.json (per-frame ego offset/width/confidence);  --lanes-mode fused|paint|hybridnets (default fused);  --lanes-rear also runs the rear camera (paint only)
  --agnostic-nms  NMS ข้ามคลาส (ค่าเริ่มต้นปิด = เท่าเดิม) — แนะนำเปิดคู่กับน้ำหนัก fine-tune รอบ 2 (ดู _drive/ft_eval_r2/report.md);  --iou เกณฑ์ IoU ของ NMS (ค่าเริ่มต้น 0.7 เท่าเดิม)
"""
import json, os, sys, time
import numpy as np, cv2, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import rv3
from rv3 import geom

CLS = {0: "person", 1: "bicycle", 2: "car", 3: "motorcycle", 5: "bus", 7: "truck"}


def main():
    out, calib = sys.argv[1], sys.argv[2]; args = sys.argv[3:]
    opt = lambda k, d: args[args.index(k) + 1] if k in args else d
    specs = [a for a in args if a.count(":") >= 2 and a.rsplit(":", 2)[1].isdigit()]
    tag = opt("--tag", ""); conf = float(opt("--conf", 0.35)); agn = "--agnostic-nms" in args; nms_iou = float(opt("--iou", 0.7))
    from ultralytics import YOLO
    torch.backends.cudnn.benchmark = True
    St = rv3.Stage3("cuda", None if calib == "none" else calib); S, G = St.S, St.G
    yolo = YOLO(opt("--yolo", "yolo11m.pt"))
    lanes_on = "--lanes" in args; LS = []
    if lanes_on:
        import lanes as L                                                                   # built after Stage3 so the calibration is already applied to geom
        LS = [L.LaneStage("front", opt("--lanes-mode", "fused"))] + ([L.LaneStage("rear", "paint")] if "--lanes-rear" in args else [])
    to_bgr = lambda im: np.ascontiguousarray((im.permute(1, 2, 0).flip(-1) * 255).round().byte().cpu().numpy())
    names = ["synth" + tag, "synth_tex" + tag]; stats = {}
    for spec in specs:
        path, start, count = spec.rsplit(":", 2); start, count = int(start), int(count)
        name = os.path.basename(path).split("_")[-1].split(".")[0]; od = os.path.join(out, name)
        for sub in names: os.makedirs(os.path.join(od, sub), exist_ok=True)
        cap = cv2.VideoCapture(path); cap.set(cv2.CAP_PROP_POS_FRAMES, max(start - 3, 0))     # 3 เฟรมก่อนช่วง = อุ่นเครื่องโมเดลและตัวติดตาม
        pre = start - max(start - 3, 0)
        keys = ("decode", "views", "seg", "yolo", "track", "freespace", "lines") + (("lanes",) if lanes_on else ()) + ("render", "draw", "tex_render", "tex_draw")
        if lanes_on: os.makedirs(os.path.join(od, "lanes_cam"), exist_ok=True)
        lane_log = []
        for ls in LS: ls.reset()
        T = {k: [] for k in keys}; St.reset(); trk = rv3.KTracker(); infos = []; rawd = []
        torch.cuda.reset_peak_memory_stats()
        for i in range(-pre, count):
            ts = [time.perf_counter()]
            def tick(): torch.cuda.synchronize(); ts.append(time.perf_counter())
            ok, g = cap.read()
            if not ok: break
            tick()
            cells = torch.from_numpy(np.stack([g[y:y + geom.SEG_H, x:x + geom.SEG_W] for x, y in (geom.CELL[c] for c in geom.ORDER)])).to("cuda")
            v, raw = G.views(cells); tick()
            ground, veh = S.segment(v); tick()
            dets = [d for d in rv3.detections(yolo, v, veh, G, CLS, conf=conf, ground=ground, agnostic=agn, iou=nms_iou) if d["gndf"] <= 0.6 or d["segf"] >= 0.15 or d["conf"] >= 0.6]; tick()   # ทิ้งเฉพาะกรอบที่ segmentation บอกว่าเป็น "พื้น" เกือบทั้งกรอบ
            tracks = trk.update(dets); tick()
            prof = St.freespace(ground); tick()
            St.lane_lines(raw, prof); tick()
            if lanes_on:
                LR = [ls.detect(np.ascontiguousarray(g[geom.CELL[ls.cam][1]:geom.CELL[ls.cam][1] + geom.SEG_H, geom.CELL[ls.cam][0]:geom.CELL[ls.cam][0] + geom.SEG_W])) for ls in LS]; tick()
            a = to_bgr(St.render(raw, prof))
            if lanes_on: L.draw_chase(a, LR)
            tick()
            a, info = rv3.draw_scene(a, tracks); tick()
            b = to_bgr(St.render(raw, prof, tex=0.5))
            if lanes_on: L.draw_chase(b, LR)
            tick()
            b, _ = rv3.draw_scene(b, tracks); tick()
            if i >= 0:
                for k, t0, t1 in zip(keys, ts[:-1], ts[1:]): T[k].append((t1 - t0) * 1000)
                cv2.imwrite(os.path.join(od, names[0], f"{i:04d}.png"), a); cv2.imwrite(os.path.join(od, names[1], f"{i:04d}.png"), b)
                if lanes_on:
                    cv2.imwrite(os.path.join(od, "lanes_cam", f"{i:04d}.png"), np.vstack([L.draw_cam_panel(r, ls.rig) for r, ls in zip(LR, LS)]))
                    e = LR[0].ego; lane_log.append(dict(frame=i, ok=bool(e and e.get("ok")), offset_m=None if not (e and e.get("ok")) else round(e["offset_s"], 3), width_m=None if not (e and e.get("ok")) else round(e["width"], 2),
                                                         conf=None if not (e and e.get("ok")) else round(e["conf"], 2), low_conf=None if not (e and e.get("ok")) else bool(e["low_conf"]), mode=None if not (e and e.get("ok")) else e["mode"],
                                                         lines=[dict(color=l["color"], dashed=bool(l["dashed"]), src=l["src"], conf=round(l["conf"], 2), t=[round(l["t_lo"], 1), round(l["t_hi"], 1)], poly=[round(float(v), 4) for v in l["p"]]) for l in LR[0].lines]))
                infos.append(info); rawd.append([dict(cls=d["cls"], conf=round(d["conf"], 2), x=round(d["x"], 2), y=round(d["y"], 2), segf=d["segf"]) for d in dets])
        if lanes_on: json.dump(lane_log, open(os.path.join(od, f"lanes3{tag}.json"), "w"))
        json.dump(infos, open(os.path.join(od, f"objs3{tag}.json"), "w")); json.dump(rawd, open(os.path.join(od, f"dets3{tag}.json"), "w"))
        ms = {k: round(float(np.mean(x)), 2) for k, x in T.items() if x}
        common = sum(ms[k] for k in ("decode", "views", "seg", "yolo", "track", "freespace", "lines")) + ms.get("lanes", 0.0)
        stats[name] = {"frames": len(infos), "ms": ms, "ms_p95": {k: round(float(np.percentile(x, 95)), 2) for k, x in T.items() if x},
                       "total_ms": {names[0]: round(common + ms["render"] + ms["draw"], 1), names[1]: round(common + ms["tex_render"] + ms["tex_draw"], 1)},
                       "vram_peak_mb": round(torch.cuda.max_memory_allocated() / 2 ** 20), "objs_per_frame": round(float(np.mean([len(x) for x in infos])), 2)}
        print(name, json.dumps(stats[name]), flush=True)
    json.dump(stats, open(os.path.join(out, f"run3_stats{tag}.json"), "w"), indent=1)


if __name__ == "__main__":
    main()
