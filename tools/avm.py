#!/usr/bin/env python3
"""ดึงภาพ/คลิปกล้องรอบคันจากจอรถ EX2 มาใช้ต่อบน PC (docs/19) — ใช้แค่ stdlib (+ ffmpeg สำหรับ crop)

  py tools/avm.py snap  [--view cam|front|top|all] [--open] [-o out.jpg]
  py tools/avm.py live  [--view ...] [--fps 10] [--sec 30] [--open] [-d frames/]   # เก็บทุกเฟรมเป็น jpg
  py tools/avm.py clips                                                       # รายการคลิปบนรถ
  py tools/avm.py pull  [-d clips/]                                           # โหลดคลิปทั้งหมดที่ยังไม่มี
  py tools/avm.py crop  clip.mp4 [--view front|top|cam] [-o out.mp4]          # ตัดแถบบน/เลือกมุม (ffmpeg)
  py tools/avm.py view  front|rear|3d|2d|rotl|rotr|close                         # สลับกล้องบนจอรถ (ท่านิ้วให้ evsapp)

ค่าเริ่มต้นต่อผ่าน adb (tailnet) → `adb forward` พอร์ต 8088 แล้วอ่าน local token จาก prefs บนรถเอง
ใช้ Wi-Fi/รีโมทแทน: --url http://<ip>:8088 --token <token ที่จับคู่แล้ว>

ใช้เป็นไลบรารีก็ได้:  from avm import Car;  for jpg, visible in Car().frames(fps=3): ...
"""
import argparse, json, os, re, subprocess, sys, time, urllib.error, urllib.parse, urllib.request

CAR = os.environ.get("EX2_ADB", "100.76.174.70:5555")
PREFS = "/data/data/com.geely.ex2.tools/shared_prefs/ex2dev.xml"
LOCAL_PORT = 18088
# พิกัดหน้า 360° ที่ 1920×1080 (ตรงกับ AvmCapture.cropRect)
CROP = {"cam": "1920:936:0:144", "front": "1176:936:0:144", "top": "736:936:1184:144"}


class Car:
    def __init__(self, url=None, token=None, adb=CAR):
        if url:
            self.base, self.token = url.rstrip("/"), token
        else:
            self.base = f"http://127.0.0.1:{LOCAL_PORT}"
            subprocess.run(["adb", "-s", adb, "forward", f"tcp:{LOCAL_PORT}", "tcp:8088"], check=True, capture_output=True)
            self.token = token or self._local_token(adb)
        if not self.token:
            sys.exit("ไม่มี token (ใส่ --token หรือให้ adb อ่าน prefs บนรถได้)")

    @staticmethod
    def _local_token(adb):
        env = dict(os.environ, MSYS_NO_PATHCONV="1")
        out = subprocess.run(["adb", "-s", adb, "shell", "cat", PREFS], capture_output=True, text=True,
                             encoding="utf-8", errors="replace", env=env).stdout
        m = re.search(r'name="web_dash_local_token">([0-9a-f]+)<', out)
        return m.group(1) if m else None

    def _url(self, path, **q):
        q = {k: v for k, v in q.items() if v is not None}
        q["t"] = self.token
        return f"{self.base}{path}?{urllib.parse.urlencode(q)}"

    def _open(self, path, timeout=30, **q):
        return urllib.request.urlopen(urllib.request.Request(self._url(path, **q)), timeout=timeout)

    def snap(self, view="cam", w=1920, open_=False):
        """คืน (jpeg_bytes, visible) · visible=False = จอไม่ได้แสดงหน้า 360°"""
        with self._open("/api/avm/snap", view=view, w=w, open=1 if open_ else None) as r:
            return r.read(), r.headers.get("X-Avm-Visible") == "1"

    def frames(self, view="cam", fps=10, sec=60, w=640, open_=False):
        """generator ของ (jpeg_bytes, visible) จากสตรีม MJPEG"""
        with self._open("/api/avm/live", timeout=sec + 30, view=view, fps=fps, sec=sec, w=w, open=1 if open_ else None) as r:
            while True:
                line = r.readline()
                if not line:
                    return
                if not line.startswith(b"--ex2frame"):
                    continue
                hdr = {}
                while True:
                    h = r.readline().strip()
                    if not h:
                        break
                    k, _, v = h.decode("latin-1").partition(":")
                    hdr[k.strip().lower()] = v.strip()
                n = int(hdr.get("content-length", "0"))
                yield r.read(n), hdr.get("x-avm-visible") == "1"

    def set_view(self, v):
        """สลับมุมกล้องบนจอรถ: front/rear (2D) · 3d/2d · rotl/rotr (3D หมุนรอบคัน)"""
        req = urllib.request.Request(f"{self.base}/api/avm/view", data=urllib.parse.urlencode({"v": v}).encode(),
                                     headers={"X-Token": self.token})
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            return json.load(e)

    def clips(self):
        req = urllib.request.Request(f"{self.base}/api/avm/clips", headers={"X-Token": self.token})
        with urllib.request.urlopen(req, timeout=15) as r:
            return json.load(r)

    def download(self, name, dest):
        with self._open("/api/avm/clip", timeout=300, f=name, dl=1) as r, open(dest + ".part", "wb") as f:
            while True:
                b = r.read(1 << 16)
                if not b:
                    break
                f.write(b)
        os.replace(dest + ".part", dest)


def crop(src, view="cam", out=None):
    out = out or re.sub(r"\.mp4$", f"_{view}.mp4", src)
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", src, "-vf", f"crop={CROP[view]}",
                    "-c:v", "libx264", "-crf", "23", "-preset", "veryfast", out], check=True)
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("cmd", choices=["snap", "live", "clips", "pull", "crop", "view"])
    ap.add_argument("file", nargs="?")
    ap.add_argument("--view", default="cam", choices=["cam", "front", "top", "all"])
    ap.add_argument("--open", action="store_true", help="สั่งเปิดหน้า 360° บนจอรถก่อน (เฉพาะรถจอด/ช้ากว่า 10 กม./ชม.)")
    ap.add_argument("--fps", type=int, default=10)
    ap.add_argument("--sec", type=int, default=30)
    ap.add_argument("-o", "--out")
    ap.add_argument("-d", "--dir", default=".")
    ap.add_argument("--url")
    ap.add_argument("--token")
    a = ap.parse_args()

    if a.cmd == "crop":
        if not a.file:
            sys.exit("ต้องระบุไฟล์คลิป")
        print(crop(a.file, "cam" if a.view == "all" else a.view, a.out))
        return

    car = Car(a.url, a.token)
    if a.cmd == "view":
        if a.file not in ("front", "rear", "3d", "2d", "rotl", "rotr", "close"):
            sys.exit("ระบุมุม: front rear 3d 2d rotl rotr close")
        print(car.set_view(a.file))
        return
    if a.cmd == "snap":
        jpg, vis = car.snap(a.view, open_=a.open)
        out = a.out or time.strftime(f"avm_%Y%m%d_%H%M%S_{a.view}.jpg")
        open(out, "wb").write(jpg)
        print(out, f"{len(jpg)} B", "" if vis else "⚠ จอรถไม่ได้แสดงหน้า 360°")
    elif a.cmd == "live":
        os.makedirs(a.dir, exist_ok=True)
        n = 0
        t0 = time.time()
        for jpg, vis in car.frames(a.view, a.fps, a.sec, open_=a.open):
            n += 1
            open(os.path.join(a.dir, f"f{n:05d}.jpg"), "wb").write(jpg)
            print(f"\rเฟรม {n} · {n / max(0.001, time.time() - t0):.1f} fps · {'กล้อง' if vis else 'ไม่ใช่หน้า 360°'}   ", end="")
        print()
    elif a.cmd == "clips":
        for c in car.clips().get("clips", []):
            print(c["f"], f'{c["size"] / 1048576:.1f} MB')
    elif a.cmd == "pull":
        os.makedirs(a.dir, exist_ok=True)
        for c in car.clips().get("clips", []):
            dest = os.path.join(a.dir, c["f"])
            if os.path.exists(dest) and os.path.getsize(dest) == c["size"]:
                continue
            print("โหลด", c["f"])
            car.download(c["f"], dest)


if __name__ == "__main__":
    main()
