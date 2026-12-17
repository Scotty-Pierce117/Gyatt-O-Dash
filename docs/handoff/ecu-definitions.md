# Handoff — ECU definitions (Spec #98)

> **Status (2026-12-17): implemented and shipped in 0.17.x.** Spec #98 and tickets
> #99–#102 are closed. The integration work merged to `main` in 0.17.0; post-delivery
> fixes landed in 0.17.1 (parse tune constants without false `Stoich -> Stoich`
> cycles), 0.17.2 (desktop alias-aware conversion mapping, INI preprocessor
> branches, Latin-1 units, case-insensitive channel de-duplication), and 0.17.3
> (`preview` static-shell placeholder no longer warned as unmapped). APKs and
> SHA-256 sums live in `C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash`; local
> `main` has not been pushed or tagged. The sections below are the original
> pre-implementation handoff, kept for the settled decisions and baseline code map
> (now historical). Re-import `ms3pro.ini` after installing 0.17.2+ so the
> corrected parser output (preprocessor branches, units, de-duplicated channels)
> is stored.

Written 2026-12-16 after the grilling session. Repo `Gyatt-O-Dash`, `main` at the commit
that added this file (local; not pushed). **Design is settled; no implementation has
started.**

## Tracker

- Spec **#98**: ECU definitions — first-class definitions, one global active definition,
  acquisition and conversion.
- **Ticket A (#99)** — definition model, `.ini` parser, definition store, active setting,
  entry links. Foundation, no UI. No blockers.
- **Ticket B (#100)** — Settings → Definitions, catalogue/downloads/import,
  connected-ECU acquisition, update badge, licensing. Blocked by #99.
- **Ticket C (#101)** — active definition across authoring, editors, palette, library
  rows and chrome; removes the channels-source flows. Blocked by #99.
- **Ticket D (#102)** — conversion sheet/mapping, unmapped warnings, palette badge,
  connect mismatch offer, derived-on-demand. Blocked by #99 and #101.

Read each issue with `gh issue view <n> -R Scotty-Pierce117/Gyatt-O-Dash --comments`
(`-R` on every `gh` call; the session cwd may be the LibreTune repo).

## Settled decisions (short form)

- **ECU definition** is a first-class stored entity: channels (names, units, scales,
  offsets), realtime envelope (`ChannelManifest`-shaped), **ECU family**, **signature**,
  revision, provenance, licence. Code name `EcuDefinition`. `.ini` is only its file
  format. Source: TunerStudio/EFI Analytics call the `.ini` an "ECU definition"; rusEFI,
  FOME and Speeduino use the same term.
- **Families**: rusEFI, FOME (a **rusEFI fork**, not Speeduino), Speeduino, MegaSquirt
  MS2, MegaSquirt MS3, plus **Derived** for definitions made from a dashboard's stored
  manifest. Pickers group family → signature. Labels look like
  `rusEFI · rusEFI master.2026.06.26.proteus_f4.2089451084`,
  `MegaSquirt MS3 · MS3 Format 0601.16P`, `Speeduino · speeduino 202501`.
- **One active definition**, persisted globally (Settings → Definitions), applied to
  authoring, channel remap lists, the palette channel list and conversion. No
  per-surface picker remains. A dashboard never switches it silently.
- **Snapshots stay the decode contract** (ADR 0003/0004, amended by 0007): definitions
  feed authoring, remap and conversion only; a definition update never changes how an
  existing dashboard decodes. Entries record the linked definition id + version for
  display and hints.
- **Versions coexist**: keep every firmware version/signature and every revision of a
  signature; nothing is replaced. An update badge means newer signatures/revisions
  exist in the hosted manifest.
- **Licensing / acquisition** (ADR 0009): bundle only Speeduino (`speeduino.ini`,
  GPL-2.0, compatible with this GPL-2.0-only app); fetch rusEFI and FOME from upstream at
  runtime (GPL-3.0 + additional terms, do not redistribute them in the APK);
  MegaSquirt MS2/MS3 files are proprietary, never bundled or hosted — show a link to the
  firmware package and **Import .ini** from the user's own copy, validating the
  signature. Do not relicense the app.
- **Catalogue**: Settings → Definitions has an Add definitions view with one-tap
  downloads (rusEFI/FOME/Speeduino) and external links (MS2/MS3). A hosted manifest
  (JSON published from this repo) drives the update badge; refresh is manual, no
  background checks.
- **Connected ECU**: the ECU only reports its signature (never the `.ini`). The app
  already handshakes (`transport/DashboardConnection.kt` ~398–436). Read the signature on
  connect and via a manual **Use connected ECU** action; match stored definitions
  locally; fetch signature-addressed files where upstream publishes them (rusEFI:
  `https://rusefi.com/online/ini/<label-lower>/<branch>/<Y>/<M>/<D>/<board>/<hash>.ini`
  from `rusEFI master.YYYY.MM.DD.board.hash`; FOME and Speeduino have equivalents on
  their upstreams); for MS2/MS3 open the firmware page and import. A mismatch with the
  active definition offers **Add this definition** / **Switch to matching definition**,
  never silently.
- **Import**: `.ini` file picker, parsed on device, family auto-detected from the
  signature/header with an override on the confirm sheet.
- **Derived definitions**: created on demand from a dashboard's stored manifest when
  nothing matches — family Derived, labelled from its signature, editable in the detail
  sheet.
- **Conversion**: opening a dashboard linked to another definition auto-opens the
  conversion sheet once per session (Map / Not now), then leaves a dismissible banner
  while unmapped channels remain. Auto-map exact names, then case-insensitive; flag
  unit/scale differences for manual confirmation; suggest near matches (edit distance);
  each row map / skip / leave unmapped. Apply stages a **new entry** against the active
  definition's snapshot (`<Name> (converted)` suggestion), opens it, and lists what was
  mapped/left unmapped/dropped. The original entry, snapshot and link are untouched.
  Unmapped bindings stay as written and render unbound.
- **Warnings**: unmapped-channel notices are per session (dismiss until restart) with a
  Settings switch to disable permanently. Palette gauges whose channels are absent from
  the active definition show a small badge and a preview warning.
- **No active definition**: authoring (new dashboard, paste, AI dashboard accept) is
  blocked with a prompt to add/choose one.
- **Remove channels-source everywhere**: New dashboard sheet, Paste dashboard source
  section/rows, AI staged source picker/dialog, design-card tap/save pickers, the
  ADR 0004 "no source → Import" source paths, and the `channelSources()` list. Library
  rows show the linked definition's family · signature; the chrome signature mismatch
  compares the connected ECU against the active definition.

## Docs already updated (on main)

- `GLOSSARY.md`: ECU definition, ECU family, active definition, definition conversion,
  derived definition, definition catalogue, definition acquisition, unmapped channels
  warning; "channels source" retired and dependent entries rewritten.
- `docs/adr/0007-ecu-definitions-on-the-phone.md` — supersedes the no-INI rule for
  definitions; bundles stay frozen.
- `docs/adr/0008-one-active-ecu-definition.md` — global selection and conversion.
- `docs/adr/0009-definition-distribution-and-licensing.md` — Speeduino bundled,
  rusEFI/FOME fetched, MS2/MS3 linked/imported.
- Amendment notes in ADRs 0002, 0003, 0004.
- `docs/spec/bundle-v2.md` phone-authoring section, `docs/authoring-skill.md` and its
  byte-identical asset copy `app/src/main/assets/authoring-skill.md`.
- `AGENTS.md` trackers pointer to this handoff.

## Code map (current `main`, before #98)

Storage / decoder:
- `decoder/src/main/kotlin/dev/gyattodash/decoder/Bundle.kt` — `ChannelManifest`,
  `ChannelEntry` (`name, source, raw, bits, scale, translate, units, expression`),
  `Bundle.source.ini_file`/`ini_signature`.
- `decoder/.../Documents.kt` — entry storage (`baselineFile`, `channelsFile`,
  `manifestFile`), `donorContract`, `donorManifest`, `createAuthored`, `stagePasted`,
  `acceptStaged`, `authoredBundle`, `discardAuthoredSource`, `sourceFacts`,
  `exportBundle`, `exportStagedBundle`. All assume a Baseline-bearing dashboard donor.
- `decoder/.../Export.kt` — `Exports.bundle`, closure from `catalogue`/`entries`,
  `Unresolved` reporting.
- `decoder/.../PastedDashboards.kt` — `bindingWarnings(manifest, dashboard)`,
  `NO_SOURCE_MESSAGE`.
- `decoder/.../Manifests.kt` — `channelsBlock`, `minimalDash`, slug/first-free.
- `docs/spec/fixtures/build-fixture.mjs` — **reference INI parser**: `[OutputChannels]`
  scalar/bits, type map, offsets, units/scale/translate, signature, endianness,
  `ochBlockSize`, closure + catalogue. Also `build-fixture.mjs` usage and fixture
  `docs/spec/fixtures/format-fixture.gdash` (rusEFI demo.ini, 1,128 channels,
  ~130 KB catalogue).

App:
- `app/src/main/kotlin/dev/gyattodash/app/Library.kt` — `LibraryEntry`
  (`signature`, add definition id/version), `LibraryIndex`, `channelSources()`
  (`Library.kt:420`), `create(name, donorId)`, `stagePasted`, `acceptStaged`,
  `StagedDashboard.donorId`, `exportStagedText`/`exportText` overrides.
- `app/.../MainActivity.kt` — `channelSources` remembered at ~683, passed to
  `LibraryScreen` (~973) and `PasteDashboardScreen` (~1187); `onCreateDashboard` → 
  `store.create`; paste staging; accept callbacks.
- `app/.../ui/LibraryScreen.kt` — `NewDashboardSheet` (~574–695) `"Channels source"`
  radio list; `dashboardMeta` (`ShellLogic.kt:80–89`) shows `INI <signature>`.
- `app/.../PasteDashboardScreen.kt` — `sources` parameter, `"Channels source"` section
  (~408–493), `SourceRow` (`INI · <signature>` chip), `DashboardPasteUi.sourceChoice`.
- `app/.../AuthoringChatScreen.kt` — `channelSources` state (~236, loaders ~375–396,
  501–510), `DashboardSourcePickerDialog` (~1933–2043), staging via
  `store.stagePasted(candidate.dashboardJson, channelSourceId)`, staged preview warnings.
- `app/.../AuthoringRunManager.kt` — pending dashboard candidate awaiting a source
  (~25, ~387).
- `app/.../DesignPreviewLogic.kt` — `DesignSourceDecision`, `DesignTapRequest`,
  `DesignSaveRequest`, `DesignCardFlow.dashboardSource/tapRequest/saveRequest`.
- `app/.../DesignCardController.kt` / `DesignCardUi.kt` — design-card source pickers
  and save-to-library source confirmation; tap read-only preview staging.
- `app/.../ui/PaletteWindow.kt` (~194–206) and `ui/PaletteTransientEditor.kt` (~33–110)
  — palette channel list currently comes from `store.lastUsed()` dashboard's
  `bundle.channels.catalogue`; must become the active definition.
- `app/.../ui/DashboardScreen.kt` (~240, 2322–2329, 2441–2468) — dashboard editor
  channel list from `bundle?.channels?.catalogue`; `ChromeBar` mismatch (~1964,
  `ui/ChromeBar.kt:641–673`) compares live signature against `bundle.iniSignature`.
- `app/.../ui/SettingsEntry.kt` / `Settings.kt` — no definitions UI yet; add the card,
  screen, detail and switch for warnings.
- `app/.../transport/DashboardConnection.kt` — handshake reads the ECU signature
  (~29, 145–159, 262, 398–436); `Ms3.kt` query command.
- `decoder/.../ChannelDecoder.kt` — `ChannelSource` value-reader interface (unrelated
  name collision; do not confuse with the retired "channels source").
- Tests: `decoder/src/test/.../AuthoredTest.kt`, `ExportTest.kt`; app
  `LibraryStoreTest.kt`, `DashboardAuthoringStoreTest.kt`, `DesignPreviewLogicTest.kt`,
  `AuthoringConversationsTest.kt`, `AuthoringHomeMenuTest.kt`,
  `AuthoringRunManagerTest.kt`, `ShellLogicTest.kt`. Forced gates at handoff were green:
  decoder 351, app 336.

## Constraints and environment

- Read `AGENTS.md` first: Material 3 / curated Material Symbols drawables, no BOM/KGP
  upgrade, worktrees, claim first, orchestration rules. `docs/research/` in the main
  checkout is untracked local reference (leave untracked).
- No push and no tag without explicit instruction. Commit locally, deliver APK to
  `C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash\` (SHA256SUMS.txt, INSTALL.md) only
  when the delivery runbook is invoked.
- Gates (forced, from the working tree):
  ```powershell
  $env:JAVA_HOME = "$env:USERPROFILE\.gydash-tools\jdk-21"
  .\gradlew :decoder:test :app:testDebugUnitTest :app:assembleDebug --rerun-tasks --console=plain
  node tools\verify-host.mjs
  ```
- DEX sanity: every app method under 256 registers (dashboard/chat methods were near
  176 at handoff).
- Tests belong at pure seams (no implementation-coupled Composable tests).
- Worktrees: `git -C C:\Users\SPTuner\Documents\Projects\Gyatt-O-Dash worktree add -b
  <branch> C:\Users\SPTuner\Documents\Projects\Gyatt-O-Dash-worktrees\<name> <base>` and
  copy `local.properties` into it. Windows long paths can make `git worktree remove`
  fail; remove the directory with `cmd /c rmdir /s /q` / PowerShell `\\?\` prefix, then
  `git worktree prune`.
- `gh` must carry `-R Scotty-Pierce117/Gyatt-O-Dash`.

## Implementation details intentionally left to the tickets

- Internal app-storage layout and index file names for definitions and their revisions.
- Exact upstream URLs, the manifest file location (suggest a JSON in this repo served
  raw from GitHub) and verification method (signature + checksum).
- Kotlin class/function names beyond the term `EcuDefinition` (suggest
  `EcuDefinitionsStore`, pure `IniDefinitionParser`).
- Expression coverage in the parser: match `build-fixture.mjs` for output channels and
  include only what `ChannelEntry`/catalogue entries need.
- Suggestion ordering metric for fuzzy mapping and the exact converted-name suffix.

## Suggested execution order

1. Create an integration worktree/branch from `main` (e.g. `feature/ecu-definitions`).
2. Implement **Ticket A (#99)** in a fresh implementer worktree via a sub-agent with
   TDD; gate, merge fast-forward, close, clean the worktree.
3. Implement **Ticket B (#100)** and **Ticket C (#101)** from the merged integration
   tip. They touch mostly disjoint files; if concurrency is risky, run them
   sequentially (B: Settings/new screens; C: authoring/editors/LibraryScreen).
4. Implement **Ticket D (#102)** after C (and B for the mismatch offer integration).
5. Two-axis `code-review` (Standards + Spec) on the integration diff, fix findings via
   a fresh implementer, re-gate.
6. Merge to `main`, bump `versionCode` (55) / `versionName` (0.17.0), build, deliver to
   Drive, close #98–#102.

## Prompt for the new session

Paste this into a fresh session (working directory may be the LibreTune repo; the
Gyatt-O-Dash repo lives at `C:\Users\SPTuner\Documents\Projects\Gyatt-O-Dash`):

```text
Continue work on Gyatt-O-Dash at C:\Users\SPTuner\Documents\Projects\Gyatt-O-Dash (repo Scotty-Pierce117/Gyatt-O-Dash; always pass -R to gh).

Read, in this order: AGENTS.md, docs/handoff/ecu-definitions.md, GLOSSARY.md, docs/adr/0007-ecu-definitions-on-the-phone.md through 0009 (and the amendment notes in 0002-0004), then the tracker with `gh issue view 98 -R Scotty-Pierce117/Gyatt-O-Dash --comments` and tickets 99-102.

The design for ECU definitions is settled and documented; no code has been written yet. Start implementing from main:
1. Create an integration branch/worktree for feature/ecu-definitions (main is the baseline).
2. Implement Ticket A (#99) in its own worktree via a sub-agent (model opencode-go/deepseek-v4.1-flash#high, tdd skill, implement issue #99 ONLY: comment, report, stop). Merge it fast-forward into the integration branch and run the forced gates on the merged tree.
3. Then Tickets B (#100), C (#101), and D (#102) in dependency order as the tickets state, each in a fresh worktree, merged and gated on the integration branch.
4. Run a two-axis code-review (Standards + Spec) on the integration diff, fix findings with a fresh implementer, re-gate.
5. Merge to main, bump to 0.17.0 (versionCode 55), build, deliver the APK to C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash (SHA256SUMS.txt + INSTALL.md), close the tickets and Spec #98.

Rules: no push and no tag without explicit instruction; every APK must be delivered to that Drive folder; Material 3 / Material You and curated Material Symbols drawables; no BOM/KGP upgrade; DEX methods under 256 registers; tests at pure seams; forced gates `:decoder:test :app:testDebugUnitTest :app:assembleDebug --rerun-tasks --console=plain` and `node tools\verify-host.mjs`; sub-agent prompts must mandate the single issue and stop.
```
