# ใช้: job3.ps1 <name> <command line ...>  -> รัน detached (WMI) ที่ D:\ex2ft\r3repo\tools\realityview\finetune ด้วย FT_ROUND=3 · log = D:\ex2ft\r3\logs\<name>.log · เสร็จแล้วเขียน <name>.done (exit code)
param([string]$name, [string]$cmdline)
New-Item -ItemType Directory -Force D:\ex2ft\r3\logs, D:\ex2ft\r3\jobs | Out-Null
$f = "D:\ex2ft\r3\jobs\$name.cmd"; Remove-Item "D:\ex2ft\r3\logs\$name.done" -ErrorAction SilentlyContinue
@"
@echo off
set FT_ROUND=3
set EX2_CLIPS=D:\ex2-dashcam\20261204;D:\ex2-dashcam\20261205;D:\ex2-dashcam\20261206
set FT_CLEAN_NIGHT=0.15,0.2
set PYTHONIOENCODING=utf-8
set PYTHONUNBUFFERED=1
set PATH=D:\ex2ft\venv\Scripts;%PATH%
cd /d D:\ex2ft\r3repo\tools\realityview\finetune
($cmdline) > D:\ex2ft\r3\logs\$name.log 2>&1
echo %ERRORLEVEL% > D:\ex2ft\r3\logs\$name.done
"@ | Set-Content -Encoding ascii $f
$r = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{CommandLine = "cmd /c $f"}
"started $name pid $($r.ProcessId) rc $($r.ReturnValue)"
