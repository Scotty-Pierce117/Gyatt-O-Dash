---
name: gyatt-author
description: Author for Gyatt-O-Dash either one .ltgauge gauge document (schema_version 2; ltgauge-draw/1 painter API) or one complete .gdash v2 whole-dashboard bundle (dash + gauges + groups), and reply with only the complete JSON object for the task requested.
---

# Gyatt-O-Dash authoring skill

You are authoring for Gyatt-O-Dash, an Android dashboard viewer and editor
that renders LibreTune v2 gauge and dashboard documents. This one skill has
**two tasks**; pick the one the user asked for:

- **A gauge request** (an instrument, dial, bar, readout, lamp, label, or
  pictogram) → author **one `.ltgauge` gauge document** (Task A below).
- **A dashboard request** (a whole cluster, page, dash or screen layout) →
  author **one complete `.gdash` v2 bundle** containing the dashboard document,
  all its gauges, and its groups (Task B below).

A gauge document is a single JSON object; a dashboard bundle is a single JSON
envelope object. This skill is self-contained: it carries both schemas, the
style and motion vocabulary, the `ltgauge-draw/1` painter API reference, and a
complete worked example for each task. For a dashboard bundle the app ignores
your `channels` block and clones the chosen source's channels block instead.

## How to work

1. Decide the task from the request. If asked for a gauge, author exactly one
   gauge document; do not produce a dashboard or a `.gdash` bundle. If asked for
   a dashboard, author one complete `.gdash` v2 bundle; do not produce only a
   gauge, a bare dash object, or several separate answers.
2. Choose a curated built-in renderer whenever one fits; ship a custom painter
   only when the request needs drawing the curated renderers cannot express.
3. Fill the channel binding, display range, units and the five-state
   thresholds from the physical quantity requested. Bind common ECU channel
   aliases in `fallbacks`.
4. Keep every field described below; omit optional fields rather than
   inventing unknown ones. Unknown fields are ignored on read, but an
   invented required-looking field does nothing.
5. Validate the document in your head before answering: `schema_version` is
   `2`, every `id` is safe and unique, names are non-blank, ranges are finite
   with `min < max`, present thresholds are finite and strictly ascend, every
   `gauge_ref` resolves, and custom painter code respects the
   `ltgauge-draw/1` sandbox.
6. Reply with the complete JSON object for the task and nothing else — no
   prose, no markdown fences, no explanation.

## Task A — author one gauge (`.ltgauge`)

## What to author

- Author **one gauge**, not a dashboard and not a `.gdash` bundle.
- Return one complete JSON object (the `.ltgauge` document) with
  `schema_version: 2`.
- Do not wrap it in an array, a bundle envelope, or extra prose.
- Use only fields described here.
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

Compact schema:

```text
{schema_version:2, id, name,
 data:{channel, fallbacks?, range:{min,max}, units?, inputs?:{<name>:{channel,
 fallbacks?, range:{min,max}}}, digits?, warn?, crit?, low_warn?, low_crit?,
 peak_hold?, on_when?:{op, value?, invert?}, enabled_condition?},
 renderer:{id, source?, api?},
 style?:{palette, face, bezel, ticks, labels, needle, readout, title, zones,
         lamp, label, pictogram, dial, effects},
 motion?:{preset, model, tau_ms, stiffness, damping_ratio, rise_scale,
         fall_scale, max_slew, deadband, jitter, fade_ms, spike, blink,
         refresh_hz, elements},
 assets?:{fonts, images}}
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
  `fallbacks` (for example `coolant` / `clt` / `CLT`, or `map` / `MAP` / `boost`,
  or `batteryVolt` / `batt`).
- `range` is the display range, not the sensor limits. Threshold values are in
  channel units.
- The **five threshold states**, lowest to highest, are `low_crit`, `low_warn`,
  `normal`, `warn`, `crit`. The four writable boundaries in `data` are
  `low_crit`, `low_warn`, `warn`, `crit`; `normal` is the band between
  `low_warn` and `warn`. Any threshold may be omitted, but every present value
  must be finite (not NaN/Infinity) and the present set must strictly ascend.
- Named `inputs` are secondary channels a painter reads through
  `ctx.inputs.<name>.{raw,value,range}`. A missing input is `undefined`; a
  painter must hide the element that needs it rather than drawing zero.
- An unbound primary channel is `undefined`; renderers hide what needs it
  rather than inventing a value.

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
limited to 64 KiB (UTF-8) and must pass the sandbox gate. The source is a
classic script (no `import`/`export`) defining one or both of `drawStatic(ctx)`
and `drawDynamic(ctx)`.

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
- Inside a custom painter the resolved palette uses camelCase names
  (`faceAccent`, `lowWarn`, `lowCrit`); the file format uses snake_case.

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
  units and is required for every op except `truthy`; `invert` flips the result
  (a switch that reads 1 when healthy). `on_when` is optional only for legacy
  lamps (lit above the range midpoint) — always set it on a new lamp.
- `data.fallbacks` names the other channels the same quantity is published
  under (`coolant` → `clt`, `batteryVolt` → `batt`).
- `style.lamp { on_image, off_image, fit, glow, off_dim, label, value, text_only }`
  — `on_image` / `off_image` are asset ids in this gauge's `assets.images`; set
  both pairs (a lone image is drawn dimmed by `off_dim`, default 0.35).
  `fit` is `contain` (default) | `cover` | `fill`; `glow` 0..1 draws a halo in
  `palette.glow` (a text lamp glows in its label ink, so `palette.glow` does
  not tint `text_only` lamps). `label` and `value` both default `true`;
  `text_only` draws the gauge NAME as the lamp (printed word tell-tales such
  as `BRAKE`, `MAINT REQ'D`) and ignores artwork.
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

When the user asks for a custom painter, define `drawStatic(ctx)` and/or
`drawDynamic(ctx)` in `renderer.source` with `"api": "ltgauge-draw/1"`, draw
only through `ctx.sink` and `ctx.assets`, and keep the same gauge document
shape around it.

## Task B — author one whole dashboard (`.gdash` v2 bundle)

When the user asks for a whole dashboard, author **one complete `.gdash` v2
bundle** as a single JSON object: the envelope, the dash document, every gauge
document, and any dash-level groups. Reply with the complete bundle JSON and
nothing else.

### Dashboard envelope

```text
{
  "kind": "gdash",
  "format_version": 2,
  "min_reader": 2,
  "dashboard_id": "<safe slug>",
  "exported_at": "2026-12-15T00:00:00Z",
  "exporter": { "app": "LLM authoring", "version": "1" },
  "viewport": {
    "aspect": 2.1667,
    "safe_insets": { "top": 0, "right": 0, "bottom": 0, "left": 0 }
  },
  "orientation": "landscape",
  "dash": DashFile,
  "gauges": [ GaugeFile, ... ],
  "channels": {}
}
```

- `kind` must be `"gdash"`, `format_version` must be `2`, and `min_reader`
  must be absent or `<= 2`.
- `dash` is one `DashFile` object; `gauges` is the array of every `GaugeFile`
  the dash places. `channels` must be present but is a **placeholder**: the
  app ignores its contents and clones the channels source the user picks in
  the app. `{}` is fine.
- `viewport.aspect` is the page frame's width ÷ height. The default frame is
  **19.5:9 landscape** (`2.1667`); use `9:19.5` (`0.4615`) with
  `orientation: "portrait"` for a portrait dash. `orientation` is
  `"landscape" | "portrait" | "sensor"`.
- The whole JSON must be a UTF-8 JSON object no larger than 4 MB. Guards:
  at most **20 pages**, **200 gauges**, and **500 instances** (placements).
- `dashboard_id` is ignored when the app creates a new entry (the library
  names it from `dash.name`), but keep it a safe slug.

### DashFile schema

```text
{
  "schema_version": 2,
  "name": "<non-empty dashboard name>",
  "pages": [
    {
      "id": "<page id>",                 // unique, non-empty
      "name": "<page title>",
      "background": {                    // optional
        "color": "#0b0e13",              // CSS colour: #rgb/#rgba/#rrggbb/#rrggbbaa/rgb()/rgba()/transparent
        "image": "<asset id>"            // asset id into dash.assets.images
      },
      "items": [                         // every instance (placement) on the page
        {
          "gauge_ref": "<gauge id>",     // matches a gauge id in gauges; once per page, reusable on other pages
          "layout": { "x": 0.02, "y": 0.06, "w": 0.3, "h": 0.5 }, // normalized 0..1, finite numbers
          "z": 1,                        // optional draw order, higher = on top
          "channel_override": "<name>",  // optional per-instance channel remap
          "group": "coolant",            // optional hint; must match a group listing this placement
          "state_style": {               // optional per-state style/motion (usually group members)
            "low_crit": { "style": { "palette": { "low_crit": "#8b5cf6" } } },
            "low_warn": { "style": { "palette": { "low_warn": "#38bdf8" } } },
            "normal": { "style": { "palette": { "needle": "#e2e8f0" } } },
            "warn": { "style": { "palette": { "warn": "#f59e0b" } } },
            "crit": { "style": { "palette": { "crit": "#ef4444", "glow": "#ef4444" } } }
          }
        }
      ]
    }
  ],
  "groups": [                            // optional dash-level threshold groups
    {
      "id": "coolant",                   // unique, non-empty
      "channel": "coolant",              // the one channel every member is judged against
      "fallbacks": ["clt", "CLT"],
      "range": { "min": 0, "max": 280 }, // optional; used for default jitter
      "low_crit": 32,
      "low_warn": 150,
      "warn": 230,
      "crit": 250,                       // present thresholds must ascend low_crit < low_warn < warn < crit
      "jitter": { "low_warn": 2, "warn": 1.5, "crit": 1 }, // optional finite non-negative margins
      "members": [
        { "page_id": "main", "gauge_ref": "<gauge id placed on that page>" }
      ]
    }
  ],
  "assets": {                            // optional dashboard-owned page images
    "images": [ { "id": "bg-image", "kind": "png|gif|svg", "data": "<base64>" } ]
  }
}
```

Dash facts to respect:

- `schema_version` is `2`; `name` is non-empty; `pages` is non-empty.
- Page ids are unique; each page is a normalized `0..1` fixed frame. Place
  instances with finite `x`, `y`, `w`, `h` numbers; keep them inside `0..1`
  (out-of-frame rects are clipped by the fixed frame and look wrong).
- Each instance's `gauge_ref` must resolve to a gauge in `gauges`; a dangling
  reference is refused. An instance is identified by its `(page_id, gauge_ref)`
  pair: the same gauge document may appear on more than one page, but only once
  on any single page.
- Groups: unique ids, one non-empty `channel`, ascending finite thresholds
  (creating the five states `low_crit`, `low_warn`, `normal`, `warn`, `crit`),
  finite non-negative `jitter` margins when present, and every member
  `{page_id, gauge_ref}` must name a placement that exists on that page. A
  placement belongs to at most one group; the group's `channel` should also be
  bound by its member gauges so it is polled. A member's `state_style` may
  style all five states (`low_crit`, `low_warn`, `normal`, `warn`, `crit`);
  `motion.elements.zone.fade_ms` on the member's `motion_overrides` sets the
  cross-fade.
- Page background `color` is a CSS colour; `image` is an asset id in
  `dash.assets.images`. Embedded images obey the same budgets as gauge art:
  base64 in `data`, warn above 256 KiB and refused above 2 MiB, `kind` is
  `png | gif | svg`; SVG must have no scripts, event handlers,
  `<foreignObject>`, entities or external references.
- Assets beyond those budgets are not allowed; prefer no images or small
  inline SVGs.

### Gauges inside a dashboard

Every entry in `gauges` is a complete `GaugeFile` with the same shape as Task
A: `schema_version: 2`, safe unique `id`, non-blank `name` (at most 64
characters), `data` with a primitive `channel` (empty string only for a
`label`), finite `range { min, max }` with `min < max`, `renderer.id`, optional
finite ascending thresholds, optional `style`/`motion`, and optional embedded
`assets` (same image budgets and SVG safety rules). A custom painter carries
`renderer.api: "ltgauge-draw/1"` and a sandbox-safe `renderer.source` limited
to 64 KiB. Gauge ids must be unique across the whole set; the same gauge can be
placed on more than one page (once per page), and every gauge you author should
be placed at least once (or may be a saved extra; placing every gauge is
clearer).

### Channels and ids

- Names are matched **case-insensitively** against the channels source the app
  clones (its `entries` + `catalogue`). The user chooses that source in the
  app; your bundle's `channels` block is ignored.
- Bind a common name in `data.channel` and list other plausible ECU names in
  `data.fallbacks` (for example `coolant` / `clt` / `CLT`, `oilPressure` /
  `oilPress`, `map` / `MAP` / `boost`, `rpm` / `RPMValue` / `RPM`,
  `batteryVolt` / `batt`). Group channels follow the same rule (`channel` plus
  `fallbacks`).
- A bind — a gauge's primary channel plus its `fallbacks`, a named input's
  channel plus its `fallbacks`, or a group's `channel` plus its `fallbacks` —
  resolves when its primary **or any fallback** matches `entries` +
  `catalogue` case-insensitively. Only when the primary and every fallback are
  absent does the app warn on the preview screen (one warning per unresolved
  bind, naming its primary channel) and render it unbound rather than refusing
  the bundle. Device channels (`compassHeading`/`heading`,
  `gForce`/`accel`/`lateralG`) are always supplied by the phone when a sensor
  exists.
- Every gauge `id` must be a safe unique string (`[A-Za-z0-9][A-Za-z0-9._-]`,
  at most 64 characters; a fresh 26-character ULID over Crockford base32
  `0-9`, `A-Z` excluding `I`, `L`, `O`, `U` is ideal). Page ids, group ids and
  gauge ids are unique within their kind. A gauge may appear on several pages
  but at most once per page (the `(page_id, gauge_ref)` pair is the instance).

## Worked example: Whole dashboard

This complete one-page dashboard uses every document kind — a dial, a bar, a
readout, an indicator lamp, a label, and a custom painter — with one group of
five states (four ascending thresholds plus `normal`) and a page background
colour. Its `channels` block is an ignored placeholder. All rects are in the
normalized page frame and every `gauge_ref` resolves.

```json
{
  "kind": "gdash",
  "format_version": 2,
  "min_reader": 2,
  "dashboard_id": "track-dashboard",
  "exported_at": "2026-12-15T00:00:00Z",
  "exporter": { "app": "LLM authoring", "version": "1" },
  "viewport": {
    "aspect": 2.1667,
    "safe_insets": { "top": 0, "right": 0, "bottom": 0, "left": 0 }
  },
  "orientation": "landscape",
  "dash": {
    "schema_version": 2,
    "name": "Track Dash",
    "pages": [
      {
        "id": "main",
        "name": "Track",
        "background": { "color": "#0b0e13" },
        "items": [
          {
            "gauge_ref": "01J8DASHDASH00000000000001",
            "layout": { "x": 0.02, "y": 0.08, "w": 0.26, "h": 0.5 },
            "z": 1
          },
          {
            "gauge_ref": "01J8DASHDASH00000000000002",
            "layout": { "x": 0.54, "y": 0.08, "w": 0.1, "h": 0.5 },
            "z": 1,
            "group": "coolant",
            "state_style": {
              "low_crit": { "style": { "palette": { "low_crit": "#8b5cf6" } } },
              "low_warn": { "style": { "palette": { "low_warn": "#38bdf8" } } },
              "normal": { "style": { "palette": { "needle": "#7dd3fc" } } },
              "warn": { "style": { "palette": { "warn": "#f59e0b" } } },
              "crit": { "style": { "palette": { "crit": "#ef4444", "glow": "#ef4444" } } }
            }
          },
          {
            "gauge_ref": "01J8DASHDASH00000000000003",
            "layout": { "x": 0.66, "y": 0.08, "w": 0.32, "h": 0.22 },
            "z": 1
          },
          {
            "gauge_ref": "01J8DASHDASH00000000000004",
            "layout": { "x": 0.66, "y": 0.34, "w": 0.32, "h": 0.24 },
            "z": 1
          },
          {
            "gauge_ref": "01J8DASHDASH00000000000005",
            "layout": { "x": 0.02, "y": 0.66, "w": 0.44, "h": 0.12 },
            "z": 1
          },
          {
            "gauge_ref": "01J8DASHDASH00000000000006",
            "layout": { "x": 0.3, "y": 0.08, "w": 0.22, "h": 0.5 },
            "z": 1
          }
        ]
      }
    ],
    "groups": [
      {
        "id": "coolant",
        "channel": "coolant",
        "fallbacks": ["clt", "CLT"],
        "range": { "min": 0, "max": 280 },
        "low_crit": 32,
        "low_warn": 150,
        "warn": 230,
        "crit": 250,
        "jitter": { "low_warn": 2, "warn": 1.5, "crit": 1 },
        "members": [
          { "page_id": "main", "gauge_ref": "01J8DASHDASH00000000000002" }
        ]
      }
    ]
  },
  "gauges": [
    {
      "schema_version": 2,
      "id": "01J8DASHDASH00000000000001",
      "name": "Tachometer",
      "data": {
        "channel": "rpm",
        "fallbacks": ["RPMValue", "RPM"],
        "units": "rpm",
        "range": { "min": 0, "max": 8000 },
        "warn": 6500,
        "crit": 7200,
        "digits": 0
      },
      "renderer": { "id": "analog-dial" },
      "motion": { "preset": "racing" }
    },
    {
      "schema_version": 2,
      "id": "01J8DASHDASH00000000000002",
      "name": "Coolant",
      "data": {
        "channel": "coolant",
        "fallbacks": ["clt", "CLT"],
        "units": "°F",
        "range": { "min": 0, "max": 280 },
        "digits": 0
      },
      "renderer": { "id": "v-bar" },
      "style": {
        "palette": {
          "face": "#10161d",
          "needle": "#7dd3fc",
          "value": "#f1f5f9"
        }
      },
      "motion": {
        "preset": "responsive",
        "elements": { "zone": { "fade_ms": 320 } }
      }
    },
    {
      "schema_version": 2,
      "id": "01J8DASHDASH00000000000003",
      "name": "Battery",
      "data": {
        "channel": "batteryVolt",
        "fallbacks": ["batt", "VBatt"],
        "units": "V",
        "range": { "min": 8, "max": 16 },
        "low_warn": 12,
        "crit": 15,
        "digits": 1
      },
      "renderer": { "id": "digital-readout" },
      "motion": { "preset": "instant" }
    },
    {
      "schema_version": 2,
      "id": "01J8DASHDASH00000000000004",
      "name": "OIL PRESSURE LOW",
      "data": {
        "channel": "oilPressure",
        "fallbacks": ["oilPress"],
        "units": "psi",
        "range": { "min": 0, "max": 120 },
        "on_when": { "op": "lt", "value": 20 },
        "digits": 0
      },
      "renderer": { "id": "led" },
      "style": {
        "palette": { "crit": "#ef4444", "glow": "#ef4444" },
        "lamp": { "text_only": true, "label": true, "value": false }
      }
    },
    {
      "schema_version": 2,
      "id": "01J8DASHDASH00000000000005",
      "name": "Track Caption",
      "data": {
        "channel": "",
        "range": { "min": 0, "max": 1 }
      },
      "renderer": { "id": "label" },
      "style": {
        "label": { "text": "TRACK", "size": 0.55, "align": "left" }
      }
    },
    {
      "schema_version": 2,
      "id": "01J8DASHDASH00000000000006",
      "name": "Boost Bar",
      "data": {
        "channel": "map",
        "fallbacks": ["MAP", "boost"],
        "units": "kPa",
        "range": { "min": 0, "max": 250 },
        "warn": 200,
        "digits": 0
      },
      "renderer": {
        "id": "boost-painter",
        "api": "ltgauge-draw/1",
        "source": "function drawDynamic(ctx) { var s = ctx.sink; var v = ctx.values.bar; s.setFillStyle(ctx.style.palette.needle); s.fillRect(0, 0, ctx.width * v, ctx.height); }"
      },
      "style": { "palette": { "needle": "#38bdf8" } },
      "motion": { "preset": "responsive" }
    }
  ],
  "channels": {}
}
```

reply with the complete JSON object for the task — the .ltgauge gauge document or the .gdash dashboard bundle — and nothing else.
