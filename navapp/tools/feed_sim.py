#!/usr/bin/env python3
"""Test sender for the OAKHEN Nav live object feed (stdlib only).

Run `adb forward tcp:47820 tcp:47820` first (emulator or device), then:
    py tools/feed_sim.py --seconds 60
Sends ~10 Hz frames: a car ahead slowly closing, one overtaking on the left, a truck behind right.
Optional vehicle state: --pdc-front 60 --pdc-rear 120 --gear 8 --speed 3 (park view shows when speed<8, gear!=R,
pdc<200 cm or an object within 6 m).
Coordinates: x = m right of ego, y = m ahead, h = heading relative to ego (deg clockwise).
"""
import argparse
import json
import math
import socket
import time


def objects(t):
    objs = []
    # car ahead in own lane, closing at 0.6 m/s from 30 m (wraps back to 30 m)
    objs.append({"id": "1", "cls": "car", "x": 0.2 * math.sin(t * 0.5),
                 "y": 30 - (0.6 * t) % 24, "h": 0.0})
    # overtaker on the left: starts 15 m behind, passes at +3 m/s relative, loops
    y = -15 + (3.0 * t) % 45
    objs.append({"id": "2", "cls": "car", "x": -3.5, "y": y, "h": -1.0})
    # truck behind on the right, holding ~14-16 m
    objs.append({"id": "3", "cls": "truck", "x": 3.5, "y": -15 + 1.0 * math.sin(t * 0.3), "h": 0.0})
    # motorcycle weaving ahead-right (appears after 5 s)
    if t > 5:
        objs.append({"id": "4", "cls": "motorcycle", "x": 2.0 + 1.2 * math.sin(t),
                     "y": 12 + 0.5 * t % 20, "h": 8 * math.cos(t)})
    return objs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=47820)
    ap.add_argument("--seconds", type=float, default=30)
    ap.add_argument("--pdc-front", type=int, help="front radar cm (511 = nothing); omit = not sent")
    ap.add_argument("--pdc-rear", type=int, help="rear radar cm (511 = nothing); omit = not sent")
    ap.add_argument("--gear", type=int, help="P=4 R=2 N=0 D=8")
    ap.add_argument("--speed", type=float, help="km/h")
    a = ap.parse_args()
    s = socket.create_connection((a.host, a.port), timeout=5)
    print("connected to %s:%d, sending for %.0f s" % (a.host, a.port, a.seconds))
    t0 = time.time()
    n = 0
    try:
        while time.time() - t0 < a.seconds:
            t = time.time() - t0
            frame = {"t": int(time.time() * 1000), "objs": objects(t)}
            if a.pdc_front is not None or a.pdc_rear is not None:
                frame["pdc"] = {"front": a.pdc_front, "rear": a.pdc_rear}
            if a.gear is not None:
                frame["gear"] = a.gear
            if a.speed is not None:
                frame["speed"] = a.speed
            s.sendall((json.dumps(frame, separators=(",", ":")) + "\n").encode())
            n += 1
            time.sleep(0.1)
    except (BrokenPipeError, ConnectionResetError):
        print("connection closed by app")
    finally:
        s.close()
    print("sent %d frames" % n)


if __name__ == "__main__":
    main()
