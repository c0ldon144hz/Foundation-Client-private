# Draws Foundation's line icons as 64x64 white PNGs with smooth edges. The game tints them at draw time.
# Run again after changing a shape: .\scripts\make-icons.ps1
[CmdletBinding()] param()
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$root = Split-Path $PSScriptRoot -Parent
$out = Join-Path $root 'game-adapter\field-060\src\main\resources\assets\foundation_game\textures\gui\icons'
New-Item -ItemType Directory -Force $out | Out-Null

function New-Pen([float]$w = 5) {
    $p = [System.Drawing.Pen]::new([System.Drawing.Color]::White, $w)
    $p.StartCap = 'Round'; $p.EndCap = 'Round'; $p.LineJoin = 'Round'; return $p
}
$white = [System.Drawing.SolidBrush]::new([System.Drawing.Color]::White)
function Save-Icon([string]$name, [scriptblock]$draw) {
    $bmp = [System.Drawing.Bitmap]::new(64, 64, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'; $g.PixelOffsetMode = 'HighQuality'; $g.CompositingQuality = 'HighQuality'
    $g.Clear([System.Drawing.Color]::Transparent)
    & $draw $g
    $g.Dispose(); $bmp.Save((Join-Path $out "$name.png"), [System.Drawing.Imaging.ImageFormat]::Png); $bmp.Dispose()
}
function Pts([float[]]$xy) { $list = @(); for ($i = 0; $i -lt $xy.Length; $i += 2) { $list += [System.Drawing.PointF]::new($xy[$i], $xy[$i + 1]) }; return [System.Drawing.PointF[]]$list }

Save-Icon 'pvp' { param($g) $p = New-Pen 5
    $g.DrawLine($p, 14, 14, 46, 46); $g.DrawLine($p, 50, 14, 18, 46)
    $g.DrawLine($p, 38, 50, 50, 38); $g.DrawLine($p, 14, 38, 26, 50); $p.Dispose() }
Save-Icon 'finders' { param($g) $p = New-Pen 5
    $g.DrawEllipse($p, 10, 10, 44, 44); $g.DrawArc($p, 21, 21, 22, 22, 200, 250); $g.DrawLine($p, 32, 32, 47, 17)
    $g.FillEllipse($white, 28, 28, 8, 8); $p.Dispose() }
Save-Icon 'automation' { param($g) $p = New-Pen 5
    $g.DrawEllipse($p, 20, 20, 24, 24)
    for ($i = 0; $i -lt 8; $i++) { $a = $i * [Math]::PI / 4; $g.DrawLine($p, 32 + 16 * [Math]::Cos($a), 32 + 16 * [Math]::Sin($a), 32 + 24 * [Math]::Cos($a), 32 + 24 * [Math]::Sin($a)) }
    $g.FillEllipse($white, 28, 28, 8, 8); $p.Dispose() }
Save-Icon 'upkeep' { param($g) $p = New-Pen 5
    $path = [System.Drawing.Drawing2D.GraphicsPath]::new()
    $path.AddBezier(32, 52, 8, 36, 8, 14, 22, 13); $path.AddBezier(22, 13, 28, 12, 31, 17, 32, 21)
    $path.AddBezier(32, 21, 33, 17, 36, 12, 42, 13); $path.AddBezier(42, 13, 56, 14, 56, 36, 32, 52)
    $g.DrawPath($p, $path); $path.Dispose(); $p.Dispose() }
Save-Icon 'visuals' { param($g) $p = New-Pen 5
    $path = [System.Drawing.Drawing2D.GraphicsPath]::new()
    $path.AddBezier(6, 32, 18, 14, 46, 14, 58, 32); $path.AddBezier(58, 32, 46, 50, 18, 50, 6, 32)
    $g.DrawPath($p, $path); $g.DrawEllipse($p, 24, 24, 16, 16); $path.Dispose(); $p.Dispose() }
Save-Icon 'configs' { param($g) $p = New-Pen 5
    $g.DrawLines($p, (Pts 8,18, 8,50, 56,50, 56,22, 30,22, 25,14, 8,14, 8,18)); $p.Dispose() }
Save-Icon 'settings' { param($g) $p = New-Pen 5
    foreach ($y in 16, 32, 48) { $g.DrawLine($p, 10, $y, 54, $y) }
    $g.FillEllipse($white, 34, 10, 12, 12); $g.FillEllipse($white, 16, 26, 12, 12); $g.FillEllipse($white, 38, 42, 12, 12); $p.Dispose() }
Save-Icon 'pinned' { param($g) $p = New-Pen 5
    $g.DrawLines($p, (Pts 24,10, 40,10, 37,26, 46,36, 18,36, 27,26, 24,10)); $g.DrawLine($p, 32, 36, 32, 54); $p.Dispose() }
Save-Icon 'appearance' { param($g) $p = New-Pen 5
    $path = [System.Drawing.Drawing2D.GraphicsPath]::new()
    $path.AddArc(8, 8, 48, 48, 60, 300); $path.AddBezier(56, 32, 56, 42, 44, 40, 42, 46); $path.AddBezier(42, 46, 40, 52, 44, 56, 36, 56)
    $g.DrawPath($p, $path); $path.Dispose()
    $g.FillEllipse($white, 18, 26, 8, 8); $g.FillEllipse($white, 26, 15, 8, 8); $g.FillEllipse($white, 39, 18, 8, 8); $p.Dispose() }
Save-Icon 'search' { param($g) $p = New-Pen 6; $g.DrawEllipse($p, 10, 10, 32, 32); $g.DrawLine($p, 38, 38, 54, 54); $p.Dispose() }
Save-Icon 'star' { param($g) $p = New-Pen 4.5
    $pts = @(); for ($i = 0; $i -lt 10; $i++) { $a = -[Math]::PI / 2 + $i * [Math]::PI / 5; $r = if ($i % 2) { 11 } else { 25 }; $pts += [System.Drawing.PointF]::new(32 + $r * [Math]::Cos($a), 34 + $r * [Math]::Sin($a)) }
    $g.DrawPolygon($p, [System.Drawing.PointF[]]$pts); $p.Dispose() }
Save-Icon 'star_fill' { param($g) $p = New-Pen 4.5
    $pts = @(); for ($i = 0; $i -lt 10; $i++) { $a = -[Math]::PI / 2 + $i * [Math]::PI / 5; $r = if ($i % 2) { 11 } else { 25 }; $pts += [System.Drawing.PointF]::new(32 + $r * [Math]::Cos($a), 34 + $r * [Math]::Sin($a)) }
    $g.FillPolygon($white, [System.Drawing.PointF[]]$pts); $g.DrawPolygon($p, [System.Drawing.PointF[]]$pts); $p.Dispose() }
Save-Icon 'keyboard' { param($g) $p = New-Pen 5
    $g.DrawRectangle($p, 8, 16, 48, 32)
    foreach ($x in 17, 27, 37, 47) { $g.FillRectangle($white, $x - 3, 24, 6, 5) }
    $g.DrawLine($p, 22, 39, 42, 39); $p.Dispose() }
Save-Icon 'close' { param($g) $p = New-Pen 6; $g.DrawLine($p, 18, 18, 46, 46); $g.DrawLine($p, 46, 18, 18, 46); $p.Dispose() }
Save-Icon 'check' { param($g) $p = New-Pen 6; $g.DrawLines($p, (Pts 14,33, 27,46, 50,19)); $p.Dispose() }
Save-Icon 'info' { param($g) $p = New-Pen 5; $g.DrawEllipse($p, 8, 8, 48, 48); $g.DrawLine($p, 32, 29, 32, 44); $g.FillEllipse($white, 28.5, 16.5, 7, 7); $p.Dispose() }
Save-Icon 'warning' { param($g) $p = New-Pen 5; $g.DrawPolygon($p, (Pts 32,8, 57,53, 7,53)); $g.DrawLine($p, 32, 24, 32, 37); $g.FillEllipse($white, 28.5, 42, 7, 7); $p.Dispose() }
Save-Icon 'error' { param($g) $p = New-Pen 5; $g.DrawEllipse($p, 8, 8, 48, 48); $g.DrawLine($p, 24, 24, 40, 40); $g.DrawLine($p, 40, 24, 24, 40); $p.Dispose() }
Save-Icon 'success' { param($g) $p = New-Pen 5; $g.DrawEllipse($p, 8, 8, 48, 48); $g.DrawLines($p, (Pts 21,33, 29,41, 44,25)); $p.Dispose() }
Save-Icon 'power' { param($g) $p = New-Pen 5.5; $g.DrawArc($p, 12, 12, 40, 40, -55, 290); $g.DrawLine($p, 32, 8, 32, 30); $p.Dispose() }
Save-Icon 'hud' { param($g) $p = New-Pen 5
    $g.DrawRectangle($p, 8, 12, 48, 40); $g.FillRectangle($white, 14, 18, 14, 8); $g.FillRectangle($white, 40, 18, 10, 16); $g.FillRectangle($white, 22, 41, 20, 5); $p.Dispose() }
Save-Icon 'reset' { param($g) $p = New-Pen 5; $g.DrawArc($p, 12, 12, 40, 40, -80, 300); $g.DrawLines($p, (Pts 34,4, 40,12, 31,17)); $p.Dispose() }
Save-Icon 'save' { param($g) $p = New-Pen 5; $g.DrawLines($p, (Pts 10,10, 46,10, 54,18, 54,54, 10,54, 10,10)); $g.DrawRectangle($p, 20, 10, 20, 12); $g.DrawRectangle($p, 19, 34, 26, 20); $p.Dispose() }
Save-Icon 'load' { param($g) $p = New-Pen 5; $g.DrawLine($p, 32, 8, 32, 40); $g.DrawLines($p, (Pts 20,28, 32,40, 44,28)); $g.DrawLines($p, (Pts 10,40, 10,54, 54,54, 54,40)); $p.Dispose() }
Save-Icon 'grid' { param($g) $p = New-Pen 4; foreach ($v in 10, 24, 40, 54) { $g.DrawLine($p, $v, 10, $v, 54); $g.DrawLine($p, 10, $v, 54, $v) }; $p.Dispose() }
Save-Icon 'chevron' { param($g) $p = New-Pen 6; $g.DrawLines($p, (Pts 18,25, 32,39, 46,25)); $p.Dispose() }
Save-Icon 'clock' { param($g) $p = New-Pen 5; $g.DrawEllipse($p, 8, 8, 48, 48); $g.DrawLines($p, (Pts 32,18, 32,32, 42,38)); $p.Dispose() }
Save-Icon 'filter' { param($g) $p = New-Pen 5; $g.DrawLines($p, (Pts 8,12, 56,12, 38,34, 38,52, 26,46, 26,34, 8,12)); $p.Dispose() }
Save-Icon 'plus' { param($g) $p = New-Pen 6; $g.DrawLine($p, 32, 14, 32, 50); $g.DrawLine($p, 14, 32, 50, 32); $p.Dispose() }
Save-Icon 'minus' { param($g) $p = New-Pen 6; $g.DrawLine($p, 14, 32, 50, 32); $p.Dispose() }
Save-Icon 'logo' { param($g)
    # Foundation mark: three stacked slabs, the top one offset.
    $g.FillRectangle($white, 10, 42, 44, 10); $g.FillRectangle($white, 16, 27, 38, 10); $g.FillRectangle($white, 22, 12, 32, 10) }
Write-Host "Icons written to $out"

# Helper textures: a horizontal fade for two-color gradients, and a soft nine-slice shadow.
$gui = Split-Path $out -Parent
$fade = [System.Drawing.Bitmap]::new(64, 4, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
for ($x = 0; $x -lt 64; $x++) { for ($y = 0; $y -lt 4; $y++) { $fade.SetPixel($x, $y, [System.Drawing.Color]::FromArgb([int](255 * (1 - $x / 63)), 255, 255, 255)) } }
$fade.Save((Join-Path $gui 'fade_h.png'), [System.Drawing.Imaging.ImageFormat]::Png); $fade.Dispose()
$shadow = [System.Drawing.Bitmap]::new(64, 64, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
for ($x = 0; $x -lt 64; $x++) { for ($y = 0; $y -lt 64; $y++) {
    # Distance outside a rounded square inset by 22 px, with a gaussian falloff.
    $dx = [Math]::Max([Math]::Abs($x + 0.5 - 32) - 10, 0); $dy = [Math]::Max([Math]::Abs($y + 0.5 - 32) - 10, 0)
    $d = [Math]::Max([Math]::Sqrt($dx * $dx + $dy * $dy) - 2, 0)
    $a = [int](255 * [Math]::Exp(-($d * $d) / (2 * 7.0 * 7.0)))
    $shadow.SetPixel($x, $y, [System.Drawing.Color]::FromArgb($a, 0, 0, 0)) } }
$shadow.Save((Join-Path $gui 'shadow.png'), [System.Drawing.Imaging.ImageFormat]::Png); $shadow.Dispose()
# Corner mask: opaque outside a rounded square, clear inside. Drawn in the card color over a picture, it rounds its corners.
$mask = [System.Drawing.Bitmap]::new(64, 64, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
for ($x = 0; $x -lt 64; $x++) { for ($y = 0; $y -lt 64; $y++) {
    $cx = if ($x -lt 24) { 24 } elseif ($x -ge 40) { 40 } else { $x + 0.5 }; $cy = if ($y -lt 24) { 24 } elseif ($y -ge 40) { 40 } else { $y + 0.5 }
    $d = [Math]::Sqrt([Math]::Pow($x + 0.5 - $cx, 2) + [Math]::Pow($y + 0.5 - $cy, 2)) - 24
    $a = [int](255 * [Math]::Min(1, [Math]::Max(0, $d + 0.5)))
    $mask.SetPixel($x, $y, [System.Drawing.Color]::FromArgb($a, 255, 255, 255)) } }
$mask.Save((Join-Path $gui 'mask.png'), [System.Drawing.Imaging.ImageFormat]::Png); $mask.Dispose()
foreach ($n in 'fade_h', 'shadow', 'mask') { Set-Content -LiteralPath (Join-Path $gui "$n.png.mcmeta") -Value '{"texture":{"blur":true,"clamp":true}}' -Encoding ASCII }
Write-Host 'Helper textures written'
