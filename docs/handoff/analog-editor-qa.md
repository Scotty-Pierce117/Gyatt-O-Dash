# Handoff — analog gauge editor Basic/Advanced QA

> **Status (2026-12-23): QA COMPLETE — 13/13 element agents done, all PASS
> functionally; bugs B1–B19 plus audit/integration follow-ups fixed and merged on
> `feature/analog-customization` with unit tests and host pins green. No new APK
> was built or installed after the fixes (QA ran against 0.23.3 debug).**
>
> Branch `feature/analog-customization` at 0.23.3 (versionCode 83, tested app
> commit `9fc7fdc`; this handoff + QA tooling + fix commits are pushed on top).

## What this QA run is

One fresh subagent per customizable analog gauge editor element, each run
serially on the shared Android emulator (`emulator-5554`) and each verifying its
element in **Basic mode and Advanced mode** (ADR 0012). Every agent works on the
bundled `default` dashboard's **RX-8 Tachometer** (`01J8DASHRX8TACH00000000000`,
renderer `tach` — one of the five curated circular renderers, rich analog
style), opens the editor from Attributes, and verifies writes in the live
edit-session recovery buffer
(`/data/data/dev.gyattodash.app/files/dashboards/default/session-draft.json`
via `adb shell run-as dev.gyattodash.app ...`) without saving to the document.
Between agents the parent resets app data (`pm clear` + relaunch; bundled
`default` and `Z31_NB` re-seed). No agent edits the repo or runs Gradle.

Artifacts for resuming:

- `docs/handoff/analog-editor-qa-protocol.md` — the shared agent brief
  (navigation recipe, UI coordinates, mode/visibility rules, draft verification,
  reporting format).
- `tools/qa/emulator-ui.ps1` — PowerShell helper (`dump`, `tap`, `longpress`,
  `swipe`, `back`, `text`, `launch`, `clear`, `draft [entry]`), adb path
  overridable with `$env:ADB`.

## Element status matrix

The 13 elements cover every section/control surface an analog gauge editor visit
can touch. **Do not re-run completed elements unless verifying a bug fix.**

| # | Element | Modes | Status |
|---|---|---|---|
| 1 | Binding + Advanced `Value transform` | Basic + Advanced | **PASS** |
| 2 | Gauge response (presets + Advanced motion primitives / refresh / startup sweep) | Basic + Advanced | **PASS** |
| 3 | Thresholds (standalone + group inline) | Basic + Advanced | **PASS** (bug B1 on group leave) |
| 4 | Group membership (create / join / leave / cancel) | Basic + Advanced | **PASS** (bugs B1, B7, B8) |
| 5 | State colours (`Colours`) | Advanced only (must hide in Basic) | **PASS** (bug B2) |
| 6 | Geometry (dial shape/angles/centre/margin + Radii subgroup) | Advanced only | **PASS** |
| 7 | Face & bezel (face/image/rings, bezel/inner ring, palette, effects & stale) | Advanced only | **PASS** (bugs B3–B6, B8) |
| 8 | Scale & ticks | Advanced only | **PASS** (bugs B8, B9; actual path `style.range`) |
| 9 | Labels & text | Advanced only | **PASS** (bugs B8, B10, B11; Reset radii/asset preservation FAIL) |
| 10 | Zones & markers (+ Reset telltales) | Advanced only | **PASS** (bugs B8, B9) |
| 11 | Needle & indicator | Advanced only | **PASS** (bugs B8, B9, B12–B14; Segments gap FAIL) |
| 12 | Palette actions (`Save to palette` / `Reset this placement to the Baseline`) | Basic + Advanced | **PASS** (bugs B15–B18) |
| 13 | Basic/Advanced mode shell & gating (toggle, overflow, visibility matrix, Basic empty state, curated gate, factory/transient flags, Edit-with-AI entry) | Both | **PASS** (bug B19) |

### Completed-element evidence summaries

1. **Binding** — Basic section shows Channel + `Choose`, Display range Min/Max
   with ± toggle, Units + `Apply range and units`; no Value transform in Basic.
   Valid range/units apply wrote `data.range.min/max` + `data.units` in one
   action; blank units removed the key; comma/dot and ± work; `min >= max` and
   non-numeric refused without draft changes. Advanced `Value transform` wrote
   `data.value_scale` / `data.value_offset` (one action each), blank removed the
   key, `Reset value transform` cleared both in one action preserving
   channel/range/units/thresholds/multiplier/digits. Mode round-trip and
   Undo/Redo verified. Notes: `value_scale = 0` is accepted (spec) despite the
   hint saying `non-zero`; generic non-numeric range error; channel picker empty
   on fresh state because no active definition is selected.
2. **Gauge response** — Basic shows only the six preset chips; selecting a
   preset writes placement `dash.pages[0].items[0].motion_overrides` (e.g.
   `{"preset":"smooth","model":"ema","tau_ms":160.0}`), re-tapping the same
   preset is a no-op; gauge doc's own `motion.preset`/zone jitter preserved.
   Advanced shows `Motion primitives`: model, tau, stiffness, damping ratio,
   rise/fall scale, max slew, deadband, refresh rate, startup sweep
   Off/On + duration/easing, reset. Each wrote its gauge `motion.*` path
   (`tau_ms`, `stiffness`, `damping_ratio`, `rise_scale`, `fall_scale`,
   `max_slew`, `deadband`, `refresh_hz`, `startup_sweep.{duration_ms,easing}`),
   with bounds refusals shown (tau/stiffness/damping/rise/fall/max_slew > 0,
   deadband 0..<0.5, refresh 1..120, sweep duration 100..10000). `Reset response
   primitives` restored the exact baseline `motion` (preset + zone jitter kept).
   Preview Pause/Restart/Step worked; no FATAL EXCEPTION. Observations: rejected
   numeric text lingers in the field; `Motion primitives` expansion collapses
   after mode round-trip.
3. **Thresholds** — Basic standalone fields `Low critical`, `Low warning`,
   `Warning`, `Critical`, `Jitter` (zone-wide), `Fade (ms)`, `Apply thresholds`.
   Non-numeric, non-ascending (`warn >= crit`, low above high), negative jitter
   and negative fade refused with exact messages and no write. Valid apply wrote
   `data.low_crit/low_warn/warn/crit` + `motion.elements.zone.jitter` /
   `fade_ms` in one action; blank fields removed optional keys and pruned
   `motion.elements.zone`; siblings preserved. Advanced applies worked and
   persisted across mode switch. Group member view: caption `The group's
   thresholds are shared by its 1 member.` / `All N members share these
   thresholds.`, four boundaries + per-boundary jitter + `Fade (ms)`; applying
   updates `dash.groups[0]` thresholds/jitter and per-member
   `motion_overrides.elements.zone.fade_ms` in one action. **Bug B1 found** on
   Leave group. Undo/Redo of standalone/group actions verified.
4. **Group** — Non-member state shows `Create a group around RX-8 Tachometer`,
   `Or join an existing group`, `This dashboard has no groups yet.`; create form
   defaults mirror gauge facts (`rpm`, warn 8500, crit 9000) and validates empty
   name, punctuation-only, non-numeric/non-ascending thresholds, negative
   jitter/fade, duplicate slug. Valid create wrote `dash.groups[0] = {id,
   channel, thresholds, jitter, members:[{page_id,gauge_ref}]}` +
   `items[0].group` + placement fade in one action; member card shows
   `Member of "<id>".`, Channel, Members, `Leave group`. Duplicate placement then
   `Join` added both members and set second `group` in one action; inline
   thresholds caption became `All 2 members share these thresholds.`; leaving one
   kept the group with 1 member, leaving the last pruned `dash.groups`. Undo/Redo
   walked create → apply → join → leave exactly. Transient palette copy hides
   Group and Palette in both modes. **Bugs:** B1 confirmed; B7 refusal text
   persists after Cancel; editor jumps to Binding after create/cancel; join has
   no channel-compatibility guard (unverified end-to-end because picker
   catalogue was empty).
5. **State colours** — Hidden in Basic (no `Colours` chip/rows). Advanced:
   `Gauge base palette — shared by every placement.` + four rows (`Low critical`,
   `Low warning`, `Warning`, `Critical`) with dialog swatches, hex field,
   `Reset to default`, `Apply`, `Cancel`. Invalid `bad`/`#12`/empty refused in
   dialog with exact text; valid forms `#rgb`, `#rrggbb`, `rgb(...)`,
   `rgba(...)` accepted and wrote `style.palette.<token>` one action each;
   siblings untouched; `Reset to default` removed the key. Group member view:
   caption `Per-placement colours.`; edits wrote
   `dash.pages[0].items[0].state_style.<state>.style.palette.<token>` (gauge
   base unchanged); Reset pruned `state_style`; Leave kept stale `state_style`.
   **Bug B2 found.** Basic↔Advanced persisted edits without writes; Undo/Redo
   verified.
6. **Geometry** — Hidden in Basic. Advanced caption `Dial shape, angles and
   centre.`; controls Dial shape (Default/Round/Square/Partial), Face degrees
   (baseline 360, range 30–360), Start angle (180, 0–360), Sweep angle (270,
   30–360), Counter-clockwise (Default/On/Off), Centre X/Y (−0.5..0.5, ±),
   Margin (0.01, 0..0.5); `Radii` subgroup: Face radius (0..0.5), Label radius
   (0.73, 0..1.5), Title radius (0.42), Readout radius (0.55). All wrote
   `style.dial.shape/face_deg/start_deg/sweep_deg/counter_clockwise/center_x/
   center_y/margin`, `style.face.radius`, `style.labels.radius`,
   `style.title.radius`, `style.readout.radius` one action each; Defaults/blanks
   removed keys; out-of-range/non-numeric refused with exact messages; comma and
   ± work. `Reset section` cleared dial + all four radii in one action while
   preserving palette/bezel/effects/ticks/track/zones/needle/indicator/data/
   motion/assets. Notes: integer JSON tokens re-render as floats inside an
   edited block (`180`→`180.0`); the `start_deg + sweep_deg > 720` validation
   exists but is unreachable given the individual bounds (max 359+360=719);
   radius hints omit the 0..1.5 bound; reset clears preset-authored dial/radii
   values too (baseline via Undo/baseline), which matches pinned tests.
7. **Face & bezel** — Hidden in Basic. Advanced caption `Face, bezel, palette
   and effects.` Tested:
   - Face image Choose/Replace/Remove with real PNGs: writes
     `style.face.image="bg-..."` + `assets.images` entry, replace prunes old
     asset, Remove clears image and prunes asset.
   - Face material (Default/Flat/Gradient/Brushed/Carbon/Matte/Image), Image
     fit (Default/Contain/Cover/Fill), Image alignment (Default/Center/Top/
     Bottom/Left/Right/Top left/Top right/Bottom left/Bottom right), Face inset
     — wrote `style.face.material/image_fit/image_align/inset`.
   - Inset rings: Add ring default `{inset:0.05,width:0.02}`; Inset, Width,
     Opacity, Ring colour (`style.face.inset_rings[i].*`), Remove; max 16 rings
     shows `Maximum 16 rings.` and disables Add; required blank shows `Width is
     required.`; Width 0.6 refused (`must be within 0..0.5`)
   - Bezel: style (Default/Flat/Metallic/Double/None), profile
     (Default/Flat/Chamfered/Beveled/Stepped/Rounded), finish
     (Default/Flat/Metallic/Brushed/Gloss), width, highlight, inner trim ring
     Add/width/inset/colour/Remove — wrote `style.bezel.{style,profile,finish,
     width,highlight,inner_ring.*}`; colour dialog refuses `zzz`.
   - Palette subgroup: Face, Face accent, Bezel, Bezel accent rows wrote
     `style.palette.{face,face_accent,bezel,bezel_accent}` and Reset to default
     removed keys.
   - Effects & overlay: Outer shadow (0..1), Inner shadow (0..1), Reflection,
     Vignette, Text shadow, Text outline → `style.effects.*`; Stale opacity
     (0.15..1), Stale label toggle/text/colour → `style.stale.*`; invalid values
     refused (`style.stale.opacity must be within 0.15..1.`, face inset
     `0..0.45`, effects `0..1`).
   - `Reset section` cleared face/bezel/effects/stale + face/face_accent/bezel/
     bezel_accent tokens in one action while preserving other sections/tokens/
     data/motion/assets.fonts — **but** bugs B3, B4, B5, B6, B8 found.
   - Mode round-trip (no write), Undo/Redo of Reset and image edit, preview
     controls/crash-free verified.
8. **Scale & ticks** — Hidden in Basic (chips only Binding/Response/Thresholds/
    Group/Palette; no Scale/Ticks/Track/Range handling/Trim colour anywhere).
    Advanced chip `Scale`, all controls present. Actual paths are `data.scale.*`
    and **`style.range.*`** (scope note below said `data.range_style.*`, which
    does not exist). Scale type: Linear wrote `data.scale={"type":"linear"}`;
    Default pruned `data.scale`; Log with range min 0 refused with
    `data.scale.type "log" requires a positive data.range (min and max greater
    than 0).`; after Binding min 500 Log wrote `{"type":"log"}` and Default
    removed it. Custom seeded `data.scale={"type":"custom","breakpoints":[
    {"value":0,"pct":0},{"value":10000,"pct":1}]}`; Point 1/2 rows had
    Value/Percent, endpoints no Remove. Value/Percent updates wrote
    `data.scale.breakpoints[i].{value,pct}` (e.g. P1 -100, P2 value 6000→pct
    0.5, pct 0.6); `Add breakpoint` split last segment (inserted 8000/0.8
    before endpoint) and `Remove` only inner points; refusals
    `breakpoints[0].pct must be 0 to span the scale start.`, `breakpoints[1].value
    must be strictly greater than the previous breakpoint.`, `pct must be within
    0..1.`, `pct must be 1 to span the scale end.`, `pct must be strictly greater
    than the previous breakpoint.`; blank Value `Value is required.`;
    switching Custom→Linear cleared breakpoints. Readout mode raw/clamp wrote
    `style.range.readout`, Off-range indicator marker/label/none wrote
    `style.range.indicator` (Default pruned `style.range`), Over/Under colours
    wrote `style.range.over_colour`/`under_colour` (dialog invalid `zzz` refused
    with desktop colour message). Track: baseline visible:false; On/Default
    wrote/removed `style.track.visible`; width 0.08, opacity 0.6, radius 0.9,
    colour `#336699` (dialog Reset removed colour), caps round/butt/Default;
    `style.track.width`/`radius` accepted 0 despite Greater than 0 hints → B9,
    and out-of-range refusals left draft unchanged. `Trim colour` row baseline
    `#f2f2f2`; invalid `#12` refused; `#112233` wrote `style.palette.trim` with
    other 11 palette tokens untouched; Reset to default removed only trim.
    Ticks: shape wedge/Default, placement outside/Default, radius 0.9/blank
    removed (0 accepted → B9), zone_colours On/Default, skip_small On/Default;
    Tick counts & steps: major 10, minor_per_major 4, mid_per_major 2, major_step
    2000/mid_step 750/minor_step 125 (all coexist; major 121 refused 0..120, mid
    per major 25 refused 0..24, invalid `abc` message, steps 0 refused `must be
    greater than 0.`); Tick sizes & colours: all six length/width paths wrote
    (`style.ticks.length/width/mid_length/mid_width/minor_length/minor_width`),
    bounds refusals (length 0..1, width 0..0.5), **Major length 0 accepted →
    B9**, blank Minor width removed key; major colour `#00ff88`, mid
    `rgb(12,34,56)`, minor Reset removed `minor_colour`, invalid dialog `bad`
    refused. `Reset section` cleared `data.scale`, `style.range`, `style.track`,
    `style.ticks`, `style.palette.trim` in one action (serial 75→76) preserving
    data.range/channel/digits/multiplier/units, other palette tokens, all other
    style blocks, motion/assets; reset also removed preset-authored baseline
    ticks/track/trim (matches pinned convention). Undo/Redo walked reset→trim→
    reset exactly (serials 77–80). Mode round-trip wrote nothing (serial 76) and
    reopening starts Basic; preview Pause/Play/Restart/Step worked, no app FATAL
    EXCEPTION. B8 confirmations: rejected text lingers in numeric fields; edited
    tick/range blocks re-serialized integers as floats; slow clearing can commit
    intermediate 0/blank after 500 ms settle. Not UI-exercised: max 32
    breakpoints/midpoint insertion message, `Percent is required.`, some enum
    chips (Line/Dot/Triangle/Inside) and exact messages for some range refusals
    (source/tests pinned).
9. **Labels & text** — Hidden in Basic (chips `Binding/Response/Thresholds/
    Group/Palette`; no controls across body). Advanced chip `Text`, caption `Tick
    labels, numbers, units, readout, title and branding.` Controls verified:
    Labels (`style.labels.every` 2, invalid 0 refused `must be a whole number of
    at least 1.`; orientation tangential/Default removed; rotation -10/blanks;
    colour dialog invalid `bad` refused, `#3b82f6` wrote colour; digits 2,
    invalid 7 refused 0..6; zone_colours On/Default; `Label font & size` family
    serif/weight 500/italic Off→Default removed/tracking 0.04/size 0.22);
    Numbers & units (`data.multiplier=5.0`, invalid 0 refused `must be a non-zero
    finite number.`; `data.digits=3`; `Units suffix: rpm` read-only info);
    `Dial readout` (font family/weight/italic/tracking, size 0.3, Tabular on→off,
    plate true, plate radius 0.25, invalid 0.75 refused 0..0.5, unit_inline true,
    align left — all `style.readout.*`, radius untouched); `Title` (text changed
    without renaming gauge id/name then blank removed key, position bottom/Default
    removed, casing upper, size 0.09, invalid 2.5 refused 0..2, font family/weight
    800/invalid 1000 refused/italic false/tracking 0.01); `Branding` (real 64×64
    PNG pick added `style.branding={image:bg-…,x:0,y:0,width:0.2}` +
    `assets.images[0]`; X required refusal `Branding X is required.`, X 0.25;
    Y invalid 1.5 refused 0..1, 0.8; width invalid 1.2 refused 0..1, 0.35;
    opacity 0.5/blank removed; `Replace…` pruned old image asset; `Remove` cleared
    `style.branding` and pruned image asset); Palette tokens label `#22c55e`,
    value Reset to default removed, plate `#eab308`. `Reset section` cleared
    labels/title/readout/branding/palette label/value/plate/`data.multiplier`/
    `data.digits` in one action preserving binding/range/thresholds/data
    channel/units/motion/other palette tokens/geometry radii? **No — radii
    deleted: B10**; with branding image present reset left unreferenced
    `assets.images[0]`: **B11 FAIL**. Undo/Redo restored exact pre-reset state
    and reset again; redo cleared by new edit. Mode round-trip wrote nothing and
    re-opened in Basic; preview Pause/Play/Restart/Step stayed functional; no app
    FATAL EXCEPTION during editor session (initial WebView chromium tile-memory
    crashes under 4-emulator host load before any edit; one clean data reset then
    stable — environmental, not filed as app bug). Copy mismatches: Plate radius
    hint says `0 to 1` but validator 0..0.5; Branding width hint omits max 1
    (B8). Duplicate a11y `About Label colour colour` (B8). Integer tracking `0`
    re-serialized as `0.0` inside edited blocks (B8 family). Max/negative
    boundaries not separately exercised (source-pinned).
10. **Zones & markers (+ Reset telltales)** — Hidden in Basic (no chip/title/control
    across all Basic bodies). Advanced caption `Zone bands, markers and peak/min
    telltales.`; baseline has preset `style.zones` (`width:0.06, inset:0, opacity:1,
    rounded_caps:false, normal:false, redline:true, redline_width:0.06`) and
    `style.palette.normal="#f5f5f5"`. Zones wrote `style.zones.width/inset/opacity/
    rounded_caps/normal/redline/redline_width` one action each (On/Off/Default and
    blank removals; bounds e.g. `style.zones.width must be within 0..0.5.`,
    inset 0..1, opacity 0..1, redline_width 0..0.5). Zone palette `Normal` colour
    dialog (`Normal colour`): invalid `zzz` refused with desktop colour message,
    `#00aaff` wrote `style.palette.normal`, Reset to default removed key.
    Markers: empty `No markers.` + `No named inputs (data.inputs); markers use
    fixed values.`; `Add marker` seeded midpoint `style.markers[0]={"value":5000.0}`
    one action; Value required / `Value must be a number (comma or dot).`; Label
    optional removed when blank; colour dialog refused `zzz` and wrote
    `style.markers[0].colour`; shape Triangle/Dot/Default wrote/removed
    `.shape`; Radius `style.markers[0].radius` (0..1.5 refusal), Width (0..0.5
    refusal, **but 0 accepted → B9**), Opacity (0..1 refusal); second add/Remove
    preserved marker 0. Peak & min telltales: toggles wrote
    `data.peak_hold`/`data.min_hold` (On/Off/Default removal); `Add peak/min style`
    seeded `style.telltales.peak/min={}`; peak shape/colour/size/radius/width/
    opacity wrote `style.telltales.peak.*` (`Size 0` accepted → **B9**; size 0..1,
    width 0..0.5, radius 0..1.5, opacity 0..1 refusals); min shape/colour/size
    wrote `style.telltales.min.*`; `Remove min style` kept peak. `Reset section`
    cleared `style.zones`, `style.markers`, `style.telltales`, `style.palette.normal`,
    `data.peak_hold`, `data.min_hold` in one action (serial 53→54); leaf diff vs
    baseline only those keys (preset-authored zones/palette removed too, matching
    tests) and all other sections/assets identical. Undo restored s53 exactly,
    Redo refreshed reset; mode round-trip wrote nothing (serial unchanged) and
    reopened editor in Basic; preview Pause/Play/Step/Restart stayed functional
    with no app FATAL EXCEPTION. `Reset telltales` in dashboard More sheet (view
    mode) visible/enabled with title `Reset telltales` + caption `Clear peak and
    min markers on every gauge.`; tapped and (via WebView CDP debug hook) invoked
    `GyattHost.resetTelltales()` returning `{ok:true,n:1}` with no error (visual
    marker disappearance not observable without live values/peak-enabled
    baseline). **Bugs:** B9 (`0` accepted for marker Width and telltale Size),
    duplicate `About Marker colour colour` / `Peak colour colour` / `Min colour
    colour` a11y descs (B8 family), B8 rejected-text linger + slow-clear extra
    action. Max 16 markers / input-source switching not live-exercised (no
    `data.inputs` in any seeded gauge; pinned by tests).
11. **Needle & indicator** — Hidden in Basic (no chip/title/controls/needle-hub-glow
    palette rows). Advanced caption `Needle, hub, palette colours and indicator
    mechanism.` Needle: shape chips wrote/removed `style.needle.shape`
    (sword/blade/image/Default); length 0.7 (invalid 0 refused `style.needle.length
    must be within 0.05..1.4.`), width 0.05, taper 0.3 (1.5 refused 0..1), real
    PNG pick wrote `style.needle.image` + `assets.images` (Replace pruned old
    asset; Remove cleared `.image` + pruned asset; pick did **not** seed shape
    `image` → **B14**), shadow On/Off/Default, glow 0.6 (1.5 refused), hub_radius
    0.08 (0.5 refused; blank removed), hub_finish gradient/metallic/Default.
    Tail subgroup showed baseline length 0.06/width 0.015/taper 0.8; length 0.2
    (blank `Tail length is required.`, 2.0 refused 0..1.4), width 0 refused,
    0.02 wrote, taper 0.4, Remove cleared `style.needle.tail`, `Add tail` seeded
    `{length:0.15}` only. Palette dialog invalid `zzz`/`zzzi` refused with desktop
    colour message; `style.palette.needle` `#00ff88`, `hub` Reset to default
    removed, `glow` `#22c55e` via swatch. Indicator type chips Arc fill/Orbit/
    Needle/Segments/Default wrote/removed `style.indicator.type` preserving
    existing config blocks. Arc fill width 0.12 (0.6 refused), inset 0.04, caps
    round/butt/Default, colour dialog invalid `green` refused + `#ff8800` wrote.
    Orbit radius 0.8 (1.6 refused), shape dot/triangle/Default, size 0.05 (0.6
    refused, **0 accepted → B9**), colour swatch `#14b8a6`. Segments count 24
    (0 refused 1..360), symmetric On/Off/Default, start_deg 90 (400 refused
    0..360), **gap 15 refused `segments.gap must be within 0..1.` despite `0 to
    360` hint → B12 FAIL**, 0.2 accepted, width 0.05 (**0 accepted → B9**), ring
    radius 0.9, lit `#ff0000`, unlit `#334155`. Auto-expanded matching subgroup
    on fresh composition, not on mid-session type select (B8). `Reset section`
    cleared `style.needle`, `style.indicator`, palette needle/hub/glow in one
    action preserving all siblings/data/motion/assets.fonts, **but orphaned the
    needle image asset → B13**. Undo restored exact pre-reset state incl image;
    Redo re-applied reset. Mode round-trip wrote nothing; preview controls/crash
    checks clean (0 app FATAL EXCEPTION, no chromium:E). Copy/hints omit bounds
    (Needle/Tail/Hub radius/Arc fill width/Orbit/Segment ring; Tail width says
    Greater than 0 but validator 0.002..0.3) and duplicate a11y colour descs
    (B8). Emulator-5560 qemu exited once mid-run; agent relaunched same AVD/port
    and draft serial recovered with no clear (environmental, not app bug).
12. **Palette actions** — Tested Basic + Advanced on RX-8 Tachometer plus factory
    `AFR Label` / transient editor / forked `AFR Label copy` (label Basic empty
    state). Basic chip row needs horizontal swipe to expose `Palette`; section
    heading `Palette`, caption `Saves this tuned gauge to Your gauges.` + info
    hint `Save to palette` detail `Stores thresholds, art, typography and colours
    as a palette entry, ready to add to any dashboard.`; buttons `Save to
    palette` and `Reset this placement to the Baseline`; identical in Advanced.
    Save dialog prefilled `RX-8 Tachometer` with `Up to 64 characters.`; Cancel
    wrote nothing (no palette file/draft); blank name refused `Give the gauge a
    name.`, 70-char refused `Names are limited to 64 characters.` (no write).
    Uncommitted Basic Binding Max 12000 (`serial 1`) saved as `QA Tach Tuned`
    created `files/gauges/qa-tach-tuned.json` with range.max 12000 + units/rpm/
    renderer while committed gauge file stayed 10000 and draft serial unchanged,
    message `Saved to the palette as "QA Tach Tuned".`; Advanced uncommitted
    face_deg 300 + range max 13000 saved as `QA Tach Adv` likewise. After one
    entry for gauge id, Save opens origin choice dialog (`Replace the palette
    entry "QA Tach Tuned", or save this tuning as a new entry?`): Cancel no
    change, `Replace` updated same file (`Replaced "QA Tach Tuned" in the
    palette.`), `Save as new` with same name created `qa-tach-tuned-2.json`;
    with two entries sharing id, `paletteOriginFor` is null and next Save opens
    plain name dialog prefilled gauge name. Reset placement on editable RX-8
    (Basic and Advanced) opened `Reset to Baseline?` with `This placement
    returns to the Baseline's layout, channel binding and appearance. Other
    placements keep their edits.`; Cancel no write; Reset restored placement
    item exactly to baseline and kept gauge-document edits (B17 copy), Undo
    restored placement override and Redo reapplied reset. Mode round-trip on
    Palette stayed on Palette with draft unchanged; reopening starts Basic.
    Read-only factory `AFR Label` showed subtitle `Factory gauge` + banner
    `First edit saves a copy to Your gauges.`, Basic only empty-state note
    `No basic settings for this gauge. Look and feel is in Advanced.` with no
    Palette actions, Advanced only `Label typography` chip (no Palette/Group);
    transient palette editor subtitle `Copy only — applies when placed.` with
    empty-state note/no Palette actions; forked `AFR Label copy` Basic empty
    state showed note + Palette actions, Save opened origin choice. Preview
    WebView/Pause/Restart/Step stayed functional; 0 app FATAL EXCEPTION / no
    chromium errors. **Bugs found in adjacent flows:** B15 Reset placement
    silent no-op on forked/re-referenced placement; B16 first interactive edit
    on factory placement records two undo actions (fork+edit); B17 Reset dialog
    copy says appearance though gauge-document edits persist; B18 IME-open Save
    can jump editor back to previous section. Unverified: pending-AI pause
    gating, from-scratch no-baseline Reset, whitespace-only name, collision
    suffix > -2, visual pixel preview diff, non-label transient gauge, palette
    rename/delete/import (source/tests pinned).
13. **Basic/Advanced mode shell & gating** — Tested Basic + Advanced across RX-8
    Tachometer (`tach` curated), `Z31_NB` `MX-5 Tach Graph` (`z31-tach` custom),
    factory `AFR Label` (`label`), transient/factory `AFR` readout
    (`digital-readout`) and `Coolant Pictogram` (`pictogram`). Every editor
    opening starts Basic (RX-8 reopen, Z31, label factory/copy/transient).
    Overflow `Gauge editor actions` shows `Edit with AI` + destination
    `Advanced` in Basic / `Basic` in Advanced; narrow 411 dp portrait has no
    inline mode button (overflow only). Basic `tach` chips = Binding, Response,
    Thresholds, Group, Palette; body walked all sections and grep confirmed no
    Colours/Geometry/Face/Scale/Text/Zones/Needle/Typography/Pictogram,
    `Motion primitives` or `Value transform` (only Binding hint word "face");
    Advanced shows Value transform/Motion primitives and all 13 sections in ADR
    order (chips Binding, Response, Thresholds, Group, Colours, Geometry, Face,
    Scale, Text, Zones, Needle, Palette). Mode switch keeps current section if
    visible (Binding, Thresholds, Response verified) and returns top to Binding
    when hidden (Advanced Geometry → Basic); writes nothing (draft absent before
    edits; after Smooth serial 1 hash unchanged across switches/reopen) and
    preserves edits; reopening starts Basic. Curated gate: Z31 custom Advanced
    chips only Binding/Response/Thresholds/Group/Colours/Palette (no analog 6;
    `CURATED_CIRCULAR_RENDERER_IDS`). Digital-readout transient Basic
    Binding/Response/Thresholds, Advanced adds Colours/Typography (no Palette/
    Group). Editable `AFR Label copy`: Basic only note `No basic settings for
    this gauge. Look and feel is in Advanced.` + Palette actions (no chips/title
    bar); Advanced chips Label/Palette with `Label typography`. Pictogram
    transient Basic core + Advanced Colours/Pictogram. Factory `AFR Label` shows
    subtitle `Factory gauge` + banner `First edit saves a copy to Your gauges.`,
    Palette hidden; transient shows `Copy only — applies when placed.`, no
    factory banner, no Group/Palette. First factory edit forked copy
    `afr-label-copy.json` + applied `AFR2` (see B16/B19). `Edit with AI` present
    in overflow in both modes and launches dialog `AI authoring isn't set up` /
    `Set up an AI profile in Settings → AI authoring.` with `Not now`; route
    verified without AI call. Preview/editor no app FATAL EXCEPTION; two
    environmental Chromium renderer crashes loading Z31_NB under host memory
    pressure recovered. **B19 found:** factory first edit resets editor
    Advanced→Basic and drops transient state. Not device-tested: wide/landscape
    inline toggle (pure layout tests cover threshold 480dp/fontScale 1.3),
    font-scale/rotation, pending-AI pause/banner (no AI profile).

## Bugs and observations (for follow-up; no fixes applied yet)

Functional/contract bugs worth fixing:

- **B1 — `Leave group` keeps the group's shared fade override on the member
  placement.** Repro: create group with fade 120, apply group fade 200 in
  Thresholds, `Leave group`. Expected the placement
  `motion_overrides.elements.zone.fade_ms` to clear (falling back to gauge fade
  80 / absent); actual stays 200 so the standalone preview still uses the old
  group fade. Likely `GroupEdits.leave()` in `decoder/.../GroupEdits.kt`
  (~196-208) only calls `withMembership(..., null)` and never
  `withInstanceFade(..., null)`; `join()` also only writes fade when non-null so
  a no-fade group cannot clear a pre-existing placement fade. Covered tests use
  `fade=null` so unpinned.
- **B2 — After leaving a group, leftover placement `state_style` corrupts the
  standalone State colours view.** Repro: create group → State colours → Low
  critical `#abc` (placement `state_style.low_crit...`) → Leave group → open
  `Colours`. Caption says `Gauge base palette — shared by every placement.`,
  yet Low critical row shows `#abc`; `Reset to default` closes but writes
  nothing, stale colour remains. Cause: `GaugeEditor.kt:1137,1151` reads
  `group?.stateColours?.get(token) ?: palette[token]`; `GroupEdits.kt:124`
  populates `stateColours` from the instance even when not a member;
  `GroupEdits.leave` (also ~824 region) keeps `state_style`;
  `DashboardScreen.kt:3252-3268` chooses standalone gauge write when
  `groupSection?.group == null`. Decide whether Leave clears `state_style` or
  standalone view ignores it.
- **B3 — Face & bezel `Reset section` deletes Geometry-owned
  `style.face.radius`.** Geometry owns per-ring radii including `face.radius`
  (`AnalogGeometrySection.kt:124-137`, `resetGeometry` preserves
  material/inset); `resetFaceAndBezel` (`AnalogEdits.kt:1052-1057`) removes the
  whole `style.face`, deleting `radius`. Existing JVM test pins the whole face
  cleared (`AnalogEditorModelTest.kt:279,295`) — resolve ownership and update
  helper/test.
- **B4 — Face & bezel `Reset section` leaks the face image asset.** Choose a
  face image → `style.face.image` + `assets.images[0]`; Reset removes
  `style.face` but leaves the now-unreferenced `assets.images` entry.
  `withFaceImage` prunes replaced assets (`AnalogEdits.kt:889-890,1875-1881`),
  but `resetFaceAndBezel` never calls the prune path.
- **B5 — Inset-ring / inner-trim-ring width accepts `0.0` despite "Greater than
  0" / required copy, and clearing can commit `width:0.0`.** Ring Width
   validator allows `0.0..0.5` (`AnalogEdits.kt:911`; inner ring
  `:948`), UI says `Greater than 0`; clearing a field char-by-char passes
  through `0` which commits after the 500 ms settle even though a blank is
  intended to refuse as `Width is required.`. Inner ring inset hint says `0 or
  greater` but bound is 0..1.0.
- **B6 — Face inset hint says `0 to 0.5`, validator refuses > 0.45.**
  `AnalogFaceBezelSection.kt:91` vs `AnalogEdits.kt:896`
  (`style.face.inset must be within 0..0.45.`), authoring skill also 0..0.45.
- **B7 — Group create refusal message persists after Cancel.** Empty-name
  refusal `A group needs a name.` stays visible in the non-member Group view
  after `Cancel` (`GaugeEditor.kt` ~888 message state / `DashboardScreen.kt`
  message not cleared on cancel).
- **B10 — Labels & text `Reset section` deletes Geometry-owned radii.** Repro:
  baseline RX-8 → Advanced → `Text` → `Reset section`. Expected preserve
  `style.labels.radius` (0.73), `style.title.radius` (0.42),
  `style.readout.radius` (0.55) as Geometry owns per-ring radii; actual
  `resetLabelsAndText` removes whole `labels`/`title`/`readout` blocks so all
  three vanish. Likely `decoder/.../AnalogEdits.kt:1526-1530`
  (`withoutStyleBlocks(gauge, "labels","title","readout","branding")`) vs
  `resetGeometry` `AnalogEdits.kt:820-826` using `withoutStyleKey(..., "radius")`;
  existing test `AnalogEditsTest.kt:1426-1487` pins whole-block clearing without
  radius fixtures. Same ownership class as B3.
- **B11 — Labels & text `Reset section` leaks the branding image asset.** Repro:
  `Branding` → `Choose…` real PNG adds `style.branding.image` + `assets.images[0]`;
  `Reset section` removes `style.branding` but leaves the unreferenced asset.
  Same class as B4; `resetLabelsAndText` (`AnalogEdits.kt:1526-1530`) never calls
  the `Backgrounds.withoutImageAsset` prune path used by `withBrandingImage`
  (`AnalogEdits.kt:1499-1500,1866-1883`).
- **B9 — Marker `Width`, telltale `Size`/`Width`, Orbit `Size`, Segment
  `Width`, Track width/radius and Tick lengths/widths/radius validators accept
  `0.0` despite "Greater than 0"/"positive" copy (same class as B5).** Repro:
  Zones & markers → Markers → `Add marker` → Width `0` commits
  `style.markers[0].width:0.0`; Peak & min telltales → `Add peak style` → Size
  `0` commits `style.telltales.peak.size:0.0`; Needle & indicator → Orbit size
  `0` commits `style.indicator.orbit.size:0.0`, Segments width `0` commits
  `style.indicator.segments.width:0.0`; Scale & ticks → Track width/radius `0`
  commits `style.track.width/radius:0.0`, Tick Major length `0` commits
  `style.ticks.length:0.0` (same validators accept 0 for mid/minor lengths and
  widths/radius). Expected refuse 0 (copy says `Greater than 0`/`positive`) or
  fix copy. Likely `AnalogEdits.kt:1620` (`markerProblem` width range `0.0..0.5`),
  `:1666`/`:1668` (`telltaleProblem` size `0.0..1.0`, width `0.0..0.5`),
  `:1796` (orbit size 0..0.5), `:1807` (segments width 0..0.5), `:1302-1309`
  (`trackProblem` width/radius), `:1266-1286` (`ticksProblem` lengths/widths/
  radius); hints `AnalogMarkersControls.kt:208`,
  `AnalogTelltalesControls.kt:111,130`, `AnalogIndicatorControls.kt:106,181`,
  `AnalogTicksTrackControls.kt:76,96,206`.
- **B12 — Indicator `Segments` gap validator contradicts UI/spec (0..1 vs
  0..360).** Repro: Advanced → Needle & indicator → Segments → Segment gap `15`.
  Expected accepted per `0 to 360; blank default` hint and handoff scope; actual
  draft unchanged, footer `style.indicator.segments.gap must be within 0..1.`
  `AnalogEdits.kt:1805` `rangeProblem(segments.gap, ..., 0.0, 1.0)` vs
  `AnalogIndicatorControls.kt:154-156`; JVM test `AnalogSectionsModelTest.kt:546`
  pins `gap=1.5` refusal — resolve intended unit (degrees vs fraction) and update
  validator/UI/test together.
- **B19 — First edit of a factory-placed gauge resets the editor from Advanced
  to Basic and drops transient editor state.** Repro: `default` → Edit layout →
  Add gauge → Labels → `AFR Label` → Place → close palette → select placed AFR
  Label → Attributes → Basic factory view → overflow → `Advanced` → change
  Text to `AFR2` → scroll → `Apply typography`: edit forks to `AFR Label copy`
  and applies `AFR2` (serial 2→4) but editor immediately re-renders in Basic
  (label empty note + Palette actions), losing scroll position/unsaved field
  drafts. Likely cause: `DashboardScreen.kt:1876-1903` (`editableGaugeId()`)
  replaces `session.selectedKeys`/ref while old selected key resolves to no
  `sheetInstance`/`sheetGauge`, so `DashboardEditorHost` early-returns before
  its `SaveableStateProvider` (`DashboardScreen.kt:3163`), dropping
  `rememberSaveable` editor state (`GaugeEditorSurface.kt:271` mode/list/field
  state); same pattern in `applyPendingGaugeRevision()`
  (`DashboardScreen.kt:2432-2439`).
- **B15 — `Reset this placement to the Baseline` is a silent no-op on a forked
  or re-referenced placement.** Repro: `Add gauge` → factory `AFR Label` →
  Place; Attributes → Advanced → Tracking 0.1 → Apply typography (forks to
  `AFR Label copy`, gauge_ref `01MAHRRNXYFFF4PJNZ1M3F3TQN`) → Basic empty state
  → `Reset this placement to the Baseline` → `Reset`: dialog confirms, editor
  closes, but no action is recorded (serial/actions unchanged; item/gauge
  untouched). Expected disable/hide Reset or restore baseline; cause
  `EditSession.resetInstance` (`EditSession.kt:546-598`, branch ~594-596) looks
  up baseline item by current `gauge_ref` via `DocumentStore.instanceOf`
  (`Documents.kt:2954-2969`), baseline has pre-fork factory ref so
  `baselineItem == null`; `canReset` only checks `hasBaseline`
  (`DashboardScreen.kt:3195`) and `GaugeEditorSurface.kt:3300-3303` closes
  editor unconditionally on `onReset`.
- **B16 — First interactive edit on a factory-placed gauge costs two undo
  actions (fork + edit).** Repro: fresh factory `AFR Label` placement
  (actions=8); Advanced → Label typography Tracking 0.1 → Apply typography:
  serial +2/actions +2, new gauge id + forked palette entry; one Undo reverts
  tracking but leaves placement forked (`undo` once still forked copy; Redo
  restores 0.1). Expected first factory edit fork+revision as one action (as
  `PendingGaugeDraftTest` pins for AI pending). Interactive callbacks call
  `onEditableGaugeId` (fork recorded via `recordEditAction`,
  `DashboardScreen.kt:1876-…`) then the edit callback records a second action
  (e.g. `onApplyLabelTypography` `DashboardScreen.kt:3276-3278`).
- **B17 — Reset-to-Baseline dialog copy implies gauge appearance resets, but
  gauge-document edits persist.** Repro: RX-8 Basic Max 13000 + Advanced Face
  degrees 300 + placement Smooth; Reset restores placement item only; shared
  gauge-document edits remain in buffer/preview. Dialog says `layout, channel
  binding and appearance. Other placements keep their edits.`; matches
  `EditSession.resetInstance` item-only semantics but copy should clarify
  gauge-level edits are shared/kept.
- **B18 — Palette Save with IME open can jump editor back to the previous
  section.** Repro: Basic RX-8 edit Binding range 12000/13000 → navigate
  Palette → Save to palette → type name with keyboard open → Save: editor
  returns to Binding (Advanced: Geometry before Palette); saves without IME
  (prefilled/Replace/choice) stay on Palette; intermittent. Likely
  `GaugeEditorSurface.kt:498` trailing filler `maxHeight * 0.75f` shrinks with
  IME, clamping LazyColumn scroll to prior section; anchor active section or
  make filler independent of IME.
- **B13 — Needle & indicator `Reset section` leaks the picked needle image
  asset.** Repro: pick image (`style.needle.image=bg-…` + `assets.images` entry)
  → `Reset section`: `style.needle`/`style.indicator`/palette tokens removed but
  `assets.images` keeps the now-unreferenced asset. `AnalogEdits.kt:1816-1819`
  (`resetNeedleAndIndicator`) never calls the prune path; pinned by
  `AnalogEditsTest.kt:1961` (`"an unreferenced asset is left for the asset tools,
  not silently deleted here"`). Ownership decision needed with B4/B11, then
  update test.
- **B14 — Needle image pick does not seed `style.needle.shape="image"`.**
  Repro: Needle shape absent → `Choose…` → pick PNG: draft gets
  `style.needle.image` + asset but no `shape:"image"`, so preview keeps prior
  shape until Image chip tapped manually. Handoff expected seed shape; existing
  test `AnalogEditsTest.kt:1835-1838` starts with shape pre-set.
  `AnalogGaugeEditorModel.kt:420-423` (`needleImage`) → `withNeedleImage`/
  `withImageSlot` (`AnalogEdits.kt:1711-1712,1866-1882`) writes only `image`.
  Decide/fix seed behavior + test.
- **B8 — smaller UX/copy/accessibility findings:**
  - Scale support text `Default 1; non-zero` but `value_scale = 0` is valid
    and pinned (`AnalogBehaviorSections.kt:44`).
  - Rejected numeric text lingers in `AnalogNumberField` (e.g. Tau `0`/`abc`)
    while footer shows the error and draft keeps old value
    (`AnalogEditorControls.kt:82-95,170-200`).
  - `Motion primitives` expansion resets to collapsed after Advanced → Basic →
    Advanced (`CollapsibleSubGroup rememberSaveable` removed in Basic).
  - Group section jumps to Binding after Create/Cancel.
  - Non-numeric range apply reports generic `A range needs both a minimum and a
    maximum.` (`GaugeEditorSurface.kt:438-442`).
  - Inset ring/immediate Reset keeps stale local error `Width is required.`
    after Reset removed the row (`AnalogFaceBezelSection.kt:47,151`).
  - Duplicate "colour colour" accessibility descriptions (`About Inner ring
    colour colour`, `About Ring colour colour`, `About Stale label colour
    colour`, `About Trim colour colour`, `About Label colour colour`,
    `About Marker colour colour`, `About Peak/Min colour colour`,
    `About Arc fill colour colour`, `About Orbit colour colour`,
    `About Lit segment colour colour`, `About Unlit segment colour colour`)
    from `AnalogEditorControls.kt:531-534` appending `colour` to labels already
    ending in `colour`.
  - Indicator type selection mid-session does not auto-expand the matching
    `Arc fill`/`Orbit`/`Segments` subgroup (only fresh composition does):
    `CollapsibleSubGroup` `rememberSaveable(title) { mutableStateOf(initialExpanded) }`
    (`AnalogEditorControls.kt:442`) + `initialExpanded` in
    `AnalogIndicatorControls.kt:27,83,139` ignores later type changes.
  - Needle/indicator hint bounds incomplete: Needle length/width say only
    `Share of face radius; blank default` (validators 0.05..1.4 / 0.002..0.3);
    Tail length `0 or greater` (validator 0..1.4); Tail width says `Greater than
    0` but validator 0.002..0.3 (`AnalogEdits.kt:1731`,
    `AnalogNeedleIndicatorSection.kt:167`); Hub radius `0 or greater` (validator
    0..0.3); Arc fill width (0..0.5); Orbit radius and Segment ring radius
    (0..1.5).
  - Labels & text copy mismatches: `Plate radius` hint says `0 to 1; blank
    default` while validator enforces 0..0.5 (`AnalogTextControls.kt:155` vs
    `AnalogEdits.kt:1475`); `Branding width` hint omits max 1 (refused
    `style.branding.width must be within 0..1 (fraction of the short edge).`).
  - Geometry edited blocks re-serialize unchanged integer JSON numbers as
    floats (`180`→`180.0`) because helpers emit `JsonPrimitive(Double)`.
  - `start_deg + sweep_deg > 720` guard is unreachable given the individual
    bounds (`AnalogEdits.kt:798-807`; max 359+360 = 719).
  - Radius captions for Label/Title/Readout say `Share of face radius` without
    noting validator accepts `0..1.5`.
  - Group join has no channel-compatibility guard (`GroupEdits.join` ~174-190;
    UI lists every group). Could not construct mismatch in UI because the
    Channel picker catalogue is empty on fresh state with no active definition.
  - Fresh reset has no active ECU definition selected (home row shows
    Speeduino), so channel picker/Group channel Choose shows `No channels in
    this catalogue.` and channel rebinding is not exercisable until a definition
    is activated. Verify expected behaviour or document.

## Bug-fix status (2026-12-23)

All QA findings and the follow-up code-review/audit findings were fixed in
isolated worktrees and merged into `feature/analog-customization` (final code
tip before the final docs commit: `13319b5`). Unit gates and host pins on the
merged tree are green:

- `.\gradlew.bat :decoder:test :app:testDebugUnitTest --rerun-tasks` — BUILD
  SUCCESSFUL
- `node tools/verify-host.mjs` — PASS
- `.\gradlew.bat :app:assembleDebug` — BUILD SUCCESSFUL; debug APK delivered
  to `C:\Users\scott\My Drive\Projects\Gyatt-O-Dash\Gyatt-O-Dash-0.23.3-debug.apk`
  (versionName 0.23.3 / versionCode 83 unchanged), SHA-256
  `84638C12EF5EC59FC09BA7056EDD3BFEA15B0B16AEE1343472E066CE22B8A52C`;
  `SHA256SUMS.txt` line updated and `INSTALL.md` 0.23.3 row updated.

Merged fix branches and coverage:

- `fix/analog-qa-group-bugs` — B1 fade/state-style cleanup across leave/join/
  groupSelected/ungroup; B2 member-only `state_style` (editor, preview,
  `GroupEdits.section`); B7 refusal/local-error clearing; group section anchor;
  range non-numeric messages; channel-compatible join guard; B15 baseline
  instance resolution preserving forked `gauge_ref`; B16 fork+edit single undo
  action; B17 Reset-dialog copy; B18 IME-independent bottom filler; B19 retain
  editor visit state across fork; group-member preview fade fallback; rollback
  fork when first edit refuses; reset preserves group membership; Group create
  copies gauge `fallbacks`/`range` + channel guard; compatible groups only in
  Join list; added tests for all paths.
- `fix/analog-qa-field-bugs` — B3/B10 Geometry radius ownership preserved across
  Face/Bezel and Labels/Text resets; B4/B11/B13 unreferenced image assets pruned
  while preserving shared/referenced assets; B5/B6/B9/segment-gap and UI hint
  bounds aligned with schema (`width 0..0.5`, `gap 0..1` fraction, face inset
  0..0.45); B14 needle image pick seeds `shape:"image"` and remove clears it;
  numeric draft revert/local validation (`AnalogFieldSupport.kt`), colour
  accessibility dedup, visit-scoped collapsible state with unique keys,
  integer-token preservation (blocks + marker add/remove), stale reset errors,
  indicator auto-expand, readout/tick/radius copy, stale-input marker repair,
  ± toggle for required negative values, breakpoint local validation/revert,
  merge-safe three-way field writes (`AnalogGaugeEditorMerge.kt`) so debounced
  edits cannot clobber sibling controls, transient factory fork keeps
  collapsible state.
- `fix/legacy-state-style` + `fix/host-groups-sanitize` — host strips legacy
  standalone placement `state_style`, preserves it for agreed group members,
  sanitizes/normalizes group membership for both membership checks and
  `GaugeHost` (malformed members/groups dropped safely, trimmed id parity);
  `verify-host.mjs` pins real engine zone binding.
- `fix/analog-qa-docs` — aligned `docs/authoring-skill.md` +
  `app/src/main/assets/authoring-skill.md` (byte-identical), `GLOSSARY.md`,
  `docs/spec/bundle-v2.md` with fixed bounds/ownership/range/group contracts.
- Audit follow-ups merged from `fix/analog-audit-group`,
  `fix/analog-audit-fields`, `fix/analog-collapse-switch`,
  `fix/analog-debounce-collapse`, `fix/analog-merge-lists`,
  `fix/host-groups-sanitize`: reset preserves group membership and resolves
  forked baseline placements; single-gauge Group create copies
  fallbacks/range with channel guard; Group Join filters compatible groups;
  breakpoint local validation/revert; preview preserves gauge zone jitter;
  ± toggle/negative required values; stale-input marker repair; start-angle and
  tick-count copy; stale errors clear; transient fork collapse persists;
  semantic identity-aware array merging for rings/breakpoints/markers with
  pending field edits; host binds engine groups/members only to agreed hinted
  placements and ignores malformed entries/ids; factory no-op edits do not
  fork (rollback + palette copy cleanup); unchanged channel picks close the
  picker without extra undo steps.

Decisions and residual notes:

- B5/B9: validators remain inclusive schema bounds; copy now says `0 to 0.5` /
  `0 to 1` rather than claiming `Greater than 0` where 0 was allowed.
- B12: Segment `gap` is a **0..1 fraction** per `docs/authoring-skill.md`;
  validator stayed 0..1 and the UI hint was corrected from `0 to 360`.
- Legacy saved documents may still contain leftover placement `state_style`
  JSON; the host no longer renders it standalone (no destructive document
  migration), and new leave/ungroup changes clear it.
- Fresh reset has no active ECU definition, so the channel picker catalogue is
  empty until a definition is selected (expected behaviour, unchanged).
- The fixes were validated by unit tests, host pins, audits and static review;
  emulator QA was not re-run against a rebuilt APK (no APK built/installed).

## Remaining elements — exact QA scope for the next agents

Spawn a **fresh** `general` subagent per row (one at a time; reset app data
between them with `tools/qa/emulator-ui.ps1 clear`; tell each agent to read
`docs/handoff/analog-editor-qa-protocol.md` first and not edit repo files). Use
the same reporting format as completed runs.

8. **Scale & ticks** (Advanced only; hidden in Basic). Source:
   `AnalogScaleTicksSection.kt`, `AnalogTicksTrackControls.kt`,
   `AnalogGaugeEditorModel.kt` (scale/breakpoint/rangeStyle/ticks/track/reset),
   `AnalogEdits.kt`. Verify:
   - `Scale type` (Default/Linear/Log/Custom): Linear/Log write `data.scale.type`
     (Log requires positive data range; invalid refused); Custom seeds two
     monotonic breakpoints from range; adding via `Add breakpoint` splits last
     segment; `Remove` only inner points; updating Value/Percent writes
     `data.scale.breakpoints[i].{value,pct}`; non-monotonic/out-of-range refusals
     and blank required fields; switching away from Custom clears breakpoints.
   - `Range handling` subgroup: Readout mode (`raw`/`clamp`),
     Off-range indicator (`none`/`marker`/`label`), Over-range colour,
     Under-range colour — **actual paths are `style.range.*`** (this early
     scope note said `data.range_style.*`; QA element 8 confirmed `style.range`).
   - `Track` subgroup: visible toggle, width, opacity, radius, colour, caps
     (`style.track.*`), validation/bounds, blank removals.
   - `Trim colour` row (`style.palette.trim`), Reset to default, invalid dialog.
   - `Ticks`: shape (enum), placement (`inside`/`outside`), radius, zone colours
     toggle, skip small toggle; `Tick counts & steps` subgroup (major count,
     minor per major, mid per major, major/mid/minor steps; counts fallback vs
     positive steps); `Tick sizes & colours` subgroup (major/mid/minor
     length/width + colours) → `style.ticks.*` paths; range/positive refusals;
     Default/blank removal.
   - `Reset section` clears only Scale & ticks-owned optional keys
     (`data.scale`, `style.range`, `style.track`, `style.ticks`,
     `style.palette.trim`) preserving range/thresholds/binding/other style.
   - Mode round-trip, Undo/Redo, preview/crash-free.

9. **Labels & text** (Advanced only; hidden in Basic). Source:
   `AnalogLabelsTextSection.kt`, `AnalogTextControls.kt`,
   `AnalogGaugeEditorModel.kt`, `AnalogEdits.kt`. Verify:
   - Labels: `Label every Nth major tick` (`style.labels.every`), `Label
     orientation` (`style.labels.orientation`), `Label rotation offset`
     (`style.labels.rotation`), `Label colour` (`style.labels.colour`), `Label
     decimals` (`style.labels.digits`), `Zone colours on labels` toggle,
     `Label font & size` subgroup (font family/weight/italic/tracking + label
     size → `style.labels.font.*`, `size`).
   - Numbers & units: `Display multiplier` (`data.multiplier`, display-only,
     non-zero), `Readout decimals` (`data.digits` 0..6), units caption read-only
     from `data.units`.
   - `Dial readout` subgroup (font controls + size, tabular figures, readout
     plate, plate radius, Units inline, alignment → `style.readout.*`
     excluding radius owned by Geometry).
   - `Title` subgroup: Title text (blank uses gauge name; does not rename id),
     position, casing, size, font controls → `style.title.*` excluding radius.
   - `Branding` subgroup: Branding image picker (real PNG push test adds asset
     and seeds `style.branding={image,x,y,width,...}`), X/Y/width/opacity fields
     (required/range refusals), remove/prune asset.
   - `Palette` subgroup: Label, Value, Plate tokens (`style.palette.label`,
     `value`, `plate`) with colour dialog / Reset to default.
   - `Reset section` clears only Labels & text-owned keys (labels, title,
     readout typography, branding, label/value/plate tokens, `data.multiplier`,
     `data.digits`) preserving binding/range/thresholds/group/state colours/
     geometry radii/other style blocks/assets; validation refusals; mode
     round-trip; Undo/Redo; preview/crash-free.

10. **Zones & markers** (Advanced only; hidden in Basic; plus Reset telltales in
    dashboard More sheet). Source: `AnalogZonesMarkersSection.kt`,
    `AnalogMarkersControls.kt`, `AnalogTelltalesControls.kt`,
    `AnalogGaugeEditorModel.kt`, `AnalogEdits.kt`, `ChromeBar.kt` /
    `DashboardScreen.kt` (`resetTelltales`). Verify:
    - Zones: `Zone width`, `Zone inset`, `Zone opacity`, `Rounded zone caps`,
      `Normal band`, `Redline band`, `Redline width` → `style.zones.*` (confirm
      paths); range refusals; Default/blank. `Zone palette` subgroup `Normal`
      colour (`style.palette.normal`).
    - `Markers` subgroup: `Add marker` seeds range midpoint; row fields source
      (Fixed value / Input when `data.inputs` non-empty; no inputs shows
      `Source: fixed value` and note), Value required/channel units, optional
      Label, Marker colour, ring/shape, Radius/Width/Opacity, `Remove`; markers
      list `style.markers[i].*` validation (exactly one of value/input, bounds,
      max markers text/disable). Test input-source switching if feasible with a
      gauge carrying `data.inputs` (none on default baseline — report if not
      reachable).
    - `Peak & min telltales` subgroup: `Peak telltale` / `Min telltale` toggles
      (`data.peak_hold`, `data.min_hold`), `Add peak style`/`Add min style`
      (shape/colour/size/radius/width/opacity → `style.telltales.peak/min.*`),
      Remove style, validation.
    - `Reset section` clears zones/markers/telltales/`palette.normal`/peak/min
      toggles only; mode round-trip; Undo/Redo; preview/crash-free.
    - `Reset telltales` in dashboard More sheet (view mode): visible/enabled
      when not editing/previewing; invoke and check host call returns / no
      error; confirm peak/min runtime markers reset (may script host through
      bridge or check UI label presence + no crash; note limitations).

11. **Needle & indicator** (Advanced only; hidden in Basic). Source:
    `AnalogNeedleIndicatorSection.kt`, `AnalogIndicatorControls.kt`,
    `AnalogEditorActions.kt` (`needle`, `needleImage`, `indicator`,
    `resetNeedleAndIndicator`), `AnalogEdits.kt`. Verify:
    - Needle: shape (Default/Blade/Tapered/Sword/Dot/Image), length, width,
      taper (0..1), `Needle image` picker (real PNG adds asset + sets
      `style.needle.image` / seed shape; resolve asset), shadow toggle, glow
      (0..1), hub radius, hub finish (enum) → `style.needle.*`; bounds/required
      refusals; Default/blank.
    - `Tail` subgroup: `Add tail` seeds `{length:0.15}`; Tail length required
      (>=0), width (>0), taper (0..1), `Remove tail` clears `style.needle.tail`.
    - `Palette` subgroup: Needle, Hub, Glow tokens (`style.palette.needle`,
      `hub`, `glow`) dialog/reset.
    - `Indicator`: type (Default/Needle/Arc fill/Orbit/Segments → `style.indicator.type`);
      expand `Arc fill` (width, inset 0..1, caps, colour), `Orbit` (radius,
      shape, size >0, colour), `Segments` (count 1..MAX_SEGMENTS, gap 0..1
      fraction, start angle 0..360, symmetric toggle, width, ring radius, lit/unlit
      colour) → exact `style.indicator.arc_fill/orbit/segments.*` paths; auto
      initial-expanded behavior; validation/blank removals.
    - `Reset section` clears needle/indicator + needle/hub/glow palette tokens
      in one action preserving other style/data/assets (including image asset
      pruning if applicable); mode round-trip; Undo/Redo; preview/crash-free.

12. **Palette actions** (Basic + Advanced). Source:
    `GaugeEditorSurface.kt` (`PaletteActions`, `openPaletteSave`,
    `BasicEmptyBody`), `GaugeEditorSections.kt` (Palette addition rules:
    hidden for read-only/factory and transient), `PaletteWindow.kt` /
    `PaletteTransientEditor.kt`, `DashboardScreen.kt`/`Documents.kt` save-to-
    palette/reset-placement handlers, tests `GaugeEditorSectionsTest`,
    `PendingGaugeDraftTest`. Verify on `default` RX-8 gauge in Basic and
    Advanced:
    - `Palette` chip reachable (chip scroll); `Save to palette` dialog opens
      with name prefilled (app source name), saving copies current gauge edits
      to Your gauges (or expected new palette entry) and reports it; cancel
      writes nothing; name validation/collision behavior if present.
    - `Reset this placement to the Baseline` / reset behavior (dialog confirm)
      restores the placement/gauge baseline as designed; verify draft changes
      and Undo restores; check factory read-only copy hides Palette actions and
      transient palette editor hides Palette (per `GaugeEditorSections`).
    - Basic mode still shows Palette actions after core sections; for a
      label/pictogram gauge with no core sections Basic empty state includes note
      + Palette actions where available (coordinate with element 13 or use
      palette transient factory label if accessible).
    - Mode round-trip, Undo/Redo, preview/no crash.

13. **Basic/Advanced mode shell & gating** (both modes). Source:
    `GaugeEditorSections.kt`, `GaugeEditorSurface.kt` (mode state, overflow,
    layout, section retention, BasicEmptyBody, title chips, Edit with AI
    pending), `docs/adr/0012...`, `GaugeEditorSectionsTest.kt`. Verify:
    - Every editor opening starts in Basic; mode toggle label names destination
      (`Advanced` when Basic, `Basic` when Advanced); on narrow portrait it sits
      in `Gauge editor actions` overflow with `Edit with AI`, on wider layout /
      landscape check inline placement if feasible (`wm size`/rotate emulator not
      required if pure layout tests cover, but verify current device).
    - Basic section list for curated `tach` = only Binding (no Value transform),
      Response (presets only), Thresholds, Group, Palette; all look-and-feel
      sections absent from chips and body; scrolling to bottom confirms no
      leakage. Advanced = all sections in ADR order (Binding, Response,
      Thresholds, Group, State colours, Geometry, Face & bezel, Scale & ticks,
      Labels & text, Zones & markers, Needle & indicator, Palette for editable
      non-transient).
    - Mode switching: keeps current section when still visible, otherwise
      returns list to top; writes nothing; preserves all applied edits; never
      remembers across openings (re-open editor starts Basic).
    - Curated renderer gate: non-circular/unknown/custom renderer never shows
      the six analog sections in Advanced (use `Z31_NB` custom gauge e.g.
      `MX-5 Cluster Shell` via edit-mode flow; or factory gauge/palette; verify
      `GaugeFamilies`/explicit id gate). Check `digital-readout` Typography and
      `label` LabelTypography / pictogram art still appear appropriately.
    - Basic empty state: a label renderer (or another gauge type with no core
      sections) in Basic shows one note (`No basic settings for this gauge. Look
      and feel is in Advanced.` or exact current wording) and Palette actions
      when allowed, with no section chips/title bar; Advanced shows its
      Typography etc. Find a reachable label gauge via factory palette/Add gauge
      /existing dashboard/palette transient if feasible; otherwise report gate
      via tests + note.
    - Factory/transient flags: factory gauge shows `showFactoryNotice` banner
      in Basic/Advanced and hides Palette; transient palette editor hides Group
      and Palette, has no factory banner; first factory edit forks (optional if
      time; coordinate scope).
    - Edit with AI entry remains in both modes (menu label `Edit with AI`);
      launching it from overflow is enough to verify entry/route, not an AI call.
    - Also verify Basic has no `Motion primitives` or `Value transform`, and
      device font scale/rotation responsiveness if quick (optional).

## Resume on another machine

1. **Get the repo/branch** (pushed to GitHub `Scotty-Pierce117/Gyatt-O-Dash`):

   ```powershell
   git fetch origin
   git checkout feature/analog-customization
   git pull --ff-only
   ```

   The branch tip includes this handoff, `docs/handoff/analog-editor-qa-protocol.md`,
   `tools/qa/emulator-ui.ps1`, and the analog customization commits through
   0.23.3 (`9fc7fdc`). The main checkout's `docs/research/analog-customization-*.md`
   are untracked research notes (not required to continue; design decisions are
   in GitHub issues #190/#193/#194/#201/#202 and the ADRs/GLOSSARY/authoring
   skill in the branch).

2. **Install/verify tools** (paths on the original machine were under
   `%USERPROFILE%\.gydash-tools\` — adapt on the new machine):

   | Tool | Version / purpose |
   |---|---|
   | JDK 21 | Gradle build/test (`JAVA_HOME=%USERPROFILE%\.gydash-tools\jdk-21`) |
   | Android SDK command-line tools + platform-tools | `adb`, `sdkmanager`, `avdmanager` (`%USERPROFILE%\.gydash-tools\android-sdk`) |
   | Android SDK platform `android-35`, build-tools `35.0.0` | compile/targetSdk 35 |
   | Android Emulator 37.x (`emulator` package) | AVD host |
   | System image `system-images;android-35;google_apis;x86_64` | AVD runtime |
   | AVD `gydash_api35` | Pixel 6 profile, 1080x2400, 420 dpi, 1536 MB RAM, 6 GB data, API 35 `google_apis` x86_64 |
   | Gradle wrapper (`./gradlew.bat`) | project build; wrapper fetches Gradle (network on first run) |
   | Node.js (v26 installed) | `node tools/verify-host.mjs` host pins (not needed for QA-only, needed for gates) |
   | Git + GitHub CLI (`gh`) authenticated to `Scotty-Pierce117/Gyatt-O-Dash` | fetch/push/issues |
   | PowerShell 5.1+ (Windows) | `tools/qa/emulator-ui.ps1` and QA automation helpers |
   | AI coding harness with background subagents | spawn the per-element QA agents |
   | Optional: .NET `System.Drawing` | generate test PNGs for image-picker tests |

   Recreate missing pieces:

   ```powershell
   sdkmanager --install "platform-tools" "emulator" "platforms;android-35" "build-tools;35.0.0" "system-images;android-35;google_apis;x86_64"
   avdmanager create avd -n gydash_api35 -k "system-images;android-35;google_apis;x86_64" -d pixel_6
   # launch (or use Android Studio Device Manager):
   emulator -avd gydash_api35
   ```

   `local.properties` (untracked) must contain `sdk.dir=<Android SDK path>` for
   Gradle; on the original machine it pointed at
   `C:\Users\SPTuner\.gydash-tools\android-sdk`.

3. **Build/install if the installed debug APK is missing or stale** (only needed
   to re-create the QA device; `0.23.3` was already installed on the original
   emulator):

   ```powershell
   $env:JAVA_HOME = "$env:USERPROFILE\.gydash-tools\jdk-21"
   ./gradlew.bat :app:assembleDebug
   $adb = "$env:USERPROFILE\.gydash-tools\android-sdk\platform-tools\adb.exe"
   & $adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```

   For project gates: `./gradlew.bat :decoder:test :app:testDebugUnitTest
   :app:assembleDebug` and `node tools/verify-host.mjs`. Remember AGENTS.md's
   APK delivery rule only applies when delivering a build (copy to the Google
   Drive folder + SHA256SUMS/INSTALL.md); do not push/tag a release without
   instruction. This QA task is read-only except docs/tooling.

4. **Resume QA**:
   - Reset the app for a clean start:
     `powershell -NoProfile -ExecutionPolicy Bypass -File tools/qa/emulator-ui.ps1 clear`
     (wait for `default` + `Z31_NB` rows; seed is fill-missing on launch).
   - Read the shared protocol (`docs/handoff/analog-editor-qa-protocol.md`) and
     spawn one fresh `general` subagent for the next pending element above.
     Run agents **one at a time** (shared emulator), reset between runs, tell
     each agent to read the protocol and not edit repo files/runs Gradle.
   - Record each agent's PASS/FAIL evidence and any new bugs in this handoff (or
     the GitHub tracking issue) and keep the emulator state disposable.
   - All thirteen elements and the B1–B19 / audit fixes are complete on this
     branch; re-run the elements above only when verifying a new fix on a
     rebuilt APK. Reference QA ran against installed debug 0.23.3 (pre-fix).

## Related GitHub documentation

- Map: issue #176 (closed) with links to specs #190/#193/#194/#201/#202.
- QA tracking issue: **#203** (`QA: analog gauge editor Basic/Advanced element
  verification (in progress)`) — status matrix, bug list and resume notes.
- A comment on map #176 points to the pushed branch (`e23e445`) and the handoff.
