"""
ขั้น 9 — ภาพเทียบ base vs fine-tune บนช่องของชุด gold (ทั้งที่ FT ดีกว่า และที่ FT แย่กว่า)  ->  _drive/ft_eval/compare.jpg
  ใช้ผลทำนายที่ 07_eval.py บันทึกไว้ (<eval>_preds.json) ที่จุดทำงานของท่อ (conf >= 0.35) โดเมน cell
  สี: เขียว = ตรง gold · แดง = ผี (ไม่ตรง gold และไม่อยู่ในเขตไม่นับ) · เหลืองประ = gold ที่พลาด · เทาประ = เขตไม่นับ
ใช้:  python 09_compare.py <eval.json> <base_name> <ft_name> [n_win] [n_loss]
"""
import importlib, json, os, sys
import numpy as np, cv2
import ft_common as C

E = importlib.import_module("07_eval")


def dashed(v, b, col, s=2):
    x1, y1, x2, y2 = [int(round(t * s)) for t in b]
    for x in range(x1, x2, 10): cv2.line(v, (x, y1), (min(x + 5, x2), y1), col, 1); cv2.line(v, (x, y2), (min(x + 5, x2), y2), col, 1)
    for y in range(y1, y2, 10): cv2.line(v, (x1, y), (x1, min(y + 5, y2)), col, 1); cv2.line(v, (x2, y), (x2, min(y + 5, y2)), col, 1)


def panel(im, preds, g, title, s=2):
    v = cv2.resize(im, None, fx=s, fy=s, interpolation=cv2.INTER_CUBIC)
    gts = [(o[0], o[1:5]) for o in g["obj"]]; pr = sorted([p for p in preds if p[1] >= E.OP], key=lambda p: -p[1])
    m = E.match_image(pr, gts, g["ign"], 0.5, True); hit = {r[3] for r in m if r[2] == "tp"}
    for b in g["ign"]: dashed(v, b, (110, 110, 110), s)
    for gi, (gc, gb) in enumerate(gts):
        if gi not in hit: dashed(v, gb, (0, 230, 255), s)
    ntp = nfp = 0
    for (c, cf, b), r in zip(pr, m):
        if r[2] == "ign": continue
        col = (60, 220, 60) if r[2] == "tp" else (40, 40, 255); ntp += r[2] == "tp"; nfp += r[2] == "fp"
        x1, y1, x2, y2 = [int(round(t * s)) for t in b]; cv2.rectangle(v, (x1, y1), (x2, y2), col, 2)
        t = f"{C.COCO[c][:3]} {cf:.2f}"; cv2.putText(v, t, (x1, max(y1 - 4, 12)), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (0, 0, 0), 3); cv2.putText(v, t, (x1, max(y1 - 4, 12)), cv2.FONT_HERSHEY_SIMPLEX, 0.45, col, 1)
    t = f"{title}   hit {ntp}/{len(gts)}   phantom {nfp}"
    cv2.rectangle(v, (0, 0), (v.shape[1], 26), (0, 0, 0), -1); cv2.putText(v, t, (8, 19), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 255, 255), 1)
    return v, ntp, nfp


def main():
    ev, base, ft = sys.argv[1:4]; nw = int(sys.argv[4]) if len(sys.argv) > 4 else 5; nl = int(sys.argv[5]) if len(sys.argv) > 5 else 3
    P = json.load(open(ev.replace(".json", "_preds.json"))); gold = json.load(open(os.path.join(C.OUT, "gold", "gold.json")))
    rows = []
    for s, g in gold.items():
        im = cv2.imread(os.path.join(C.DS, "cells", s + ".jpg"))
        a, at, af = panel(im, P[base]["cell"][s], g, f"BASE ({base})  {s}"); b, bt, bf = panel(im, P[ft]["cell"][s], g, f"FINE-TUNED ({ft})")
        rows.append(((bt - at) - 0.5 * (bf - af), s, np.hstack([a, np.full((a.shape[0], 6, 3), 255, np.uint8), b])))
    rows.sort(key=lambda r: -r[0])
    def pick(cands, n):                                       # กระจายกล้อง/คลิป: ไม่เอาเฟรมเดียวกันซ้ำ และกล้องเดียวกันไม่เกิน 2
        out, seen, cams = [], set(), {}
        for r in cands:
            clip, f, cam = C.parse_stem(r[1])
            if (clip, f) in seen or cams.get(cam, 0) >= 2: continue
            out.append(r); seen.add((clip, f)); cams[cam] = cams.get(cam, 0) + 1
            if len(out) == n: break
        return out
    wins = pick([r for r in rows if r[0] > 0], nw); losses = pick([r for r in rows[::-1] if r[0] < 0], nl)
    def bar(t, col):
        b = np.full((34, wins[0][2].shape[1] if wins else losses[0][2].shape[1], 3), col, np.uint8); cv2.putText(b, t, (10, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.75, (255, 255, 255), 2); return b
    parts = [bar(f"WINS for fine-tuned ({len(wins)} of {sum(1 for r in rows if r[0] > 0)} cells where FT is better)   green=match gold  red=phantom  yellow dashed=missed gold  grey dashed=ignore", (40, 110, 40))] + [r[2] for r in wins]
    parts += [bar(f"LOSSES for fine-tuned ({len(losses)} of {sum(1 for r in rows if r[0] < 0)} cells where FT is worse)", (40, 40, 150))] + [r[2] for r in losses]
    out = cv2.resize(np.vstack(parts), None, fx=0.5, fy=0.5, interpolation=cv2.INTER_AREA)
    cv2.imwrite(os.path.join(C.OUT, "compare.jpg"), out, [cv2.IMWRITE_JPEG_QUALITY, 88])
    print("compare.jpg", out.shape, "wins", [r[1] for r in wins], "losses", [r[1] for r in losses], "better/equal/worse", sum(1 for r in rows if r[0] > 0), sum(1 for r in rows if r[0] == 0), sum(1 for r in rows if r[0] < 0))


if __name__ == "__main__": main()
