# 拉取手机端全程日志到项目 logs/ 目录
# 用法：pwsh -File .\tools\pull-logs.ps1 [-Lines 120] [-Serial <设备序列号>] [-Adb <adb 路径>]
#   -Serial 省略时用 adb 默认设备（只连了一台手机就不用填）；也可用环境变量 BAND_SERIAL
#   -Adb    省略时用 PATH 里的 adb；没配 PATH 就显式传全路径
param(
    [int]$Lines = 0,
    [string]$Serial = $env:BAND_SERIAL,
    [string]$Adb = 'adb'
)

$dst = Join-Path $PSScriptRoot '..\logs'
$dst = [System.IO.Path]::GetFullPath($dst)

if (!(Test-Path $dst)) { New-Item -ItemType Directory -Path $dst | Out-Null }

$target = @()
if ($Serial) { $target = @('-s', $Serial) }

& $Adb @target pull /sdcard/Android/data/com.example.bandbridge/files/logs/. $dst 2>&1 | Out-Null

$latest = Get-ChildItem $dst -Filter 'bandbridge-*.log' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $latest) {
    Write-Output "没有找到日志文件，先确认 App 已在手机上启动过。"
    exit 1
}

Write-Output "=$($latest.Name)  $($latest.Length) B  $($latest.LastWriteTime)"
if ($Lines -gt 0) {
    Get-Content $latest.FullName -Tail $Lines
} else {
    Write-Output "已拉取到 $dst"
}