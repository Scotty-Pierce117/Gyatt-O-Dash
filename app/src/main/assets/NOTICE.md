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

**Vendored at:** LibreTune `c80a594` (dash-level groups, five `low_crit` /
`low_warn` / `normal` / `warn` / `crit` states, per-state style, zone
`fade_ms`), 239,043 bytes.

**Licence:** gauge-core is GPL-2.0-only, as is this repository. The engine is
vendored unchanged — no patches are applied to the bundle, and a phone that needs
a renderer change gets it from LibreTune, not from a fork here.

`host.html` and `host.js` are ours: they mount `GaugeHost`, one canvas per gauge
instance, and drive either the engine's test signal or values pushed from Kotlin.
