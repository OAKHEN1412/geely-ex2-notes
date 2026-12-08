"""r3 — แผ่นภาพย่อ (เฟรม 150 ของแต่ละคลิป, ตาราง 2x2 ทั้งภาพ) เพื่อตรวจด้วยตาก่อนเลือกคลิป  ใช้: python r3/thumbs3.py <out_prefix> <clips_root> key [key ...]  (key = YYYYMMDD_HHMMSS)"""
import os, sys, cv2, numpy as np
outp, root, keys = sys.argv[1], sys.argv[2], sys.argv[3:]
tiles = []
for k in keys:
    p = os.path.join(root, k[:8], f"cam_{k}.mp4"); cap = cv2.VideoCapture(p); cap.set(cv2.CAP_PROP_POS_FRAMES, 150); ok, g = cap.read()
    t = cv2.resize(g, (576, 360), interpolation=cv2.INTER_AREA) if ok else np.zeros((360, 576, 3), np.uint8)
    cv2.putText(t, k, (6, 18), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (0, 0, 0), 3); cv2.putText(t, k, (6, 18), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (0, 255, 255), 1); tiles.append(t)
per = 12
for i in range(0, len(tiles), per):
    ch = tiles[i:i + per]; ch += [np.zeros_like(tiles[0])] * (per - len(ch)); rows = [np.hstack(ch[j:j + 3]) for j in range(0, per, 3)]
    cv2.imwrite(f"{outp}_{i // per:02d}.jpg", np.vstack(rows), [cv2.IMWRITE_JPEG_QUALITY, 75])
