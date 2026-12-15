Add-Type -AssemblyName System.Drawing

$W = 1560; $H = 560
$bmp = New-Object System.Drawing.Bitmap($W, $H)
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::ClearTypeGridFit

function F($size, $bold) {
  $style = if ($bold) { [System.Drawing.FontStyle]::Bold } else { [System.Drawing.FontStyle]::Regular }
  New-Object System.Drawing.Font("Microsoft YaHei", $size, $style, [System.Drawing.GraphicsUnit]::Pixel)
}

$bg    = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 14, 18, 26))
$white = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 243, 248, 251))
$grey  = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 147, 167, 181))
$teal  = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 142, 240, 210))
$amber = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 242, 192, 120))
$g.FillRectangle($bg, 0, 0, $W, $H)

function RoundRect($x, $y, $w, $h, $r, $fillColor, $borderColor, $borderW) {
  $p = New-Object System.Drawing.Drawing2D.GraphicsPath
  $p.AddArc($x, $y, $r*2, $r*2, 180, 90)
  $p.AddArc($x+$w-$r*2, $y, $r*2, $r*2, 270, 90)
  $p.AddArc($x+$w-$r*2, $y+$h-$r*2, $r*2, $r*2, 0, 90)
  $p.AddArc($x, $y+$h-$r*2, $r*2, $r*2, 90, 90)
  $p.CloseFigure()
  if ($fillColor -ne $null) { $b = New-Object System.Drawing.SolidBrush $fillColor; $g.FillPath($b, $p) }
  if ($borderColor -ne $null) { $pen = New-Object System.Drawing.Pen($borderColor, $borderW); $g.DrawPath($pen, $p) }
  return $p
}

# $activeRow: 0 = 卡1 在上网, 1 = 卡2 在上网
function Band($ox, $oy, $activeRow, $caption) {
  $frame = [System.Drawing.Color]::FromArgb(255, 60, 68, 82)
  RoundRect ($ox-10) ($oy-10) 540 300 44 ([System.Drawing.Color]::FromArgb(255, 5, 7, 12)) $frame 3 | Out-Null

  $g.DrawString("腕舵", (F 32 $true), $white, $ox+16, $oy+10)

  $cy = $oy + 66
  RoundRect ($ox+8) $cy 500 176 12 ([System.Drawing.Color]::FromArgb(255, 30, 44, 58)) $null 1 | Out-Null

  # header
  $g.DrawString("蜂窝数据", (F 21 $false), $grey, $ox+22, $cy+10)
  $right = if ($activeRow -eq 0) { "卡1 上网" } else { "卡2 上网" }
  $g.DrawString($right, (F 21 $false), $white, $ox+396, $cy+10)

  # 两行卡（第一行 y=+48，第二行 y=+100）
  $rows = @(
    @{ slot="卡1"; carrier="中国广电"; lv="4/4"; dbm="-77dBm" },
    @{ slot="卡2"; carrier="中国电信"; lv="3/4"; dbm="-101dBm" }
  )
  for ($i = 0; $i -lt 2; $i++) {
    $ry = $cy + 48 + ($i * 52)
    $isOn = ($i -eq $activeRow)
    if ($isOn) {
      # 左侧 2px 竖条
      $bar = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 142, 240, 210))
      $g.FillRectangle($bar, $ox+26, $ry+2, 2, 24)
    }
    $brush = if ($isOn) { $teal } else { $grey }
    $txt = $rows[$i].slot + " " + $rows[$i].carrier + " · " + $rows[$i].lv + " · " + $rows[$i].dbm
    $g.DrawString($txt, (F 22 $false), $brush, ($ox + $(if ($isOn) { 36 } else { 28 })), $ry)
  }

  $g.DrawString($caption, (F 24 $true), $amber, $ox+2, $oy+320)
}

Band 90 110 0 "① 现在：卡1（广电）在上网"
Band 760 110 1 "② 点「卡2 中国电信」之后"

$g.DrawString("双卡「选卡上网」：点没在上网的那张 → 切过去并开数据；点正在上网的那张 → 关数据", (F 28 $true), $white, 90, 40)
$g.DrawString("示意值取自本机双卡实测（卡1 中国广电 subId=1 / 卡2 中国电信 subId=3）；DSDS 同时只有一张卡能承载数据", (F 20 $false), $grey, 90, 505)

$g.Dispose()
$bmp.Save("D:\cbfu\HyperFly\band-remote\docs\双卡选卡示意.png", [System.Drawing.Imaging.ImageFormat]::Png)
"saved"