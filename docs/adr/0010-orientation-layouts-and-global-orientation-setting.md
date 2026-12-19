# Orientation follows the sensor; layouts are per orientation; one global setting locks the dashboard

Every surface except the opened dashboard viewer used to inherit whatever orientation it
happened to be in — the palette window was locked to landscape, several interfaces break
in landscape, and the phone carried a per-entry orientation cycle whose "Sensor" only
meant "follow the device". Now every non-dashboard surface follows the device orientation
sensor in portrait and landscape (respecting the system auto-rotate setting, never
overriding it), so every interface must work in both. Only the dashboard viewer can be
locked, and the lock is one app-wide **orientation setting** (Sensor, Portrait or
Landscape — Settings → Appearance and the **More sheet**) instead of per-entry metadata;
edit mode, full-screen overlays and staged previews follow the sensor so both layouts can
be edited and every surface rotates. Because a dashboard can be viewed either way, each
dashboard carries two **orientation layouts** — a **portrait layout** and a **landscape
layout** — each with its own **frame aspect** and its own rect (position + size, i.e.
gauge scale) for every **instance**. The **document layout** (in `dash.json` and exports)
belongs to the dashboard's **recorded orientation**; the other orientation is a phone-side
**alternate layout**, shown as today's fit view until first edited (then seeded as the
document layout uniformly fitted into the reciprocal frame), edited in its own **edit
session**, and not carried in exports.

## Considered Options

- **Keep per-entry orientation metadata and a single landscape frame** — matched the
  desktop's one layout, but a 19.5:9 dashboard opened in portrait was a letterboxed strip,
  nothing could be arranged for both orientations, and the lock belonged to the dashboard
  instead of the user's viewing preference.
- **Extend `dash.json` and `.gdash` with both layouts now** — would round-trip both
  orientations with the desktop, but needs a LibreTune format change first (sibling repo);
  documents stay verbatim v2 dash documents and an export writes only the document layout.
- **Portrait-lock every non-dashboard interface** — avoided fixing landscape breakages,
  but the shell, Settings, Definitions, authoring, paste and previews would ignore the
  device orientation and every landscape layout problem would remain.
- **Make the edit target an explicit toggle only (no sensor switching)** — avoids mid-edit
  rotation prompts, but a phone user rotating the device expects the canvas to follow into
  that orientation's layout.

## Consequences

- Every non-dashboard surface is verified in portrait and landscape; the palette window is
  unlocked from `sensorLandscape` and gets a portrait stack (preview pane above the
  scrolling catalogue) while keeping its landscape split — ADR 0006 is amended.
- The **orientation setting** locks the dashboard viewer only: edit mode, the Settings
  overlay, Definitions, the conversion wizard and staged previews follow the sensor, and
  the lock re-applies when the viewer is the visible surface again.
- Each **orientation layout** is edited in its own **edit session** with its own
  **history** (one history per layout, dropped on a target switch); switching target with
  unsaved edits asks Save / Discard / Stay, and Stay turns the window back to the current
  target's orientation. "Reset to baseline" resets the current orientation's layout only.
- The **alternate layout** is durable phone-side entry data, treated as an edit on
  re-import (KeepEdits keeps it, Adopt drops it, Duplicate and definition conversion copy
  it) and never exported; the document layout's phone-side frame-aspect override survives
  as before.
- ADR 0005 is amended: a dashboard has two **page frames**, one per orientation layout,
  each fixed within its layout with its own **frame aspect** (document default recorded,
  alternate default reciprocal; phone override per layout).
- Per-entry orientation values are retired (ignored, no migration); the bundle's
  `orientation` hint remains only as the dashboard's recorded orientation, deciding which
  layout the document layout is and the frame-aspect fallback.
- Verification stays at pure seams: orientation and layout decisions become pure functions
  pinned by JVM tests and `tools/verify-host.mjs`, with multi-agent code reviews, layout
  audits and an on-phone checklist instead of new UI-test infrastructure.
