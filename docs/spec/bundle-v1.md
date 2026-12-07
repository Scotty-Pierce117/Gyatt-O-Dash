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
| `exported_at` | ISO-8601 UTC. Advisory: used for "newer bundle?" prompts and logs, never for correctness. |
| `exporter` | `{app, version}` of whatever wrote the file. Shown in import errors and the app's about screen. |
| `source.ini_file` | Basename only, for humans. Never a path. |
| `source.ini_signature` | The definition signature the channels were extracted from. Compared at connect time. |
| `viewport.aspect` | Width ÷ height, e.g. `2.1667` for 19.5:9 landscape. The designer's phone frame. |
| `viewport.safe_insets` | Fractions of width/height to keep clear (notch, rounded corners). All `0` when unknown. |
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
- **Names are exact.** There is no alias table: the exporter emits an entry for every
  name the dashboard may ask for, including fallbacks. A name with no entry resolves to
  **undefined** (the renderer hides the element; never `0`), which is how a missing
  channel behaves on the desktop too.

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
- **`call` functions:** `abs round floor ceil sqrt log exp sin cos tan atan pow min max`.
- Semantics are IEEE-754 doubles. Comparisons and logical ops yield `1.0` / `0.0`;
  truthiness is "non-zero and not NaN". `&&` and `||` yield `1.0`/`0.0`, not an operand.
  Division by zero yields `Infinity`/`NaN`, and a gauge showing NaN draws its
  out-of-range state rather than a number.
- **Deferred:** `table()`, `stringValue`, `bitStringValue`, `timeNow` and the stateful
  helpers (`lastValue`, `maxValue`, …). The exporter must refuse to bundle a dashboard
  whose expressions need them, naming the gauge and the function.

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
4. Identity is `dash.id`. Re-importing the same id **replaces** the stored copy and
   keeps the phone's own settings for it (frame rate, orientation override, last-opened
   position). The desktop remains the single source of truth.
5. Render a first-page thumbnail at import and cache it.
6. Record `source.ini_signature`; at connect time a mismatch **warns and allows override**,
   naming both signatures.

**Warnings, never fatal:** unknown renderer id (draws the engine's fallback), unknown
channel name (element hides), unknown asset id (draws nothing), unknown fields.

## Fixture

`fixtures/format-fixture.gydash` is committed and regenerable:

```bash
node docs/spec/fixtures/build-fixture.mjs <path-to-open-INI>
```

It is built from LibreTune's open `demo.ini` (rusEFI), because MS3 definition files are
not ours to redistribute. It exercises: a signed type with a fractional scale, a
float32 with translate, a bitfield channel, a threshold lamp, a boolean-expression lamp,
an arithmetic expression channel, and expression ordering. Its `block_size` (2268) comes
from that INI; an MS3 export would carry 512.

The fixture is a **format** fixture. Proving the decoder against real bytes is the job of
the golden vectors in [#5](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/5).

## Deferred

- Partial `r` slices to beat the ~20 Hz full-block poll.
- `table()` and the stateful expression helpers.
- Speeduino legacy burst and other envelopes.
- Integrity/signing of a bundle (nothing today stops a hand-edited file; the viewer
  never writes to the ECU, so the blast radius is a wrong number on a gauge).
- Project-level user math channels (only INI channels travel in v1).
