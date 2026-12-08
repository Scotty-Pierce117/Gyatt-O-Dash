# `.gydash` v1 — the bundle format

**Status:** decided ([map #4](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/4)).
**Producer:** LibreTune, via the exporter in [#12](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/12).
**Consumer:** the Android app ([#6](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/6)).
**Fixture:** [`fixtures/format-fixture.gydash`](fixtures/format-fixture.gydash), built by [`fixtures/build-fixture.mjs`](fixtures/build-fixture.mjs).

A `.gydash` file is the **entire** interface between the desktop editor and the phone
viewer. The desktop writes it; the phone reads it; nothing else is shared — no INI, no
tune, no database, no network.

## Invariants

1. **One file, plain UTF-8 JSON.** No compression, no zip, no sidecar. A 56-gauge
   cluster is ~350 KB; the format fixture is 8 KB.
2. **`kind: "gydash"`**, `format_version: 1`, `min_reader: 1`. The number is the
   *format's* own, independent of the v2 dashboard model's `schema_version`.
3. **Unknown fields are ignored on read**, except that `min_reader` is honoured: a
   bundle that needs a newer reader is refused with a message naming the exporter.
4. **Tune constants are frozen at export.** The phone has no tune, so anything an
   expression reads from `[Constants]` is baked to a literal when the bundle is written.
5. **The manifest is a closure, not a dump.** It carries the channels the dashboard can
   reach — primary channels, fallbacks, named inputs, and their expressions' inputs,
   transitively — not the INI's ~1,100 channels.
6. **Layout stays normalized.** The bundle never pins pixels; `viewport` is a hint.

## Shape

```json
{
  "kind": "gydash",
  "format_version": 1,
  "min_reader": 1,
  "dashboard_id": "libre-z31",
  "exported_at": "2026-12-07T00:00:00Z",
  "exporter": { "app": "LibreTune", "version": "0.9.0" },
  "source": { "ini_file": "ms3pro.ini", "ini_signature": "MS3 Format 0569.00P" },
  "viewport": { "aspect": 2.1667, "safe_insets": { "top": 0, "right": 0, "bottom": 0, "left": 0 } },
  "orientation": "landscape",
  "dash": { "...": "DashFile, verbatim" },
  "gauges": [{ "...": "GaugeFile, verbatim" }],
  "channels": {
    "envelope": "msEnvelope_1.0",
    "byte_order": "big",
    "block_size": 512,
    "has_status_byte": true,
    "crc": "crc32-ieee",
    "entries": [{ "...": "see below" }]
  }
}
```

| Field | Meaning |
|---|---|
| `dashboard_id` | **Stable identity**, required. The dashboard's name in LibreTune's library, slugged — `DashFile` carries no id of its own, and the library filename is what the desktop already treats as identity. Re-exporting the same dashboard keeps the value, which is what makes "re-import replaces in place" work. |
| `exported_at` | ISO-8601 UTC. Advisory: used for "newer bundle?" prompts and logs, never for correctness. |
| `exporter` | `{app, version}` of whatever wrote the file. Shown in import errors and the app's about screen. |
| `source.ini_file` | Basename only, for humans. Never a path. |
| `source.ini_signature` | The definition signature the channels were extracted from. Compared at connect time. |
| `viewport.aspect` | Width ÷ height, e.g. `2.1667` for 19.5:9 landscape — the Galaxy S26 Ultra reference device (`docs/spec/devices.md`). The designer's phone frame. **A hint only: the app lays out against its real window.** |
| `viewport.safe_insets` | Fractions of width/height to keep clear (notch, rounded corners). All `0` when unknown. **A preview hint only** — the app applies the real `WindowInsets` at runtime. |
| `orientation` | `"landscape" \| "portrait" \| "sensor"`. A hint the user can override per dashboard. |

## `dash` and `gauges`

Verbatim v2 `DashFile` and `GaugeFile` documents, exactly as LibreTune stores them, with
assets embedded (images and subset fonts travel base64 inside each gauge). The phone
does **not** implement the model's strict parser: it reads the fields it knows and
ignores the rest, so a bundle from a newer desktop still renders.

Two model facts the phone does rely on:

- `LayoutRect` is normalized `0..1` within its page, and `anchor` decides how an instance
  reacts to an aspect change.
- A gauge instance references a gauge by ULID (`gauge_ref`); every reference must
  resolve inside the same bundle. A dangling reference is a **fatal** import error.

## `channels` — the decode contract

| Field | Meaning |
|---|---|
| `envelope` | Framing. `"msEnvelope_1.0"` is the only value in v1. |
| `byte_order` | `"big" \| "little"`. Applies to the envelope's size field, the CRC and every multi-byte channel unless the entry overrides it. |
| `block_size` | Bytes in the realtime block, from the INI's `ochBlockSize` (MS3 1.5.2: 512; the rusEFI fixture: 2268). |
| `has_status_byte` | When true the first payload byte is a status byte, not channel data; channel offsets are relative to the **block**, after it. |
| `crc` | `"crc32-ieee"` — over the payload, status byte included. |

Each entry is either raw or computed:

```json
{ "name": "RPMValue", "source": "raw",
  "raw": { "offset": 4, "type": "u16" },
  "scale": 1, "translate": 0, "units": "RPM" }

{ "name": "sd_present", "source": "raw",
  "raw": { "offset": 0, "type": "u32" },
  "bits": { "position": 0, "count": 1 }, "scale": 1, "translate": 0 }

{ "name": "egoCorrectionForVeAnalyze", "source": "expression", "units": "%",
  "expression": { "k": "bin", "op": "+",
                  "a": { "k": "num", "v": 100 },
                  "b": { "k": "var", "name": "stftCorrection1" } } }
```

- **`type`** is one of `u8 i8 u16 i16 u32 i32 f32`. Reads are little- or big-endian per
  `byte_order`; a `bits` read takes the whole backing word first, then shifts by
  `position` and masks `count` bits — never the other way round.
- **`scale` / `translate`** apply as `raw * scale + translate`, after bit extraction.
- **`entries` is the evaluation order.** Plain entries first; an expression appears only
  after every channel it reads. A reader evaluates the array front to back, once per
  frame, and never sorts or re-resolves.
- **Names are matched case-insensitively**, exactly as the desktop resolves them: `rpm`,
  `RPM` and `RpmValue`-style spellings all find the same entry, and the manifest must not
  contain two entries that differ only in case (a malformed bundle, refused at load).
  There is still no alias table — the exporter emits an entry for every name the dashboard
  may ask for, fallbacks included. A name with no entry resolves to **undefined** (the
  renderer hides the element; never `0`), which is how a missing channel behaves on the
  desktop too.

## Device channels

Some gauges ask for a quantity no ECU publishes: a compass bearing, a lateral
G-meter. The exporter cannot resolve them, so they are **absent from
`entries`** and appear in its unresolved list. The viewer supplies them from
the device itself, and the gauge binds by name exactly as it would to a decoded
channel.

| Channel names | Meaning | Source |
|---|---|---|
| `compassHeading`, `heading` | Compass bearing, 0–360°, 0 = north, 90 = east, tilt-compensated | rotation vector (magnetometer) |
| `gForce`, `accel`, `lateralG` | Acceleration along the screen's horizontal axis, in g, positive to the right | linear acceleration, gravity removed |

Rules:

- **A decoded channel always wins.** A device channel is supplied only when no
  manifest entry has that name; a bundle that decodes its own `heading` keeps
  the ECU's.
- **Absence is not zero.** A device with no such sensor (or no rotation vector,
  which the G-meter needs for the screen's axes) supplies nothing, and the
  gauge stays unbound — `undefined`, exactly as a missing channel behaves.
- **An uncalibrated magnetometer supplies nothing**, and the viewer may prompt
  once for the figure-eight calibration. A game rotation vector (no north)
  supplies no bearing, though it still gives the G-meter its axes.
- **Names match case-insensitively**, like every other channel.
- The exporter needs no change for v1: the names are the contract, and a
  viewer that does not know them simply leaves those gauges unbound.

## Expression AST v1

```text
Expr = { "k": "num",  "v": number }
     | { "k": "var",  "name": string }
     | { "k": "un",   "op": "-" | "!" | "~", "a": Expr }
     | { "k": "bin",  "op": string, "a": Expr, "b": Expr }
     | { "k": "tern", "c": Expr, "t": Expr, "f": Expr }
     | { "k": "call", "fn": string, "args": [Expr] }
```

- **`bin` ops:** `+ - * / %`, `< <= > >= == !=`, `&& ||`, `& | ^ << >>`.
- **`call` functions:** `abs round floor ceil sqrt log exp sin cos tan asin acos atan`
  (one argument); `pow atan2` (two); `min max` (**two or more**).
  `log` is the natural logarithm, as in the desktop.

### Semantics (parity rules — these were settled by the golden vectors, not guessed)

The desktop is the reference. Where IEEE-754 and LibreTune disagree, **LibreTune wins**,
because a gauge reading `0` on one device and over-range on the other is worse than
either rule on its own:

- Arithmetic is f64. Comparisons and logical ops yield `1.0` / `0.0`; truthiness is
  "non-zero and not NaN".
- **`round` is ties-away-from-zero** (`round(-2.5) = -3`), as in Rust. Kotlin's `round`
  and Java's `Math.round` both differ on that input, so an implementation must not use
  them directly — the vectors pin both halves.
- **Division or modulo by zero yields `0.0`** — not `Infinity`/`NaN`.
- Bitwise operands are truncated toward zero to `i64`; a shift count outside `0..64`
  yields `0`.
- An **unknown variable inside an expression** evaluates to `0.0`. This is *not* the
  same as a gauge whose channel is missing: that channel is `undefined` and its element
  hides (see above). The difference is that the expression path must reproduce the
  desktop, while the device-presentation path must not invent a value.
- **Deferred:** `table()`, `stringValue`, `bitStringValue`, `timeNow` and the stateful
  helpers (`lastValue`, `maxValue`, …). A string literal is not representable in v1 at
  all. The exporter must refuse a dashboard whose expressions need any of these, naming
  the gauge and the function.

## Realtime envelope

v1 speaks `msEnvelope_1.0` only: `size(2) || payload || crc32(4)`, where **`size` is the
payload length, not the total frame** (total = `size + 6`), and the CRC covers the payload
including the status byte. This is the MS3/rusEFI family; Speeduino's legacy bare-byte
burst is **not** in v1.

What the phone *sends* is not part of the manifest — it is transport policy owned by
[#9](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/9) and recorded in
`docs/research/ms3pro-wire-protocol.md`.

## Versioning

- `format_version` changes only for a **breaking** shape change. A reader accepts
  exactly the version it was built for; anything else is refused by name.
- `min_reader` is the oldest reader that understands every field the file uses. A writer
  raises it when it starts emitting a field old readers would misread (not merely ignore).
- Fields are added, never repurposed. Removing or retyping a field is a
  `format_version` bump.

## Import rules

1. Parse JSON. Not JSON → refuse with the byte offset.
2. `kind` must be `gydash`; `format_version` must be `1`; `min_reader` must be ≤ the
   reader's version. Each refusal names what it found and what it needs.
3. Every `gauge_ref` must resolve. Refuse otherwise — a dashboard with holes is worse
   than no dashboard.
4. Identity is **`dashboard_id`** (required; `dash` carries no id). Re-importing the same
   id **replaces** the stored copy and keeps the phone's own settings for it (frame rate,
   orientation override, last-opened position). The desktop remains the single source of
   truth.
5. Render a first-page thumbnail at import and cache it.
6. Record `source.ini_signature`; at connect time a mismatch **warns and allows override**,
   naming both signatures.

**Warnings, never fatal:** unknown renderer id (draws the engine's fallback), unknown
channel name (element hides), unknown asset id (draws nothing), unknown fields.

## Golden vectors

[`fixtures/frames/frames-v1.json`](fixtures/frames/frames-v1.json) is generated by
LibreTune, not by hand: `crates/libretune-core/tests/gydash_golden_vectors.rs` decodes
synthetic blocks through the real `Evaluator` and records the results. The Kotlin decoder
must reproduce every value — [#7](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/7)
fails its test otherwise.

- **`raw_channels`** — one entry per channel: `{name, offset, type, scale, translate, bits?}`
  in exactly the manifest's vocabulary, so a decoder test can build its table from it.
- **`frames`** — six blocks: `{name, byte_order, block_hex, expected}`. Three value sets
  (`idle`, `cruise`, `redline-fault`) in **both byte orders**, so a decoder that ignores
  `byte_order` fails half of them.
- **`expressions`** — `{name, ini_text, ast, vars, expected}`: the AST in v1 form, the
  variables it reads, and what LibreTune evaluates it to. `wbo0_hasFault` demonstrates
  the freeze rule — its constant is already a literal.
- **`tolerance`** — compare as `|actual - expected| <= tolerance * max(1, |expected|)`.
  f32-derived channels carry f32 rounding (`104.99999986588955`, not `105`).

Regenerate from a LibreTune checkout:

```bash
GYDASH_VECTORS_DIR=../Gyatt-O-Dash/docs/spec/fixtures/frames \
  cargo test -p libretune-core --test gydash_golden_vectors -- --nocapture
```

## Fixture

`fixtures/format-fixture.gydash` is committed and regenerable:

```bash
node docs/spec/fixtures/build-fixture.mjs <path-to-open-INI>
```

It is built from LibreTune's open `demo.ini` (rusEFI), because MS3 definition files are
not ours to redistribute. It exercises: a signed type with a fractional scale, a
float32 with translate, a bitfield channel, a threshold lamp, a boolean-expression lamp,
an arithmetic expression channel, and expression ordering. Its `block_size` (2268) and
`byte_order` (little) come from that INI; an MS3 export would carry 512 and big-endian.

The fixture is a **format** fixture. Proving the decoder against real bytes is the job of
the golden vectors above, whose expected values come from LibreTune itself.

## Deferred

- Partial `r` slices to beat the ~20 Hz full-block poll.
- `table()` and the stateful expression helpers.
- Speeduino legacy burst and other envelopes.
- Integrity/signing of a bundle (nothing today stops a hand-edited file; the viewer
  never writes to the ECU, so the blast radius is a wrong number on a gauge).
- Project-level user math channels (only INI channels travel in v1).
