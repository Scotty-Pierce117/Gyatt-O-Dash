<#
.SYNOPSIS
    Rebuilds the launcher icon mipmaps from one square source picture.

.DESCRIPTION
    The artwork *is* the icon: the adaptive foreground is the source picture
    scaled to the density and nothing else. The picture is a cutout - the shorts
    on transparency - drawn over a solid tile whose shape the launcher's mask
    decides (circle, squircle, rounded square).

    The tile cannot be transparent: AdaptiveIconDrawable fills its layer bitmap
    with opaque black before drawing, so an empty background renders as a black
    square. `-Background` is therefore always a colour, and it is duplicated in
    `res/values/colors.xml` for the adaptive icon; keep the two equal.

    The art is drawn at 55% of the canvas (see `-Scale`): well inside the
    platform's 72dp safe zone, which is what keeps it from reading as zoomed in
    next to every other icon on the launcher.

    Writes, per density, under app/src/main/res:
      mipmap-<density>/ic_launcher_foreground.png   the 108dp adaptive layer
      mipmap-<density>/ic_launcher_monochrome.png   the themed-icon layer
      mipmap-<density>/ic_launcher.png              the 48dp pre-Adaptive-Icon
      mipmap-<density>/ic_launcher_round.png        fallback

    The monochrome layer is written by default. It is what lets the system theme
    the icon (Android 13+): the launcher takes this silhouette and floods it
    with a colour it picks itself, so the icon matches the rest of the home
    screen instead of keeping its own palette. When the launcher is not theming,
    it ignores this layer and draws the colour layers over the tile. The
    silhouette is the artwork with the two gauge faces knocked out, so the
    shorts-and-gauges still read once everything is one flat colour.
    `-SkipMonochrome` leaves it out - and then the `<monochrome>` element in
    mipmap-anydpi-v26/ic_launcher*.xml has to go too, or the build references a
    missing drawable.

    All of them carry the same cutout over the tile colour. The two 48dp PNGs are
    identical and minSdk 26 makes them nearly unreachable - a launcher on this
    app's range always takes the mipmap-anydpi-v26 adaptive icon - but they exist
    so no device ever falls back to a missing icon.

    The art is `tools/launcher-icon.png`; replace it and re-run when a new icon
    lands. The 48dp PNGs bake `-Background` in because they cannot reference a
    colour resource.

.EXAMPLE
    tools/make-launcher-icons.ps1

.EXAMPLE
    tools/make-launcher-icons.ps1 -Source C:\path\to\final-icon.png -Scale 0.62
#>
[CmdletBinding()]
param(
    [string] $Source,
    [string] $ResRoot,
    [string] $Background = '#1B1D20',
    [double] $Scale = 0.55,
    [switch] $SkipMonochrome
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

# Resolved here rather than in the param block: $PSScriptRoot is not populated
# while PowerShell 5.1 is binding parameter defaults.
if (-not $Source)  { $Source  = Join-Path $PSScriptRoot 'launcher-icon.png' }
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
        [System.Drawing.Color] $Fill = [System.Drawing.Color]::Transparent
    )

    $bitmap   = New-Object System.Drawing.Bitmap $Size, $Size
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.Clear($Fill)
    $graphics.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
    $graphics.InterpolationMode  = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.PixelOffsetMode    = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $graphics.SmoothingMode      = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias

    $edge        = [int][Math]::Round($Size * $Scale)
    $offset      = [int][Math]::Round(($Size - $edge) / 2)
    $destination = New-Object System.Drawing.Rectangle $offset, $offset, $edge, $edge
    $square      = Get-SourceSquare -Image $Image

    # TileFlipXY clamps the sampler at the picture's edge; without it bicubic
    # sampling reads past the source and leaves a half-alpha hairline on the
    # outer pixel.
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
$tile  = if ($Background) { [System.Drawing.ColorTranslator]::FromHtml($Background) } else { [System.Drawing.Color]::Transparent }

# The themed-icon layer: a silhouette of the artwork with the two gauge faces
# knocked out, so it still reads as shorts-and-gauges once the launcher has
# flooded it with a single colour. The dials are addressed as fractions of the
# artwork's bounding box, which is measured here rather than hard-coded; the
# three numbers are per-artwork and have to be re-measured when the art changes
# (they are the inner face of each bezel, measured on tools/launcher-icon.png).
$dialCentres = @(@(0.325, 0.436), @(0.674, 0.436))
$dialRadius  = 0.123

function Get-ArtBox {
    param([System.Drawing.Image] $Image)

    # Measured on a 256px copy: the source can be 2048px wide and this only
    # needs to be right to a percent.
    $probe = New-Object System.Drawing.Bitmap 256, 256
    $graphics = [System.Drawing.Graphics]::FromImage($probe)
    $graphics.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $graphics.DrawImage($Image, 0, 0, 256, 256)
    $graphics.Dispose()

    $minX = 256; $maxX = -1; $minY = 256; $maxY = -1
    for ($y = 0; $y -lt 256; $y++) {
        for ($x = 0; $x -lt 256; $x++) {
            if ($probe.GetPixel($x, $y).A -gt 8) {
                if ($x -lt $minX) { $minX = $x }
                if ($x -gt $maxX) { $maxX = $x }
                if ($y -lt $minY) { $minY = $y }
                if ($y -gt $maxY) { $maxY = $y }
            }
        }
    }
    $probe.Dispose()

    @{ X = $minX / 256.0; Y = $minY / 256.0; W = ($maxX - $minX + 1) / 256.0; H = ($maxY - $minY + 1) / 256.0 }
}

function Clear-Circles {
    param([System.Drawing.Bitmap] $Bitmap, $Circles)

    if (-not $Circles -or $Circles.Count -eq 0) { return }

    $rect = New-Object System.Drawing.Rectangle 0, 0, $Bitmap.Width, $Bitmap.Height
    $data = $Bitmap.LockBits($rect, [System.Drawing.Imaging.ImageLockMode]::ReadWrite, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $stride = $data.Stride
    $bytes = New-Object byte[] ($stride * $Bitmap.Height)
    [System.Runtime.InteropServices.Marshal]::Copy($data.Scan0, $bytes, 0, $bytes.Length)

    foreach ($circle in $Circles) {
        $y0 = [Math]::Max(0, [int][Math]::Floor($circle.Cy - $circle.R))
        $y1 = [Math]::Min($Bitmap.Height - 1, [int][Math]::Ceiling($circle.Cy + $circle.R))
        $x0 = [Math]::Max(0, [int][Math]::Floor($circle.Cx - $circle.R))
        $x1 = [Math]::Min($Bitmap.Width - 1, [int][Math]::Ceiling($circle.Cx + $circle.R))
        for ($y = $y0; $y -le $y1; $y++) {
            $dy = $y - $circle.Cy
            for ($x = $x0; $x -le $x1; $x++) {
                $dx = $x - $circle.Cx
                if ($dx * $dx + $dy * $dy -le $circle.R * $circle.R) {
                    $i = $y * $stride + $x * 4
                    $bytes[$i] = 0; $bytes[$i + 1] = 0; $bytes[$i + 2] = 0; $bytes[$i + 3] = 0
                }
            }
        }
    }

    [System.Runtime.InteropServices.Marshal]::Copy($bytes, 0, $data.Scan0, $bytes.Length)
    $Bitmap.UnlockBits($data)
}

function Set-AlphaThreshold {
    <#
        Forces every pixel either fully opaque or fully clear. The source art
        carries a low-alpha wash outside the drawing (alpha 1-34, tens of
        thousands of pixels); in a tinted silhouette that shows up as specks of
        colour floating beside the icon.
    #>
    param([System.Drawing.Bitmap] $Bitmap, [int] $Threshold = 96)

    $rect = New-Object System.Drawing.Rectangle 0, 0, $Bitmap.Width, $Bitmap.Height
    $data = $Bitmap.LockBits($rect, [System.Drawing.Imaging.ImageLockMode]::ReadWrite, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $stride = $data.Stride
    $bytes = New-Object byte[] ($stride * $Bitmap.Height)
    [System.Runtime.InteropServices.Marshal]::Copy($data.Scan0, $bytes, 0, $bytes.Length)

    for ($y = 0; $y -lt $Bitmap.Height; $y++) {
        $row = $y * $stride
        for ($x = 0; $x -lt $Bitmap.Width; $x++) {
            $i = $row + $x * 4
            if ($bytes[$i + 3] -lt $Threshold) {
                $bytes[$i] = 0; $bytes[$i + 1] = 0; $bytes[$i + 2] = 0; $bytes[$i + 3] = 0
            }
            else {
                # ARGB little-endian: B, G, R, A
                $bytes[$i] = 255; $bytes[$i + 1] = 255; $bytes[$i + 2] = 255; $bytes[$i + 3] = 255
            }
        }
    }

    [System.Runtime.InteropServices.Marshal]::Copy($bytes, 0, $data.Scan0, $bytes.Length)
    $Bitmap.UnlockBits($data)
}

function New-MonochromeMask {
    param(
        [System.Drawing.Image] $Image,
        [int] $Size,
        [hashtable] $ArtBox
    )

    $bitmap   = New-Object System.Drawing.Bitmap $Size, $Size
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.Clear([System.Drawing.Color]::Transparent)
    $graphics.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
    $graphics.InterpolationMode  = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.PixelOffsetMode    = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $graphics.SmoothingMode      = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias

    # A colour matrix turns the picture white while keeping its alpha: the
    # launcher tints the result, so only the silhouette matters here.
    $matrix = New-Object System.Drawing.Imaging.ColorMatrix
    $matrix.Matrix00 = 0; $matrix.Matrix11 = 0; $matrix.Matrix22 = 0
    $matrix.Matrix33 = 1
    $matrix.Matrix40 = 1; $matrix.Matrix41 = 1; $matrix.Matrix42 = 1; $matrix.Matrix44 = 1
    $attributes = New-Object System.Drawing.Imaging.ImageAttributes
    $attributes.SetColorMatrix($matrix)

    $edge        = [int][Math]::Round($Size * $Scale)
    $offset      = [int][Math]::Round(($Size - $edge) / 2)
    $destination = New-Object System.Drawing.Rectangle $offset, $offset, $edge, $edge
    $square      = Get-SourceSquare -Image $Image

    $graphics.DrawImage(
        $Image, $destination,
        $square.X, $square.Y, $square.Width, $square.Height,
        [System.Drawing.GraphicsUnit]::Pixel, $attributes)
    $attributes.Dispose()
    $graphics.Dispose()

    # Knock the gauge faces out of the silhouette.
    $artLeft = $offset + $ArtBox.X * $edge
    $artTop  = $offset + $ArtBox.Y * $edge
    $artWide = $ArtBox.W * $edge
    $artTall = $ArtBox.H * $edge
    $circles = @()
    foreach ($centre in $dialCentres) {
        $circles += @{
            Cx = $artLeft + $centre[0] * $artWide
            Cy = $artTop + $centre[1] * $artTall
            R  = $dialRadius * $artWide
        }
    }
    Clear-Circles -Bitmap $bitmap -Circles $circles

    Set-AlphaThreshold -Bitmap $bitmap -Threshold 96
    return $bitmap
}

function New-ScaledBitmap {
    param([System.Drawing.Image] $Image, [int] $Size)

    $bitmap   = New-Object System.Drawing.Bitmap $Size, $Size
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.Clear([System.Drawing.Color]::Transparent)
    $graphics.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
    $graphics.InterpolationMode  = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.PixelOffsetMode    = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $graphics.SmoothingMode      = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $graphics.DrawImage($Image, 0, 0, $Size, $Size)
    $graphics.Dispose()
    return $bitmap
}

try {
    $monoMask = $null
    if (-not $SkipMonochrome) {
        $artBox = Get-ArtBox -Image $image
        # One crisp mask, thresholded once, then scaled per density: the binary
        # pass is the expensive part and it does not need repeating five times.
        $monoMask = New-MonochromeMask -Image $image -Size 432 -ArtBox $artBox
    }

    foreach ($density in $densities) {
        $directory = Join-Path $ResRoot ('mipmap-' + $density.Name)
        New-Item -ItemType Directory -Force -Path $directory | Out-Null

        $foreground = [int][Math]::Round(108 * $density.Scale)
        $legacy     = [int][Math]::Round(48 * $density.Scale)

        $targets = @(
            @{ File = 'ic_launcher_foreground.png'; Size = $foreground; Fill = [System.Drawing.Color]::Transparent },
            @{ File = 'ic_launcher.png';            Size = $legacy;     Fill = $tile },
            @{ File = 'ic_launcher_round.png';      Size = $legacy;     Fill = $tile }
        )
        if (-not $SkipMonochrome) {
            $targets += @{ File = 'ic_launcher_monochrome.png'; Size = $foreground; Monochrome = $true }
        }

        foreach ($target in $targets) {
            if ($target.Monochrome) {
                $bitmap = New-ScaledBitmap -Image $monoMask -Size $target.Size
            }
            else {
                $bitmap = New-IconBitmap -Image $image -Size $target.Size -Fill $target.Fill
            }
            $bitmap.Save((Join-Path $directory $target.File), [System.Drawing.Imaging.ImageFormat]::Png)
            $bitmap.Dispose()
            '{0,-36} {1,4}px' -f ('mipmap-' + $density.Name + '/' + $target.File), $target.Size
        }
    }

    if ($monoMask) { $monoMask.Dispose() }
}
finally {
    $image.Dispose()
}
