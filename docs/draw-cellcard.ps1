Add-Type -AssemblyName System.Drawing

# 画蜂窝卡（1.0.6）：一行一张卡 = 卡号+运营商 / 4 根信号条 / 右侧「上网中·切换」胶囊
# 尺寸基准：手环逻辑宽 168，这里 3 倍放大，卡片宽 504
$W = 1760; $H = 400
$bmp = New-Object System.Drawing.Bitmap($W, $H)
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::ClearTypeGridFit

function F($size, $bold) {
  $style = if ($bold) { [System.Drawing.FontStyle]::Bold } else { [System.Drawing.FontStyle]::Regular }
  New-Object System.Drawing.Font("Microsoft YaHei", $size, $style, [System.Drawing.GraphicsUnit]::Pixel)
}

$cBg     = [System.Drawing.Color]::FromArgb(255, 14, 18, 26)
$cCard   = [System.Drawing.Color]::FromArgb(255, 30, 44, 58)
$cCardOff= [System.Drawing.Color]::FromArgb(255, 22, 28, 36)
$cWhite  = [System.Drawing.Color]::FromArgb(255, 243, 248, 251)
$cGrey   = [System.Drawing.Color]::FromArgb(255, 147, 167, 181)
$cTeal   = [System.Drawing.Color]::FromArgb(255, 142, 240, 210)
$cSigOff = [System.Drawing.Color]::FromArgb(255, 51, 71, 90)
$cBorder = [System.Drawing.Color]::FromArgb(255, 61, 82, 98)
$cFrame  = [System.Drawing.Color]::FromArgb(255, 60, 68, 82)

$bWhite = New-Object System.Drawing.SolidBrush $cWhite
$bGrey  = New-Object System.Drawing.SolidBrush $cGrey
$bTeal  = New-Object System.Drawing.SolidBrush $cTeal

$g.FillRectangle((New-Object System.Drawing.SolidBrush $cBg), 0, 0, $W, $H)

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

# 4 根信号条，底部对齐；$filled 为亮起的根数
function DrawSig($x, $baseY, $filled) {
  $heights = @(15, 21, 27, 33)
  for ($i = 0; $i -lt 4; $i++) {
    $h = $heights[$i]
    $cx = $x + $i * 15
    $color = if ($i -lt $filled) { $cTeal } else { $cSigOff }
    $b = New-Object System.Drawing.SolidBrush $color
    $g.FillRectangle($b, $cx, $baseY - $h, 9, $h)
    $b.Dispose()
  }
}

# 胶囊按钮：$solid = 当前上网卡（实心亮），否则描边
function DrawBadge($rightX, $centerY, $text, $solid) {
  $font = F 27 $false
  $sz = $g.MeasureString($text, $font)
  $w = [int]$sz.Width + 34
  $h = 45
  $x = $rightX - $w
  $y = $centerY - [int]($h / 2)
  if ($solid) {
    RoundRect $x $y $w $h 22 $cTeal $cTeal 1 | Out-Null
    $b = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 8, 32, 42))
    $g.DrawString($text, $font, $b, $x + 17, $y + 8)
  } else {
    RoundRect $x $y $w $h 22 $null $cBorder 1 | Out-Null
    $g.DrawString($text, $font, $bGrey, $x + 17, $y + 8)
  }
}

# $mode: dual1 | dual2 | off
function Frame($ox, $oy, $mode, $caption) {
  RoundRect ($ox-10) ($oy-10) 560 300 40 ([System.Drawing.Color]::FromArgb(255, 5, 7, 12)) $cFrame 3 | Out-Null
  $g.DrawString("腕舵", (F 30 $true), $bWhite, $ox+14, $oy+4)

  $cy = $oy + 58
  $off = ($mode -eq 'off')
  $cardColor = if ($off) { $cCardOff } else { $cCard }
  # 标题 60 + 两行 66*2 + 上下 padding 18/21
  RoundRect ($ox+6) $cy 504 231 12 $cardColor $null 1 | Out-Null

  $g.DrawString("蜂窝", (F 20 $false), $bGrey, $ox+24, $cy+16)
  if ($off) {
    $fb = F 20 $false
    $fw = [int]$g.MeasureString("已关闭", $fb).Width
    $g.DrawString("已关闭", $fb, $bGrey, $ox+486-$fw, $cy+16)
  }

  $rows = @(
    @{ name = "卡1 中国广电"; lv = 4; on = ($mode -eq 'dual1') },
    @{ name = "卡2 中国电信"; lv = 4; on = ($mode -eq 'dual2') }
  )
  for ($i = 0; $i -lt 2; $i++) {
    $rowTop = $cy + 52 + ($i * 66)
    $mid = $rowTop + 33
    $nameColor = if ($off) { $cGrey } else { $cWhite }
    $g.DrawString($rows[$i].name, (F 30 $false), (New-Object System.Drawing.SolidBrush $nameColor), $ox+24, $rowTop+13)
    DrawSig ($ox+24+222) ($mid+16) $rows[$i].lv
    $label = if ($rows[$i].on -and -not $off) { "上网中" } else { "切换" }
    DrawBadge ($ox+480) $mid $label ($rows[$i].on -and -not $off)
  }

  $g.DrawString($caption, (F 20 $false), $bGrey, $ox+4, $oy+262)
}

Frame 40 30 'dual1' '双卡 · 走卡1：实心胶囊=当前上网卡'
Frame 620 30 'dual2' '点卡2 那一行：立刻切过去，胶囊互换'
Frame 1200 30 'off'   '数据关闭：整卡压暗，点任一行即开启'

$out = Join-Path $PSScriptRoot '手环蜂窝卡改版.png'
$bmp.Save($out, [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
"$out  $((Get-Item $out).Length) B"