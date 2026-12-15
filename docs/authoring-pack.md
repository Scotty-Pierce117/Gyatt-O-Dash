# Gyatt-O-Dash gauge authoring pack

You are authoring one **gauge** for Gyatt-O-Dash, an Android dashboard viewer and
editor that renders LibreTune v2 gauge documents. A gauge is a single JSON
document with the `.ltgauge` extension. This pack is self-contained: it carries
the document schema, the style and motion vocabulary, the `ltgauge-draw/1`
painter API reference, and worked examples.

## What to author

- Author **one gauge**, not a dashboard and not a `.gdash` bundle.
- Return one complete JSON object (the `.ltgauge` document) with
  `schema_version: 2`.
- Do not wrap it in an array, a bundle envelope, or extra prose when asked for
  JSON only.
- Use only fields described here. Unknown fields are ignored on read, but an
  invented required-looking field does nothing.
- Use a fresh unique `id`: a 26-character ULID over Crockford base32
  (`0-9`, `A-Z` excluding `I`, `L`, `O`, `U`), for example
  `01J8DASHGAGE00000000000000`.
- Keep `name` non-blank and at most 64 characters.

## Gauge document shape

```text
{
  "schema_version": 2,
  "id": "<26-character ULID>",
  "name": "<human name>",
  "data": GaugeData,
  "renderer": RendererRef,
  "style": StyleTokens,      // optional; every field optional
  "motion": MotionSpec,      // optional; every field optional
  "assets": Assets           // optional; embedded images/fonts
}
```

### `data` (GaugeData)

```text
{
  "channel": "<primary channel name>",       // case-insensitive match; "" only for label
  "fallbacks": ["<other channel names>"],    // optional; tried in order when channel is absent
  "units": "psi",                            // optional unit suffix shown in readouts
  "range": { "min": 0, "max": 120 },         // required; two finite numbers, min < max
  "inputs": {                                // optional named secondary channels
    "<inputName>": {
      "channel": "<channel>",
      "fallbacks": ["<other names>"],
      "range": { "min": 0, "max": 8000 }
    }
  },
  "low_crit": 10,                            // optional, finite; thresholds must ascend
  "low_warn": 20,                            //   low_crit < low_warn < warn < crit
  "warn": 90,
  "crit": 110,
  "digits": 0,                               // decimal places in the value readout
  "peak_hold": false,                        // optional peak marker for history
  "on_when": {                               // indicator lamps only
    "op": "gte",                             // truthy | gt | gte | lt | lte | eq | neq
    "value": 6500,                           // required for every op except truthy
    "invert": false                          // optional; swaps the result
  },
  "enabled_condition": null                  // optional INI boolean expression; hidden when false
}
```

- Channel names are matched case-insensitively. List the common name in
  `channel` and the other names the ECU definition may publish it under in
  `fallbacks` (for example `coolant` / `clt` / `CLT`, or `map` / `MAP` / `boost`).
- `range` is the display range, not the sensor limits. Threshold values are in
  channel units.
- The **five threshold states**, lowest to highest, are `low_crit`, `low_warn`,
  `normal`, `warn`, `crit`. The four writable boundaries in `data` are
  `low_crit`, `low_warn`, `warn`, `crit`; `normal` is the band between
  `low_warn` and `warn`. Any threshold may be omitted, but every present value
  must be finite and the present set must strictly ascend.
- Named `inputs` are secondary channels a painter reads through
  `ctx.inputs.<name>.{raw,value,range}`. A missing input is `undefined`; a
  painter must hide the element that needs it rather than drawing zero.
- An unbound primary channel is `undefined`; renderers hide what needs it rather
  than inventing a value.

### `renderer` (RendererRef)

For a curated built-in renderer:

```json
{ "id": "analog-dial" }
```

For a custom painter:

```text
{
  "id": "<your-renderer-name>",
  "source": "<classic JavaScript defining drawStatic(ctx) and/or drawDynamic(ctx)>",
  "api": "ltgauge-draw/1"
}
```

`api` is required with `source` and must be exactly `ltgauge-draw/1`; source is
limited to 64 KiB (UTF-8) and must pass the sandbox gate.

### Curated built-in renderers

- Circular dials: `analog-dial`, `tach`, `arc-sweep`, `round`, `fuel-meter`
- Bars: `h-bar`, `v-bar`, `segmented-bar`
- Readout: `digital-readout`
- Time series: `trend`, `histogram`
- Indicator: `led`
- Standalone text: `label`
- Threshold artwork: `pictogram`

Renderers draw with the family defaults unless `style` or `motion` overrides
them. An unknown renderer id falls back to a generic circular renderer; prefer
one of the curated ids unless you intentionally ship a custom painter.

## Style vocabulary (`style` — all fields optional)

Colors are CSS strings (for example `#38bdf8`, `rgba(0,0,0,0.4)`). Every style
field is optional; unset fields inherit the renderer family's defaults.

```text
style: {
  palette: {
    face, face_accent, needle, hub, trim, label, value,
    warn, crit, low_warn, low_crit, plate, glow
  },
  face: { material: "flat|gradient|brushed|carbon|matte|image", radius: 0..0.5,
          inset: number, image: "<asset id>" },
  bezel: { style: "flat|metallic|double|none", width: number, highlight: boolean },
  ticks: { major: int, minor_per_major: int, length: number, width: number,
           placement: "inside|outside", skip_small: boolean },
  labels: { font: FontRef, size: number, rotation: degrees },
  needle: { shape: "blade|tapered|sword|dot|image", length: number, width: number,
            taper: number, hub_radius: number, glow: 0..1, shadow: boolean,
            image: "<asset id>" },
  readout: { font: FontRef, size: number, tabular: boolean, plate: boolean,
             plate_radius: number, unit_inline: boolean, align: "left|center|right" },
  title: { font: FontRef, size: number, transform: "upper|as_is",
           position: "auto|top|bottom" },
  zones: { width: number, inset: number, opacity: 0..1, rounded_caps: boolean },
  dial: { start_deg: 0..360, sweep_deg: 30..360 },
  effects: { outer_shadow: 0..1, reflection: boolean, vignette: boolean,
             text_shadow: boolean, text_outline: boolean },
  lamp: { on_image: "<asset id>", off_image: "<asset id>",
          fit: "contain|cover|fill", glow: 0..1, off_dim: 0..1,
          label: boolean, value: boolean, text_only: boolean },
  label: { text: string, font: FontRef, size: number, align: "left|center|right" },
  pictogram: { images: { low_crit: "<asset id>", low_warn: "<asset id>",
                          normal: "<asset id>", warn: "<asset id>",
                          crit: "<asset id>" } }
}

FontRef: { family: string, weight: 100..900, italic: boolean, tracking: ems }
```

- `dial`: angles are degrees clockwise from 12 o'clock; `start_deg` 225 is
  lower-left and `sweep_deg` 270 is a three-quarter turn.
- `palette.low_warn` / `palette.low_crit` are the cold-state colours; the
  five states use `low_crit`, `low_warn`, normal (the primary `needle`/`value`
  colour), `warn`, `crit`.
- Font sizes are fractions of the face radius (or the short edge for bars,
  readouts and labels).

## Motion vocabulary (`motion` — all fields optional)

Named feel presets: `instant`, `responsive`, `smooth`, `analog`, `heavy`,
`racing`. A preset sits underneath explicit fields; explicit fields win.

- `instant`: snaps to each new sample — digital values, PID outputs, duty cycles
- `responsive`: quick EMA (~45 ms)
- `smooth`: gentle EMA (~160 ms)
- `analog`: critically-ish damped spring (~250 ms settle), slower falling
- `heavy`: slow, fully damped spring (~700 ms)
- `racing`: stiff, underdamped spring with a visible overshoot

```text
motion: {
  preset: "instant|responsive|smooth|analog|heavy|racing",
  model: "instant|ema|spring",
  tau_ms: number,              // EMA time constant
  stiffness: number,           // spring stiffness
  damping_ratio: number,       // 1.0 critically damped; < 1 overshoots
  rise_scale: number,          // response multiplier moving up
  fall_scale: number,          // response multiplier moving down
  max_slew: number,            // max change per second, multiples of range
  deadband: number,            // fraction of range before motion starts
  jitter: number,              // input hysteresis in channel units
  fade_ms: number,             // zone colour cross-fade, 0 = instant
  spike: { enabled: boolean, fraction: number, hold_ms: number },
  blink: { enabled: boolean, period_ms: number, duty: 0..1, phase_ms: number },
  refresh_hz: number,          // per-gauge draw-rate override
  elements: { needle: MotionSpec, value: MotionSpec, bar: MotionSpec,
              zone: MotionSpec }
}
```

`elements` is one level deep — an element spec must not nest its own
`elements`.

## Renderer-specific rules

### Indicator lamps (`renderer.id` = `led`)

A lamp is a stateful element; never bake a tell-tale into a face image or a
painter, because then it can never go out.

- `data.on_when` is the rule that lights it, evaluated against the raw channel
  (so motion never delays a warning). `value` is the threshold in channel
  units; `invert` flips the result. `on_when` is optional only for legacy lamps
  (lit above the range midpoint) — always set it on a new lamp.
- `style.lamp { on_image, off_image, fit, glow, off_dim, label, value, text_only }`
  — `on_image` / `off_image` are asset ids in this gauge's `assets.images`; set
  both pairs (a lone image is drawn dimmed by `off_dim`, default 0.35).
  `fit` is `contain` (default) | `cover` | `fill`; `glow` 0..1 draws a halo in
  `palette.glow`. `label` and `value` both default `true`; `text_only` draws
  the gauge NAME as the lamp (printed word tell-tales such as `BRAKE`) and
  ignores artwork.
- `motion.blink { enabled, period_ms, duty, phase_ms }` — full on+off cycle in
  ms (default 500 = 2 Hz), lit fraction 0..1 (default 0.5), phase stagger in
  ms. `enabled` must be `true` or the spec is inert; a lamp blinks only while
  lit.

### Text labels (`renderer.id` = `label`)

A standalone text instrument that binds nothing (`data.channel` may be empty;
`range` is still required; it never joins groups).

- `style.label { text, font, size, align }` — `text` is the authored content
  (not the gauge name); `size` is a fraction of the short edge; `align` is
  `left` | `center` | `right`; colour resolves from `palette.label`.

### Pictograms (`renderer.id` = `pictogram`)

The five-state threshold-art instrument: binds a channel and thresholds like
any gauge (or reads its group's thresholds) and picks artwork per state.

- `style.pictogram.images { low_crit, low_warn, normal, warn, crit }` — asset
  ids in this gauge's `assets.images`.
- Fallback: unset alert states use the on-art (first set of `warn`, `crit`,
  `low_warn`, `low_crit`); unset `normal` uses the off-art (`normal`, else the
  on-art dimmed by `style.lamp.off_dim`). A two-art pictogram (normal plus one
  alert state) behaves like a lamp.

### Assets and budgets

```text
assets: {
  fonts: [ { family: string, weight: number, italic: boolean, data: "<base64 TTF>" } ],
  images: [ { id: string, kind: "png|gif|svg", data: "<base64>" } ]
}
```

- Every image is embedded base64 in the gauge file; image ids must resolve in
  the same gauge (a missing one is an error).
- Inline SVG is preferred; no scripts, event handlers, `<foreignObject>`,
  entities, or external references.
- An embedded image warns above 256 KiB and is refused above 2 MiB.
- Never reproduce OEM logos, wordmarks, or traced artwork. A pictogram is bare
  (icon on a transparent background, no lens disc) unless it really is a lens.
- A custom painter source is limited to 64 KiB and is statically sandbox-gated:
  forbidden host/network/storage globals (`fetch`, `eval`, `Function`,
  `WebSocket`, `localStorage`, `document`, `globalThis`, `window`, timers,
  `Image`, `Blob`, `URL`, and the rest of the sandbox list), reflection
  members (`.constructor`, `.__proto__`, `.prototype`), `with` statements and
  dynamic `import()` are rejected before the code is stored.

## `ltgauge-draw/1` painter API reference

# ltgauge-draw/1

A renderer is a classic script (no import/export) that defines one or both:

  function drawStatic(ctx)  // face, ticks, labels, title — cached
  function drawDynamic(ctx) // needle, fills, value text — every frame

Both receive `ctx`, an object with:

  ctx.width, ctx.height      component size in CSS px
  ctx.style                  resolved style tokens (palette, lamp, label, pictogram, needle, ticks, …)
  ctx.style.label            { text, font, size, align } — authored text of the label renderer
  ctx.style.pictogram        { images: { lowCrit, lowWarn, normal, warn, crit } } — per-state asset ids
  ctx.data                   { channel, range, warn, crit, low_warn, low_crit, digits, units, on_when, inputs }
  ctx.name                   gauge name (title text)
  ctx.values                 { needle, value, bar, zone } — host-smoothed
  ctx.inputs                 { [name]: { raw, value, range } } — named secondary inputs
  ctx.peakValue              number | null
  ctx.history                number[] (oldest → newest)
  ctx.zone                   'low_crit' | 'low_warn' | 'normal' | 'warn' | 'crit'
  ctx.spikeActive            boolean
  ctx.timeMs                 render clock in ms - only for flashing/pulsing
  ctx.lamp                   { on, blinking, visible, phase } - indicator state
  ctx.assets                 string[] — embedded asset ids you may draw
  ctx.sink                   drawing API (below)

Drawing API (canvas-shaped, one-way — no queries):

  save() restore() translate(x,y) rotate(rad) scale(x,y) clip()
  beginPath() closePath() moveTo(x,y) lineTo(x,y)
  arc(cx,cy,r,startRad,endRad,ccw?) ellipse(...) quadraticCurveTo(...) bezierCurveTo(...)
  rect(x,y,w,h) roundRect(x,y,w,h,r)
  fill() stroke() fillRect(x,y,w,h) clearRect(x,y,w,h)
  setFillStyle(colorOrGradient) setStrokeStyle(colorOrGradient)
  setLineWidth(w) setLineCap(cap) setLineJoin(join) setLineDash([...]) setGlobalAlpha(a)
  setShadow({ color, blur, offsetX, offsetY } | null)
  fillText({ text, x, y, font, color, align?, baseline?, maxWidth?, fit?, shadow? })
  strokeText(spec, width)
  drawImageAsset(id, dx, dy, dw?, dh?)                 // artwork by asset id
  drawImageAssetRect(id, sx, sy, sw, sh, dx, dy, dw, dh) // one atlas, many sprites
  createLinearGradient(x0,y0,x1,y1, stops) / createRadialGradient(...)  // stops inline

Rules:
  - There is NO measureText. Text carries maxWidth + fit ('shrink' | 'truncate')
    and layout happens on the main thread.
  - Draw images by asset id only. Image objects, canvas snapshots and data URLs
    are unavailable: `ctx.assets` lists what exists and an unknown id draws
    nothing until it decodes.
  - Built-in renderers include `label` (standalone authored text: draw
    `ctx.style.label.text` with its resolved typography; it binds nothing) and
    `pictogram` (threshold-art instrument: draw the asset for the current
    zone state from `ctx.style.pictogram.images`; unset alert states fall back
    to the on-art, unset normal to the off-art).
  - Indicator lamps read `ctx.lamp` — do not re-derive the on/off rule.
  - Secondary inputs are declared in `data.inputs`; read `ctx.inputs.<name>.raw`
    for an unsmoothed value and `.value` for the host-smoothed one. A missing
    input is `undefined` — hide the element that needs it instead of drawing 0.
  - No fetch/WebSocket/storage/timers/globalThis/Function/eval/Image/Blob/URL —
    they are rejected before the code is stored and stripped at runtime.
  - Keep to 2000 ops per frame and 250 ms per render.

## Worked example: Oil pressure dial

This is a complete single-gauge walkthrough: channel binding with fallbacks,
range, all five threshold states, style, and motion.

1. **Identity.** `schema_version` is `2`, `id` is a fresh 26-character ULID,
   and `name` is the human-facing title `"Oil Pressure Dial"`.
2. **Channel binding.** `data.channel` is `"oilPressure"`, with
   `fallbacks: ["oilPress", "oilpress", "sensor01", "sensor04"]`: the gauge
   listens for the primary name and falls back through the common aliases and
   the generic sensor slots an ECU definition may use instead. The lookup is
   case-insensitive.
3. **Range and units.** `range: { min: 0, max: 120 }` with `units: "psi"` and
   `digits: 0`. The range is the display scale; thresholds are in psi.
4. **The five threshold states.** The four boundaries ascend:
   `low_crit: 10` (below 10 psi = critical), `low_warn: 20` (10–20 psi = cold
   warning), normal between 20 and 90 psi, `warn: 90` (90–110 psi = warning),
   and `crit: 110` (above 110 psi = critical). All four values lie inside the
   range and satisfy `low_crit < low_warn < warn < crit`.
5. **Renderer.** `"analog-dial"` draws the circular dial family; its tick
   marks, needle, title and readout use the family defaults except where
   `style` overrides them.
6. **Style.** The `palette` sets the dark face (`#14181f`), green needle
   (`#34d399`), amber `warn` (`#f59e0b`), red `crit` (`#ef4444`), blue cold
   `low_warn` (`#38bdf8`), violet `low_crit` (`#8b5cf6`), and matching glow.
7. **Motion.** `motion.preset: "analog"` gives the needle a ~250 ms damped
   spring with a slower fall — how a car oil-pressure gauge moves.

```json
{
  "schema_version": 2,
  "id": "01J8DASHGAGE00000000000000",
  "name": "Oil Pressure Dial",
  "data": {
    "channel": "oilPressure",
    "fallbacks": [
      "oilPress",
      "oilpress",
      "sensor01",
      "sensor04"
    ],
    "units": "psi",
    "range": {
      "min": 0,
      "max": 120
    },
    "low_crit": 10,
    "low_warn": 20,
    "warn": 90,
    "crit": 110,
    "digits": 0
  },
  "renderer": {
    "id": "analog-dial"
  },
  "style": {
    "palette": {
      "face": "#14181f",
      "face_accent": "#1d232e",
      "needle": "#34d399",
      "hub": "#334155",
      "trim": "#94a3b8",
      "label": "#cbd5e1",
      "value": "#e2e8f0",
      "warn": "#f59e0b",
      "crit": "#ef4444",
      "low_warn": "#38bdf8",
      "low_crit": "#8b5cf6",
      "plate": "#0b0e13",
      "glow": "#10b981"
    }
  },
  "motion": {
    "preset": "analog"
  }
}
```

## Worked example: Custom boost bar

A complete custom-painter gauge using `ltgauge-draw/1`. It binds the MAP
channel with fallbacks, uses the same range/threshold rules (`warn: 180`,
`crit: 220` kPa), and supplies `renderer.source` with the required
`renderer.api: "ltgauge-draw/1"`.

- `drawStatic(ctx)` paints the face and the empty bar track once; it is cached.
- `drawDynamic(ctx)` reads the host-smoothed `ctx.values.value`, clamps it to
  the range, picks the state colour from `ctx.zone` (the five-state result),
  fills the bar, and draws the name and the live value with `ctx.sink.fillText`.
- It uses only the allowed drawing sink: no `measureText`, no DOM, no
  `fetch`, no timers. `palette` uses resolved camelCase names (`lowWarn`,
  `lowCrit`) inside a painter.

```json
{
  "schema_version": 2,
  "id": "01J8DASHBAR000000000000000",
  "name": "Boost Bar",
  "data": {
    "channel": "map",
    "fallbacks": [
      "MAP",
      "boost",
      "manifoldPressure",
      "BOOST"
    ],
    "units": "kPa",
    "range": {
      "min": 0,
      "max": 250
    },
    "warn": 180,
    "crit": 220,
    "digits": 0
  },
  "renderer": {
    "id": "custom-boost-bar",
    "source": "function drawStatic(ctx) {\n  var s = ctx.sink;\n  var p = (ctx.style && ctx.style.palette) || {};\n  s.setFillStyle(p.face || '#14181f');\n  s.fillRect(0, 0, ctx.width, ctx.height);\n  s.setStrokeStyle(p.trim || '#94a3b8');\n  s.setLineWidth(1);\n  s.setLineDash([4, 3]);\n  s.beginPath();\n  s.moveTo(16, ctx.height * 0.86);\n  s.lineTo(ctx.width - 16, ctx.height * 0.86);\n  s.stroke();\n  s.setLineDash([]);\n}\n\nfunction drawDynamic(ctx) {\n  var s = ctx.sink;\n  var p = (ctx.style && ctx.style.palette) || {};\n  var min = ctx.data.range.min;\n  var max = ctx.data.range.max;\n  var raw = Number(ctx.values && ctx.values.value);\n  var value = Number.isFinite(raw) ? raw : min;\n  var t = max > min ? (value - min) / (max - min) : 0;\n  if (t < 0) t = 0;\n  if (t > 1) t = 1;\n  var zone = ctx.zone;\n  var color = zone === 'crit' ? (p.crit || '#ef4444')\n    : zone === 'warn' ? (p.warn || '#f59e0b')\n    : zone === 'low_warn' ? (p.lowWarn || '#4fc3f7')\n    : zone === 'low_crit' ? (p.lowCrit || '#ef4444')\n    : (p.needle || '#38bdf8');\n  var left = 16;\n  var width = ctx.width - 32;\n  var barTop = ctx.height * 0.52;\n  var height = ctx.height * 0.22;\n  s.setFillStyle(p.plate || '#0b0e13');\n  s.roundRect(left, barTop, width, height, height * 0.4);\n  s.fill();\n  if (t > 0) {\n    s.setFillStyle(color);\n    s.roundRect(left + 3, barTop + 3, Math.max(height - 6, (width - 6) * t), height - 6, (height - 6) * 0.4);\n    s.fill();\n  }\n  s.fillText({\n    text: ctx.name,\n    x: left,\n    y: ctx.height * 0.26,\n    font: '600 ' + Math.round(ctx.height * 0.12) + 'px sans-serif',\n    color: p.label || '#cbd5e1',\n    align: 'left',\n    baseline: 'middle',\n    maxWidth: width,\n    fit: 'shrink'\n  });\n  s.fillText({\n    text: value.toFixed(ctx.data.digits || 0) + (ctx.data.units ? ' ' + ctx.data.units : ''),\n    x: ctx.width - 16,\n    y: ctx.height * 0.26,\n    font: '700 ' + Math.round(ctx.height * 0.16) + 'px monospace',\n    color: color,\n    align: 'right',\n    baseline: 'middle',\n    maxWidth: width,\n    fit: 'shrink'\n  });\n}",
    "api": "ltgauge-draw/1"
  },
  "style": {
    "palette": {
      "face": "#14181f",
      "face_accent": "#1d232e",
      "needle": "#38bdf8",
      "hub": "#3a4150",
      "trim": "#94a3b8",
      "label": "#cbd5e1",
      "value": "#e2e8f0",
      "warn": "#f59e0b",
      "crit": "#ef4444",
      "low_warn": "#4fc3f7",
      "low_crit": "#8b5cf6",
      "plate": "#0b0e13",
      "glow": "#38bdf8"
    }
  },
  "motion": {
    "preset": "responsive"
  }
}
```

reply with the complete .ltgauge JSON and nothing else.
