<#
.SYNOPSIS
    Rebuilds the launcher icon mipmaps from one square source picture.

.DESCRIPTION
    The artwork *is* the icon: the adaptive foreground is the source picture
    scaled to the density and nothing else. The picture is a cutout - the shorts
    on transparency - so the tile behind it is the adaptive background, and the
    shape of that tile is entirely the launcher's mask (circle, squircle,
    rounded square). Nothing here draws a border or rounds a corner.

    The art is drawn at 78% of the canvas (see `-Scale`): the platform's safe
    zone is the middle 72dp of the 108dp canvas, and a picture that fills the
    canvas instead reads as zoomed-in next to every other icon on the launcher.

    Writes, per density, under app/src/main/res:
      mipmap-<density>/ic_launcher_foreground.png   the 108dp adaptive layer,
                                                   the cutout, full bleed
      mipmap-<density>/ic_launcher.png              the 48dp pre-Adaptive-Icon
      mipmap-<density>/ic_launcher_round.png        fallback: the same cutout on
                                                   the tile colour, no mask

    The two 48dp PNGs are identical and unmasked, and minSdk 26 makes them
    nearly unreachable - a launcher on this app's range always takes the
    mipmap-anydpi-v26 adaptive icon. They exist so no device ever falls back to
    a missing icon, and they carry the tile colour because a raw transparent
    PNG in an old launcher would look like a bug.

    The draft art is `tools/launcher-icon.png`; replace it and re-run when the
    commissioned icon lands. The tile colour lives in two places - here and
    `res/values/colors.xml` - because a 48dp PNG cannot reference a colour
    resource; keep them equal.

.EXAMPLE
    tools/make-launcher-icons.ps1

.EXAMPLE
    tools/make-launcher-icons.ps1 -Source C:\path\to\final-icon.png -Background '#101820'
#>
[CmdletBinding()]
param(
    [string] $Source,
    [string] $ResRoot,
    [string] $Background = '#0F1B2D',
    [double] $Scale = 0.78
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
$tile  = [System.Drawing.ColorTranslator]::FromHtml($Background)

try {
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

        foreach ($target in $targets) {
            $bitmap = New-IconBitmap -Image $image -Size $target.Size -Fill $target.Fill
            $bitmap.Save((Join-Path $directory $target.File), [System.Drawing.Imaging.ImageFormat]::Png)
            $bitmap.Dispose()
            '{0,-36} {1,4}px' -f ('mipmap-' + $density.Name + '/' + $target.File), $target.Size
        }
    }
}
finally {
    $image.Dispose()
}
