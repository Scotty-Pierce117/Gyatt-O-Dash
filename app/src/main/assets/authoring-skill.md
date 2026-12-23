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
complete analog style and behavior field catalogue, the `ltgauge-draw/1`
painter API reference and resolved `ctx.style` tokens, the real-world
photo-to-components method with three breakdowns, the complex-painter and
cluster assembly patterns, and complete worked examples for both tasks and for
complex dashboards. For a dashboard bundle the app ignores your `channels`
block and clones the active ECU definition's channels block instead.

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
4. Use only fields described below; omit optional fields rather than
   inventing unknown ones. **Unknown fields are errors**: the strict schema
   rejects any unknown key (an invented or misspelled field refuses the
   document, it is not ignored). Enum values and numeric bounds are validated
   too.
5. Validate the document in your head before answering: `schema_version` is
   `2`, every `id` is safe and unique, names are non-blank, ranges are finite
   with `min < max`, present thresholds are finite and strictly ascend, every
   `gauge_ref` resolves, and custom painter code respects the
   `ltgauge-draw/1` sandbox.
6. Reply with the complete JSON object for the task and nothing else — no
   prose, no markdown fences, no explanation.
7. If the user replies that the design was refused by validation, fix the named
   validation error in your previous design and reply with the complete
   corrected JSON object only — no prose, no markdown fences, no explanation.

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
 peak_hold?, min_hold?, value_scale?, value_offset?, multiplier?,
 scale?:{type, breakpoints?}, on_when?:{op, value?, invert?},
 enabled_condition?},
 renderer:{id, source?, api?},
 style?:{palette, face, bezel, ticks, track, labels, needle, readout, title,
         zones, markers, telltales, indicator, branding, dial, effects, stale,
         range, lamp, label, pictogram},
 motion?:{preset, model, tau_ms, stiffness, damping_ratio, rise_scale,
         fall_scale, max_slew, deadband, jitter, fade_ms, spike, blink,
         refresh_hz, startup_sweep, elements},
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
  "digits": 0,                               // 0..6; decimal places in the value readout
  "peak_hold": false,                        // optional runtime max peak telltale
  "min_hold": false,                         // optional runtime min telltale
  "value_scale": 1,                          // optional finite gain, default 1
  "value_offset": 0,                         // optional finite offset, default 0
  "multiplier": 1,                           // optional display-only, finite non-zero, default 1
  "scale": {                                 // optional mapping descriptor, default linear
    "type": "linear",                        // linear | log | custom
    "breakpoints": [                         // custom only: strictly ascending values, pcts 0..1
      { "value": 0, "pct": 0 },
      { "value": 100, "pct": 1 }
    ]
  },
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
- `range` is the display range, not the sensor limits. Thresholds, zones and
  motion stay in channel units (post `value_scale`/`value_offset`).
- `value_scale` (default `1`) and `value_offset` (default `0`) are finite
  transforms applied to the decoded primary channel value in the order
  `raw * value_scale + value_offset`, **before** motion, thresholds/zones and
  readout; they stack on the ECU definition's own scaling. Thresholds and
  `range` are expressed in transformed units. `value_scale` may be `0` (a
  finite constant transform); `value_offset` is finite. They apply **only** to
  the gauge's primary channel value: named `data.inputs` channels keep their
  own range/units and are never transformed, and input-driven markers use the
  untransformed input value.
- `scale` is the **mapping descriptor** from channel value to arc percentage
  (linear, log or custom breakpoints) — it is not a value gain. It maps ticks,
  labels, zone bands, needle/indicator, telltales and markers through one
  shared value-to-pct helper. `log` requires a positive domain; `custom`
  requires strictly monotonically increasing breakpoint `value`s and `pct`s
  spanning `0..1`.
- `multiplier` is **display-only** (default `1`, finite non-zero): it scales
  every displayed number (readout and tick labels) while thresholds, zones and
  motion stay in channel units. Author multiplier text such as `x1000` through
  `title.text` or `data.units`; there is no format-pattern parser.
- `data.units` is a display suffix only; unit conversion stays owned by the
  ECU definition. There is no separate units style model.
- `peak_hold` and `min_hold` enable runtime peak/min telltales. The host tracks
  max/min per gauge instance and exposes both to renderers; they are volatile
  (no history persistence or decay) and reset through the dashboard **Reset
  telltales** action (also resets live hosts through the host bridge).
- The **five threshold states**, lowest to highest, are `low_crit`, `low_warn`,
  `normal`, `warn`, `crit`. The four writable boundaries in `data` are
  `low_crit`, `low_warn`, `warn`, `crit`; `normal` is the band between
  `low_warn` and `warn`. Any threshold may be omitted, but every present value
  must be finite (not NaN/Infinity) and the present set must strictly ascend.
- Named `inputs` are secondary channels a painter reads through
  `ctx.inputs.<name>.{raw,value,range}`. A missing input is `undefined`; a
  painter must hide the element that needs it rather than drawing zero. Give
  each input a valid `range` with `min < max`: the host resolves and smooths it
  like a primary channel, preview sweeps it with its own input plan (a missing
  or invalid range becomes a constant), and each named input is its own bind
  (primary channel plus `fallbacks`) for unresolved-channel warnings. The
  gauge's `value_scale`/`value_offset` never transform named inputs.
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

An unknown renderer `id` **without** `source` is a validation error (not
silently accepted). An unknown `id` with `source` is a custom painter. Style
family defaults for an unknown id fall back to the `circular` family; the
host's last-resort draw fallback (when a built-in renderer fails to run) is
`digital-readout`.

### Curated built-in renderers

- Circular dials: `analog-dial`, `tach`, `arc-sweep`, `round`, `fuel-meter`
- Bars: `h-bar`, `v-bar`, `segmented-bar`
- Readout: `digital-readout`
- Time series: `trend`, `histogram`
- Indicator: `led`
- Standalone text: `label`
- Threshold artwork: `pictogram`

The five circular ids are presets over one shared circular model: all five
(`analog-dial`, `tach`, `fuel-meter`, `arc-sweep`, `round`) honour
`style.dial` (including `start_deg` and `sweep_deg`, plus `counter_clockwise`,
`shape`, `face_deg`, `center_x`/`center_y` and `margin`), the shared scale/
ticks/track/labels/zones/markers/telltales/needle/indicator model, `style.face`
and `style.bezel`/`effects` (arc meters include the bezel pass). Renderers draw
with the family defaults unless `style` or `motion` overrides them; prefer one
of the curated ids unless the request intentionally needs a custom painter.

## Style and behavior field catalogue (`style`, `data`, `motion` — all optional)

Colors are CSS strings (for example `#38bdf8`, `rgba(0,0,0,0.4)`). Every style
field is optional; unset fields inherit the renderer family's defaults and
omitted keys preserve today's render. The format is strict: **unknown fields
are errors** at every nesting level (unknown/misspelled keys are refused, not
ignored); enums accept only the listed values, listed numeric bounds are
validated, and asset ids must exist in the same gauge's `assets`.

The tables below are clustered by concern and cover the five curated circular
renderers (`analog-dial`, `tach`, `fuel-meter`, `arc-sweep`, `round`). Circular-
only fields live in the shared style schema; bars, readout, trend, histogram,
`led`, `label` and `pictogram` draw only the fields documented for their
renderer. Inapplicable on non-circular families: `dial`, per-element radii,
`track`, `markers`, `telltales`, `indicator`, needle/hub tokens and
`face.inset_rings` (they are accepted by the shared schema but have no effect
on bars/readout/led/label/pictogram; use their own renderer fields). Secondary
elements (true recessed multi-channel sub-dials) and lighting/lens effects are
parked: not modelled by fields; use separate gauge placements or a custom
`ltgauge-draw/1` painter.

Font sizes are fractions of the face radius (or the short edge for bars,
readouts and labels). `FontRef` is
`{ family: string, weight: 100..900, italic: boolean, tracking: ems }`.
Angles are degrees clockwise from 12 o'clock (`start_deg` 225 is lower-left;
`sweep_deg` 270 is a three-quarter turn).

### Palette (`style.palette`)

| Field | Type / values | Default | Notes |
|---|---|---|---|
| `palette.face` | CSS colour | family default | Gauge face / panel background |
| `palette.face_accent` | CSS colour | family default | Gradient / inset accent |
| `palette.needle` | CSS colour | family default | Needle, arc fill, primary value ink |
| `palette.hub` | CSS colour | family default | Hub cap / centre |
| `palette.trim` | CSS colour | family default | Default tick and structural trim; fallback for `bezel` |
| `palette.label` | CSS colour | family default | Static text and default tick-label colour; fallback for `stale` |
| `palette.value` | CSS colour | family default | Live value text |
| `palette.warn` | CSS colour | family default | Warn state/zone |
| `palette.crit` | CSS colour | family default | Crit state/zone; default `range.over_colour` |
| `palette.low_warn` | CSS colour | family default | Low-warn (cold) state/zone |
| `palette.low_crit` | CSS colour | family default | Low-crit state/zone; default `range.under_colour` |
| `palette.plate` | CSS colour | family default | Readout plate backdrop |
| `palette.glow` | CSS colour | family default | Needle/glow halo |
| `palette.bezel` | CSS colour | falls back to `palette.trim` when unset | Dedicated bezel colour |
| `palette.bezel_accent` | CSS colour | falls back to `palette.hub` when unset | Bezel gradient accent |
| `palette.normal` | CSS colour | falls back to `palette.needle` when unset | Opt-in `zones.normal` band colour |

Five-state palette states are `low_crit`, `low_warn`, `normal` (primary
`needle`/`value` colour), `warn`, `crit`; `low_warn`/`low_crit` are the
cold-state colours.

### Geometry and rings (`style.dial`, per-element radii)

| Field | Type / values | Default | Notes |
|---|---|---|---|
| `dial.shape` | `round` / `square` / `partial` | renderer preset | Circular silhouette; square face uses `face.radius`; custom silhouettes use `face.image` or a custom painter (no path list) |
| `dial.start_deg` | 0..360 deg | renderer preset | Clockwise from 12 o'clock; honoured by all five circular renderers |
| `dial.sweep_deg` | 30..360 deg | renderer preset | `start_deg` + `sweep_deg` must be <= 720; honoured by all five circular renderers |
| `dial.counter_clockwise` | boolean | `false` | Reverse sweep direction; ticks, labels, zones, markers, telltales and indicators follow |
| `dial.face_deg` | 30..360 deg | preset face extent | Sector extent for `partial` faces |
| `dial.center_x` | -0.5..0.5 | `0` | Pivot offset, fraction of the short edge; moves the whole dial (pivot, rings, ticks, labels, zones, markers, title/plate) together |
| `dial.center_y` | -0.5..0.5 | `0` | Same, vertical |
| `dial.margin` | 0..0.5 | current margin | Radius margin, fraction of the short edge |
| `ticks.radius` | fraction of faceRadius | `0.94` x faceRadius | Outer tick ring radius |
| `labels.radius` | fraction of faceRadius | derived from tick inner radius | Independent label ring radius |
| `title.radius` | fraction of faceRadius | current formula | Title ring radius |
| `readout.radius` | fraction of faceRadius | current formula | Readout ring/position radius |
| `track.radius` | fraction of faceRadius | current formula | Track ring radius |
| `zones.inset` | fraction of faceRadius | family default | Zone band inset from face edge |
| `bezel.width` | fraction of faceRadius | family default | Bezel ring width |

Per-element radius tokens are nullable: unset falls back to today's formula;
there is no central ring table or ring array. `face.inset_rings` is the only
visual ring list and is static artwork (see below), not a secondary dial.

### Surround, face, bezel, effects and overlays

| Field | Type / values | Default | Notes |
|---|---|---|---|
| `face.material` | `flat` / `gradient` / `brushed` / `carbon` / `matte` / `image` | family default | Procedural face presets; `image` needs `face.image` to draw art |
| `face.radius` | 0..0.5 | family default | Corner rounding; applies only to square/rect faces. Circular round/partial faces ignore it; a square circular dial (`dial.shape: "square"`) uses it |
| `face.inset` | fraction of short edge | family default | Implemented face inset from the component box |
| `face.image` | asset id | unset | Embedded face artwork; asset must exist in this gauge; drawn behind the dial |
| `face.image_fit` | `contain` / `cover` / `fill` | `contain` | Fit of `face.image` |
| `face.image_align` | `center` / `top` / `bottom` / `left` / `right` / `top_left` / `top_right` / `bottom_left` / `bottom_right` | `center` | Alignment of `face.image` |
| `face.inset_rings` | list of `{ inset, width, colour?, opacity? }` | empty | Visual-only static concentric rings (no recessed sub-dials); `inset`/`width` fractions of faceRadius, `opacity` 0..1 |
| `bezel.style` | `flat` / `metallic` / `double` / `none` | family default | `double` draws distinctly; `none` disables the bezel |
| `bezel.width` | fraction of faceRadius | family default | Bezel ring width |
| `bezel.highlight` | boolean | family default | Highlight ring on full and partial faces |
| `bezel.profile` | `flat` / `chamfered` / `beveled` / `stepped` / `rounded` | renderer default | Bezel depth profile |
| `bezel.finish` | `flat` / `metallic` / `brushed` / `gloss` | derives from `bezel.style` | Surface finish |
| `bezel.inner_ring` | `{ width, colour?, inset? }` | unset | Configurable inner trim ring drawn on full and partial faces; `width` fraction of faceRadius |
| `effects.outer_shadow` | 0..1 | family default | Outer drop shadow (0 = off) |
| `effects.reflection` | boolean | family default | Face reflection overlay |
| `effects.vignette` | boolean | family default | Face vignette darkening |
| `effects.text_shadow` | boolean | family default | Text shadow |
| `effects.text_outline` | boolean | family default | Text outline |
| `effects.inner_shadow` | 0..1 | `0` | Face-recess inner shadow strength |
| `stale.opacity` | 0.15..1 | `0.4` | Stale-state dim opacity |
| `stale.show_label` | boolean | `true` | Show the stale label |
| `stale.label` | string | `"STALE"` | Stale label text |
| `stale.colour` | CSS colour | `palette.label` | Stale label ink |
| `range.readout` | `raw` / `clamp` | `raw` | Off-range readout: show raw value or clamp to range |
| `range.indicator` | `none` / `marker` / `label` | `none` | Off-range indication at the pegged arc end |
| `range.over_colour` | CSS colour | `palette.crit` | Over-range indicator colour |
| `range.under_colour` | CSS colour | `palette.low_crit` | Under-range indicator colour |

`outer_shadow`, `reflection`, `vignette`, `text_shadow`, `text_outline`,
`face.inset`, `face.image_fit`, `face.image_align`, `face.inset_rings`,
`bezel.profile`, `bezel.finish`, `bezel.inner_ring`, `palette.bezel` and
`palette.bezel_accent` are all drawn; `inner_shadow` adds face-recess depth.
Bezel pass applies to arc meters as well as needle dials.

### Scale, ticks and track (`data.scale`, `data.value_scale`/`value_offset`, `data.multiplier`, `style.ticks`, `style.track`)

| Field | Type / values | Default | Notes |
|---|---|---|---|
| `data.scale.type` | `linear` / `log` / `custom` | `linear` | Mapping descriptor (value -> pct), NOT value gain; `log` requires a positive domain |
| `data.scale.breakpoints` | list of `{ value, pct }` | unset | `custom` only: strictly increasing `value`, `pct` spanning `0..1` |
| `data.value_scale` | finite number | `1` | Value transform gain: applied as `raw * value_scale + value_offset` before motion, thresholds, zones and readout; stacks on definition scaling |
| `data.value_offset` | finite number | `0` | Value transform offset, same order |
| `data.multiplier` | finite non-zero number | `1` | Display-only multiplier for readout and tick labels; thresholds/zones/motion stay in channel units |
| `ticks.major` | integer count | family default | Major tick count fallback when no value step is set |
| `ticks.minor_per_major` | integer count | family default | Minor count fallback between majors |
| `ticks.major_step` | finite > 0 | unset | Major value interval in channel units; overrides `ticks.major` |
| `ticks.mid_step` | finite > 0 | unset | Mid tick value interval; overrides `mid_per_major` |
| `ticks.minor_step` | finite > 0 | unset | Minor tick value interval |
| `ticks.mid_per_major` | integer count | unset | Mid tick count fallback between majors |
| `ticks.length` | fraction of faceRadius | family default | Major tick length |
| `ticks.width` | fraction of faceRadius | family default | Major tick width |
| `ticks.mid_length` | fraction of faceRadius | unset | Mid tick length |
| `ticks.mid_width` | fraction of faceRadius | unset | Mid tick width |
| `ticks.mid_colour` | CSS colour | unset | Mid tick colour |
| `ticks.minor_length` | fraction of faceRadius | unset | Minor tick length |
| `ticks.minor_width` | fraction of faceRadius | unset | Minor tick width |
| `ticks.minor_colour` | CSS colour | unset | Minor tick colour |
| `ticks.colour` | CSS colour | `palette.trim` | Major tick colour |
| `ticks.shape` | `line` / `round` / `dot` / `triangle` / `wedge` | `line` | Tick glyph shape |
| `ticks.radius` | fraction of faceRadius | `0.94` x faceRadius | Outer tick radius |
| `ticks.placement` | `inside` / `outside` | family default | Implemented placement |
| `ticks.skip_small` | boolean | family default | Cull interior labels on small faces |
| `ticks.zone_colours` | boolean | `false` | Opt-in: colour each tick by the state palette of the band it marks |
| `track.visible` | boolean | unset | Unset preserves the current arc-meter track (round) and dial no-track; `true` draws a track ring on needle dials |
| `track.width` | fraction of faceRadius | current track width | Track ring width |
| `track.colour` | CSS colour | current dark track colour | Track colour |
| `track.opacity` | 0..1 | `1` | Track opacity |
| `track.radius` | fraction of faceRadius | current formula | Track ring radius |
| `track.caps` | `butt` / `round` | current renderer default | Track line caps |

Ticks, labels, zone bands, needle/indicator, telltales and markers all use the
same `data.scale` value-to-pct helper; thresholds and motion remain in channel
units (post `value_scale`/`value_offset`). The track is drawn behind
ticks/zones on all five circular renderers and replaces the hardcoded arc-meter
track when set.

### Labels, numbers, title, units and branding

| Field | Type / values | Default | Notes |
|---|---|---|---|
| `labels.font` | `FontRef` | family default | Tick/label font |
| `labels.size` | fraction of faceRadius | family default | Label size |
| `labels.rotation` | degrees | `0` | Extra angle offset; drawn on circular labels |
| `labels.every` | integer >= 1 | `1` | Label every Nth major tick |
| `labels.radius` | fraction of faceRadius | derived | Label ring radius |
| `labels.colour` | CSS colour | `palette.label` | Tick label ink |
| `labels.orientation` | `upright` / `tangential` / `radial` | `upright` | Label rotation mode |
| `labels.digits` | 0..6 | step-derived | Overrides tick-label decimals |
| `labels.zone_colours` | boolean | `false` | Opt-in: colour each label by its value band state colour |
| `data.digits` | 0..6 | `0` | Readout decimal places |
| `data.multiplier` | finite non-zero | `1` | Display-only multiplier applied to readout and tick labels |
| `title.font` | `FontRef` | family default | Title font |
| `title.size` | fraction of faceRadius | family default | Title size |
| `title.transform` | `upper` / `as_is` | family default | Title casing |
| `title.position` | `auto` / `top` / `bottom` | `auto` | Title placement override |
| `title.radius` | fraction of faceRadius | current formula | Title ring radius |
| `title.text` | string | gauge `name` | Optional title override; a non-empty value replaces the displayed title; absent/empty/blank input clears the override and falls back to the gauge `name` (blank is never a validation error) |
| `branding.image` | asset id | unset | Embedded logo/mark asset; must exist in this gauge's `assets.images`; drawn in the static layer |
| `branding.x` | 0..1 | `0` | Normalized top-left x |
| `branding.y` | 0..1 | `0` | Normalized top-left y |
| `branding.width` | fraction of component short edge | unset | Branding image width |
| `branding.opacity` | 0..1 | `1` | Branding opacity |
| `readout.font` | `FontRef` | family default | Readout font |
| `readout.size` | fraction of faceRadius / short edge | family default | Readout size |
| `readout.tabular` | boolean | family default | Tabular figures — capability limitation: DrawSink text specs carry no `font-feature` / `font-variant-numeric` control, so built-in renderers draw with the resolved font as-is (the default mono readout font is already tabular) and never fake it; custom painters still see the resolved flag |
| `readout.plate` | boolean | family default | Backing plate |
| `readout.plate_radius` | 0..0.5 | family default | Plate corner rounding |
| `readout.unit_inline` | boolean | family default | Units inline after the value (honoured on circular dials too) |
| `readout.align` | `left` / `center` / `right` | family default | Readout alignment |
| `readout.radius` | fraction of faceRadius | current formula | Readout ring/position radius |

`data.units` remains the display suffix; unit conversion stays definition-owned.
`style.branding` overlays one embedded asset on the static layer; never
reproduce OEM logos or wordmarks, and check asset budgets. `title.text` only
overrides title text — the gauge `name` still identifies the gauge.

### Zones, markers and telltales

| Field | Type / values | Default | Notes |
|---|---|---|---|
| `zones.width` | fraction of faceRadius | family default | Zone band width |
| `zones.inset` | fraction of faceRadius | family default | Zone band inset |
| `zones.opacity` | 0..1 | family default | Zone band opacity |
| `zones.rounded_caps` | boolean | family default | Round band ends |
| `zones.normal` | boolean | `false` | Opt-in normal band (uses `palette.normal`) |
| `zones.redline` | boolean | unset; `true` for `tach` | Redline band config; replaces the hardcoded tach redline |
| `zones.redline_width` | fraction of faceRadius | preset `0.06` | Redline band width |
| `markers` | list of marker specs | unset | `style.markers`: `[{ value?, input?, label?, colour?, shape?, radius?, width?, opacity? }]` |
| `markers[].value` | number | unset | Fixed marker value in channel units; exactly one of `value` or `input` is required |
| `markers[].input` | string | unset | Name of a key in `data.inputs` (validated to exist); smoothed live movable bug; not screen-draggable |
| `markers[].label` | string | unset | Optional marker label |
| `markers[].colour` | CSS colour | zone/trim colour | Marker colour |
| `markers[].shape` | `wedge` / `triangle` / `dot` / `line` | `wedge` | Marker glyph |
| `markers[].radius` | fraction of faceRadius | unset | Marker radius |
| `markers[].width` | number | unset | Marker width |
| `markers[].opacity` | 0..1 | unset | Marker opacity |
| `telltales` | `{ peak?, min? }` | peak preserves current wedge/dot look | Telltale spec: `{ shape?, colour?, size?, radius?, width?, opacity? }` |
| `telltales.peak` | telltale spec | current peak marker | Runtime max telltale (`data.peak_hold`) |
| `telltales.min` | telltale spec | mirrors peak defaults | Runtime min telltale (`data.min_hold`) |

All five state bands (`low_crit`, `low_warn`, `warn`, `crit`, plus opt-in
`normal`) render automatically when thresholds exist, using the state palette.
`ticks.zone_colours` and `labels.zone_colours` opt into colouring each
tick/label by the state palette of the value band it marks (normal keeps class
colour; warn/crit/low_warn/low_crit use their palette tokens). Markers with
`input` read a named secondary channel from `data.inputs`; an unknown input
name is a validation error. Telltales use host runtime tracking of
`peak_hold`/`min_hold` (volatile; Reset telltales resets them) and preserve the
current peak wedge/dot look when `telltales.peak` is unset.

### Needle, hub and indicators

| Field | Type / values | Default | Notes |
|---|---|---|---|
| `needle.shape` | `blade` / `tapered` / `sword` / `dot` / `image` | family default | Shapes are genuinely distinct |
| `needle.length` | fraction of faceRadius | family default | Needle length |
| `needle.width` | fraction of faceRadius | family default | Needle base width |
| `needle.taper` | 0..1 | family default | Tip thinning |
| `needle.hub_radius` | fraction of faceRadius | family default | Hub radius |
| `needle.glow` | 0..1 | family default | Needle glow; usable together with shadow |
| `needle.shadow` | boolean | family default | Needle shadow; not suppressed by glow |
| `needle.image` | asset id | unset | Artwork for `shape: "image"`, drawn through the asset pipeline with pivot/length scaling; asset must exist in this gauge; picking artwork in the editor sets `style.needle.shape` to `image` |
| `needle.tail` | `{ length, width?, taper? }` | none / `0` | Counterweight behind the pivot |
| `needle.hub_finish` | `flat` / `gradient` / `metallic` | `gradient` | Hub finish |
| `indicator.type` | `needle` / `arc_fill` / `orbit` / `segments` | renderer preset | Any type is overridable on any of the five circular ids |
| `indicator.arc_fill` | `{ width?, inset?, caps?, colour? }` | renderer preset | Arc-fill indicator config; `caps` is `butt` / `round` |
| `indicator.orbit` | `{ radius?, shape?, size?, colour? }` | renderer preset | Orbit marker; `shape` is `dot` / `triangle` / `line` |
| `indicator.segments` | `{ count?, gap?, start_deg?, symmetric?, width?, radius?, lit_colour?, unlit_colour? }` | renderer preset | Segmented/LED-style indicator ring; `gap` is a fraction of each segment's slot, 0..1 (not degrees) |

Indicator type chooses the moving element: `needle` (needle dial), `arc_fill`
(filled progress arc), `orbit` (marker orbiting the scale) or `segments`
(discrete lit/unlit segments). Unset keeps each renderer's preset; every
`arc_fill`/`orbit`/`segments` sub-object is a partial override with defaults.

The `lamp`, `label`, `pictogram` and the remaining `readout` fields are
documented with their renderers under Renderer-specific rules; the default
`style` defaults follow the family of `renderer.id`.

### Validation rules

- **Unknown fields are errors** at any level (strict schema, parse/validation
  refusal with the offending path); unknown enum values, unknown
  `renderer.id` without `source`, and `markers[].input` names absent from
  `data.inputs` are errors too. Never invent fields to approximate a look.
- Numeric bounds: `face.radius` 0..0.5; `face.inset` 0..0.45;
  `face.inset_rings` `inset` 0..1, `width` 0..0.5, `opacity` 0..1 (at most
  16 rings); `dial.start_deg` 0..<360; `dial.sweep_deg` 30..360;
  `start_deg + sweep_deg <= 720`; `dial.face_deg` 30..360;
  `dial.center_x`/`center_y` -0.5..0.5; `dial.margin` 0..0.5;
  `bezel.width` 0..0.5; `bezel.inner_ring` `width` 0..0.5, `inset` 0..1;
  `effects.outer_shadow`/`inner_shadow` 0..1; `stale.opacity` 0.15..1;
  `ticks.major` 0..120; `ticks.minor_per_major`/`mid_per_major` 0..24;
  `ticks.length`/`mid_length`/`minor_length` 0..1; `ticks.width`/`mid_width`/
  `minor_width` 0..0.5; `ticks.radius` 0..1.5; `major_step`/`mid_step`/
  `minor_step` finite > 0; `track.width` 0..0.5; `track.opacity` 0..1;
  `track.radius` 0..1.5; `zones.width`/`redline_width` 0..0.5; `zones.inset`
  0..1; `zones.opacity` 0..1; `labels.every` integer >= 1; `labels.rotation`
  -360..360; `labels.digits`/`data.digits` 0..6; `labels.size`/`title.size`/
  `readout.size` 0..2; `readout.plate_radius` 0..0.5; `labels.radius`/
  `title.radius`/`readout.radius` 0..1.5; `branding.x`/`y` 0..1;
  `branding.width` greater than 0 and at most 1; opacities 0..1;
  `markers[].radius` 0..1.5, `width` 0..0.5, `opacity` 0..1; telltale `size`
  0..1, `radius` 0..1.5, `width` 0..0.5, `opacity` 0..1; `needle.length`
  0.05..1.4; `needle.width` 0.002..0.3; `needle.taper` 0..1; `needle.glow`
  0..1; `needle.hub_radius` 0..0.3; `needle.tail.length` 0..1.4;
  `needle.tail.width` 0.002..0.3; `needle.tail.taper` 0..1;
  `indicator.arc_fill.width` 0..0.5; `indicator.arc_fill.inset` 0..1;
  `indicator.orbit.radius` 0..1.5; `indicator.orbit.size` 0..0.5;
  `indicator.segments.count` 1..360; `indicator.segments.gap` 0..1;
  `indicator.segments.start_deg` 0..360; `indicator.segments.width` 0..0.5;
  `indicator.segments.radius` 0..1.5; `multiplier` finite non-zero;
  `value_scale`/`value_offset` finite (`value_scale` may be 0); thresholds
  finite and strictly ascending; startup sweep duration 100..10000 ms;
  motion primitives `tau_ms`/`stiffness`/`damping_ratio`/`rise_scale`/
  `fall_scale`/`max_slew` finite > 0, `deadband` 0..<0.5, `refresh_hz`
  1..120; font `weight` 100..900.
- Blank/empty `title.text` (and `stale.label`) clears the override and falls
  back to the default; it is accepted, not an error.
- `data.scale.type: "log"` requires a positive range domain; `type: "custom"`
  requires strictly increasing breakpoint `value`s and `pct`s spanning `0..1`.
- Every asset id (`face.image`, `needle.image`, `branding.image`,
  `lamp.on_image`/`off_image`, `pictogram.images.*`) must exist in that gauge's
  `assets.images`; embedded images are base64, warn above 256 KiB, refuse above
  2 MiB, and inline SVG must be safe (no scripts/event handlers/entities/
  external references). Never reproduce OEM logos or wordmarks.
- `data.range` is required with finite `min < max`; `data.channel` may be empty
  only for `label`; `schema_version` is `2`; ids are unique safe slugs; names
  are non-blank and at most 64 characters; `renderer.source` <= 64 KiB with
  `api: "ltgauge-draw/1"` and sandbox-safe code.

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
  startup_sweep: { duration_ms: 100..10000, easing: "linear|ease_out|ease_in_out" },
  elements: { needle: MotionSpec, value: MotionSpec, bar: MotionSpec,
              zone: MotionSpec }
}
```

`elements` is one level deep — an element spec must not nest its own
`elements`. Motion primitives (`model`, damping parameters, `max_slew`,
`deadband`) are the same vocabulary the editor exposes; there is no duplicate
hysteresis field (five states + `jitter` + `fade_ms` remain the single
hysteresis mechanism), and per-element/spike/blink/per-state motion stays
document/AI-authored.

## Behavior fields and lifecycle

- **Value pipeline order.** Decoded primary value -> `raw * value_scale + value_offset`
  -> motion -> thresholds/zone/peak tracking -> readout. `range`, thresholds,
  zones, motion, telltales and markers all live in the transformed channel
  units. Named `data.inputs` channels keep their own range/units and are not
  transformed; input-driven markers use the untransformed input value.
  `data.scale` (linear/log/custom breakpoints) only maps a value to arc
  percentage for drawing; `data.multiplier` only scales displayed numbers
  (readout + tick labels) and never moves a threshold, zone or motion target.
- **Motion and draw rate.** The six feel presets and primitives above drive
  motion; `motion.refresh_hz` caps this gauge's draw rate under the global
  frame cap. `motion.startup_sweep { duration_ms?, easing? }` is enabled when
  the object is present with `duration_ms > 0` (or omitted duration): default
  `1200` ms, bounds `100..10000` ms, easing `linear` / `ease_out` (default) /
  `ease_in_out`. It runs a one-time min -> max -> live self-test sweep on first
  host mount/page activation (or range min when the channel is unbound),
  distinct from the test signal, never repeating and never implying live data.
- **Peak/min telltales.** `data.peak_hold` and `data.min_hold` are boolean
  telltale toggles; the host tracks max and min per gauge instance and exposes
  both to renderers. Values are volatile (no decay, no history persistence).
  The dashboard **Reset telltales** action (More sheet) resets runtime peak/min
  on all live hosts through the host bridge. Styling comes from
  `style.telltales.peak`/`.min`.
- **Stale/invalid data.** On link loss, disconnect or reconnecting, the phone
  runtime stops treating retained values as live (clears/ages values and drives
  a stale flag from link state/watchdog into the host). While stale: lamps stay
  fail-safe off, motion freezes, thresholds and peak/min tracking do not
  advance, and the gauge renders the default stale treatment — dim opacity
  `0.4` plus a `STALE` label — resuming on live data. Optional tokens are
  `style.stale { opacity?, show_label?, label?, colour? }` with defaults
  `0.4` / `true` / `"STALE"` / `palette.label`; `opacity` is validated
  `0.15..1`.
- **Over/under-range handling.** The default keeps the implicit peg: geometry
  clamps at the range ends while the readout shows the raw value. Optional
  `style.range { readout: "raw"|"clamp", indicator: "none"|"marker"|"label",
  over_colour?, under_colour? }` (defaults `raw` / `none` /
  `palette.crit` / `palette.low_crit`) lets the readout clamp and draws an
  off-range indicator at the pegged arc end, consistently in the dial and
  arc-meter renderers.
- **Units and conditions.** `data.units` is the display suffix only (conversion
  stays definition-owned); `data.enabled_condition` and `data.on_when` keep
  their existing semantics. There is no new data-source field: bind existing
  ECU channels/fallbacks/inputs.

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
  ctx.style                  resolved style tokens (every group below, camelCase)
  ctx.style.label            { text, font, size, align } — authored text of the label renderer
  ctx.style.pictogram        { images: { lowCrit, lowWarn, normal, warn, crit } } — per-state asset ids
  ctx.data                   { channel, fallbacks, range, warn, crit, low_warn, low_crit,
                               on_when, inputs, digits, units, peak_hold, min_hold,
                               scale, multiplier, value_scale, value_offset,
                               enabled_condition }
  ctx.name                   gauge name (title text)
  ctx.values                 { needle, value, bar, zone } — host-smoothed
  ctx.inputs                 { [name]: { raw, value, range } } — named secondary inputs
  ctx.peakValue              number | null — runtime max when data.peak_hold
  ctx.minValue               number | null — runtime min when data.min_hold
  ctx.stale                  boolean — host stale flag (link loss/watchdog)
  ctx.liveValue              number | null — raw primary value this frame
                             (after value_scale/value_offset, before motion)
  ctx.motion                 resolved motion: model, tauMs, stiffness, dampingRatio,
                             riseScale, fallScale, maxSlew, deadband, jitter, fadeMs,
                             spike, blink, refreshHz, startupSweep,
                             elements { needle, value, bar, zone }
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
    Named inputs are never transformed by `data.value_scale`/`value_offset`.
  - `ctx.style.readout.tabular` is exposed for custom painters, but DrawSink text
    has no font-feature / `font-variant-numeric` control, so built-in renderers
    cannot toggle tabular figures for an arbitrary font; draw the resolved font
    as-is and do not fake it.
  - No fetch/WebSocket/storage/timers/globalThis/Function/eval/Image/Blob/URL —
    they are rejected before the code is stored and stripped at runtime.
  - Keep to 2000 ops per frame and 250 ms per render.
  - While `ctx.stale` is true the host freezes motion and renders the stale
    treatment (lamps fail-safe off); read `ctx.style.stale` tokens instead of
    inventing new keys.
  - Custom silhouettes and recessed sub-dials: `ctx.style.face.insetRings` is
    static visual-only ring art; secondary elements (true multi-channel
    sub-dials) and lighting/lens effects are parked — use separate gauge
    placements or a dedicated `ltgauge-draw/1` painter, not invented fields.

Resolved `ctx.style` tokens (camelCase; file fields are snake_case):

  palette      face, faceAccent, needle, hub, trim, label, value, warn, crit,
               lowWarn, lowCrit, plate, glow, bezel, bezelAccent, normal
  dial         shape, faceDeg, counterClockwise, startDeg, sweepDeg, centerX,
               centerY, margin, marginAuthored
  face         material, radius, inset, insetAuthored, image, imageFit,
               imageAlign, insetRings [{ inset, width, colour, opacity }]
  bezel        style, width, highlight, profile, finish, configured, visible,
               innerRing { width, colour, inset } | null
  effects      outerShadow, outerShadowAuthored, reflection, vignette,
               textShadow, textOutline, innerShadow
  ticks        major, minorPerMajor, majorStep, midStep, minorStep,
               midPerMajor, length, width, midLength, midWidth, midColour,
               minorLength, minorWidth, minorColour, colour, shape, radius,
               placement, skipSmall, zoneColours
  track        visible, width, colour, opacity, radius, caps, configured
  labels       font, size, rotation, every, radius, colour, orientation,
               digits, zoneColours
  needle       shape, length, width, taper, hubRadius, glow, shadow,
               shadowAuthored, image, tail { length, width, taper }, hubFinish
  readout      font, size, tabular, plate, plateRadius, unitInline, align, radius
  title        font, size, transform, position, text, radius
  zones        width, inset, opacity, roundedCaps, normal, redline,
               redlineWidth, configured
  markers      [{ value, input, label, colour, shape, radius, width, opacity }]
  telltales    { peak, min } each { shape, colour, zoneColour, size, radius,
               width, opacity }
  indicator    type, arcFill { width, inset, caps, colour, zoneAware },
               orbit { radius, shape, size, colour },
               segments { count, gap, startDeg, symmetric, width, radius,
                          litColour, unlitColour }
  branding     image, x, y, width, opacity
  stale        opacity, showLabel, label, colour
  range        readout, indicator, overColour, underColour
  lamp         onImage, offImage, fit, glow, offDim, label, value, textOnly
  label        text, font, size, align
  pictogram    images { lowCrit, lowWarn, normal, warn, crit }

`title.radius` and `readout.radius` (with `ticks.radius`, `labels.radius`,
`track.radius`) are resolved concrete radius fractions in those groups;
`ctx.minValue`, `ctx.liveValue` and `ctx.stale` are host facts and
`ctx.motion` is the resolved motion object.

The custom-painter contract is strict: unknown resolved tokens are
`undefined`, so use `||` defaults; do not expect undocumented fields.
All resolved values are concrete (no fallbacks in renderers); `face.inset`
(0.02), circular `needle.shadow` (true) and `effects.outerShadow` (0.5
circular) keep their legacy family defaults for custom painters, while their
`*Authored` flags tell renderers whether the author explicitly set them.
Palette ownership in the editor: Face & bezel owns `face`, `face_accent`,
`bezel`, `bezel_accent`; Scale & ticks owns `trim`; Labels & text owns `label`,
`value`, `plate`; Zones & markers owns `normal`; Needle & indicator owns
`needle`, `hub`, `glow`. Each section's Reset clears only its owned tokens.
Geometry owns the per-ring radii `style.face.radius`, `style.labels.radius`,
`style.title.radius` and `style.readout.radius`; its Reset clears `style.dial`
and those radii, while Face & bezel, Labels & text and Needle & indicator
resets preserve them. Image-slot resets and replacements prune only an
unreferenced embedded asset; an asset still referenced elsewhere or shared by
another slot stays.

## Real-world photo → components method

Translate a photo or description of a real gauge into fields by observing in
this order, then mapping each observation to the closest documented field or
asset rather than inventing keys. Preserve gauge semantics: bind the real
channel/fallbacks/range/thresholds/units; looks follow function.

### Ordered observation checklist

1. **Overall form, silhouette and bezel/finish**: round, square or partial
   sector; bezel width, profile, finish and inner trim ring; depth/shadow cues.
2. **Face and artwork**: face colour/material, gradient direction, texture,
   printed artwork or inset rings; whether an embedded image is needed.
3. **Scale and ticks**: scale type (linear/log/custom), min/max, major/mid/
   minor tick intervals, tick shapes/lengths/widths/colours, track ring.
4. **Labels, title, units and branding**: label orientation/interval/colour/
   decimals, title text/position, units suffix, any logo/mark asset.
5. **Zones and markers**: low/high warning and critical bands, normal band,
   redline, fixed markers (shift/target/redline) or movable bugs.
6. **Needle, hub and indicator type**: needle vs arc fill vs orbit vs
   segments; needle shape/tail/glow/shadow, hub finish/radius, telltales.
7. **Geometry, pivot, ring radii and palette**: start/sweep/direction, face
   sector, pivot offsets, per-ring radii, sampled colours, stale/range look.

### Estimation heuristics

- **Angles**: measure from the pivot with 12 o'clock = 0 deg clockwise. Draw a
  ray from the pivot through the scale start and end; `start_deg` is the start
  ray's clock angle and `sweep_deg` the clockwise span to the end ray (if the
  photo sweeps counter-clockwise set `counter_clockwise: true`). For a partial
  silhouette set `dial.face_deg` to the visible sector; range is 30..360.
  Round to whole degrees and accept a small visual error instead of inventing a
  field.
- **Normalized radii**: divide each distance from the pivot by the face radius
  (`faceRadius`). Ticks, labels, title, readout, track, markers, zones and
  branding all take fractions of faceRadius or the component short edge, so
  estimates stay resolution-independent (e.g. tick ring at 0.94, labels 0.80,
  zone band inset 0.04, needle length 0.85, hub radius 0.10).
- **Pivot/centre and sizing**: `dial.center_x`/`center_y` = offset of the
  visible pivot from the box centre divided by the short edge (-0.5..0.5);
  `dial.margin` = gap from the box edge to the outer ring as a fraction of the
  short edge (0..0.5). Use `branding.x`/`.y` normalized top-left and
  `branding.width` as a fraction of the short edge.
- **Marker and threshold values**: read the position on the printed scale,
  then invert the scale to channel units. On linear scales interpolate between
  adjacent numerals; on log or custom scales place breakpoints where printed
  numerals sit and read values from them. Markers accept fixed `value` (channel
  units) or `input` naming a key already in `data.inputs`. Keep thresholds in
  transformed channel units (post `value_scale`/`value_offset`) and inside the
  range.
- **Colours**: sample flat, evenly lit pixels from face, bezel, trim/ticks,
  needle/indicator, label ink and zone bands; convert to CSS hex/rgba. Prefer
  palette tokens (and `palette.bezel`, `palette.bezel_accent`, `palette.normal`)
  over per-element colours when one paint job covers several elements. Approx-
  imate reflections/lighting rather than adding fields for them.
- **Honest approximations**: record uncertainty in your design reasoning and
  pick the nearest documented enum/number; never emit an unattested field. State
  assumptions in the gauge's choice (renderer, asset, scale) rather than
  faking precision; if a photo detail cannot be expressed (custom silhouette,
  multi-channel cluster, arbitrary print artwork), ship a `ltgauge-draw/1`
  painter or an embedded artwork asset instead of bending the schema.

### Observation -> field/renderer/assets mapping

| Observation | Map to |
|---|---|
| Round/square/partial body, pivot offset | `style.dial.shape`, `face_deg`, `center_x`/`center_y`, `margin` |
| Bezel depth/finish/trim ring | `style.bezel { style, width, profile, finish, inner_ring }`, `palette.bezel`/`bezel_accent` |
| Face paint/artwork/texture | `style.face { material, inset, image, image_fit, image_align, inset_rings }`, `palette.face`/`face_accent` |
| Scale range and non-linear spacing | `data.range`, `data.scale { type, breakpoints }` |
| Tick intervals/shapes/rings | `style.ticks { major_step, mid_step, minor_step, length*, width*, colour, shape, radius, placement }` |
| Scale track/arc | `style.track { visible, width, colour, opacity, radius, caps }` |
| Labels/title/units/logo | `style.labels`, `style.title { text, ... }`, `data.units`, `style.branding`, `assets.images` |
| Warning/critical/normal/redline bands | `data.low_warn/low_crit/warn/crit`, `style.zones { normal, redline, redline_width, ... }`, `palette` |
| Fixed mark or live secondary bug | `style.markers [{ value | input, ... }]` with matching `data.inputs` |
| Needle + hub + tail, or arc/orbit/segments | `style.needle`, `style.indicator { type, arc_fill, orbit, segments }` |
| Peak/min telltales | `data.peak_hold`/`data.min_hold`, `style.telltales { peak, min }` |
| Real lamp/art symbol/word tell-tale | separate `led` gauge (`style.lamp`, `assets.images`, `on_when`) — never bake a tell-tale into face art |
| Custom silhouette, cluster or non-uniform fan | `renderer.source` with `api: "ltgauge-draw/1"` and embedded assets |

Prefer a curated renderer (the five circular ids cover most dials) when the
fields can express the observation; use a custom painter when the silhouette,
multi-channel layout or artwork needs drawing the curated renderers cannot
express. Always bind real channels/fallbacks/thresholds and keep the reply
contract: JSON only.

### Photo breakdown 1 — Classic needle tach/dial

Observations: round dark face, brushed metallic bezel with a thin inner ring,
0-8000 rpm scale sweeping from lower-left (~225 deg) clockwise through 270 deg,
major numerals every 1000, minor ticks between, orange needle with a short
tail and dark hub, redline band from ~7000 to 8000, small "RPM" caption, slight
face vignette.

Chosen renderer and fields: `tach` (or `analog-dial` with `zones.redline:
true`); `data.channel: "rpm"`, fallbacks `["RPM", "engineRPM"]`, range `0-8000`,
`warn: 7000`, `crit: 7800`, `digits: 0`; `style.dial { start_deg: 225,
sweep_deg: 270, shape: "round" }`; `style.face { material: "gradient",
inset_rings: [{ inset: 0.04, width: 0.01, colour: "#cbd5e1", opacity: 0.5 }] }`;
`style.bezel { style: "metallic", profile: "beveled", finish: "brushed",
width: 0.08, inner_ring: { width: 0.015, colour: "#94a3b8" } }`; `ticks` with
`major_step: 1000`, `mid_step: 500`, `minor_step: 250`, `shape: "line"`,
`zone_colours: false`; `labels { every: 1, orientation: "upright" }`;
`palette.needle` orange, `palette.crit` red, `needle { shape: "tapered",
tail: { length: 0.14, width: 0.02 }, hub_finish: "gradient", glow: 0.3 }`;
`motion { preset: "racing" }`; `effects { vignette: true }`; `style.range`
defaults; optional small caption via `title.text`/`data.units: "rpm"`. No
custom painter needed.

### Photo breakdown 2 — Arc-fill/LED-style gauge

Observations: modern boost or coolant gauge, open arc (~135 deg to 405 deg)
with a bright filled progress arc and dim unlit track, segmented LED-style
ticks around the ring, white numerals with no needle, small blue normal band,
readout in the centre, flat black bezel, startup sweep.

Chosen renderer and fields: `arc-sweep` (or `round`); `data.channel: "map"`,
fallbacks `["MAP", "boost"]`, range `-30..30` psi (or kPa equivalent), `units`,
`warn`/`crit` thresholds from the real quantity, `value_scale`/`value_offset`
only if the definition publishes different units; `style.dial { start_deg:
135, sweep_deg: 270, face_deg: 300 }`; `style.indicator { type: "arc_fill",
arc_fill: { width: 0.12, caps: "round", colour: palette.needle } }`;
`style.track { visible: true, width: 0.12, colour: darken(face), caps:
"round" }`; `ticks { shape: "wedge", major_step: 5, minor_step: 1,
zone_colours: true }`; `style.zones { normal: true, width: 0.06 }` with
`palette.normal` blue; `readout { plate: true, unit_inline: true }`; flat
`bezel { style: "flat", profile: "flat", finish: "flat", width: 0.04 }`;
`motion { preset: "smooth", refresh_hz: 30, startup_sweep: { duration_ms: 1200,
easing: "ease_out" } }`. For a discrete LED ring switch the indicator to
`type: "segments"` with `segments { count, gap, start_deg, symmetric: false,
lit_colour, unlit_colour }`; for a needle-free marker instead use
`type: "orbit"`. No custom painter unless the filler is not an arc (e.g. a
pixel-fan bar field).

### Photo breakdown 3 — Photo-derived cluster/custom gauge

Observations: a photographed cluster housing with two recessed round dials, a
central rectangular LCD readout, three printed warning symbols and a custom
swept silhouette that no round/partial dial matches exactly; lighting glow and
lens reflections are visible.

Chosen renderer and fields: ship a `.gdash` cluster, not one overstuffed
gauge. Static housing, recessed rings, printed divider and the custom silhouette
become a full-page `ltgauge-draw/1` shell gauge (`drawStatic` only, `z: 0`,
`anchor: "fill"`, dummy `preview` channel), drawing the housing via `ctx.sink`
and `ctx.style.face.insetRings`/`palette` where useful; embed any printed face
art as a safe inline SVG/graphic under the asset budgets (never OEM logos or
traced artwork). Each real dial is its own curated `analog-dial`/`tach` gauge
with its own channel binding, `data.range`, thresholds, `style.dial`
start/sweep, `ticks`, `needle` and palette; the LCD is a `digital-readout`
(or a secondary custom gauge if the layout needs custom cells); the warning
symbols are stateful `led` gauges with `on_when` and embedded on/off assets or
`text_only` word lamps. Bind real channels/fallbacks on every gauge, group
shared thresholds with `groups`/`state_style`, and keep approximations (bezel
colour, pivot offsets, arc angles) in documented fields only. Lighting/lens
effects stay parked: approximate them with the shell painter's gradients/shadows
or `effects`/`bezel` tokens; do not add fields for them. Use a custom dynamic
painter only where the moving element itself is non-standard (e.g. a bespoke
segmented fan), otherwise keep the curated gauges for correct semantics and
tell-tales.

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
  app ignores its contents and clones the active ECU definition from
  Settings → Definitions. `{}` is fine.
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
          "anchor": "fill",              // optional layout anchor: top_left|top|top_right|left|center|right|bottom_left|bottom|bottom_right|fill
          "z": 1,                        // optional draw order, higher = on top
          "channel_override": "<name>",  // optional per-instance channel remap
          "style_overrides": { ... },    // optional instance-level StyleTokens partial
          "motion_overrides": { ... },   // optional instance-level MotionSpec partial (e.g. elements.zone.fade_ms)
          "group": "coolant",            // optional hint; must match a group listing this placement
          "state_style": {               // optional sparse per-state style/motion, keyed by the five states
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
  `anchor` is an optional layout hint (`top_left`, `top`, `top_right`, `left`,
  `center`, `right`, `bottom_left`, `bottom`, `bottom_right`, `fill`; absent =
  `top_left`). Current readers place by the `layout` rect and do not remap
  aspect yet, so a full-page shell uses `{ "x": 0, "y": 0, "w": 1, "h": 1 }`
  with `"anchor": "fill"`. Higher `z` draws on top (absent = 0): keep `z: 0`
  for the full-page shell and layer instruments, labels and lamps above it.
- Each instance's `gauge_ref` must resolve to a gauge in `gauges`; a dangling
  reference is refused. An instance is identified by its `(page_id, gauge_ref)`
  pair: the same gauge document may appear on more than one page, but only once
  on any single page.
- Groups: unique ids, one non-empty `channel`, ascending finite thresholds
  (creating the five states `low_crit`, `low_warn`, `normal`, `warn`, `crit`),
  finite non-negative `jitter` margins when present, and every member
  `{page_id, gauge_ref}` must name a placement that exists on that page. A
  placement belongs to at most one group; the group's `channel` should also be
  bound by its member gauges so it is polled. A member placement's
  `state_style` is a sparse map keyed by all five states (`low_crit`,
  `low_warn`, `normal`, `warn`, `crit`), each `{ "style": {...},
  "motion": {...}? }`, layered above the gauge and instance style. Instance-level
  motion lives in `motion_overrides` (not `state_style`): for example
  `motion_overrides.elements.zone.fade_ms` sets the member's palette cross-fade
  when the state changes. Use `state_style` for the per-state look and
  `motion_overrides` for instance-level motion such as the zone fade; do not
  put `motion_overrides` inside a `state_style` entry or expect `state_style`
  alone to set the fade.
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

- Names are matched **case-insensitively** against the active ECU definition the
  app clones (its `entries` + `catalogue`). The user chooses that definition in
  Settings → Definitions; your bundle's `channels` block is ignored.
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

## Complex dashboards and custom painters

Use this section when a gauge needs custom artwork beyond the curated renderers
or a dashboard is a full cluster rather than a few independent cards.

### Complex custom-painter checklist

- **Split static and dynamic work.** `drawStatic(ctx)` draws the face, housing,
  printed scale, ticks, numerals and title; it is cached and reruns only on a
  resize or style invalidation. `drawDynamic(ctx)` draws fills, bars, playheads,
  needles and changing text every frame. Static code must not read live values.
- **Derive geometry from the viewport.** Compute from `ctx.width`/`ctx.height`
  (or normalized fractions of the placement rect) so the drawing keeps its
  shape when the instance is resized. If the design is measured in a reference
  frame, wrap it in `save()` / `scale(W / REF_W, H / REF_H)` / `restore()`.
  Never hard-code device pixels.
- **Cache derived geometry and data.** Build constant tables and section edges
  once at script top level; memoize arrays that depend on a threshold (`crit`,
  range) in a top-level cache keyed by that value, and rebuild only when the
  key changes. Avoid allocating arrays or fonts inside a draw loop.
- **Respect the budget.** At most 2000 sink ops per frame, 250 ms per render and
  64 KiB of source. Batch many bars into one `beginPath()` with disjoint
  `rect`/`moveTo`/`lineTo` subpaths and one `fill()`/`stroke()`; use separate
  stroke calls only when line width or colour differs. Keep `save()`/`setShadow()`
  out of per-bar loops and check both static and dynamic op counts.
- **Read the resolved palette in camelCase.** Inside a painter `ctx.style.palette`
  has `faceAccent`, `lowWarn`, `lowCrit`, `needle`, `hub`, `value`, `label`,
  `warn`, `crit`, `plate`, `glow`; use `||` fallbacks so an unset token still
  draws. File-format style fields stay snake_case.
- **Named inputs and input plans.** Declare secondary channels under
  `data.inputs.<name>` (`channel`, `fallbacks`, `range`) and read
  `ctx.inputs.<name>.{raw,value,range}`. An unbound input is `undefined`: hide
  the element that needs it instead of drawing zero. Give each input a valid
  `range` (`min < max`) so preview sweeps it on its own input plan; each input
  is also its own bind for warning checks. Use `.value` for the host-smoothed
  input or `.raw` for an immediate mark; never smooth twice.
- **Motion is declared, not hand-integrated.** Let `motion` on the gauge do the
  work: EMA (`{ "model": "ema", "tau_ms": 220 }`) or a spring
  (`{ "preset": "racing", "model": "spring", "stiffness": 300,
  "damping_ratio": 0.9 }`). `motion.elements` overrides per element
  (`needle`, `value`, `bar`, `zone`). Use `ctx.timeMs` only for flashing or
  pulsing, never for smoothing.
- **Text and assets.** There is no `measureText`: pass `maxWidth` plus
  `fit: "shrink" | "truncate"` to `fillText`/`strokeText`. Draw embedded art only
  through `drawImageAsset(id, ...)` / `drawImageAssetRect(...)` with ids declared
  in `assets.images`. Never paint a warning tell-tale inside a painter or shell:
  make it an `led` gauge so the host can turn it on and off.

### Cluster assembly pattern

- **Shell first, then layers.** Put the housing/background in a full-page
  custom-painter gauge at `layout: { "x": 0, "y": 0, "w": 1, "h": 1 }`,
  `anchor: "fill"`, `z: 0`, bound to a dummy channel (`preview`, range `0..1`)
  with `motion.model: "instant"`. It should be static only (`drawStatic`, no
  `drawDynamic`). The page `background.color`/`image` sits behind every gauge;
  layer instruments at `z: 1`, secondary gauges/readouts/labels at `z: 2` and
  lamps at `z: 3`. Higher `z` is on top.
- **Lamps are stateful gauges.** Each tell-tale is its own `led` gauge with a
  real channel binding and explicit `data.on_when`. For artwork, embed both
  states as base64 inline SVGs in that gauge's `assets.images` and set
  `style.lamp.on_image` and `off_image` to their ids (bare pictograms on a
  transparent background; no lens disc unless the lamp really is a lens, and no
  OEM logos or traced art). For printed word tell-tales use
  `style.lamp.text_only: true` with the word as the gauge `name` (for example
  `BRAKE`) and `label`/`value` flags; `text_only` ignores artwork. Add
  `motion.blink` only for blinking lamps (turn arrows, hazards).
- **Labels and units.** Use `label` gauges (`data.channel: ""`, range `0..1`,
  `style.label { text, font, size, align }`) for printed captions and unit
  legends; use `digital-readout` for changing numbers. A label never joins a
  group.
- **Groups and placement overrides.** A dash-level group owns the shared
  channel binding, thresholds and jitter for its `members` (`page_id` +
  `gauge_ref`); the member placement repeats the hint in `group`. Per-state
  appearance goes in the placement's `state_style` (sparse entries keyed by
  `low_crit`, `low_warn`, `normal`, `warn`, `crit`, each `style` and optional
  `motion`), while instance-level motion such as the state cross-fade goes in
  `motion_overrides` (`{ "elements": { "zone": { "fade_ms": 180 } } }`). The
  group's channel should also be bound by a member gauge so it is polled.
- **Assets and budgets.** Page background art lives in `dash.assets.images` and
  is referenced by `page.background.image`; gauge art lives in each gauge's own
  `assets.images`. Both follow the same 256 KiB warning / 2 MiB refusal and safe
  inline-SVG rules. Keep cluster bundles lean by referencing shared gauges and
  avoiding per-lamp bitmap art when a compact inline SVG will do.

## Worked example: RPM + MAP tach graph (Z31-style)

A complete gauge document with two channels: the primary `map` channel
(30-177 kPa) lights an 8-section bar field, and the named input `rpm`
(0-8000 rpm, fallbacks `RPM`/`engineRPM`) moves a playhead snapped to the
46-bar grid. The painter follows `ltgauge-draw/1`: `drawStatic` caches the
printed 1-8 numerals; `drawDynamic` builds the flat rail plus seven curved
bands, snaps the MAP lit top to the nearest section edge, draws the 7-8k red
zone and printed guide, and lights the tick the playhead sits on. Section edges
are computed once and bar geometry comes from `ctx.width`/`ctx.height`; the
gauge's `motion` supplies the 220 ms EMA smoothing.

```json
{
  "schema_version": 2,
  "id": "01J8TACH000000000000000000",
  "name": "RPM + MAP Bar Tach",
  "data": {
    "channel": "map",
    "fallbacks": [
      "MAP",
      "boost",
      "manifoldPressure"
    ],
    "units": "kPa",
    "range": {
      "min": 30,
      "max": 177
    },
    "inputs": {
      "rpm": {
        "channel": "rpm",
        "fallbacks": [
          "RPM",
          "engineRPM"
        ],
        "range": {
          "min": 0,
          "max": 8000
        }
      }
    }
  },
  "renderer": {
    "id": "rpm-map-tach",
    "source": "/* Z31-style RPM + MAP bar tach, condensed for teaching.\n * MAP (primary, 30-177 kPa) lights 8 sections; RPM (named input, 0-8000)\n * moves a playhead snapped to the 46-bar grid. */\nfunction ltClamp(v, a, b) { return v < a ? a : v > b ? b : v; }\nfunction ltPalette(ctx) {\n  var p = (ctx.style && ctx.style.palette) || {};\n  return {\n    bar: p.needle || '#7dcf9a',\n    edge: p.hub || '#3b9a5e',\n    core: p.value || '#f2fff9',\n    label: p.label || '#d8dedc',\n    warn: p.warn || '#e8752e',\n    red: p.crit || '#e8552a',\n    glow: p.glow || '#3bf0a8'\n  };\n}\nfunction ltFont(px, weight) {\n  return (weight || 600) + ' ' + Math.round(px) + 'px Bahnschrift SemiCondensed, \"Segoe UI\", sans-serif';\n}\nfunction ltShadow(color, blur) { return { color: color, blur: blur, offsetX: 0, offsetY: 0 }; }\n\nvar BARS = 46, SPAN = BARS - 1, BAR_W = 0.46;\nvar BANDS = 8, BAND_POW = 1.35, RAIL = 0.08, TICK = 0.03, GUIDE_GAP = 0.012;\nvar TICKS = [3, 9, 15, 21, 27, 33, 39, 45];\nvar RED_START = 6.5 / 7.5; /* 7000 rpm = bar t 0.8667 */\n/* Bar cap fractions across the 0.5..8k axis, sampled from a guide curve. */\nvar CAP = [\n  [0, 0.248], [0.1, 0.264], [0.25, 0.345], [0.4, 0.51], [0.55, 0.732],\n  [0.7, 0.915], [0.79, 0.958], [0.9, 0.905], [1, 0.796]\n];\n\nfunction ltCap(t) {\n  if (t <= CAP[0][0]) return CAP[0][1];\n  for (var i = 1; i < CAP.length; i += 1) {\n    if (t <= CAP[i][0]) {\n      var a = CAP[i - 1], b = CAP[i];\n      var u = (t - a[0]) / (b[0] - a[0]);\n      return a[1] + (b[1] - a[1]) * u;\n    }\n  }\n  return CAP[CAP.length - 1][1];\n}\n/* Section edges above the flat rail: E[k] = 1 - (1 - k/8)^1.35,\n * rescaled onto the space between the rail top and the cap. Cached once. */\nfunction ltBuildEdges() {\n  var e = [0];\n  for (var k = 1; k <= BANDS; k += 1) {\n    e.push(k >= BANDS ? 1 : 1 - Math.pow(1 - k / BANDS, BAND_POW));\n  }\n  var out = [0];\n  for (var j = 1; j < BANDS; j += 1) {\n    out.push((e[j + 1] - e[1]) / (1 - e[1]));\n  }\n  return out;\n}\nvar EDGES = ltBuildEdges();\n\nfunction ltGeom(W, H) {\n  return { x0: W * 0.02, fieldW: W * 0.96, baseline: H * 0.774, fieldH: H * 0.734 };\n}\nfunction ltBarT(i) { return i / SPAN; }\nfunction ltBarX(g, i) { return g.x0 + ltBarT(i) * g.fieldW; }\nfunction ltBarW(g) { return (g.fieldW / SPAN) * BAR_W; }\nfunction ltLitSections(fill) {\n  var best = 1, bestD = fill;\n  for (var j = 1; j < BANDS; j += 1) {\n    var d = Math.abs(EDGES[j] - fill);\n    if (d < bestD) { bestD = d; best = j + 1; }\n  }\n  return best;\n}\nfunction ltBarHeight(g, i, fill) {\n  var lit = ltLitSections(fill);\n  var railH = g.fieldH * RAIL;\n  if (lit < 2) return railH;\n  var capH = ltCap(ltBarT(i)) * g.fieldH;\n  return railH + Math.max(0, capH - railH) * EDGES[lit - 1];\n}\nfunction ltIsTick(i) {\n  for (var k = 0; k < TICKS.length; k += 1) {\n    if (TICKS[k] === i) return true;\n  }\n  return false;\n}\n/* Add all rects for one colour zone into the current path (one fill). */\nfunction ltBandRects(s, g, fill, red, grow) {\n  var lit = ltLitSections(fill);\n  var railH = g.fieldH * RAIL;\n  var bw = ltBarW(g);\n  var railGap = Math.min(Math.max(1, g.fieldH * 0.012), railH * 0.3);\n  var railInset = lit > 1 ? railGap * 0.5 : 0;\n  for (var i = 0; i < BARS; i += 1) {\n    if ((ltBarT(i) >= RED_START) !== red) continue;\n    var x = ltBarX(g, i) - bw * 0.5;\n    var railHt = railH - railInset;\n    if (railHt > 0.3) {\n      s.rect(x - grow, g.baseline - railH + railInset - grow, bw + grow * 2, railHt + grow * 2);\n    }\n    var above = ltCap(ltBarT(i)) * g.fieldH - railH;\n    if (lit < 2 || above <= 0.5) continue;\n    for (var j = 1; j < lit; j += 1) {\n      var yTop = railH + above * EDGES[j];\n      var yBot = railH + above * EDGES[j - 1];\n      var gap = Math.min(Math.max(1, g.fieldH * 0.012), (yTop - yBot) * 0.3);\n      var padTop = j < lit - 1 ? gap * 0.5 : 0;\n      var bandH = yTop - yBot - padTop - gap * 0.5;\n      if (bandH <= 0.35) continue;\n      var by = g.baseline - yTop + padTop;\n      if (grow) s.rect(x - grow, by - grow, bw + grow * 2, bandH + grow * 2);\n      else s.rect(x, by, bw, bandH);\n    }\n  }\n}\n\nfunction drawStatic(ctx) {\n  var s = ctx.sink, W = ctx.width, H = ctx.height;\n  var P = ltPalette(ctx), g = ltGeom(W, H);\n  var labels = ['1', '2', '3', '4', '5', '6', '7', '8'];\n  for (var i = 0; i < labels.length; i += 1) {\n    var red = i >= 6;\n    s.fillText({\n      text: labels[i],\n      x: ltBarX(g, TICKS[i]),\n      y: H * 0.905,\n      font: ltFont(H * 0.115, 600),\n      color: red ? P.warn : P.label,\n      align: i === labels.length - 1 ? 'right' : 'center',\n      baseline: 'middle',\n      shadow: ltShadow(red ? P.warn : P.glow, 2)\n    });\n  }\n}\n\nfunction drawDynamic(ctx) {\n  var s = ctx.sink, W = ctx.width, H = ctx.height;\n  var P = ltPalette(ctx), g = ltGeom(W, H);\n  var map = ctx.values.value;\n  var hasMap = typeof map === 'number' && Number.isFinite(map);\n  var fill = hasMap ? ltClamp((map - 30) / 147, 0, 1) : 0;\n  var input = ctx.inputs && ctx.inputs.rpm;\n  var rpm = input ? input.raw : undefined;\n  var rpmIdx = typeof rpm === 'number' && Number.isFinite(rpm)\n    ? ltClamp(Math.round(ltClamp((rpm - 500) / 7500, 0, 1) * SPAN), 0, BARS - 1)\n    : null;\n\n  if (hasMap) {\n    s.save();\n    s.setShadow(ltShadow(P.glow, Math.max(4, W * 0.006)));\n    s.setFillStyle(P.edge);\n    s.beginPath(); ltBandRects(s, g, fill, false, 1); s.fill();\n    s.restore();\n    s.save();\n    s.setFillStyle(P.bar);\n    s.beginPath(); ltBandRects(s, g, fill, false, 0); s.fill();\n    s.restore();\n    s.save();\n    s.setShadow(ltShadow(P.red, Math.max(4, W * 0.006)));\n    s.setFillStyle(P.red);\n    s.beginPath(); ltBandRects(s, g, fill, true, 0); s.fill();\n    s.restore();\n  }\n\n  var bw = ltBarW(g), tickH = H * TICK;\n  for (var k = 0; k < TICKS.length; k += 1) {\n    var ti = TICKS[k], redTick = ltBarT(ti) >= RED_START;\n    s.save();\n    s.setShadow(ltShadow(redTick ? P.red : P.glow, Math.max(2, H * 0.006)));\n    s.setFillStyle(redTick ? P.red : P.bar);\n    s.beginPath();\n    s.rect(ltBarX(g, ti) - bw * 0.5, g.baseline, bw, tickH);\n    s.fill();\n    s.restore();\n  }\n\n  s.save();\n  s.setShadow(ltShadow(P.red, Math.max(3, W * 0.004)));\n  s.beginPath();\n  for (var n = 0; n <= 32; n += 1) {\n    var t = n / 32;\n    var gx = g.x0 + t * g.fieldW;\n    var gy = g.baseline - Math.min(1, ltCap(t) + GUIDE_GAP) * g.fieldH;\n    if (n === 0) s.moveTo(gx, gy); else s.lineTo(gx, gy);\n  }\n  s.setStrokeStyle(P.red);\n  s.setLineWidth(Math.max(1.4, H * 0.012));\n  s.setLineJoin('round');\n  s.stroke();\n  s.restore();\n\n  if (!hasMap || rpmIdx === null) return;\n  var x = ltBarX(g, rpmIdx);\n  var ph = ltBarHeight(g, rpmIdx, fill);\n  var yTop = g.baseline - ph;\n  if (ltIsTick(rpmIdx)) ph += tickH;\n  var halo = ltBarT(rpmIdx) >= RED_START ? P.red : P.glow;\n  s.save();\n  s.setShadow(ltShadow(halo, Math.max(10, W * 0.02)));\n  s.setFillStyle(halo);\n  s.beginPath();\n  s.rect(x - bw * 1.05, yTop, bw * 2.1, ph);\n  s.fill();\n  s.restore();\n  s.save();\n  s.setShadow(ltShadow(halo, Math.max(5, W * 0.012)));\n  s.setFillStyle(P.core);\n  s.beginPath();\n  s.rect(x - bw * 0.5, yTop, bw, ph);\n  s.fill();\n  s.restore();\n}\n",
    "api": "ltgauge-draw/1"
  },
  "style": {
    "palette": {
      "face": "#111614",
      "face_accent": "#2a3230",
      "needle": "#7dcf9a",
      "hub": "#3b9a5e",
      "trim": "#c9d6d0",
      "label": "#d8dedc",
      "value": "#f2fff9",
      "warn": "#e8752e",
      "crit": "#e8552a",
      "plate": "#080d0b",
      "glow": "#3bf0a8"
    }
  },
  "motion": {
    "model": "ema",
    "tau_ms": 220
  }
}
```

## Worked example: Segmented radial tach (S2000-style)

A complete gauge document for a shallow radial segmented tachometer with no
needle. `rpm` (fallback `RPM`, 0-9000) uses `crit: 8100` to start the red
zone; the painter places 84 bars (orange, then wider red bars past 8100) on a
uniform 0.86 degree pitch while the printed scale angles step non-linearly from
6.3 to 9.2 degrees per 1000 rpm. `drawStatic` draws the white arc, inner ticks
and upright numerals; `drawDynamic` memoizes the bar list per critical
threshold and draws the whole fan in exactly four stroke calls (ghost orange,
ghost red, lit orange, lit red) using disjoint subpaths. Motion is the racing
spring (stiffness 300, damping ratio 0.9).

```json
{
  "schema_version": 2,
  "id": "01J8FAN0000000000000000000",
  "name": "Segmented Radial Tachometer",
  "data": {
    "channel": "rpm",
    "fallbacks": [
      "RPM"
    ],
    "units": "rpm",
    "range": {
      "min": 0,
      "max": 9000
    },
    "crit": 8100,
    "digits": 0
  },
  "renderer": {
    "id": "segmented-radial-tach",
    "source": "/* S2000-style segmented radial tach: a shallow fan of radial bars, no needle.\n * Printed scale angles are non-linear (6.3 to 9.2 deg per 1000 rpm); the bars\n * sit on a uniform 0.86 deg pitch and draw in four stroke calls per frame. */\nvar DEG = Math.PI / 180;\nvar SCALE_ANG = [214.4, 220.7, 227.4, 234.5, 242.1, 250.1, 258.5, 267.3, 276.6, 285.4];\nvar BAND_0 = 214.4, BAND_1 = 289.2, BLOCK_0 = 289.0, BLOCK_1 = 290.2;\nvar BAR_PITCH = 0.86, BAR_W = 0.70, RED_PITCH = 1.05, RED_W = 0.82;\nvar barCache = null, barCacheKey = -1;\n\nfunction ltTheme(ctx) {\n  var p = (ctx.style && ctx.style.palette) || {};\n  return {\n    orange: p.needle || '#f26722',\n    red: p.crit || '#c81f1a',\n    ink: p.label || '#f6f4ef',\n    ghost: 'rgba(242,103,34,0.03)',\n    ghostRed: 'rgba(200,31,26,0.03)'\n  };\n}\nfunction ltFont(px, weight) {\n  return (weight || 700) + ' ' + Math.round(px) + 'px Bahnschrift SemiCondensed, Bahnschrift, \"Arial Narrow\", \"Segoe UI\", sans-serif';\n}\n/* Shallow arc frame: fractions of the gauge slot, so it scales with the rect. */\nfunction ltFrame(W, H) {\n  return { cx: W * 0.7162, cy: H * 2.0547, rx: W * 0.8175, ry: H * 2.0238 };\n}\nfunction ltScaleDeg(rpm) {\n  var u = rpm / 1000;\n  if (!(u > 0)) return SCALE_ANG[0];\n  if (u >= 9) return SCALE_ANG[9];\n  var i = Math.floor(u);\n  return SCALE_ANG[i] + (u - i) * (SCALE_ANG[i + 1] - SCALE_ANG[i]);\n}\nfunction ltAngle(rpm) { return (ltScaleDeg(rpm) - 360) * DEG; }\n/* The bar list changes only when crit changes, so memoize it by crit. */\nfunction ltBars(critRpm) {\n  if (barCache && barCacheKey === critRpm) return barCache;\n  var out = [];\n  var aRed = ltScaleDeg(critRpm);\n  var a = BAND_0;\n  while (a + BAR_PITCH <= aRed - 0.2) {\n    out.push({ a0: a, a: a + BAR_PITCH * 0.5, red: false });\n    a += BAR_PITCH;\n  }\n  a = aRed;\n  while (a < BAND_1 - 0.4) {\n    out.push({ a0: a, a: a + RED_PITCH * 0.5, red: true });\n    a += RED_PITCH;\n  }\n  barCache = out;\n  barCacheKey = critRpm;\n  return out;\n}\n/* One path with one radial subpath per bar (2 ops per bar). */\nfunction ltBarPath(s, f, bars, upto, red) {\n  s.beginPath();\n  for (var i = 0; i < bars.length; i += 1) {\n    var b = bars[i];\n    if (b.red !== red) continue;\n    if (b.a0 > upto) break;\n    var ca = Math.cos(b.a * DEG), sa = Math.sin(b.a * DEG);\n    s.moveTo(f.cx + ca * f.rx * 0.9192, f.cy + sa * f.ry * 0.9192);\n    s.lineTo(f.cx + ca * f.rx * 0.997, f.cy + sa * f.ry * 0.997);\n  }\n}\nfunction ltWedge(s, f, a0, a1, r0, r1) {\n  var c0 = Math.cos(a0 * DEG), s0 = Math.sin(a0 * DEG);\n  var c1 = Math.cos(a1 * DEG), s1 = Math.sin(a1 * DEG);\n  s.beginPath();\n  s.moveTo(f.cx + c0 * f.rx * r1, f.cy + s0 * f.ry * r1);\n  s.lineTo(f.cx + c1 * f.rx * r1, f.cy + s1 * f.ry * r1);\n  s.lineTo(f.cx + c1 * f.rx * r0, f.cy + s1 * f.ry * r0);\n  s.lineTo(f.cx + c0 * f.rx * r0, f.cy + s0 * f.ry * r0);\n  s.closePath();\n  s.fill();\n}\nfunction drawStatic(ctx) {\n  var s = ctx.sink, W = ctx.width, H = ctx.height;\n  var t = ltTheme(ctx), f = ltFrame(W, H);\n  /* White arc the ticks hang from. */\n  s.beginPath();\n  s.ellipse(f.cx, f.cy, f.rx * 0.912, f.ry * 0.912, 0, (BAND_0 - 0.6) * DEG, (BAND_1 + 0.2) * DEG);\n  s.setStrokeStyle(t.ink);\n  s.setLineWidth(Math.max(2, H * 0.0101));\n  s.setLineCap('butt');\n  s.stroke();\n  /* Ticks: three stroke calls for the three length classes, inner side only. */\n  var LEN = [0.032, 0.026, 0.021];\n  for (var group = 0; group < 3; group += 1) {\n    s.beginPath();\n    for (var i = 0; i <= 36; i += 1) {\n      var cls = i % 4 === 0 ? 0 : i % 2 === 0 ? 1 : 2;\n      if (cls !== group) continue;\n      var a = ltAngle((i / 4) * 1000);\n      var ca = Math.cos(a), sa = Math.sin(a);\n      var r1 = 0.912 - LEN[group];\n      var r2 = group === 0 ? 0.930 : 0.912;\n      s.moveTo(f.cx + ca * f.rx * r1, f.cy + sa * f.ry * r1);\n      s.lineTo(f.cx + ca * f.rx * r2, f.cy + sa * f.ry * r2);\n    }\n    s.setStrokeStyle(t.ink);\n    s.setLineWidth(Math.max(1.5, H * (group === 0 ? 0.0115 : 0.0098)));\n    s.setLineCap('round');\n    s.stroke();\n  }\n  /* Red end block and numerals at the non-linear printed angles. */\n  s.setFillStyle(t.red);\n  ltWedge(s, f, BLOCK_0, BLOCK_1, 0.900, 0.995);\n  ltWedge(s, f, BLOCK_1 + 0.45, BLOCK_1 + 1.05, 0.960, 0.995);\n  var font = ltFont(H * 0.154, 700);\n  for (var n = 1; n <= 9; n += 1) {\n    var ang = ltAngle(n * 1000);\n    s.fillText({\n      text: String(n),\n      x: f.cx + Math.cos(ang) * f.rx * 0.820,\n      y: f.cy + Math.sin(ang) * f.ry * 0.820,\n      font: font,\n      color: t.ink,\n      align: 'center',\n      baseline: 'middle',\n      maxWidth: H * 0.175,\n      fit: 'shrink'\n    });\n  }\n  s.fillText({\n    text: '0', x: W * 0.2565, y: H * 0.9494, font: ltFont(H * 0.091, 700),\n    color: t.ink, align: 'center', baseline: 'middle', maxWidth: H * 0.13, fit: 'shrink'\n  });\n  s.fillText({\n    text: 'x1000r/min', x: W * 0.2869, y: H * 0.9797, font: ltFont(H * 0.081, 600),\n    color: t.ink, align: 'left', baseline: 'middle', maxWidth: W * 0.1675, fit: 'shrink'\n  });\n}\nfunction drawDynamic(ctx) {\n  var s = ctx.sink, W = ctx.width, H = ctx.height;\n  var t = ltTheme(ctx), f = ltFrame(W, H);\n  var range = ctx.data.range;\n  var crit = typeof ctx.data.crit === 'number' ? ctx.data.crit : range.max * 0.9;\n  var bars = ltBars(crit);\n  var v = Math.min(ctx.values.needle, range.max);\n  var upto = v <= range.min ? -1e9 : v >= range.max * 0.999 ? 1e9 : ltScaleDeg(v);\n  var wOrange = BAR_W * DEG * f.rx * 0.958;\n  var wRed = RED_W * DEG * f.rx * 0.958;\n  /* Four stroke calls: ghost orange, ghost red, lit orange, lit red. */\n  s.setLineCap('butt');\n  ltBarPath(s, f, bars, 1e9, false);\n  s.setStrokeStyle(t.ghost); s.setLineWidth(wOrange); s.stroke();\n  ltBarPath(s, f, bars, 1e9, true);\n  s.setStrokeStyle(t.ghostRed); s.setLineWidth(wRed); s.stroke();\n  ltBarPath(s, f, bars, upto, false);\n  s.setStrokeStyle(t.orange); s.setLineWidth(wOrange); s.stroke();\n  ltBarPath(s, f, bars, upto, true);\n  s.setStrokeStyle(t.red); s.setLineWidth(wRed); s.stroke();\n}\n",
    "api": "ltgauge-draw/1"
  },
  "style": {
    "palette": {
      "face": "#0b0b0c",
      "face_accent": "#17171a",
      "needle": "#f26722",
      "hub": "#2a2a2c",
      "trim": "#c8c6c0",
      "label": "#f4f2ee",
      "value": "#f3f7fa",
      "warn": "#c96a2e",
      "crit": "#c81f1a",
      "plate": "#09090a",
      "glow": "#ff6a30"
    }
  },
  "motion": {
    "preset": "racing",
    "model": "spring",
    "stiffness": 300,
    "damping_ratio": 0.9
  }
}
```

## Worked example: Cluster shell with lamps and z-order

A complete `.gdash` v2 bundle showing the cluster pattern: a static full-page
shell painter at `z: 0` with `anchor: "fill"`, a curated tach above it at
`z: 1` wired to an `rpm` group whose placement carries both `state_style` (the
five-state palette) and `motion_overrides` (`elements.zone.fade_ms`), a speed
readout and unit label at `z: 2`, and two `led` tell-tales at `z: 3` — an oil
pressure lamp with embedded on/off inline SVG assets in its `assets.images`,
and a printed `BRAKE` word lamp using `text_only`. All channels use fallbacks,
and the `channels` block is an ignored placeholder.

```json
{
  "kind": "gdash",
  "format_version": 2,
  "min_reader": 2,
  "dashboard_id": "cluster-shell-demo",
  "exported_at": "2026-12-15T00:00:00Z",
  "exporter": {
    "app": "LLM authoring",
    "version": "1"
  },
  "viewport": {
    "aspect": 2.1667,
    "safe_insets": {
      "top": 0,
      "right": 0,
      "bottom": 0,
      "left": 0
    }
  },
  "orientation": "landscape",
  "dash": {
    "schema_version": 2,
    "name": "Cluster Shell Demo",
    "pages": [
      {
        "id": "main",
        "name": "Binnacle",
        "background": {
          "color": "#050505"
        },
        "items": [
          {
            "gauge_ref": "01J8FRAME00000000000000000",
            "layout": {
              "x": 0,
              "y": 0,
              "w": 1,
              "h": 1
            },
            "anchor": "fill",
            "z": 0
          },
          {
            "gauge_ref": "01J8REV0000000000000000000",
            "layout": {
              "x": 0.06,
              "y": 0.17,
              "w": 0.46,
              "h": 0.62
            },
            "z": 1,
            "group": "rpm",
            "state_style": {
              "low_crit": {
                "style": {
                  "palette": {
                    "low_crit": "#8b5cf6"
                  }
                }
              },
              "low_warn": {
                "style": {
                  "palette": {
                    "low_warn": "#38bdf8"
                  }
                }
              },
              "normal": {
                "style": {
                  "palette": {
                    "needle": "#f26722"
                  }
                }
              },
              "warn": {
                "style": {
                  "palette": {
                    "warn": "#f59e0b"
                  }
                }
              },
              "crit": {
                "style": {
                  "palette": {
                    "crit": "#ef4444",
                    "glow": "#ef4444"
                  }
                }
              }
            },
            "motion_overrides": {
              "elements": {
                "zone": {
                  "fade_ms": 180
                }
              }
            }
          },
          {
            "gauge_ref": "01J8SPEED00000000000000000",
            "layout": {
              "x": 0.58,
              "y": 0.29,
              "w": 0.32,
              "h": 0.14
            },
            "z": 2
          },
          {
            "gauge_ref": "01J8TEXT000000000000000000",
            "layout": {
              "x": 0.58,
              "y": 0.44,
              "w": 0.18,
              "h": 0.05
            },
            "z": 2
          },
          {
            "gauge_ref": "01J8WARN000000000000000000",
            "layout": {
              "x": 0.58,
              "y": 0.62,
              "w": 0.07,
              "h": 0.12
            },
            "z": 3
          },
          {
            "gauge_ref": "01J8BRAKE00000000000000000",
            "layout": {
              "x": 0.67,
              "y": 0.64,
              "w": 0.14,
              "h": 0.07
            },
            "z": 3
          }
        ]
      }
    ],
    "groups": [
      {
        "id": "rpm",
        "channel": "rpm",
        "fallbacks": [
          "RPM",
          "engineRPM"
        ],
        "range": {
          "min": 0,
          "max": 9000
        },
        "low_crit": 500,
        "low_warn": 1000,
        "warn": 7500,
        "crit": 8100,
        "jitter": {
          "warn": 40,
          "crit": 30
        },
        "members": [
          {
            "page_id": "main",
            "gauge_ref": "01J8REV0000000000000000000"
          }
        ]
      }
    ]
  },
  "gauges": [
    {
      "schema_version": 2,
      "id": "01J8FRAME00000000000000000",
      "name": "Cluster Shell",
      "data": {
        "channel": "preview",
        "range": {
          "min": 0,
          "max": 1
        }
      },
      "renderer": {
        "id": "cluster-shell",
        "source": "/* Full-page cluster shell: static housing, smoked face and printed divider\n * behind every gauge and lamp on the page. No live values, no lamps here. */\nfunction ltShellPalette(ctx) {\n  var p = (ctx.style && ctx.style.palette) || {};\n  return {\n    body: p.face || '#171a1d',\n    face: p.plate || '#0b0e13',\n    trim: p.trim || '#94a3b8',\n    glow: p.glow || '#3bf0a8'\n  };\n}\nfunction drawStatic(ctx) {\n  var s = ctx.sink, W = ctx.width, H = ctx.height;\n  var P = ltShellPalette(ctx);\n  s.save();\n  /* Design in a 1520x900 reference frame, scaled to the placement rect. */\n  s.scale(W / 1520, H / 900);\n  s.save();\n  s.setFillStyle(s.createRadialGradient(760, 450, 40, 760, 450, 880, [\n    { offset: 0, color: P.glow },\n    { offset: 0.35, color: P.glow },\n    { offset: 1, color: 'rgba(0,0,0,0)' }\n  ]));\n  s.setGlobalAlpha(0.10);\n  s.fillRect(0, 0, 1520, 900);\n  s.restore();\n  s.save();\n  s.setShadow({ color: 'rgba(0,0,0,0.9)', blur: 30, offsetX: 0, offsetY: 12 });\n  s.beginPath();\n  s.roundRect(45, 48, 1430, 816, 18);\n  s.setFillStyle('#050607');\n  s.fill();\n  s.restore();\n  s.beginPath();\n  s.roundRect(45, 48, 1430, 816, 18);\n  s.setFillStyle(s.createLinearGradient(0, 48, 0, 864, [\n    { offset: 0, color: P.body },\n    { offset: 0.6, color: '#0b0e13' },\n    { offset: 1, color: '#050607' }\n  ]));\n  s.fill();\n  s.beginPath();\n  s.roundRect(63, 88, 1394, 760, 8);\n  s.setFillStyle(P.face);\n  s.fill();\n  s.beginPath();\n  s.roundRect(63, 88, 1394, 760, 8);\n  s.setStrokeStyle('rgba(190,210,202,0.20)');\n  s.setLineWidth(1.2);\n  s.stroke();\n  s.beginPath();\n  s.moveTo(63, 660);\n  s.lineTo(1457, 660);\n  s.setStrokeStyle(P.trim);\n  s.setGlobalAlpha(0.22);\n  s.setLineWidth(1.4);\n  s.stroke();\n  s.restore();\n}\n",
        "api": "ltgauge-draw/1"
      },
      "style": {
        "palette": {
          "face": "#171a1d",
          "plate": "#0b0e13",
          "trim": "#94a3b8",
          "glow": "#3bf0a8"
        }
      },
      "motion": {
        "model": "instant"
      }
    },
    {
      "schema_version": 2,
      "id": "01J8REV0000000000000000000",
      "name": "Engine Speed",
      "data": {
        "channel": "rpm",
        "fallbacks": [
          "RPM",
          "engineRPM"
        ],
        "units": "rpm",
        "range": {
          "min": 0,
          "max": 9000
        },
        "warn": 7500,
        "crit": 8100,
        "digits": 0
      },
      "renderer": {
        "id": "tach"
      },
      "style": {
        "palette": {
          "face": "#0b0e13",
          "needle": "#f26722",
          "label": "#f4f2ee",
          "value": "#f3f7fa",
          "warn": "#f59e0b",
          "crit": "#ef4444",
          "glow": "#ff6a30"
        }
      },
      "motion": {
        "preset": "racing"
      }
    },
    {
      "schema_version": 2,
      "id": "01J8SPEED00000000000000000",
      "name": "Road Speed",
      "data": {
        "channel": "vss1",
        "fallbacks": [
          "speed",
          "VEHICLESPEED"
        ],
        "units": "km/h",
        "range": {
          "min": 0,
          "max": 300
        },
        "digits": 0
      },
      "renderer": {
        "id": "digital-readout"
      },
      "style": {
        "palette": {
          "face": "#0b0e13",
          "value": "#e2e8f0"
        }
      },
      "motion": {
        "preset": "responsive"
      }
    },
    {
      "schema_version": 2,
      "id": "01J8TEXT000000000000000000",
      "name": "Speed Units",
      "data": {
        "channel": "",
        "range": {
          "min": 0,
          "max": 1
        }
      },
      "renderer": {
        "id": "label"
      },
      "style": {
        "palette": {
          "label": "#94a3b8"
        },
        "label": {
          "text": "km/h",
          "size": 0.55,
          "align": "left"
        }
      }
    },
    {
      "schema_version": 2,
      "id": "01J8WARN000000000000000000",
      "name": "OIL PRESSURE LOW",
      "data": {
        "channel": "oilPressure",
        "fallbacks": [
          "oilPress",
          "sensor01"
        ],
        "units": "psi",
        "range": {
          "min": 0,
          "max": 120
        },
        "on_when": {
          "op": "lt",
          "value": 20
        },
        "digits": 0
      },
      "renderer": {
        "id": "led"
      },
      "style": {
        "palette": {
          "face": "#050505",
          "crit": "#ef4444",
          "glow": "#ef4444",
          "label": "#ef4444"
        },
        "lamp": {
          "on_image": "oil-on",
          "off_image": "oil-off",
          "fit": "contain",
          "glow": 0.6,
          "off_dim": 0.25,
          "label": false,
          "value": false
        }
      },
      "motion": {
        "preset": "instant"
      },
      "assets": {
        "images": [
          {
            "id": "oil-on",
            "kind": "svg",
            "data": "PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCA2NCA2NCI+PGcgZmlsbD0ibm9uZSIgc3Ryb2tlPSIjZWY0NDQ0IiBzdHJva2Utd2lkdGg9IjUiIHN0cm9rZS1saW5lY2FwPSJyb3VuZCIgc3Ryb2tlLWxpbmVqb2luPSJyb3VuZCI+PHBhdGggZD0iTTE0IDMwaDI0bDEwLTd2MThsLTEwLTdIMTR6Ii8+PHBhdGggZD0iTTE0IDMwdjEwIi8+PHBhdGggZD0iTTIyIDQ2bDQgNiA0LTYiLz48Y2lyY2xlIGN4PSIyNiIgY3k9IjUwIiByPSIyIiBmaWxsPSIjZWY0NDQ0IiBzdHJva2U9Im5vbmUiLz48L2c+PC9zdmc+"
          },
          {
            "id": "oil-off",
            "kind": "svg",
            "data": "PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCA2NCA2NCI+PGcgZmlsbD0ibm9uZSIgc3Ryb2tlPSIjNWI2NDcwIiBzdHJva2Utd2lkdGg9IjQiIHN0cm9rZS1saW5lY2FwPSJyb3VuZCIgc3Ryb2tlLWxpbmVqb2luPSJyb3VuZCI+PHBhdGggZD0iTTE0IDMwaDI0bDEwLTd2MThsLTEwLTdIMTR6Ii8+PHBhdGggZD0iTTE0IDMwdjEwIi8+PHBhdGggZD0iTTIyIDQ2bDQgNiA0LTYiLz48L2c+PC9zdmc+"
          }
        ]
      }
    },
    {
      "schema_version": 2,
      "id": "01J8BRAKE00000000000000000",
      "name": "BRAKE",
      "data": {
        "channel": "brakeSwitch",
        "fallbacks": [
          "brake"
        ],
        "range": {
          "min": 0,
          "max": 1
        },
        "on_when": {
          "op": "truthy"
        }
      },
      "renderer": {
        "id": "led"
      },
      "style": {
        "palette": {
          "label": "#ef4444",
          "crit": "#ef4444",
          "glow": "#ef4444"
        },
        "lamp": {
          "text_only": true,
          "label": true,
          "value": false
        }
      },
      "motion": {
        "preset": "instant"
      }
    }
  ],
  "channels": {}
}
```

reply with the complete JSON object for the task — the .ltgauge gauge document or the .gdash dashboard bundle — and nothing else.
