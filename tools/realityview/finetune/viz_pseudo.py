"""ดู pseudo-label: python viz_pseudo.py <out.jpg> stem [stem ...]   (เส้นทึบ = label [คะแนน/ที่มา], เส้นประ = เขตไม่แน่ใจ)"""
import json, sys, cv2, numpy as np, importlib, ft_common as C
G = importlib.import_module("04_gold"); cache = {}; tiles = []
for s in sys.argv[2:]:
    clip = C.parse_stem(s)[0]
    if clip not in cache: cache[clip] = json.load(open(C.OUT + f"/pseudo/{clip}.json"))
    v = cache[clip][s]; im = cv2.imread(C.DS + "/cells/" + s + ".jpg")
    it = [(f"{G.LET[l[0]]}{l[5]:.2f}/{l[6]}", l[0], l[1:5], False) for l in v["lab"]] + [(f"{G.LET[g[5]]}{g[4]:.2f}", g[5], g[:4], True) for g in v["ign"]]
    t = G.draw(im, it, ruler=False); cv2.putText(t, s, (8, 950), 0, 0.7, (255, 255, 255), 2); tiles.append(t)
cv2.imwrite(sys.argv[1], np.vstack(tiles) if len(tiles) <= 2 else np.vstack([np.hstack(tiles[i:i + 2]) for i in range(0, len(tiles) - 1, 2)]), [cv2.IMWRITE_JPEG_QUALITY, 82])
