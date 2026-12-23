# Gyatt-O-Dash

An Android editor and viewer for dashboard clusters. It renders **gauges** from
an imported **bundle** or its own documents, decodes live ECU data itself, and
re-exports what it authors.

## Language

**Dashboard**:
A named arrangement of **pages** that a user sees as one cluster.
_Avoid_: gauge set, layout, screen

**Page**:
One screen of a **dashboard**; its **instances** are placed by normalized rectangles.
_Avoid_: tab, section, view

**Page frame**:
The fixed normalized `0..1` canvas a **page** is laid out in for one **orientation
layout**, at that layout's **frame aspect**. The app maps the whole frame to the window,
always scaled uniformly to fit and centred (letterboxed when the aspect differs);
an **instance** is placed in the frame, never in a box derived from its
neighbours.
_Avoid_: content box, bounding box, viewport

**Frame aspect**:
The **page frame**'s width/height, owned per **orientation layout**: the **document
layout**'s defaults to the bundle's recorded aspect (or the **recorded orientation**'s
fallback when none is recorded) and the **alternate layout**'s to its reciprocal; the
phone may override either, and resetting returns it to the default.
_Avoid_: screen ratio, window shape

**Orientation setting**:
The one app-wide choice — Sensor, Portrait or Landscape — shown in Settings → Appearance
and cycled from the **More sheet**; while a dashboard is being viewed it decides whether
the window follows the device or locks to Portrait/Landscape. It applies only to the
dashboard viewer: editing, overlays and every other surface follow the device sensor.
_Avoid_: rotation lock, dashboard orientation, orientation chip, per-dashboard orientation

**Orientation layout**:
One of the two per-dashboard layouts — the **portrait layout** and the **landscape
layout** — each pairing that orientation's **frame aspect** with its own rect for every
**instance** on every **page**; the dashboard automatically shows the layout matching its
current orientation. Pages, gauges, bindings, groups, overrides and backgrounds are
shared by both.
_Avoid_: orientation view, layout variant, per-orientation frame

**Recorded orientation**:
The bundle's `orientation` hint (`landscape`, `portrait` or `sensor`); it names which
orientation layout the **document layout** belongs to (frame shape decides when the hint
is `sensor`) and picks the frame-aspect fallback when the bundle records none. It is not
the phone's **orientation setting**.
_Avoid_: dashboard orientation, default orientation, orientation override

**Document layout**:
The **orientation layout** held by the dashboard's `dash.json` and carried in its export,
belonging to the dashboard's **recorded orientation**; edits made in that orientation
write the document.
_Avoid_: primary layout, main layout, baseline layout

**Alternate layout**:
The phone-side **orientation layout** for the orientation the **document layout** does
not own; until first edited it is the document layout uniformly fitted into the
reciprocal frame, and it never travels in exports.
_Avoid_: secondary layout, fallback layout, phone layout

**Aspect mode**:
The rule a resize follows for one interaction: locked (the **instance**'s w/h
ratio at gesture start), free, width-only or height-only. Every fresh selection
starts locked, a long press on a corner handle cycles the four, and nothing is
persisted.
_Avoid_: lock level, resize constraint

**Grid overlay**:
The rule lines the editor draws over the **page frame** — major every 10% of the
frame, minor every 5% — for the eyes only. Dragging still snaps to the 1% grid
and to neighbour edges and centres; the layout is the same whether it is on or
off.
_Avoid_: snap grid, rulers, crosshair

**Align command**:
One of six 9-point placements within the **page frame**: left, centre and right
across it, top, middle and bottom down it. It moves a selected **instance** to
that edge or centre without resizing it, and the offset lands on the 1% grid.
_Avoid_: snap-to, anchor, justify

**Gauge**:
A single instrument bound to one **channel** and drawn by one **renderer**.
_Avoid_: widget, element, control

**Gauge editor**:
The full-screen in-host editor that authors one placed **instance**'s gauge or
the **palette window**'s pre-place draft: its binding (channel, display range,
units; plus the **Advanced mode** value transform), its Gauge response presets
(or the **Advanced mode** motion primitives, refresh rate and startup sweep),
its thresholds (or a **group** member's inline group thresholds, per-boundary
**jitter** and fade), **group** creation and membership, its look-and-feel
sections (state colours; geometry, face and bezel, scale and ticks, labels and
text, zones and markers, needle and indicator on the five curated circular
renderers), its typography (readout or label family), its pictogram art where
applicable, and its palette copy when allowed.
Opened from **Attributes** on the **Edit bubble**'s Gauge actions page and from
the **palette window**'s **Edit** action; it always opens in **Basic mode** and
its top bar carries Back, the gauge title, **Edit with AI**, the **Advanced
mode**/**Basic mode** toggle (labelled with the destination mode) and Done,
returning to the originating edit session or palette preview. A persistent live preview pane renders the working gauge on the
**test signal** with compact Play/Pause, Restart and Step controls: portrait pins
the preview and controls above the scrolling section chips/sections, wide
landscape splits sections and preview, short or IME-open heights shrink the
preview to a compact strip or pane so fields and Apply stay reachable, narrow
windows stack, and large font wraps controls with 48 dp targets. The preview
refreshes after each accepted Apply/write (invalid in-progress field text leaves
the last valid preview), and applying a Gauge response preset immediately
refreshes it with that preset. Tapping the body of an **instance** in edit mode
selects that gauge without opening the Edit bubble, holding it enters
**multi-select mode** with platform long-press haptic feedback, and a long press
on a corner handle still cycles the **aspect mode**.
_Avoid_: properties sheet, attribute sheet, inspector

**Basic mode**:
The **gauge editor**'s starting mode, chosen at every opening: it exposes only
the core tuning controls — the **channel** binding (channel, display range,
units), the Gauge response presets, thresholds (including a **group** member's
shared thresholds, **jitter** and fade), **group** membership and the Palette
save/reset actions — and hides every look-and-feel section (state colours,
geometry, face and bezel, scale and ticks, labels and text, zones and markers,
needle and indicator, typography, pictogram art) and the advanced value
transform and motion primitives. A gauge type with no applicable core section
shows one note pointing to **Advanced mode** and any available Palette actions,
with no section chips or title bar.
_Avoid_: simple mode, basic view, basic editor

**Advanced mode**:
The **gauge editor** mode that adds the look-and-feel sections and the advanced
value-transform and motion-primitive controls to **Basic mode**; the top-bar
toggle names the destination mode, and the choice is per editor visit and never
persisted. Both modes edit the same document and keep **Edit with AI**
available.
_Avoid_: pro mode, expert mode, full editor

**Edit with AI**:
The top-bar action in the **gauge editor** (auto_awesome icon, labelled "Edit
with AI", kept in the top bar when it fits and moved to an overflow menu with
the same label when it cannot fit) that launches **in-app authoring** prefilled
with the current gauge draft, including unsaved editor edits, as the current
design. Gauge replies use the validation and **preview window** gate in
return-to-editor mode, whose confirm reads "Use in editor" and returns the
validated document to the gauge editor as a pending draft instead of creating a
palette entry: the pending draft replaces the preview and fields under an
Apply/Discard banner while section Apply/write controls are paused. Apply
commits one buffered, undoable **edit session** action in dashboard context (or
updates the palette transient draft), stays in the editor and resumes normal
editing; Discard drops it and stays on the original; Done commits pending then
exits; Back discards pending then exits without applying. Edit with AI never
automatically creates or overwrites a palette entry; the palette window's
**Revise with AI…** keeps its new-entry behavior, and on a **factory gauge**
committing follows the fork-on-first-edit rule for a placed gauge (the palette
transient editor edits the pre-place copy only). The current-design prefill
folds placement channel/preset overrides, group thresholds/fade and placement
state colours onto a display copy; because the `.ltgauge` schema carries only a
single zone-wide jitter, group per-boundary **jitter** is not representable in
that prefill and is carried only by the gauge editor's live-preview group
payload.
_Avoid_: ask AI, magic edit, regenerate button

**Instance**:
One placement of a **gauge** on a **page**, carrying its own position, size and
optional style or channel overrides.
_Avoid_: item, tile, copy

**Edit session**:
The buffered authoring state opened by Edit for one **orientation layout**: every edit
lands in an in-memory buffer the host renders, not in the documents. **Save** commits the
buffer to the documents atomically; **Discard** drops it; leaving or switching the layout
target with a dirty buffer asks Save / Discard / Stay. Undo and redo walk the buffer's
**history** (one action per step, 100 deep), and "reset" actions are ordinary steps until
Save. Nothing uncommitted ever overwrites a document.
_Avoid_: draft mode, patch layer, autosave

**Recovery draft**:
The atomic scratch file (`session-draft.json`) that mirrors an **edit session**
after every completed action: the buffer's dash, gauge and **alternate layout**
documents, the orientation layout being edited, removed-gauge tombstones and a serial.
It restores a session across a recreate or process death, is never a document, and is
deleted by Save or Discard.
_Avoid_: autosave file, temp document, backup

**History**:
The **edit session**'s undo/redo log: one entry per completed action (a drag
commit, an Apply, an align, a group lifecycle, a background, a rename, a reset),
100 entries deep, cleared forward by a new action. It is session-scoped — one
history per orientation layout, dropped when the target switches — and the
**recovery draft** restores the buffer, not the undo trail. The edit surface
mirrors each completed action's selection, anchor and **Edit bubble** page so
Undo/Redo restore them too, revalidating against the live placements and
normalizing the page when the selection vanished.
_Avoid_: undo stack, changelog, revision list

**Edit clipboard**:
The **edit session**'s in-memory Copy payload: the selected **instances**
(document-layout and alternate-layout rects) and their **gauge** documents as
they were at copy time. Each Paste mints fresh independent **gauges** and
placements; it works across that dashboard's pages, never persists, and clears
on Save, Discard or leaving edit mode. A dirty layout-target switch clears it
when answered Save or Discard; a clean switch keeps it. A Paste or Duplicate
selects all of its new copies (only the copies, in copy order, so the first
copy is the anchor) and shows the Selection page for two or more copies or
Gauge actions for one, even when started from the Root page or an empty page.
_Avoid_: system clipboard, persistent clipboard

**Placement lock**:
A phone-side entry-metadata flag on one **instance** (`pageId::gaugeRef`),
kept in `placement-locks.json` beside the documents and never exported. A
locked **instance** stays selectable and editable from the **edit bubble** but
cannot be dragged, resized, or moved/resized by Transform, Align, Match size
or Distribute commands; copying, duplicating, deleting, grouping, z-order,
attribute paste and lock/unlock remain available. Lock and unlock are **edit
session** actions: undoable, mirrored in the **recovery draft**, and committed
with Save.
_Avoid_: instance lock, document lock, read-only gauge

**Renderer**:
The drawing routine a **gauge** names — built in, or authored through the sandbox.
_Avoid_: painter, skin, widget type

**Channel**:
A named quantity the ECU publishes, such as `rpm` or `map`.
_Avoid_: signal, value, parameter

**ECU definition**:
The first-class description of an ECU variant's **channels** — names, units, scales, offsets and the realtime envelope — with the **ECU family** it belongs to and its **signature**. It is what authoring validates against, what channel remap lists show and what conversion maps to; the phone parses it from an `.ini` (bundled, downloaded or imported) or derives it from a dashboard. A **bundle** still carries its own frozen **Manifest**, so a definition never changes how an existing dashboard decodes.
_Avoid_: channels source, INI (as the entity), definition alone, tune

**ECU family**:
The firmware lineage an **ECU definition** belongs to: rusEFI, FOME (a rusEFI fork), Speeduino, MegaSquirt MS2, MegaSquirt MS3, or Derived for definitions created from a dashboard. Pickers group by family, then by **signature**.
_Avoid_: vendor, brand, firmware version

**Open family**:
An **ECU family** whose definitions may ship with the app or be fetched from upstream at runtime (rusEFI, FOME, Speeduino), as distinct from the proprietary MegaSquirt MS2/MS3 families.
_Avoid_: open ECU, free ECU

**Group**:
A dashboard-level rule (Dec 2026) that owns one **channel** binding and the
ascending thresholds — `low_crit`, `low_warn`, `warn`, `crit`, with per-boundary
**jitter** — for its **members**, the instances named by page and `gauge_ref`. A
member is judged against the group and can style each of its five states; a
gauge that is not a member keeps its own thresholds. A placement joining a
group must have a channel compatible with the group's (primary channel or
fallback, case-insensitively); leaving a group, ungrouping or joining another
clears the placement's group-derived zone fade and `state_style` overrides. The
group's thresholds, per-boundary jitter and fade are edited inline in a
member's **gauge editor** Thresholds section, with a caption that all members
share them and Apply updating the group atomically; the Group section covers
membership (create, join, leave) only.
_Avoid_: band, threshold set, alarm group

**Bundle**:
The single file that crosses between apps: a **dashboard**, its **gauges**,
their artwork, and the **manifest**. An envelope, not storage — importing
thaws it into documents ([ADR 0004](docs/adr/0004-the-phone-is-a-peer-author.md)).
_Avoid_: export, package, project

**Bundled dashboard**:
A dashboard shipped as a `.gdash` asset in the app and seeded into the **library**
when missing. It thaws into ordinary editable documents with the bundle as its
**Baseline**, and seeding never overwrites an existing entry.
_Avoid_: sample dashboard, factory dashboard, demo dashboard

**Baseline**:
The imported **bundle** an entry keeps read-only: what its documents thawed
from, the target of "reset", and the reference a re-import is offered against.
A phone-authored dashboard has none — it clones the **active definition**'s
**Manifest** instead.
_Avoid_: original, snapshot, source of truth

**Manifest**:
The part of a **bundle** that says how this ECU's frames become **channels**.
_Avoid_: channel list, INI copy, full definition

**Active definition**:
The one **ECU definition** chosen in Settings → Definitions and applied globally: authoring, channel remap lists, the palette's channel list and **definition conversion** all use it. A dashboard never changes it on its own.
_Avoid_: default definition, current source, selected INI

**Definition conversion**:
Turning a dashboard authored against one **ECU definition** into a copy authored against the **active definition**: **channels** match automatically by exact or case-insensitive name or through the desktop alias table (such as `oilPressure` → `oil_pressure`), unit and scale differences are flagged for confirmation, near matches are suggested, and the remaining channels are walked one page at a time in a full-screen conversion wizard. On a channel's page the user can map it to any channel in the active definition (with explicit unit/scale confirmation when they differ), leave it unmapped (the binding stays as written and renders unbound), **delete its binding** (primary and fallback references, overrides and group links drop; the gauge stays), or **delete the gauges using it** (every gauge document whose primary data channel or any named input's primary channel is that channel is removed along with every page placement referencing it, and leftover fallback, override and group references to it are stripped; a gauge mentioning it only as a fallback stays with that reference removed). A final review lists every decision plus the auto-matched channels, and Apply stages a new entry against the active definition's frozen **Manifest**. The original entry is untouched and keeps its own definition.
_Avoid_: migration, upgrade, remap wizard

**Derived definition**:
An **ECU definition** created on demand from a dashboard's stored **Manifest** — family Derived, labelled from its **signature** — when no bundled, downloaded or imported definition matches. It is editable in the definitions detail sheet.
_Avoid_: auto definition, inferred definition

**Definition catalogue**:
The curated sources of installable **ECU definitions** in Settings → Definitions, presented through the **definition wizard**: open families fetched from upstream at runtime or shipped with the app (Speeduino), and proprietary MegaSquirt MS2/MS3 read from the user's own **firmware package**.
_Avoid_: store, marketplace, downloads list

**Definition acquisition**:
How an **ECU definition** reaches the phone: bundled with the app (Speeduino), fetched from upstream or from the user's own **firmware package** through the **definition wizard**, imported as a single `.ini` or `.zip`, derived from a dashboard, or fetched from a connected ECU's **signature** (rusEFI, FOME and Speeduino publish signature-addressed files; the **definition wizard** prefills from the connected ECU where it can).
_Avoid_: source of definitions, sync, definition sync

**Firmware package**:
The vendor-supplied archive for one firmware release, containing the **ECU definitions** that release ships. The app links to it and reads the user's own copy on device, never hosting or bundling it.
_Avoid_: firmware zip, firmware folder, package (alone)

**Definition wizard**:
The step-by-step **definition acquisition** flow in the **definition catalogue** that adapts to the chosen **ECU family**: MegaSquirt MS2/MS3 suggests a **firmware package** and imports the compatible **ECU definition** from the user's own copy; open families skip the package and `.ini` choice, fetch the upstream definition or use Speeduino's bundled copy in fewer steps, then review and activate it. It is guidance only: a single `.ini` or `.zip` from device storage can still be chosen outside it.
_Avoid_: setup wizard, importer, installer, MS wizard

**Unmapped channels warning**:
The per-session notice that a dashboard or gauge binds **channels** the **active definition** lacks, shown after conversion has been offered: it lists the names, can be dismissed until the app restarts, and Settings can turn it off permanently.
_Avoid_: binding error, missing channel error

**Dashboard authoring**:
The whole-dashboard authoring flow in the **AI screen** and **in-app authoring**:
**Paste dashboard JSON** (from the AI screen overflow or a dedicated entry point) opens a full-screen editor
capped at 4 MB, and an AI chat reply carrying a valid whole-dashboard bundle
uses the same staging gate. Structural validation is source-independent and
all-or-nothing (the first fault names its document); a valid set is validated
against the **active definition** (requiring one, with an Add definitions
action when none exists); unresolved channel bindings (a bind whose primary
and every fallback are absent from that definition's **Manifest**; a bind
resolving through any name emits no warning) are warnings, not refusals; the
set is staged outside the library index and opened read-only with **Accept** /
**Discard**. **Accept** indexes a new phone-authored entry (name from the
dash, or the editable name field on the Accept overlay when launched from
chat; collision-free id, cloned Manifest, no Baseline) and never overwrites
an existing entry; **Discard** deletes the staged files and leaves the
library unchanged.
_Avoid_: dashboard import, AI dashboard, paste wizard, draft dashboard

**Staged dashboard**:
A structurally valid pasted or AI-authored dashboard written under the
staging root while it is previewed: its dash, gauges, cloned **Manifest** and
envelope hints. It is not a library entry and never appears in the library
list; **Accept** promotes it to an entry
(honouring an optional name override on the dash document and entry id) and
**Discard** deletes it, and a store init sweeps any staging directory a crash
left behind.
_Avoid_: draft dashboard, temporary entry, pending dashboard

**Device channel**:
A **channel** the phone supplies itself rather than decoding from the ECU —
the compass bearing and the lateral G-meter. A **gauge** binds to one by name;
with no such sensor it stays unbound.
_Avoid_: sensor channel, virtual channel, pseudo channel

**Signature**:
The string an ECU reports to identify the **ECU definition** it speaks; an
**ECU definition** and a **bundle** both record it, and matching it is how the
app links a dashboard, an imported `.ini` or a connected ECU to a definition.
_Avoid_: version, firmware id

**Transport**:
The byte link to the ECU — USB-OTG serial or Bluetooth SPP.
_Avoid_: driver, connection, port

**Library**:
The set of **dashboards** installed on the phone: each a set of documents, with
its **Baseline** when it came from a **bundle** or a cloned **Manifest** when
it was authored on the phone. Listed on **Dashboards home** as compact rows
with an inline search pill, a row action sheet (**Share**, **Save to file**, **Duplicate**,
**Rename**, **Delete**), end-to-start swipe delete with an Undo snackbar, and a
**New dashboard** bottom sheet; **Duplicate** forks an independent `<Name> copy`
entry, and deletes move to the durable trash until Undo restores or the next
launch sweeps them.
_Avoid_: dashboard list, collection

**Shell**:
The app's top-level chrome outside an open dashboard, the paste editor, a staged
preview or a palette/preview/authoring window: **Dashboards home**, the **AI
screen** and **Settings**, with no bottom navigation bar. The **AI screen** and
**Settings** carry a top-bar back arrow returning to **Dashboards home**.
_Avoid_: bottom navigation, tab bar

**Dashboards home**:
The shell's home and the **library**'s home: a top bar with the tappable app
logo (opening the **Credits popup**), an inline search pill, an **AI** action
and a **Settings** action, plus a small plus FAB whose speed-dial actions are
**New dashboard** and **Import .gdash bundle**.
_Avoid_: library overlay, home activity, Dashboards tab

**AI screen**:
The shell destination hosting **in-app authoring** (Author home and streaming
chat) with an overflow menu for **Export authoring skill** (Save to Files /
Share) and **Paste dashboard JSON**; Author home carries a small plus FAB that
starts a new chat directly. Its only full-screen takeover is a staged dashboard
preview awaiting Accept or Discard.
_Avoid_: AI tab, chat popup, assistant screen

**Credits popup**:
The dialog opened by the app logo on **Dashboards home**, carrying a concise
sourced tribute to the original instrument-cluster teams and automotive
designers behind the app's dashboards, with clickable source links.
_Avoid_: About dialog, acknowledgements screen, credits page

**Authoring conversation**:
One saved chat in **in-app authoring** — its transcript, design lineage and
stored reference photos — persisted on-device under its own folder. Swiping its
history row end-to-start or choosing **Delete** moves it and its photos to a
temporary undo slot with an Undo snackbar (accepted library entries stay), and
it is permanently gone once that snackbar ends; if a reply is still running,
deletion first warns that the reply will stop.
_Avoid_: chat thread, AI session, history item

**Diagnostics hub**:
The **Settings** screen's **Diagnostics** card: rolling diagnostics log status,
**Share diagnostics**, the last **crash report** viewer and **Clear crash
log**. The home crash banner stays separate — dismissing an ordinary message
never clears the crash log — and its Dismiss clears the report.
_Avoid_: log button, debug menu

**Edit bubble**:
The floating, draggable handle that carries the edit surface's controls - tap to expand into a compact anchored panel, tap again (or Back) to collapse. Expanding with a selection opens the selection-driven page (Gauge actions for one selected gauge, Selection for two or more), and with nothing selected opens Root; Back from Gauge actions/Selection returns to Root, and tapping empty frame clears the selection to Root. Released, it glides to the nearest screen edge and remembers where you left it for the session. Its pinned header stays visible on every page above the scrolling body: where width fits, one 48 dp row shows Root's title plus icon-only Undo and Redo buttons, or a subpage's Back, page title and the same Undo/Redo buttons; on very narrow split-screen panes it falls back to a stacked pinned header (Back/title row, then a wrapping row of 48 dp Undo/Redo buttons) so Back, Undo and Redo keep 48 dp targets and stay visible. Undo and Redo call the same actions with their enabled states on every page. The session note and captions scroll as the first body content below the header, and switching pages resets body scroll to the top while section expansion stays remembered. When Root is open with a selection, a full-width action at the top of its body opens the selection-driven page — "Gauge actions" for one selected gauge or "Selection · N selected" for two or more — keeping the selection, anchor, **multi-select mode** and section expansion; it is hidden with no selection. Root's scrolling body carries the global controls (layout target, Done, Save, Grid, frame Align, Background, Reset to baseline, **Add gauge**, and a contextual Paste row when the **edit clipboard** is non-empty) all visible without folding; the selection-driven pages host Gauge actions, Selection, Transform and Paste special. Gauge actions and Selection are organised into expandable sections whose headers are touch targets: Gauge actions opens with Gauge and Clipboard expanded and Copy & paste, Arrange and Placement collapsed, while Selection opens with Align & group and Clipboard expanded and Copy & paste, Arrange and Placement collapsed. Sections toggle independently and their expansion is remembered per page for the edit session, resetting for a new session or recovery draft and never saved across process death. Actions keep their labels on icon-beside-label touch targets, paired side by side when the panel and font scale allow and stacked full-width otherwise, with labels wrapping. The panel stays beside the handle and scrolls inside the safe, cutout and keyboard-aware screen band when space is short. Selecting a gauge never expands or collapses the Edit bubble: tapping a gauge outside **multi-select mode** replaces the selection with that one gauge, holding it enters multi-select mode with that gauge selected, and if the panel is already open its Root page stays Root while the other selection-driven pages (Gauge actions, Selection, Transform and Paste special) follow the selection page for the count (Gauge actions for one, Selection for two or more, Root for none). **Attributes** on Gauge actions opens the **gauge editor**. The panel's **Add gauge** action opens the **palette window**, and its Portrait | Landscape layout target control switches which **orientation layout** is being edited, turning the window to that orientation. Its header reads "Editing <name>" when an anchor gauge is selected, else "Edit layout".
_Avoid_: toolbar, FAB, menu

**Multi-select mode**:
The transient edit-surface state entered by holding a gauge body: the held gauge replaces the selection and becomes the anchor, and while the mode is active taps and holds toggle gauges in and out of the selection (removing the anchor promotes the next selected gauge; removing the last selected gauge exits the mode). Outside the mode a tap always replaces the selection with that one gauge. Dragging a gauge makes that dragged gauge the single selection for the gesture, keeping an active mode on. The mode ends on an empty-frame tap or on Back: tapping empty frame clears the selection, while Back lets an expanded Edit bubble's page/collapse precedence run first and then exits the mode by clearing the selection and staying in edit before the next Back leaves edit. Opening or collapsing the Edit bubble via its handle keeps the mode active, and Paste/Duplicate do not enter it. The mode lives only in memory for the current edit surface: it survives panel and page changes and in-place rotation, but resets on leaving or re-entering edit mode, **orientation layout** target switches, process death, a **recovery draft** or a recreated Activity, and is never saved.
_Avoid_: checkbox mode, selection toolbar, multi-pick

**More sheet**:
The revealed dashboard chrome's overflow **ModalBottomSheet** (the overflow
button's accessible name is **More**, and the sheet header is **More**), holding
the secondary controls: Connect / Disconnect, transport (Bluetooth / USB cable),
the **orientation setting** cycle (Sensor → Landscape → Portrait), test signal,
the frame aspect of the **orientation layout** on screen, and Settings. It pauses chrome
auto-hide while open, does not cover the edit surface, and Back closes the
sheet before the revealed chrome or the dashboard.
_Avoid_: overflow menu, options menu, settings sheet, dashboard options

**Palette window**:
The add-gauge surface: a dedicated Activity, not a sheet, following the device sensor in both orientations. In landscape it is a split — the gauge catalogue on the left (**factory gauges** in their seven renderer-family sections, **saved gauges**, and **type starters**), a live preview pane on the right rendering the selected gauge on the **test signal**'s sweep, with **Edit** and Place under it; in portrait it stacks — the preview pane and its Edit / Place actions above the scrolling catalogue. All sections start collapsed and remember their expansion per session. Tapping a row previews in the pane in either orientation; **Edit** opens the full-screen **gauge editor** on a transient copy of the previewed gauge — the edits apply to the copy being placed only (the library entry is untouched, nothing forks into Your gauges, and a pre-edited factory placement no longer matches the factory document, so later edits touch it directly); back in the pane, the preview sweeps the edited document. **Place** lands the (possibly edited) gauge (frame centre, grid-snapped, selected, one undo step, toast) and the window stays open for the next add; Back is the only exit. Long-press (or the row's overflow) opens the actions: duplicate, rename, delete and export on saved entries, and export/duplicate on factory rows; **Revise with AI…** is offered on both saved and factory rows, which opens **in-app authoring** with that gauge document as the current design — accepting a revision always creates a new Your gauges entry and never modifies a factory gauge. The **+** in the upper-left corner of the catalogue column opens a small popup with **Import .ltgauge** / **Paste gauge JSON** — the import paths live there, not as rows in the list.
_Avoid_: widget drawer, toolbox, gallery, palette sheet, add-gauge dialog

**Preview window**:
The dedicated Activity that renders one **gauge** on the **test signal**'s sweep before committing it — the accept step for **in-app authoring**, whose confirm is labelled "Add to library", or "Use in editor" in the return-to-editor mode launched from the **gauge editor**'s **Edit with AI** (which returns the validated gauge document to the gauge editor as a pending draft instead of creating a palette entry); Back cancels. It shows an editable name field prefilled with the suggested/default name and returns the confirmed name, and carries the **preview actions** (Save to device, Share and the Rendered / Code tabs with copy/collapse). In read-only mode for a historical **design card** it keeps Back only in its chrome while Save to device, Share and Code stay available. Not a dialog. The **palette window** has its own embedded preview pane; this Activity is the list-less preview.
_Avoid_: popup, preview dialog

**Factory gauge**:
One of the curated, tuned **gauges** shipped with the app and seeded read-only into the **palette window** on first run and on every launch, filling only what is missing. A factory gauge opens in the **gauge editor** read-only, but its first edit attempt duplicates it into Your gauges (with a toast) and edits the copy, leaving the factory entry pristine; **Duplicate** on a factory row forks it directly. Re-seeding never overwrites factory files or a user's copy.
_Avoid_: default gauge, built-in gauge, preset gauge, template

**Authoring skill**:
The self-contained, SKILL.md-style markdown document that lets an external coding agent author for this app — **one skill, two tasks**: one gauge (the `.ltgauge` schema, style and motion vocabulary, the `ltgauge-draw/1` painter API reference and a worked gauge) or one whole dashboard (the `.gdash` v2 bundle envelope, dash/groups schema, channel-naming rules, placeholder `channels` block and a worked one-page dashboard using every document kind). Exported from the **AI screen**'s overflow menu through Save-to-Files (`gyatt-authoring-skill.md`) or the share sheet; a gauge answer returns as a `.ltgauge` file or **Paste gauge JSON**, and a dashboard answer returns through **Paste dashboard JSON**.
_Avoid_: authoring pack, prompt chooser, prompt template, plugin

**In-app authoring**:
The **AI screen** of the shell (or the standalone `AuthoringActivity` wrapper opened by entry points such as the palette's **Revise with AI…**), both reading the same persisted conversation store. It opens on the **Author home** with a plus FAB for a new chat and a newest-first history of saved **authoring conversations** (auto-titled from the first prompt and renameable). Each conversation is one design lineage — target kind, linked entry and current design JSON — persisted on-device; old conversations reopen and continue with their stored photos and thinking. The chat sends the **authoring skill** as the lead prompt to the user's configured provider (BYO API key), streams replies with collapsible thinking, readable markdown/code and a Stop button, and accepts reference photos from the camera or Photo Picker (up to four, downscaled and EXIF-oriented, stored app-privately and included on requests to models that accept images). It extracts one `.ltgauge` gauge or one whole `.gdash` dashboard per reply, validates through the same gates as **Paste gauge JSON** / **Paste dashboard JSON**, and opens the **preview window** for a gauge (editable name, confirm "Add to library" — or "Use in editor" when launched in return-to-editor mode from the **gauge editor**'s **Edit with AI**, which returns the validated document as a pending draft and creates no palette entry) or the staged read-only dashboard preview with **Accept** / **Discard** and an editable name, validated against the **active definition**. Nothing is written until confirm; each normal-mode accept creates a new library entry, appends a notice and binds the conversation's lineage to that entry while keeping the conversation open for another iteration; a return-to-editor accept records the revised current design without adding a palette entry. Later turns auto-attach the stored current design so the model returns a complete revised document.
_Avoid_: AI chat popup, assistant sheet, prompt chooser

**Design card**:
The compact Material card and icon in **in-app authoring**'s chat that represents a valid assistant reply (a gauge or whole-dashboard document): a glyph, the document name and its Gauge or Dashboard kind, instead of the long raw JSON block inline. It is the single transcript representation for valid replies — live, background-completed or reopened — from lightweight persisted candidate metadata (kind + name) with a stored-reply fallback for old conversations; prose and refused replies get no card and streaming keeps its live bubble until completion. Prose and collapsible thinking remain visible; the raw JSON stays reachable through the preview's **Code** tab and copy/collapse. **Tap** opens the read-only preview: a gauge in the read-only **preview window**, or a dashboard staged against the **active definition** and then the read-only staged preview with Rendered / Code tabs, Back = Discard and no Accept / Discard. **Long-press** opens the **preview actions** sheet.
_Avoid_: result card, artifact card, JSON card

**Refusal notice**:
The transcript notice in **in-app authoring** reporting that a model-authored **gauge** or **dashboard** failed a validation gate: the reply validation, a later preview or card re-validation, or staging validation. Its visible text reads "The design was refused: <exact validation error>", persists with the **authoring conversation**, and while it is the latest unresolved refusal (no later user or assistant turn has superseded it) carries the **Ask AI to fix** action. Local failures such as an over-long name, a missing **active definition**, or storage and export errors are ordinary notices, not refusal notices.
_Avoid_: error bubble, failure message, refusal card

**Ask AI to fix**:
The one-tap action on a **refusal notice** (and on a validation refusal shown in the Save to library sheet) that immediately sends a **repair prompt** as the next user turn, leaving any unsent composer text and pending photos untouched. It is disabled while that chat is replying and otherwise reports the existing in-progress notice when another chat is replying; from the Save to library sheet it dismisses the sheet before sending.
_Avoid_: retry button, copy error, fix with AI

**Repair prompt**:
The user turn sent by **Ask AI to fix**: a kind-specific instruction naming the gauge or dashboard design, the exact validation error, and the requirement to return the complete corrected JSON document only. It appears as an ordinary user bubble and does not repeat the rejected assistant reply, which is already in the conversation history.
_Avoid_: copy prompt, error payload, rejected JSON message

**Preview actions**:
The non-destructive actions shared by gauge and staged dashboard preview surfaces and the **design card**'s long-press sheet: **Save to device** (system CreateDocument picker prefilled from the editable preview name with `.ltgauge` or `.gdash`, applying that name override), **Share** (system share sheet with the file/bundle or gauge JSON), the **Code** tab in a preview (raw JSON with copy/collapse), and **Save to library** (confirmation sheet with editable name, validates through the paste gate, creates a new entry, never overwrites, refreshes Dashboards and opens a saved dashboard; a dashboard is validated against the **active definition**, asking to add one when none exists; a gauge follows the existing add-to-palette flow and preserves lineage/notice). Both live and read-only staged dashboard previews carry the Rendered / Code tabs (default Rendered; Code shows the full raw `.gdash` JSON with copy/collapse over the still-composed preview) alongside the compact test-signal toggle and Save to device / Share. Whole-dashboard **Accept** / **Discard** and a gauge's **Add to library** remain their own preview contracts; a read-only historical preview keeps Back only in its chrome while Save to device, Share and Code stay available, and viewing never writes the library. The long-press sheet has exactly **Save to library**, **Save to device** and **Share**; Save to device and Share stay in chat, and a dashboard's long-press export keeps the stored bundle JSON (identity unchanged) when no name changes.
_Avoid_: export menu, share dialog, download actions

**Authoring provider**:
The user's configured LLM endpoint for **in-app authoring**: OpenAI, Anthropic, Google, or any OpenAI-compatible base URL (DeepSeek, Ollama/LM Studio local), with an editable model id (curated suggestions plus a **Fetch models** action for the provider's list and a **Fetch base URLs** action over the **base URL catalogue**), an API key kept in `EncryptedSharedPreferences` (Android Keystore), and capability toggles for image input and thinking. Its **reasoning effort** is chosen from the AI chat composer rather than on the **AI authoring page**. The key is sent only to that endpoint and never logged or displayed.
_Avoid_: AI account, built-in bot, API key setting

**AI authoring page**:
The Settings subpage, reached from the compact AI authoring row and closed with Back, that holds the **AI profile** dropdown (with Save as new, Rename, Delete and Test) and the **authoring provider** controls (provider, base URL, model, API key and capability toggles). It is separate from the **AI screen**, which hosts **in-app authoring** chats.
_Avoid_: AI settings tab, provider sheet, authoring config screen

**AI profile**:
One saved **authoring provider** setup: a unique editable name plus provider, base URL, model, API key and capability toggles (Model accepts images, Show thinking). The active **AI profile** supplies the authoring provider for every **in-app authoring** chat; **reasoning effort** is not part of a profile and stays the app-wide chat choice. Profiles persist on-device, cannot share a name, and the last one cannot be deleted.
_Avoid_: AI account, provider preset, connection, config slot

**AI setup prompt**:
The Material 3 dialog shown when an AI entry point opens while no saved **AI profile** is usable: Open AI authoring goes to the **AI authoring page** in Settings (closing a standalone authoring window) and Not now returns to the caller. If any profile is usable, the first usable one becomes active instead and the prompt is not shown.
_Avoid_: onboarding popup, setup wizard, paywall

**Connection test**:
The Test action beside the **AI profile** dropdown that sends a minimal prompt through the streaming **authoring provider** path with **reasoning effort** off and reports Connected with latency or a scrubbed failure. It uses the active profile's on-screen values, never touches conversations or history, and consumes a few tokens on success.
_Avoid_: ping, health check, key check

**Base URL catalogue**:
The on-demand list of provider names and base URLs fetched from `https://models.dev/api.json` by the **AI authoring page**'s **Fetch base URLs** action and shown in a searchable picker. Picking an entry maps its protocol to the matching **authoring provider** (Anthropic-protocol entries to Anthropic, the rest to OpenAI-compatible) and fills that provider's base URL; the catalogue is not stored configuration.
_Avoid_: provider marketplace, endpoint store, model list

**Reasoning effort**:
The app-wide, persisted hint chosen from the chip above the AI chat composer and sent with each new request while **Show thinking** is on. Auto leaves the provider default unset; the choice applies to every chat and survives restarts. The menu offers Auto plus the values the active provider accepts — OpenAI and OpenAI-compatible add Minimal, Low, Medium, High, XHigh and Max; Google adds Minimal, Low, Medium, High and XHigh; Anthropic offers Auto only and disables the chip. A stored value the active provider does not accept displays and sends as Auto without being erased; the chip is also visible but disabled while **Show thinking** is off.
_Avoid_: thinking level, effort slider, reasoning toggle

**Show thinking**:
The **authoring provider** capability toggle on the **AI authoring page** that asks for and displays reasoning summaries when the model supports them. While it is off, the chat's **reasoning effort** chip is disabled and providers send no reasoning parameters.
_Avoid_: thinking toggle, reasoning switch, CoT mode

**Test signal**:
A synthetic value sweep that drives every **gauge** with no ECU attached. The
**gauge editor**'s live preview renders it with compact Play/Pause, Restart and
Step (range-min ↔ max instantaneous step) 48 dp controls so Gauge response
presets can be compared; the **palette window** and **preview window** keep
their automatic sweep.
_Avoid_: demo mode, preview, simulation

**Info hint**:
The tappable info icon beside a control or section label whose persistent Material 3 rich tooltip/popover holds the fuller explanation; the visible caption stays a concise actionable line, and the hint closes on a second tap, an outside tap, Back, or leaving the screen.
_Avoid_: help bubble, tooltip popup, more info link
