# Vendored assets

## Bundled ECU definition

`definitions/speeduino.ini` is Speeduino's TunerStudio ECU definition
(`speeduino 202504-dev`), shipped for the bundled Speeduino family (ADR 0009).
It is taken from
[speeduino/speeduino](https://github.com/speeduino/speeduino) at commit
`e4a5c4b40f7a9ad12e35f8fba6adf3320c6370d6` (`reference/speeduino.ini`).
**Licence:** GPL-2.0, compatible with this repository's GPL-2.0-only licence.

The definition catalogue (Settings → Definitions → Add definitions) only
downloads open-family definitions from upstream at runtime:

- **rusEFI** — [rusefi/rusefi](https://github.com/rusefi/rusefi) definitions
  from `rusefi.com/online/ini/`, licensed GPL-3.0-or-later with additional
  terms. Not redistributed in the APK.
- **FOME** — [FOME-Tech/fome-fw](https://github.com/FOME-Tech/fome-fw)
  definitions, licensed GPL-3.0-or-later. Not redistributed in the APK.
- **Speeduino** — [speeduino/speeduino](https://github.com/speeduino/speeduino)
  `reference/speeduino.ini`, licensed GPL-2.0; the same asset bundled above is
  also available from upstream at runtime.
- **MegaSquirt MS2 / MS3** — proprietary EFI Analytics / DIYAutoTune
  definitions. Never bundled or hosted by the app; the catalogue only links to
  the firmware package pages at `msextra.com` and imports the user's own
  `.ini` copy.

The hosted update manifest at `docs/definitions/manifest.json` lists only the
open families that may be fetched; the app stores the definition's source URL
and licence so provenance is visible in the detail sheet and About notices.

## Gauge engine

`gauge-core.js` is a build artifact, not source. It is the whole
[`@libretune/gauge-core`](https://github.com/Scotty-Pierce117/LibreTune/tree/main/source_code/packages/gauge-core)
engine bundled into one IIFE:

```
esbuild <gauge-core>/src/index.ts \
  --bundle --format=iife --global-name=GaugeCore --target=chrome100 --minify
```

Regenerate with `tools/build-gauge-core.ps1`; verify what shipped with
`node tools/verify-host.mjs`.

**Vendored at:** LibreTune `269d8b4` (`feature/analog-customization-core`: the
analog style foundation fixes and validation bounds, behavior fields — gain/
offset, min telltale and reset API, startup sweep, stale look, range handling —
the analog appearance tokens across the five circular renderers, and the code-
review fixes for resolved presets/defaults, dashboard cross-validation and
primary-channel-only transforms, on top of the earlier groups engine and the
`label` + `pictogram` renderers), 278,448 bytes.

**Licence:** gauge-core is GPL-2.0-only, as is this repository. The engine is
vendored unchanged — no patches are applied to the bundle, and a phone that needs
a renderer change gets it from LibreTune, not from a fork here.

`host.html` and `host.js` are ours: they mount `GaugeHost`, one canvas per gauge
instance, and drive either the engine's test signal or values pushed from Kotlin.

## Bundled dashboards

`bundled-dashboards/z31-nb.gdash` is the **Z31_NB** dashboard from LibreTune's
gauge-core fixtures
(`source_code/packages/gauge-core/fixtures/dashboards/z31-nb/z31-nb.gdash`),
bundled unchanged under GPL-2.0-only. It is a personal 2005 Mazda MX-5 (NB) MS3
cluster fork inspired by the optional digital instrument cluster offered on the
1984–1989 Nissan 300ZX (Z31). The Z31 digital cluster was created by Nissan's
design and engineering teams; this project is not affiliated with or endorsed
by Nissan, and no original manufacturer logos or artwork are included.

`bundled-dashboards/default.gdash` is an original Gyatt-O-Dash tachometer and
layout inspired by the Mazda RX-8 tachometer face; no Mazda logos or artwork
are included. Its embedded **Gyatt Seven Segment** typeface was generated for
this project (original segment glyphs, no third-party font data).

`bundled-dashboards/default.gdash` is an original Gyatt-O-Dash gauge and page
layout inspired by the tachometer face of the Mazda RX-8. Its face, ticks,
numerals, redline bands and needle are drawn from the declarative analog style
tokens; no Mazda logos, wordmarks, traced artwork or other original
manufacturer artwork are included. This project is not affiliated with or
endorsed by Mazda.

## Material Symbols icons

The curated vector drawables under `app/src/main/res/drawable/ic_*.xml`
(`ic_add`, `ic_aspect`, `ic_attach_file`, `ic_auto_awesome`, `ic_background`,
`ic_bluetooth`, `ic_check`, `ic_chevron_right`, `ic_close`, `ic_content_copy`,
`ic_dashboard`, `ic_delete`, `ic_download`, `ic_grid`, `ic_history`, `ic_info`,
`ic_open_in_new`, `ic_photo_camera`, `ic_redo`, `ic_refresh`, `ic_reset`,
`ic_rotate_screen`, `ic_save`, `ic_share`, `ic_stop`, `ic_tune`, `ic_undo`,
`ic_upload`, `ic_usb`, `ic_visibility_off`) are path data from Google's
[Material Symbols](https://fonts.google.com/icons), licensed under the Apache
License, Version 2.0; `ic_align.xml` is a simple original nine-point grid
drawn for the Align action. They are checked in as small XML drawables instead
of adding the 35 MB `material-icons-extended` artifact; the few remaining
icons come from `material-icons-core` (also Apache-2.0).
