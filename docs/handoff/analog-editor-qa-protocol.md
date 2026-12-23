# Emulator QA protocol — Gyatt-O-Dash analog gauge editor (0.23.3)

Shared brief for the fresh-per-element QA agents. One agent owns **one
customizable analog gauge element** and verifies it in **both Basic and
Advanced gauge-editor modes** on the Android emulator. Agents run one at a time
because they share one emulator.

## Repo and build under test (read-only for QA agents — do NOT edit repo files)

- Branch: `feature/analog-customization`, version **0.23.3** (versionCode 83,
  commit `9fc7fdc`; QA docs/tooling added after that commit on the same branch).
- Source of truth for expected behavior:
  - `docs/adr/0012-basic-and-advanced-gauge-editor-modes.md`
  - `GLOSSARY.md` entries **Basic mode**, **Advanced mode**, **Gauge editor**
  - `app/src/main/kotlin/dev/gyattodash/app/ui/Analog*` section/control files
  - `app/src/main/kotlin/dev/gyattodash/app/ui/GaugeEditorSurface.kt` (mode/section wiring)
  - `decoder/src/main/kotlin/dev/gyattodash/decoder/AnalogEdits.kt` (field paths, validation, reset helpers)
  - Unit tests under `app/src/test/.../Analog*Test.kt` and `decoder/src/test/.../Analog*Test.kt`.
- Do not run Gradle builds inside element QA runs. Do not modify any repo file.
  Temp scripts may go in a scratch folder such as
  `%TEMP%\opencode\qa-<element>`.

## Emulator

- Android emulator `emulator-5554` (AVD `gydash_api35`: Pixel 6, Android 15 /
  API 35, `google_apis` x86_64, 1080x2400, 420 dpi, portrait).
- adb: `%USERPROFILE%\.gydash-tools\android-sdk\platform-tools\adb.exe` (or
  `$env:ADB` if set).
- Installed app: `dev.gyattodash.app` version 0.23.3, debug build (`run-as`
  works).
- Fresh state (prepared by the parent before each agent): home screen lists
  `default` (RX-8 Tachometer, renderer `tach` — a curated circular gauge with
  rich analog style) and `Z31_NB` (custom-painter cluster). Factory gauges are
  seeded under `files/gauges/factory/`.
- Clean reset if ever needed:
  `powershell -NoProfile -ExecutionPolicy Bypass -File tools/qa/emulator-ui.ps1 clear`
  (clears app data, relaunches, re-seeds `default` + `Z31_NB` in ~6 s). Do not
  clear mid-test after an edit unless throwing it away is intended.

## UI helper

`powershell -NoProfile -ExecutionPolicy Bypass -File tools/qa/emulator-ui.ps1 <action> ...`

- (no action) / `dump` — list visible UI nodes: center `X,Y`, bounds, class,
  `text='...'`, `desc='...'`.
- `tap X Y`, `longpress X Y`, `swipe X1 Y1 X2 Y2`, `back`, `text <string>`
  (adb input text; use `%s` for spaces), `launch`, `clear`.
- `draft [entry]` — prints `session-draft.json` for that entry (default `default`).

Always `dump` after navigation and use the printed centers instead of assuming
old coordinates; the recipe below is the verified starting path at 1080x2400.

## Verified navigation recipe (fresh app, portrait)

1. Home: tap `default` row (≈378,366), wait ~3 s for the dashboard WebView.
2. Reveal chrome: swipe down (540,300) → (540,1300), wait ~0.7 s.
3. Tap `Edit layout` (≈804,224), wait ~1.5–2 s.
4. Tap `Edit controls` edit-bubble handle (≈986,1996), wait ~0.8 s.
5. Tap the gauge at (≈540,1100), wait ~0.8 s. Bubble header reads
   `Editing RX-8 Tachometer`.
6. Tap `Gauge actions` (≈598,1562), wait, tap `Attributes` (≈448,1473), wait ~2 s.
7. The **gauge editor** opens in **Basic mode** (`RX-8 Tachometer` title,
   preview WebView + Pause/Restart/Step, section chips row).

Editor coordinates / controls:

- Top bar: Back (≈74,196), title/subtitle, overflow `Gauge editor actions`
  (≈854,196), Done (≈992,196).
- Mode switch lives in the `Gauge editor actions` overflow: tap (854,196); the
  menu shows `Edit with AI` (≈792,344) and `Advanced` (≈685,470) when Basic, or
  `Basic` when Advanced. The label names the destination mode.
- Section chips are a horizontally scrolling `LazyRow` around y≈974 (first chip
  ≈189,974; chips are `Binding`, `Response`, `Thresholds`, `Group`, then in
  Advanced `Colours`, `Geometry`, `Face`, `Scale`, `Text`, `Zones`, `Needle`,
  `Palette` — wording comes from `GaugeEditorSection.chipTitle`). Swipe the chip
  row left `swipe 900 974 200 974` to reveal later chips, then tap the chip.
  The right chevron labelled `More sections` is only an overflow cue — it is
  not a button.
- Vertical scrolling: swipe inside the content e.g.
  `swipe 540 2050 540 900` (down) / `swipe 540 900 540 2050` (up). The bottom
  28–40 px are close to the gesture bar.
- Numeric fields: tap the `EditText` center from a dump, `text <value>`, wait
  ~700–900 ms (500 ms debounce), then close the IME with `back` (keyevent 4
  while the keyboard is open closes only the keyboard; verify the editor stayed
  open). To clear a field: tap it, move to end
  (`adb shell input keyevent 123`), send enough `adb shell input keyevent 67`
  (DEL) keys. Check keyboard state with
  `adb shell dumpsys input_method | Select-String mInputShown`.
- Enum/toggle controls are Material 3 `FilterChip` text labels (`Default`, `On`,
  `Off`, `Round`, `Partial`, `Linear`, `Log`, `Custom`, …): tap the label center.
- Colour rows (`<Name>` + current value + `Change`): tap the row → colour dialog
  with swatches / custom input → pick or cancel. Verify the chosen colour writes
  the owned key (usually `style.palette.<token>`).
- Collapsible sub-groups are rows with title text + info icon; tap the title to
  expand/collapse. `desc` reads `"<title>, collapsed|expanded"`.
- Image pickers (`Choose…`/`Replace…`/`Remove`) open the system DocumentsUI
  picker. To test an actual pick, push a PNG to `/sdcard/Download/qa.png` first
  (generate 64×64 via PowerShell `System.Drawing`), then choose it in
  DocumentsUI; otherwise verify the picker opens and Back cancels.
- `Reset section` sits at the end of each analog section; `Reset value
  transform`, `Reset response primitives`, `Add marker`, `Add ring`, `Add inner
  trim ring`, `Add tail`, `Add peak/min style`, etc. are inside their sections
  or sub-groups.

## Entering Basic vs Advanced and checking visibility

- Every editor opening starts in **Basic mode** (ADR 0012): section chips must
  show only the gauge's core sections — `Binding`, `Gauge response`
  (`Response`), `Thresholds`, `Group` (hidden on transient palette copies), plus
  `Palette` actions when available. Look-and-feel sections (`State colours`,
  `Geometry`, `Face & bezel`, `Scale & ticks`, `Labels & text`, `Zones &
  markers`, `Needle & indicator`, plus typography/pictogram on other families)
  and the advanced Binding/Response sub-controls (`Value transform`; `Motion
  primitives` / startup sweep / refresh rate) must be absent.
- Switch to **Advanced mode** via the overflow action and verify the destination
  is `Basic`, the full section list appears for curated circular gauges (`tach`
  here), and the element's controls are present and functional.
- For a non-circular/unknown-renderer gauge the six analog sections must NOT
  appear even in Advanced. The `default` gauge is curated circular; `Z31_NB`
  gauges are custom painters — opening `Z31_NB` uses the same edit-bubble recipe
  (tap `Z31_NB`, reveal chrome, Edit layout, tap a gauge, Gauge actions →
  Attributes). Factory gauges in the palette (`Add gauge`) are another route.
- Basic ↔ Advanced both edit the same document; switching must not discard
  applied edits; the current section is kept if the new mode shows it, else the
  list returns to the top.

## Verifying writes, preview, undo, reset, validation

- **The live edit-session buffer is on disk at**
  `files/dashboards/default/session-draft.json` (entry `default`). Every
  accepted edit is one buffered action and updates this file
  (`serial`/`actions` increment; `gauges[0]` is the RX-8 Tach gauge document;
  `dash` for dashboard/group edits). Read it with:
  `adb shell run-as dev.gyattodash.app cat files/dashboards/default/session-draft.json`
  or `emulator-ui.ps1 draft`. Parse with `ConvertFrom-Json` in PowerShell to
  assert exact field paths/values, removed optional keys and untouched sibling
  keys. The committed gauge file
  (`files/dashboards/default/gauges/01J8DASHRX8TACH00000000000.json`) only
  changes on **Save**, so prefer the draft for verification; do not Save unless
  save behavior is also being verified.
- **Per-control commit**: each accepted control writes one action/one undo step
  (`serial` increments by 1); setting an override to blank/Default removes the
  authored key (and prunes empty parent objects); invalid input shows the
  field/EditorMessage error and leaves the draft **unchanged**. Fields write
  after ~500 ms settle or when focus leaves.
- **Preview**: the editor's live preview WebView (≈[53,296][1029,723],
  `desc='Gauge preview'`) reloads on accepted document changes; Pause/Restart/Step
  controls should stay functional. Check no crash/blank page:
  `adb logcat -d -s AndroidRuntime:E chromium:E` (filter `FATAL EXCEPTION`).
  Optionally capture `adb exec-out screencap -p > file.png` before/after an edit
  to confirm the preview region changes.
- **Reset section**: one action clearing only that section's owned optional keys;
  it must not remove binding/range/thresholds/group/state colours/required data
  or other sections' keys. Verify `serial` increments once and the relevant keys
  vanish.
- **Undo/Redo**: close the editor with top-bar Back (≈74,196) (or Done to commit
  pending); the edit surface is behind it. If the edit bubble is collapsed, tap
  the `Edit controls` handle (≈986,1996) to expand. The bubble header has
  `Undo` and `Redo` icons (labels in dump). Undo/Redo walk the session history
  and the draft updates accordingly.
- **Pending Edit-with-AI draft** pauses writes; **factory** gauges fork on first
  edit; `default` is a bundled dashboard entry (editable, not factory).

## Reporting

Return a concise, evidence-based report:

1. Element + mode coverage (Basic / Advanced).
2. Checklist PASS/FAIL per requirement/control with concrete evidence: UI
   label/observed state, draft field path + value before/after, serial
   increments, error message text.
3. Any bugs/regressions/surprises with exact repro steps, expected vs actual,
   and the likely source file/line if identifiable from the worktree. Do not fix
   code.
4. Anything that could not be verified and why.
