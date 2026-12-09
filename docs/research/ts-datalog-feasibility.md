# TunerStudio-identical datalogging: can gdash write TS's own format?

**Status:** research note for ticket #20 (wayfinder map #17). Date: 2026-12-09.

**Scope:** a feasibility verdict only — whether the gdash Android app could
record a datalog in a format TunerStudio opens natively, and what that depends
on. No logger is designed or built here; the map's "Not yet specified" list
makes the build its own future effort.

**Method:** the public EFI Analytics MLVLG format specification (the vendor's
own PDF), the TunerStudio change log on tunerstudio.com, LibreTune's
clean-room `.mlg` reader (`crates/libretune-core/src/datalog/mlg.rs`, 985
lines, 20 unit tests) as the format reference, the two reference PDFs'
Data Logging chapters, the MS3 1.6.2 INI's `[Datalog]` section — and, decisive
for this verdict, **twenty real datalogs written by this project's own
TunerStudio install** (`TunerStudioProjects/SPTuner_RevB/DataLogs/*.mlg`,
Dec 2024 – Jun 2026, TS Ultra 3.2.05 → 3.3.01), inspected byte-by-byte with a
read-only script. Every inference is labelled; the GPL-clean-room boundary is
treated throughout (no TunerStudio code exists on this machine's repos to
copy, and none was).

**Bottom line:** feasible-with-caveats. The format to target is the MLVLG
binary `.mlg` (format version 2) — the format this TunerStudio install
actually writes, and MegaLogViewer's native container. It is publicly
specified, big-endian simple, and LibreTune's reader already contains a
complete v2 *builder* in its unit tests, so a writer is the mirror of a reader
that already exists. The caveats: "byte-identical" must be read as
*format-identical with TS-named fields*, not byte-for-byte equal to a TS log
of the same drive (TS embeds a ~300 kB tune blob and its own author string;
the phone has no tune); the bundle must freeze the INI `[Datalog]` field list
with labels and per-field descriptors; and one fact — TS itself opening a
phone-written log — can only be closed by a hands-on test.

---

## 1. Which format is "identical to TunerStudio"?

**`.mlg` (binary, MLVLG format v2) is the target. `.msl` is the legacy text
format. Current TunerStudio writes `.mlg` by default.**

The history, from the vendor's own change log:

| Date / version | What changed | Source |
|---|---|---|
| 2017-12-02, 3.0.50.23 | "MLVLG binary Logging format supported. **This will be the preferred logging format going forward.**" | [TS change log](https://www.tunerstudio.com/index.php/downloads/tschangelogmenu?showall=1) |
| 2022-02-01, 3.1.06.25 | "Change Data Log format based on users selection in the File Dialog." | same |
| 2022-08-25, 3.1.08.13 | "implemented **MLVLG format 2.0. Allows more fields and field categories**." + "Save tune to mlg logs." | same |
| 2024-11-05, 3.2.05 | "Added Ultra support for Export of .mlg file to .msl/.csv" | same |
| 2025-09-02, 3.3.00 | "Added new data types to Binary log specs F64, and Little Endian versions of existing types, **version 3 spec**" / "Update MLVLG binary logs (.mlg) reader to support version 3 spec" | same |

The 2018-era documentation still describes the older behaviour: "Data Logging
> Start … will prompt you to save a new TunerStudio **.msl** file"
(`Megasquirt3_TunerStudio_MS_Lite_Reference-1.5.pdf`, Data Logging chapter,
p.46; text layer, PAGE 46 marker). The MS3Pro manual §8.2.1 (p.298) names no
extension at all: "select Start Logging. TunerStudio will prompt you for a
file name."

**Settled by this project's own files, not by documentation:** all twenty
datalogs this machine's TunerStudio has written since Dec 2024 are `.mlg`
(`DataLogs/*.mlg`; zero `.msl` files exist). Two were inspected:

| Fact | `startup_12-28.mlg` (TS 3.2.05, MS3 1.5.2 INI) | `2026-06-05_13.16.28.mlg` (TS 3.3.01, MS3 1.6.2 INI) |
|---|---|---|
| Header magic / version | `MLVLG\0`, version **2** | `MLVLG\0`, version **2** |
| Fields / record length | 156 fields, 311 B | 187 fields, 339 B |
| Storage types used | U08, S08, U16, S16, F32 only | U08, S08, U16, S16, F32 **+ 29 bitfield descriptors (type code 16)** |
| Info blob | 284 kB (MSQ tune) | 300 kB (MSQ tune) |

So even on TS 3.3.01 — the release whose change log advertises the *v3
reader* — **the writer still emits version 2**. A v2 writer matches what
current TunerStudio actually produces.

`.msl` is tab-delimited text with a units row beneath the header and `MARK`
lines (documented dialect: [UltraLog README, "TunerStudio MSL"](https://github.com/ClassicMiniDIY/UltraLog#tunerstudio-msl---full-support)).
MegaLogViewer opens it too — MLV HD's loader is "designed to work with all
delimited and many binary data logs" ([tunerstudio.com, MegaLogViewer HD](https://www.tunerstudio.com/index.php/products/megalogviewer)) —
but it is the 2018 default, not what "identical to TunerStudio" means today.
It remains the cheap fallback if anything below turns out wrong.

## 2. Can a clean-room writer produce files TunerStudio opens?

**Yes — the format is publicly specified by the vendor, and every structural
fact is cross-checkable against logs the user already owns.**

### 2.1 The public spec

EFI Analytics publishes "Binary MLG Logging (MLVLG) file format
specification" (Philip Tobin, Rev. 0.93, Sept 2017):
<http://www.efianalytics.com/TunerStudio/docs/MLG_Binary_LogFormat_1.0.pdf>.
It specifies the container the phone would write: magic `MLVLG\0` ("x4D x4C
x56 x4C x47 x00"), "All data is expected in Big Endianess", the physical
value law `DisplayValue = (rawValue + transform) * scale`, the record
envelope (type u8, counter u8, timestamp u16 "10 us/bit", raw payload, 1-byte
additive crc), 50-byte marker records, the scalar field descriptor (type,
name[34], units[10], display style, scale f32, transform f32, digits), and
the **optional** parts: the header timestamp ("fill with 0's if correct time
stamp unavailable") and Info Data ("Set to 0 if no Log info Data"). That spec
describes **format version 1**; the version-2 deltas are pinned below from
real files.

### 2.2 Version 1 → Version 2, as pinned from the real logs and LibreTune's reader

| Element | v1 (2017 spec) | v2 (real TS 3.2.05/3.3.01 logs; `mlg.rs`) |
|---|---|---|
| Header length | 22 B (Info Data Start u16 at offset 12) | **24 B** (Info Data Start **u32** at 12..16; Data Begin u32 at 16..20; Record Length u16; Num Fields u16) — `mlg.rs:146-171`, verified: real log's info offset 13908 = 24 + 156×89 exactly |
| Field descriptor | 55 B | **89 B** — v2 appends `category[34]`; matches the change log's "field categories"; `mlg.rs:13-14`, `DESCRIPTOR_LEN = 89` (`mlg.rs:31`) |
| Version field | "Currently x00 x01" | **2** — `mlg.rs:29` rejects anything else; both real logs carry 2 |
| Bitfield descriptors | types 10/11/12, names array between descriptors and info | same shape observed under **type code 16** (§2.5) |

### 2.3 What a writer must emit (mandatory) — all verified against both real logs

1. **Header, 24 B big-endian:** `MLVLG\0`; version u16 = 2; capture time
   u32 (unix seconds — spec says 0 is acceptable; real logs carry it);
   info-data-start u32; data-begin u32; record length u16; field count u16
   (`mlg.rs:28-33`, `read_header` at `mlg.rs:152-171`).
2. **Field descriptors, 89 B each, in record order:** storage type u8
   (0=U08, 1=S08, 2=U16, 3=S16, 4=U32, 5=S32, 6=S64, 7=F32 — `mlg.rs:60-73`
   and the spec's type table); name[34] NUL-padded; units[10]; display style
   u8 (0 = Float for every scalar in both real logs); scale f32 BE;
   transform f32 BE; digits u8; category[34] (empty in both real logs).
3. **Data records:** kind u8 = 0; counter u8 ("rolling … modulus of the
   record number", spec — informational; real logs' counters are not strictly
   sequential, and `mlg.rs` never validates the counter); clock u16 in
   10 µs ticks (`mlg.rs:38-40`); the raw payload in field order with no
   spacing (record-length bytes); **1-byte additive checksum over the payload
   only** (`mlg.rs:276` — "does not include header", spec; verified: every
   sampled checksum in both real logs passes with payload-only sums).
4. **The Time channel as field 0:** real logs carry an F32 field named
   `Time`, units `s`, scale 1, transform 0, digits 3 — exactly the channel
   `mlg.rs` keys its timeline on (`time_channel`, `mlg.rs:124-128`: name
   case-insensitive `time`, units `s`). TS "maintains a time since it was
   started and records this in the datalog" (MS Lite reference, §4.6.1
   context, text layer ~line 4037). The 16-bit record clock wraps every
   655.36 ms and "cannot stand in for a real timeline" across a pause
   (`mlg.rs:216-218`), so the Time channel is what makes a phone log survive
   connection gaps the way TS's do.
5. **A record rate at or above ~2 Hz** is all the envelope assumes; the clock
   wrap is the only timing constraint (§4).

### 2.4 What is optional — including the ~300 kB blob LibreTune's parser skips

- **Info Data / the MSQ tune blob.** The spec marks it optional ("Set to 0
  if no Log info Data"). Real TS writes it as a two-line quoted preamble —
  firmware signature+version, then `Capture Date: …, File author:
  TunerStudio MS Ultra version 3.3.01` — followed by
  `NEW_INFO_PROVIDER,LogStart_MAIN_TUNE,Type:msq…` sections wrapping the
  whole MSQ XML (284 kB in the 1.5.2 log, 300 kB in the 1.6.2 log).
  LibreTune's reader **never parses it** — it seeks straight to the data
  offset (`mlg.rs:243-247`; test `skips_the_tune_text_between_the_descriptors_and_the_data`,
  `mlg.rs:833-848`). A phone writer can emit nothing (info offset 0), or a
  small text preamble of its own. This is the single biggest reason
  "byte-identical to TS" is the wrong target: TS's blob carries the tune and
  TS's own authorship; the phone has neither (the bundle spec: "no INI, no
  tune, no database, no network", `docs/spec/bundle-v1.md:8-10`).
- **Header capture timestamp.** Optional per spec; real logs fill it.
- **Markers (kind 1, 54 B total).** Spec'd and real: the June 2026 log
  carries `"MARK 000 - Lost Sync Increments - Fri Jun 05 13:16"`; TS writes
  them on log online/offline transitions and on user/event triggers
  (`mlg.rs:219-222` and its test strings "MARK 000 - Going Offline/Online";
  MS3Pro manual p.298: logs "indicate a 'Mark (number) - RESET'"). A phone
  logger would write the same on link loss/regain.
- **Bitfield descriptors.** See below.

### 2.5 The bitfield wrinkle (the one thing the public spec does not cover)

The TS 3.3.01 / MS3 1.6.2 log packs the INI's `status:` and `port:` datalog
entries into **29 one-byte bitfield descriptors under type code 16**: each
carries an empty name (the spec: "If empty string, this field will be
suppressed and only the bit fields will be displayed"), units `bits`, a bit
style (4=On/Off, 5=Yes/No, 6=High/Low, 7=Active/Inactive), a u32 **bit-field
names index** into an array of NUL-terminated strings parked between the
descriptors and the info blob (1,894 B of names here, e.g. `status: RPM
Sync` … `port:A0 Injector A`), and a valid-bit count. The *shape* is exactly
the spec's bitfield descriptor (documented there under codes 10/11/12); the
code 16 for a U08 bitfield in a version-2 file is not in the public spec —
it is pinned empirically from the user's own log, and it is what current TS
emits for this INI. The Dec 2024 log (TS 3.2.05, 1.5.2 INI) has **no
bitfields at all** — scalar types 0–7 only — so a scalar-only writer still
produces a file shape TS itself produced for years. LibreTune's reader
rejects unknown type codes (`mlg.rs:182-187`), so a phone writer should
either stick to scalars (LibreTune-compatible by construction) or replicate
type 16 (byte-level layout now known) — but not codes 10/11/12, which no
observed file uses.

### 2.6 Clean-room status and the proof available today

- The spec is a published format document; no TunerStudio code is involved at
  any step. LibreTune's reader is already clean-room — 985 lines, 20 unit
  tests, developed against 34 real captures (`mlg.rs:224-231`).
- Independent clean-room implementations corroborate the same layout:
  [karniv00l/mlg-converter](https://github.com/karniv00l/mlg-converter)
  (npm parser for EFI Analytics binary logs),
  [UltraLog](https://github.com/ClassicMiniDIY/UltraLog) (AGPL Rust; "Speeduino
  / rusEFI … MegaLogViewer binary format (`.mlg`)"), and rusEFI itself, which
  *writes* MLV-compatible `.mlg` files
  ([rusEFI Logging Guide](https://github.com/rusefi/rusefi/wiki/Logging-Guide)) —
  proof that **a third-party writer with no tune blob produces files the
  MegaLogViewer family opens** (rusEFI logs have no MSQ in them).
- The strongest clean-room check is already in the tree: `mlg.rs`'s own test
  module contains a complete v2 `.mlg` **builder** (`build_log` /
  `build_log_with_info`, `mlg.rs:432-481`) that its reader round-trips. A
  Kotlin writer is that builder fed by the decode loop, and every phone-written
  file can be regression-tested through `read_mlg` before any proprietary app
  is involved.

## 3. What the bundle must freeze

The phone has no INI, so everything TS derives from `[Datalog]` at log time
must arrive in the bundle. The real logs say precisely what that is:

1. **The field list, in order, with the `[Datalog]` labels as names.** The
   descriptor `name` carries the **label**, not the channel identifier: real
   field names are `Time, SecL, RPM, MAP, Boost psi, TPS, TPSADC, MAF`
   (descriptor dump) against INI entries `entry = time, "Time"…`,
   `entry = rpm, "RPM"…`, `entry = boostpsig, "Boost psi"…`
   (`SPTuner_RevB/projectCfg/definition.ini`, `[Datalog]` from line 15106).
   Names must fit 34 bytes; units 10.
2. **Per-field descriptors** — exactly the shape LibreTune's parser reads
   (`mlg.rs:188-201`) and the ticket candidate names: name, units, storage
   type, scale f32, transform f32, digits (plus display style, and v2's
   category). The scale/transform come from the INI's `[OutputChannels]`
   (verified: descriptor `MAP` S16 scale 0.1 digits 1 = the INI channel's
   scale/transform; `MAF` scale 0.01).
3. **The storage decision per field.** Raw ECU channels keep their wire type
   (U08/S08/U16/S16 — the bulk of both real logs). **TS-computed channels
   are stored as F32 with scale 1 / transform 0** (21 such fields in each
   real log, e.g. `Boost psi`, `TPS`): the evaluated physical value goes in
   the payload. The bundle already carries expression ASTs for computed
   channels (`docs/spec/bundle-v1.md:88-103`), so the phone can evaluate
   them per frame — or the exporter pre-marks which entries are
   expression-backed.
4. **The condition resolution.** `[Datalog]` is conditional twice over:
   `#if`/`#elif` branches (compile-time against the frozen tune —
   `NARROW_BAND_EGO`, `LAMBDA`, …) and per-entry `{condition}` expressions
   referencing runtime channels and frozen constants (`egonum > 1`,
   `sequential`, `boost_ctl_settings_on`). The 1.6.2 INI carries 338 `entry`
   lines; TS logged 156 fields against the 1.5.2 INI and 187 against the
   1.6.2 INI. The exporter resolves `#if` at export (it already must, to
   know the channel map); conditions are simplest frozen to a resolved list
   at export, since bundle invariant 4 already bakes tune constants to
   literals (`docs/spec/bundle-v1.md:20-22`) — or carried as ASTs if
   live-resolution is wanted later. Note TS also generates "any missing
   formula based DataLog Field entries" (change log, 2019-03-22); the
   exporter's resolved list is the authority for what "TS-named" means.
5. **The synthetic Time field** (F32, name `Time`, units `s`, digits 3,
   first) and the marker policy (offline/online text), since neither comes
   from the ECU.
6. **Byte order** — big, already in the bundle (`channels.byte_order`,
   `docs/spec/bundle-v1.md:83-85`).

The natural vehicle is the already-planned **bundle v2 / full channel
catalogue** export ([LibreTune issue #64](https://github.com/Scotty-Pierce117/LibreTune/issues/64)):
one more frozen list in the same exporter pass, descriptors in the same
vocabulary the decoder already speaks.

## 4. Phone constraints

- **Rate.** The wire ceiling is ~20 Hz for the full 512-byte block (a
  512-byte `r` read measured 49 ms in the captured TS session —
  `docs/research/ms3pro-wire-protocol.md` §6.1, on the
  `research/ms3pro-wire-protocol` branch). TS's own default data rate is
  15 reads/s ("Data Rate offers a reads-per-second setting (15/s
  recommended)", MS Lite reference p.68-71; `defaultRuntimeRecordPerSec =
  15`, TS change log 2021-10-27) — and the real logs measure out at exactly
  that: first-record clock deltas of 65-72 ms ≈ 14-15 Hz. So the phone can
  log at TS-parity by logging every decoded frame; at the 20 Hz ceiling it
  out-logs TS. The u16 10 µs clock wraps every 655.36 ms — a non-issue at
  these rates, and the Time channel carries the real timeline regardless
  (`mlg.rs:710-722`).
- **Storage size.** A 1.6.2-shaped log is 339 B payload + 5 B envelope =
  344 B/record. At 15 Hz ≈ 5.2 kB/s ≈ **19 MB/hour**; at 20 Hz ≈ 6.9 kB/s ≈
  **25 MB/hour**; plus ~19 kB one-time header (24 + 187×89 + the bit-names
  array). The 8.4 MB real log is ~26 minutes of driving. Hours of driving are
  tens of megabytes — no constraint at all.
- **Where to write.** App-private storage needs no permission and already
  has a convention: `context.filesDir/logs` with a buffered writer and a
  rolling size cap (`app/src/main/kotlin/dev/gyattodash/app/Diag.kt:29-39`).
  A datalog is bigger than a diag log but the same pattern (buffered,
  flush-on-cadence, fsync on stop) applies at 5-7 kB/s.
- **Getting the file out.** The app already ships the exact mechanism:
  `FileProvider` + `Intent.ACTION_SEND` with `FLAG_GRANT_READ_URI_PERMISSION`
  for the diagnostics log (`MainActivity.kt:105-119`; provider declared in
  `AndroidManifest.xml:26-34`) and `ActivityResultContracts.OpenDocument()`
  for import (`MainActivity.kt:73`). A "share this log" button for a
  `.mlg` is the same code with a different file. Optional SAF
  `CreateDocument` for user-named saves; neither SAF nor MediaStore is
  needed for writing.
- **Interaction with the connection.** The logger must ride the existing
  decode loop (`DashboardConnection.kt` — the only place each frame's raw
  and decoded values exist) rather than adding a second poll; a write is
  ~344 buffered bytes per frame, invisible next to the 512-byte read it
  piggybacks on. Start/stop is UI state; link loss writes a marker and stops
  cleanly, mirroring TS. Whatever keeps the link alive across screen-off
  (the foreground-service question owned by
  [#9](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/9)) carries
  the logger as a passenger — logging changes nothing about that design.
- **Battery.** The USB-OTG link and rendering dominate the budget; ~6 kB/s
  of buffered writes is noise. The real battery questions (screen-off
  streaming, Doze) belong to the transport, not the logger.

## 5. The verdict

**Feasible-with-caveats.** A gdash datalog writer that emits MLVLG `.mlg`
version 2 — the format this TunerStudio install actually writes today — is
small, public, and clean-room-safe; the round-trip test harness (LibreTune's
reader) already exists, and the exact bytes to match sit in the user's own
`DataLogs` folder. The build itself is a future effort by the map's own
rule; what follows is what the verdict hinges on.

**What "identical" can honestly mean.** Not byte-for-byte equal to a TS log
of the same drive: TS embeds a ~300 kB MSQ tune blob, its author string,
and its own computed fields; the phone has no tune (by the bundle's design).
The achievable bar, and the right one, is: **a `.mlg` v2 file that
TunerStudio and MegaLogViewer open natively, whose fields carry TS's names,
units, scaling and timeline.** Everything needed for that bar is documented
or pinned above.

**What a future bundle must carry:** the resolved `[Datalog]` field list in
order — label as name, units, storage type, scale, transform, digits,
display style — plus the Time field spec, the marker policy, and the
scalar-vs-bitfield decision per status field. It rides the planned v2
exporter pass.

**What a writer must emit:** the 24-byte v2 header (magic, version 2,
capture time, info offset — 0 if no blob —, data offset, record length,
field count), 89-byte descriptors (big-endian f32 scale/transform), records
of `kind 0 + counter + 10 µs clock + raw payload + additive checksum`,
markers on offline/online, and a clean stop. `mlg.rs:432-481` is the
working reference implementation of all of it.

**What to test against a real TS install (the one thing remote research
cannot close):**

1. Round-trip a phone-written `.mlg` through LibreTune's `read_mlg` —
   available today, no proprietary software involved.
2. Open the same file in **TunerStudio 3.3.x** (Graphing & Logging → open
   log) and in **MegaLogViewer HD**. MLV's tolerance of a missing info blob
   is proven by rusEFI's tune-less logs; TS's reader is *expected* to match
   its own spec ("viewing software to open directly with no external
   dependencies") but is not verified here.
3. Byte-compare header + descriptors against a TS-written log of the same
   project — the twenty files in `DataLogs/` are the reference corpus.
4. Exercise the edges: a mid-log marker, the u16 clock wrapping twice a
   second at 15 Hz, a reconnect gap bridged by the Time channel
   (`mlg.rs`'s clock tests, `747-812`, describe exactly these traps).

If step 2 ever fails in a way the spec says it shouldn't, the `.msl`
tab-delimited fallback is trivially writable and MLV-openable — but that is
the 2018 format, not "identical to TunerStudio" today.

## 6. Sources

**Vendor (primary)**

- EFI Analytics, *Binary MLG Logging (MLVLG) file format specification*,
  Rev. 0.93, Sept 2017, Philip Tobin — magic, big-endian rule, header
  table, descriptor tables, `(raw+transform)*scale`, record envelope,
  10 µs clock, additive crc, marker records, optional Info Data/timestamp:
  <http://www.efianalytics.com/TunerStudio/docs/MLG_Binary_LogFormat_1.0.pdf>
- TunerStudio change log — MLVLG adoption (3.0.50.23, 2017-12-02), file-dialog
  format choice (3.1.06.25), MLVLG 2.0 + tune-in-log (3.1.08.13, 2022-08-25),
  `.mlg`→`.msl/.csv` export (3.2.05, 2024-11-05), v3 reader + F64/LE types
  (3.3.00, 2025-09-02), `defaultRuntimeRecordPerSec = 15` (2021-10-27),
  formula-field generation (2019-03-22):
  <https://www.tunerstudio.com/index.php/downloads/tschangelogmenu?showall=1>
- MegaLogViewer HD product page ("all delimited and many binary data logs"):
  <https://www.tunerstudio.com/index.php/products/megalogviewer>

**Reference PDFs** (text layer; printed page = PDF page marker)

- `LibreTune/reference_docs/Megasquirt3_TunerStudio_MS_Lite_Reference-1.5.pdf`
  — Data Logging chapter p.46-49 (".msl" start prompt, DataLogs directory,
  View with MegaLogViewer, SD→MSL conversion); §4.6.1 field list from p.50;
  Data Rate p.68-71; datalog Time semantics ~line 4037 of the extracted text.
- `LibreTune/reference_docs/MS3Pro_User_Manual_Firmware_1.6.1_MSPNP.pdf`
  — §8.2.1 p.298 (start/stop logging, burst mode, automatic logging),
  §8.2.2-8.2.3 p.299-301 (SD logging, browse/download), "Mark (number) -
  RESET" p.298.

**LibreTune code** (clean-room format reference; HEAD on this machine)

- `source_code/crates/libretune-core/src/datalog/mlg.rs` — layout doc
  (lines 1-19), constants (28-45), type table (60-73), header reader
  (152-171), descriptors (173-210), record loop + checksum (261-316),
  Time channel (124-128), clock wrap handling (353-370), the v2 test
  **builder** (432-481), and the real-log fixture harness (944-985).
- `source_code/crates/libretune-core/src/datalog/format.rs` — `.mlg`
  read-only dispatch, `.msl` not a readable extension (285-300).
- `source_code/crates/libretune-app/src-tauri/src/commands/data_logging.rs`
  — `[Datalog]`-driven column choice (103-120), the `.ltlog`-only outbound
  path (191-197).
- `source_code/crates/libretune-core/src/ini/types.rs:757-775` —
  `DatalogEntry { channel, label, data_type, format, condition, enabled }`.
- `source_code/docs/research/ts-gap-inventory.md` — the outbound-log gap
  ("LibreTune records only .ltlog; .mlg is read-only", M2 row, lines 89-100)
  and its ranking (156-166).

**Real TS-written logs** (this project's own; read-only inspection scripts
under `%TEMP%\opencode\inspect-mlg*.js`)

- `C:\Users\SPTuner\Documents\TunerStudioProjects\SPTuner_RevB\DataLogs\`
  — 20 `.mlg` files, Dec 2024 – Jun 2026, TS Ultra 3.2.05 → 3.3.01,
  `MS3 Format 0569.00P` (1.5.2) and `MS3 Format 0601.16P` (1.6.2).
  Inspected: `startup_12-28.mlg` (v2, 156 fields, 311 B records,
  scalar-only, 284 kB MSQ blob) and `2026-06-05_13.16.28.mlg` (v2, 187
  fields, 339 B records, 29 type-16 bitfields + 1.9 kB names array, 300 kB
  MSQ blob, 23,497 records, 3 markers, ~15 Hz cadence, all sampled
  checksums valid).

**gdash app** (constraints evidence)

- `app/src/main/kotlin/dev/gyattodash/app/Diag.kt:29-39` — `filesDir/logs`
  buffered-writer precedent.
- `app/src/main/kotlin/dev/gyattodash/app/MainActivity.kt:73,105-119` —
  SAF import, FileProvider + `ACTION_SEND` share.
- `app/src/main/AndroidManifest.xml:26-34` — the declared FileProvider.
- `app/src/main/kotlin/dev/gyattodash/app/transport/DashboardConnection.kt`
  — the decode loop a logger would ride.
- `docs/spec/bundle-v1.md:8-10,20-22,83-103` — no-tune invariant, frozen
  constants, byte order, expression ASTs.
- `docs/research/ms3pro-wire-protocol.md` (branch
  `research/ms3pro-wire-protocol`) §6.1 — the ~20 Hz wire ceiling and byte
  budget.

**Third-party corroboration (clean-room implementations, not primary)**

- rusEFI wiki, *Logging Guide* — rusEFI writes MLV-compatible `.mlg`:
  <https://github.com/rusefi/rusefi/wiki/Logging-Guide>
- UltraLog (AGPL Rust log viewer) — `.mlg` binary + `.msl` tab-delimited
  dialects: <https://github.com/ClassicMiniDIY/UltraLog>
- karniv00l/mlg-converter — npm parser for EFI Analytics binary logs:
  <https://github.com/karniv00l/mlg-converter>

**INI evidence** (read-only, the real bring-up project)

- `C:\Users\SPTuner\Documents\LibreTuneProjects\SPTuner_RevB\projectCfg\definition.ini`
  — `[Datalog]` from line 15106: 338 `entry` lines, `#if`/`#elif` branches,
  `{condition}` gates, labels vs channel names.
