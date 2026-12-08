$env:PYTHONIOENCODING="utf-8"
New-Item -ItemType Directory -Force D:\ex2ft\r3 | Out-Null
Set-Location D:\ex2ft\r3
& D:\ex2ft\venv\Scripts\python.exe D:\ex2ft\r3\survey3.py D:\ex2ft\r3\survey3.json D:\ex2ft\repo\_build\models\base D:\ex2-dashcam\20261204 D:\ex2-dashcam\20261205 D:\ex2-dashcam\20261206 > D:\ex2ft\r3\survey3.log 2>&1
