"""เฝ้างานบน pc2: แจ้ง Telegram เมื่อผิดปกติ (จบด้วย error, Traceback/OOM, loss เป็น nan, log นิ่ง > 30 นาที, D: เหลือ < 10 GB) — เตือนเรื่องละครั้ง; จบเองเมื่อมี <job>.done
ใช้: python r2/watch.py <job> [<job2> ...]   (เฝ้าต่อกันทีละงานตามลำดับ)"""
import os, re, shutil, subprocess, sys, time
LOG = r"D:\ex2ft\logs"; sent = set()


def tg(key, msg):
    if key in sent: return
    sent.add(key); subprocess.run(["powershell", "-NoProfile", "-File", r"D:\ex2-dashcam\tg_notify.ps1", msg]); print(time.strftime("%H:%M"), msg, flush=True)


for job in sys.argv[1:]:
    lp, dp = os.path.join(LOG, job + ".log"), os.path.join(LOG, job + ".done"); t0 = time.time()
    while not os.path.exists(dp):
        time.sleep(60)
        free = shutil.disk_usage("D:\\").free / 2 ** 30
        if free < 10: tg("disk", f"EX2 r2 [{job}]: D: free {free:.1f} GB (<10)")
        if not os.path.exists(lp):
            if time.time() - t0 > 1800: tg(job + "nolog", f"EX2 r2 [{job}]: no log after 30 min")
            continue
        if time.time() - os.path.getmtime(lp) > 1800 and "gate" not in job: tg(job + "stall", f"EX2 r2 [{job}]: log silent > 30 min (stall?)")
        with open(lp, "rb") as f:
            f.seek(max(os.path.getsize(lp) - 20000, 0)); tail = f.read().decode("utf-8", "replace")
        if "out of memory" in tail.lower(): tg(job + "oom", f"EX2 r2 [{job}]: CUDA out of memory")
        elif "Traceback" in tail: tg(job + "tb", f"EX2 r2 [{job}]: Traceback in log")
        if re.search(r"(?<![A-Za-z_])nan(?![A-Za-z_])", tail): tg(job + "nan", f"EX2 r2 [{job}]: NaN in training log")
    rc = open(dp).read().strip()
    if rc != "0": tg(job + "rc", f"EX2 r2 [{job}]: finished with exit code {rc}")
    print(job, "done rc", rc, flush=True)
