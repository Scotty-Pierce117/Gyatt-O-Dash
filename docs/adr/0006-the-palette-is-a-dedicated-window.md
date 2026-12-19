# The palette is a dedicated window

> **Amended by [ADR 0010](0010-orientation-layouts-and-global-orientation-setting.md):** the palette window is no longer locked to landscape. It follows the device orientation sensor in both orientations: landscape keeps the split (catalogue left, preview pane right); portrait **stacks** the preview pane — with **Edit** and **Place** under it — above the scrolling catalogue. Tapping a row still updates the preview in place, and the dedicated-window, single-preview, multi-add and collapsed-by-default rules stand.

The add-gauge surface lived in a sheet over the edit overlay. The edit
surface is gesture-driven — the same swipes that navigate and edit also
dismiss a sheet — so the palette closed mid-task by accident, and one
placement ended the flow entirely: building a dash meant reopening and
rescrolling the catalogue once per gauge.

## Decision

The add-gauge interface is a dedicated Activity — the **palette window** —
not a sheet.

- **A landscape split**: the grouped catalogue on the left (the factory's
  seven renderer-family sections, Your gauges, Start from type), a live
  **preview pane** on the right rendering the selected gauge on the test
  signal's sweep, Place under it. The preview is part of the window; no
  second window opens.
- **Multi-add by design.** Place lands the gauge (frame centre,
  grid-snapped, one undo step, toast) and the window stays open with its
  expansion state intact; Back is the only exit — no extra chrome.
- **Everything collapsed by default**, expansion remembered per session
  (the Edit bubble's position-remembered-per-session precedent).
- The preview pane shares the preview mount (`preview.js`) with the
  **preview Activity**, which remains the accept step for in-app
  authoring — a model-authored gauge needs a bare preview, not a
  catalogue.

## Considered

- **Hardening the sheet against gestures** — rejected: the ambiguity is
  inherent to a sheet over a gesture-driven surface; a commit flow that
  people re-enter per gauge deserved a window.
- **One window with an accept mode, deleting the preview Activity** —
  rejected: the in-app authoring accept flow already works against the
  preview Activity, and reworking it buys nothing; the shared mount keeps
  the cost of two surfaces near zero.
