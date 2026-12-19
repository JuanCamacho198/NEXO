#Requires -Version 7.0
<#
.SYNOPSIS
    Render the NSIS installer header and sidebar bitmaps for the desktop app.

.DESCRIPTION
    Rasterises the brand SVGs with headless Microsoft Edge at 4x, downscales
    with System.Drawing and writes 24-bit uncompressed BMPs (the only format
    NSIS accepts) to desktop/src-tauri/icons/installer/.

.EXAMPLE
    pwsh scripts/brand/New-DesktopInstallerBitmaps.ps1
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$outDir = Join-Path $repoRoot 'desktop\src-tauri\icons\installer'
$scale = 4
$pad = 400
$inset = 24

function Find-Edge {
    $candidates = @(
        "${env:ProgramFiles(x86)}\Microsoft\Edge\Application\msedge.exe",
        "$env:ProgramFiles\Microsoft\Edge\Application\msedge.exe"
    )
    $core = Get-ChildItem "${env:ProgramFiles(x86)}\Microsoft\EdgeCore\*\msedge.exe" -ErrorAction SilentlyContinue |
        Sort-Object { [version]$_.Directory.Name } -Descending
    $found = @($candidates | Where-Object { Test-Path $_ }) + @($core | ForEach-Object FullName)
    if (-not $found) { throw 'Microsoft Edge (msedge.exe) not found; it is required to rasterise the SVGs.' }
    $found[0]
}

function Get-SvgInner([string] $path) {
    $svg = Get-Content -Raw -LiteralPath $path
    $svg -replace '<svg\b', '<svg style="display:block;width:100%;height:100%"'
}

function Invoke-EdgeShot([string] $edge, [string] $html, [string] $png, [int] $w, [int] $h, [string] $tmp) {
    $profileDir = Join-Path $tmp ('profile-' + [guid]::NewGuid().ToString('N'))
    $url = ([uri] $html).AbsoluteUri
    $edgeArgs = @(
        '--headless=new', '--disable-gpu', '--hide-scrollbars',
        "`"--user-data-dir=$profileDir`"", '--force-device-scale-factor=1',
        "--window-size=$($w + $pad),$($h + $pad)", "`"--screenshot=$png`"", "`"$url`""
    )
    $proc = Start-Process -FilePath $edge -ArgumentList $edgeArgs -PassThru -Wait -WindowStyle Hidden
    if (-not (Test-Path $png)) { throw "Edge did not produce $png (exit code $($proc.ExitCode))." }
}

function Save-Bmp24([string] $png, [int] $srcW, [int] $srcH, [int] $w, [int] $h, [string] $bmpPath) {
    $full = [System.Drawing.Image]::FromFile($png)
    $src = [System.Drawing.Bitmap]::new($srcW, $srcH, [System.Drawing.Imaging.PixelFormat]::Format24bppRgb)
    $cg = [System.Drawing.Graphics]::FromImage($src)
    $cg.DrawImage($full, [System.Drawing.Rectangle]::new(0, 0, $srcW, $srcH),
        $inset, $inset, $srcW, $srcH, [System.Drawing.GraphicsUnit]::Pixel)
    $cg.Dispose()
    $full.Dispose()
    $dst = [System.Drawing.Bitmap]::new($w, $h, [System.Drawing.Imaging.PixelFormat]::Format24bppRgb)
    try {
        $g = [System.Drawing.Graphics]::FromImage($dst)
        $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
        $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
        $edgeMode = [System.Drawing.Imaging.ImageAttributes]::new()
        $edgeMode.SetWrapMode([System.Drawing.Drawing2D.WrapMode]::TileFlipXY)
        $g.DrawImage($src, [System.Drawing.Rectangle]::new(0, 0, $w, $h),
            0, 0, $srcW, $srcH, [System.Drawing.GraphicsUnit]::Pixel, $edgeMode)
        $edgeMode.Dispose()
        $g.Dispose()
        $dst.Save($bmpPath, [System.Drawing.Imaging.ImageFormat]::Bmp)
    } finally {
        $dst.Dispose()
        $src.Dispose()
    }
}

function New-InstallerBitmap([string] $edge, [string] $tmp, [string] $name, [int] $w, [int] $h, [string] $body) {
    $bw = $w * $scale
    $bh = $h * $scale
    $html = Join-Path $tmp "$name.html"
    $png = Join-Path $tmp "$name.png"
    $doc = "<!DOCTYPE html><html><head><meta charset=`"utf-8`"><style>html,body{margin:0;padding:0;background:#fff}#c{position:relative;left:${inset}px;top:${inset}px;width:${bw}px;height:${bh}px;overflow:hidden}</style></head><body><div id=`"c`">$body</div></body></html>"
    Set-Content -LiteralPath $html -Value $doc -Encoding utf8
    Invoke-EdgeShot $edge $html $png $bw $bh $tmp
    Save-Bmp24 $png $bw $bh $w $h (Join-Path $outDir "$name.bmp")
    Write-Host "Wrote $name.bmp (${w}x${h})"
}

$edge = Find-Edge
$tmp = Join-Path ([IO.Path]::GetTempPath()) ('nexo-installer-bmp-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $tmp, $outDir | Out-Null

try {
    # Header: 150x57 on white, navy horizontal lockup (viewBox 982x434), >= 8px margin.
    $logo = Get-SvgInner (Join-Path $repoRoot 'desktop\public\nexo-logo-horizontal-light.svg')
    $lw = 90 * $scale
    $lh = [math]::Round($lw * 434 / 982)
    $lx = [math]::Round((150 * $scale - $lw) / 2)
    $ly = [math]::Round((57 * $scale - $lh) / 2)
    $header = "<div style=`"position:absolute;left:${lx}px;top:${ly}px;width:${lw}px;height:${lh}px`">$logo</div>"
    New-InstallerBitmap $edge $tmp 'header' 150 57 $header

    # Sidebar: 164x314 vertical gradient, mark centred at ~42% height.
    $mark = Get-SvgInner (Join-Path $repoRoot 'brand\nexo-mark-only.svg')
    # 149px box: the mark has built-in padding, giving a ~96px visible ribbon
    $mw = 149 * $scale
    $mx = [math]::Round((164 * $scale - $mw) / 2)
    $my = [math]::Round(314 * $scale * 0.42 - $mw / 2)
    $sidebar = "<div style=`"position:absolute;inset:0;background:linear-gradient(to bottom,#0b1120,#0D1D3B)`"></div><div style=`"position:absolute;left:${mx}px;top:${my}px;width:${mw}px;height:${mw}px`">$mark</div>"
    New-InstallerBitmap $edge $tmp 'sidebar' 164 314 $sidebar
} finally {
    Remove-Item -Recurse -Force -LiteralPath $tmp -ErrorAction SilentlyContinue
}
