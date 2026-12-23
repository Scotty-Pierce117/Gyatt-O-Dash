# `.gdash` v2 — the bundle format

**Status:** decided ([Pin the .gdash bundle v2 spec](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/18)).
**Producer:** LibreTune — [.gdash v2 exporter rename (clean break)](https://github.com/Scotty-Pierce117/LibreTune/issues/63), [Exporter v2: full channel catalogue](https://github.com/Scotty-Pierce117/LibreTune/issues/64). **The phone too** — it re-bundles its authored documents with the Baseline's preserved manifest, or the active ECU definition's cloned manifest for a from-scratch dashboard ([ADR 0004](../adr/0004-the-phone-is-a-peer-author.md), [ADR 0008](../adr/0008-one-active-ecu-definition.md)).
**Consumer:** the Android app — [Read .gdash v2 on the phone (clean-break rename)](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/21), [Decoder: bundle catalogue + remap-aware poll slices](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/24). **LibreTune as well** — it lifts `dash` and `gauges` verbatim from a phone export into its library.
**Fixture:** [`fixtures/format-fixture.gdash`](fixtures/format-fixture.gdash), built by [`fixtures/build-fixture.mjs`](fixtures/build-fixture.mjs).

A `.gdash` file is the **entire** interface between the apps. Either side writes
it; the other reads it (see "Phone authoring" below); nothing else is shared — no
INI, no tune, no database, no network.

## What changed from v1

1. **Identity rename, clean break.** The extension is `.gdash` and `kind` is
   `"gdash"` (was `.gydash` / `"gydash"`). A v1 bundle is **refused**, with the
   message below — there is no compat path.
2. **`format_version: 2`, `min_reader: 2`** — the format's own numbering, still
   independent of the dashboard model's `schema_version: 2`. The version bump is
   the identity change; it carries no other breaking intent.
3. **`channels.catalogue` is new** — the full list of the INI's output channels
   (a superset of the dash's closure), so the phone can offer channel remap
   "based on the ECU definition" and recompute its poll slices.
4. **Nothing else rides v2.** Fonts, viewport hints (still all-zero
   `safe_insets`), device channels (still a name contract, no
   `source: "device"` marker), the expression AST and the realtime envelope are
   all unchanged from v1.

v1's text lives in git history (`docs/spec/bundle-v1.md` at the last v1 commit).

## Landing the clean break (the pinned runbook)

1. **This spec lands** (this commit).
2. **LibreTune renames** (its own CI green at its own step): the exporter
   module/example/tests/env names, `kind: "gdash"`, `format_version: 2`,
   `min_reader: 2`; the `z31-nb` fixture re-exported as `.gdash`.
3. **The app renames** (its own CI green at its own step): decoder
   `CURRENT_READER: 2` + `kind` check, fixture regenerated as `.gdash`, the
   host's bundle path, the library's file extension.
4. **Re-export both clusters** and update the delivery folder + `SHA256SUMS`.

No CI couples the two repos, so each step is green when it lands; the only
"disagreement window" is between steps 2 and 3 for anyone re-exporting
mid-flight, which the runbook forbids.

## Invariants

1. **One file, plain UTF-8 JSON.** No compression, no zip, no sidecar. A 56-gauge
   cluster is ~350 KB; with the v2 catalogue, ~480 KB; the format fixture is 8 KB.
2. **`kind: "gdash"`**, `format_version: 2`, `min_reader: 2`. The number is the
   *format's* own, independent of the v2 dashboard model's `schema_version`.
3. **Unknown fields are ignored on read**, except that `min_reader` is honoured: a
   bundle that needs a newer reader is refused with a message naming the exporter.
4. **Tune constants are frozen at export.** The phone has no tune, so anything an
   expression reads from `[Constants]` is baked to a literal when the bundle is written.
5. **`entries` is still a closure, not a dump.** It carries the channels the
   dashboard can reach — primary channels, fallbacks, named inputs, and their
   expressions' inputs, transitively. **`catalogue` (new in v2) is the dump**:
   every output channel the INI publishes, for the remap picker.
6. **Layout stays normalized.** The bundle never pins pixels; `viewport` is
   the dashboard's design frame, not a device clamp.

## Shape

```json
{
  "kind": "gdash",
  "format_version": 2,
  "min_reader": 2,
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
    "entries": [{ "...": "see below" }],
    "catalogue": [{ "...": "same entry schemas, every INI output channel" }]
  }
}
```

| Field | Meaning |
|---|---|
| `dashboard_id` | **Stable identity**, required. The dashboard's name in LibreTune's library, slugged — `DashFile` carries no id of its own, and the library filename is what the desktop already treats as identity. Re-exporting the same dashboard keeps the value, which is what makes "re-import replaces in place" work. |
| `exported_at` | ISO-8601 UTC. Advisory: used for "newer bundle?" prompts and logs, never for correctness. |
| `exporter` | `{app, version}` of whatever wrote the file. Shown in import errors and the app's about screen. |
| `source.ini_file` | Basename only, for humans. Never a path. |
| `source.ini_signature` | The definition signature the channels were extracted from. Recorded on the entry for definition linking; the chrome's live mismatch compares the connected ECU with the active definition. |
| `viewport.aspect` | Width ÷ height of the **document layout**'s **page frame**, e.g. `2.1667` for 19.5:9 landscape — the Galaxy S26 Ultra reference device (`docs/spec/devices.md`). Every page is a fixed normalized `0..1` canvas of this aspect ([ADR 0005](../adr/0005-the-page-is-a-fixed-canvas.md)); the app always maps the whole frame uniformly to fit and centre its window, and never clamps the window or changes the stored layout. On the phone the other orientation has a phone-side **alternate layout** whose frame aspect defaults to the reciprocal ([ADR 0010](../adr/0010-orientation-layouts-and-global-orientation-setting.md)). |
| `viewport.safe_insets` | Fractions of width/height to keep clear (notch, rounded corners). All `0` when unknown. **A preview hint only** — the app applies the real `WindowInsets` at runtime. |
| `orientation` | `"landscape" \| "portrait" \| "sensor"`. The dashboard's **recorded orientation** hint: on the phone it decides which **orientation layout** the **document layout** belongs to (`portrait`/`landscape`; `sensor` resolves by frame shape, landscape default) and picks the frame-aspect fallback when `viewport.aspect` is absent. It is not the phone's global **orientation setting** ([ADR 0010](../adr/0010-orientation-layouts-and-global-orientation-setting.md)). |

## `dash` and `gauges`

Verbatim v2 `DashFile` and `GaugeFile` documents, exactly as LibreTune stores them, with
assets embedded (images and subset fonts travel base64; a gauge's assets live in the
`GaugeFile`, a dashboard's images in `DashFile.assets`). The phone
does **not** implement the model's strict parser: it reads the fields it knows and
ignores the rest, so a bundle from a newer desktop still renders.

Four model facts worth stating:

- `LayoutRect` is normalized `0..1` within its page, and `anchor` records how an
  instance reacts to an aspect change. The current readers place instances by
  their rect in the page frame and do not implement `anchor` yet
  ([ADR 0005](../adr/0005-the-page-is-a-fixed-canvas.md)).
- A gauge instance references a gauge by ULID (`gauge_ref`); every reference must
  resolve inside the same bundle. A dangling reference is a **fatal** import error.
- `DashFile.groups` (Dec 2026) is the dash-level threshold model: one channel
  binding plus the ascending `low_crit < low_warn < warn < crit` set for its
  `members` (a `page_id` + `gauge_ref` pair each), with optional per-boundary
  `jitter` (1 % of the range when absent). A member's `state_style` holds the
  sparse per-state style/motion, and the member placement's
  `motion_overrides.elements.zone.fade_ms` cross-fades its palette when the
  state changes. The phone carries all of it verbatim, the host evaluates a
  member against the group's five states, and the gauge editor creates, joins,
  leaves and edits groups on the phone — a member edits the group's shared
  thresholds, per-boundary jitter and fade inline in its Thresholds section
  (the Group section covers membership only)
  ([#45](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/45)). The
  group's channel should also be a channel its gauges bind: the export closure is
  built from gauges, so a group-only channel is not polled.
- `Page.background { color?, image? }` paints the page frame, clipped to it:
  `color` is a CSS colour and `image` is an asset id into
  `DashFile.assets.images` (`{ id, kind: png | gif | svg, data }`). Gauges paint
  above it. An unknown asset id draws nothing and warns. An imported bundle's
  assets pass through as they are; an image authored on the phone obeys the same
  256 KiB warning / 2 MiB refusal budgets and SVG safety rules as gauge art.

## `channels` — the decode contract

| Field | Meaning |
|---|---|
| `envelope` | Framing. `"msEnvelope_1.0"` is the only value in v2. |
| `byte_order` | `"big" \| "little"`. Applies to the envelope's size field, the CRC and every multi-byte channel unless the entry overrides it. |
| `block_size` | Bytes in the realtime block, from the INI's `ochBlockSize` (MS3 1.5.2: 512; the rusEFI fixture: 2268). |
| `has_status_byte` | When true the first payload byte is a status byte, not channel data; channel offsets are relative to the **block**, after it. |
| `crc` | `"crc32-ieee"` — over the payload, status byte included. |
| `entries` | The dash's closure — the channels the dashboard can reach, **in evaluation order**. |
| `catalogue` | **New in v2.** Every output channel the INI's `[OutputChannels]` publishes, same entry schemas as `entries`. |

Each entry (in both `entries` and `catalogue`) is either raw or computed:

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
- **Both arrays are evaluation order.** Plain entries first; an expression appears only
  after every channel it reads. A reader evaluates front to back, once per frame, and
  never sorts or re-resolves.
- **Names are matched case-insensitively**, exactly as the desktop resolves them: `rpm`,
  `RPM` and `RpmValue`-style spellings all find the same entry, and neither array may
  contain two entries that differ only in case (a malformed bundle, refused at load).
  The exporter emits an entry for every name the dashboard may ask for, fallbacks
  included, and the catalogue resolves each INI name through the same alias machinery
  the desktop uses. A name with no entry resolves to **undefined** (the renderer hides
  the element; never `0`), which is how a missing channel behaves on the desktop too.

### `catalogue` rules (new in v2)

- **`entries` ⊆ `catalogue`**, same schemas. `entries` stays the dash's own closure —
  the phone still boots and renders from it alone; the catalogue exists for the remap
  picker and for recomputing poll slices after a remap.
- **Skip-and-report, catalogue only.** A channel the exporter cannot express —
  string-valued output channels, or expressions using `table()`, `stringValue`,
  `timeNow` or the stateful helpers — is **omitted from the catalogue and reported
  by name in the export result**, never fatal. The closure keeps v1's stricter rule:
  a *placed gauge* that needs an unexpressible channel remains a hard export error,
  naming the gauge and the function.
- **Constants still freeze.** A catalogue expression reads only channels and literals,
  exactly like a closure expression.
- **Size:** ~1,126 entries on the MS3 INI add ~130 KB to a z31-class bundle — still
  plain JSON, far under the app's 16 MB import cap.

## Device channels

Some gauges ask for a quantity no ECU publishes: a compass bearing, a lateral
G-meter. The exporter cannot resolve them, so they are **absent from
`entries` and `catalogue`** and appear in its unresolved list. The viewer supplies
them from the device itself, and the gauge binds by name exactly as it would to a
decoded channel.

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
- **The `source: "device"` marker stays deferred** — not in v2. The name contract
  above is unchanged from v1 and remains how the phone decides "unresolved means
  mine".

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
  helpers (`lastValue`, `maxValue`, …). A string literal is not representable in v2 at
  all. A placed gauge whose expressions need any of these is refused at export, naming
  the gauge and the function; the same function absent from a *catalogue* channel is
  skipped and reported instead (see the catalogue rules).

## Realtime envelope

v2 speaks `msEnvelope_1.0` only: `size(2) || payload || crc32(4)`, where **`size` is the
payload length, not the total frame** (total = `size + 6`), and the CRC covers the payload
including the status byte. This is the MS3/rusEFI family; Speeduino's legacy bare-byte
burst is **not** in v2.

What the phone *sends* is not part of the manifest — it is transport policy owned by
[Link hardening: reconnect supervisor, foreground service, loss surfaces that
clear](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/23) and recorded in
`docs/research/ms3pro-wire-protocol.md`.

## Versioning

- `format_version` changes only for a **breaking** shape change. A reader accepts
  exactly the version it was built for; anything else is refused by name.
- `min_reader` is the oldest reader that understands every field the file uses. A writer
  raises it when it starts emitting a field old readers would misread (not merely ignore).
- Fields are added, never repurposed. Removing or retyping a field is a
  `format_version` bump. v2's bump is the identity rename.

## Import rules

1. Parse JSON. Not JSON → refuse with the byte offset.
2. `kind` must be `gdash`; `format_version` must be `2`; `min_reader` must be ≤ the
   reader's version (`CURRENT_READER: 2`). Each refusal names what it found and what it
   needs. **A v1 bundle — `.gydash` extension, `kind: "gydash"`, or `format_version: 1`
   — is refused as:** "This is a v1 `.gydash` bundle. Re-export it from LibreTune as a
   `.gdash` v2 bundle."
3. Every `gauge_ref` must resolve. Refuse otherwise — a dashboard with holes is worse
   than no dashboard.
4. Identity is **`dashboard_id`** (required; `dash` carries no id). Re-importing the same
   id **prompts** ([ADR 0004](../adr/0004-the-phone-is-a-peer-author.md)): the new bundle
   becomes the entry's Baseline while the phone's documents stand (default); adopting the
   new bundle as the document, or keeping both as separate entries, are offered each
   time. The phone's own settings (frame rate, orientation setting, frame aspect,
   last-opened position) always survive; the phone-side **alternate layout** is treated as
   an edit — kept by Keep edits, dropped by Adopt, absent on Keep both's new entry
   ([ADR 0010](../adr/0010-orientation-layouts-and-global-orientation-setting.md)).
5. Render a first-page thumbnail at import and cache it.
6. Record `source.ini_signature` and link the entry to a matching stored ECU definition for
   display; at connect time a mismatch between the connected ECU and the active definition
   **warns and allows override**, naming both signatures.
7. `catalogue` may be absent (a hand-trimmed bundle) or ignored (a reader that doesn't
   remap); the dash must render from `entries` alone.

**Warnings, never fatal:** unknown renderer id (draws the engine's fallback), unknown
channel name (element hides), unknown asset id (draws nothing), unknown fields.

## Phone authoring ([ADR 0004](../adr/0004-the-phone-is-a-peer-author.md))

The phone is a peer author, not a frozen-snapshot viewer. Importing thaws a bundle
into **documents** — a `DashFile` plus its `GaugeFile`s, verbatim v2 documents, so
thawing is lossless — and keeps the imported file read-only as the entry's
**Baseline** (the reset target). Edits write documents; the manifest and envelope
stay frozen exactly as ADR 0003's decode half demands: decoding still reads the
bundle's frozen manifest, and a gauge binding a channel the bundle's `catalogue`
does not publish (and no device channel supplies) renders unbound. ADR 0007 amends
the no-INI rule: the phone stores first-class **ECU definitions** (parsed from INI
or derived from a dashboard's manifest), and one **active definition** (ADR 0008)
supplies the channel list for authoring, the editors, the palette and definition
conversion, while decoding never parses INI and still reads the bundle's frozen
manifest.

A phone export re-bundles: its documents plus the Baseline's `channels` block, with
`entries` recomputed as the dash's new closure from `catalogue` entries (the closure
rules above are unchanged - only who computes them). A binding that resolves to no
`catalogue` entry and no device channel is **skipped from `entries` and reported by
name**, never fatal: the gauge still travels and renders unbound, exactly as an absent
device sensor does. An unedited entry reproduces the Baseline's `entries` exactly,
order included. `format_version` stays `2`;
`exporter.app` carries the writing app's name. LibreTune reads a phone export by
lifting `dash` and `gauges` verbatim into its library and regenerating the manifest
from its own INI. A from-scratch phone dashboard has no Baseline: it clones the
**active ECU definition**'s manifest + catalogue (ADR 0008). The block is **copied**
into the entry's own storage, never referenced, so deleting the definition cannot
break it; its exports carry the definition's source identity (name and signature), the
phone's default frame, and its own `dashboard_id`. The entry records the linked
definition id + version for display and conversion; the frozen snapshot remains the
decode contract. An empty authored dashboard (one page, no gauges) is valid — its
closure is empty, because zero gauges reach nothing.

## Golden vectors

[`fixtures/frames/frames-v1.json`](fixtures/frames/frames-v1.json) is generated by
LibreTune, not by hand: `crates/libretune-core/tests/gdash_golden_vectors.rs` (renamed
from `gydash_golden_vectors.rs` in the LibreTune rename step) decodes synthetic blocks
through the real `Evaluator` and records the results. The Kotlin decoder must reproduce
every value — the decoder ticket fails its test otherwise. The vectors' own file name and
`format: "gydash-frames"` marker keep their v1 identity: they pin the *decode*
contract, which the v2 bump does not touch.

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

Regenerate from a LibreTune checkout (after the rename step):

```bash
GDASH_VECTORS_DIR=../Gyatt-O-Dash/docs/spec/fixtures/frames \
  cargo test -p libretune-core --test gdash_golden_vectors -- --nocapture
```

## Fixture

`fixtures/format-fixture.gdash` is committed and regenerable:

```bash
node docs/spec/fixtures/build-fixture.mjs <path-to-open-INI>
```

It is built from LibreTune's open `demo.ini` (rusEFI), because MS3 definition files are
not ours to redistribute. It exercises: a signed type with a fractional scale, a
float32 with translate, a bitfield channel, a threshold lamp, a boolean-expression lamp,
an arithmetic expression channel, and expression ordering. Its `block_size` (2268) and
`byte_order` (little) come from that INI; an MS3 export would carry 512 and big-endian.
It carries the `catalogue` (from the same INI) and the v2 identity fields.

`fixtures/groups-demo.gdash` is the second committed fixture, for the dash-level
`groups` model. Its `dash` and `gauges` are LibreTune's
`packages/gauge-core/fixtures/dashboards/groups-demo/` copies verbatim, hung on the
format fixture's envelope and its two channels (`coolant`, `oilPressure`); regenerate it
with

```bash
node docs/spec/fixtures/build-groups-fixture.mjs
```

`GroupsVerbatimTest` holds it to importing, migrating, composing and exporting with the
group, its members and their `state_style` unchanged.

The fixture is a **format** fixture. Proving the decoder against real bytes is the job of
the golden vectors above, whose expected values come from LibreTune itself.

## Deferred

- Partial `r` slices to beat the ~20 Hz full-block poll.
- `table()` and the stateful expression helpers.
- The `source: "device"` marker on bundle channel entries.
- Speeduino legacy burst and other envelopes.
- Integrity/signing of a bundle (nothing today stops a hand-edited file; the viewer
  never writes to the ECU, so the blast radius is a wrong number on a gauge).
- Project-level user math channels (only INI channels travel in v2).
