"""สำรวจคลิป: ภาพย่อ 3 เฟรมต่อคลิป (เฟรม 20/150/280) -> แผ่นรวม  ใช้: python survey.py <clips_dir> <out_prefix> [per_sheet]"""
import glob, os, sys, cv2, numpy as np
d, outp = sys.argv[1], sys.argv[2]; per = int(sys.argv[3]) if len(sys.argv) > 3 else 12
rows = []
for p in sorted(glob.glob(os.path.join(d, "cam_*.mp4"))):
    cap = cv2.VideoCapture(p); n = int(cap.get(cv2.CAP_PROP_FRAME_COUNT)); th = []
    for f in (20, 150, 280):
        cap.set(cv2.CAP_PROP_POS_FRAMES, min(f, max(n - 2, 0))); ok, g = cap.read()
        t = cv2.resize(g, (512, 320), interpolation=cv2.INTER_AREA) if ok else np.zeros((320, 512, 3), np.uint8)
        cv2.putText(t, f"{os.path.basename(p)[13:19]} f{f} n{n}", (6, 18), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (0, 0, 0), 3); cv2.putText(t, f"{os.path.basename(p)[13:19]} f{f} n{n}", (6, 18), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (0, 255, 255), 1)
        th.append(t)
    rows.append(np.hstack(th))
for i in range(0, len(rows), per):
    cv2.imwrite(f"{outp}_{i // per:02d}.jpg", np.vstack(rows[i:i + per]), [cv2.IMWRITE_JPEG_QUALITY, 80])
print(len(rows), "clips")
