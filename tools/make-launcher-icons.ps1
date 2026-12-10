<#
.SYNOPSIS
    Rebuilds the launcher icon mipmaps from one square source image.

.DESCRIPTION
    The artwork *is* the icon: every layer is the source picture scaled to the
    density, so what ships is the drawing that was handed over rather than a
    re-composition of it. The adaptive icon (mipmap-anydpi-v26/ic_launcher.xml)
    is checked in by hand and only points at these PNGs.

    Writes, per density, under app/src/main/res:
      mipmap-<density>/ic_launcher_foreground.png   the 108dp adaptive layer
      mipmap-<density>/ic_launcher.png              48dp, rounded corners
      mipmap-<density>/ic_launcher_round.png        48dp, masked to a circle

    The foreground is full bleed on purpose: the launcher's mask crops it to a
    circle or squircle, which is exactly how the picture should be shaped. The
    legacy 48dp PNGs are the pre-Adaptive-Icon fallback (minSdk 26 makes them
    nearly unreachable) and carry the same crop as the platform masks.

    The draft art is `tools/launcher-icon.jpg`; replace it and re-run to move
    the icon onto commissioned artwork.

.EXAMPLE
    tools/make-launcher-icons.ps1

.EXAMPLE
    tools/make-launcher-icons.ps1 -Source C:\path\to\final-icon.png
#>
[CmdletBinding()]
param(
    [string] $Source,
    [string] $ResRoot
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

# Resolved here rather than in the param block: $PSScriptRoot is not populated
# while PowerShell 5.1 is binding parameter defaults.
if (-not $Source)  { $Source  = Join-Path $PSScriptRoot 'launcher-icon.jpg' }
if (-not $ResRoot) { $ResRoot = Join-Path $PSScriptRoot '..\app\src\main\res' }

if (-not (Test-Path -LiteralPath $Source)) {
    throw "No source image at '$Source'."
}

# The densities Android defines. 48dp legacy icons and the 108dp adaptive
# canvas are both scaled by the same factor.
$densities = @(
    @{ Name = 'mdpi';    Scale = 1.0 },
    @{ Name = 'hdpi';    Scale = 1.5 },
    @{ Name = 'xhdpi';   Scale = 2.0 },
    @{ Name = 'xxhdpi';  Scale = 3.0 },
    @{ Name = 'xxxhdpi'; Scale = 4.0 }
)

# The square of the source that is kept; a non-square picture is centre-cropped
# rather than squashed.
function Get-SourceSquare {
    param([System.Drawing.Image] $Image)

    $edge = [Math]::Min($Image.Width, $Image.Height)
    New-Object System.Drawing.Rectangle `
        ([int](($Image.Width - $edge) / 2)), ([int](($Image.Height - $edge) / 2)), $edge, $edge
}

function New-IconBitmap {
    param(
        [System.Drawing.Image] $Image,
        [int] $Size,
        [ValidateSet('square', 'rounded', 'circle')] [string] $Shape = 'square'
    )

    $bitmap   = New-Object System.Drawing.Bitmap $Size, $Size
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.Clear([System.Drawing.Color]::Transparent)
    $graphics.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
    $graphics.InterpolationMode  = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.PixelOffsetMode    = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $graphics.SmoothingMode      = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias

    if ($Shape -ne 'square') {
        $clip = New-Object System.Drawing.Drawing2D.GraphicsPath
        if ($Shape -eq 'circle') {
            $clip.AddEllipse(0, 0, $Size, $Size)
        } else {
            # A squircle-ish corner, the same 24% the platform masks use.
            $diameter = [int][Math]::Round($Size * 0.48)
            $clip.AddArc(0, 0, $diameter, $diameter, 180, 90)
            $clip.AddArc($Size - $diameter, 0, $diameter, $diameter, 270, 90)
            $clip.AddArc($Size - $diameter, $Size - $diameter, $diameter, $diameter, 0, 90)
            $clip.AddArc(0, $Size - $diameter, $diameter, $diameter, 90, 90)
            $clip.CloseFigure()
        }
        $graphics.SetClip($clip)
    }

    $destination = New-Object System.Drawing.Rectangle 0, 0, $Size, $Size
    $square      = Get-SourceSquare -Image $Image

    # TileFlipXY clamps the sampler at the picture's edge; without it bicubic
    # sampling reads past the source and leaves a half-alpha hairline on the
    # outer pixel of a full-bleed layer.
    $attributes = New-Object System.Drawing.Imaging.ImageAttributes
    $attributes.SetWrapMode([System.Drawing.Drawing2D.WrapMode]::TileFlipXY)

    $graphics.DrawImage(
        $Image, $destination,
        $square.X, $square.Y, $square.Width, $square.Height,
        [System.Drawing.GraphicsUnit]::Pixel, $attributes)

    $attributes.Dispose()
    $graphics.Dispose()
    return $bitmap
}

$image = [System.Drawing.Image]::FromFile((Resolve-Path -LiteralPath $Source).Path)

try {
    foreach ($density in $densities) {
        $directory = Join-Path $ResRoot ("mipmap-" + $density.Name)
        New-Item -ItemType Directory -Force -Path $directory | Out-Null

        $foreground = [int][Math]::Round(108 * $density.Scale)
        $legacy     = [int][Math]::Round(48 * $density.Scale)

        $targets = @(
            @{ File = 'ic_launcher_foreground.png'; Size = $foreground; Shape = 'square' },
            @{ File = 'ic_launcher.png';            Size = $legacy;     Shape = 'rounded' },
            @{ File = 'ic_launcher_round.png';      Size = $legacy;     Shape = 'circle' }
        )

        foreach ($target in $targets) {
            $bitmap = New-IconBitmap -Image $image -Size $target.Size -Shape $target.Shape
            $path   = Join-Path $directory $target.File
            $bitmap.Save($path, [System.Drawing.Imaging.ImageFormat]::Png)
            $bitmap.Dispose()
            "{0,-34} {1,4}px" -f ("mipmap-" + $density.Name + '/' + $target.File), $target.Size
        }
    }
}
finally {
    $image.Dispose()
}
