# 手环包装机流水线：构建 → 推到手机 → 拉起 AstroBox → 装完自动切回运动健康
# 用法：pwsh -File .\tools\deploy-band.ps1 [-SkipBuild] [-SkipSwitch]
#   -SkipBuild   不重新构建，直接推 dist 下最新的 rpk
#   -SkipSwitch  只推包，不碰 AstroBox / 运动健康（想自己手动装时用）
#   -Adb 省略时用 PATH 里的 adb，没配 PATH 就显式传全路径
param(
    [switch]$SkipBuild,
    [switch]$SkipSwitch,
    [string]$Adb = 'adb'
)

$ErrorActionPreference = 'Stop'
$root = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$qa = Join-Path $root 'quickapp'

function Step($msg) { Write-Output "== $msg" }

# 1. 构建
if (-not $SkipBuild) {
    Step '构建手环包'
    Push-Location $qa
    try { & npm run build 2>&1 | Select-String -Pattern 'build success|ERROR|error' } finally { Pop-Location }
}

$rpk = Get-ChildItem (Join-Path $qa 'dist') -Filter '*.rpk' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $rpk) { throw 'dist 里没有 rpk，先跑一次构建' }
$ver = if ($rpk.Name -match '(\d+\.\d+\.\d+)') { $Matches[1] } else { 'dev' }

# 2. 推到手机
Step "推送 $($rpk.Name)（$($rpk.Length) B）到 /sdcard/Download"
& $Adb push $rpk.FullName "/sdcard/Download/BandPilot-band-$ver.rpk" | Select-Object -Last 1

if ($SkipSwitch) {
    Write-Output "已推送。自己用 AstroBox 装：/sdcard/Download/BandPilot-band-$ver.rpk"
    exit 0
}

# 3. 拉起 AstroBox（此时运动健康多半会被挤掉，属正常）
Step '拉起 AstroBox'
& $Adb shell "am start -n moe.astralsight.astrobox/.MainActivity" | Out-Null

Write-Output ''
Write-Output "接下来在 AstroBox 里装 /sdcard/Download/BandPilot-band-$ver.rpk"
Write-Output '装完回到这个窗口按回车，我把 AstroBox 关掉并拉起运动健康。'
Read-Host '装好后按回车' | Out-Null

# 4. 关掉 AstroBox，让出手环连接
Step '停止 AstroBox'
& $Adb shell "am force-stop moe.astralsight.astrobox" | Out-Null

# 5. 拉起运动健康（它会自己去连手环）与 BandPilot
Step '拉起运动健康与 BandPilot'
& $Adb shell "am start -n com.mi.health/com.xiaomi.fitness.login.SplashActivity" | Out-Null
Start-Sleep -Seconds 2
& $Adb shell "am start -n com.example.bandbridge/.MainActivity" | Out-Null

# 6. 等它连上手环
Write-Output ''
Step '等手环链路恢复（最多 20s）'
$ok = $false
for ($i = 0; $i -lt 10; $i++) {
    Start-Sleep -Seconds 2
    $conn = & $Adb shell "dumpsys bluetooth_manager | grep -c 'com.mi.health'" 2>$null
    & $Adb shell "logcat -d -t 40 | grep -E 'BAND-DIAG|connect state'" 2>$null | Select-Object -Last 2
    $pid2 = & $Adb shell "pidof com.example.bandbridge"
    if ($pid2.Trim()) { $ok = $true; break }
}
if ($ok) { Write-Output 'BandPilot 进程在跑。手环若仍显示「未连接手机」，在运动健康设备页点一次重连即可。' }