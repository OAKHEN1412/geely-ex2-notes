"""
Augmentation เฉพาะงาน (ทำบนภาพ ไม่ยุ่งกับกรอบ) — เสียบเข้าท่อ augment ของ ultralytics ก่อนขั้น Format
  - กลางคืน/แสงน้อย: หรี่แสงด้วยแกมมา + ลด contrast + สัญญาณรบกวนแบบเซนเซอร์
  - สว่างขึ้น (จำลองกลางวัน/ไฟสว่าง): ยกแกมมา (ข้อมูลที่มีเป็นกลางคืนเกือบทั้งหมด)
  - motion blur เส้นตรงสุ่มทิศ (กล้อง 5 fps ชัตเตอร์ช้า รถ/มอเตอร์ไซค์ที่สวนเบลอมาก)
  - ลดความละเอียดแล้วขยายกลับ (ภาพเสมือนของ rv3 มาจาก 448x266) + JPEG/การบีบอัดวิดีโอ
  - แสงฟุ้ง (flare/veiling glare) เป็นวงจาง ๆ สุ่มตำแหน่ง
การเอียง/หมุน (วัตถุขอบตาปลาเอียง) ใช้ degrees/shear/perspective ของ ultralytics เอง
"""
import numpy as np, cv2


class NightAug:
    def __init__(self, p=0.7): self.p = p

    def __call__(self, labels):
        if np.random.rand() > self.p: return labels
        im = labels["img"]; r = np.random.rand
        if r() < 0.5:                                                    # แสง
            g = np.random.uniform(1.3, 2.2) if r() < 0.6 else np.random.uniform(0.45, 0.8)
            lut = (np.linspace(0, 1, 256) ** g * 255).astype(np.uint8); im = cv2.LUT(im, lut)
        if r() < 0.3:                                                    # motion blur
            k = int(np.random.choice([3, 5, 7, 9, 13])); ker = np.zeros((k, k), np.float32); ker[k // 2, :] = 1.0 / k
            M = cv2.getRotationMatrix2D((k / 2 - 0.5, k / 2 - 0.5), np.random.uniform(0, 180), 1.0)
            ker = cv2.warpAffine(ker, M, (k, k)); ker /= max(ker.sum(), 1e-6); im = cv2.filter2D(im, -1, ker)
        if r() < 0.3:                                                    # ความละเอียดต่ำ
            h, w = im.shape[:2]; s = np.random.uniform(0.45, 0.8)
            im = cv2.resize(cv2.resize(im, (max(int(w * s), 8), max(int(h * s), 8)), interpolation=cv2.INTER_AREA), (w, h), interpolation=cv2.INTER_LINEAR)
        if r() < 0.25:                                                   # flare
            h, w = im.shape[:2]; cx, cy = np.random.uniform(0, w), np.random.uniform(0, h * 0.6); rad = np.random.uniform(0.08, 0.3) * w
            yy, xx = np.mgrid[0:h, 0:w]; a = np.exp(-((xx - cx) ** 2 + (yy - cy) ** 2) / (2 * rad * rad)).astype(np.float32)[..., None] * np.random.uniform(0.2, 0.6)
            col = np.array([np.random.uniform(150, 255)] * 3, np.float32) * np.random.uniform(0.8, 1.0, 3)
            im = (im.astype(np.float32) * (1 - a) + col * a).clip(0, 255).astype(np.uint8)
        if r() < 0.4:                                                    # noise
            sd = np.random.uniform(3, 14); im = (im.astype(np.float32) + np.random.randn(*im.shape).astype(np.float32) * sd).clip(0, 255).astype(np.uint8)
        if r() < 0.3:                                                    # การบีบอัด
            ok, buf = cv2.imencode(".jpg", im, [cv2.IMWRITE_JPEG_QUALITY, int(np.random.uniform(25, 60))])
            if ok: im = cv2.imdecode(buf, cv2.IMREAD_COLOR)
        labels["img"] = np.ascontiguousarray(im)
        return labels
