# pull_dashcam.ps1 - PowerShell port of pull_dashcam.sh (for the always-on home PC, pc2)
# Pulls dashcam clips (/sdcard/EX2DASH/cam) not yet stored locally into <Out>\<YYYYMMDD>\
#   powershell -File pull_dashcam.ps1 [-Dev 100.76.174.70:5555] [-Out D:\ex2-dashcam] [-Wait]
# -Wait: wait for the car to come online (retry every 60 s, up to 24 h)
# Skips the clip being recorded (mtime < 90 s). Pulls to .part then renames.
# Clips later locked (renamed to _lock.mp4) are renamed locally instead of re-pulled.
param(
  [string]$Dev = "100.76.174.70:5555",
  [string]$Out = "D:\ex2-dashcam",
  [string]$Adb = "D:\tools\platform-tools\adb.exe",
  [switch]$Wait
)
$Src = "/sdcard/EX2DASH/cam"
$Log = Join-Path $Out "pull.log"
New-Item -ItemType Directory -Force $Out | Out-Null
function Write-Log($m) { $l = "[{0}] {1}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $m; Write-Output $l; Add-Content -Path $Log -Value $l -Encoding UTF8 }
function Send-Tg($m) { $n = Join-Path $PSScriptRoot "tg_notify.ps1"; if (Test-Path $n) { try { & $n -Text ("EX2 dashcam: " + $m) } catch {} } }
function Test-Online { & $Adb connect $Dev *> $null; & $Adb -s $Dev shell true *> $null; return ($LASTEXITCODE -eq 0) }

# single instance
$lockFile = Join-Path $Out ".pull.lock"
try { $lockStream = [System.IO.File]::Open($lockFile, 'OpenOrCreate', 'ReadWrite', 'None') }
catch { Write-Log "another pull is already running - exit"; exit 0 }

if (-not (Test-Online)) {
  if (-not $Wait) { Write-Log "car offline ($Dev)"; exit 1 }
  Write-Log "waiting for car to come online..."
  $ok = $false
  for ($i = 0; $i -lt 1440; $i++) { Start-Sleep 60; if (Test-Online) { $ok = $true; break } }
  if (-not $ok) { Write-Log "car still offline after 24 h"; Send-Tg "car offline 24 h, pull gave up"; exit 1 }
}
Write-Log "car online - listing clips"

$now = [long](((& $Adb -s $Dev shell date +%s) -join "").Trim())
$list = & $Adb -s $Dev shell "stat -c '%n %s %Y' $Src/cam_*.mp4 2>/dev/null"
if (-not $list) { Write-Log "no clips on car"; exit 0 }

$todo = @(); $total = 0L; $skipRec = 0; $have = 0
foreach ($line in $list) {
  $p = $line.Trim() -split ' '
  if ($p.Count -lt 3) { continue }
  $path = $p[0]; $size = [long]$p[1]; $mtime = [long]$p[2]
  $name = Split-Path $path -Leaf; $day = $name.Substring(4, 8)
  if (($now - $mtime) -lt 90) { $skipRec++; continue }
  $dst = Join-Path (Join-Path $Out $day) $name
  if ((Test-Path $dst) -and (Get-Item $dst).Length -eq $size) { $have++; continue }
  if ($name -like "*_lock.mp4") { $alt = $dst -replace '_lock\.mp4$', '.mp4' } else { $alt = $dst -replace '\.mp4$', '_lock.mp4' }
  if ((Test-Path $alt) -and (Get-Item $alt).Length -eq $size) { Move-Item $alt $dst -Force; $have++; Write-Log "rename: $(Split-Path $alt -Leaf) -> $name"; continue }
  $todo += ,@($path, $size, $dst); $total += $size
}
Write-Log ("have {0} - to pull {1} clips ({2} MB) - skipped recording {3}" -f $have, $todo.Count, [int]($total / 1MB), $skipRec)

$n = 0; $fails = 0; $got = 0L; $t0 = Get-Date
foreach ($t in $todo) {
  $path, $size, $dst = $t; $n++
  New-Item -ItemType Directory -Force (Split-Path $dst) | Out-Null
  $part = "$dst.part"
  & $Adb -s $Dev pull $path $part *> $null
  if ($LASTEXITCODE -eq 0 -and (Test-Path $part) -and (Get-Item $part).Length -eq $size) {
    Move-Item $part $dst -Force; $got += $size
    $el = [math]::Max(1, ((Get-Date) - $t0).TotalSeconds)
    Write-Log ("[{0}/{1}] {2}  ({3}/{4} MB, {5} KB/s)" -f $n, $todo.Count, (Split-Path $dst -Leaf), [int]($got / 1MB), [int]($total / 1MB), [int]($got / 1KB / $el))
  } else {
    Remove-Item $part -ErrorAction SilentlyContinue
    Write-Log ("[{0}/{1}] FAILED: {2}" -f $n, $todo.Count, (Split-Path $dst -Leaf)); $fails++
    if (-not (Test-Online)) { Write-Log "car went offline - rerun to resume"; Send-Tg "car went offline mid-pull ($n/$($todo.Count)); will resume when it is back"; exit 2 }
  }
}
Write-Log ("done: pulled {0} clips ({1} MB) -> {2}" -f $n, [int]($got / 1MB), $Out)
if ($fails -gt 0) { Send-Tg "pull finished with $fails failed clips" } elseif ($n -gt 0) { Send-Tg ("pull done: {0} clips, {1} MB" -f $n, [int]($got / 1MB)) }
