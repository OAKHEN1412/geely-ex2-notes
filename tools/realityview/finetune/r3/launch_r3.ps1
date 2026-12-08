# r3: extract -> teacher (7 pass) -> fuse -> view teacher -> build -> train (ต่อจาก r2b)  แต่ละขั้นต่อด้วย && หยุดทันทีถ้าพัง
$T = "D:\ex2ft\r3repo\_build\models\teachers"
$cmd = "python 01_extract.py && python 02_teacher.py $T && python 03_fuse.py && python 02b_view_teacher.py $T && python 05_build.py && python r2\train2.py D:\ex2ft\r3repo\_build\models\base\yolo11s_ex2_r2b.pt r3_s --epochs 7 --lr0 0.001 --replay 0.5 --close 2"
& D:\ex2ft\r3\job3.ps1 pipe3 $cmd
