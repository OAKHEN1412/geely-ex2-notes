"""Compose the lane demo video from run3.py --lanes outputs (camera overlay | Reality View 3D render) -> H.264 faststart mp4.
usage: lanes_demo.py <demo_dir> <out.mp4> ; segments are listed in SEGS"""
import os, sys, json, subprocess, cv2, numpy as np
SEGS = [("180913", "_n", "NIGHT  highway, white solid/dashed lines"), ("181513", "_n", "NIGHT  junction / dashed lines"),
        ("144224", "_d", "DAY  soi with yellow centre line"), ("144124", "_d", "DAY  soi, faded paint")]
FF = os.environ.get("FFMPEG", "ffmpeg")
if __name__ == "__main__":
    demo, out = sys.argv[1], sys.argv[2]; W, H = 1280, 416
    p = subprocess.Popen([FF, "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", f"{W}x{H}", "-r", "5", "-i", "-", "-c:v", "libx264", "-preset", "medium", "-crf", "22",
                          "-pix_fmt", "yuv420p", "-movflags", "+faststart", out], stdin=subprocess.PIPE)
    n = 0
    for clip, tag, title in SEGS:
        d = os.path.join(demo, clip); fr = sorted(f for f in os.listdir(os.path.join(d, "synth" + tag)))
        for f in fr:
            cam = cv2.imread(os.path.join(d, "lanes_cam", f))[:432, :768]; r3 = cv2.imread(os.path.join(d, "synth" + tag, f))
            cam = cv2.resize(cam, (640, 360), interpolation=cv2.INTER_AREA)
            img = np.full((H, W, 3), 18, np.uint8); img[32:32 + 360, 0:640] = cam; img[32:32 + 384, 640:1280] = r3[:384]
            cv2.putText(img, f"{title}   |   unseen test clip cam_..._{clip}   |   left: front camera (rectified) + detected lanes   right: Reality View 3D", (8, 21), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (230, 230, 230), 1, cv2.LINE_AA)
            cv2.putText(img, "front camera + lanes", (8, 32 + 380), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (160, 160, 160), 1, cv2.LINE_AA)
            p.stdin.write(img.tobytes()); n += 1
    p.stdin.close(); p.wait(); print("frames", n, "sec", n / 5)
