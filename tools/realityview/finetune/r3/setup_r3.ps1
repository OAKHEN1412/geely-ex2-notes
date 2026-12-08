# r3 setup บน pc2: สร้างสำเนาท่อ + ข้อมูลรอบ 2 (เฉพาะ yolo train/val) ไปที่ D:\ex2ft\r3repo โดยไม่แตะ D:\ex2ft\repo ของรอบ 2
$ErrorActionPreference = "Continue"
$R = "D:\ex2ft\r3repo"; $S = "D:\ex2ft\repo"
New-Item -ItemType Directory -Force "$R\_drive\rv_eval3", "$R\_build\models\base", "$R\_build\models\teachers", "$R\_drive\ft_eval_r3\dataset\yolo\images", "$R\_drive\ft_eval_r3\dataset\yolo\labels", "D:\ex2ft\r3\logs", "D:\ex2ft\r3\jobs" | Out-Null
robocopy "$S\tools" "$R\tools" /E /NFL /NDL /NJH /NJS /NP /XD __pycache__ | Out-Null
Copy-Item "$S\_drive\rv_eval3\calib3.json" "$R\_drive\rv_eval3\" -Force
Copy-Item "$S\_build\models\teachers\*" "$R\_build\models\teachers\" -Force
Copy-Item "$S\_build\models\base\*" "$R\_build\models\base\" -Force
$Y2 = "$S\_drive\ft_eval_r2\dataset\yolo"; $Y3 = "$R\_drive\ft_eval_r3\dataset\yolo"
foreach ($k in "images", "labels") { foreach ($s in "train", "val") { robocopy "$Y2\$k\$s" "$Y3\$k\$s" /E /NFL /NDL /NJH /NJS /NP | Out-Null } }
foreach ($k in "images", "labels") { foreach ($s in "train", "val") { "{0}/{1}: {2}" -f $k, $s, (Get-ChildItem "$Y3\$k\$s" | Measure-Object).Count } }
"setup done"
