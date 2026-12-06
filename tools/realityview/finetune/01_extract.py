"""
ขั้น 1 — ตัดช่องกล้องจากคลิป เป็นภาพ JPEG ต่อกล้อง (ทุก STRIDE เฟรม)  ->  _drive/ft_eval/dataset/cells/<clip>_<frame>_<cam>.jpg
ไม่แตะคลิปต้นฉบับ (อ่านอย่างเดียว) · ข้ามไฟล์ที่มีแล้ว จึงรันซ้ำได้เมื่อมีคลิปใหม่เข้ามา
ใช้:  python 01_extract.py [clip ...]
"""
import os, sys, cv2
import ft_common as C

def main():
    od = os.path.join(C.DS, "cells"); os.makedirs(od, exist_ok=True)
    want = sys.argv[1:]; n = 0
    for clip, path in C.clips().items():
        if (want and clip not in want) or (C.R2 and not want and clip not in C.SPLIT): continue
        cap = cv2.VideoCapture(path); f = 0
        while True:
            ok, g = cap.read()
            if not ok: break
            if f % C.STRIDE == 0 and g.shape[:2] == (960, 1536):
                for cam in C.CAMS:
                    p = os.path.join(od, C.stem(clip, f, cam) + ".jpg")
                    if not os.path.exists(p):
                        x, y = C.CELL[cam]; cv2.imwrite(p, g[y:y + C.H, x:x + C.W], [cv2.IMWRITE_JPEG_QUALITY, 95]); n += 1
            f += 1
        print(clip, f, "frames", flush=True)
    print("wrote", n)

if __name__ == "__main__": main()
