# One active ECU definition, applied globally

Authoring used to ask for a **channels source** on every new dashboard, paste and AI reply, and every dashboard carried its own copy. That made the same ECU appear once per dashboard and made the source a per-document choice. Instead the app has exactly one **active definition**, chosen in Settings → Definitions: authoring, channel remap lists, the palette's channel list and definition conversion all use it, and no surface asks for a source again. Dashboards still keep their frozen manifests, so a definition update never changes how an existing dashboard decodes. Opening a dashboard authored against another definition offers **definition conversion** into a new entry (auto-map exact and case-insensitive names, suggest near matches, ask for the rest, never overwrite the original); it never switches the active definition silently.

## Considered Options

- **Keep a picker on every surface** — explicit per document, but repeats the choice, lists dashboards instead of ECUs, and makes "which definition am I authoring against?" depend on the flow.
- **Follow the dashboard's definition on open** — no prompt, but the global setting would change as the user navigates and authoring would silently target different ECUs.
- **Store the definition only as metadata and warn on mismatch** — cheapest, but leaves the dashboard unable to be edited against the new definition.

## Consequences

- The active definition is a persisted global setting; first run without one blocks authoring and points at Settings → Definitions.
- Conversion is a new-entry operation: the original entry, its Baseline or cloned manifest, and its definition link survive untouched.
- Unmapped channels after conversion stay as written and render unbound; a per-session warning lists them, and Settings can disable that warning permanently.
