"""รอไฟล์ .done ของงานก่อนหน้า แล้วตรวจว่า exit code = 0 และครูกลางวันครบ N คลิป; ไม่ผ่าน -> แจ้ง Telegram แล้วออกด้วย 1
ใช้: python r2/gate.py <prev.done> <n_day_teacher_files>"""
import glob, os, subprocess, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
while not os.path.exists(sys.argv[1]): time.sleep(10)
rc = open(sys.argv[1]).read().strip(); n = len(glob.glob(os.path.join(C.OUT, "teacher", "2026*.json")))
if rc != "0" or n < int(sys.argv[2]):
    msg = f"EX2 r2: teacher job abnormal (rc={rc}, day clips {n}/{sys.argv[2]}) - pipeline stopped"
    subprocess.run(["powershell", "-NoProfile", "-File", r"D:\ex2-dashcam\tg_notify.ps1", msg]); print(msg); sys.exit(1)
print("gate ok", rc, n)
