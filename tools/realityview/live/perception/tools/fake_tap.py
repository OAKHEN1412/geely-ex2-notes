"""Fake OAKHEN LiveTap (127.0.0.1:47810) for offline tests of the perception app.

Replays one raw 5120x800 YUYV frame (fixtures/raw_frame.yuyv) as if CarCam produced it at --fps, and plays a gear script so the
reverse pause is exercised. Speaks exactly the protocol of devkit/src/com/oakhen/ex2dev/LiveTap.java (see its class comment).

  py tools/realityview/live/perception/tools/fake_tap.py --raw tools/realityview/live/fixtures/raw_frame.yuyv --gears 8:40,2:8,8:600
  adb -s emulator-5590 reverse tcp:47810 tcp:47810         # the app connects to 127.0.0.1:47810 inside the emulator -> this script

--gears "code:seconds,..." (P=4 R=2 N=0 D=8), the last entry lasts forever. PDC front/rear cycle through a few values (cm, 511 = nothing).
"""
import argparse
import json
import socket
import sys
import threading
import time

W, H, SEG = 5120, 800, 1280


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--raw", required=True)
    ap.add_argument("--port", type=int, default=47810)
    ap.add_argument("--fps", type=float, default=5.0)
    ap.add_argument("--gears", default="8:600")
    ap.add_argument("--key", default=None, help="require this key (default: accept any, like uid auth)")
    a = ap.parse_args()
    raw = open(a.raw, "rb").read()
    assert len(raw) == W * H * 2, len(raw)
    segs = []
    for cam in range(4):
        segs.append(b"".join(raw[y * W * 2 + cam * SEG * 2: y * W * 2 + (cam + 1) * SEG * 2] for y in range(H)))
    script = []
    for part in a.gears.split(","):
        g, s = part.split(":")
        script.append((int(g), float(s)))
    t0 = time.time()

    def gear_now():
        t = time.time() - t0
        for g, s in script:
            if t < s:
                return g
            t -= s
        return script[-1][0]

    def frame_ts():   # newest "captured" frame time on a 1/fps grid
        period = 1.0 / a.fps
        return int((int(time.time() / period) * period) * 1000)

    stats = {"frames": 0, "headers": 0}

    def serve(c, addr):
        f = c.makefile("rb")
        try:
            hello = f.readline().decode().strip().split(" ")
            ok = len(hello) >= 2 and hello[0] == "EX2LIVE" and (a.key is None or (len(hello) > 2 and hello[2] == a.key))
            if not ok:
                c.sendall(b'{"ok":false,"error":"auth"}\n')
                print("[tap] rejected", hello, flush=True)
                return
            c.sendall((json.dumps({"ok": True, "proto": 1, "auth": "fake", "w": SEG, "h": H, "fmt": "yuyv422",
                                   "cams": ["front", "rear", "left", "right"]}) + "\n").encode())
            print("[tap] client", addr, "key", hello[2] if len(hello) > 2 else None, flush=True)
            last_gear = None
            while True:
                line = f.readline()
                if not line:
                    break
                q = line.decode().strip().split(" ")
                if q[0] == "BYE":
                    break
                cam = int(q[1]) if len(q) > 1 else 0
                since = int(q[2]) if len(q) > 2 else 0
                g = gear_now()
                if g != last_gear:
                    print(f"[tap] t={time.time() - t0:5.1f}s gear -> {g}", flush=True)
                    last_gear = g
                k = int(time.time() * 2) % 6
                pdc = {"front": [511, 511, 180, 95, 60, 511][k], "rear": [511, 300, 150, 80, 40, None][k]}
                hd = {"ts": 0, "seq": stats["frames"], "cam": cam, "w": SEG, "h": H, "fmt": "yuyv422", "gear": g,
                      "speed": 0.0 if g != 8 else 12.5, "pdc": pdc}
                if g == 2:
                    hd.update(state="reverse", len=0)
                    c.sendall((json.dumps(hd) + "\n").encode())
                else:
                    end = time.time() + 1.5
                    while frame_ts() <= since and time.time() < end:
                        time.sleep(0.02)
                    ts = frame_ts()
                    if ts <= since:
                        hd.update(state="no_frame", len=0)
                        c.sendall((json.dumps(hd) + "\n").encode())
                    else:
                        hd.update(ts=ts, state="ok", len=len(segs[cam]))
                        c.sendall((json.dumps(hd) + "\n").encode() + segs[cam])
                        stats["frames"] += 1
                stats["headers"] += 1
                if stats["headers"] % 20 == 0:
                    print(f"[tap] headers={stats['headers']} frames={stats['frames']} gear={g}", flush=True)
        except (ConnectionError, OSError) as e:
            print("[tap] client gone:", e, flush=True)
        finally:
            c.close()

    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", a.port))
    s.listen(4)
    print(f"[tap] fake LiveTap on 127.0.0.1:{a.port}, {a.fps} fps, gears {script}", flush=True)
    while True:
        c, addr = s.accept()
        threading.Thread(target=serve, args=(c, addr), daemon=True).start()


if __name__ == "__main__":
    sys.exit(main())
