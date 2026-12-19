# Handoff — orientation setting, rotation policy and per-orientation layouts (Spec #112)

> **Status (2026-12-19): implemented in 0.19.0 (versionCode 66), merged to local `main`;
> Spec #112 and tickets #113–#116 closed.** The sections below are the settled design,
> original audit and pre-implementation code map, kept as the historical reference.
> Local `main` is not pushed or tagged. The debug APK is delivered to
> `C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash\Gyatt-O-Dash-0.19.0-debug.apk` with
> its SHA-256 in `SHA256SUMS.txt` and `INSTALL.md` updated. The on-phone manual
> checklist from Ticket D remains the manual verification pass for the driving dev.

## Tracker

- Spec **#112**: sensor-driven rotation, global orientation setting and per-orientation
  dashboard layouts.
- **Ticket A (#113)** — orientation policy and global **Orientation setting**: retire
  per-entry orientation; global Sensor / Portrait / Landscape setting in Settings →
  Appearance and the dashboard More sheet; dashboard-viewer-only lock released in edit
  mode, overlays and staged previews; palette manifest unlocked. No blockers.
- **Ticket B (#114)** — per-orientation dashboard layouts and edit-mode overhaul:
  **document layout** vs durable phone-side **alternate layout**, recorded-orientation
  ownership, reciprocal fit-copy seed, separate per-orientation sessions with
  Save / Discard / Stay switching, Portrait | Landscape target in the Edit bubble turning
  the window, per-orientation reset, dual placement, re-import/copy rules, host pins.
  Blocked by #113.
- **Ticket C (#115)** — portrait/landscape interface fixes across every non-dashboard
  surface: palette portrait stack, staged preview Accept card, PreviewActivity,
  authoring chat + IME in landscape, scrollable sheets/dialogs, Edit bubble panel,
  design-card sheets, paste editor, conversion wizard/picker, etc. Blocked by #113, #114.
- **Ticket D (#116)** — review, portrait/landscape layout audits and phone verification:
  two-axis subagent code reviews, dedicated layout audits, on-phone checklist,
  merged-tree gates, delivery runbook when a build is requested. Blocked by #113–#115.

Read each issue with `gh issue view <n> -R Scotty-Pierce117/Gyatt-O-Dash --comments`
(`-R` on every `gh` call; the session cwd may be the LibreTune repo).

## Settled decisions (short form)

### Rotation policy for non-dashboard interfaces

- Every surface other than the opened dashboard viewer follows the device orientation
  sensor in portrait and landscape: shell tabs (Dashboards, AI, Settings), Settings (tab
  and overlay), Definitions, definition wizard, conversion wizard, authoring (AI tab and
  standalone `AuthoringActivity`), paste editor, staged previews (paste and AI),
  `PreviewActivity`, and the palette window (`PaletteWindowActivity`).
- "Sensor" follows the system auto-rotate setting
  (`requestedOrientation = SCREEN_ORIENTATION_UNSPECIFIED`): rotates with the sensor when
  Android auto-rotate is on and respects the user's rotation lock. Nothing overrides the
  system rotation lock for ordinary interfaces.
- Every non-dashboard interface must be usable in both orientations; all audited landscape
  breakages are fixed (Ticket C, list below).
- **Palette window**: remove the manifest `sensorLandscape` lock; it follows the sensor.
  Landscape keeps the 40/60 split (catalogue left, preview pane right). Portrait stacks
  the preview pane (with **Edit** / **Place**) above the scrolling catalogue; tapping a row
  updates the preview in place in both orientations. ADR 0006 is amended.

### Global Orientation setting

- One global stored `orientation` setting: `sensor` (default) | `portrait` | `landscape`,
  persisted in `settings.json` (`SettingsStore`, `Settings.kt:18-52, 61-107`), replacing
  `LibraryEntry.orientation` (`Library.kt:50-51`). Existing per-entry orientation values
  are retired/ignored (no migration).
- Exposed in **Settings → Appearance** as an Orientation chip row (Sensor / Portrait /
  Landscape; the card is `ui/SettingsEntry.kt` ~664-707) and cycled from the dashboard's
  revealed chrome (More sheet → Display → Orientation row, `ui/ChromeBar.kt:343-350`;
  `orientationLabel` `:684-688`, `nextOrientation` `:702-706`, cycle Sensor → Landscape →
  Portrait → Sensor, showing `Current: …`). Both read and write the same stored value.
- While an opened library **dashboard viewer** is the visible surface: `portrait` →
  `SCREEN_ORIENTATION_PORTRAIT`, `landscape` → `SCREEN_ORIENTATION_LANDSCAPE`, `sensor` →
  `SCREEN_ORIENTATION_UNSPECIFIED`.
- The lock belongs to the **dashboard viewer only**. Edit mode, full-screen overlays over
  the dashboard (Settings overlay, Definitions, conversion wizard), staged previews
  (paste/AI), the shell tabs and all other Activities follow the sensor; the lock re-applies
  as soon as the dashboard viewer is the visible surface again.
- The bundle's `orientation` hint is unchanged: it remains the dashboard's **recorded
  orientation** (export still writes the Baseline hint as today, `decoder/.../Export.kt:228`),
  deciding which orientation the document layout belongs to and the frame-aspect fallback
  when `viewport.aspect` is absent. It is never shown or edited as a per-entry lock.

### Per-orientation layouts

- Every dashboard entry has two **orientation layouts** — its portrait layout and its
  landscape layout. Each layout is an optional phone-side frame-aspect override plus one
  normalized rect (position + size; gauge scale) per instance on every page. Pages, gauge
  documents, bindings, groups/thresholds, instance overrides and page backgrounds stay
  shared.
- **Document layout**: the layout held in `dash.json` and carried in exports. It belongs
  to the dashboard's recorded orientation: bundle `orientation` hint when
  `portrait`/`landscape`; when `sensor` (or absent), the shape of the document frame aspect
  (`>= 1` → landscape, `< 1` → portrait; landscape default). Edits in that orientation
  write `dash.json` (and the document layout's existing phone-side frame-aspect override).
- **Alternate layout**: phone-side only, for the other orientation. Stored durably with
  the entry's documents (a file under the entry directory via `AtomicWrite`, not just the
  disposable library index, so an index rebuild keeps it). Does not travel in exports; an
  export writes only the document layout with the Baseline's recorded orientation hint.
- **Frame aspect defaults**: the document layout's default is Baseline `viewport.aspect`
  when positive/finite, else the recorded-orientation fallback (`9:19.5` portrait,
  `19.5:9` otherwise); the phone override applies per orientation layout and resets to the
  default. The alternate layout's default is the **reciprocal** of the document layout's
  baseline frame aspect (same device rotated; 19.5:9 ↔ 9:19.5); its override resets to
  that default. The More sheet's Frame aspect row edits the frame aspect of the orientation
  layout currently shown.
- **Unedited alternate = today's fit view**: until the alternate layout is first edited,
  the dashboard in that orientation shows the document layout uniformly fit/letterboxed
  exactly as today.
- **First-edit seed (fit-copy in reciprocal frame)**: the first edit in the alternate
  orientation creates the alternate layout with frame aspect = reciprocal of the document
  layout's baseline frame aspect and maps every instance rect through the uniform fit of
  the document frame into that frame — gauge pixel shapes preserved exactly, occupying the
  centred strip; the user then rearranges freely.
- **Automatic application**: on the dashboard screen the shown orientation layout always
  matches the window orientation (portrait window → portrait layout; landscape window →
  landscape layout). With the setting on Sensor the window follows the device and the
  layout switches automatically; with Portrait/Landscape the window is locked and that
  orientation's layout shows.
- **Place / delete**: Place adds the gauge to the shared documents; the new instance gets
  a frame-centre, grid-snapped rect in the layout being edited and a frame-centre,
  grid-snapped rect in the other orientation's layout (when that layout is already stored;
  a still-unedited alternate keeps normal fit-seed behaviour). Deleting an instance/gauge
  removes it from the shared documents (both layouts).
- **Re-import / copy / conversion**: the alternate layout is treated as an edit —
  KeepEdits keeps it; Adopt discards it (back to unedited fit fallback); KeepBoth's new
  entry starts without one; Duplicate and definition conversion copy it. Document-layout
  edits live in `dash.json` and follow existing re-import/conversion rules; existing
  phone-side frame-aspect override survival rules stay.
- Thumbnails render the document layout (recorded orientation + its frame aspect) as
  today; library row metadata (`ShellLogic.kt:106-116`) is unchanged (no orientation
  shown).

### Edit mode: target, window and separate sessions

- Edit mode releases the viewing lock to the sensor. Entering edit mode opens an edit
  session for the orientation layout of the window's current orientation.
- **Switching target**: rotating the phone (sensor, system auto-rotate on) changes the
  target to the new window orientation. The explicit **Portrait | Landscape** target
  control in the expanded Edit bubble panel switches target directly and turns the window
  to that orientation (`requestedOrientation` = that orientation while that target is
  selected, even when system auto-rotate is off or the viewing lock said otherwise).
  Leaving edit mode re-applies the global setting for the viewer.
- **Separate sessions**: each orientation layout is edited in its own edit session — own
  buffer, own 100-step history (cleared on switch), own save/discard. Switching target with
  unsaved edits prompts **Save / Discard / Stay**: Save commits this orientation's layout
  then switches; Discard drops this session's edits then switches; Stay cancels the switch
  — the target stays as it was and the window turns back to the current target's
  orientation if it had rotated. Leaving edit mode (Done/Back) with a dirty buffer keeps
  the existing Save / Discard / Stay exit warning.
- **Save / recovery**: Save commits atomically (document edits and/or alternate layout
  file through `AtomicWrite`); the recovery draft mirrors the active session including
  which orientation layout it edits and restores it across recreate or process death.
- **Reset to baseline**: resets the current orientation's layout only — document layout →
  Baseline's layout and clears that orientation's frame-aspect override; alternate layout
  → back to the unedited fit-copy state and clears its override. The other orientation's
  saved layout is untouched. Reset is an ordinary undo step within the session until Save.
- Undo/redo, grid overlay, align commands, aspect modes, gauge editor, groups and
  backgrounds work unchanged within the current orientation layout.

### Verification bar

- Pure seams: every orientation/layout decision (setting cycle/labels,
  requestedOrientation mapping, recorded-orientation ownership, reciprocal frame seed and
  fit-copy math, layout selection, target-switch decisions, reset scope, dual placement,
  re-import/copy rules, storage durability, recovery draft) is extracted into pure
  functions pinned by decoder/app JVM tests; host changes get pins in
  `tools/verify-host.mjs`.
- Multi-agent reviews: two-axis code review (Standards + Spec) plus dedicated
  portrait/landscape layout audits by subagents; findings fixed by fresh implementers and
  re-gated (Ticket D).
- On-phone manual checklist recorded passing on the driving dev's device before closing
  (Ticket D).
- No new test dependencies (no Robolectric, Compose UI tests, instrumentation or
  emulator); CI stays as-is.
- Forced gates: `.\gradlew :decoder:test :app:testDebugUnitTest :app:assembleDebug --rerun-tasks --console=plain`
  and `node tools\verify-host.mjs`; DEX methods under 256 registers; no push or tag without
  explicit instruction; every APK delivered to the Drive folder per the runbook.

## Docs updated (on main)

- `GLOSSARY.md`: **Orientation setting**, **Orientation layout**, **Recorded orientation**,
  **Document layout**, **Alternate layout**; rewritten **Page frame**, **Frame aspect**,
  **Edit session**, **Recovery draft**, **History**, **Edit bubble**, **More sheet**,
  **Palette window**.
- `docs/adr/0010-orientation-layouts-and-global-orientation-setting.md`.
- Amendment notes in `docs/adr/0005-the-page-is-a-fixed-canvas.md` (two page frames per
  dashboard, per-layout frame aspect, alternate phone-side) and
  `docs/adr/0006-the-palette-is-a-dedicated-window.md` (unlocked palette, portrait stack).
- `docs/spec/bundle-v2.md`: `viewport.aspect` (document layout frame), `orientation`
  (recorded orientation, not the phone's setting), re-import setting wording.
- `AGENTS.md` trackers pointer, `README.md` Decisions list.

## Code map (current `main` at `e36937d` + docs commit, before implementation)

Paths are repo-relative; `app/` = `app/src/main/kotlin/dev/gyattodash/app/`,
`decoder/` = `decoder/src/main/kotlin/dev/gyattodash/decoder/`, assets =
`app/src/main/assets/`.

### Manifest and orientation control

- `app/src/main/AndroidManifest.xml:67-106`: `MainActivity` (`:67-77`, configChanges
  `orientation|screenSize|screenLayout|keyboardHidden|uiMode` `:69`, `adjustResize` `:71`,
  no `screenOrientation`), `PreviewActivity` (`:81-86`), `PaletteWindowActivity`
  (`:91-97`, **`sensorLandscape` `:94`**), `AuthoringActivity` (`:101-106`). Rotation never
  recreates any Activity; `fontScale` is deliberately not in configChanges.
- Only orientation write: `app/MainActivity.kt:1688-1696` — `shownEntry = activeStaged?.entry ?: open`;
  `landscape → SCREEN_ORIENTATION_LANDSCAPE`, `portrait → PORTRAIT`, else `UNSPECIFIED`.
  Callback `onOrientation` `MainActivity.kt:1577-1582`; `DashboardScreen.kt:794-810`;
  More sheet row `ui/ChromeBar.kt:343-350`; `orientationLabel` `:684-688`,
  `nextOrientation` `:702-706`.
- No `LocalConfiguration`, `isLandscape`, `BoxWithConstraints`, `WindowSizeClass`,
  `onConfigurationChanged` or `OrientationEventListener` anywhere in app/decoder. Sensors
  are compass/G-meter only (`app/sensors/DeviceSensors.kt:29-148`, `app/sensors/SensorMath.kt:22-105`,
  `app/ui/DashboardScreen.kt:516-543, 2672-2684`).
- `app/ui/EdgeToEdge.kt:18-31` `enableGyattEdgeToEdge` (decor-fits off).

### Per-entry metadata, frame aspect, host

- `app/Library.kt:43-58` `LibraryEntry` (`orientation` `:50-51`, `aspect` `:58`);
  `setOrientation` `:898-910`; `setAspect` `:537-549`; `baselineAspect`/`frameAspect`
  `:503-529`; thumbnail fingerprint `:1831-1852`; create/stage/accept/convert/duplicate/reimport/rebuild
  paths (`:570-689`, `:779-832`, `:985-1022`, `:1964-2102`, `:2150-2202`).
  `LibraryStoreTest.kt` orientation pins: `:71-72`, `:149-165`, `:207-250`, `:353`,
  `:494-533`, `:964-994`, `:1124-1158`; `DashboardAuthoringStoreTest.kt:125,136,147,199-216`;
  `DashboardChromeTest.kt:38-46`; `DefinitionLinkTest.kt:264`.
- Decoder: `Frames.kt:24-27, 33-34, 49-50` (`LANDSCAPE`/`PORTRAIT`/`derive`/`resolve`);
  `Documents.kt:2018-2036` `frameAspect`; staged defaults `:680-728` (`:698`); create
  `:506-555`; converted `:562-609`; `Bundle.kt:82, 155-156, 183`; `PastedDashboards.kt:27-28, 61, 311-321`;
  `Export.kt:228`; `FrameTest.kt:103-165`; `StagedPasteTest.kt:102-160`.
- `app/FrameAspect.kt:21-77` presets/labels/parser (`FrameAspectTest.kt`);
  `ui/ChromeBar.kt:363-370` Frame aspect row, `:526-594` `FrameAspectDialog`;
  `ui/GaugeSurface.kt:89-96, 185-187` pins aspect to the host.
- `assets/host.js`: `DEFAULT_ASPECT` `:55-59`; `bundleAspect` `:120-130`; `pageFrame`
  `:482-491` (always fit, centred, letterboxed); `applyLayout` `:648-676`; `resizeAll`
  `:678-686`; `publishFrame`/`publishInstances` `:889-939`; `window.resize → applyLayout`
  `:1389`; `setAspect` `:1459-1465`; swipe-to-reveal chrome `:1359-1387`.
  `assets/preview.js:282-317, 410` percent sizing + resize listener; `host.html`,
  `preview.html`.

### Edit mode, sessions, recovery

- `app/ui/DashboardScreen.kt` `DashboardState` `:1129-1235`; saveables `:1759-1782`;
  `DashboardWindowEffects` `:2626-2670`; `DashboardChromeHost` `:1939-2010`;
  `DashboardEditorHost`/`GaugeEditorSheet` call `:2354`; `DashboardEditBubbleLayer`
  `:1887-1937`; `DashboardStagedPreview` `:2061-2159`.
- `app/ui/DashboardSession.kt:29-128` (saveable flags/`Saver`); `EditMode.kt` overlay,
  `UnsavedChangesDialog` `:716-746`, `ChannelPicker` `:785-1012`; `EditBubble.kt`
  `BubbleSpot` `:73-99`, `clampTo` `:173-175`, `panelSize` `:254`, `:318-334`, panel
  `:520-656`; `EditGeometry.kt` (pure gestures/frame mapping/align/aspect modes).
- `decoder/.../EditSession.kt` (buffered session + history, recovery draft
  `session-draft.json`), `AtomicWrite.kt`; `EditSessionTest.kt` (28), `EditGeometryTest.kt` (31),
  `EditBubbleTest.kt` (11), `DashboardSessionTest.kt` (11), `OverridesTest.kt` (5).

### Palette, preview, authoring

- `app/PaletteWindowActivity.kt:28-71`, `PaletteWindowSession.expansion` `:54-62`;
  `app/ui/PaletteWindow.kt`: Row split `:388-399` (`weight(0.4f)` / `weight(0.6f)`),
  divider `:647-652`, preview pane `:654-862`, `+` popup `:404-499`, actions sheet
  `:1296-1379`, paste/delete/name dialogs `:1411-1552`; `PaletteTransientEditor.kt:33-111`;
  `PreviewWebView.kt:128-176, 274-285`; decoder `PaletteWindow.kt:53-277`.
- `app/PreviewActivity.kt:106-209, 322-568`; `app/StagedPreviewHost.kt:58-327`;
  `app/PasteDashboardScreen.kt:88-451`; `app/AuthoringActivity.kt`, `AuthoringHost.kt`,
  `AuthoringHome.kt`, `AuthoringChatScreen.kt`, `AuthoringChatAutoScroll.kt`,
  `DesignCardUi.kt`, `DesignCardController.kt`, `DesignPreviewLogic.kt`.

### Settings, Definitions, Conversion

- `app/Settings.kt:18-52, 61-107`; `app/ui/SettingsEntry.kt:126-992` (SettingsScreen,
  scrolling column `:228-240`, Appearance card `:664-707`, crash viewer
  `heightIn(max = 200.dp)` `:921`); `SettingsStoreTest.kt` (13).
- `app/ui/DefinitionsFlow.kt:545-716`; `DefinitionsScreen.kt:68-639`;
  `AddDefinitionsScreen.kt:35-147`; `DefinitionDetailSheet.kt:47-350`;
  `DefinitionPackageUi.kt:31-166`; `ImportConfirmSheet.kt:59-215`;
  `DefinitionWizard.kt:113-771, 869-1501`; `DefinitionWizardOpenUi.kt:35-460`;
  `DefinitionConversionUi.kt:56-317`; `ConversionWizard.kt:94-1343`; `ConversionSheet.kt:53-105`;
  `DefinitionConversionStore.kt`/`ConversionWizardState.kt`.

### Verification surfaces and environment

- `app/src/test`: 53 files, 439 JUnit 4 tests, pure JVM at extracted seams (no Compose,
  Robolectric or Android runtime). `decoder/src/test`: 44 files, 475 JUnit 5 tests.
- `tools/verify-host.mjs` (1,369 lines, Node `vm` harness over `gauge-core.js`/`host.js`/
  `preview.js`; pins include preview `#gauge` 86%×58% of `#stage`, 0×0 retry resize and
  window-resize re-layout, always-fit letterbox on a 4:3 stage vs the 19.5:9 fixture).
- CI `.github/workflows/ci.yml`: `:decoder:test`; `:app:assembleDebug`,
  `node --check app/src/main/assets/host.js`, `node tools/verify-host.mjs` (app unit tests
  are local gate only, not CI).
- Toolchain: AGP 8.7.3, Gradle 8.9, Kotlin 2.0.21, Compose BOM 2024.10.01, minSdk 26,
  targetSdk/compileSdk 35, versionName 0.18.0 / versionCode 65. JDK 21 at
  `%USERPROFILE%\.gydash-tools\jdk-21`; Android SDK from `local.properties`
  (`C:\Users\SPTuner\.gydash-tools\android-sdk`: `platforms;android-35`,
  `build-tools;35.0.0`, `platform-tools` adb, `cmdline-tools`; **no emulator, system
  images or AVDs**; no device attached); Node v26.14.0. No Compose UI tests, screenshot
  tests or instrumentation tests exist.

## Interface audit — landscape & portrait findings (Ticket C fix list)

Measured by read-only audit agents on the baseline above. Reference phone CSS viewport
411 × 891 dp portrait / 891 × 411 dp landscape (`docs/spec/devices.md`); "~360 dp tall" is
a common 1080×2400 phone in landscape. Re-check every item on the fixed tree.

### Cross-cutting

- All four Activities handle `configChanges` in place (no recreation); `enableGyattEdgeToEdge`
  turns decor-fits off, so `adjustResize` does not shrink the window — only views that
  consume IME insets (`imePadding`, `ModalBottomSheet`, `Scaffold` bottom bars) move.
- Material 3 `ModalBottomSheet` (all `AppBottomSheet` sheets) applies `imePadding()` itself
  and caps width at 640 dp, centred in landscape. `AppBottomSheet` (`ui/AppBottomSheet.kt:300-363`)
  does **not** scroll its content; short sheets are as tall as their content allows and
  full-height children use `fillMaxHeight()`.
- Material 3 `AlertDialog`'s text slot does **not** scroll — long text or a keyboard inside
  a plain dialog clips the text slot while the buttons stay put.
- No width/height/layout branching exists anywhere today; only the palette manifest lock
  and `MainActivity.requestedOrientation`.
- `DashboardWindowEffects` (`ui/DashboardScreen.kt:2647-2656`) computes top safe inset only;
  a landscape side cutout is ignored by chrome overlays.

### Shell, Settings, Definitions, conversion

1. **Library row action sheet** (`ui/LibraryScreen.kt:351-426, 572-593`): non-scrolling
   column (~370-385 dp: title + 5 rows) inside `AppBottomSheet`; call-site content is not
   wrapped in `verticalScroll` → "Delete" clips in landscape. Add scroll.
2. **`ReimportDialog`** (`ui/LibraryScreen.kt:722-770, 773-796`): plain `AlertDialog` with
   non-scrollable column of 3 radio options with multi-line details (~400-460 dp total) →
   options/buttons clip in landscape. Make it scrollable/bounded.
3. **Library `EmptyState`** (`ui/LibraryScreen.kt:861-905`): centred non-scrolling column
   (~220-260 dp) in the ~120-180 dp left after TopAppBar + search field + bars in landscape
   → icon / "Import a bundle" clipped. `SearchEmptyState` (`:908-923`) same pattern. Make
   scrollable/compact.
4. **`CrashBanner`** (`ui/LibraryScreen.kt:442-465`): text has no `maxLines` (first 6 lines
   + header from `MainActivity.kt:380-381`), several wrapped lines in landscape. Bound it.
5. **Export failed dialog** (`ui/LibraryScreen.kt:173-187`): long message text slot not
   scrollable.
6. **`RenameDialog`** (`ui/LibraryScreen.kt:804-858`): `OutlinedTextField` inside plain
   `AlertDialog`, no scroll/`imePadding`; landscape + IME squeezes it.
7. **SettingsScreen** (`ui/SettingsEntry.kt:228-240`): structurally responsive (one
   scrolling column with `imePadding`, `FlowRow`s); the crash viewer's `heightIn(max = 200.dp)`
   (`:921`) nearly fills a landscape viewport and has its own nested scroll (usable; note
   only). The new Orientation chip row (Ticket A) lands in the Appearance card (`:664-707`).
8. **`DefinitionDetailSheet`** (`ui/DefinitionDetailSheet.kt:230-249, 341-350`):
   delete-warning text joins all linked dashboard names, plain non-scrolling dialog text;
   edit-name dialog has the IME caveat. Body of the sheet itself scrolls.
9. **`DefinitionRow` badges** (`ui/DefinitionsScreen.kt:542-553`): plain `Row` of badges
   without wrapping/FlowRow → overflow risk on narrow portrait widths (long provenance
   label).
10. **`ConversionWizardStatus` error state** (`ui/ConversionWizard.kt:334-381`): centred
    non-scrolling column; multi-line error can push "Not now" off in landscape.
11. **`ConversionChannelPicker` + IME in landscape** (`ui/ConversionWizard.kt:1245-1343`
    with `imePadding` at `:267`): TopAppBar (~64 dp) + search field (~64 dp) consume almost
    all space left after IME (~120-170 dp) → results list reduced to a sliver.
12. **`WizardAutoMatchedSection` expanded rows** (`ui/ConversionWizard.kt:1215-1238`):
    plain Rows without weight/wrap → long channel names clip in portrait.
13. **`ConnectedMismatchDialog`** (`ui/DefinitionsScreen.kt:588-639`): signature text
    unbounded wrap; short in practice, scroll if long.
14. **Unmapped-channels banner** (`ui/DefinitionConversionUi.kt:191-272`): fixed
    `padding(top = 56.dp)`, non-scrollable column, body joins every unmapped channel name
    into one paragraph → can consume most of a landscape viewport and push "Dismiss" below
    the fold. Constrain/scroll/limit lines.
15. **DefinitionWizard / ConversionChannelPage**: structurally sound (outer `safeDrawing` +
    `imePadding`, zeroed TopAppBar insets, scrollable step body, pinned bottom action bar),
    but header-heavy (~100-110 dp progress headers) on ~180-260 dp landscape viewports —
    many scroll screens to reach gating controls. Verify usability; consider compacting
    headers in landscape.

### Dashboard chrome, editors, palette, preview, authoring

16. **Staged whole-dashboard preview** (`StagedPreviewHost.kt:123-173, 198-278`,
    `DashboardScreen.kt:2061-2159`): header (TopAppBar + status inset + TabRow ≈ 136-144 dp)
    + bottom card (name field + warnings + Accept/Discard ≈ 218-250 dp) exceed a 360 dp-tall
    landscape window → card's last child (Discard/Accept) clipped with no scroll, and the
    Rendered preview is covered (~0-10 dp visible). The card has no `imePadding`, so the
    keyboard covers the name field and buttons in **both** orientations. Read-only variant
    (~100-140 dp card) fits; Code tab paints over the card (switch back to Rendered to act).
17. **PreviewActivity** (`PreviewActivity.kt:322-506`): non-scrolling column; landscape
    confirm mode leaves the preview/Code surface ~30-45 dp (gauge ~20 dp tall) after name
    field + TabRow + bars; with IME the non-weight children exceed the space, the preview
    collapses to 0 and lower children clip behind the bottom bar. Read-only landscape gets
    ~110-125 dp. Portrait fine.
18. **AuthoringChatScreen** (`AuthoringChatScreen.kt:1023-1033, 1142-1260`): landscape
    with IME (~180-200 dp) leaves the Column ~74 dp; `PendingPhotoStrip` (~64 dp) +
    composer (72-170 dp) are measured before the `weight(1f)` transcript → composer clipped
    to ~10 dp with photos, transcript ~0-2 dp without them; multi-line input clips the
    composer. Usable without keyboard (~120-190 dp transcript).
19. **GaugeEditorSheet** (`ui/GaugeEditor.kt:288-368`): fixed header (~54-100 dp) + jump
    chips (~52 dp) leave the `LazyColumn` ~10-60 dp inside a ~160-180 dp IME-reduced sheet
    in landscape (0 dp with a 2-line name / large font). Without keyboard ~210-260 dp
    (usable). Same sheet is the palette's transient editor (forced-landscape palette today).
20. **AlertDialogs clipped with IME in landscape**: `FrameAspectDialog` custom ratio field
    (`ui/ChromeBar.kt:526-594`), `ColourPickerDialog` hex field + "Reset to default"
    (`ui/GaugeEditor.kt:1591-1687`), `GaugeNameDialog` (`ui/PaletteWindow.kt:1491-1552`);
    borderline long-text dialogs: `LinkFailureDialog` (`ui/StatusSurfaces.kt:57-82`),
    `BluetoothRationaleDialog`/`BluetoothSlowerWarningDialog`/`BluetoothPickerDialog`
    (`ui/BluetoothLink.kt:40-165`), `GaugePasteDialog` (`ui/PaletteWindow.kt:1411-1484`,
    body scrolls but gets ~30-50 dp with IME).
21. **Expanded Edit bubble panel** (`ui/EditBubble.kt:173-175, 254, 318-334, 520-656`):
    non-scrolling column (~313 dp without note, ~345 dp with the restored-draft note;
    more at large font) — when taller than the window, `clampTo` pins it at the top margin
    and it overflows the bottom, losing "Add gauge". Make it scrollable/compact; Ticket B
    adds the Portrait | Landscape target row here.
22. **`DesignCardActionSheet`** (`DesignCardUi.kt:126-188`): non-scrolling column
    (~312-336 dp + insets + 52 dp close row) → "Share" clips at 360 dp landscape.
23. **`DesignSaveToLibrarySheet` double inset** (`DesignCardUi.kt:190-303`, line 219):
    inner `windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))` inside
    `ModalBottomSheet`'s own `imePadding()` + `AppBottomSheet` bottom inset pushes content
    by ~2× IME — remove the duplicate.
24. **`PasteDashboardScreen`** (`PasteDashboardScreen.kt:176-448`): non-weight content
    (intro + buttons + error + validated banner) ~228 dp of ~248 dp in landscape leaves the
    editor/Preview ~20 dp; with IME the editor collapses to 0. Landscape + IME need a
    workable editor + reachable Continue/Preview.
25. **`ChannelPicker` with IME in landscape** (`ui/EditMode.kt:785-1012`): search field +
    TopAppBar leave the list ~20-30 dp (scrollable, one-row sliver).
26. **Palette window portrait** (`ui/PaletteWindow.kt:388-393, 395-399, 655-659`; manifest
    `:94`): no portrait layout exists (forced `sensorLandscape`); the fixed 0.4/0.6 Row in
    portrait would give ~144-165 dp catalogue / ~216-247 dp preview columns. Ticket C
    builds the portrait stack (preview pane + Edit/Place above the scrolling catalogue);
    `PreviewGaugeSurface` already re-fits on container resize. Landscape stays the split.
27. **`PageBackgroundSheet`** (`ui/PageBackground.kt:172-429`): fixed 150 dp preview +
    fixed header/footer leave ~30-60 dp body when the hex field is focused in landscape
    (scrolls; verify). `GroupEditorSheet` and `PaletteActionsSheet` are scroll-safe;
    `MoreSheetContent` scrolls (safe).
28. **Dashboard chrome bar / status strips**: chrome is ~100-135 dp (+ top inset) overlay
    revealed by swipe-down and auto-hides (deliberate; ~top third of landscape); horizontal
    cutout insets ignored (`DashboardScreen.kt:2647-2656`). Edit readout chip is
    TopCenter with 12 dp padding.

### Already responsive (facts to preserve)

- `host.js` dashboard geometry: fit/letterbox from live `#stage` size; `resize` →
  `applyLayout` → republish `frame` + `instances`; Compose edit overlay/selection/handles
  and the Edit bubble's fractional spot follow rotation and frame-aspect changes.
- `preview.js` percent sizing + `window.resize` listener; `PreviewPageLoader` waits for
  non-zero measured size.
- Scrollable sheets/dialogs already safe in landscape: `MoreSheetContent`,
  `NewDashboardSheet`, `DefinitionDetailSheet` body, `ImportConfirmSheet`,
  `DirectPackageCandidatesSheet`, `WizardCandidateSheet`, `PaletteActionsSheet`,
  `GaugePasteDialog` body, `DesignSaveToLibrarySheet` (apart from item 23),
  `GroupEditorSheet` body, `PageBackgroundSheet` body, "Revise existing…" dialog,
  `ConversionSummaryDialog`, `PreviewCodePane`, `AuthoringHome` history, chat transcript,
  wizard frames with pinned bottom bars, `PaletteWindow` catalogue column.
- `SettingsScreen` body scrolls with `imePadding`; Library list is a `LazyColumn` with
  ellipsized single-line text.

## Constraints and environment

- Read `AGENTS.md` first: Material 3 / Material You, curated Material Symbols drawables,
  no BOM/KGP upgrade, worktrees, claim first (`gh issue edit <n> --add-assignee '@me'`),
  scope mandate in subagent prompts ("this issue ONLY: when done, comment, report, and
  stop."), driving session verifies and merges, HITL never delegated, same-surface work
  sequential, `gh` always `-R Scotty-Pierce117/Gyatt-O-Dash`.
- No push and no tag without explicit instruction. Commit locally; deliver APK to
  `C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash` (`SHA256SUMS.txt`, `INSTALL.md`) only
  when a build/delivery is requested.
- Gates (forced, from the working tree):
  ```powershell
  $env:JAVA_HOME = "$env:USERPROFILE\.gydash-tools\jdk-21"
  .\gradlew :decoder:test :app:testDebugUnitTest :app:assembleDebug --rerun-tasks --console=plain
  node tools\verify-host.mjs
  ```
- DEX sanity: every app method under 256 registers. Tests belong at pure seams (no
  implementation-coupled Composable tests; no new test dependencies).
- Worktrees: `git -C C:\Users\SPTuner\Documents\Projects\Gyatt-O-Dash worktree add -b
  <branch> C:\Users\SPTuner\Documents\Projects\Gyatt-O-Dash-worktrees\<name> <base>` and
  copy `local.properties` into it. Windows long paths can make `git worktree remove`
  fail; remove the directory with `cmd /c rmdir /s /q` / PowerShell `\\?\` prefix, then
  `git worktree prune`.
- `docs/research/` in the main checkout is untracked local reference (leave untracked).

## Suggested execution order

1. Create an integration worktree/branch from `main` (e.g. `feature/orientation-layouts`).
2. Implement **Ticket A (#113)** in a fresh implementer worktree via a sub-agent (pinned
   model `opencode-go/deepseek-v4.1-flash`, tdd skill, "implement issue #113 ONLY:
   comment, report, stop"). Gate, merge fast-forward, re-gate the merged tree.
3. Implement **Ticket B (#114)** the same way from the merged tip (overlaps
   `MainActivity`, `DashboardScreen`, `ChromeBar`, `Library`, `host.js`), gate, merge,
   re-gate.
4. Implement **Ticket C (#115)** in a fresh worktree (touches many Compose files including
   Edit bubble, palette, previews, chat, sheets/dialogs), gate, merge, re-gate.
5. **Ticket D (#116)**: two-axis code review (Standards + Spec) on the integration diff
   by subagents; fix findings with fresh implementers; dedicated portrait/landscape layout
   audits (shell/settings and editors/palette/authoring families) by parallel read-only
   subagents; fix findings; re-gate; run the on-phone manual checklist with the driving
   dev; deliver the APK when asked; close tickets and spec.
6. Keep `GLOSSARY.md`, ADR 0010 and the amendment notes accurate if implementation wording
   needs a tweak.

## Prompt for the new session

Paste this into a fresh session (working directory may be the LibreTune repo; the
Gyatt-O-Dash repo lives at `C:\Users\SPTuner\Documents\Projects\Gyatt-O-Dash`):

```text
Continue work on Gyatt-O-Dash at C:\Users\SPTuner\Documents\Projects\Gyatt-O-Dash (repo Scotty-Pierce117/Gyatt-O-Dash; always pass -R to gh).

Read, in this order: AGENTS.md, docs/handoff/orientation-layouts.md, GLOSSARY.md, docs/adr/0010-orientation-layouts-and-global-orientation-setting.md (plus the amendment notes in ADRs 0005 and 0006), then `gh issue view 112 -R Scotty-Pierce117/Gyatt-O-Dash --comments` and tickets 113-116.

The design for the global orientation setting, sensor-driven rotation and per-orientation dashboard layouts is settled and documented; no code has been written yet. Start implementing from main:
1. Create an integration branch/worktree for feature/orientation-layouts (main is the baseline).
2. Implement Ticket A (#113) in its own worktree via a sub-agent (model opencode-go/deepseek-v4.1-flash#high, tdd skill, implement issue #113 ONLY: comment, report, stop). Merge it fast-forward into the integration branch and run the forced gates on the merged tree.
3. Then Tickets B (#114), C (#115) and D (#116) in dependency order as the tickets state, each in a fresh worktree, merged and gated on the integration branch.
4. In Ticket D run the two-axis code review (Standards + Spec), fix findings with fresh implementers, run the dedicated portrait/landscape layout audits by parallel subagents, fix findings, re-gate, and run the on-phone checklist with the driving dev.
5. Deliver the APK to C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash (SHA256SUMS.txt + INSTALL.md) when a build is requested; close the tickets and Spec #112.

Rules: no push and no tag without explicit instruction; every APK must be delivered to that Drive folder; Material 3 / Material You and curated Material Symbols drawables; no BOM/KGP upgrade; DEX methods under 256 registers; tests at pure seams, no new test dependencies; forced gates `:decoder:test :app:testDebugUnitTest :app:assembleDebug --rerun-tasks --console=plain` and `node tools\verify-host.mjs`; sub-agent prompts must mandate the single issue and stop.
```
