# The page is a fixed canvas

> **Amended by [ADR 0010](0010-orientation-layouts-and-global-orientation-setting.md):** a dashboard now carries two **orientation layouts** — a **portrait layout** and a **landscape layout** — each with its own **page frame**: its own frame aspect and its own rect for every instance. The fixed-frame rules stand within each layout: the frame is the contract, fit-scaled and centred, nothing derives from item rects, and editing is WYSIWYG in the shown layout's frame. The phone's frame-aspect override is per orientation layout (the **document layout** defaults to the recorded aspect, the **alternate layout** to its reciprocal and fit-copy seed), and the alternate layout stays phone-side — it does not travel in an export.

The host used to lay each page out as the union of its item rectangles: the
content box was normalized to the screen, and every gauge was repositioned
inside it. That made the page a function of its contents — resizing or moving
one gauge moved and rescaled every other gauge — and it meant `anchor` (how an
instance reacts to an aspect change) could never mean anything stable.

## Decision

Every page is a fixed normalized `0..1` canvas — the **page frame** — at the
dashboard's design aspect:

- `viewport.aspect` from the bundle (the entry's Baseline or its cloned
  manifest), when present and positive;
- `9:19.5` when the dashboard's `orientation` is `portrait` and there is none;
- `19.5:9` otherwise (the reference device, `docs/spec/devices.md`).

The frame is the contract; the items are placed in it.

- **Nothing is derived from the items.** An instance is placed by its own
  `layout` rect. Its neighbours never affect it; moving or resizing one gauge
  cannot move another.
- **The frame is mapped to the window, not the other way round.** The frame
  is always **fit** (amended, issue #84): it scales uniformly to the largest
  rectangle that fits and is centred, leaving letterbox bars when the window
  aspect differs, and filling naturally when they match. The earlier
  per-dashboard `fill`/`fit` switch is retired; existing index `scale` keys
  are ignored.
- **Editing is WYSIWYG.** The edit surface uses the same mapping as the
  viewer, so the page is edited inside its visible frame. Rect
  coordinates stay normalized and inside `0..1`; the editor clamps.
- **Edges clip.** Content outside the frame is clipped by the page, never
  allowed to enlarge it.
- **`anchor` is deferred.** The page scales uniformly, so anchor is
  moot; per-instance edge anchoring belongs with the stretch/crop modes
  ([#39](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/39)).
- **Storage is unchanged in this iteration.** The frame is not a new `.gdash`
  field: `viewport.aspect` is the recorded frame. The desktop prep
  ([LibreTune #68](https://github.com/Scotty-Pierce117/LibreTune/issues/68))
  makes the designer canvas and the export record the same value, with a
  model field when the desktop effort starts.
- **The phone may override the frame** ([#39](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/39),
  [#58](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/58)). An entry
  carries a nullable **frame aspect** beside its orientation:
  `match` is the derivation above, a number replaces it for this phone. It is
  entry metadata like orientation — the documents and the Baseline do not
  know it, resetting to "match Baseline" hands the frame back to the
  derivation, and it does **not** travel in an export (the Baseline's own
  `viewport.aspect` still does). One pinned aspect feeds
  `GyattHost.setAspect`, so the frame, the WYSIWYG edit overlay, the letterbox
  and page backgrounds re-map together.

## Considered Options

- **Keep the content-box union and anchor instances.** Fixes individual
  layouts but keeps "the page" dependent on what is placed: adding, hiding or
  failing to build a gauge still reflows the dashboard, and the same document
  renders differently depending on which gauges a device could build.
- **Fixed pixel canvas.** Rejected: v2 `layout` rects are normalized, so
  pixels would be a second coordinate system with no model support.

## Consequences

- **Existing entries render as authored.** Removing the union changes the
  picture for every imported dash, for the better: the desktop places items as
  percentages of its canvas, and the export's aspect is that canvas's shape.
  No document migration is needed; bundles without an aspect fall back as
  above.
- **A full-page shell spans the frame**, not the device: a `19.5:9` shell is
  letterboxed for most windows and centred in the always-fit mapping.
- **The viewport hint gains a runtime job.** It is still not a device clamp —
  the app always maps the whole frame — but `docs/spec/bundle-v2.md` and
  `docs/spec/devices.md` now say it defines the page frame.
- **Desktop prep:** the designer canvas takes the dashboard's frame aspect
  and the phone-frame overlay becomes that frame; export records the same
  value. Filed as LibreTune #68.
- **Page background (#41) has a defined area to cover:** the frame, clipped.
- **The frame aspect is a phone-side setting, not a document field.** An
  override is lost with the index that stores it (a rebuilt index falls back
  to the derivation, like the orientation it sits beside), and a
  desktop re-export of the same dashboard does not carry it. The honest
  answer is the model field, which arrives with the desktop effort.
