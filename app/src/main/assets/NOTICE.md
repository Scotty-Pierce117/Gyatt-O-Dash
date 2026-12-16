# Vendored assets

`gauge-core.js` is a build artifact, not source. It is the whole
[`@libretune/gauge-core`](https://github.com/Scotty-Pierce117/LibreTune/tree/main/source_code/packages/gauge-core)
engine bundled into one IIFE:

```
esbuild <gauge-core>/src/index.ts \
  --bundle --format=iife --global-name=GaugeCore --target=chrome100 --minify
```

Regenerate with `tools/build-gauge-core.ps1`; verify what shipped with
`node tools/verify-host.mjs`.

**Vendored at:** LibreTune `a5cd054` (the groups-consumption fixes: the desktop
renders group state, members survive duplicate/import/remove, group margins and
hysteresis resolved per group and boundary, member needle/readout/lamp fed by
the group channel, the fade no longer churns the static layer, instance presets
resolve above gauge presets, `ZONE_STATES` gated between Rust and TS — on top of
the earlier groups engine and the `label` + `pictogram` renderers), 244,813 bytes.

**Licence:** gauge-core is GPL-2.0-only, as is this repository. The engine is
vendored unchanged — no patches are applied to the bundle, and a phone that needs
a renderer change gets it from LibreTune, not from a fork here.

`host.html` and `host.js` are ours: they mount `GaugeHost`, one canvas per gauge
instance, and drive either the engine's test signal or values pushed from Kotlin.

## Material Symbols icons

The curated vector drawables under `app/src/main/res/drawable/ic_*.xml`
(`dashboard`, `auto_awesome`, `save`, `photo_camera`, `stop`, `content_copy`,
`attach_file`, `history`, `file_upload`, `undo`, `redo`, `grid`, `background`,
`reset`, `add`, `share`, `chevron_right`) are path data from Google's
[Material Symbols](https://fonts.google.com/icons), licensed under the Apache
License, Version 2.0; `ic_align.xml` is a simple original nine-point grid
drawn for the Align action. They are checked in as small XML drawables instead
of adding the 35 MB `material-icons-extended` artifact; the few remaining
icons come from `material-icons-core` (also Apache-2.0).
