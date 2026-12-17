# The phone is a peer author

> **Amended by [ADR 0007](0007-ecu-definitions-on-the-phone.md):** the phone may now parse
> ECU definitions, and authoring validates against the **active definition** rather than a
> per-dashboard channels source; the Baseline and document rules below stand.

Importing a bundle no longer freezes it into place. A `.gdash` that lands on the
phone is thawed into **documents** — a `DashFile` and its `GaugeFile`s, the same
shapes the desktop's library stores — and the phone edits those. The imported
bundle is kept read-only as the entry's **Baseline**: the reset target, and the
reference a re-import is offered against.

ADR 0003 froze the bundle so the phone could stay small: no INI, no tune, no
second source of truth. That half survives. The channels manifest and the
realtime envelope are still frozen at export; a new gauge binds only what the
bundle's `catalogue` publishes (or a device channel supplies), so no INI ever
reaches the phone. What dies is the policy half — "the desktop edits, the phone
watches" — because the v3 destination needs the phone to save gauges, edit
painter code and author whole dashes, and a saved-for-reuse gauge is a document
no matter what: a patch cannot leave with it.

## Considered Options

- **Frozen bundle + rich patch.** The override sidecar graduates into a full
  patch document and export thaws by applying it. The desktop stays the literal
  source of truth, but saved gauges still need a document store, so two
  authoring representations would coexist forever.
- **Documents replace the bundle.** The phone owns documents and discards the
  imported file. Simplest model, but one bad edit away from losing the state
  the desktop authored, and "reset to what I imported" disappears.

## Consequences

- **`.gdash` is the interface in both directions.** The phone re-bundles its
  documents with the Baseline's preserved manifest, recomputing the closure for
  new bindings from the `catalogue` — which exists for exactly this class of
  resolution. LibreTune gains a reader for it: small, since `dash` and `gauges`
  are verbatim v2 documents.
- **Re-import prompts, never silently replaces.** Default: the new bundle
  becomes the Baseline and the phone's documents stand. Offered each time:
  adopt the new bundle as the document (discard edits), or keep both as
  separate entries.
- **From-scratch dashes clone a manifest.** A phone-authored dashboard that
  never saw a desktop export takes its decode contract from an imported
  bundle's manifest + catalogue; device channels are always available.
- **The override sidecar is gone.** Existing patches bake into the documents at
  upgrade, one time. "Reset to bundle" becomes "Reset to Baseline".
- The glossary's Override dies with it; Baseline takes its place.
