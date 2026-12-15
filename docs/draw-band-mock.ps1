Add-Type -AssemblyName System.Drawing

$W = 1800; $H = 980
$bmp = New-Object System.Drawing.Bitmap($W, $H)
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::ClearTypeGridFit

function F($size, $bold) {
  $style = if ($bold) { [System.Drawing.FontStyle]::Bold } else { [System.Drawing.FontStyle]::Regular }
  New-Object System.Drawing.Font("Microsoft YaHei", $size, $style, [System.Drawing.GraphicsUnit]::Pixel)
}
$bg = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 14, 18, 26))
$g.FillRectangle($bg, 0, 0, $W, $H)

$white = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 243, 248, 251))
$grey  = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 127, 148, 163))
$teal  = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 159, 240, 226))
$blue  = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 133, 183, 235))
$amber = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 242, 192, 120))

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

function Screen($ox, $oy, $kind, $caption) {
  # 手环屏幕外框
  $frame = [System.Drawing.Color]::FromArgb(255, 60, 68, 82)
  $path = RoundRect ($ox-10) ($oy-10) 524 740 44 ([System.Drawing.Color]::FromArgb(255, 5, 7, 12)) $frame 3
  # 顶栏
  $g.DrawString("腕舵", (F 34 $true), $white, $ox+18, $oy+12)
  RoundRect ($ox+378) ($oy+14) 108 40 14 ([System.Drawing.Color]::FromArgb(255, 24, 60, 56)) ([System.Drawing.Color]::FromArgb(115, 127, 224, 208)) 1 | Out-Null
  $g.DrawString("已连接", (F 21 $false), $teal, $ox+392, $oy+22)

  # 四张小卡：电量 / 媒体 / 铃声 / 亮度
  $tiles = @(
    @{t="电量"; v="68%"}, @{t="媒体 ›"; v="8/30"},
    @{t="铃声 ›"; v="5/15"}, @{t="亮度 ›"; v="43%"}
  )
  for ($i=0; $i -lt 4; $i++) {
    $tx = $ox + 10 + (($i % 2) * 254)
    $ty = $oy + 70 + ([math]::Floor($i / 2) * 96)
    RoundRect $tx $ty 240 86 12 ([System.Drawing.Color]::FromArgb(255, 22, 26, 34)) $null 1 | Out-Null
    $g.DrawString($tiles[$i].t, (F 22 $false), $grey, $tx+14, $ty+12)
    $g.DrawString($tiles[$i].v, (F 28 $true), $white, $tx+14, $ty+42)
  }

  # WiFi 行
  $wy = $oy + 270
  RoundRect ($ox+10) $wy 484 62 12 ([System.Drawing.Color]::FromArgb(255, 30, 44, 58)) $null 1 | Out-Null
  $g.DrawString("WiFi", (F 22 $false), $grey, $ox+24, $wy+8)
  $g.DrawString("Xiaomi_Damai  4/4", (F 22 $false), $white, $ox+24, $wy+33)

  # 蜂窝块
  $cy = $oy + 344
  if ($kind -eq 'off') { $fill = [System.Drawing.Color]::FromArgb(255, 24, 27, 33) }
  else { $fill = [System.Drawing.Color]::FromArgb(255, 30, 44, 58) }
  $ch = if ($kind -eq 'dual') { 168 } else { 118 }
  RoundRect ($ox+10) $cy 484 $ch 12 $fill $null 1 | Out-Null
  $g.DrawString("蜂窝数据", (F 22 $false), $grey, $ox+24, $cy+8)

  if ($kind -eq 'off') {
    $g.DrawString("已关闭", (F 22 $false), $white, $ox+342, $cy+8)
  }
  elseif ($kind -eq 'single') {
    $g.DrawString("中国广电", (F 22 $false), $white, $ox+300, $cy+8)
    $g.DrawString("卡1 中国广电 · 4/4 · -77dBm", (F 24 $false), $white, $ox+24, $cy+52)
  }
  else {
    $g.DrawString("双卡", (F 22 $false), $white, $ox+398, $cy+8)
    $g.DrawString("卡1 中国移动 · 3/4 · -101dBm", (F 23 $false), $white, $ox+24, $cy+46)
    $g.DrawString("卡2 中国联通 · 2/4 · -108dBm", (F 23 $false), $white, $ox+24, $cy+96)
  }

  # 底部按钮示意
  $by = $oy + 470
  if ($kind -eq 'dual') { $by = $oy + 540 }
  $labels = @("飞行", "手电", "热点")
  for ($i=0; $i -lt 3; $i++) {
    $bx = $ox + 10 + ($i * 162)
    RoundRect $bx $by 152 46 12 ([System.Drawing.Color]::FromArgb(255, 24, 28, 36)) $null 1 | Out-Null
    $g.DrawString($labels[$i], (F 22 $false), $teal, $bx+50, $by+11)
  }

  # 说明
  $g.DrawString($caption, (F 24 $true), $amber, $ox+6, $oy+760)
}

Screen 70 110 'single' "① 单卡 · 数据开"
Screen 640 110 'dual' "② 双卡 · 数据开"
Screen 1210 110 'off' "③ 关闭 · 灰底 + 已关闭"

$g.DrawString("手环蜂窝数据卡：底色表示开关，右侧只放识别信息（与 WiFi 同一口径）", (F 30 $true), $white, 70, 40)
$g.Dispose()
$bmp.Save("D:\cbfu\HyperFly\band-remote\docs\蜂窝卡显示示意.png", [System.Drawing.Imaging.ImageFormat]::Png)
"ok"