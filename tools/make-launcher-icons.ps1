<#
.SYNOPSIS
    Rebuilds the launcher icon mipmaps from one square source picture.

.DESCRIPTION
    The artwork is the icon: one transparent PNG per density with nothing behind
    it and nothing drawn around it.

    There is deliberately no adaptive icon - no mipmap-anydpi-v26/ic_launcher.xml
    - because an adaptive icon cannot be transparent. It always has a background
    layer, and a transparent one is filled with opaque black before the layers
    are drawn (`AdaptiveIconDrawable.draw` fills its layer bitmap), which is
    exactly what 0.5.6 and 0.5.7 showed on the S26. A legacy icon is the only
    form that hands the launcher nothing but the picture.

    What the launcher then puts behind it is the launcher's business: One UI
    draws its own frame behind icons that are not adaptive, other launchers show
    the PNG bare. Nothing in the APK can change that, and losing the adaptive
    icon also means losing themed-icon support (theming needs `<monochrome>`,
    which only exists on an adaptive icon).

    The art is centred on its own centroid and scaled so its furthest opaque
    pixel lands at `-SafeRadius` of the icon's edge. That keeps the picture
    clear of a circular or squircle mask, so a launcher cannot crop it, and it
    is measured rather than hand-picked: this art already fills a full-bleed
    circle and comes out at about 100%.

    Writes, per density, under app/src/main/res:
      mipmap-<density>/ic_launcher.png          the app icon
      mipmap-<density>/ic_launcher_round.png    the same picture for roundIcon

    Both are the same bitmap - `roundIcon` names a mask a launcher may ask for,
    not a different picture. Android asks for 48dp and scales by density: mdpi
    is 48px, xxxhdpi 192px.

    The art is `tools/launcher-icon.png`; replace it and re-run when a new icon
    lands.

.EXAMPLE
    tools/make-launcher-icons.ps1

.EXAMPLE
    tools/make-launcher-icons.ps1 -Source C:\path\to\new-icon.png
#>
[CmdletBinding()]
param(
    [string] $Source,
    [string] $ResRoot,
    [double] $SafeRadius = 0.47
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

# Where the art actually is: its centroid and the distance to its furthest
# opaque pixel, as fractions of the square. Measured on a small copy - a percent
# is all this needs - and at the same alpha threshold the old silhouette used,
# so the faint wash outside the drawing (alpha 1-34) does not count as artwork.
function Get-ArtMetrics {
    param([System.Drawing.Image] $Image, [int] $Probe = 256)

    $bitmap   = New-Object System.Drawing.Bitmap $Probe, $Probe
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.PixelOffsetMode   = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $square = Get-SourceSquare -Image $Image
    $graphics.DrawImage(
        $Image,
        (New-Object System.Drawing.Rectangle 0, 0, $Probe, $Probe),
        $square.X, $square.Y, $square.Width, $square.Height,
        [System.Drawing.GraphicsUnit]::Pixel)
    $graphics.Dispose()

    $sumX = 0.0; $sumY = 0.0; $count = 0
    for ($y = 0; $y -lt $Probe; $y++) {
        for ($x = 0; $x -lt $Probe; $x++) {
            if ($bitmap.GetPixel($x, $y).A -ge 96) {
                $sumX += $x; $sumY += $y; $count++
            }
        }
    }
    if ($count -eq 0) {
        $bitmap.Dispose()
        throw 'The source picture is fully transparent; there is nothing to draw.'
    }

    $centreX = $sumX / $count
    $centreY = $sumY / $count
    $radius  = 0.0
    for ($y = 0; $y -lt $Probe; $y++) {
        for ($x = 0; $x -lt $Probe; $x++) {
            if ($bitmap.GetPixel($x, $y).A -ge 96) {
                $dx = $x - $centreX
                $dy = $y - $centreY
                $distance = [Math]::Sqrt($dx * $dx + $dy * $dy)
                if ($distance -gt $radius) { $radius = $distance }
            }
        }
    }
    $bitmap.Dispose()

    @{
        CentreX = $centreX / $Probe
        CentreY = $centreY / $Probe
        Radius  = $radius / $Probe
    }
}

function New-IconBitmap {
    param(
        [System.Drawing.Image] $Image,
        [int] $Size,
        [hashtable] $Metrics
    )

    $bitmap   = New-Object System.Drawing.Bitmap $Size, $Size
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.Clear([System.Drawing.Color]::Transparent)
    $graphics.CompositingQuality = [System.Drawing.Drawing2D.CompositingQuality]::HighQuality
    $graphics.InterpolationMode  = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $graphics.PixelOffsetMode    = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $graphics.SmoothingMode      = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias

    $square = Get-SourceSquare -Image $Image
    # Scale so the furthest opaque pixel sits on the safe circle, then place the
    # centroid on the centre of the icon.
    $factor      = ($SafeRadius * $Size) / ($Metrics.Radius * $square.Width)
    $destination = New-Object System.Drawing.Rectangle `
        ([int][Math]::Round($Size / 2 - $Metrics.CentreX * $square.Width * $factor)),
        ([int][Math]::Round($Size / 2 - $Metrics.CentreY * $square.Width * $factor)),
        ([int][Math]::Round($square.Width * $factor)),
        ([int][Math]::Round($square.Height * $factor))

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

try {
    $metrics = Get-ArtMetrics -Image $image
    'art: centroid {0:N3},{1:N3}  radius {2:N3} of the square' -f `
        $metrics.CentreX, $metrics.CentreY, $metrics.Radius

    foreach ($density in $densities) {
        $directory = Join-Path $ResRoot ('mipmap-' + $density.Name)
        New-Item -ItemType Directory -Force -Path $directory | Out-Null

        $size   = [int][Math]::Round(48 * $density.Scale)
        $bitmap = New-IconBitmap -Image $image -Size $size -Metrics $metrics

        foreach ($file in @('ic_launcher.png', 'ic_launcher_round.png')) {
            $bitmap.Save((Join-Path $directory $file), [System.Drawing.Imaging.ImageFormat]::Png)
            '{0,-36} {1,4}px' -f ('mipmap-' + $density.Name + '/' + $file), $size
        }
        $bitmap.Dispose()
    }
}
finally {
    $image.Dispose()
}
