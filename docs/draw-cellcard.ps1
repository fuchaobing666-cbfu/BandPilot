Add-Type -AssemblyName System.Drawing

# 画新版蜂窝卡（1.0.4 / 43）的三态：单卡、双卡在卡1上网、数据关闭
# 尺寸基准：手环逻辑宽 168，这里 3 倍放大，卡片宽 504 像素
$W = 1720; $H = 360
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

# $mode: single | dual1 | off
function Frame($ox, $oy, $mode, $caption) {
  $frame = [System.Drawing.Color]::FromArgb(255, 60, 68, 82)
  RoundRect ($ox-10) ($oy-10) 540 250 40 ([System.Drawing.Color]::FromArgb(255, 5, 7, 12)) $frame 3 | Out-Null
  $g.DrawString("腕舵", (F 30 $true), $white, $ox+14, $oy+6)

  $cy = $oy + 60
  if ($mode -eq 'single') {
    RoundRect ($ox+6) $cy 504 54 10 ([System.Drawing.Color]::FromArgb(255, 30, 44, 58)) $null 1 | Out-Null
    $g.DrawString("蜂窝", (F 20 $false), $grey, $ox+20, $cy+15)
    $g.DrawString("中国广电", (F 20 $false), $white, $ox+372, $cy+15)
  } else {
    # 双卡：标题行 + 两行卡，高度自适应（约 54 + 2*30）
    RoundRect ($ox+6) $cy 504 116 10 ([System.Drawing.Color]::FromArgb(255, 30, 44, 58)) $null 1 | Out-Null
    $g.DrawString("蜂窝", (F 20 $false), $grey, $ox+20, $cy+11)
    $right = if ($mode -eq 'dual1') { "卡1 上网" } else { "已关闭" }
    $rb = if ($mode -eq 'dual1') { $white } else { $grey }
    $g.DrawString($right, (F 20 $false), $rb, $ox+368, $cy+11)

    $rows = @(
      @{ name="卡1 中国广电 4/4"; on=($mode -eq 'dual1') },
      @{ name="卡2 中国电信 3/4"; on=$false }
    )
    for ($i = 0; $i -lt 2; $i++) {
      $ry = $cy + 52 + ($i * 30)
      if ($rows[$i].on) {
        $bar = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 142, 240, 210))
        $g.FillRectangle($bar, $ox+22, $ry+3, 2, 18)
        $g.DrawString($rows[$i].name, (F 18 $false), $teal, $ox+32, $ry)
      } else {
        $g.DrawString($rows[$i].name, (F 18 $false), $grey, $ox+24, $ry)
      }
    }
  }

  $g.DrawString($caption, (F 18 $false), $grey, $ox+6, $oy+196)
}

Frame 40 30 'single' '单卡：一行，右侧只留运营商'
Frame 620 30 'dual1' '双卡：标题行说清走哪张，两卡各一行可点'
Frame 1200 30 'off' '数据关闭：整卡变灰，两行仍可点'

$out = Join-Path $PSScriptRoot '手环蜂窝卡改版.png'
$bmp.Save($out, [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
"$out  $((Get-Item $out).Length) B"