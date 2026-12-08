"""Stand-in for navapp's LiveObjectFeed: listens on 127.0.0.1:47820 and prints/validates the NDJSON frames from the perception app.

  py tools/realityview/live/perception/tools/ndjson_listen.py [--out frames.ndjson]
  adb -s emulator-5590 reverse tcp:47820 tcp:47820
"""
import argparse
import json
import socket
import time


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=47820)
    ap.add_argument("--out", default=None)
    a = ap.parse_args()
    out = open(a.out, "a", encoding="utf-8") if a.out else None
    s = socket.socket()
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("127.0.0.1", a.port))
    s.listen(1)
    print(f"[nav] listening 127.0.0.1:{a.port}", flush=True)
    while True:
        c, addr = s.accept()
        print("[nav] client", addr, flush=True)
        n = bad = 0
        with c, c.makefile("r", encoding="utf-8") as f:
            for line in f:
                try:
                    j = json.loads(line)
                    assert isinstance(j["t"], int) and isinstance(j["objs"], list)
                    assert set(j["pdc"].keys()) == {"front", "rear"} and "gear" in j and "speed" in j
                    for o in j["objs"]:
                        assert isinstance(o["id"], str) and isinstance(o["cls"], str)
                        float(o["x"]); float(o["y"]); float(o["h"])
                except Exception as e:  # noqa: BLE001
                    bad += 1
                    print("[nav] BAD", e, line[:200], flush=True)
                    continue
                n += 1
                if out:
                    out.write(line)
                    out.flush()
                if n % 10 == 1:
                    objs = ", ".join(f'{o["id"]}:{o["cls"]}({o["x"]:.1f},{o["y"]:.1f})' for o in j["objs"])
                    print(f"[nav] #{n} {time.strftime('%H:%M:%S')} gear={j['gear']} speed={j['speed']} pdc={j['pdc']} objs=[{objs}]", flush=True)
        print(f"[nav] client closed after {n} frames ({bad} bad)", flush=True)


if __name__ == "__main__":
    main()
